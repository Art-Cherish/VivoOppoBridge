package dev.ecobridge.vivooppo.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar

/** Protocol-independent noise modes used by the bridge state and both wire formats. */
enum class NoiseMode(val vivoWireValue: Int) {
    ANC(0x00),
    OFF(0x01),
    TRANSPARENCY(0x02);

    companion object {
        fun fromVivoWire(value: Int): NoiseMode? = entries.firstOrNull { it.vivoWireValue == value }
        fun fromOptionKey(key: String?): NoiseMode? = when (key) {
            "key_noice_reduction", "anc" -> ANC
            "key_close", "off" -> OFF
            "key_transparent", "transparency" -> TRANSPARENCY
            else -> null
        }

        fun toOptionKey(mode: NoiseMode): String = when (mode) {
            ANC -> "key_noice_reduction"
            OFF -> "key_close"
            TRANSPARENCY -> "key_transparent"
        }
    }
}

data class BatteryReading(val percent: Int, val charging: Boolean)
data class OppoBatteryState(
    val left: BatteryReading? = null,
    val right: BatteryReading? = null,
    val case: BatteryReading? = null,
)
data class OppoAncState(val primary: Int, val secondary: Int? = null)

/**
 * Byte codecs for vivo GAIA (RFCOMM 0837) and OPPO OPO (RFCOMM 079a).
 *
 * These methods are deliberately free of Android imports so the complete wire contract can be
 * exercised by local JVM tests. Reference evidence is collected in docs/PROTOCOL.md.
 */
object GaiaOppoCodec {
    const val VIVO_VENDOR_GAIA = 0x000A
    const val VIVO_VENDOR_PRIVATE = 0x001B

    const val VIVO_CMD_HANDSHAKE_REQ = 0x0300
    const val VIVO_CMD_HANDSHAKE_RESP = 0x8300
    const val VIVO_CMD_BATTERY_QUERY = 0x0207
    const val VIVO_CMD_BATTERY_RESP = 0x8207
    const val VIVO_CMD_ANC_QUERY = 0x0230
    const val VIVO_CMD_ANC_RESP = 0x8230
    const val VIVO_CMD_ANC_SET = 0x0130
    const val VIVO_CMD_ANC_SET_ACK = 0x8130
    const val VIVO_CMD_TIME_SYNC_RESP = 0x0509
    const val VIVO_CMD_MULTI_CONN_QUERY = 0x0249

    const val OPPO_CMD_BATTERY_QUERY = 0x0106
    const val OPPO_CMD_BATTERY_RESP = 0x8106
    const val OPPO_CMD_PRODUCT_ID_QUERY = 0x0103
    const val OPPO_CMD_PRODUCT_ID_RESP = 0x8103
    const val OPPO_CMD_COLOR_QUERY = 0x010B
    const val OPPO_CMD_ANC_QUERY = 0x010C
    const val OPPO_CMD_ANC_RESP = 0x810C
    const val OPPO_CMD_BATCH_WAKE_QUERY = 0x010D
    const val OPPO_CMD_BATCH_WAKE_RESP = 0x810D
    const val OPPO_CMD_NOTIFY_IDS_QUERY = 0x0200
    const val OPPO_CMD_NOTIFY_IDS_RESP = 0x8200
    const val OPPO_CMD_ACTIVE_REPORT = 0x0204
    const val OPPO_CMD_NOTIFY_SUBSCRIBE = 0x0205
    const val OPPO_CMD_GAME_MODE_SET = 0x0403
    const val OPPO_CMD_GAME_MODE_SET_ACK = 0x8403
    const val OPPO_CMD_ANC_SET = 0x0404
    const val OPPO_CMD_ANC_SET_ACK = 0x8404
    const val OPPO_CMD_SPATIAL_SET = 0x0422
    const val OPPO_CMD_SPATIAL_SET_ACK = 0x8422
    const val OPPO_CMD_SPATIAL_NOTIFY = 0x0510

    const val OPPO_FEATURE_IN_EAR = 0x04
    const val OPPO_FEATURE_GAME_MODE = 0x05
    const val OPPO_FEATURE_DUAL_CONN = 0x11
    const val OPPO_FEATURE_HI_RES = 0x18
    const val OPPO_FEATURE_WIND_NOISE = 0x1A
    const val OPPO_BATCH_QUERY_PAYLOAD_SIZE = 4

    /** Observed OPPO Enco wake/status query used by the existing GAIA relay path. */
    val OPPO_FIXED_BATCH_WAKE_PACKET = byteArrayOf(
        0xAA.toByte(), 0x13, 0x00, 0x00, 0x0D, 0x01, 0x00, 0x0C, 0x00,
        0x0B, 0x05, 0x04, 0x0B, 0x11, 0x13, 0x18, 0x06, 0x1B, 0x1C, 0x27, 0x28,
    )

