package dev.ecobridge.vivooppo.ui.main

import dev.ecobridge.vivooppo.ipc.BridgeState
import dev.ecobridge.vivooppo.ui.PopupHeroMediaStore
import dev.ecobridge.vivooppo.ui.format.UiLogEntry
import dev.ecobridge.vivooppo.ui.media.PopupPresetStore

/**
 * Strongly-typed SAF document request routing for [MainActivity] (replaces 6 loose int codes).
 */
internal enum class MainPickerRequest(
    val requestCode: Int,
    val slot: PopupHeroMediaStore.Slot,
    val isConfig: Boolean,
) {
    FULL_MEDIA(0x4503, PopupHeroMediaStore.Slot.FULL, isConfig = false),
    EARBUDS_MEDIA(0x4504, PopupHeroMediaStore.Slot.EARBUDS, isConfig = false),
    CASE_MEDIA(0x4505, PopupHeroMediaStore.Slot.CASE, isConfig = false),
    FULL_CONFIG(0x4506, PopupHeroMediaStore.Slot.FULL, isConfig = true),
    EARBUDS_CONFIG(0x4507, PopupHeroMediaStore.Slot.EARBUDS, isConfig = true),
    CASE_CONFIG(0x4508, PopupHeroMediaStore.Slot.CASE, isConfig = true);

    companion object {
        fun fromRequestCode(code: Int): MainPickerRequest? =
            entries.firstOrNull { it.requestCode == code }

        fun mediaForSlot(slot: PopupHeroMediaStore.Slot): MainPickerRequest = when (slot) {
            PopupHeroMediaStore.Slot.FULL -> FULL_MEDIA
            PopupHeroMediaStore.Slot.EARBUDS -> EARBUDS_MEDIA
            PopupHeroMediaStore.Slot.CASE -> CASE_MEDIA
        }

        fun configForSlot(slot: PopupHeroMediaStore.Slot): MainPickerRequest = when (slot) {
            PopupHeroMediaStore.Slot.FULL -> FULL_CONFIG
            PopupHeroMediaStore.Slot.EARBUDS -> EARBUDS_CONFIG
            PopupHeroMediaStore.Slot.CASE -> CASE_CONFIG
        }
    }
}

/**
 * Immutable page snapshot rendered by [MainActivity] with structural diffing so unchanged
 * cards, Drawables, and preset buttons are not reallocated on every polling tick (#3).
 */
internal data class MainUiState(
    val bridgeState: BridgeState?,
    val overlayGranted: Boolean,
    val notificationGranted: Boolean,
    val activePreset: PopupPresetStore.Preset?,
    val presetAvailability: Map<PopupPresetStore.Preset, Boolean>,
    val heroSummary: String,
    val logs: List<UiLogEntry>,
    val importing: Boolean = false,
) {
    val isConnected: Boolean get() = bridgeState?.connected == true
}
