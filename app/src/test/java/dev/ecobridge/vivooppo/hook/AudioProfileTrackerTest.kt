package dev.ecobridge.vivooppo.hook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioProfileTrackerTest {
    @Test
    fun bothProfilesDisconnectedOnlyWhenBothExplicitlyFalse() {
        val tracker = AudioProfileTracker()
        val mac = "AA:BB:CC:DD:EE:01"

        tracker.update(mac, AudioProfileTracker.Profile.A2DP, connected = false)
        assertFalse(tracker.bothDisconnected(mac))
        assertTrue(tracker.shouldVerifyRemainingProfile(mac, AudioProfileTracker.Profile.A2DP))

        tracker.update(mac.lowercase(), AudioProfileTracker.Profile.HEADSET, connected = true)
        assertFalse(tracker.bothDisconnected(mac))
        assertTrue(tracker.hasConnectedProfile(mac))
        assertTrue(tracker.shouldVerifyRemainingProfile(mac, AudioProfileTracker.Profile.A2DP))

        tracker.update(mac, AudioProfileTracker.Profile.HEADSET, connected = false)
        assertTrue(tracker.bothDisconnected(mac))
        assertFalse(tracker.hasConnectedProfile(mac))
        assertFalse(tracker.shouldVerifyRemainingProfile(mac, AudioProfileTracker.Profile.A2DP))
    }

    @Test
    fun aclDisconnectMatchesStaleLastKnownOrPersistedMac() {
        assertTrue(
            AudioProfileTracker.matchesDisconnectCandidate(
                eventMac = "aa:bb:cc:dd:ee:02",
                activeMac = null,
                lastKnownMac = "AA:BB:CC:DD:EE:02",
                persistedConnectedMac = null,
            ),
        )
        assertTrue(
            AudioProfileTracker.matchesDisconnectCandidate(
                eventMac = "AA:BB:CC:DD:EE:03",
                activeMac = null,
                lastKnownMac = null,
                persistedConnectedMac = "aa:bb:cc:dd:ee:03",
            ),
        )
        assertFalse(
            AudioProfileTracker.matchesDisconnectCandidate(
                eventMac = "11:22:33:44:55:66",
                activeMac = "AA:BB:CC:DD:EE:01",
                lastKnownMac = "AA:BB:CC:DD:EE:02",
                persistedConnectedMac = "AA:BB:CC:DD:EE:03",
            ),
        )
    }

    @Test
    fun staleConnectedMacDetectedWhenAbsentFromConnectedProfiles() {
        assertEquals(
            "AA:BB:CC:DD:EE:01",
            AudioProfileTracker.staleConnectedMac(
                activeMac = null,
                persistedConnectedMac = "aa:bb:cc:dd:ee:01",
                connectedMacs = setOf("11:22:33:44:55:66"),
            ),
        )
        assertNull(
            AudioProfileTracker.staleConnectedMac(
                activeMac = "AA:BB:CC:DD:EE:01",
                persistedConnectedMac = "AA:BB:CC:DD:EE:01",
                connectedMacs = setOf("aa:bb:cc:dd:ee:01", "11:22:33:44:55:66"),
            ),
        )
    }
}
