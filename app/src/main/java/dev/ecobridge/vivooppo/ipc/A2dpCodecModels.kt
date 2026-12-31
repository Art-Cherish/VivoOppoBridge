package dev.ecobridge.vivooppo.ipc

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure Kotlin mirror of Android `BluetoothCodecConfig` bitmasks and snapshots so codec filtering,
 * capability checks, and JSON transport stay covered by local JVM tests without Android stubs.
 */
object A2dpCodecConstants {
    const val CODEC_TYPE_SBC = 0
    const val CODEC_TYPE_AAC = 1
    const val CODEC_TYPE_APTX = 2
    const val CODEC_TYPE_APTX_HD = 3
    const val CODEC_TYPE_LDAC = 4
    const val CODEC_TYPE_APTX_ADAPTIVE = 7
    const val CODEC_TYPE_LHDC_V5 = 10

    const val CODEC_PRIORITY_HIGHEST = 1_000_000

    const val SAMPLE_RATE_NONE = 0
    const val SAMPLE_RATE_44100 = 0x01
    const val SAMPLE_RATE_48000 = 0x02
    const val SAMPLE_RATE_88200 = 0x04
    const val SAMPLE_RATE_96000 = 0x08
    const val SAMPLE_RATE_176400 = 0x10
    const val SAMPLE_RATE_192000 = 0x20

    const val BITS_PER_SAMPLE_NONE = 0
    const val BITS_PER_SAMPLE_16 = 0x01
    const val BITS_PER_SAMPLE_24 = 0x02
    const val BITS_PER_SAMPLE_32 = 0x04

    const val CHANNEL_MODE_NONE = 0
    const val CHANNEL_MODE_MONO = 0x01
    const val CHANNEL_MODE_STEREO = 0x02

    val STANDARD_SAMPLE_RATES = listOf(44100, 48000, 96000, 192000)
    val ALL_SAMPLE_RATES = listOf(44100, 48000, 88200, 96000, 176400, 192000)
    val ALL_BITS_PER_SAMPLE = listOf(16, 24, 32)

    fun hzToSampleRateMask(hz: Int): Int = when (hz) {
        44100 -> SAMPLE_RATE_44100
        48000 -> SAMPLE_RATE_48000
        88200 -> SAMPLE_RATE_88200
        96000 -> SAMPLE_RATE_96000
        176400 -> SAMPLE_RATE_176400
        192000 -> SAMPLE_RATE_192000
        else -> SAMPLE_RATE_NONE
    }

    fun sampleRateMaskToHz(mask: Int): Int = when {
        mask and SAMPLE_RATE_192000 != 0 -> 192000
        mask and SAMPLE_RATE_176400 != 0 -> 176400
        mask and SAMPLE_RATE_96000 != 0 -> 96000
        mask and SAMPLE_RATE_88200 != 0 -> 88200
        mask and SAMPLE_RATE_48000 != 0 -> 48000
        mask and SAMPLE_RATE_44100 != 0 -> 44100
        else -> 0
    }

    fun formatSampleRateHz(hz: Int): String = when (hz) {
        44100 -> "44.1 kHz"
        48000 -> "48 kHz"
        88200 -> "88.2 kHz"
        96000 -> "96 kHz"
        176400 -> "176.4 kHz"
        192000 -> "192 kHz"
        else -> if (hz > 0) "$hz Hz" else "—"
    }

    fun formatSampleRateShort(hz: Int): String = when (hz) {
        44100 -> "44.1k"
        48000 -> "48k"
        88200 -> "88.2k"
        96000 -> "96k"
        176400 -> "176.4k"
        192000 -> "192k"
        else -> if (hz > 0) "${hz / 1000}k" else "—"
    }

    fun bitsToMask(bits: Int): Int = when (bits) {
        16 -> BITS_PER_SAMPLE_16
        24 -> BITS_PER_SAMPLE_24
        32 -> BITS_PER_SAMPLE_32
        else -> BITS_PER_SAMPLE_NONE
    }

    fun bitsMaskToBits(mask: Int): Int = when {
        mask and BITS_PER_SAMPLE_32 != 0 -> 32
        mask and BITS_PER_SAMPLE_24 != 0 -> 24
        mask and BITS_PER_SAMPLE_16 != 0 -> 16
        else -> 0
    }

