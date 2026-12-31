package dev.ecobridge.vivooppo.ui.media

import java.util.Locale

/**
 * Pure JVM classification and byte-limit rules for user-supplied hero visuals (image, video,
 * or self-contained 3D model). Zero Android framework dependencies.
 */
object MediaFileClassifier {
    enum class MediaKind { IMAGE, VIDEO, MODEL }

    const val MAX_IMAGE_BYTES = 12L * 1024L * 1024L
    const val MAX_VIDEO_BYTES = 24L * 1024L * 1024L
    const val MAX_MODEL_BYTES = 24L * 1024L * 1024L

    fun maxBytesFor(kind: MediaKind): Long = when (kind) {
        MediaKind.VIDEO -> MAX_VIDEO_BYTES
        MediaKind.MODEL -> MAX_MODEL_BYTES
        MediaKind.IMAGE -> MAX_IMAGE_BYTES
    }

    fun isAllowedByteSize(bytes: Long, kind: MediaKind = MediaKind.IMAGE): Boolean =
        bytes in 1L..maxBytesFor(kind)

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
        if (header.size < 12) return false
        // MP4 / MOV ISO BMFF box ("ftyp" at offset 4)
        if (header[4] == 'f'.code.toByte() &&
            header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() &&
            header[7] == 'p'.code.toByte()
        ) return true
        // WebM / MKV EBML header (1A 45 DF A3)
        return (header[0].toInt() and 0xFF) == 0x1A &&
            (header[1].toInt() and 0xFF) == 0x45 &&
            (header[2].toInt() and 0xFF) == 0xDF &&
            (header[3].toInt() and 0xFF) == 0xA3
    }
}
