package dev.ecobridge.vivooppo.hook

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

/**
 * Host-side Find Earphone beacon playing a gentle, escalating dual-tone chirp over A2DP media
 * audio (zero unverified vendor RFCOMM commands, zero extra permissions, zero bundled audio).
 *
 * Safety:
 * - Starts softly at 25% gain and ramps over 8 seconds up to 85% max gain.
 * - Auto-stops after 60 seconds and notifies callers so ConnectCenter updates the button state.
 * - Immediately cancellable on `key_stop_ring`, disconnect, or Bluetooth turn-off.
 */
object FindEarphoneRinger {
    private const val SAMPLE_RATE = 44_100
    private const val MAX_DURATION_MS = 60_000L
    private const val RAMP_DURATION_MS = 8_000.0
    private const val START_GAIN = 0.25
    private const val MAX_GAIN = 0.85

    private val running = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var worker: Thread? = null
    @Volatile private var onStateChanged: ((Boolean) -> Unit)? = null

    fun isRinging(): Boolean = running.get()

    @Synchronized
    fun start(listener: (Boolean) -> Unit) {
        onStateChanged = listener
        if (running.getAndSet(true)) return
        val thread = Thread({ playLoop() }, "VivoOppoBridge-FindRinger").apply { isDaemon = true }
        worker = thread
        main.post { onStateChanged?.invoke(true) }
        thread.start()
    }

    @Synchronized
    fun stop(notify: Boolean = true) {
        val wasRunning = running.getAndSet(false)
        worker?.interrupt()
        worker = null
        if (wasRunning && notify) {
            main.post { onStateChanged?.invoke(false) }
        }
    }

    private fun playLoop() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val chunkSamples = SAMPLE_RATE / 2 // 0.5 s buffer (~100 ms tone + pause pattern)
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(chunkSamples * 2)

        var track: AudioTrack? = null
        val startedAt = System.currentTimeMillis()
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()

            val pcm = ShortArray(chunkSamples)
            var cycle = 0
            while (running.get() && !Thread.currentThread().isInterrupted) {
                val elapsed = System.currentTimeMillis() - startedAt
                if (elapsed >= MAX_DURATION_MS) break
                val ramp = (elapsed / RAMP_DURATION_MS).coerceIn(0.0, 1.0)
                val gain = START_GAIN + (MAX_GAIN - START_GAIN) * ramp
                val freq = if (cycle % 2 == 0) 2400.0 else 3000.0
                fillChirpChunk(pcm, freq, gain)
                val written = track.write(pcm, 0, pcm.size)
                if (written < 0) break
                cycle++
            }
        } catch (_: Throwable) {
            // Interrupted or audio device disappeared mid-playback.
        } finally {
            runCatching { track?.pause() }
            runCatching { track?.flush() }
            runCatching { track?.release() }
            val wasActive = running.getAndSet(false)
            worker = null
            if (wasActive) {
                main.post { onStateChanged?.invoke(false) }
            }
        }
    }

    /** Generates 2 soft 110ms sonar beeps inside a 500ms chunk with cosine edges (zero click/pop). */
    private fun fillChirpChunk(out: ShortArray, freqHz: Double, gain: Double) {
        val beepSamples = (SAMPLE_RATE * 0.11).toInt()
        val gapSamples = (SAMPLE_RATE * 0.06).toInt()
        val fadeSamples = (SAMPLE_RATE * 0.012).toInt().coerceAtLeast(1)
        val peak = (Short.MAX_VALUE * gain).toInt().toDouble()

        for (i in out.indices) {
            val local = when {
                i < beepSamples -> i
                i in (beepSamples + gapSamples) until (beepSamples * 2 + gapSamples) ->
                    i - (beepSamples + gapSamples)
                else -> -1
            }
            if (local < 0) {
                out[i] = 0
                continue
            }
            val env = when {
                local < fadeSamples -> 0.5 - 0.5 * kotlin.math.cos(PI * local / fadeSamples)
                local >= beepSamples - fadeSamples ->
                    0.5 - 0.5 * kotlin.math.cos(PI * (beepSamples - 1 - local) / fadeSamples)
                else -> 1.0
            }
            val sample = sin(2.0 * PI * freqHz * i / SAMPLE_RATE) * env * peak
            out[i] = sample.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }
}