    fun formatCodecName(codecType: Int, rawName: String = ""): String {
        val trimmed = rawName.trim()
        if (trimmed.isNotEmpty()) return trimmed
        return when (codecType) {
            CODEC_TYPE_SBC -> "SBC"
            CODEC_TYPE_AAC -> "AAC"
            CODEC_TYPE_APTX -> "aptX"
            CODEC_TYPE_APTX_HD -> "aptX HD"
            CODEC_TYPE_LDAC -> "LDAC"
            CODEC_TYPE_APTX_ADAPTIVE -> "aptX Adaptive"
            CODEC_TYPE_LHDC_V5 -> "LHDC V5"
            else -> if (codecType >= 0) "Codec $codecType" else "未知"
        }
    }

    fun isAac(codecType: Int, codecName: String = ""): Boolean =
        codecType == CODEC_TYPE_AAC || codecName.equals("AAC", ignoreCase = true)

    fun isLhdcV5(codecType: Int, codecName: String = ""): Boolean =
        codecType == CODEC_TYPE_LHDC_V5 ||
            codecName.contains("LHDC V5", ignoreCase = true) ||
            codecName.contains("LHDC", ignoreCase = true)
}

data class A2dpCodecCapability(
    val codecType: Int,
    val codecName: String,
    val sampleRateMask: Int,
    val bitsPerSampleMask: Int,
    val channelModeMask: Int,
) {
    fun displayName(): String = A2dpCodecConstants.formatCodecName(codecType, codecName)

    fun supportsSampleRateHz(hz: Int): Boolean {
        val flag = A2dpCodecConstants.hzToSampleRateMask(hz)
        return flag != 0 && (sampleRateMask and flag) != 0
    }

    fun supportsBits(bits: Int): Boolean {
        val flag = A2dpCodecConstants.bitsToMask(bits)
        return flag != 0 && (bitsPerSampleMask and flag) != 0
    }

    fun displaySampleRates(): List<Int> {
        val extras = listOf(88200, 176400).filter { supportsSampleRateHz(it) }
        return if (extras.isEmpty()) {
            A2dpCodecConstants.STANDARD_SAMPLE_RATES
        } else {
            A2dpCodecConstants.ALL_SAMPLE_RATES.filter {
                it in A2dpCodecConstants.STANDARD_SAMPLE_RATES || supportsSampleRateHz(it)
            }
        }
    }

    fun preferredChannelMode(): Int = when {
        channelModeMask and A2dpCodecConstants.CHANNEL_MODE_STEREO != 0 ->
            A2dpCodecConstants.CHANNEL_MODE_STEREO
        channelModeMask and A2dpCodecConstants.CHANNEL_MODE_MONO != 0 ->
            A2dpCodecConstants.CHANNEL_MODE_MONO
        else -> A2dpCodecConstants.CHANNEL_MODE_NONE
    }

    fun defaultSampleRateMask(preferredHz: Int? = null): Int {
        if (preferredHz != null && supportsSampleRateHz(preferredHz)) {
            return A2dpCodecConstants.hzToSampleRateMask(preferredHz)
        }
        val order = if (A2dpCodecConstants.isLhdcV5(codecType, codecName)) {
            listOf(96000, 48000, 44100, 192000, 88200, 176400)
        } else {
            listOf(44100, 48000, 96000, 192000, 88200, 176400)
        }
        val chosen = order.firstOrNull(::supportsSampleRateHz) ?: return A2dpCodecConstants.SAMPLE_RATE_NONE
        return A2dpCodecConstants.hzToSampleRateMask(chosen)
    }

    fun defaultBitsMask(preferredBits: Int? = null): Int {
        if (preferredBits != null && supportsBits(preferredBits)) {
            return A2dpCodecConstants.bitsToMask(preferredBits)
        }
        val order = if (A2dpCodecConstants.isLhdcV5(codecType, codecName)) {
            listOf(24, 16, 32)
        } else {
            listOf(16, 24, 32)
        }
        val chosen = order.firstOrNull(::supportsBits) ?: return A2dpCodecConstants.BITS_PER_SAMPLE_NONE
        return A2dpCodecConstants.bitsToMask(chosen)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("codecType", codecType)
        put("codecName", codecName)
        put("sampleRateMask", sampleRateMask)
        put("bitsPerSampleMask", bitsPerSampleMask)
        put("channelModeMask", channelModeMask)
    }

    companion object {
        fun fromJson(o: JSONObject): A2dpCodecCapability = A2dpCodecCapability(
            codecType = o.optInt("codecType", -1),
            codecName = o.optString("codecName", ""),
            sampleRateMask = o.optInt("sampleRateMask", 0),
            bitsPerSampleMask = o.optInt("bitsPerSampleMask", 0),
            channelModeMask = o.optInt("channelModeMask", 0),
        )
    }
}

