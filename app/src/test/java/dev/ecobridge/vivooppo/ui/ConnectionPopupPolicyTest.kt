package dev.ecobridge.vivooppo.ui

import dev.ecobridge.vivooppo.ui.media.MediaFileClassifier

import dev.ecobridge.vivooppo.ipc.BridgeSettings
import dev.ecobridge.vivooppo.ipc.BridgeState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionPopupPolicyTest {
    private val enabledSettings = BridgeSettings(enabled = true, connectionPopupEnabled = true)

    private fun state(mac: String = "AA:BB:CC:DD:EE:01", connected: Boolean = true) = BridgeState(
        mac = mac,
        name = "OPPO Enco X3",
        leftBattery = 100,
        rightBattery = 95,
        caseBattery = 70,
        connected = connected,
        transport = if (connected) "CONNECTED" else "DISCONNECTED",
    )

    @Test
    fun triggersOnInitialConnect() {
        assertTrue(
            ConnectionPopupPolicy.shouldShowOnTransition(
                previous = null,
                next = state(),
                settings = enabledSettings,
                nowMs = 10_000L,
                lastShownAtMs = 0L,
                lastShownMac = "",
            ),
        )
    }

    @Test
    fun triggersOnDisconnectedToConnected() {
        assertTrue(
            ConnectionPopupPolicy.shouldShowOnTransition(
                previous = state(connected = false),
                next = state(connected = true),
                settings = enabledSettings,
                nowMs = 20_000L,
                lastShownAtMs = 1_000L,
                lastShownMac = "AA:BB:CC:DD:EE:01",
            ),
        )
    }

    @Test
    fun suppressesSteadyStateBatteryOrNoiseUpdates() {
        assertFalse(
            ConnectionPopupPolicy.shouldShowOnTransition(
                previous = state(mac = "AA:BB:CC:DD:EE:01", connected = true),
                next = state(mac = "aa:bb:cc:dd:ee:01", connected = true).copy(leftBattery = 88),
                settings = enabledSettings,
                nowMs = 25_000L,
                lastShownAtMs = 0L,
                lastShownMac = "",
            ),
        )
    }

    @Test
    fun triggersWhenConnectedMacChanges() {
        assertTrue(
            ConnectionPopupPolicy.shouldShowOnTransition(
                previous = state(mac = "AA:BB:CC:DD:EE:01", connected = true),
                next = state(mac = "AA:BB:CC:DD:EE:02", connected = true),
                settings = enabledSettings,
                nowMs = 25_000L,
                lastShownAtMs = 20_000L,
                lastShownMac = "AA:BB:CC:DD:EE:01",
            ),
        )
    }

    @Test
    fun suppressesRapidReconnectFlapWithinCooldown() {
        assertFalse(
            ConnectionPopupPolicy.shouldShowOnTransition(
                previous = state(connected = false),
                next = state(connected = true),
                settings = enabledSettings,
                nowMs = 15_000L,
                lastShownAtMs = 10_000L,
                lastShownMac = "AA:BB:CC:DD:EE:01",
            ),
        )
    }

    @Test
    fun respectsDisabledSettingAndDisconnect() {
        assertFalse(
            ConnectionPopupPolicy.shouldShowOnTransition(
                previous = state(connected = false),
                next = state(connected = true),
                settings = BridgeSettings(enabled = true, connectionPopupEnabled = false),
                nowMs = 20_000L,
                lastShownAtMs = 0L,
                lastShownMac = "",
            ),
        )
        assertFalse(
            ConnectionPopupPolicy.shouldShowOnTransition(
                previous = state(connected = true),
                next = state(connected = false),
                settings = enabledSettings,
                nowMs = 20_000L,
                lastShownAtMs = 0L,
                lastShownMac = "",
            ),
        )
    }

    @Test
    fun bridgeSettingsJsonDefaultsPopupEnabledForOldPayloads() {
        val legacy = BridgeSettings.fromJson("""{"targetMac":"AA:BB:CC:DD:EE:01","enabled":true}""")
        assertTrue(legacy.connectionPopupEnabled)

        val disabled = legacy.copy(connectionPopupEnabled = false)
        assertFalse(BridgeSettings.fromJson(disabled.toJson()).connectionPopupEnabled)
    }

    @Test
    fun heroMediaSizeAndHeaderGuardsWorkForImagesAndVideos() {
        assertFalse(PopupHeroMediaStore.isAllowedByteSize(0L, MediaFileClassifier.MediaKind.IMAGE))
        assertFalse(PopupHeroMediaStore.isAllowedByteSize(-1L, MediaFileClassifier.MediaKind.IMAGE))
        assertTrue(PopupHeroMediaStore.isAllowedByteSize(1024L, MediaFileClassifier.MediaKind.IMAGE))
        assertTrue(PopupHeroMediaStore.isAllowedByteSize(PopupHeroMediaStore.MAX_IMAGE_BYTES, MediaFileClassifier.MediaKind.IMAGE))
        assertFalse(PopupHeroMediaStore.isAllowedByteSize(PopupHeroMediaStore.MAX_IMAGE_BYTES + 1L, MediaFileClassifier.MediaKind.IMAGE))
        assertTrue(PopupHeroMediaStore.isAllowedByteSize(PopupHeroMediaStore.MAX_VIDEO_BYTES, MediaFileClassifier.MediaKind.VIDEO))
        assertFalse(PopupHeroMediaStore.isAllowedByteSize(PopupHeroMediaStore.MAX_VIDEO_BYTES + 1L, MediaFileClassifier.MediaKind.VIDEO))

        assertTrue(PopupHeroMediaStore.classifyMimeType("video/mp4") == MediaFileClassifier.MediaKind.VIDEO)
        assertTrue(PopupHeroMediaStore.classifyMimeType("image/webp") == MediaFileClassifier.MediaKind.IMAGE)

        val mp4Header = byteArrayOf(0, 0, 0, 0x20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte())
        val webmHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)
        val pngHeader = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        assertTrue(PopupHeroMediaStore.detectVideoHeader(mp4Header))
        assertTrue(PopupHeroMediaStore.detectVideoHeader(webmHeader))
        assertFalse(PopupHeroMediaStore.detectVideoHeader(pngHeader))
    }

    @Test
    fun earbudsOnlyModeTriggersOnlyWhenBudsKnownAndCaseMissing() {
        assertTrue(
            ConnectionPopupPolicy.shouldShowEarbudsOnly(
                state().copy(leftBattery = 100, rightBattery = 100, caseBattery = -1),
            ),
        )
        assertTrue(
            ConnectionPopupPolicy.shouldShowEarbudsOnly(
                state().copy(leftBattery = 85, rightBattery = -1, caseBattery = -1),
            ),
        )
        assertTrue(
            ConnectionPopupPolicy.shouldShowEarbudsOnly(
                state().copy(leftBattery = -1, rightBattery = 72, caseBattery = -1),
            ),
        )
        // 0% is a valid reported case battery, so keep showing the case slot.
        assertFalse(
            ConnectionPopupPolicy.shouldShowEarbudsOnly(
                state().copy(leftBattery = 100, rightBattery = 100, caseBattery = 0),
            ),
        )
        assertFalse(
            ConnectionPopupPolicy.shouldShowEarbudsOnly(
                state().copy(leftBattery = 100, rightBattery = 100, caseBattery = 10),
            ),
        )
        assertFalse(
            ConnectionPopupPolicy.shouldShowEarbudsOnly(
                state().copy(leftBattery = -1, rightBattery = -1, caseBattery = -1),
            ),
        )
        assertFalse(
            ConnectionPopupPolicy.shouldShowEarbudsOnly(
                state().copy(leftBattery = -1, rightBattery = -1, caseBattery = 50),
            ),
        )
    }
}
