package dev.ecobridge.vivooppo.hook

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import dev.ecobridge.vivooppo.ipc.BridgeAction
import dev.ecobridge.vivooppo.ipc.BridgeClient
import dev.ecobridge.vivooppo.ipc.BridgeControl
import dev.ecobridge.vivooppo.ipc.BridgeState
import dev.ecobridge.vivooppo.ipc.OriginConnectCenterPayloads
import dev.ecobridge.vivooppo.protocol.NoiseMode

/**
 * Bridges the Bluetooth-owned Enco X3 snapshot into vivo's real ConnectCenter registration path.
 *
 * A ControlDeviceInfo parse hook alone cannot create a tile. The tile is created only after
 * VivoBatteryHelper binds a BluetoothDevice through ConnectCenterImpl and reports a business
 * property. This class owns that missing half: record fields, bind, reportDeviceStatus and the
 * ConnectCenterObserver support/property/dispatch endpoints.
 */
@SuppressLint("MissingPermission")
object VivoBatteryHelperBridge {
    private const val TAG = "BT-ConnectCenter"
    private const val OBSERVER =
        "com.android.bluetooth.vivo.VivoBatteryHelper\$ConnbaseConnector\$ConnectCenterObserver"
    private val helperClass = "com.android.bluetooth.vivo.VivoBatteryHelper"
    private val connectorClass = "$helperClass\$ConnbaseConnector"
    private val recordClass = "$helperClass\$DeviceBatteryRecord"

    @Volatile private var classLoader: ClassLoader? = null
    @Volatile private var unsupportedLogged = false
    @Volatile private var connectorMissingLogged = false

