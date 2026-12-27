package dev.ecobridge.vivooppo.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GaiaOppoCodecTest {
    private fun hex(value: String): ByteArray =
        value.split(" ").filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun oppoQueryAndWriteFramesMatchReferenceBytes() {
        assertArrayEquals(hex("AA 07 00 00 06 01 F0 00 00"), GaiaOppoCodec.buildOppoBatteryQuery())
        assertArrayEquals(
            hex("AA 0A 00 00 04 04 F0 03 00 01 01 02"),
            GaiaOppoCodec.buildOppoAncSet(NoiseMode.ANC),
        )
        assertArrayEquals(
            hex("AA 0A 00 00 04 04 F0 03 00 01 01 01"),
            GaiaOppoCodec.buildOppoAncSet(NoiseMode.OFF),
        )
        assertArrayEquals(
            hex("AA 0A 00 00 04 04 F0 03 00 01 01 04"),
            GaiaOppoCodec.buildOppoAncSet(NoiseMode.TRANSPARENCY),
        )
        assertArrayEquals(hex("AA 08 00 00 22 04 F0 01 00 02"), GaiaOppoCodec.buildOppoSpatialAudioSet(2))
        assertArrayEquals(hex("AA 09 00 00 03 04 F0 02 00 05 01"), GaiaOppoCodec.buildOppoGameModeSet(true))
        assertArrayEquals(hex("AA 09 00 00 03 04 F0 02 00 05 00"), GaiaOppoCodec.buildOppoGameModeSet(false))
    }

    @Test
    fun vivoHandshakeAndAncFramesMatchReferenceBytes() {
        assertArrayEquals(
            hex("FF 03 00 04 00 0A 83 00 00 03 03 01"),
            GaiaOppoCodec.buildVivoHandshakeAck(),
        )
        assertArrayEquals(
            hex("FF 03 00 04 00 1B 81 30 00 00 04 00"),
            GaiaOppoCodec.buildVivoAncReport(NoiseMode.ANC, isSetAck = true),
        )
        assertArrayEquals(
            hex("FF 03 00 04 00 1B 82 30 00 01 04 00"),
            GaiaOppoCodec.buildVivoAncReport(NoiseMode.OFF),
        )
        assertArrayEquals(
            hex("FF 03 00 05 00 1B 82 07 00 53 52 5F 00"),
            GaiaOppoCodec.buildVivoBatteryReport(0x53, 0x52, 0x5F, 0),
        )
    }

    @Test
    fun notificationSubscriptionIncludesCountAndDropsDiagnostics() {
        val ids = hex("01 02 F0 F1 F7 06")
        val production = GaiaOppoCodec.subscribableNotificationIds(ids)
        assertArrayEquals(hex("01 02 06"), production)
        assertArrayEquals(
            hex("AA 0B 00 00 05 02 F0 04 00 03 01 02 06"),
            GaiaOppoCodec.buildOppNotificationSubscription(production),
        )
        assertNull(GaiaOppoCodec.parseNotificationIds(hex("01 02 01 02")))
        assertNull(GaiaOppoCodec.parseNotificationIds(hex("00 03 01")))
    }

    @Test
    fun batteryParseHandlesPartialUpdatesChargingAndUnknownValues() {
        val full = GaiaOppoCodec.parseOppBattery(
            GaiaOppoCodec.OPPO_CMD_BATTERY_RESP,
            hex("01 53 02 52 03 DF"),
        )!!
        assertEquals(BatteryReading(83, false), full.left)
        assertEquals(BatteryReading(82, false), full.right)
        assertEquals(BatteryReading(95, true), full.case)

        val partial = GaiaOppoCodec.parseOppBattery(
            GaiaOppoCodec.OPPO_CMD_ACTIVE_REPORT,
            hex("01 01 01 AA"),
        )!!
        assertEquals(BatteryReading(42, true), partial.left)
        assertNull(partial.right)
        assertNull(partial.case)

        val invalid = GaiaOppoCodec.parseOppBattery(
            GaiaOppoCodec.OPPO_CMD_BATTERY_RESP,
            hex("01 FF 02 80 03 65 04 41"),
        )!!
        assertNull(invalid.left)
        assertEquals(BatteryReading(0, true), invalid.right)
        assertNull(invalid.case)
        assertNull(GaiaOppoCodec.parseOppBattery(GaiaOppoCodec.OPPO_CMD_ACTIVE_REPORT, hex("01 02 01 AA")))
    }

    @Test
    fun ancParserReadsSelectorAndRejectsUnknownModes() {
        val standard = GaiaOppoCodec.parseOppAnc(GaiaOppoCodec.OPPO_CMD_ANC_RESP, hex("01 01 02 00"))!!
        assertEquals(2, standard.primary)
        assertEquals(0, standard.secondary)
        assertEquals(0x00.toByte(), GaiaOppoCodec.mapOppoAncToVivoMode(standard.primary, standard.secondary))

        val active = GaiaOppoCodec.parseOppAnc(GaiaOppoCodec.OPPO_CMD_ACTIVE_REPORT, hex("03 01 01 04"))!!
        assertEquals(4, active.primary)
        assertEquals(0x02.toByte(), GaiaOppoCodec.mapOppoAncToVivoMode(4))

        assertEquals(0x00.toByte(), GaiaOppoCodec.mapOppoAncToVivoMode(0x10, 0))
        assertNull(GaiaOppoCodec.mapOppoAncToVivoMode(0x77, null))
        assertNull(GaiaOppoCodec.parseOppAnc(GaiaOppoCodec.OPPO_CMD_ANC_RESP, hex("01 01 77")))
        // 0x0204 with primary 1 is reserved for a battery report family by the reference codec.
        assertNull(GaiaOppoCodec.parseOppAnc(GaiaOppoCodec.OPPO_CMD_ACTIVE_REPORT, hex("01 01 02")))
    }

    @Test
    fun statusMapRequiresCompleteCountAndGameFeatureIsZeroFive() {
        val map = GaiaOppoCodec.parseOppStatusMap(hex("02 04 01 05 00"))!!
        assertTrue(map.values[0x04]!!)
        assertEquals(false, map.values[0x05])
        assertNull(GaiaOppoCodec.parseOppStatusMap(hex("02 04 01")))
        assertNull(GaiaOppoCodec.parseOppStatusMap(byteArrayOf()))
    }

    @Test
    fun realEncoX3FirmwarePrefixedBatteryAndStatusFramesAreParsed() {
        // Captured 2026-12-27 from OPPO Enco X3 on a vivo device running OriginOS 17.
        val battery = GaiaOppoCodec.parseOppBattery(
            GaiaOppoCodec.OPPO_CMD_BATTERY_RESP,
            hex("00 03 01 E4 02 E4 03 0A"),
        )!!
        assertEquals(BatteryReading(100, true), battery.left)
        assertEquals(BatteryReading(100, true), battery.right)
        assertEquals(BatteryReading(10, false), battery.case)

        val status = GaiaOppoCodec.parseOppStatusMap(
            hex("00 09 05 01 04 01 0B 01 11 01 13 01 18 01 06 01 27 01 28 00"),
        )!!
        assertEquals(true, status.values[0x05])
        assertEquals(true, status.values[0x27])
        assertEquals(false, status.values[0x28])
        assertEquals(9, status.values.size)

        val anc = GaiaOppoCodec.parseOppAnc(GaiaOppoCodec.OPPO_CMD_ANC_RESP, hex("00 01 01 08 00"))!!
        assertEquals(0x08, anc.primary)
        assertEquals(0x00, anc.secondary)
        assertEquals(0x01.toByte(), GaiaOppoCodec.mapOppoAncToVivoMode(anc.primary, anc.secondary))

        // Notification response captured on the same device: debug IDs still need filtering.
        assertArrayEquals(
            hex("01 02 03 04 08 0B"),
            GaiaOppoCodec.subscribableNotificationIds(
                GaiaOppoCodec.parseNotificationIds(hex("00 09 01 02 03 04 08 0B F1 F2 F3"))!!,
            ),
        )
    }

    @Test
    fun oppoDecoderHandlesSplitPacketsLeadingNoiseAndCoalescedFrames() {
        val decoder = OppoStreamDecoder()
        val first = GaiaOppoCodec.buildOppoBatteryQuery()
        val second = GaiaOppoCodec.buildOppoFrame(GaiaOppoCodec.OPPO_CMD_NOTIFY_IDS_QUERY)
        val third = GaiaOppoCodec.buildOppoAncQuery()
        val bytes = byteArrayOf(0x00, 0xAA.toByte(), 0x12, 0x34) + first + second + third

        val frames = ArrayList<GaiaOppoCodec.OppoFrame>()
        bytes.forEach { frames += decoder.offer(byteArrayOf(it)) }
        assertEquals(listOf(0x0106, 0x0200, 0x010C), frames.map { it.command })
        assertArrayEquals(second, frames[1].let { GaiaOppoCodec.buildOppoFrame(it.command, it.payload, it.sequence.toByte()) })
    }

    @Test
    fun oppoDecoderRejectsMismatchedPayloadLengthAndRecovers() {
        val decoder = OppoStreamDecoder()
        val broken = byteArrayOf(0xAA.toByte(), 0x08, 0, 0, 0x0C, 0x01, 0xF0.toByte(), 0, 0, 1, 1)
        val valid = GaiaOppoCodec.buildOppoBatteryQuery()
        val frames = decoder.offer(broken + valid)
        assertEquals(listOf(0x0106), frames.map { it.command })
    }

    @Test
    fun gaiaDecoderHandlesFragmentationAndNoise() {
        val decoder = GaiaStreamDecoder()
        val handshake = byteArrayOf(0xFF.toByte(), 0x04, 0x00, 0x00, 0x00, 0x0A, 0x03, 0x00)
        val set = GaiaOppoCodec.buildVivoGaiaFrame(
            GaiaOppoCodec.VIVO_VENDOR_PRIVATE,
            GaiaOppoCodec.VIVO_CMD_ANC_SET,
            byteArrayOf(0, 4, 0),
            version = 0x04,
        )
        val data = byteArrayOf(0x10, 0xFF.toByte(), 0x05) + handshake + set
        val frames = decoder.offer(data.copyOfRange(0, 11)) + decoder.offer(data.copyOfRange(11, data.size))
        assertEquals(listOf(0x0300, 0x0130), frames.map { it.command })
        assertEquals(0x000A, frames[0].vendor)
        assertEquals(0x001B, frames[1].vendor)
        assertEquals(0x04, frames[1].version)
    }
}
