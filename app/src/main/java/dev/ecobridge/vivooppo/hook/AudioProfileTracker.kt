package dev.ecobridge.vivooppo.hook

/**
 * Pure per-device A2DP/HFP state and disconnect-decision helper (JVM-testable, no Android deps).
 */
internal class AudioProfileTracker {
    enum class Profile { A2DP, HEADSET }

    private data class Entry(
        var a2dp: Boolean? = null,
        var headset: Boolean? = null,
    )

    private val entries = HashMap<String, Entry>()

    @Synchronized
    fun update(mac: String?, profile: Profile, connected: Boolean) {
        val key = normalize(mac) ?: return
        val entry = entries.getOrPut(key) { Entry() }
        when (profile) {
            Profile.A2DP -> entry.a2dp = connected
            Profile.HEADSET -> entry.headset = connected
        }
    }

    @Synchronized
    fun remove(mac: String?) {
        val key = normalize(mac) ?: return
        entries.remove(key)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun hasConnectedProfile(mac: String?): Boolean {
        val entry = entries[normalize(mac) ?: return false] ?: return false
        return entry.a2dp == true || entry.headset == true
    }

    @Synchronized
    fun bothDisconnected(mac: String?): Boolean {
        val entry = entries[normalize(mac) ?: return false] ?: return false
        return entry.a2dp == false && entry.headset == false
    }

    @Synchronized
    fun otherProfile(profile: Profile): Profile =
        if (profile == Profile.A2DP) Profile.HEADSET else Profile.A2DP

    @Synchronized
    fun shouldVerifyRemainingProfile(mac: String?, dropped: Profile): Boolean {
        val entry = entries[normalize(mac) ?: return false] ?: return false
        val remaining = if (dropped == Profile.A2DP) entry.headset else entry.a2dp
        return remaining != false
    }

    companion object {
        fun normalize(mac: String?): String? =
            mac?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }

        /**
         * Triggers disconnect even if activeMac was already cleared (e.g. RFCOMM EOF arrived
         * before ACL_DISCONNECTED or after a process restart), as long as the event MAC matches
         * any active, last-known, or persisted connected target MAC.
         */
        fun matchesDisconnectCandidate(
            eventMac: String?,
            activeMac: String?,
            lastKnownMac: String?,
            persistedConnectedMac: String?,
        ): Boolean {
            val target = normalize(eventMac) ?: return false
            return target == normalize(activeMac) ||
                target == normalize(lastKnownMac) ||
                target == normalize(persistedConnectedMac)
        }

        /**
         * Returns the stale connected MAC to clean up when connected profile scanning succeeded
         * and no longer contains that MAC.
         */
        fun staleConnectedMac(
            activeMac: String?,
            persistedConnectedMac: String?,
            connectedMacs: Set<String>,
        ): String? {
            val normalizedSet = connectedMacs.mapNotNull(::normalize).toSet()
            val candidate = normalize(activeMac) ?: normalize(persistedConnectedMac) ?: return null
            return candidate.takeIf { it !in normalizedSet }
        }
    }
}
