package dev.ecobridge.vivooppo.config

import dev.ecobridge.vivooppo.ipc.BridgeControl
import dev.ecobridge.vivooppo.ipc.BridgeAction
import dev.ecobridge.vivooppo.ipc.BridgeSettings
import dev.ecobridge.vivooppo.ipc.BridgeState
import dev.ecobridge.vivooppo.protocol.NoiseMode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeConfigTest {
    @Test
    fun targetNameRequiresEncoX3AndExcludesSiblingModels() {
        assertTrue(BridgeConfig.isEncoX3Name("OPPO Enco X3"))
        assertTrue(BridgeConfig.isEncoX3Name("oppo enco-x3"))
        assertFalse(BridgeConfig.isEncoX3Name("OPPO Enco X3i"))
        assertFalse(BridgeConfig.isEncoX3Name("OPPO Enco X3s"))
        assertFalse(BridgeConfig.isEncoX3Name("OPPO Enco Free4"))
        assertFalse(BridgeConfig.isEncoX3Name(null))
    }

    @Test
    fun settingsRoundTripKeepsMacNormalizedAndSafeDefaultsApply() {
        val settings = BridgeSettings(
            targetMac = " aa:bb:cc:dd:ee:ff ",
            matchByName = false,
            verboseLogging = false,
            enabled = false,
        )
        val parsed = BridgeSettings.fromJson(settings.toJson())
        assertEquals("AA:BB:CC:DD:EE:FF", parsed.targetMac)
        assertFalse(parsed.matchByName)
        assertFalse(parsed.verboseLogging)
        assertFalse(parsed.enabled)
        assertEquals(BridgeSettings(), BridgeSettings.fromJson("not-json"))
        assertEquals(BridgeSettings(), BridgeSettings.fromJson(null))
    }

    @Test
    fun stateJsonPreservesNullableFieldsAndProtocolRevision() {
        val state = BridgeState(
            mac = "AA:BB:CC:DD:EE:FF",
            name = "OPPO Enco X3",
            leftBattery = 83,
            rightBattery = 82,
            caseBattery = 95,
            chargingFlags = 4,
            noiseMode = NoiseMode.ANC,
            spatialAudioMode = 2,
            gameModeEnabled = null,
            connected = true,
            transport = "CONNECTED",
            protocolRevision = 1,
        )
        val parsed = BridgeState.fromJson(state.toJson())!!
        assertEquals(state, parsed)
        val unknown = BridgeState()
        assertNull(BridgeState.fromJson(unknown.toJson())?.noiseMode)
        assertNull(BridgeState.fromJson(unknown.toJson())?.gameModeEnabled)
        assertNull(BridgeState.fromJson("{broken"))
    }

    @Test
    fun controlEnvelopeContainsMonotonicIdAndTypedAction() {
        val control = BridgeControl(mac = "AA", action = BridgeAction.SET_NOISE, value = NoiseMode.TRANSPARENCY.vivoWireValue)
        val json = JSONObject(control.toJson().toString())
        assertEquals("SET_NOISE", json.getString("action"))
        assertEquals(2, json.getInt("value"))
        assertTrue(json.getString("id").isNotBlank())
        assertEquals(control.id, json.getString("id"))
    }
}
