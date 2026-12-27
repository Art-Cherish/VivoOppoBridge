package dev.ecobridge.vivooppo.ipc

import dev.ecobridge.vivooppo.protocol.NoiseMode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginConnectCenterPayloadsTest {
    private val state = BridgeState(
        mac = "AA:BB:CC:DD:EE:FF",
        name = "OPPO Enco X3",
        leftBattery = 100,
        rightBattery = 100,
        caseBattery = 10,
        chargingFlags = 0x03,
        noiseMode = NoiseMode.OFF,
        connected = true,
        transport = "CONNECTED",
        updatedAt = 1L,
    )

    @Test
    fun batteryAndNoisePropertiesUseTheFieldsConsumedByTwsControlParse() {
        val battery = OriginConnectCenterPayloads.batteryProperty(state)!!
        assertEquals("battery", battery.getString("property"))
        assertEquals(100, battery.getInt("headsetLeft"))
        assertEquals(100, battery.getInt("headsetRight"))
        assertEquals(10, battery.getInt("headsetBox"))
        assertEquals(100, battery.getInt("headsetAll"))
        assertEquals(3, battery.getInt("chargingState"))
        assertEquals(2, battery.getInt("earphoneType"))

        val noise = OriginConnectCenterPayloads.noiseProperty(state.noiseMode)!!
        assertEquals("twsconn_noice_reduction", noise.getString("property"))
        assertEquals("key_close", noise.getString("option"))
        assertNull(OriginConnectCenterPayloads.noiseProperty(null))
        assertNull(OriginConnectCenterPayloads.batteryProperty(BridgeState()))
    }

    @Test
    fun businessAndPropertyListPayloadsMatchRealOriginOsContracts() {
        val business = JSONObject(
            OriginConnectCenterPayloads.businessJson(state.mac, OriginConnectCenterPayloads.noiseProperty(NoiseMode.ANC)!!),
        )
        val connection = business.getJSONArray("connections").getJSONObject(0)
        assertEquals(state.mac, connection.getString("deviceId"))
        assertEquals(1, connection.getInt("connectType"))
        assertEquals(2, connection.getInt("connectState"))
        val property = business.getJSONObject("propertyChange")
        assertEquals("twsconn_noice_reduction", property.getString("property"))
        assertEquals("key_noice_reduction", property.getString("option"))

        val root = JSONObject(OriginConnectCenterPayloads.propertyListJson(state))
        val items = root.getJSONArray("propertyJson")
        assertEquals(2, items.length())
        assertEquals("battery", items.getJSONObject(0).getString("property"))
        assertEquals("twsconn_noice_reduction", items.getJSONObject(1).getString("property"))

        val bluetoothNoise = JSONObject(
            OriginConnectCenterPayloads.propertyChangeJson(OriginConnectCenterPayloads.noiseProperty(NoiseMode.ANC)!!),
        )
        assertEquals(setOf("propertyChange"), bluetoothNoise.keys().asSequence().toSet())
        assertEquals("key_noice_reduction", bluetoothNoise.getJSONObject("propertyChange").getString("option"))
    }

    @Test
    fun mergeKeepsOriginalBatteryAndReplacesStaleNoise() {
        val original = JSONObject().put(
            "propertyJson",
            org.json.JSONArray()
                .put(JSONObject().put("property", "battery").put("headsetLeft", 1))
                .put(JSONObject().put("property", "twsconn_noice_reduction").put("option", "key_noice_reduction")),
        ).toString()
        val merged = JSONObject(
            OriginConnectCenterPayloads.mergePropertyJson(original, state.copy(noiseMode = NoiseMode.TRANSPARENCY)),
        ).getJSONArray("propertyJson")
        assertEquals(2, merged.length())
        val battery = merged.getJSONObject(0)
        assertEquals("battery", battery.getString("property"))
        assertEquals(1, battery.getInt("headsetLeft"))
        val noise = merged.getJSONObject(1)
        assertEquals("key_transparent", noise.getString("option"))
    }

    @Test
    fun serviceOptionAndDispatchContractsAreStrictlyScoped() {
        assertEquals(listOf("twsconn_noice_reduction"), OriginConnectCenterPayloads.NOISE_SERVICES)
        assertEquals(
            listOf("key_noice_reduction", "key_transparent", "key_close"),
            OriginConnectCenterPayloads.NOISE_OPTIONS,
        )
        val parsed = OriginConnectCenterPayloads.parseNoiseDispatch(
            """{"serviceId":"twsconn_noice_reduction","deviceId":"aa:bb:cc:dd:ee:ff","option":"key_transparent"}""",
        )!!
        assertEquals("AA:BB:CC:DD:EE:FF", parsed.first)
        assertEquals(NoiseMode.TRANSPARENCY, parsed.second)
        assertNull(OriginConnectCenterPayloads.parseNoiseDispatch("""{"serviceId":"other","deviceId":"AA"}"""))
        assertNull(OriginConnectCenterPayloads.parseNoiseDispatch("not-json"))
        assertNotNull(OriginConnectCenterPayloads.batteryProperty(state))
        assertTrue(OriginConnectCenterPayloads.NOISE_SERVICE in OriginConnectCenterPayloads.NOISE_SERVICES)
    }

    @Test
    fun connectDispatchRecognizesOnlyTheCenterReconnectAction() {
        assertEquals(
            "AA:BB:CC:DD:EE:FF",
            OriginConnectCenterPayloads.parseConnectDispatch(
                """{"event":"Connect","deviceId":"aa:bb:cc:dd:ee:ff","option":"","serviceId":""}""",
            ),
        )
        assertNull(OriginConnectCenterPayloads.parseConnectDispatch("""{"event":"openA2dp","deviceId":"AA"}"""))
        assertNull(OriginConnectCenterPayloads.parseConnectDispatch("""{"event":"InvokeService","deviceId":"AA"}"""))
        assertNull(OriginConnectCenterPayloads.parseConnectDispatch("""{"event":"Connect","deviceId":""}"""))
        assertNull(OriginConnectCenterPayloads.parseConnectDispatch("not-json"))
    }

    @Test
    fun reconnectControlRoundTripsWithTheTargetMac() {
        val control = BridgeControl(mac = "AA:BB:CC:DD:EE:FF", action = BridgeAction.RECONNECT)
        val json = control.toJson().toString()
        assertEquals("RECONNECT", JSONObject(json).getString("action"))
        assertEquals("AA:BB:CC:DD:EE:FF", JSONObject(json).getString("mac"))
        val restored = parseControl(JSONObject(json))!!
        assertEquals(control.id, restored.id)
        assertEquals(BridgeAction.RECONNECT, restored.action)
        assertEquals(control.mac, restored.mac)
    }
}
