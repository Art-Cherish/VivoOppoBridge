package dev.ecobridge.vivooppo.hook

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.ecobridge.vivooppo.config.BridgeConfig
import dev.ecobridge.vivooppo.ipc.BridgeAction
import dev.ecobridge.vivooppo.ipc.BridgeClient
import dev.ecobridge.vivooppo.ipc.BridgeControl
import dev.ecobridge.vivooppo.ipc.BridgeProvider
import dev.ecobridge.vivooppo.ipc.BridgeState
import dev.ecobridge.vivooppo.protocol.NoiseMode
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Hooks the vivo TWS detail service (`com.android.vivo.tws.vivotws`) so native status JSON and
 * setting/action endpoints are answered from the bridge snapshot. Q&A keys and the adapter push
 * path are ported from OriginPods' OriginOS 6/7 compatibility layer; unknown versions stay inert.
 */
object VivoTwsBridgeHook {
    private const val TAG = "VivoTws"
    private const val NOISE_SERVICE = "twsconn_noice_reduction"
    private val main = Handler(Looper.getMainLooper())
    private val requestMeta = Collections.synchronizedMap(
        WeakHashMap<Any, RequestMeta>(),
    )

    private data class RequestMeta(val command: String, val mac: String, val param: String)
    @Volatile private var capturedModel: Int = 0
    @Volatile private var adapterService: WeakReference<Any>? = null
    @Volatile private var stateReceiver: BroadcastReceiver? = null
    @Volatile private var pendingState: BridgeState? = null
    @Volatile private var pushWarned = false
    @Volatile private var receiverAttempts = 0
    @Volatile private var cachedContext: Context? = null

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        BridgeLog.info(TAG, "loading")
        hookTwsConfigClient(lpparam.classLoader)
        hookVivoBluetoothUtils(lpparam.classLoader)
        hookHomeBean(lpparam.classLoader)
        hookPresenterModel(lpparam.classLoader)
        hookVipcRouter(lpparam.classLoader)
        hookConnectionService(lpparam.classLoader)
        hookVivoAdapterService(lpparam.classLoader)
        hookConnectCenterObserver(lpparam.classLoader)
        main.postDelayed({ ensureReceiver(context()) }, 1200L)
    }

    private fun context(): Context? {
        cachedContext?.let { return it }
        val app = RuntimeSupport.currentApplication() ?: return null
        cachedContext = app.applicationContext
        BridgeLog.bind(app)
        return cachedContext
    }

    private fun currentState(mac: String?): BridgeState? {
        val ctx = context() ?: return null
        val state = BridgeClient.getState(ctx) ?: return null
        if (!state.connected) return null
        if (!mac.isNullOrEmpty() && !state.mac.equals(mac, ignoreCase = true)) return null
        return state
    }

    private fun isTargetName(name: String?): Boolean = BridgeConfig.isEncoX3Name(name)

    private fun isTargetDevice(device: BluetoothDevice?): Boolean {
        val settings = context()?.let(BridgeClient::getSettings) ?: return false
        return BridgeConfig.isTargetEncoDevice(device, null, settings, allowCached = true)
    }

    private fun isSupportedMac(mac: String?): Boolean {
        if (mac.isNullOrEmpty()) return false
        if (currentState(mac) != null) return true
        val device = runCatching { BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(mac) }.getOrNull()
        return isTargetDevice(device)
    }

    private fun hookTwsConfigClient(loader: ClassLoader) {
        runCatching {
            val cls = loader.loadClass("com.vivo.config.TwsConfigClient\$EARBUD")
            val method = cls.getDeclaredMethod("getConfigByDeviceName", String::class.java)
                .apply { isAccessible = true }
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.result != null) return
                    val name = param.args.getOrNull(0) as? String ?: return
                    if (!isTargetName(name)) return
                    runCatching { param.result = method.invoke(null, "vivo TWS 4") }
                }
            })
            BridgeLog.info(TAG, "hooked TwsConfigClient.EARBUD.getConfigByDeviceName")
        }.onFailure { BridgeLog.warn(TAG, "TwsConfigClient unavailable", it) }
    }

    private fun hookVivoBluetoothUtils(loader: ClassLoader) {
        val cls = runCatching { loader.loadClass("or.g") }.getOrNull() ?: return
        cls.declaredMethods.filter {
            it.name in setOf("d", "e") && it.parameterCount == 1 &&
                it.parameterTypes[0] == BluetoothDevice::class.java
        }.forEach { method ->
            runCatching {
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.result == true) return
                        val device = param.args.getOrNull(0) as? BluetoothDevice ?: return
                        if (isTargetDevice(device)) param.result = true
                    }
                })
            }
        }
        BridgeLog.info(TAG, "hooked VivoBluetoothUtils d/e")
    }

    private fun hookHomeBean(loader: ClassLoader) {
        runCatching {
            val cls = loader.loadClass("com.vivo.tws.settings.home.bean.HomeDeviceBean")
            val isConnected = cls.getDeclaredMethod("isConnected").apply { isAccessible = true }
            val getDevice = cls.getDeclaredMethod("getDevice").apply { isAccessible = true }
            XposedBridge.hookMethod(isConnected, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.result == true) return
                    val device = runCatching { getDevice.invoke(param.thisObject) as? BluetoothDevice }.getOrNull()
                    if (device != null && currentState(device.address) != null) param.result = true
                }
            })
        }
    }

    private fun hookPresenterModel(loader: ClassLoader) {
        val cls = runCatching { loader.loadClass("hp.z") }.getOrNull() ?: return
        val cfgClass = runCatching {
            loader.loadClass("com.vivo.commonbase.bean.TwsConfig\$TwsConfigBean")
        }.getOrNull() ?: return
        val method = cls.declaredMethods.firstOrNull {
            it.name == "b0" && it.parameterCount == 1 && it.parameterTypes[0] == cfgClass
        } ?: return
        runCatching {
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cfg = param.args.getOrNull(0) ?: return
                    val model = invokeAny(cfg, "getModel") as? Int ?: return
                    if (model != 0) capturedModel = model
                }
            })
        }
    }

    private fun hookVipcRouter(loader: ClassLoader) {
        val vipc = runCatching { loader.loadClass("as.c") }.getOrNull() ?: return
        val requestClass = runCatching { loader.loadClass("com.vivo.vipc.databus.request.Request") }.getOrNull()
            ?: return
        val callbackClass = runCatching { loader.loadClass("as.a") }.getOrNull() ?: return
        for (name in listOf("a", "b")) {
            val method = vipc.declaredMethods.firstOrNull {
                it.name == name && it.parameterCount == 4 &&
                    it.parameterTypes.all { p -> p == String::class.java }
            } ?: continue
            runCatching {
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val provider = param.args[0] as? String ?: return
                        val command = param.args[1] as? String ?: return
                        val mac = param.args[2] as? String ?: return
                        val value = param.args[3] as? String ?: ""
                        val target = currentState(mac) != null || isSupportedMac(mac)
                        if (param.result == null && provider == "config_feature" &&
                            command == "get_config_by_name" && (target || isTargetName(value))
                        ) {
                            runCatching { param.result = method.invoke(null, provider, command, mac, "vivo TWS 4") }
                        }
                        val request = param.result
                        if (request != null) requestMeta[request] = RequestMeta(command, mac, value)
                    }
                })
            }
        }
        val intercept = vipc.declaredMethods.firstOrNull {
            it.name == "c" && it.parameterCount == 2 &&
                it.parameterTypes[0] == requestClass && it.parameterTypes[1] == callbackClass
        }
        if (intercept != null) {
            runCatching {
                XposedBridge.hookMethod(intercept, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val request = param.args.getOrNull(0) ?: return
                        val meta = requestMeta.remove(request) ?: return
                        val state = currentState(meta.mac) ?: return
                        val handled = handleVipcCommand(meta.command, meta.param, state) ?: return
                        invokeAny(param.args.getOrNull(1), "onResponse", handled)
                        param.result = null
                    }
                })
            }
            BridgeLog.info(TAG, "hooked VipcHelper command responses")
        } else {
            BridgeLog.warn(TAG, "VipcHelper.c signature not found")
        }
    }

    private fun handleVipcCommand(command: String, param: String, state: BridgeState): String? =
        when (command) {
            "get_earbud_status" -> JSONObject().apply {
                put("left_battery", state.leftBattery)
                put("right_battery", state.rightBattery)
                put("box_battery", state.caseBattery)
                put("charge_state", state.chargingFlags)
                put("ear_state", 0x0C)
                put("is_info_from_earbud", true)
                put("attr", JSONObject().put("model", resolveVivoModelId()))
            }.toString()
            "get_settings" -> JSONObject().apply {
                val (noiseConfig, reduceModel) = when (state.noiseMode) {
                    NoiseMode.OFF -> 1 to 0
                    NoiseMode.TRANSPARENCY -> 3 to 0
                    NoiseMode.ANC -> 2 to 2
                    null -> 1 to 0
                }
                put("noise_mode_config", noiseConfig)
                put("reduce_noise_model_config", reduceModel)
                put("attr", JSONObject().put("model", resolveVivoModelId()))
            }.toString()
            "get_connection_state" -> if (state.connected) "1" else "0"
            "set_noise_mode" -> {
                val mode = parseNoiseParameter(param) ?: return "-1"
                if (enqueue(state, BridgeAction.SET_NOISE, mode.vivoWireValue)) "0" else "-1"
            }
            "set_low_latency_gaming" -> {
                if (enqueue(state, BridgeAction.SET_GAME, if (param == "1") 1 else 0)) "0" else "-1"
            }
            else -> null
        }

    private fun parseNoiseParameter(param: String): NoiseMode? {
        val parts = param.split(',').mapNotNull { it.trim().toIntOrNull() }
        return when (parts.getOrNull(0)) {
            1 -> NoiseMode.OFF
            3 -> NoiseMode.TRANSPARENCY
            2 -> NoiseMode.ANC
            else -> null
        }
    }

    private fun enqueue(state: BridgeState, action: BridgeAction, value: Int): Boolean {
        val ctx = context() ?: return false
        return BridgeClient.enqueueControl(ctx, BridgeControl(mac = state.mac, action = action, value = value))
    }

    private fun resolveVivoModelId(): Int {
        if (capturedModel != 0) return capturedModel
        return runCatching {
            val cls = context()?.classLoader?.loadClass("com.vivo.config.TwsConfigClient\$EARBUD")
                ?: Class.forName("com.vivo.config.TwsConfigClient\$EARBUD")
            val config = cls.getDeclaredMethod("getConfigByDeviceName", String::class.java)
                .apply { isAccessible = true }.invoke(null, "vivo TWS 4")
            (invokeAny(config ?: return@runCatching 0, "getModel") as? Int) ?: 0
        }.getOrDefault(0).also { if (it != 0) capturedModel = it }
    }

    private fun hookConnectionService(loader: ClassLoader) {
        val cls = runCatching { loader.loadClass("com.vivo.tws.conn.bean.ConnectionService") }.getOrNull() ?: return
        val isConnected = runCatching { cls.getDeclaredMethod("isConnected", String::class.java) }.getOrNull()
        if (isConnected != null) {
            runCatching {
                XposedBridge.hookMethod(isConnected, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.result == true) return
                        if (currentState(param.args.getOrNull(0) as? String) != null) param.result = true
                    }
                })
            }
        }
        val getConnection = runCatching { cls.getDeclaredMethod("getConnection", String::class.java) }.getOrNull()
            ?: return
        val updateConnected = runCatching {
            cls.getDeclaredMethod("updateConnected", String::class.java, Boolean::class.javaPrimitiveType)
        }.getOrNull()
        val reentry = ThreadLocal<Boolean>()
        runCatching {
            XposedBridge.hookMethod(getConnection, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.result != null || reentry.get() == true) return
                    val mac = param.args.getOrNull(0) as? String ?: return
                    if (currentState(mac) == null || updateConnected == null) return
                    try {
                        reentry.set(true)
                        updateConnected.invoke(param.thisObject, mac, true)
                        param.result = getConnection.invoke(param.thisObject, mac)
                    } catch (t: Throwable) {
                        BridgeLog.warn(TAG, "ConnectionService.getConnection fallback failed", t)
                    } finally {
                        reentry.set(false)
                    }
                }
            })
        }
    }

    private fun hookVivoAdapterService(loader: ClassLoader) {
        val cls = runCatching {
            loader.loadClass("com.android.vivo.tws.vivotws.service.VivoAdapterService")
        }.getOrNull() ?: return
        val onCreate = runCatching { cls.getDeclaredMethod("onCreate") }.getOrNull() ?: return
        runCatching {
            XposedBridge.hookMethod(onCreate, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val service = param.thisObject ?: return
                    adapterService = WeakReference(service)
                    val ctx = service as? Context
                    if (ctx != null) {
                        cachedContext = ctx.applicationContext
                        ensureReceiver(ctx.applicationContext)
                    }
                    val initial = pendingState ?: context()?.let(BridgeClient::getState)
                    if (initial != null && initial.connected) pushState(service, initial)
                }
            })
        }
    }

    private fun ensureReceiver(ctx: Context?) {
        if (stateReceiver != null) return
        if (ctx == null) {
            if (++receiverAttempts <= 6) main.postDelayed({ ensureReceiver(context()) }, 900L)
            return
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != BridgeProvider.ACTION_STATE) return
                val state = BridgeState.fromJson(intent.getStringExtra("json")) ?: return
                pendingState = state
                adapterService?.get()?.let { pushState(it, state) }
            }
        }
        runCatching {
            val filter = IntentFilter(BridgeProvider.ACTION_STATE)
            ctx.registerReceiver(receiver, filter, null, main, Context.RECEIVER_EXPORTED)
            stateReceiver = receiver
            BridgeLog.info(TAG, "state push receiver ready")
        }.onFailure { BridgeLog.warn(TAG, "state receiver registration failed", it) }
    }

    private fun pushState(service: Any, state: BridgeState) {
        if (!state.connected) return
        runCatching {
            val hub = field(service, "h") ?: return
            val client = field(hub, "a") ?: return
            val push = client.javaClass.declaredMethods.firstOrNull {
                it.name == "F" && it.parameterCount == 2 &&
                    it.parameterTypes[0] == String::class.java && it.parameterTypes[1] == String::class.java
            }?.apply { isAccessible = true } ?: return
            buildBatteryProperty(state)?.let { property ->
                push.invoke(client, state.mac, businessJson(state.mac, property))
            }
            buildNoiseProperty(state)?.let { property ->
                push.invoke(client, state.mac, businessJson(state.mac, property))
            }
        }.onFailure {
            if (!pushWarned) {
                pushWarned = true
                BridgeLog.warn(TAG, "ConnectCenter live push unavailable", it)
            }
        }
    }

    private fun businessJson(mac: String, property: JSONObject): String = JSONObject().apply {
        put("connections", JSONArray().put(JSONObject().apply {
            put("deviceId", mac)
            put("connectType", 1)
            put("connectState", 2)
        }))
        put("propertyChange", property)
    }.toString()

    private fun buildBatteryProperty(state: BridgeState): JSONObject? {
        if (state.leftBattery < 0 && state.rightBattery < 0 && state.caseBattery < 0) return null
        return JSONObject().apply {
            put("property", "battery")
            put("propertyName", "")
            put("headsetLeft", state.leftBattery)
            put("headsetRight", state.rightBattery)
            put("headsetBox", state.caseBattery)
            put("headsetAll", listOf(state.leftBattery, state.rightBattery).filter { it >= 0 }.minOrNull() ?: -1)
            put("chargingState", state.chargingFlags)
            put("earphoneType", 2)
            put("wearType", -1)
        }
    }

    private fun buildNoiseProperty(state: BridgeState): JSONObject? {
        val option = NoiseMode.toOptionKey(state.noiseMode ?: return null)
        return JSONObject().apply {
            put("property", NOISE_SERVICE)
            put("propertyName", "降噪控制")
            put("option", option)
        }
    }

    private fun hookConnectCenterObserver(loader: ClassLoader) {
        val observer = runCatching { loader.loadClass("pm.a") }.getOrNull() ?: return
        val callback = runCatching { loader.loadClass("com.vivo.connbase.connectcenter.b0") }.getOrNull()
        val u = observer.declaredMethods.firstOrNull {
            it.name == "u" && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
        }
        if (u != null) runCatching {
            XposedBridge.hookMethod(u, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (currentState(param.args.getOrNull(0) as? String) != null) {
                        param.result = arrayListOf("battery", NOISE_SERVICE)
                    }
                }
            })
        }
        val t = observer.declaredMethods.firstOrNull {
            it.name == "t" && it.parameterCount == 2 &&
                it.parameterTypes[0] == String::class.java && it.parameterTypes[1] == String::class.java
        }
        if (t != null) runCatching {
            XposedBridge.hookMethod(t, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.args.getOrNull(1) != NOISE_SERVICE) return
                    if (currentState(param.args.getOrNull(0) as? String) != null) {
                        param.result = arrayListOf("anc", "off", "transparency")
                    }
                }
            })
        }
        val r = observer.declaredMethods.firstOrNull {
            it.name == "r" && it.parameterCount == 1 && it.parameterTypes[0] == String::class.java
        }
        if (r != null) runCatching {
            XposedBridge.hookMethod(r, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val state = currentState(param.args.getOrNull(0) as? String) ?: return
                    param.result = buildPropertyListJson(state)
                }
            })
        }
        val s = observer.declaredMethods.firstOrNull {
            it.name == "s" && it.parameterCount == 2 &&
                it.parameterTypes[0] == String::class.java && callback != null && it.parameterTypes[1] == callback
        }
        if (s != null) runCatching {
            XposedBridge.hookMethod(s, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val json = param.args.getOrNull(0) as? String ?: return
                    if (!forwardAction(json)) return
                    val cb = param.args.getOrNull(1)
                    if (invokeAny(cb, "b", 0, "") == null) invokeAny(cb, "onResult", 0, "")
                    param.result = null
                }
            })
        }
        BridgeLog.info(TAG, "ConnectCenter observer hooks attempted")
    }

    private fun forwardAction(json: String): Boolean = runCatching {
        val obj = JSONObject(json)
        if (obj.optString("serviceId") != NOISE_SERVICE) return false
        val mac = obj.optString("deviceId")
        val state = currentState(mac) ?: return false
        val mode = NoiseMode.fromOptionKey(obj.optString("option")) ?: return false
        enqueue(state, BridgeAction.SET_NOISE, mode.vivoWireValue)
    }.getOrDefault(false)

    private fun buildPropertyListJson(state: BridgeState): String {
        val array = JSONArray()
        buildBatteryProperty(state)?.let(array::put)
        buildNoiseProperty(state)?.let(array::put)
        return JSONObject().put("propertyJson", array).toString()
    }

    private fun field(instance: Any, name: String): Any? =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)

    private fun invokeAny(target: Any?, name: String, vararg args: Any?): Any? {
        if (target == null) return null
        val method = target.javaClass.methods.firstOrNull {
            it.name == name && it.parameterCount == args.size
        }?.apply { isAccessible = true } ?: return null
        return method.invoke(target, *args)
    }
}
