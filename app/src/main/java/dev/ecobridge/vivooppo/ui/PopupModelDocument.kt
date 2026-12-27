package dev.ecobridge.vivooppo.ui

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

/**
 * Parses and validates a self-contained glTF 2.0 binary (`.glb`) or a vendor VFXMS container
 * wrapping a GLB plus optional light metadata and KTX 1.1 IBL cubemap.
 *
 * Adapted from pzcn/OPods `ModelDocument.kt` (GPL-3.0-only). No proprietary models are bundled
 * in this app; users supply their own local files into app-private storage.
 */
class PopupModelDocument private constructor(
    val glb: ByteBuffer,
    val environment: ByteBuffer?,
    val intensity: Float,
    val yawDegrees: Float,
) {
    fun renderBuffer(): ByteBuffer {
        val raw = ByteArray(glb.remaining())
        glb.duplicate().get(raw)
        if (sha256Hex(raw) in opaqueShells) {
            // Equal-size edit in the upload copy keeps every binary offset and the file intact.
            val jsonLen = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getInt(12)
            val original = String(raw, 20, jsonLen, Charsets.UTF_8)
            val fixed = original.replace("\"alphaMode\": \"BLEND\"", "\"alphaMode\":\"OPAQUE\"")
            if (fixed.toByteArray(Charsets.UTF_8).size == jsonLen) {
                fixed.toByteArray(Charsets.UTF_8).copyInto(raw, 20)
            }
        }
        return ByteBuffer.wrap(raw)
    }

    companion object {
        const val MAX_MODEL_BYTES = 24L * 1024L * 1024L

        private const val GLTF = 0x676C5446
        private const val JSON = 0x4E4F534A
        private const val BIN = 0x004E4942
        private const val MAX_JSON = 2 * 1024 * 1024
        private const val VFXMS_HEADER_BYTES = 40

        // Only these two audited shells have an RGB base texture mislabeled BLEND (from OPods).
        private val opaqueShells = setOf(
            "6f6ab09e3b5067d3f1d4fac732243bb5fe723e3eb982d9b84e629560e5813363",
            "b2d5d94fabee06718eaf7378fe6bdbf3db2824db23656a080251df92a04a5060",
        )

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xFF) }

        /** Cheap header probe for SAF imports and storage loading without reading the full file. */
        fun isModelFile(file: File): Boolean = runCatching {
            val total = file.length()
            if (total !in 28L..MAX_MODEL_BYTES) return@runCatching false
            RandomAccessFile(file, "r").use { raf ->
                val head = ByteArray(VFXMS_HEADER_BYTES.coerceAtMost(total.toInt()))
                raf.readFully(head)
                if (ByteBuffer.wrap(head).getInt(0) == GLTF) return@runCatching true
                if (head.size < VFXMS_HEADER_BYTES) return@runCatching false
                val header = ByteBuffer.wrap(head)
                val slot0Off = header.int
                val slot0Len = header.int
                val slot1Off = header.int
                val slot1Len = header.int
                if (slot0Len < 0 || slot1Len < 28) return@runCatching false
                if (slot0Len > 0 && (slot0Off < VFXMS_HEADER_BYTES || slot0Off.toLong() + slot0Len > total)) {
                    return@runCatching false
                }
                val minSlot1Off = if (slot0Len > 0) slot0Off.toLong() + slot0Len else VFXMS_HEADER_BYTES.toLong()
                if (slot1Off < minSlot1Off || slot1Off.toLong() + slot1Len > total) return@runCatching false
                raf.seek(slot1Off.toLong())
                val magic = ByteArray(4)
                raf.readFully(magic)
                ByteBuffer.wrap(magic).getInt(0) == GLTF
            }
        }.getOrDefault(false)

        fun parse(bytes: ByteArray): PopupModelDocument? = try {
            require(bytes.size in 28..MAX_MODEL_BYTES.toInt())
            val header = ByteBuffer.wrap(bytes)
            var start = 0
            var size = bytes.size
            var light: JSONObject? = null
            var environment: ByteBuffer? = null
            if (header.getInt(0) != GLTF) {
                // VFXMS has five big-endian (offset, length) pairs in a 40-byte header.
                require(bytes.size >= VFXMS_HEADER_BYTES)
                var end = VFXMS_HEADER_BYTES
                for (slot in 0..4) {
                    val offset = header.int
                    val length = header.int
                    if (length == 0) continue
                    require(offset >= end && length in 1..(bytes.size - offset))
                    end = offset + length
                    when (slot) {
                        0 -> {
                            require(length <= MAX_JSON)
                            light = JSONObject(String(bytes, offset, length, Charsets.UTF_8))
                                .optJSONObject("light")
                        }
                        1 -> {
                            start = offset
                            size = length
                        }
                        2 -> if (validCubemap(bytes, offset, length)) {
                            environment = ByteBuffer.wrap(bytes, offset, length).slice()
                        }
                    }
                }
                require(start >= VFXMS_HEADER_BYTES)
            }
            val glb = ByteBuffer.wrap(bytes, start, size).slice()
            require(size >= 28 && glb.int == GLTF)
            glb.order(ByteOrder.LITTLE_ENDIAN)
            require(glb.int == 2 && glb.int == size)
            val jsonSize = glb.int
            require(glb.int == JSON && jsonSize in 4..minOf(size - 28, MAX_JSON) && jsonSize % 4 == 0)
            val json = JSONObject(String(bytes, start + 20, jsonSize, Charsets.UTF_8))
            require(json.getJSONObject("asset").getString("version") == "2.0")
            require(json.getJSONArray("meshes").length() > 0)
            val binSize = glb.getInt(20 + jsonSize)
            require(glb.getInt(24 + jsonSize) == BIN && binSize == size - jsonSize - 28 && binSize > 0)
            val buffers = json.getJSONArray("buffers")
            require(buffers.length() == 1 && buffers.getJSONObject(0).getInt("byteLength") in 1..binSize)
            require(!buffers.getJSONObject(0).has("uri"))
            json.optJSONArray("images")?.let { images ->
                for (i in 0 until images.length()) {
                    require(!images.getJSONObject(i).has("uri"))
                }
            }
            glb.rewind()
            val intensity = light?.optInt("iblIntensity", 30_000) ?: 30_000
            val yaw = light?.optJSONArray("iblAngle")?.optInt(1, 0) ?: 0
            PopupModelDocument(
                glb = glb,
                environment = environment,
                intensity = intensity.coerceIn(0, 100_000).toFloat(),
                yawDegrees = (yaw % 360).toFloat(),
            )
        } catch (_: Exception) {
            null
        }

        private fun validCubemap(bytes: ByteArray, offset: Int, size: Int): Boolean {
            if (size < 68 || String(bytes, offset + 1, 6, Charsets.US_ASCII) != "KTX 11") return false
            val ktx = ByteBuffer.wrap(bytes, offset, size).slice().order(ByteOrder.LITTLE_ENDIAN)
            val side = ktx.getInt(36)
            if (ktx.getInt(12) != 0x04030201 || side !in 1..1024 || ktx.getInt(40) != side ||
                ktx.getInt(44) != 0 || ktx.getInt(48) != 0 || ktx.getInt(52) != 6
            ) return false
            val levels = ktx.getInt(56)
            val metadata = ktx.getInt(60)
            if (levels !in 1..11 || metadata !in 0..(size - 68)) return false
            var at = 64 + metadata
            repeat(levels) {
                if (at > size - 4) return false
                val face = ktx.getInt(at)
                if (face !in 1..((size - at - 4) / 6)) return false
                at += 4 + 6 * ((face + 3) and -4)
            }
            return at == size
        }
    }
}
