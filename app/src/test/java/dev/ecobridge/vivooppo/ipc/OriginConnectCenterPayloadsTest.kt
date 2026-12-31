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
        assertEquals(4, items.length())
        assertEquals("battery", items.getJSONObject(0).getString("property"))
        assertEquals("twsconn_noice_reduction", items.getJSONObject(1).getString("property"))
        assertEquals("bluetooth_spatial_audio", items.getJSONObject(2).getString("property"))
        assertEquals("key_close", items.getJSONObject(2).getString("option"))
        assertEquals("vdfs_find_earphone", items.getJSONObject(3).getString("property"))
        assertEquals("key_stop_ring", items.getJSONObject(3).getString("option"))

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
                .put(JSONObject().put("property", "twsconn_noice_reduction").put("option", "key_noice_reduction"))
                .put(JSONObject().put("property", "bluetooth_spatial_audio").put("option", "key_close"))
                .put(JSONObject().put("property", "vdfs_find_earphone").put("option", "key_stop_ring")),
        ).toString()
        val merged = JSONObject(
            OriginConnectCenterPayloads.mergePropertyJson(
                original,
                state.copy(noiseMode = NoiseMode.TRANSPARENCY, spatialAudioMode = 2),
                ringing = true,
            ),
        ).getJSONArray("propertyJson")
        assertEquals(4, merged.length())
        val battery = merged.getJSONObject(0)
        assertEquals("battery", battery.getString("property"))
        assertEquals(1, battery.getInt("headsetLeft"))
        assertEquals("key_transparent", merged.getJSONObject(1).getString("option"))
        assertEquals("key_open", merged.getJSONObject(2).getString("option"))
        assertEquals("key_start_ring", merged.getJSONObject(3).getString("option"))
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
        assertEquals(
            listOf("twsconn_noice_reduction", "bluetooth_spatial_audio", "vdfs_find_earphone"),
            OriginConnectCenterPayloads.ALL_SERVICES,
        )
        assertEquals(
            listOf("key_close", "key_open"),
            OriginConnectCenterPayloads.SPATIAL_OPTIONS,
        )
        assertEquals(
            "AA:BB:CC:DD:EE:FF" to true,
            OriginConnectCenterPayloads.parseSpatialDispatch(
                """{"serviceId":"bluetooth_spatial_audio","deviceId":"aa:bb:cc:dd:ee:ff","option":"key_open"}""",
            ),
        )
        assertEquals(
            "AA:BB:CC:DD:EE:FF" to false,
            OriginConnectCenterPayloads.parseSpatialDispatch(
                """{"serviceId":"bluetooth_spatial_audio","deviceId":"AA:BB:CC:DD:EE:FF","option":"key_close"}""",
            ),
        )
        assertNull(OriginConnectCenterPayloads.parseSpatialDispatch("""{"serviceId":"bluetooth_spatial_audio","deviceId":"AA","option":"bad"}"""))
        assertEquals(
            "AA:BB:CC:DD:EE:FF" to true,
            OriginConnectCenterPayloads.parseFindDispatch(
                """{"serviceId":"vdfs_find_earphone","deviceId":"aa:bb:cc:dd:ee:ff","option":"key_start_ring"}""",
            ),
        )
        assertEquals(
            "AA:BB:CC:DD:EE:FF" to false,
            OriginConnectCenterPayloads.parseFindDispatch(
                """{"serviceId":"vdfs_find_earphone","deviceId":"AA:BB:CC:DD:EE:FF","option":"key_stop_ring"}""",
            ),
        )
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

    @Test
    fun findEarphoneControlRoundTripsWithTargetMacAndFlag() {
        val start = BridgeControl(mac = "AA:BB:CC:DD:EE:FF", action = BridgeAction.FIND_EARPHONE, value = 1)
        val restored = parseControl(JSONObject(start.toJson().toString()))!!
        assertEquals(BridgeAction.FIND_EARPHONE, restored.action)
        assertEquals(1, restored.value)
        assertEquals("AA:BB:CC:DD:EE:FF", restored.mac)
    }
}
