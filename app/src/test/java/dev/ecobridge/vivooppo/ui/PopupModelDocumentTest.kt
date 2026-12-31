package dev.ecobridge.vivooppo.ui

import dev.ecobridge.vivooppo.ui.media.MediaFileClassifier

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PopupModelDocumentTest {
    private fun glb(image: String = ""): ByteArray {
        val json = """{"asset":{"version":"2.0"},"meshes":[{}],"buffers":[{"byteLength":4}]$image}"""
        val padded = json.padEnd((json.length + 3) and -4).toByteArray(Charsets.UTF_8)
        val size = 32 + padded.size
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            .put("glTF".toByteArray(Charsets.US_ASCII))
            .putInt(2)
            .putInt(size)
            .putInt(padded.size)
            .put("JSON".toByteArray(Charsets.US_ASCII))
            .put(padded)
            .putInt(4)
            .put("BIN\u0000".toByteArray(Charsets.US_ASCII))
            .putInt(0)
            .array()
    }

    private fun vfxms(model: ByteArray): ByteArray {
        val config = """{"light":{"iblIntensity":33000,"iblAngle":[0,-110,0]}}""".toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(40 + config.size + model.size).apply {
            putInt(40)
            putInt(config.size)
            putInt(40 + config.size)
            putInt(model.size)
            position(40)
            put(config)
            put(model)
        }.array()
    }

    @Test
    fun parsesStandaloneAndVfxmsWrappedGlb() {
        val rawGlb = glb()
        val wrapped = checkNotNull(PopupModelDocument.parse(vfxms(rawGlb)))
        assertArrayEquals(rawGlb, wrapped.renderBuffer().array())
        assertEquals(33_000f, wrapped.intensity, 0f)
        assertEquals(-110f, wrapped.yawDegrees, 0f)
        assertNull(wrapped.environment)

        val standalone = checkNotNull(PopupModelDocument.parse(rawGlb))
        assertArrayEquals(rawGlb, standalone.renderBuffer().array())
        assertEquals(30_000f, standalone.intensity, 0f)
        assertEquals(0f, standalone.yawDegrees, 0f)
    }

    @Test
    fun rejectsMalformedOrExternalUriModels() {
        val valid = glb()
        for (bad in listOf(
            valid.copyOf(16),
            valid.copyOf(valid.size - 1),
            glb().apply { this[4] = 1 },
            glb().apply { this[16] = 0 },
            glb(""","images":[{"uri":"https://example.invalid/x.png"}]"""),
            vfxms(valid).apply { ByteBuffer.wrap(this).putInt(8, 39) },
            vfxms(valid).apply { ByteBuffer.wrap(this).putInt(12, Int.MAX_VALUE) },
            vfxms(valid).apply { ByteBuffer.wrap(this).putInt(20, -1) },
        )) {
            assertNull(PopupModelDocument.parse(bad))
        }
    }

    @Test
    fun classifiesModelHeadersAndExtensions() {
        assertEquals(MediaFileClassifier.MediaKind.MODEL, PopupHeroMediaStore.classifyMimeType("model/gltf-binary"))
        assertEquals(MediaFileClassifier.MediaKind.MODEL, PopupHeroMediaStore.classifyFileName("encox3.glb"))
        assertEquals(MediaFileClassifier.MediaKind.MODEL, PopupHeroMediaStore.classifyFileName("encox3.vfxms"))
        assertTrue(PopupHeroMediaStore.isAllowedByteSize(PopupHeroMediaStore.MAX_MODEL_BYTES, MediaFileClassifier.MediaKind.MODEL))
        assertFalse(PopupHeroMediaStore.isAllowedByteSize(PopupHeroMediaStore.MAX_MODEL_BYTES + 1L, MediaFileClassifier.MediaKind.MODEL))

        val tmpGlb = File.createTempFile("popup_test_", ".bin")
        val tmpVfxms = File.createTempFile("popup_test_", ".bin")
        val tmpPng = File.createTempFile("popup_test_", ".bin")
        try {
            tmpGlb.writeBytes(glb())
            tmpVfxms.writeBytes(vfxms(glb()))
            tmpPng.writeBytes(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()) + ByteArray(64))
            assertTrue(PopupModelDocument.isModelFile(tmpGlb))
            assertTrue(PopupModelDocument.isModelFile(tmpVfxms))
            assertFalse(PopupModelDocument.isModelFile(tmpPng))
        } finally {
            tmpGlb.delete()
            tmpVfxms.delete()
            tmpPng.delete()
        }
    }
}
