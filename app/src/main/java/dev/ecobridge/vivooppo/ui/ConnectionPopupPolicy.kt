package dev.ecobridge.vivooppo.ui

import dev.ecobridge.vivooppo.ipc.BridgeSettings
import dev.ecobridge.vivooppo.ipc.BridgeState

/**
 * Pure transition logic deciding when a real bridge update should trigger the connection popup.
 * Kept free of Android framework imports so it is directly exercised by JVM unit tests.
 */
object ConnectionPopupPolicy {
    const val DEFAULT_COOLDOWN_MS = 8_000L

    fun shouldShowOnTransition(
        previous: BridgeState?,
        next: BridgeState?,
        settings: BridgeSettings,
        nowMs: Long,
        lastShownAtMs: Long,
        lastShownMac: String,
        cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    ): Boolean {
        if (!settings.enabled || !settings.connectionPopupEnabled) return false
        if (next == null || !next.connected) return false
        val nextMac = next.mac.trim().uppercase()
        if (nextMac.isEmpty()) return false

        val alreadyConnectedSameMac = previous?.connected == true &&
            previous.mac.trim().equals(nextMac, ignoreCase = true)
        if (alreadyConnectedSameMac) return false

        val sameAsRecentlyShown = lastShownAtMs > 0L &&
            lastShownMac.trim().equals(nextMac, ignoreCase = true) &&
            (nowMs - lastShownAtMs) in 0 until cooldownMs
        if (sameAsRecentlyShown) return false

        return true
    }

    /**
     * When at least one earbud reports a valid battery (0..100) while the charging case has no
     * valid reading (sleeping / drained / unreachable), show the centered earbuds-only popup.
     */
    fun shouldShowEarbudsOnly(state: BridgeState): Boolean {
        val hasEarbudBattery = state.leftBattery in 0..100 || state.rightBattery in 0..100
        val hasCaseBattery = state.caseBattery in 0..100
        return hasEarbudBattery && !hasCaseBattery
    }
}