    fun install(loader: ClassLoader) {
        classLoader = loader
        val observer = runCatching { loader.loadClass(OBSERVER) }.getOrNull()
        if (observer == null) {
            BridgeLog.warn(TAG, "ConnectCenterObserver class unavailable; tile creation disabled")
            return
        }
        hookAfter(observer, "createSupportServiceList", String::class.java) { param ->
            val mac = param.args.getOrNull(0) as? String ?: return@hookAfter
            if (currentState(mac) == null) return@hookAfter
            param.result = ArrayList(OriginConnectCenterPayloads.ALL_SERVICES)
            BridgeLog.info(TAG, "support services requested for $mac -> noise+spatial+find")
        }
        hookAfter(observer, "createSupportOptionList", String::class.java, String::class.java) { param ->
            val mac = param.args.getOrNull(0) as? String ?: return@hookAfter
            val service = param.args.getOrNull(1) as? String
            if (currentState(mac) == null) return@hookAfter
            val options = when (service) {
                OriginConnectCenterPayloads.NOISE_SERVICE -> OriginConnectCenterPayloads.NOISE_OPTIONS
                OriginConnectCenterPayloads.SPATIAL_SERVICE -> OriginConnectCenterPayloads.SPATIAL_OPTIONS
                OriginConnectCenterPayloads.FIND_SERVICE -> OriginConnectCenterPayloads.FIND_OPTIONS
                else -> return@hookAfter
            }
            param.result = ArrayList(options)
        }
        hookAfter(observer, "createPropertyJson", String::class.java) { param ->
            val mac = param.args.getOrNull(0) as? String ?: return@hookAfter
            val state = currentState(mac) ?: return@hookAfter
            param.result = OriginConnectCenterPayloads.mergePropertyJson(
                param.result as? String,
                state,
                ringing = FindEarphoneRinger.isRinging(),
            )
        }
        hookBefore(observer, "onGetDeviceConnection", String::class.java) { param ->
            val mac = param.args.getOrNull(0) as? String ?: return@hookBefore
            if (currentState(mac) != null) return@hookBefore
            val ctx = RuntimeSupport.currentApplication()
            val stored = ctx?.let(BridgeClient::getState)
            val isOurDisconnectedTarget =
                (stored != null && !stored.connected && stored.mac.equals(mac, ignoreCase = true)) ||
                    (hasRecord(mac) && dev.ecobridge.vivooppo.config.BridgeConfig.isConfirmedMac(mac))
            if (!isOurDisconnectedTarget) return@hookBefore
            disconnect(mac)
            param.result = ""
            BridgeLog.info(TAG, "onGetDeviceConnection forced offline for $mac")
        }
        hookBefore(observer, "onServiceDispatch", String::class.java, serviceCallbackClass(loader)) { param ->
            val json = param.args.getOrNull(0) as? String ?: return@hookBefore
            val reconnectMac = OriginConnectCenterPayloads.parseConnectDispatch(json)
            if (reconnectMac != null) {
                val ctx = RuntimeSupport.currentApplication() ?: return@hookBefore
                val stored = BridgeClient.getState(ctx)
                if (stored != null && stored.mac.equals(reconnectMac, ignoreCase = true)) {
                    val accepted = BridgeClient.enqueueControl(
                        ctx,
                        BridgeControl(mac = stored.mac, action = BridgeAction.RECONNECT),
                    )
                    BridgeLog.info(TAG, "reconnect dispatch for $reconnectMac accepted=$accepted")
                }
                // Keep the original observer's connectAllEnabledProfiles()/callback running.
                return@hookBefore
            }
            val findParsed = OriginConnectCenterPayloads.parseFindDispatch(json)
            if (findParsed != null) {
                val state = currentState(findParsed.first) ?: return@hookBefore
                if (findParsed.second) {
                    FindEarphoneRinger.start { ringing ->
                        reportProperty(state.mac, OriginConnectCenterPayloads.findProperty(ringing))
                    }
                } else {
                    FindEarphoneRinger.stop(notify = false)
                    reportProperty(state.mac, OriginConnectCenterPayloads.findProperty(false))
                }
                invokeResult(param.args.getOrNull(1), 0, "success")
                param.result = null
                BridgeLog.info(TAG, "find earphone ${if (findParsed.second) "START" else "STOP"} for ${state.mac}")
                return@hookBefore
            }
            val spatialParsed = OriginConnectCenterPayloads.parseSpatialDispatch(json)
            if (spatialParsed != null) {
                val state = currentState(spatialParsed.first) ?: return@hookBefore
                val ctx = RuntimeSupport.currentApplication() ?: return@hookBefore
                val targetMode = if (!spatialParsed.second) {
                    0
                } else if (BridgeClient.getSettings(ctx).spatialHeadTracking) {
                    2
                } else {
                    1
                }
                val accepted = BridgeClient.enqueueControl(
                    ctx,
                    BridgeControl(
                        mac = state.mac,
                        action = BridgeAction.SET_SPATIAL,
                        value = targetMode,
                    ),
                )
                if (!accepted) return@hookBefore
                invokeResult(param.args.getOrNull(1), 0, "success")
                param.result = null
                BridgeLog.info(TAG, "spatial dispatch mode=$targetMode for ${state.mac}")
                return@hookBefore
            }
            val parsed = OriginConnectCenterPayloads.parseNoiseDispatch(json) ?: return@hookBefore
            val state = currentState(parsed.first) ?: return@hookBefore
            val ctx = RuntimeSupport.currentApplication() ?: return@hookBefore
            val accepted = BridgeClient.enqueueControl(
                ctx,
                BridgeControl(
                    mac = state.mac,
                    action = BridgeAction.SET_NOISE,
                    value = parsed.second.vivoWireValue,
                ),
            )
            if (!accepted) return@hookBefore
            invokeResult(param.args.getOrNull(1), 0, "success")
            param.result = null
            BridgeLog.info(TAG, "noise dispatch ${parsed.second} for ${state.mac}")
        }
        BridgeLog.info(TAG, "installed VivoBatteryHelper observer hooks")
    }

    private fun serviceCallbackClass(loader: ClassLoader): Class<*>? =
        runCatching { loader.loadClass("com.vivo.connbase.connectcenter.IServiceCallback") }.getOrNull()

