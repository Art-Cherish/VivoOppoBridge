package dev.ecobridge.vivooppo.ipc

import dev.ecobridge.vivooppo.protocol.NoiseMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class A2dpCodecModelsTest {
    private val lhdcCap = A2dpCodecCapability(
        codecType = A2dpCodecConstants.CODEC_TYPE_LHDC_V5,
        codecName = "LHDC V5",
        sampleRateMask = A2dpCodecConstants.SAMPLE_RATE_44100 or
            A2dpCodecConstants.SAMPLE_RATE_48000 or
            A2dpCodecConstants.SAMPLE_RATE_96000 or
            A2dpCodecConstants.SAMPLE_RATE_192000,
        bitsPerSampleMask = A2dpCodecConstants.BITS_PER_SAMPLE_16 or A2dpCodecConstants.BITS_PER_SAMPLE_24,
        channelModeMask = A2dpCodecConstants.CHANNEL_MODE_STEREO,
    )

    private val aacCap = A2dpCodecCapability(
        codecType = A2dpCodecConstants.CODEC_TYPE_AAC,
        codecName = "AAC",
        sampleRateMask = A2dpCodecConstants.SAMPLE_RATE_44100,
        bitsPerSampleMask = A2dpCodecConstants.BITS_PER_SAMPLE_16,
        channelModeMask = A2dpCodecConstants.CHANNEL_MODE_STEREO,
    )

    @Test
    fun lhdcV5SupportsAllFourStandardRatesAndOnly16Or24Bits() {
        assertEquals(listOf(44100, 48000, 96000, 192000), lhdcCap.displaySampleRates())
        assertTrue(lhdcCap.supportsSampleRateHz(44100))
        assertTrue(lhdcCap.supportsSampleRateHz(48000))
        assertTrue(lhdcCap.supportsSampleRateHz(96000))
        assertTrue(lhdcCap.supportsSampleRateHz(192000))
        assertFalse(lhdcCap.supportsSampleRateHz(88200))
        assertTrue(lhdcCap.supportsBits(16))
        assertTrue(lhdcCap.supportsBits(24))
        assertFalse(lhdcCap.supportsBits(32))
        assertEquals(A2dpCodecConstants.SAMPLE_RATE_96000, lhdcCap.defaultSampleRateMask(96000))
        assertEquals(A2dpCodecConstants.BITS_PER_SAMPLE_24, lhdcCap.defaultBitsMask(24))
    }

    @Test
    fun aacMarksHigherRatesAndBitsUnsupported() {
        assertTrue(aacCap.supportsSampleRateHz(44100))
        assertFalse(aacCap.supportsSampleRateHz(48000))
        assertFalse(aacCap.supportsSampleRateHz(96000))
        assertFalse(aacCap.supportsSampleRateHz(192000))
        assertTrue(aacCap.supportsBits(16))
        assertFalse(aacCap.supportsBits(24))
        assertFalse(aacCap.supportsBits(32))
        assertEquals(A2dpCodecConstants.SAMPLE_RATE_44100, aacCap.defaultSampleRateMask(96000))
        assertEquals(A2dpCodecConstants.BITS_PER_SAMPLE_16, aacCap.defaultBitsMask(24))
    }

    @Test
    fun bridgeStateAndControlRoundtripCodecMetadata() {
        val snap = A2dpCodecSnapshot(
            codecType = A2dpCodecConstants.CODEC_TYPE_LHDC_V5,
            codecName = "LHDC V5",
            sampleRateMask = A2dpCodecConstants.SAMPLE_RATE_96000,
            bitsPerSampleMask = A2dpCodecConstants.BITS_PER_SAMPLE_24,
            channelModeMask = A2dpCodecConstants.CHANNEL_MODE_STEREO,
            codecSpecific1 = 34045961L,
            selectable = listOf(lhdcCap, aacCap),
        )
        val state = BridgeState(
            mac = "AA:BB:CC:DD:EE:FF",
            name = "OPPO Enco X3",
            leftBattery = 100,
            rightBattery = 100,
            caseBattery = 60,
            noiseMode = NoiseMode.ANC,
            spatialAudioMode = 0,
            hiResEnabled = true,
            a2dpCodec = snap,
            connected = true,
            transport = "CONNECTED",
        )
        val parsed = BridgeState.fromJson(state.toJson())
        assertNotNull(parsed)
        assertEquals(true, parsed!!.hiResEnabled)
        assertEquals("LHDC V5 · 96k · 24bit", parsed.a2dpCodec!!.summaryShort())
        assertEquals(2, parsed.a2dpCodec!!.selectable.size)
        assertEquals(34045961L, parsed.a2dpCodec!!.codecSpecific1)
        assertTrue(parsed.a2dpCodec!!.findLhdcV5Capability() != null)
        assertTrue(parsed.a2dpCodec!!.findAacCapability() != null)

        val req = A2dpCodecRequest(
            codecType = A2dpCodecConstants.CODEC_TYPE_LHDC_V5,
            sampleRateMask = A2dpCodecConstants.SAMPLE_RATE_96000,
            bitsPerSampleMask = A2dpCodecConstants.BITS_PER_SAMPLE_24,
            channelModeMask = A2dpCodecConstants.CHANNEL_MODE_STEREO,
        )
        val control = BridgeControl(
            mac = "AA:BB:CC:DD:EE:FF",
            action = BridgeAction.SET_A2DP_CODEC,
            payload = req.toJsonString(),
        )
        val parsedControl = parseControl(control.toJson())
        assertNotNull(parsedControl)
        assertEquals(BridgeAction.SET_A2DP_CODEC, parsedControl!!.action)
        val parsedReq = A2dpCodecRequest.fromJson(parsedControl.payload)
        assertEquals(req, parsedReq)
    }
}
