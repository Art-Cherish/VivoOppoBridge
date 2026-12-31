package dev.ecobridge.vivooppo.ui.format

import dev.ecobridge.vivooppo.protocol.NoiseMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

class UiFormattersTest {
    @Test
    fun batteryFormattingUsesUnifiedEmDashForUnknown() {
        assertEquals("—", UiFormatters.formatBatteryPercent(-1))
        assertEquals("—", UiFormatters.formatBatteryPercent(101))
        assertEquals("0%", UiFormatters.formatBatteryPercent(0))
        assertEquals("100%", UiFormatters.formatBatteryPercent(100))

        assertEquals("—", UiFormatters.formatBatteryValue(-1))
        assertEquals("70", UiFormatters.formatBatteryValue(70))
        assertEquals("0x03", UiFormatters.formatChargingFlags(0x03))
        assertEquals("0x0F", UiFormatters.formatChargingFlags(0x10F))
    }

    @Test
    fun modeLabelsMatchExpectedChineseText() {
        assertEquals("降噪", UiFormatters.formatNoiseMode(NoiseMode.ANC))
        assertEquals("关闭", UiFormatters.formatNoiseMode(NoiseMode.OFF))
        assertEquals("通透", UiFormatters.formatNoiseMode(NoiseMode.TRANSPARENCY))
        assertEquals("未读到", UiFormatters.formatNoiseMode(null))

        assertEquals("开", UiFormatters.formatGameMode(true))
        assertEquals("关", UiFormatters.formatGameMode(false))
        assertEquals("未读到", UiFormatters.formatGameMode(null))
    }

    @Test
    fun macValidationNormalizesAndRejectsMalformedValues() {
        assertEquals("AA:BB:CC:DD:EE:FF", UiFormatters.normalizeMac(" aa:bb:cc:dd:ee:ff "))
        assertTrue(UiFormatters.isValidMacOrBlank(""))
        assertTrue(UiFormatters.isValidMacOrBlank("   "))
        assertTrue(UiFormatters.isValidMacOrBlank("aa:bb:cc:dd:ee:01"))
        assertFalse(UiFormatters.isValidMacOrBlank("AA:BB:CC:DD:EE"))
        assertFalse(UiFormatters.isValidMacOrBlank("ZZ:BB:CC:DD:EE:01"))
    }

    @Test
    fun logEntriesProjectLimitAndFormatDeterministically() {
        val raw = listOf(
            1_000L to ("A" to "first"),
            2_000L to ("B" to "second"),
            3_500L to ("C" to "third"),
        )
        val projected = UiFormatters.toUiLogEntries(raw, limit = 2)
        assertEquals(2, projected.size)
        assertEquals(UiLogEntry(2_000L, "B", "second"), projected[0])
        assertEquals(UiLogEntry(3_500L, "C", "third"), projected[1])

        val utc = TimeZone.getTimeZone("UTC")
        assertEquals("00:00:03", UiFormatters.formatClockTime(3_500L, Locale.US, utc))
        assertEquals(
            "00:00:02.000 [B] second\n00:00:03.500 [C] third",
            UiFormatters.formatLogLines(projected, locale = Locale.US, timeZone = utc),
        )
        assertEquals("暂无日志", UiFormatters.formatLogLines(emptyList()))
    }

    @Test
    fun compactLogsFilterNoiseDeduplicateAndStripMacs() {
        val raw = listOf(
            1_000L to ("BT-Protocol" to "OPPO Rx cmd=0x0204 payload=[01 02]"),
            2_000L to ("BT-ConnectCenter" to "support services requested for AA:BB:CC:DD:EE:01 -> noise"),
            3_000L to ("BT-ConnectCenter" to "reportDeviceStatus(false) for AA:BB:CC:DD:EE:01 (hadRecord=false)"),
            4_000L to ("BT-ConnectCenter" to "reportDeviceStatus(false) for AA:BB:CC:DD:EE:01 (hadRecord=true)"),
            5_000L to ("BT" to "OPPO RFCOMM connected AA:BB:CC:DD:EE:01"),
            6_000L to ("BT-ConnectCenter" to "noise dispatch ANC for AA:BB:CC:DD:EE:01"),
        )
        val compact = UiFormatters.simplifyLogEntries(raw, limit = 8)
        assertEquals(3, compact.size)
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals(
            "00:00:04  已同步离线状态\n00:00:05  蓝牙桥已连接\n00:00:06  切换模式：降噪",
            UiFormatters.formatCompactLogLines(compact, locale = Locale.US, timeZone = utc),
        )
    }
}