    data class GaiaFrame(
        val version: Int,
        val flags: Int,
        val vendor: Int,
        val command: Int,
        val payload: ByteArray,
    )

    data class OppoFrame(
        val command: Int,
        val sequence: Int,
        val payload: ByteArray,
    )

    data class OppoStatusMap(val values: Map<Int, Boolean>)

    /** OPPO frame: AA | TotalLen(7+N) | 00 00 | Command LE | Seq | PayloadLen LE | Payload. */
    fun buildOppoFrame(
        command: Int,
        payload: ByteArray = byteArrayOf(),
        seq: Byte = 0xF0.toByte(),
    ): ByteArray {
        require(command in 0..0xFFFF) { "Invalid OPPO command: $command" }
        require(payload.size <= 248) { "OPPO payload is too large: ${payload.size}" }
        val totalLen = 7 + payload.size
        val buf = ByteBuffer.allocate(2 + totalLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0xAA.toByte())
        buf.put(totalLen.toByte())
        buf.putShort(0x0000)
        buf.putShort(command.toShort())
        buf.put(seq)
        buf.putShort(payload.size.toShort())
        buf.put(payload)
        return buf.array()
    }

    /** vivo GAIA frame: FF | Version | Flags | PayloadLen | Vendor BE | Command BE | Payload. */
    fun buildVivoGaiaFrame(
        vendor: Int,
        command: Int,
        payload: ByteArray = byteArrayOf(),
        version: Int = 0x03,
        flags: Int = 0x00,
    ): ByteArray {
        require(vendor in 0..0xFFFF && command in 0..0xFFFF)
        require(version in 0..0xFF && flags in 0..0xFF)
        require(payload.size <= 255) { "GAIA payload is too large: ${payload.size}" }
        val buf = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.BIG_ENDIAN)
        buf.put(0xFF.toByte())
        buf.put(version.toByte())
        buf.put(flags.toByte())
        buf.put(payload.size.toByte())
        buf.putShort(vendor.toShort())
        buf.putShort(command.toShort())
        buf.put(payload)
        return buf.array()
    }

    fun buildVivoHandshakeAck(): ByteArray = buildVivoGaiaFrame(
        vendor = VIVO_VENDOR_GAIA,
        command = VIVO_CMD_HANDSHAKE_RESP,
        payload = byteArrayOf(0x00, 0x03, 0x03, 0x01),
    )

    /** vivo 0x8207: 00 | Left | Right | Case | ChargingFlags. Unknown values are encoded as FF. */
    fun buildVivoBatteryReport(left: Int, right: Int, caseBat: Int, chargingFlags: Int): ByteArray =
        buildVivoGaiaFrame(
            vendor = VIVO_VENDOR_PRIVATE,
            command = VIVO_CMD_BATTERY_RESP,
            payload = byteArrayOf(
                0x00,
                encodeBatteryByte(left),
                encodeBatteryByte(right),
                encodeBatteryByte(caseBat),
                (chargingFlags and 0x07).toByte(),
            ),
        )

    private fun encodeBatteryByte(value: Int): Byte =
        if (value in 0..100) value.toByte() else 0xFF.toByte()

    /** vivo 0x8130 (set confirmation) or 0x8230 (state report): 00 mode 04 00. */
    fun buildVivoAncReport(mode: NoiseMode, isSetAck: Boolean = false): ByteArray =
        buildVivoGaiaFrame(
            vendor = VIVO_VENDOR_PRIVATE,
            command = if (isSetAck) VIVO_CMD_ANC_SET_ACK else VIVO_CMD_ANC_RESP,
            payload = byteArrayOf(0x00, mode.vivoWireValue.toByte(), 0x04, 0x00),
        )

    fun buildVivoAncReport(vivoMode: Byte, isSetAck: Boolean = false): ByteArray {
        val mode = NoiseMode.fromVivoWire(vivoMode.toInt() and 0xFF)
            ?: error("Unsupported vivo ANC mode: ${vivoMode.toInt() and 0xFF}")
        return buildVivoAncReport(mode, isSetAck)
    }

    fun buildOppoBatteryQuery(): ByteArray = buildOppoFrame(OPPO_CMD_BATTERY_QUERY)

    fun buildOppoAncQuery(): ByteArray =
        buildOppoFrame(OPPO_CMD_ANC_QUERY, byteArrayOf(0x01, 0x01))

    fun buildOppProductIdQuery(): ByteArray = buildOppoFrame(OPPO_CMD_PRODUCT_ID_QUERY)

    /** 0x8103: status, product id (3 bytes little-endian), e.g. Enco X3 = 0x067410. */
    fun parseOppProductId(payload: ByteArray): Int? {
        if (payload.size < 4 || (payload[0].toInt() and 0xFF) != 0) return null
        return (payload[1].toInt() and 0xFF) or
            ((payload[2].toInt() and 0xFF) shl 8) or
            ((payload[3].toInt() and 0xFF) shl 16)
    }

    /** Standard OPPO family mapping: ANC=02, OFF=01, TRANSPARENCY=04. */
    fun buildOppoAncSet(mode: NoiseMode): ByteArray =
        buildOppoFrame(
            OPPO_CMD_ANC_SET,
            byteArrayOf(
                0x01,
                0x01,
                when (mode) {
                    NoiseMode.ANC -> 0x02
                    NoiseMode.OFF -> 0x01
                    NoiseMode.TRANSPARENCY -> 0x04
                },
            ),
        )

    fun buildOppoAncSetFromVivo(vivoMode: Byte): ByteArray =
        buildOppoAncSet(
            NoiseMode.fromVivoWire(vivoMode.toInt() and 0xFF)
                ?: error("Unsupported vivo ANC mode: ${vivoMode.toInt() and 0xFF}"),
        )

    /**
     * Map OPPO's ANC report to one of vivo's three modes. Adaptive/intensity values are shown as
     * ANC, matching HyperEars' conservative read projection. Unknown values return null rather
     * than hiding a protocol incompatibility behind a made-up mode.
     */
    fun mapOppoAncToVivoMode(primary: Int, secondary: Int? = null): Byte? {
        val s = secondary?.and(0xFF)
        val mapped = when {
            primary == 0x02 && s in setOf(null, 0x00) -> NoiseMode.ANC
            primary == 0x01 && s in setOf(null, 0x00) -> NoiseMode.OFF
            primary == 0x04 && s in setOf(null, 0x00) -> NoiseMode.TRANSPARENCY
            primary == 0x00 && s in setOf(0x01, 0x02) -> NoiseMode.TRANSPARENCY
            primary == 0x00 && s == 0x08 -> NoiseMode.ANC
            primary == 0x08 && s in setOf(null, 0x00) -> NoiseMode.OFF
            primary in setOf(0x10, 0x20, 0x40, 0x80) && s in setOf(null, 0x00) -> NoiseMode.ANC
            else -> null
        }
        return mapped?.vivoWireValue?.toByte()
    }

    fun mapOppoAncToVivoMode(oppoMode: Byte): Byte? =
        mapOppoAncToVivoMode(oppoMode.toInt() and 0xFF)

    /** 0x8200: status, count, ids. Reject malformed counts. */
    fun parseNotificationIds(payload: ByteArray): ByteArray? {
        if (payload.size < 2) return null
        if ((payload[0].toInt() and 0xFF) != 0) return null
        val count = payload[1].toInt() and 0xFF
        if (payload.size < 2 + count) return null
        return payload.copyOfRange(2, 2 + count)
    }

    /** Keep production notifications (IDs 0xF0..0xFF are diagnostics). */
    fun subscribableNotificationIds(ids: ByteArray): ByteArray =
        ids.filter { (it.toInt() and 0xF0) != 0xF0 }.toByteArray()

    /** 0x0205: count byte followed by ids. The previous relaying code omitted the count. */
    fun buildOppNotificationSubscription(ids: ByteArray): ByteArray {
        require(ids.size <= 248)
        return buildOppoFrame(
            OPPO_CMD_NOTIFY_SUBSCRIBE,
            byteArrayOf(ids.size.toByte()) + ids,
        )
    }

    /** 0x8106 or active report 01 count pairs...; incremental fields may be absent. */
    fun parseOppBattery(command: Int, payload: ByteArray): OppoBatteryState? {
        val pairs = when (command) {
            OPPO_CMD_BATTERY_RESP -> {
                // Enco X3 firmware observed on OriginOS 17 prefixes status+count:
                // 00 03 01 E4 02 E4 03 0A. Accept older bare-pair responses as well.
                if (payload.size >= 2 && (payload[0].toInt() and 0xFF) == 0) {
                    val count = payload[1].toInt() and 0xFF
                    if (count > 0 && payload.size >= 2 + count * 2) {
                        payload.copyOfRange(2, 2 + count * 2)
                    } else {
                        return null
                    }
                } else {
                    payload
                }
            }
            OPPO_CMD_ACTIVE_REPORT -> {
                if (payload.size < 2 || (payload[0].toInt() and 0xFF) != 0x01) return null
                val count = payload[1].toInt() and 0xFF
                if (count <= 0 || payload.size < 2 + count * 2) return null
                payload.copyOfRange(2, 2 + count * 2)
            }
            else -> return null
        }
        if (pairs.size < 2) return null
        var left: BatteryReading? = null
        var right: BatteryReading? = null
        var case: BatteryReading? = null
        var offset = 0
        while (offset + 1 < pairs.size) {
            val component = pairs[offset].toInt() and 0xFF
            val raw = pairs[offset + 1].toInt() and 0xFF
            val percent = raw and 0x7F
            if (percent in 0..100) {
                val reading = BatteryReading(percent, raw and 0x80 != 0)
                when (component) {
                    1 -> left = reading
                    2 -> right = reading
                    3 -> case = reading
                }
            }
            offset += 2
        }
        return OppoBatteryState(left, right, case).takeIf {
            it.left != null || it.right != null || it.case != null
        }
    }

    /**
     * Parse 0x810C, or a non-battery/non-wear 0x0204, by locating the 01 01 selector. This also
     * handles vendors that put additional fields before the selector in active reports.
     */
    fun parseOppAnc(command: Int, payload: ByteArray): OppoAncState? {
        if (command != OPPO_CMD_ANC_RESP && command != OPPO_CMD_ACTIVE_REPORT) return null
        if (command == OPPO_CMD_ACTIVE_REPORT && payload.firstOrNull()?.let { it.toInt() and 0xFF } in 0x01..0x02) {
            return null
        }
        for (offset in 0..payload.size - 3) {
            if ((payload[offset].toInt() and 0xFF) == 0x01 &&
                (payload[offset + 1].toInt() and 0xFF) == 0x01
            ) {
                val primary = payload[offset + 2].toInt() and 0xFF
                val secondary = payload.getOrNull(offset + 3)?.toInt()?.and(0xFF)
                if (mapOppoAncToVivoMode(primary, secondary) != null) {
                    return OppoAncState(primary, secondary)
                }
            }
        }
        return null
    }

    /** 0x810D: count, then id/value pairs. */
    fun parseOppStatusMap(payload: ByteArray): OppoStatusMap? {
        if (payload.isEmpty()) return null
        // Real Enco X3 response: 00 09 <9 id/value pairs>. Reference OPPO variants returned
        // count directly, so support both without shifting bare-count payloads.
        val prefixed = payload.size >= 2 && (payload[0].toInt() and 0xFF) == 0
        val count = payload[if (prefixed) 1 else 0].toInt() and 0xFF
        val offset = if (prefixed) 2 else 1
        if (count == 0 || payload.size < offset + count * 2) return null
        val values = LinkedHashMap<Int, Boolean>(count)
        for (i in 0 until count) {
            values[payload[offset + i * 2].toInt() and 0xFF] =
                (payload[offset + 1 + i * 2].toInt() and 0xFF) != 0
        }
        return OppoStatusMap(values)
    }

    /** 0x0403 feature write: feature id + boolean. Game mode uses the family feature id 0x05. */
    fun buildOppoFeatureSet(featureId: Int, enabled: Boolean): ByteArray =
        buildOppoFrame(
            OPPO_CMD_GAME_MODE_SET,
            byteArrayOf(featureId.toByte(), if (enabled) 0x01 else 0x00),
        )

    fun buildOppoGameModeSet(enabled: Boolean): ByteArray =
        buildOppoFeatureSet(OPPO_FEATURE_GAME_MODE, enabled)

    /** HeyMelody HiQualityAudioItem.setHiResSoundEnable -> 0x0403 [0x18, 0x00/0x01]. */
    fun buildOppoHiResSet(enabled: Boolean): ByteArray =
        buildOppoFeatureSet(OPPO_FEATURE_HI_RES, enabled)

    /**
     * Enco X3 spatial audio extension. These bytes come from the existing project's reference
     * notes; unlike battery/ANC they are not in HyperEars' verified domain and need device proof.
     */
    fun buildOppoSpatialAudioSet(mode: Int): ByteArray {
        require(mode in 0..2) { "Spatial mode must be 0, 1 or 2" }
        return buildOppoFrame(OPPO_CMD_SPATIAL_SET, byteArrayOf(mode.toByte()))
    }

    fun parseVivoAncMode(payload: ByteArray): NoiseMode? {
        if (payload.size < 2 || (payload[0].toInt() and 0xFF) != 0x00) return null
        return NoiseMode.fromVivoWire(payload[1].toInt() and 0xFF)
    }

    fun buildVivoTimeSyncPayload(calendar: Calendar = Calendar.getInstance()): ByteArray =
        byteArrayOf(
            (calendar.get(Calendar.YEAR) / 100).toByte(),
            (calendar.get(Calendar.YEAR) % 100).toByte(),
            (calendar.get(Calendar.MONTH) + 1).toByte(),
            calendar.get(Calendar.DAY_OF_MONTH).toByte(),
            calendar.get(Calendar.HOUR_OF_DAY).toByte(),
            calendar.get(Calendar.MINUTE).toByte(),
            calendar.get(Calendar.SECOND).toByte(),
        )

    fun toHex(bytes: ByteArray): String = bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
}
