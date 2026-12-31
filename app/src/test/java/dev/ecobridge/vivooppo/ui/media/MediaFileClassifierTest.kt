package dev.ecobridge.vivooppo.ui.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFileClassifierTest {
    @Test
    fun byteLimitsDifferentiateImagesFromVideoAndModels() {
        assertTrue(MediaFileClassifier.isAllowedByteSize(1L, MediaFileClassifier.MediaKind.IMAGE))
        assertTrue(MediaFileClassifier.isAllowedByteSize(MediaFileClassifier.MAX_IMAGE_BYTES, MediaFileClassifier.MediaKind.IMAGE))
        assertFalse(MediaFileClassifier.isAllowedByteSize(MediaFileClassifier.MAX_IMAGE_BYTES + 1L, MediaFileClassifier.MediaKind.IMAGE))
        assertTrue(MediaFileClassifier.isAllowedByteSize(MediaFileClassifier.MAX_IMAGE_BYTES + 1L, MediaFileClassifier.MediaKind.VIDEO))
        assertTrue(MediaFileClassifier.isAllowedByteSize(MediaFileClassifier.MAX_MODEL_BYTES, MediaFileClassifier.MediaKind.MODEL))
        assertFalse(MediaFileClassifier.isAllowedByteSize(0L, MediaFileClassifier.MediaKind.MODEL))
    }

    @Test
    fun classifiesByExtensionMimeAndContainerHeader() {
        assertEquals(MediaFileClassifier.MediaKind.MODEL, MediaFileClassifier.classifyFileName("case.VFXMS"))
        assertEquals(MediaFileClassifier.MediaKind.MODEL, MediaFileClassifier.classifyFileName("buds.glb"))
        assertEquals(MediaFileClassifier.MediaKind.VIDEO, MediaFileClassifier.classifyFileName("demo.mp4"))
        assertEquals(MediaFileClassifier.MediaKind.VIDEO, MediaFileClassifier.classifyFileName("loop.webm"))
        assertNull(MediaFileClassifier.classifyFileName("render.png"))

        assertEquals(MediaFileClassifier.MediaKind.VIDEO, MediaFileClassifier.classifyMimeType("video/mp4"))
        assertEquals(MediaFileClassifier.MediaKind.MODEL, MediaFileClassifier.classifyMimeType("model/gltf-binary"))
        assertEquals(MediaFileClassifier.MediaKind.IMAGE, MediaFileClassifier.classifyMimeType("image/webp"))

        val mp4 = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 0, 0, 0, 0)
        val webm = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        assertTrue(MediaFileClassifier.detectVideoHeader(mp4))
        assertTrue(MediaFileClassifier.detectVideoHeader(webm))
        assertFalse(MediaFileClassifier.detectVideoHeader(png))
        assertFalse(MediaFileClassifier.detectVideoHeader(byteArrayOf(0, 0, 0, 0)))
    }
}
