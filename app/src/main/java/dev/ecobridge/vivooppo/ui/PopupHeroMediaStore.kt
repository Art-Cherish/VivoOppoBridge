package dev.ecobridge.vivooppo.ui

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max

/**
 * Stores optional user-supplied high-resolution product visuals strictly inside app-private
 * filesDir so nothing proprietary is bundled in the APK or committed to Git.
 *
 * Supports three independent slots:
 * - [Slot.FULL]: replaces the entire hero stage (e.g. a composite wide image or full opening MP4).
 * - [Slot.EARBUDS]: left turntable slot (transparent PNG / WebP / GIF / looping MP4).
 * - [Slot.CASE]: right turntable slot (transparent PNG / WebP / GIF / looping MP4).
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

    enum class MediaKind { IMAGE, VIDEO, MODEL }

    sealed class LoadedMedia {
        data class Image(val drawable: Drawable) : LoadedMedia()
        data class Video(val file: File, val config: PopupVideoConfig? = null) : LoadedMedia()
        data class Model(val file: File) : LoadedMedia()
    }

    const val MAX_IMAGE_BYTES = 12L * 1024L * 1024L
    const val MAX_VIDEO_BYTES = 24L * 1024L * 1024L
    const val MAX_MODEL_BYTES = PopupModelDocument.MAX_MODEL_BYTES
    private const val MAX_DECODE_PX = 1080

    fun isAllowedByteSize(bytes: Long, kind: MediaKind = MediaKind.IMAGE): Boolean {
        val cap = when (kind) {
            MediaKind.VIDEO -> MAX_VIDEO_BYTES
            MediaKind.MODEL -> MAX_MODEL_BYTES
            MediaKind.IMAGE -> MAX_IMAGE_BYTES
        }
        return bytes in 1L..cap
    }

    fun classifyMimeType(mimeType: String?): MediaKind {
        val lower = mimeType?.lowercase(Locale.US).orEmpty()
        return when {
            lower.startsWith("video/") -> MediaKind.VIDEO
            lower == "model/gltf-binary" || lower == "model/gltf+binary" -> MediaKind.MODEL
            else -> MediaKind.IMAGE
        }
    }

    fun classifyFileName(fileName: String?): MediaKind? {
        val lower = fileName?.lowercase(Locale.US).orEmpty()
        return when {
            lower.endsWith(".glb") || lower.endsWith(".vfxms") -> MediaKind.MODEL
            lower.endsWith(".mp4") || lower.endsWith(".webm") -> MediaKind.VIDEO
            else -> null
        }
    }

    fun detectVideoHeader(header: ByteArray): Boolean {
        if (header.size >= 12) {
            // MP4 / MOV ISO BMFF box ("ftyp" at offset 4)
            if (header[4] == 'f'.code.toByte() &&
                header[5] == 't'.code.toByte() &&
                header[6] == 'y'.code.toByte() &&
                header[7] == 'p'.code.toByte()
            ) return true
            // WebM / MKV EBML header (1A 45 DF A3)
            if ((header[0].toInt() and 0xFF) == 0x1A &&
                (header[1].toInt() and 0xFF) == 0x45 &&
                (header[2].toInt() and 0xFF) == 0xDF &&
                (header[3].toInt() and 0xFF) == 0xA3
            ) return true
        }
        return false
    }

    fun mediaFile(context: Context, slot: Slot = Slot.FULL): File =
        File(context.applicationContext.filesDir, slot.fileName)

    private fun metaFile(context: Context, slot: Slot): File =
        File(context.applicationContext.filesDir, slot.metaFileName)

    fun configFile(context: Context, slot: Slot): File =
        File(context.applicationContext.filesDir, slot.configFileName)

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
                    val kindTag = when (readSavedKind(context, slot)) {
                        MediaKind.MODEL -> "(3D)"
                        else -> ""
                    }
                    val suffix = if (hasCustomConfig(context, slot)) "+配置" else ""
                    add(label + kindTag + suffix)
                } else if (hasCustomConfig(context, slot)) {
                    add("$label(仅配置)")
                }
            }
        }
        return if (active.isEmpty()) {
            "默认回退 3D 着色器（未导入官方/自备高清素材）"
        } else {
            "已导入本地素材：${active.joinToString(" / ")}"
        }
    }

    fun importFromUri(context: Context, slot: Slot, uri: Uri): Result<MediaKind> = runCatching {
        val app = context.applicationContext
        val mime = runCatching { app.contentResolver.getType(uri) }.getOrNull()
        val displayName = queryDisplayName(app, uri)
        val hintedKind = classifyFileName(displayName) ?: classifyMimeType(mime)
        val cap = when (hintedKind) {
            MediaKind.VIDEO -> MAX_VIDEO_BYTES
            MediaKind.MODEL -> MAX_MODEL_BYTES
            MediaKind.IMAGE -> max(MAX_VIDEO_BYTES, MAX_MODEL_BYTES)
        }
        val temp = File(app.filesDir, "${slot.fileName}.tmp")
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
                            val mb = cap / (1024L * 1024L)
                            error("文件超过 $mb MB 上限")
                        }
                        dst.write(buffer, 0, read)
                    }
                }
            }
            val actualKind = when {
                hintedKind == MediaKind.MODEL || PopupModelDocument.isModelFile(temp) -> MediaKind.MODEL
                hintedKind == MediaKind.VIDEO || detectVideoHeader(header.copyOf(headerLen)) -> MediaKind.VIDEO
                else -> MediaKind.IMAGE
            }
            if (!isAllowedByteSize(total, actualKind)) {
                val mb = when (actualKind) {
                    MediaKind.MODEL -> MAX_MODEL_BYTES
                    MediaKind.VIDEO -> MAX_VIDEO_BYTES
                    MediaKind.IMAGE -> MAX_IMAGE_BYTES
                } / (1024L * 1024L)
                error("文件为空或超过 $mb MB 上限")
            }
            when (actualKind) {
                MediaKind.MODEL -> {
                    require(PopupModelDocument.parse(temp.readBytes()) != null) {
                        "3D 模型校验失败（仅支持自包含的 .glb 或 .vfxms，不含外部贴图 URI）"
                    }
                }
                MediaKind.IMAGE -> {
                    val probe = decodeFile(temp)
                    if (probe is AnimatedImageDrawable) probe.stop()
                }
                MediaKind.VIDEO -> Unit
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

    private fun readSavedKind(context: Context, slot: Slot): MediaKind? = runCatching {
        val raw = metaFile(context, slot).takeIf { it.isFile }?.readText()?.trim()
        raw?.let(MediaKind::valueOf)
    }.getOrNull()

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()

    fun importConfigFromUri(context: Context, slot: Slot, uri: Uri): Result<PopupVideoConfig> = runCatching {
        val app = context.applicationContext
        val temp = File(app.filesDir, "${slot.configFileName}.tmp")
        var total = 0L
        try {
            val input = app.contentResolver.openInputStream(uri)
                ?: error("无法读取所选配置文件")
            val raw = input.use { src ->
                val out = java.io.ByteArrayOutputStream()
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

    fun loadConfig(context: Context, slot: Slot): PopupVideoConfig? {
        val file = configFile(context, slot)
        if (!file.isFile || file.length() !in 1L..PopupVideoConfig.MAX_CONFIG_BYTES) return null
        return runCatching {
            PopupVideoConfig.parseJson(file.readText(Charsets.UTF_8)).getOrNull()
        }.getOrNull()
    }

    fun clearAll(context: Context): Boolean {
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

    fun load(context: Context, slot: Slot): LoadedMedia? {
        val file = mediaFile(context, slot)
        if (!file.isFile || file.length() <= 0L) return null
        val savedKind = readSavedKind(context, slot)
        if (savedKind == MediaKind.MODEL || PopupModelDocument.isModelFile(file)) {
            return LoadedMedia.Model(file)
        }
        val isVideo = savedKind == MediaKind.VIDEO || runCatching {
            file.inputStream().use {
                val buf = ByteArray(16)
                val n = it.read(buf)
                n > 0 && detectVideoHeader(buf.copyOf(n))
            }
        }.getOrDefault(false)
        if (isVideo) return LoadedMedia.Video(file, loadConfig(context, slot))
        return runCatching { LoadedMedia.Image(decodeFile(file)) }.getOrNull()
    }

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
