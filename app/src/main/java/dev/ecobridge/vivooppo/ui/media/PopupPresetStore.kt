package dev.ecobridge.vivooppo.ui.media

import android.content.Context
import java.io.File
import java.util.Locale

/**
 * Manages strictly isolated local popup visual presets under `filesDir/popup_presets/{model,images,video}/`.
 * Switching presets only updates `active_preset.txt`, never copying or deleting assets between presets.
 *
 * File-based overloads keep directory logic directly testable on the JVM.
 */
object PopupPresetStore {
    enum class Preset(val id: String, val shortLabel: String) {
        MODEL("model", "方案1：模型"),
        IMAGES("images", "方案2：图片"),
        VIDEO("video", "方案3：视频");

        companion object {
            fun fromId(raw: String?): Preset? {
                val cleaned = raw?.trim()?.lowercase(Locale.US) ?: return null
                return entries.firstOrNull { it.id == cleaned }
            }
        }
    }

    const val PRESETS_DIR = "popup_presets"
    const val ACTIVE_PRESET_FILE = "active_preset.txt"

    fun presetsRoot(filesDir: File): File = File(filesDir, PRESETS_DIR)

    fun presetDir(filesDir: File, preset: Preset): File = File(presetsRoot(filesDir), preset.id)

    fun activePreset(filesDir: File): Preset? = runCatching {
        val marker = File(presetsRoot(filesDir), ACTIVE_PRESET_FILE)
        if (!marker.isFile) return null
        Preset.fromId(marker.readText(Charsets.UTF_8))
    }.getOrNull()

    fun setActivePreset(filesDir: File, preset: Preset?): Boolean = runCatching {
        val root = presetsRoot(filesDir)
        val marker = File(root, ACTIVE_PRESET_FILE)
        if (preset == null) {
            return@runCatching !marker.exists() || marker.delete()
        }
        if (!root.exists() && !root.mkdirs()) return@runCatching false
        marker.writeText(preset.id, Charsets.UTF_8)
        true
    }.getOrDefault(false)

    fun hasPresetMedia(filesDir: File, preset: Preset, slotFileNames: Iterable<String>): Boolean {
        val dir = presetDir(filesDir, preset)
        return slotFileNames.any { name ->
            val file = File(dir, name)
            file.isFile && file.length() > 0L
        }
    }

    fun activeDir(filesDir: File): File {
        val preset = activePreset(filesDir)
        return if (preset != null) presetDir(filesDir, preset) else filesDir
    }

    fun presetsRoot(context: Context): File =
        presetsRoot(context.applicationContext.filesDir)

    fun presetDir(context: Context, preset: Preset): File =
        presetDir(context.applicationContext.filesDir, preset)

    fun activePreset(context: Context): Preset? =
        activePreset(context.applicationContext.filesDir)

    fun setActivePreset(context: Context, preset: Preset?): Boolean =
        setActivePreset(context.applicationContext.filesDir, preset)

    fun activeDir(context: Context): File =
        activeDir(context.applicationContext.filesDir)
}