    private fun hookAfter(cls: Class<*>, name: String, vararg params: Class<*>?, block: (XC_MethodHook.MethodHookParam) -> Unit) {
        val method = runCatching { cls.getDeclaredMethod(name, *params).apply { isAccessible = true } }.getOrNull()
        if (method == null) {
            BridgeLog.warn(TAG, "observer method missing: $name")
            return
        }
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) = block(param)
        })
    }

    private fun hookBefore(cls: Class<*>, name: String, vararg params: Class<*>?, block: (XC_MethodHook.MethodHookParam) -> Unit) {
        val method = runCatching { cls.getDeclaredMethod(name, *params).apply { isAccessible = true } }.getOrNull()
        if (method == null) {
            BridgeLog.warn(TAG, "observer method missing: $name")
            return
        }
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) = block(param)
        })
    }

    private fun currentState(mac: String): BridgeState? {
        val ctx = RuntimeSupport.currentApplication() ?: return null
        return BridgeClient.getState(ctx)?.takeIf {
            it.connected && it.mac.equals(mac, ignoreCase = true)
        }
    }

    /**
     * Called after each BridgeState publish. Reflection matches the actual device's fields:
     * VivoBatteryHelper.mDeviceBatteryRecordMap / mConnbaseConnector,
     * DeviceBatteryRecord.mLeftBattery etc, ConnbaseConnector.bindDevice/reportDeviceStatus.
     */
    fun publish(state: BridgeState) {
        if (!state.connected) {
            disconnect(state.mac)
            return
        }
        runCatching { publishConnected(state) }
            .onFailure { BridgeLog.warn(TAG, "VivoBatteryHelper publish failed for ${state.mac}", it) }
    }

    private fun publishConnected(state: BridgeState) {
        val loader = classLoader ?: return
        val helperType = loader.loadClass(helperClass)
        val helper = helperType.getMethod("getInstance").invoke(null) ?: return
        val adapter = field(helper, "mBluetoothAdapter") as? BluetoothAdapter
            ?: BluetoothAdapter.getDefaultAdapter()
            ?: return
        val device = adapter.getRemoteDevice(state.mac)

        val map = field(helper, "mDeviceBatteryRecordMap") as? MutableMap<BluetoothDevice, Any> ?: return
        val recordType = loader.loadClass(recordClass)
        var record = map[device]
        if (record == null) {
            val ctor = recordType.getDeclaredConstructor(helperType, BluetoothDevice::class.java)
                .apply { isAccessible = true }
            record = ctor.newInstance(helper, device)
            map[device] = record
        }

        setInt(record, recordType, "mLeftBattery", percent(state.leftBattery))
        setInt(record, recordType, "mRightBattery", percent(state.rightBattery))
        setInt(record, recordType, "mCaseBattery", percent(state.caseBattery))
        setInt(record, recordType, "mChargeStatus", state.chargingFlags and 0x07)
        setInt(record, recordType, "mWearType", 2) // in-ear TWS
        setInt(record, recordType, "mInEarStatus", -1)

        val connector = field(helper, "mConnbaseConnector") ?: run {
            if (!connectorMissingLogged) {
                connectorMissingLogged = true
                BridgeLog.warn(TAG, "VivoBatteryHelper ConnbaseConnector is null; cannot bind yet")
            }
            return
        }
        val supported = runCatching { boolField(connector, "isAirpodsSupported") }.getOrDefault(false)
        if (!supported) {
            if (!unsupportedLogged) {
                unsupportedLogged = true
                BridgeLog.warn(TAG, "ConnbaseConnector.isAirpodsSupported=false; ConnectCenter API unavailable")
            }
            return
        }

        val isBind = recordType.getDeclaredField("mIsBind").apply { isAccessible = true }
        if (!isBind.getBoolean(record)) {
            connector.javaClass.getMethod("bindDevice", BluetoothDevice::class.java).invoke(connector, device)
            isBind.setBoolean(record, true)
            BridgeLog.info(TAG, "bindDevice requested for ${state.mac} supported=$supported")
        }
        connector.javaClass
            .getMethod("reportDeviceStatus", BluetoothDevice::class.java, Boolean::class.javaPrimitiveType)
            .invoke(connector, device, true)

        // Original reportDeviceStatus sends battery. Noise & spatial audio are separate propertyChange items.
        OriginConnectCenterPayloads.noiseProperty(state.noiseMode)?.let { property ->
            reportPropertyOnConnector(connector, state.mac, property)
        }
        reportPropertyOnConnector(
            connector,
            state.mac,
            OriginConnectCenterPayloads.spatialProperty(state.spatialAudioMode),
        )
    }

    fun reportFindState(mac: String, ringing: Boolean) {
        reportProperty(mac, OriginConnectCenterPayloads.findProperty(ringing))
    }

    private fun reportProperty(mac: String, property: org.json.JSONObject) {
        runCatching {
            val loader = classLoader ?: return
            val helperType = loader.loadClass(helperClass)
            val helper = helperType.getMethod("getInstance").invoke(null) ?: return
            val connector = field(helper, "mConnbaseConnector") ?: return
            reportPropertyOnConnector(connector, mac, property)
        }
    }

    private fun reportPropertyOnConnector(connector: Any, mac: String, property: org.json.JSONObject) {
        val api = field(connector, "mConnectCenterApi") ?: return
        val business = OriginConnectCenterPayloads.propertyChangeJson(property)
        val report = api.javaClass.methods.firstOrNull {
            it.name == "reportBusinessInfo" && it.parameterCount == 3 &&
                it.parameterTypes[0] == String::class.java && it.parameterTypes[1] == String::class.java
        }?.apply { isAccessible = true } ?: return
        report.invoke(api, mac, business, null)
    }

    fun hasRecord(mac: String): Boolean = runCatching {
        val loader = classLoader ?: return false
        val helperType = loader.loadClass(helperClass)
        val helper = helperType.getMethod("getInstance").invoke(null) ?: return false
        @Suppress("UNCHECKED_CAST")
        val map = field(helper, "mDeviceBatteryRecordMap") as? Map<BluetoothDevice, Any> ?: return false
        map.keys.any { it.address.equals(mac, ignoreCase = true) }
    }.getOrDefault(false)

    private fun disconnect(mac: String) {
        FindEarphoneRinger.stop(notify = false)
        runCatching {
            val loader = classLoader ?: return
            val helperType = loader.loadClass(helperClass)
            val helper = helperType.getMethod("getInstance").invoke(null) ?: return
            val adapter = (field(helper, "mBluetoothAdapter") as? BluetoothAdapter)
                ?: BluetoothAdapter.getDefaultAdapter()
            @Suppress("UNCHECKED_CAST")
            val map = field(helper, "mDeviceBatteryRecordMap") as? MutableMap<BluetoothDevice, Any>
            val normalized = mac.trim().uppercase()
            val device = map?.keys?.firstOrNull { it.address.equals(normalized, ignoreCase = true) }
                ?: adapter?.getRemoteDevice(normalized)
                ?: return
            val record = map?.get(device)
            if (record != null) {
                val recordType = loader.loadClass(recordClass)
                runCatching { setInt(record, recordType, "mLeftBattery", -1) }
                runCatching { setInt(record, recordType, "mRightBattery", -1) }
                runCatching { setInt(record, recordType, "mCaseBattery", -1) }
                runCatching { setInt(record, recordType, "mChargeStatus", 0) }
                runCatching {
                    recordType.getDeclaredField("mIsBind").apply { isAccessible = true }.setBoolean(record, false)
                }
            }
            val connector = field(helper, "mConnbaseConnector")
            if (connector != null) {
                // Ensure reportDeviceStatus(device, false) emits a valid usingState.serviceId
                // even after com.android.bluetooth restarted (matching VivoBatteryHelper smali).
                @Suppress("UNCHECKED_CAST")
                val lastServiceMap = runCatching {
                    field(connector, "mDeviceLastServiceId") as? MutableMap<String, String>
                }.getOrNull()
                val deviceKey = device.address.uppercase()
                if (lastServiceMap != null && !lastServiceMap.containsKey(deviceKey)) {
                    lastServiceMap[deviceKey] = "connect_center_headset_using"
                }
                connector.javaClass
                    .getMethod("reportDeviceStatus", BluetoothDevice::class.java, Boolean::class.javaPrimitiveType)
                    .invoke(connector, device, false)
                lastServiceMap?.remove(deviceKey)
            }
            map?.remove(device)
            BridgeLog.info(TAG, "reportDeviceStatus(false) for $normalized (hadRecord=${record != null})")
        }.onFailure { BridgeLog.warn(TAG, "VivoBatteryHelper disconnect failed for $mac", it) }
    }

    private fun percent(value: Int): Int = if (value in 0..100) value else -1

    private fun field(instance: Any, name: String): Any? =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)

    private fun boolField(instance: Any, name: String): Boolean =
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.getBoolean(instance)

    private fun setInt(record: Any, type: Class<*>, name: String, value: Int) {
        type.getDeclaredField(name).apply { isAccessible = true }.setInt(record, value)
    }

    private fun invokeResult(callback: Any?, code: Int, message: String) {
        if (callback == null) return
        callback.javaClass.methods.firstOrNull {
            it.name == "onResult" && it.parameterCount == 2
        }?.apply { isAccessible = true }?.invoke(callback, code, message)
    }
}
