package dev.ecobridge.vivooppo.ui.format

import dev.ecobridge.vivooppo.protocol.NoiseMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Strongly-typed UI projection of a log line from BridgeClient (avoids nested anonymous Pairs). */
data class UiLogEntry(
    val timeMs: Long,
    val tag: String,
    val message: String,
)

/**
 * Pure Kotlin formatting, validation, and projection helpers for UI layers.
 * Kept free of Android framework imports so all rules are directly covered by JVM unit tests.
 */
object UiFormatters {
    const val UNKNOWN_BATTERY = "—"
    private val MAC_REGEX = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$")

    fun isKnownBattery(value: Int): Boolean = value in 0..100

    fun formatBatteryPercent(value: Int): String =
        if (isKnownBattery(value)) "$value%" else UNKNOWN_BATTERY

    fun formatBatteryValue(value: Int): String =
        if (isKnownBattery(value)) value.toString() else UNKNOWN_BATTERY

    fun formatChargingFlags(flags: Int): String =
        "0x${"%02X".format(Locale.US, flags and 0xFF)}"

    fun formatNoiseMode(mode: NoiseMode?): String = when (mode) {
        NoiseMode.ANC -> "降噪"
        NoiseMode.OFF -> "关闭"
        NoiseMode.TRANSPARENCY -> "通透"
        null -> "未读到"
    }

    fun formatGameMode(enabled: Boolean?): String = when (enabled) {
        true -> "开"
        false -> "关"
        null -> "未读到"
    }

    fun normalizeMac(raw: String): String = raw.trim().uppercase(Locale.US)

    fun isValidMacOrBlank(raw: String): Boolean {
        val normalized = normalizeMac(raw)
        return normalized.isEmpty() || MAC_REGEX.matches(normalized)
    }

    fun toUiLogEntries(
        raw: List<Pair<Long, Pair<String, String>>>,
        limit: Int = 14,
    ): List<UiLogEntry> {
        if (limit <= 0 || raw.isEmpty()) return emptyList()
        return raw.takeLast(limit).map { (time, payload) ->
            UiLogEntry(
                timeMs = time,
                tag = payload.first,
                message = payload.second,
            )
        }
    }

