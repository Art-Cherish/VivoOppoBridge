package dev.ecobridge.vivooppo.protocol

/**
 * Incremental OPPO OPO frame decoder. It is intentionally independent of streams and Android:
 * callers can feed arbitrary RFCOMM read chunks and receive every complete frame exactly once.
 */
class OppoStreamDecoder {
    private var buffer = ByteArray(0)

    fun offer(chunk: ByteArray): List<GaiaOppoCodec.OppoFrame> {
        if (chunk.isEmpty()) return emptyList()
        buffer += chunk
        val frames = ArrayList<GaiaOppoCodec.OppoFrame>()
        var offset = 0
        while (offset < buffer.size) {
            if ((buffer[offset].toInt() and 0xFF) != 0xAA) {
                offset++
                continue
            }
            if (offset + 2 > buffer.size) break
            val bodyLength = buffer[offset + 1].toInt() and 0xFF
            if (bodyLength < 7) {
                offset++
                continue
            }
            val frameLength = bodyLength + 2
            if (offset + frameLength > buffer.size) break
            val payloadLength = readShortLe(buffer, offset + 7)
            if (payloadLength != bodyLength - 7) {
                // A false AA may occur in noise. Drop only that byte and resynchronise.
                offset++
                continue
            }
            frames += GaiaOppoCodec.OppoFrame(
                command = readShortLe(buffer, offset + 4),
                sequence = buffer[offset + 6].toInt() and 0xFF,
                payload = buffer.copyOfRange(offset + 9, offset + frameLength),
            )
            offset += frameLength
        }
        buffer = if (offset >= buffer.size) ByteArray(0) else buffer.copyOfRange(offset, buffer.size)
        return frames
    }

    fun reset() {
        buffer = ByteArray(0)
    }

    private fun readShortLe(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
}

/** Incremental vivo GAIA v3/v4 frame decoder (payload length is one byte). */
class GaiaStreamDecoder {
    private var buffer = ByteArray(0)

    fun offer(chunk: ByteArray): List<GaiaOppoCodec.GaiaFrame> {
        if (chunk.isEmpty()) return emptyList()
        buffer += chunk
        val frames = ArrayList<GaiaOppoCodec.GaiaFrame>()
        var offset = 0
        while (offset + 4 <= buffer.size) {
            if ((buffer[offset].toInt() and 0xFF) != 0xFF) {
                offset++
                continue
            }
            val version = buffer[offset + 1].toInt() and 0xFF
            if (version != 0x03 && version != 0x04) {
                offset++
                continue
            }
            val flags = buffer[offset + 2].toInt() and 0xFF
            val payloadLength = buffer[offset + 3].toInt() and 0xFF
            val frameLength = 8 + payloadLength
            if (offset + frameLength > buffer.size) break
            frames += GaiaOppoCodec.GaiaFrame(
                version = version,
                flags = flags,
                vendor = ((buffer[offset + 4].toInt() and 0xFF) shl 8) or
                    (buffer[offset + 5].toInt() and 0xFF),
                command = ((buffer[offset + 6].toInt() and 0xFF) shl 8) or
                    (buffer[offset + 7].toInt() and 0xFF),
                payload = buffer.copyOfRange(offset + 8, offset + frameLength),
            )
            offset += frameLength
        }
        buffer = if (offset >= buffer.size) ByteArray(0) else buffer.copyOfRange(offset, buffer.size)
        return frames
    }

    fun reset() {
        buffer = ByteArray(0)
    }
}
