package dev.ecobridge.vivooppo.hook

import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.ecobridge.vivooppo.ipc.BridgeAction
import dev.ecobridge.vivooppo.ipc.BridgeClient
import dev.ecobridge.vivooppo.ipc.BridgeControl
import dev.ecobridge.vivooppo.ipc.BridgeState
import dev.ecobridge.vivooppo.ipc.OriginConnectCenterPayloads
import dev.ecobridge.vivooppo.protocol.NoiseMode
import java.lang.ref.WeakReference

/**
 * OriginOS 6/7 connection-center adapter. Version-specific obfuscated entry points follow
 * OriginPods' verified host signatures, but every reflection failure is contained and logged.
 * Actual headset state always comes from BridgeProvider (owned by the Bluetooth session), never
 * from these UI objects.
 */
object ControlCenterBridgeHook {
    private const val TAG = "ConnectCenter"
    private const val NOISE_SERVICE = "twsconn_noice_reduction"

    private val stateCache = java.util.concurrent.ConcurrentHashMap<String, BridgeState>()
    private val iconCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, String>>()
    @Volatile private var appRef: WeakReference<Context>? = null

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        BridgeLog.info(TAG, "loading")
        hookControlParse(lpparam.classLoader)
        hookOptionConverter(lpparam.classLoader)
        hookOptionControlManager(lpparam.classLoader)
        hookFindServiceDispatch(lpparam.classLoader)
        hookFindUsingState(lpparam.classLoader)
    }

    /**
     * For secondaryType != 0 headsets, TwsDeviceCardView.setDataInnerFinish overwrites
     * mIsFinding (from TwsInfo.isRinging) with BaseDeviceCardView.m("vdfs_find_earphone"),
     * which only checks VServiceCap.usingState == 3 and stays false for our host-side ringer.
     * Return TwsInfo.isRinging() for our connected headset so start/stop and 60s auto-stop stay synced.
     */
    private fun hookFindUsingState(loader: ClassLoader) {
        runCatching {
            val cardClass = loader.loadClass("com.vivo.connect.center.view.BaseDeviceCardView")
            val method = cardClass.getDeclaredMethod("m", String::class.java)
                .apply { isAccessible = true }
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val serviceId = param.args.firstOrNull() as? String ?: return
                    if (serviceId != OriginConnectCenterPayloads.FIND_SERVICE) return
                    val card = param.thisObject ?: return
                    val device = readField(card, "I") ?: return
                    val mac = invoke(device, "getId") as? String ?: return
                    if (currentState(mac) == null) return
                    val twsInfo = invoke(device, "getTwsInfo") ?: return
                    val ringing = invoke(twsInfo, "isRinging") as? Boolean ?: return
                    param.result = ringing
                }
            })
            BridgeLog.info(TAG, "hooked BaseDeviceCardView.m for find earphone state")
        }.onFailure { BridgeLog.warn(TAG, "BaseDeviceCardView.m unavailable", it) }
    }

    /**
     * For non-vivo headsets (secondaryType != 0), TwsDeviceCardView.r0 sends vdfs_find_earphone
     * via event="InvokeToPackage" to com.vivo.findphone instead of Bluetooth's ConnectCenterObserver.
     * Intercept that dispatch here and forward it to the Bluetooth-owned FindEarphoneRinger.
     */
    private fun hookFindServiceDispatch(loader: ClassLoader) {
        runCatching {
            val callbackClass = loader.loadClass("com.vivo.cowork.callback.IResultCallback")
            var hooked = 0
            for (managerName in listOf(
                "com.vivo.connect.center.control.u",
                "com.vivo.connect.center.control.t",
            )) {
                val manager = runCatching { loader.loadClass(managerName) }.getOrNull() ?: continue
                val method = runCatching {
                    manager.getDeclaredMethod("h", String::class.java, callbackClass)
                        .apply { isAccessible = true }
                }.getOrNull() ?: continue
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val json = param.args.getOrNull(0) as? String ?: return
                        val (mac, start) = OriginConnectCenterPayloads.parseFindDispatch(json) ?: return
                        val state = currentState(mac) ?: return
                        val ctx = RuntimeSupport.currentApplication() ?: return
                        val accepted = BridgeClient.enqueueControl(
                            ctx,
                            BridgeControl(
                                mac = state.mac,
                                action = BridgeAction.FIND_EARPHONE,
                                value = if (start) 1 else 0,
                            ),
                        )
                        if (!accepted) return
                        param.args.getOrNull(1)?.let { callback ->
                            runCatching {
                                callback.javaClass.methods.firstOrNull {
                                    it.name == "onResult" && it.parameterCount == 2
                                }?.apply { isAccessible = true }?.invoke(callback, 0, "success")
                            }
                        }
                        param.result = null
                        BridgeLog.info(TAG, "find earphone dispatch ${if (start) "START" else "STOP"} for ${state.mac}")
                    }
                })
                BridgeLog.info(TAG, "hooked $managerName.h for find earphone")
                hooked++
            }
            if (hooked == 0) BridgeLog.warn(TAG, "DeviceControlManager.h unavailable on this ConnectCenter build")
        }.onFailure { BridgeLog.warn(TAG, "DeviceControlManager.h unavailable", it) }
    }

    private fun hookControlParse(loader: ClassLoader) {
        runCatching {
            val infoClass = loader.loadClass("com.vivo.connectcenter.common.bean.ControlDeviceInfo")
            val parserName = listOf("r3.z", "s3.y").firstOrNull { candidate ->
                runCatching { loader.loadClass(candidate) }.isSuccess
            } ?: error("no known TwsControlParse class for this ConnectCenter build")
            val parser = loader.loadClass(parserName)
            val method = parser.getDeclaredMethod("t", infoClass).apply { isAccessible = true }
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val info = param.args.firstOrNull() ?: return
                        val mac = invoke(info, "getId") as? String ?: return
                        val state = currentState(mac) ?: return
                        applyState(info, state)
                    }.onFailure { BridgeLog.warn(TAG, "TwsControlParse.t injection failed", it) }
                }
            })
            BridgeLog.info(TAG, "hooked $parserName.t(ControlDeviceInfo)")
        }.onFailure { BridgeLog.warn(TAG, "TwsControlParse signature unavailable", it) }
    }

    private fun hookOptionConverter(loader: ClassLoader) {
        runCatching {
            val utils = loader.loadClass("com.vivo.connect.center.utils.i")
            val optionClass = loader.loadClass("com.vivo.connect.center.model.OptionControl")
            val baseDeviceClass = loader.loadClass("com.vivo.connectcenter.common.bean.BaseDevice")
            val soundClass = loader.loadClass("com.vivo.connect.center.model.SoundItem")
            var hooked = 0
            for (name in listOf("p", "n")) {
                val method = runCatching {
                    utils.getDeclaredMethod(name, optionClass, baseDeviceClass, String::class.java)
                        .apply { isAccessible = true }
                }.getOrNull() ?: continue
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val option = param.args.getOrNull(0) ?: return
                        val device = param.args.getOrNull(1) ?: return
                        val service = param.args.getOrNull(2) as? String ?: return
                        if (service != NOISE_SERVICE) return
                        val mac = invoke(device, "getId") as? String ?: return
                        val state = currentState(mac) ?: return
                        runCatching { injectSoundItems(option, state, soundClass) }
                            .onFailure { BridgeLog.warn(TAG, "DOConverter.$name injection failed", it) }
                    }
                })
                hooked++
            }
            if (hooked > 0) BridgeLog.info(TAG, "hooked $hooked DOConverter method(s)")
        }.onFailure { BridgeLog.warn(TAG, "DOConverter unavailable", it) }
    }

    private fun injectSoundItems(option: Any, state: BridgeState, soundClass: Class<*>) {
        val existing = @Suppress("UNCHECKED_CAST") (invoke(option, "getListSounds") as? List<Any>).orEmpty()
        val soundKeys = existing.mapNotNull { invoke(it, "getSoundKey") as? String }
        val needsItems = soundKeys.isEmpty() || soundKeys.any {
            it !in setOf("key_noice_reduction", "key_transparent", "key_close")
        }
        val desired = listOf("key_noice_reduction", "key_transparent", "key_close")
        if (needsItems || existing.isEmpty()) {
            val currentKey = when (state.noiseMode) {
                NoiseMode.ANC -> "key_noice_reduction"
                NoiseMode.TRANSPARENCY -> "key_transparent"
                NoiseMode.OFF -> "key_close"
                null -> "key_close"
            }
            val ctor = soundClass.getDeclaredConstructor(
                String::class.java,
                Boolean::class.javaPrimitiveType,
                String::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
            val items = desired.mapNotNull { key ->
                noiseIconAndLabel(key)?.let { (icon, label) ->
                    ctor.newInstance(key, key == currentKey, label, icon, icon)
                }
            }
            if (items.isNotEmpty()) {
                val setter = option.javaClass.methods.firstOrNull {
                    it.name == "setListSounds" && it.parameterCount == 1
                }?.apply { isAccessible = true }
                setter?.invoke(option, items)
            }
        } else {
            existing.forEach { fillSoundItem(soundClass, it) }
            state.noiseMode?.let { applyCheckedMode(option, it) }
        }
    }

    private fun hookOptionControlManager(loader: ClassLoader) {
        val optionClass = runCatching { loader.loadClass("com.vivo.connect.center.model.OptionControl") }.getOrNull()
        val soundClass = runCatching { loader.loadClass("com.vivo.connect.center.model.SoundItem") }.getOrNull()
        if (optionClass == null || soundClass == null) return
        for (managerName in listOf(
            "com.vivo.connect.center.control.q0",
            "com.vivo.connect.center.control.s0",
            "i1.o0",
        )) {
            val manager = runCatching { loader.loadClass(managerName) }.getOrNull() ?: continue
            // Method e(String, OptionControl[, boolean]) refreshes an option after a property update.
            manager.declaredMethods.filter {
                it.name == "e" && it.parameterTypes.size in 2..3 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1] == optionClass
            }.forEach { method ->
                runCatching {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            runCatching {
                                val mac = param.args.getOrNull(0) as? String
                                val option = param.args.getOrNull(1) ?: return@runCatching
                                fillOptionControl(optionClass, soundClass, option)
                                currentState(mac.orEmpty())?.let { state ->
                                    state.noiseMode?.let { mode ->
                                        applyCheckedMode(option, mode)
                                        BridgeLog.info(TAG, "option refresh $mac -> $mode")
                                    }
                                    applyCheckedSpatial(option, state.spatialAudioMode > 0)
                                }
                            }
                        }
                    })
                }
            }
            // Method b(ArrayList) rebuilds the icon holders.
            manager.declaredMethods.filter {
                it.name == "b" && it.parameterTypes.size == 1 &&
                    List::class.java.isAssignableFrom(it.parameterTypes[0])
            }.forEach { method ->
                runCatching {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            @Suppress("UNCHECKED_CAST")
                            val list = param.args.firstOrNull() as? List<Any> ?: return
                            list.forEach { item ->
                                if (optionClass.isInstance(item)) {
                                    fillOptionControl(optionClass, soundClass, item)
                                } else {
                                    fillSoundItem(soundClass, item)
                                }
                            }
                        }
                    })
                }
            }
            // Holder binding for the real sound option rows (OriginOS 17: q0$a.b).
            val holderName = "$managerName\$a"
            runCatching { loader.loadClass(holderName) }.getOrNull()?.let { holder ->
                holder.declaredMethods.filter {
                    it.name == "b" && it.parameterCount == 2 && it.parameterTypes[0] == soundClass
                }.forEach { method ->
                    runCatching {
                        XposedBridge.hookMethod(method, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val item = param.args.getOrNull(0) ?: return
                                fillSoundItem(soundClass, item)
                            }
                        })
                    }
                }
            }
        }
        BridgeLog.info(TAG, "option manager hooks attempted")
    }

    private fun fillOptionControl(optionClass: Class<*>, soundClass: Class<*>, option: Any) {
        val items = @Suppress("UNCHECKED_CAST") (invoke(option, "getListSounds") as? List<Any>) ?: return
        val hasNoise = items.any {
            (invoke(it, "getSoundKey") as? String) in setOf("key_noice_reduction", "key_transparent", "key_close")
        }
        if (!hasNoise) return
        if ((invoke(option, "getName") as? String).isNullOrBlank()) {
            invoke(option, "setName", "降噪控制")
        }
        items.forEach { fillSoundItem(soundClass, it) }
    }

    private fun fillSoundItem(soundClass: Class<*>, item: Any) {
        runCatching {
            val key = invoke(item, "getSoundKey") as? String ?: return
            val (icon, label) = noiseIconAndLabel(key) ?: return
            val current = (invoke(item, "getImgNormal") as? Int) ?: 0
            if (icon > 0 && current <= 0) {
                invoke(item, "setImgNormal", icon)
                invoke(item, "setImgHigh", icon)
            }
            if ((invoke(item, "getText") as? String).isNullOrBlank()) {
                invoke(item, "setText", label)
            }
        }
    }

    /** The host keeps old checked flags when a property update only refreshes the same list. */
    private fun applyCheckedMode(option: Any, mode: NoiseMode) {
        val selected = NoiseMode.toOptionKey(mode)
        val items = @Suppress("UNCHECKED_CAST") (invoke(option, "getListSounds") as? List<Any>) ?: return
        val isNoiseList = items.any {
            (invoke(it, "getSoundKey") as? String) in setOf("key_noice_reduction", "key_transparent", "key_close")
        }
        if (!isNoiseList) return
        items.forEach { item ->
            val key = invoke(item, "getSoundKey") as? String ?: return@forEach
            invoke(item, "setChecked", key == selected)
        }
    }

    private fun applyCheckedSpatial(option: Any, enabled: Boolean) {
        val items = @Suppress("UNCHECKED_CAST") (invoke(option, "getListSounds") as? List<Any>) ?: return
        val keys = items.mapNotNull { invoke(it, "getSoundKey") as? String }.toSet()
        if (keys != setOf("key_open", "key_close")) return
        val selected = if (enabled) "key_open" else "key_close"
        items.forEach { item ->
            val key = invoke(item, "getSoundKey") as? String ?: return@forEach
            invoke(item, "setChecked", key == selected)
        }
    }

    private fun applyState(info: Any, state: BridgeState) {
        injectBattery(info, state)
        injectNoiseFunction(info, state)
    }

    private fun injectBattery(info: Any, state: BridgeState) {
        val loader = info.javaClass.classLoader ?: return
        val batteryClass = runCatching {
            loader.loadClass("com.vivo.connectcenter.common.bean.Battery")
        }.getOrNull() ?: return
        val battery = batteryClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val left = state.leftBattery.takeIf { it in 0..100 } ?: -1
        val right = state.rightBattery.takeIf { it in 0..100 } ?: -1
        val box = state.caseBattery.takeIf { it in 0..100 } ?: -1
        val all = listOf(left, right).filter { it >= 0 }.minOrNull() ?: -1
        invoke(battery, "setLeft", left)
        invoke(battery, "setRight", right)
        invoke(battery, "setBox", box)
        invoke(battery, "setAll", all)
        invoke(battery, "setChargingState", state.chargingFlags)
        invoke(info, "setBattery", battery)
    }

    private fun injectNoiseFunction(info: Any, state: BridgeState) {
        val mode = state.noiseMode ?: return
        val loader = info.javaClass.classLoader ?: return
        val recentClass = runCatching {
            loader.loadClass("com.vivo.connectcenter.common.bean.RecentFunction")
        }.getOrNull() ?: return
        val recent = (invoke(info, "getRecentFunction") as? Any)
            ?: recentClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val (label, option) = when (mode) {
            NoiseMode.ANC -> "降噪" to "key_noice_reduction"
            NoiseMode.TRANSPARENCY -> "通透" to "key_transparent"
            NoiseMode.OFF -> "关闭" to "key_close"
        }
        invoke(recent, "setId", NOISE_SERVICE)
        invoke(recent, "setName", label)
        invoke(recent, "setOption", option)
        val allMethod = recentClass.methods.firstOrNull {
            it.name == "setAllOptions" && it.parameterCount == 1
        } ?: return
        val values = arrayOf("key_noice_reduction", "key_transparent", "key_close")
        if (allMethod.parameterTypes[0].isArray) allMethod.invoke(recent, values)
        else allMethod.invoke(recent, values.toList())
        invoke(info, "setRecentFunction", recent)
    }

    private fun currentState(mac: String): BridgeState? {
        val context = RuntimeSupport.currentApplication()
            ?: return stateCache[mac.uppercase()]?.takeIf { it.connected }
        val fresh = BridgeClient.getState(context)
        if (fresh == null || !fresh.connected) {
            stateCache.clear()
            return null
        }
        stateCache[fresh.mac.uppercase()] = fresh
        return fresh.takeIf { it.mac.equals(mac, ignoreCase = true) }
    }

    private fun noiseIconAndLabel(key: String): Pair<Int, String>? {
        val label = when (key) {
            "key_noice_reduction" -> "降噪"
            "key_transparent" -> "通透"
            "key_close" -> "关闭"
            else -> return null
        }
        iconCache[key]?.let { return it }
        val ctx = RuntimeSupport.currentApplication() ?: return 0 to label
        if (appRef?.get() == null) appRef = WeakReference(ctx)
        val names = when (key) {
            "key_noice_reduction" -> listOf("ic_noise_reduction", "icon_noise_reduction")
            "key_transparent" -> listOf("ic_noise_trans", "ic_noise_transparent", "icon_noise_trans")
            else -> listOf("ic_noise_close", "icon_noise_close", "ic_noise_off")
        }
        var icon = 0
        for (name in names) {
            icon = ctx.resources.getIdentifier(name, "drawable", "com.vivo.connbase.connectcenter")
            if (icon != 0) break
        }
        if (icon == 0) {
            val tws = runCatching {
                ctx.packageManager.getResourcesForApplication("com.android.vivo.tws.vivotws")
            }.getOrNull()
            if (tws != null) {
                for (name in names) {
                    icon = tws.getIdentifier(name, "drawable", "com.android.vivo.tws.vivotws")
                    if (icon != 0) break
                }
            }
        }
        return (icon to label).also { iconCache[key] = it }
    }

    private fun readField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val field = runCatching { cls.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                return field.get(target)
            }
            cls = cls.superclass
        }
        return null
    }

    private fun invoke(target: Any, name: String, vararg args: Any?): Any? {
        val method = target.javaClass.methods.firstOrNull {
            it.name == name && it.parameterCount == args.size
        }?.apply { isAccessible = true } ?: return null
        return method.invoke(target, *args)
    }
}