    fun formatClockTime(
        timeMs: Long,
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String = SimpleDateFormat("HH:mm:ss", locale).apply {
        this.timeZone = timeZone
    }.format(Date(timeMs))

    fun formatLogTimestamp(
        timeMs: Long,
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String = SimpleDateFormat("HH:mm:ss.SSS", locale).apply {
        this.timeZone = timeZone
    }.format(Date(timeMs))

    fun formatLogLines(
        entries: List<UiLogEntry>,
        emptyText: String = "暂无日志",
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        if (entries.isEmpty()) return emptyText
        val formatter = SimpleDateFormat("HH:mm:ss.SSS", locale).apply {
            this.timeZone = timeZone
        }
        return entries.joinToString("\n") { entry ->
            "${formatter.format(Date(entry.timeMs))} [${entry.tag}] ${entry.message}"
        }
    }

    /**
     * Filters verbose protocol/polling chatter and condenses raw bridge events into concise,
     * single-line Chinese messages for the dashboard log card (raw logs stay untouched in storage).
     */
    fun simplifyLogEntries(
        raw: List<Pair<Long, Pair<String, String>>>,
        limit: Int = 8,
    ): List<UiLogEntry> {
        if (limit <= 0 || raw.isEmpty()) return emptyList()
        val compact = ArrayList<UiLogEntry>()
        for ((time, payload) in raw) {
            val summary = summarizeLogMessage(payload.first, payload.second) ?: continue
            val prev = compact.lastOrNull()
            if (prev != null && prev.message == summary) {
                compact[compact.lastIndex] = UiLogEntry(timeMs = time, tag = "", message = summary)
            } else {
                compact.add(UiLogEntry(timeMs = time, tag = "", message = summary))
            }
        }
        return compact.takeLast(limit)
    }

    fun formatCompactLogLines(
        entries: List<UiLogEntry>,
        emptyText: String = "暂无关键事件",
        locale: Locale = Locale.getDefault(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        if (entries.isEmpty()) return emptyText
        val formatter = SimpleDateFormat("HH:mm:ss", locale).apply {
            this.timeZone = timeZone
        }
        return entries.joinToString("\n") { entry ->
            "${formatter.format(Date(entry.timeMs))}  ${entry.message}"
        }
    }

    private val MAC_INLINE_REGEX = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")

    private fun summarizeLogMessage(tag: String, message: String): String? {
        val m = message.trim()
        return when {
            // Skip high-frequency raw frames and repetitive ConnectCenter queries.
            m.startsWith("OPPO Rx cmd=") -> null
            m.startsWith("support services requested") -> null
            m.startsWith("preview dialog launched") -> "已打开弹窗预览"
            m.startsWith("requested ConnectionPopupActivity") -> "已触发连接弹窗"
            m.startsWith("background popup not confirmed") -> "弹窗受限，已发通知提示"
            m.startsWith("reportDeviceStatus(false)") -> "已同步离线状态"
            m.startsWith("bindDevice requested") -> "已绑定连接中心"
            m.startsWith("onGetDeviceConnection forced offline") -> "已拦截旧在线状态"
            m.startsWith("OPPO RFCOMM connected") -> "蓝牙桥已连接"
            m.startsWith("RFCOMM session failed") -> "控制通道已断开"
            m.startsWith("Stopping session") -> "正在停止桥会话"
            m.startsWith("ACL connected") -> "蓝牙设备已连入"
            m.startsWith("ACL disconnected") -> "蓝牙设备已断开"
            m.startsWith("Both A2DP/HFP disconnected") -> "音频连接已断开"
            m.startsWith("Verified disconnect") -> "已复核断开"
            m.startsWith("Profile scan found stale connected") -> "清理残留连接状态"
            m.startsWith("noise dispatch ANC") -> "切换模式：降噪"
            m.startsWith("noise dispatch TRANSPARENCY") -> "切换模式：通透"
            m.startsWith("noise dispatch OFF") -> "切换模式：关闭"
            m.startsWith("spatial dispatch mode=0") -> "空间音频：关闭"
            m.startsWith("spatial dispatch mode=1") -> "空间音频：固定"
            m.startsWith("spatial dispatch mode=2") -> "空间音频：头动"
            m.startsWith("Spatial audio write ACK ok") -> "空间音频指令已确认"
            m.startsWith("spatial flow:") -> m.removePrefix("spatial flow:").trim()
            m.startsWith("A2DP codec") -> m.replace(MAC_INLINE_REGEX, "").trim()
            m.startsWith("Hi-Res") -> m.replace(MAC_INLINE_REGEX, "").trim()
            m.startsWith("find earphone START") -> "查找耳机：开始响铃"
            m.startsWith("find earphone STOP") -> "查找耳机：已停止"
            m.startsWith("find earphone dispatch START") -> "查找耳机：已下发响铃"
            m.startsWith("find earphone dispatch STOP") -> "查找耳机：已下发停止"
            m.startsWith("ANC write ACK") -> "降噪指令已确认"
            m.startsWith("manual reconnect requested") -> "正在重连并抢回控制"
            m.startsWith("manual reconnect succeeded") -> "重连成功"
            m.startsWith("Bluetooth hook ready") -> "蓝牙模块已就绪"
            m.startsWith("state push receiver ready") -> "状态接收器已就绪"
            m.startsWith("installed VivoBatteryHelper") -> "连接中心钩子已加载"
            m.startsWith("OPPO product id") -> null
            m.startsWith("control accepted ") -> m.removePrefix("control accepted ")
            m.contains("failed", ignoreCase = true) || m.contains("error", ignoreCase = true) ->
                "[$tag] ${m.replace(MAC_INLINE_REGEX, "").replace(Regex("\\s+"), " ").trim().take(48)}"
            else -> null
        }
    }
}