data class A2dpCodecSnapshot(
    val codecType: Int = -1,
    val codecName: String = "",
    val sampleRateMask: Int = 0,
    val bitsPerSampleMask: Int = 0,
    val channelModeMask: Int = 0,
    val codecSpecific1: Long = 0L,
    val codecSpecific2: Long = 0L,
    val codecSpecific3: Long = 0L,
    val codecSpecific4: Long = 0L,
    val selectable: List<A2dpCodecCapability> = emptyList(),
) {
    val sampleRateHz: Int get() = A2dpCodecConstants.sampleRateMaskToHz(sampleRateMask)
    val bitsPerSample: Int get() = A2dpCodecConstants.bitsMaskToBits(bitsPerSampleMask)
    val displayCodecName: String get() = A2dpCodecConstants.formatCodecName(codecType, codecName)
    val isAac: Boolean get() = A2dpCodecConstants.isAac(codecType, codecName)
    val isLhdcV5: Boolean get() = A2dpCodecConstants.isLhdcV5(codecType, codecName)

    fun findCapability(targetCodecType: Int): A2dpCodecCapability? =
        selectable.firstOrNull { it.codecType == targetCodecType }

    fun findAacCapability(): A2dpCodecCapability? =
        selectable.firstOrNull { A2dpCodecConstants.isAac(it.codecType, it.codecName) }

    fun findLhdcV5Capability(): A2dpCodecCapability? =
        selectable.firstOrNull { A2dpCodecConstants.isLhdcV5(it.codecType, it.codecName) }

    fun summaryShort(): String {
        if (codecType < 0 && codecName.isBlank()) return "未读取"
        val parts = buildList {
            add(displayCodecName)
            if (sampleRateHz > 0) add(A2dpCodecConstants.formatSampleRateShort(sampleRateHz))
            if (bitsPerSample > 0) add("${bitsPerSample}bit")
        }
        return parts.joinToString(" · ")
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("codecType", codecType)
        put("codecName", codecName)
        put("sampleRateMask", sampleRateMask)
        put("bitsPerSampleMask", bitsPerSampleMask)
        put("channelModeMask", channelModeMask)
        put("codecSpecific1", codecSpecific1)
        put("codecSpecific2", codecSpecific2)
        put("codecSpecific3", codecSpecific3)
        put("codecSpecific4", codecSpecific4)
        put("selectable", JSONArray().apply { selectable.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject?): A2dpCodecSnapshot? {
            if (o == null) return null
            val caps = ArrayList<A2dpCodecCapability>()
            o.optJSONArray("selectable")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { caps.add(A2dpCodecCapability.fromJson(it)) }
                }
            }
            return A2dpCodecSnapshot(
                codecType = o.optInt("codecType", -1),
                codecName = o.optString("codecName", ""),
                sampleRateMask = o.optInt("sampleRateMask", 0),
                bitsPerSampleMask = o.optInt("bitsPerSampleMask", 0),
                channelModeMask = o.optInt("channelModeMask", 0),
                codecSpecific1 = o.optLong("codecSpecific1", 0L),
                codecSpecific2 = o.optLong("codecSpecific2", 0L),
                codecSpecific3 = o.optLong("codecSpecific3", 0L),
                codecSpecific4 = o.optLong("codecSpecific4", 0L),
                selectable = caps,
            )
        }
    }
}

data class A2dpCodecRequest(
    val codecType: Int,
    val sampleRateMask: Int,
    val bitsPerSampleMask: Int,
    val channelModeMask: Int = 0,
) {
    fun toJsonString(): String = JSONObject().apply {
        put("codecType", codecType)
        put("sampleRateMask", sampleRateMask)
        put("bitsPerSampleMask", bitsPerSampleMask)
        put("channelModeMask", channelModeMask)
    }.toString()

    companion object {
        fun fromJson(raw: String?): A2dpCodecRequest? = runCatching {
            if (raw.isNullOrBlank()) return null
            val o = JSONObject(raw)
            val codecType = o.optInt("codecType", -1)
            if (codecType < 0) return null
            A2dpCodecRequest(
                codecType = codecType,
                sampleRateMask = o.optInt("sampleRateMask", 0),
                bitsPerSampleMask = o.optInt("bitsPerSampleMask", 0),
                channelModeMask = o.optInt("channelModeMask", 0),
            )
        }.getOrNull()
    }
}
