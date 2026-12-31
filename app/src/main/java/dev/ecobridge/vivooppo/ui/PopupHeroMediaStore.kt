package dev.ecobridge.vivooppo.ui

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.OpenableColumns
import dev.ecobridge.vivooppo.ui.media.MediaFileClassifier
import dev.ecobridge.vivooppo.ui.media.PopupPresetStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

/**
 * Facade for app-private popup hero media slots (`FULL`, `EARBUDS`, `CASE`).
 *
 * Delegates classification rules to [MediaFileClassifier] and isolated preset storage to
 * [PopupPresetStore] so proprietary assets stay strictly inside `filesDir` and never enter Git.
 */
object PopupHeroMediaStore {
    enum class Slot(
        val fileName: String,
        val metaFileName: String,
        val configFileName: String,
    ) {
        FULL("popup_hero_media", "popup_hero_media.meta", "popup_hero_media.config.json"),
        EARBUDS("popup_hero_earbuds", "popup_hero_earbuds.meta", "popup_hero_earbuds.config.json"),
        CASE("popup_hero_case", "popup_hero_case.meta", "popup_hero_case.config.json"),
    }

    sealed class LoadedMedia {
        data class Image(val drawable: Drawable) : LoadedMedia()
        data class Video(val file: File, val config: PopupVideoConfig? = null) : LoadedMedia()
        data class Model(val file: File) : LoadedMedia()
    }

    const val MAX_IMAGE_BYTES = MediaFileClassifier.MAX_IMAGE_BYTES
    const val MAX_VIDEO_BYTES = MediaFileClassifier.MAX_VIDEO_BYTES
    const val MAX_MODEL_BYTES = PopupModelDocument.MAX_MODEL_BYTES
    private const val MAX_DECODE_PX = 1080
    private val slotFileNames: List<String> = Slot.entries.map { it.fileName }

    fun presetsRoot(context: Context): File = PopupPresetStore.presetsRoot(context)

    fun presetDir(context: Context, preset: PopupPresetStore.Preset): File =
        PopupPresetStore.presetDir(context, preset)

    fun activePreset(context: Context): PopupPresetStore.Preset? =
        PopupPresetStore.activePreset(context)

    fun setActivePreset(context: Context, preset: PopupPresetStore.Preset?): Boolean =
        PopupPresetStore.setActivePreset(context, preset)

    fun hasPresetMedia(context: Context, preset: PopupPresetStore.Preset): Boolean =
        PopupPresetStore.hasPresetMedia(
            context.applicationContext.filesDir,
            preset,
            slotFileNames,
        )

    fun isAllowedByteSize(
        bytes: Long,
        kind: MediaFileClassifier.MediaKind = MediaFileClassifier.MediaKind.IMAGE,
    ): Boolean = MediaFileClassifier.isAllowedByteSize(bytes, kind)

    fun classifyMimeType(mimeType: String?): MediaFileClassifier.MediaKind =
        MediaFileClassifier.classifyMimeType(mimeType)

    fun classifyFileName(fileName: String?): MediaFileClassifier.MediaKind? =
        MediaFileClassifier.classifyFileName(fileName)

    fun detectVideoHeader(header: ByteArray): Boolean =
        MediaFileClassifier.detectVideoHeader(header)

    fun mediaFile(context: Context, slot: Slot = Slot.FULL): File =
        File(PopupPresetStore.activeDir(context), slot.fileName)

    private fun metaFile(context: Context, slot: Slot): File =
        File(PopupPresetStore.activeDir(context), slot.metaFileName)

    fun configFile(context: Context, slot: Slot): File =
        File(PopupPresetStore.activeDir(context), slot.configFileName)

    fun hasCustomMedia(context: Context, slot: Slot): Boolean {
        val file = mediaFile(context, slot)
        return file.isFile && file.length() > 0L
    }

    fun hasCustomConfig(context: Context, slot: Slot): Boolean {
        val file = configFile(context, slot)
        return file.isFile && file.length() > 0L
    }

    fun hasAnyCustomMedia(context: Context): Boolean =
        Slot.entries.any { hasCustomMedia(context, it) }

    fun summary(context: Context): String {
        val active = buildList {
            for ((slot, label) in listOf(
                Slot.FULL to "整幅",
                Slot.EARBUDS to "双耳",
                Slot.CASE to "充电盒",
            )) {
                if (hasCustomMedia(context, slot)) {
                    val kindTag = if (readSavedKind(context, slot) == MediaFileClassifier.MediaKind.MODEL) {
                        "(3D)"
                    } else {
                        ""
                    }
                    val suffix = if (hasCustomConfig(context, slot)) "+配置" else ""
                    add(label + kindTag + suffix)
                } else if (hasCustomConfig(context, slot)) {
                    add("$label(仅配置)")
                }
            }
        }
        val prefix = activePreset(context)?.let { "${it.shortLabel} · " }.orEmpty()
        return if (active.isEmpty()) {
            "${prefix}默认回退 3D 着色器（当前槽位无素材）"
        } else {
            "${prefix}已加载：${active.joinToString(" / ")}"
        }
    }

