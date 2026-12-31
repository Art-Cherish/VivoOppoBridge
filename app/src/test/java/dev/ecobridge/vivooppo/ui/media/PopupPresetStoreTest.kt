package dev.ecobridge.vivooppo.ui.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PopupPresetStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun switchingPresetsKeepsDirectoriesIsolatedAndFallsBackWhenUnset() {
        val filesDir = temp.newFolder("files")
        val slots = listOf("popup_hero_media", "popup_hero_earbuds", "popup_hero_case")

        assertNull(PopupPresetStore.activePreset(filesDir))
        assertEquals(filesDir, PopupPresetStore.activeDir(filesDir))
        assertFalse(PopupPresetStore.hasPresetMedia(filesDir, PopupPresetStore.Preset.MODEL, slots))

        val modelDir = PopupPresetStore.presetDir(filesDir, PopupPresetStore.Preset.MODEL).apply { mkdirs() }
        File(modelDir, "popup_hero_media").writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(PopupPresetStore.hasPresetMedia(filesDir, PopupPresetStore.Preset.MODEL, slots))
        assertFalse(PopupPresetStore.hasPresetMedia(filesDir, PopupPresetStore.Preset.VIDEO, slots))

        assertTrue(PopupPresetStore.setActivePreset(filesDir, PopupPresetStore.Preset.MODEL))
        assertEquals(PopupPresetStore.Preset.MODEL, PopupPresetStore.activePreset(filesDir))
        assertEquals(modelDir, PopupPresetStore.activeDir(filesDir))

        assertTrue(PopupPresetStore.setActivePreset(filesDir, null))
        assertNull(PopupPresetStore.activePreset(filesDir))
        assertEquals(filesDir, PopupPresetStore.activeDir(filesDir))
        assertTrue(File(modelDir, "popup_hero_media").isFile)
    }

    @Test
    fun unknownActivePresetMarkerReturnsNullSafely() {
        val filesDir = temp.newFolder("files2")
        val root = PopupPresetStore.presetsRoot(filesDir).apply { mkdirs() }
        File(root, PopupPresetStore.ACTIVE_PRESET_FILE).writeText("  UNKNOWN_PRESET  ")
        assertNull(PopupPresetStore.activePreset(filesDir))
        assertEquals(filesDir, PopupPresetStore.activeDir(filesDir))
    }
}
