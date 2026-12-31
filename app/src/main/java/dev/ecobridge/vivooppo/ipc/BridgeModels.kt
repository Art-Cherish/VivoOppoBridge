package dev.ecobridge.vivooppo.ipc

import dev.ecobridge.vivooppo.protocol.NoiseMode
import org.json.JSONArray
import org.json.JSONObject

data class BridgeSettings(
    val targetMac: String = "",
    val matchByName: Boolean = true,
    val spoofModelName: String = "vivo TWS 4",
    val spatialHeadTracking: Boolean = true,
    val verboseLogging: Boolean = true,
    val enabled: Boolean = true,
    val connectionPopupEnabled: Boolean = true,
) {
    fun toJson(): String = JSONObject().apply {
        put("targetMac", targetMac.trim().uppercase())
        put("matchByName", matchByName)
        put("spoofModelName", spoofModelName.ifBlank { "vivo TWS 4" })
        put("spatialHeadTracking", spatialHeadTracking)
        put("verboseLogging", verboseLogging)
        put("enabled", enabled)
        put("connectionPopupEnabled", connectionPopupEnabled)
    }.toString()

    companion object {
        fun fromJson(raw: String?): BridgeSettings = runCatching {
            if (raw.isNullOrBlank()) BridgeSettings() else {
                val o = JSONObject(raw)
                BridgeSettings(
                    targetMac = o.optString("targetMac", "").trim().uppercase(),
                    matchByName = o.optBoolean("matchByName", true),
                    spoofModelName = o.optString("spoofModelName", "vivo TWS 4").ifBlank { "vivo TWS 4" },
                    spatialHeadTracking = o.optBoolean("spatialHeadTracking", true),
                    verboseLogging = o.optBoolean("verboseLogging", true),
                    enabled = o.optBoolean("enabled", true),
                    connectionPopupEnabled = o.optBoolean("connectionPopupEnabled", true),
                )
            }
        }.getOrDefault(BridgeSettings())
    }
}

data class BridgeState(
    val mac: String = "",
    val name: String = "",
    val leftBattery: Int = -1,
    val rightBattery: Int = -1,
    val caseBattery: Int = -1,
    val chargingFlags: Int = 0,
    val noiseMode: NoiseMode? = null,
    val spatialAudioMode: Int = 0,
    val gameModeEnabled: Boolean? = null,
    val hiResEnabled: Boolean? = null,
    val a2dpCodec: A2dpCodecSnapshot? = null,
    val connected: Boolean = false,
    val transport: String = "IDLE",
    val updatedAt: Long = 0L,
    val protocolRevision: Int = 1,
) {
    fun toJson(): String = JSONObject().apply {
        put("mac", mac)
        put("name", name)
        put("leftBattery", leftBattery)
        put("rightBattery", rightBattery)
        put("caseBattery", caseBattery)
        put("chargingFlags", chargingFlags)
        put("noiseMode", noiseMode?.name ?: JSONObject.NULL)
        put("spatialAudioMode", spatialAudioMode)
        put("gameModeEnabled", gameModeEnabled ?: JSONObject.NULL)
        put("hiResEnabled", hiResEnabled ?: JSONObject.NULL)
        put("a2dpCodec", a2dpCodec?.toJson() ?: JSONObject.NULL)
        put("connected", connected)
        put("transport", transport)
        put("updatedAt", updatedAt)
        put("protocolRevision", protocolRevision)
    }.toString()

    companion object {
        fun fromJson(raw: String?): BridgeState? = runCatching {
            if (raw.isNullOrBlank()) return null
            val o = JSONObject(raw)
            BridgeState(
                mac = o.optString("mac", ""),
                name = o.optString("name", ""),
                leftBattery = o.optInt("leftBattery", -1),
                rightBattery = o.optInt("rightBattery", -1),
                caseBattery = o.optInt("caseBattery", -1),
                chargingFlags = o.optInt("chargingFlags", 0),
                noiseMode = if (o.isNull("noiseMode")) null else NoiseMode.entries.firstOrNull { it.name == o.optString("noiseMode") },
                spatialAudioMode = o.optInt("spatialAudioMode", 0),
                gameModeEnabled = if (o.isNull("gameModeEnabled")) null else o.optBoolean("gameModeEnabled"),
                hiResEnabled = if (o.isNull("hiResEnabled")) null else o.optBoolean("hiResEnabled"),
                a2dpCodec = if (o.isNull("a2dpCodec")) null else A2dpCodecSnapshot.fromJson(o.optJSONObject("a2dpCodec")),
                connected = o.optBoolean("connected", false),
                transport = o.optString("transport", "IDLE"),
                updatedAt = o.optLong("updatedAt", 0L),
                protocolRevision = o.optInt("protocolRevision", 1),
            )
        }.getOrNull()
    }
}

enum class BridgeAction {
    SET_NOISE,
    SET_SPATIAL,
    SET_GAME,
    SET_HI_RES,
    SET_A2DP_CODEC,
    A2DP_RECONNECT,
    REFRESH,
    RECONNECT,
    FIND_EARPHONE,
}

data class BridgeControl(
    val id: String = java.util.UUID.randomUUID().toString(),
    val mac: String = "",
    val action: BridgeAction,
    val value: Int = 0,
    val payload: String = "",
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("mac", mac)
        put("action", action.name)
        put("value", value)
        put("payload", payload)
        put("createdAt", createdAt)
    }
}

internal fun parseControl(o: JSONObject): BridgeControl? = runCatching {
    BridgeControl(
        id = o.getString("id"),
        mac = o.optString("mac", ""),
        action = BridgeAction.valueOf(o.getString("action")),
        value = o.optInt("value", 0),
        payload = o.optString("payload", ""),
        createdAt = o.optLong("createdAt", 0L),
    )
}.getOrNull()

internal fun bridgeArray(raw: String?): MutableList<JSONObject> {
    val out = ArrayList<JSONObject>()
    if (raw.isNullOrBlank()) return out
    runCatching {
        val array = JSONArray(raw)
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let(out::add)
        }
    }
    return out
}
