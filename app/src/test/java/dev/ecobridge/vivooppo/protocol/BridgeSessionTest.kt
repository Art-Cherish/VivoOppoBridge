package dev.ecobridge.vivooppo.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeSessionTest {
    private fun hex(value: String): ByteArray =
        value.split(" ").filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()

    private class Harness {
        val oppo = ArrayList<ByteArray>()
        val states = ArrayList<EarbudSnapshot>()
        val logs = ArrayList<String>()
        val session = BridgeSession(
            oppoWriter = { oppo += it },
            onStateChanged = { states += it },
            logger = { logs += it },
        )
    }

    @Test
    fun beginSendsDiscoveryAndQueriesExactlyOnce() {
        val h = Harness()
        val frames = h.session.begin()
        assertEquals(5, frames.size)
        assertArrayEquals(GaiaOppoCodec.OPPO_FIXED_BATCH_WAKE_PACKET, frames[0])
        assertEquals(listOf(0x0200, 0x0103, 0x0106, 0x010C), frames.drop(1).map { frameCommand(it) })
        assertEquals(5, h.oppo.size)
        assertTrue(h.session.begin().isEmpty())
        assertEquals(5, h.oppo.size)
    }

    @Test
    fun handshakeIsAcknowledgedAndStartsOppoDiscovery() {
        val h = Harness()
        val out = h.session.handleVivoTx(hex("FF 04 00 00 00 0A 03 00"))
        assertEquals(1, out.size)
        assertArrayEquals(GaiaOppoCodec.buildVivoHandshakeAck(), out[0])
        assertArrayEquals(GaiaOppoCodec.OPPO_FIXED_BATCH_WAKE_PACKET, h.oppo[0])
        assertEquals(0x0200, frameCommand(h.oppo[1]))
    }

    @Test
    fun notificationListProducesCountPrefixedSubscriptionWithoutDebugIds() {
        val h = Harness()
        val out = h.session.handleOppoRx(
            GaiaOppoCodec.buildOppoFrame(0x8200, hex("00 04 01 F0 02 F7")),
        )
        assertTrue(out.isEmpty())
        assertArrayEquals(
            hex("AA 0A 00 00 05 02 F0 03 00 02 01 02"),
            h.oppo.single(),
        )
    }

    @Test
    fun batteryReportsMergeIncrementallyAndPreserveChargingState() {
        val h = Harness()
        val full = GaiaOppoCodec.buildOppoFrame(0x8106, hex("01 53 02 52 03 DF"))
        val out = h.session.handleOppoRx(full)
        assertEquals(1, out.size)
        var snap = h.session.snapshot()
        assertEquals(83, snap.leftBattery)
        assertEquals(82, snap.rightBattery)
        assertEquals(95, snap.caseBattery)
        assertEquals(0x04, snap.chargingFlags)
        assertArrayEquals(
            hex("FF 03 00 05 00 1B 82 07 00 53 52 5F 04"),
            out.single(),
        )

        val partial = GaiaOppoCodec.buildOppoFrame(0x0204, hex("01 01 01 AA"))
        assertTrue(h.session.handleOppoRx(partial).isNotEmpty())
        snap = h.session.snapshot()
        assertEquals(42, snap.leftBattery)
        assertTrue(snap.leftBattery == 42 && snap.rightBattery == 82 && snap.caseBattery == 95)
        assertEquals(0x05, snap.chargingFlags)
    }

    @Test
    fun malformedBatteryReportDoesNotCorruptKnownState() {
        val h = Harness()
        h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x8106, hex("01 53 02 52 03 DF")))
        val stateCount = h.states.size
        val out = h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x0204, hex("01 02 01 11")))
        assertTrue(out.isEmpty())
        assertEquals(stateCount, h.states.size)
        assertEquals(83, h.session.snapshot().leftBattery)
        assertEquals(95, h.session.snapshot().caseBattery)
    }

    @Test
    fun ancWriteDoesNotConfirmBeforeObservedReadback() {
        val h = Harness()
        h.session.requestNoiseMode(NoiseMode.ANC)
        assertEquals(1, h.oppo.size)
        assertArrayEquals(hex("AA 0A 00 00 04 04 F0 03 00 01 01 02"), h.oppo[0])
        assertNull(h.session.snapshot().noiseMode)
        assertTrue(h.states.isEmpty())

        // The READBACK must happen after 0x8404 [00], not in the write batch.
        assertTrue(h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x8404, byteArrayOf(0))).isEmpty())
        assertEquals(2, h.oppo.size)
        assertArrayEquals(hex("AA 09 00 00 0C 01 F0 02 00 01 01"), h.oppo[1])

        val out = h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x810C, hex("00 01 01 10 00")))
        assertEquals(2, out.size)
        assertEquals(0x8130, frameCommand(out[0]))
        assertEquals(0x8230, frameCommand(out[1]))
        assertEquals(NoiseMode.ANC, h.session.snapshot().noiseMode)
        assertEquals(NoiseMode.ANC, h.states.last().noiseMode)
    }

    @Test
    fun mismatchingReadbackReportsTruthWithoutFakeAcknowledgement() {
        val h = Harness()
        h.session.requestNoiseMode(NoiseMode.OFF)
        h.oppo.clear()
        val out = h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x810C, hex("01 01 02 00")))
        assertEquals(1, out.size)
        assertEquals(0x8230, frameCommand(out[0]))
        assertEquals(NoiseMode.ANC, h.session.snapshot().noiseMode)
        assertTrue(h.states.last().noiseMode == NoiseMode.ANC)
    }

    @Test
    fun unknownAncReportIsLoggedAndDoesNotChangeState() {
        val h = Harness()
        h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x810C, hex("01 01 02 00")))
        val out = h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x810C, hex("01 01 77 00")))
        assertTrue(out.isEmpty())
        assertEquals(NoiseMode.ANC, h.session.snapshot().noiseMode)
        assertTrue(h.logs.last().contains("malformed/unknown"))
    }

    @Test
    fun gaiaAncSetIsRelayedAndConfirmedOnlyAfterHardwareReadback() {
        val h = Harness()
        val out = h.session.handleVivoTx(
            GaiaOppoCodec.buildVivoGaiaFrame(0x001B, 0x0130, hex("02 04 00")),
        )
        assertTrue(out.isEmpty())
        assertArrayEquals(hex("AA 0A 00 00 04 04 F0 03 00 01 01 04"), h.oppo[0])
        assertEquals(1, h.oppo.size)
        assertNull(h.session.snapshot().noiseMode)

        assertTrue(h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x8404, byteArrayOf(0))).isEmpty())
        assertEquals(2, h.oppo.size)
        assertEquals(0x010C, frameCommand(h.oppo[1]))
        val confirmed = h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x810C, hex("00 01 01 00 01")))
        assertEquals(listOf(0x8130, 0x8230), confirmed.map(::frameCommand))
        assertArrayEquals(
            hex("FF 03 00 04 00 1B 81 30 00 02 04 00"),
            confirmed[0],
        )
        assertEquals(NoiseMode.TRANSPARENCY, h.session.snapshot().noiseMode)
    }

    @Test
    fun realEncoX3EventBeforeAckConfirmsAndSuppressesExtraReadback() {
        val h = Harness()
        h.session.requestNoiseMode(NoiseMode.ANC)
        assertNull(h.session.snapshot().noiseMode)

        // Captured X3 active event: 03 01 01 10 00 -> mask 0x0010 -> sub-index 4 -> ANC.
        val reports = h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x0204, hex("03 01 01 10 00")))
        assertEquals(listOf(0x8130, 0x8230), reports.map(::frameCommand))
        assertEquals(NoiseMode.ANC, h.session.snapshot().noiseMode)
        h.oppo.clear()

        // The late write ACK is harmless and must not issue another query.
        assertTrue(h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x8404, byteArrayOf(0))).isEmpty())
        assertTrue(h.oppo.isEmpty())
    }

    @Test
    fun failedWriteAckDoesNotChangeStateOrQueueAReadback() {
        val h = Harness()
        h.session.requestNoiseMode(NoiseMode.ANC)
        h.oppo.clear()
        assertTrue(h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x8404, hex("0E"))).isEmpty())
        assertTrue(h.oppo.isEmpty())
        assertNull(h.session.snapshot().noiseMode)
        assertTrue(h.logs.last().contains("ANC write failed"))
    }

    @Test
    fun activeAncReportAndSpatialReportUpdateState() {
        val h = Harness()
        val out = h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x0204, hex("03 01 01 04")))
        assertEquals(1, out.size)
        assertEquals(0x8230, frameCommand(out[0]))
        assertEquals(NoiseMode.TRANSPARENCY, h.session.snapshot().noiseMode)

        h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x0510, byteArrayOf(2)))
        assertEquals(2, h.session.snapshot().spatialAudioMode)
        h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x0510, byteArrayOf(9)))
        assertEquals(2, h.session.snapshot().spatialAudioMode)
    }

    @Test
    fun gameFeatureUsesReadbackNotOptimisticUpdate() {
        val h = Harness()
        h.session.requestGameMode(true)
        assertEquals(0x0403, frameCommand(h.oppo[0]))
        assertArrayEquals(hex("05 01"), payload(h.oppo[0]))
        assertNull(h.session.snapshot().gameModeEnabled)
        h.oppo.clear()

        h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x810D, hex("02 05 01 04 00")))
        assertEquals(true, h.session.snapshot().gameModeEnabled)

        h.session.requestGameMode(false)
        assertArrayEquals(hex("05 00"), payload(h.oppo[0]))
        assertEquals(true, h.session.snapshot().gameModeEnabled)
        h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x810D, hex("01 05 00")))
        assertEquals(false, h.session.snapshot().gameModeEnabled)
    }

    @Test
    fun byteByByteTransportChunksAreReassembled() {
        val h = Harness()
        val bytes = GaiaOppoCodec.buildOppoFrame(0x0204, hex("01 01 02 52"))
        bytes.forEach { h.session.handleOppoRx(byteArrayOf(it)) }
        assertEquals(-1, h.session.snapshot().leftBattery)
        assertEquals(82, h.session.snapshot().rightBattery)
        assertFalse(h.states.isEmpty())
    }

    @Test
    fun realDeviceBatteryWearAndStatusCapturesUpdateOnlyRealFields() {
        val h = Harness()
        h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x8106, hex("00 03 01 E4 02 E4 03 0A")))
        var snap = h.session.snapshot()
        assertEquals(100, snap.leftBattery)
        assertEquals(100, snap.rightBattery)
        assertEquals(10, snap.caseBattery)
        assertEquals(0x03, snap.chargingFlags)

        // 0x0204 payload 02 ... is a wear report, not battery or ANC.
        assertTrue(h.session.handleOppoRx(
            GaiaOppoCodec.buildOppoFrame(0x0204, hex("02 03 01 04 02 00 03 04")),
        ).isEmpty())
        snap = h.session.snapshot()
        assertEquals(100, snap.leftBattery)
        assertEquals(10, snap.caseBattery)
        assertNull(snap.noiseMode)

        h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(
            0x810D,
            hex("00 09 05 01 04 01 0B 01 11 01 13 01 18 01 06 01 27 01 28 00"),
        ))
        assertEquals(true, h.session.snapshot().gameModeEnabled)
        assertEquals(true, h.session.snapshot().hiResEnabled)

        val hiResOff = h.session.requestHiRes(false)
        assertEquals(2, hiResOff.size)
        assertEquals(0x0403, frameCommand(hiResOff[0]))
        assertArrayEquals(hex("18 00"), payload(hiResOff[0]))
        assertEquals(0x010D, frameCommand(hiResOff[1]))

        h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(
            0x810D,
            hex("00 04 05 01 11 01 18 00 1A 00"),
        ))
        assertEquals(false, h.session.snapshot().hiResEnabled)

        h.session.handleOppoRx(GaiaOppoCodec.buildOppoFrame(0x810C, hex("00 01 01 08 00")))
        assertEquals(NoiseMode.OFF, h.session.snapshot().noiseMode)
    }

    @Test
    fun failedWriterIsLoggedAndDoesNotThrowIntoBluetoothReceiver() {
        val logs = ArrayList<String>()
        val session = BridgeSession(
            oppoWriter = { error("socket gone") },
            logger = { logs += it },
        )
        val frames = session.requestNoiseMode(NoiseMode.OFF)
        assertEquals(1, frames.size)
        assertTrue(logs.any { it.contains("OPPO write failed") })
    }

    private fun frameCommand(frame: ByteArray): Int =
        if ((frame[0].toInt() and 0xFF) == 0xFF) {
            ((frame[6].toInt() and 0xFF) shl 8) or (frame[7].toInt() and 0xFF)
        } else {
            (frame[4].toInt() and 0xFF) or ((frame[5].toInt() and 0xFF) shl 8)
        }

    private fun payload(frame: ByteArray): ByteArray =
        frame.copyOfRange(9, frame.size)
}