    fun importFromUri(
        context: Context,
        slot: Slot,
        uri: Uri,
    ): Result<MediaFileClassifier.MediaKind> = runCatching {
        val app = context.applicationContext
        val mime = runCatching { app.contentResolver.getType(uri) }.getOrNull()
        val displayName = queryDisplayName(app, uri)
        val hintedKind = classifyFileName(displayName) ?: classifyMimeType(mime)
        val cap = when (hintedKind) {
            MediaFileClassifier.MediaKind.VIDEO -> MAX_VIDEO_BYTES
            MediaFileClassifier.MediaKind.MODEL -> MAX_MODEL_BYTES
            MediaFileClassifier.MediaKind.IMAGE -> max(MAX_VIDEO_BYTES, MAX_MODEL_BYTES)
        }
        val targetDir = PopupPresetStore.activeDir(app).apply { mkdirs() }
        val temp = File(targetDir, "${slot.fileName}.tmp")
        val header = ByteArray(16)
        var headerLen = 0
        var total = 0L
        try {
            val input = app.contentResolver.openInputStream(uri)
                ?: error("无法读取所选文件")
            input.use { src ->
                FileOutputStream(temp).use { dst ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = src.read(buffer)
                        if (read < 0) break
                        if (headerLen < header.size) {
                            val copy = read.coerceAtMost(header.size - headerLen)
                            System.arraycopy(buffer, 0, header, headerLen, copy)
                            headerLen += copy
                        }
                        total += read
                        if (total > cap) {
                            error("文件超过 ${cap / (1024L * 1024L)} MB 上限")
                        }
                        dst.write(buffer, 0, read)
                    }
                }
            }
            val actualKind = when {
                hintedKind == MediaFileClassifier.MediaKind.MODEL || PopupModelDocument.isModelFile(temp) ->
                    MediaFileClassifier.MediaKind.MODEL
                hintedKind == MediaFileClassifier.MediaKind.VIDEO || detectVideoHeader(header.copyOf(headerLen)) ->
                    MediaFileClassifier.MediaKind.VIDEO
                else -> MediaFileClassifier.MediaKind.IMAGE
            }
            if (!isAllowedByteSize(total, actualKind)) {
                val mb = MediaFileClassifier.maxBytesFor(actualKind) / (1024L * 1024L)
                error("文件为空或超过 $mb MB 上限")
            }
            when (actualKind) {
                MediaFileClassifier.MediaKind.MODEL -> {
                    require(PopupModelDocument.parse(temp.readBytes()) != null) {
                        "3D 模型校验失败（仅支持自包含的 .glb 或 .vfxms，不含外部贴图 URI）"
                    }
                }
                MediaFileClassifier.MediaKind.IMAGE -> {
                    val probe = decodeFile(temp)
                    if (probe is AnimatedImageDrawable) probe.stop()
                }
                MediaFileClassifier.MediaKind.VIDEO -> Unit
            }
            val dest = mediaFile(app, slot)
            if (dest.exists()) dest.delete()
            check(temp.renameTo(dest)) { "保存素材失败" }
            metaFile(app, slot).writeText(actualKind.name)
            actualKind
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    fun importConfigFromUri(context: Context, slot: Slot, uri: Uri): Result<PopupVideoConfig> = runCatching {
        val app = context.applicationContext
        val targetDir = PopupPresetStore.activeDir(app).apply { mkdirs() }
        val temp = File(targetDir, "${slot.configFileName}.tmp")
        var total = 0L
        try {
            val input = app.contentResolver.openInputStream(uri)
                ?: error("无法读取所选配置文件")
            val raw = input.use { src ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = src.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > PopupVideoConfig.MAX_CONFIG_BYTES) {
                        error("配置文件超过 256 KB 上限")
                    }
                    out.write(buffer, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
            val parsed = PopupVideoConfig.parseJson(raw).getOrThrow()
            temp.writeText(raw, Charsets.UTF_8)
            val dest = configFile(app, slot)
            if (dest.exists()) dest.delete()
            check(temp.renameTo(dest)) { "保存视频配置失败" }
            parsed
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    fun loadConfig(context: Context, slot: Slot): PopupVideoConfig? =
        loadConfig(PopupPresetStore.activeDir(context), slot)

    fun clearAll(context: Context): Boolean {
        if (activePreset(context) != null) {
            // Preserve isolated preset folders; only switch back to the default legacy root.
            return setActivePreset(context, null)
        }
        var ok = true
        for (slot in Slot.entries) {
            val f = mediaFile(context, slot)
            val m = metaFile(context, slot)
            val c = configFile(context, slot)
            if (f.exists() && !f.delete()) ok = false
            if (m.exists() && !m.delete()) ok = false
            if (c.exists() && !c.delete()) ok = false
        }
        return ok
    }

    fun load(context: Context, slot: Slot): LoadedMedia? =
        loadFromDir(PopupPresetStore.activeDir(context), slot)

    /**
     * Loads an earbuds-only hero asset strictly read-only without copying/modifying preset dirs:
     * 1) active preset's EARBUDS slot,
     * 2) legacy root EARBUDS slot,
     * 3) IMAGES preset's EARBUDS slot (so MODEL/VIDEO presets with only a combined full asset
     *    still display clean dual earbuds when the charging case is sleeping or absent).
     */
    fun loadEarbudsOnly(context: Context): LoadedMedia? {
        val filesDir = context.applicationContext.filesDir
        loadFromDir(PopupPresetStore.activeDir(filesDir), Slot.EARBUDS)?.let { return it }
        loadFromDir(filesDir, Slot.EARBUDS)?.let { return it }
        val imagesDir = PopupPresetStore.presetDir(filesDir, PopupPresetStore.Preset.IMAGES)
        return loadFromDir(imagesDir, Slot.EARBUDS)
    }

    /**
     * Read-only hero lookup for the main dashboard: prioritizes the isolated MODEL preset's 3D
     * asset without altering `active_preset.txt`, then falls back to active/IMAGES/legacy FULL.
     */
    fun loadMainHero(context: Context): LoadedMedia? {
        val filesDir = context.applicationContext.filesDir
        val modelDir = PopupPresetStore.presetDir(filesDir, PopupPresetStore.Preset.MODEL)
        loadFromDir(modelDir, Slot.FULL)?.let { return it }
        loadFromDir(PopupPresetStore.activeDir(filesDir), Slot.FULL)?.let { return it }
        val imagesDir = PopupPresetStore.presetDir(filesDir, PopupPresetStore.Preset.IMAGES)
        loadFromDir(imagesDir, Slot.FULL)?.let { return it }
        return loadFromDir(filesDir, Slot.FULL)
    }

    private fun loadFromDir(dir: File, slot: Slot): LoadedMedia? {
        val file = File(dir, slot.fileName)
        if (!file.isFile || file.length() <= 0L) return null
        val savedKind = readSavedKind(dir, slot)
        if (savedKind == MediaFileClassifier.MediaKind.MODEL || PopupModelDocument.isModelFile(file)) {
            return LoadedMedia.Model(file)
        }
        val isVideo = savedKind == MediaFileClassifier.MediaKind.VIDEO || runCatching {
            file.inputStream().use {
                val buf = ByteArray(16)
                val n = it.read(buf)
                n > 0 && detectVideoHeader(buf.copyOf(n))
            }
        }.getOrDefault(false)
        if (isVideo) return LoadedMedia.Video(file, loadConfig(dir, slot))
        return runCatching { LoadedMedia.Image(decodeFile(file)) }.getOrNull()
    }

    private fun loadConfig(dir: File, slot: Slot): PopupVideoConfig? {
        val file = File(dir, slot.configFileName)
        if (!file.isFile || file.length() !in 1L..PopupVideoConfig.MAX_CONFIG_BYTES) return null
        return runCatching {
            PopupVideoConfig.parseJson(file.readText(Charsets.UTF_8)).getOrNull()
        }.getOrNull()
    }

    private fun readSavedKind(dir: File, slot: Slot): MediaFileClassifier.MediaKind? = runCatching {
        val raw = File(dir, slot.metaFileName).takeIf { it.isFile }?.readText()?.trim()
        raw?.let(MediaFileClassifier.MediaKind::valueOf)
    }.getOrNull()

    private fun readSavedKind(context: Context, slot: Slot): MediaFileClassifier.MediaKind? =
        readSavedKind(PopupPresetStore.activeDir(context), slot)

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()

    private fun decodeFile(file: File): Drawable {
        val source = ImageDecoder.createSource(file)
        return ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
            val maxDim = max(info.size.width, info.size.height)
            if (maxDim > MAX_DECODE_PX) {
                val scale = MAX_DECODE_PX.toFloat() / maxDim.toFloat()
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
}
