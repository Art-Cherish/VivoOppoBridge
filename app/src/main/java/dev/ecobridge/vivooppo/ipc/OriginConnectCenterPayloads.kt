package dev.ecobridge.vivooppo.ipc

import dev.ecobridge.vivooppo.protocol.NoiseMode
import org.json.JSONArray
import org.json.JSONObject

/** Pure JSON/list contracts used by vivo Bluetooth + ConnectCenter integration. */
object OriginConnectCenterPayloads {
    const val NOISE_SERVICE = "twsconn_noice_reduction"
    val NOISE_OPTIONS = listOf("key_noice_reduction", "key_transparent", "key_close")

    const val SPATIAL_SERVICE = "bluetooth_spatial_audio"
    val SPATIAL_OPTIONS = listOf("key_close", "key_open")

    const val FIND_SERVICE = "vdfs_find_earphone"
    val FIND_OPTIONS = listOf("key_start_ring", "key_stop_ring")

    val NOISE_SERVICES = listOf(NOISE_SERVICE)
    val ALL_SERVICES = listOf(NOISE_SERVICE, SPATIAL_SERVICE, FIND_SERVICE)
    private val MANAGED_PROPERTIES = setOf(NOISE_SERVICE, SPATIAL_SERVICE, FIND_SERVICE)

    fun batteryProperty(state: BridgeState): JSONObject? {
        if (state.leftBattery !in 0..100 && state.rightBattery !in 0..100 && state.caseBattery !in 0..100) {
            return null
        }
        val left = state.leftBattery.takeIf { it in 0..100 } ?: -1
        val right = state.rightBattery.takeIf { it in 0..100 } ?: -1
        val box = state.caseBattery.takeIf { it in 0..100 } ?: -1
        return JSONObject().apply {
            put("property", "battery")
            put("propertyName", "")
            put("earphoneType", 2)
            put("wearType", -1)
            put("chargingState", state.chargingFlags and 0x07)
            put("headsetLeft", left)
            put("headsetRight", right)
            put("headsetBox", box)
            put("headsetAll", listOf(left, right).filter { it >= 0 }.minOrNull() ?: -1)
        }
    }

    fun noiseProperty(mode: NoiseMode?): JSONObject? {
        if (mode == null) return null
        return JSONObject().apply {
            put("property", NOISE_SERVICE)
            put("propertyName", "降噪控制")
            put("option", NoiseMode.toOptionKey(mode))
        }
    }

    fun spatialProperty(spatialAudioMode: Int): JSONObject = JSONObject().apply {
        put("property", SPATIAL_SERVICE)
        put("propertyName", "空间音频")
        put("option", if (spatialAudioMode > 0) "key_open" else "key_close")
    }

    fun findProperty(ringing: Boolean): JSONObject = JSONObject().apply {
        put("property", FIND_SERVICE)
        put("propertyName", "查找")
        put("option", if (ringing) "key_start_ring" else "key_stop_ring")
    }

    /** `businessJson` consumed by ConnectCenterImpl.reportBusinessInfo. */
    fun businessJson(mac: String, property: JSONObject): String = JSONObject().apply {
        put("connections", JSONArray().put(JSONObject().apply {
            put("deviceId", mac)
            put("connectType", 1)
            put("connectState", 2)
        }))
        put("propertyChange", property)
    }.toString()

    /**
     * Bluetooth VivoBatteryHelper.reportBusinessInfo contract: only propertyChange is needed.
     * Including a foreign connections array makes the service ignore mode updates and leaves the
     * previous option highlighted in the control center.
     */
    fun propertyChangeJson(property: JSONObject): String =
        JSONObject().put("propertyChange", property).toString()

    fun propertyListJson(state: BridgeState, ringing: Boolean = false): String = JSONObject().apply {
        val properties = JSONArray()
        batteryProperty(state)?.let(properties::put)
        noiseProperty(state.noiseMode)?.let(properties::put)
        properties.put(spatialProperty(state.spatialAudioMode))
        properties.put(findProperty(ringing))
        put("propertyJson", properties)
    }.toString()

    /**
     * Keeps original non-managed items (e.g. battery) and replaces noise, spatial audio, and
     * find-earphone entries with the live bridge state.
     */
    fun mergePropertyJson(original: String?, state: BridgeState, ringing: Boolean = false): String {
        val root = runCatching { original?.let(::JSONObject) }.getOrNull() ?: JSONObject()
        val items = root.optJSONArray("propertyJson") ?: JSONArray()
        val retained = JSONArray()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            if (item.optString("property") !in MANAGED_PROPERTIES) retained.put(item)
        }
        if (batteryProperty(state)?.length() ?: 0 > 0 && !hasProperty(retained, "battery")) {
            batteryProperty(state)?.let(retained::put)
        }
        noiseProperty(state.noiseMode)?.let(retained::put)
        retained.put(spatialProperty(state.spatialAudioMode))
        retained.put(findProperty(ringing))
        root.put("propertyJson", retained)
        return root.toString()
    }

    private fun hasProperty(items: JSONArray, name: String): Boolean {
        for (i in 0 until items.length()) {
            if (items.optJSONObject(i)?.optString("property") == name) return true
        }
        return false
    }

    fun parseNoiseDispatch(json: String): Pair<String, NoiseMode>? = runCatching {
        val obj = JSONObject(json)
        if (obj.optString("serviceId") != NOISE_SERVICE) return null
        val mac = obj.optString("deviceId").trim().uppercase()
        if (mac.isEmpty()) return null
        val mode = NoiseMode.fromOptionKey(obj.optString("option")) ?: return null
        mac to mode
    }.getOrNull()

    fun parseSpatialDispatch(json: String): Pair<String, Boolean>? = runCatching {
        val obj = JSONObject(json)
        if (obj.optString("serviceId") != SPATIAL_SERVICE) return null
        val mac = obj.optString("deviceId").trim().uppercase()
        if (mac.isEmpty()) return null
        val enabled = when (obj.optString("option")) {
            "key_open" -> true
            "key_close" -> false
            else -> return null
        }
        mac to enabled
    }.getOrNull()

    fun parseFindDispatch(json: String): Pair<String, Boolean>? = runCatching {
        val obj = JSONObject(json)
        if (obj.optString("serviceId") != FIND_SERVICE) return null
        val mac = obj.optString("deviceId").trim().uppercase()
        if (mac.isEmpty()) return null
        val start = when (obj.optString("option")) {
            "key_start_ring" -> true
            "key_stop_ring" -> false
            else -> return null
        }
        mac to start
    }.getOrNull()

    /**
     * The ConnectCenter "连接/重新连接" button emits event="Connect" for the deviceId.
     * The original Bluetooth observer only calls connectAllEnabledProfiles(); because A2DP/HFP
     * stay connected after HeyMelody steals the private RFCOMM socket, that call cannot recover
     * our bridge. The hook additionally enqueues RECONNECT for the Bluetooth process.
     */
    fun parseConnectDispatch(json: String): String? = runCatching {
        val obj = JSONObject(json)
        if (obj.optString("event") != "Connect") return null
        obj.optString("deviceId").trim().uppercase().takeIf { it.isNotEmpty() }
    }.getOrNull()
}
