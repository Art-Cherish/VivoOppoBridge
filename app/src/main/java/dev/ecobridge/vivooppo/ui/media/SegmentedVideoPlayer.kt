package dev.ecobridge.vivooppo.ui.media

import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.Surface
import dev.ecobridge.vivooppo.ui.PopupVideoConfig
import dev.ecobridge.vivooppo.ui.PopupVideoSegment
import java.io.File
import kotlin.math.abs

/**
 * Owns silent no-focus [MediaPlayer] playback and HeyMelody-compatible segmented loop/hold timing.
 * Extracted from SlotMediaView so lifecycle and seek guards stay isolated from View layout code.
 */
internal class SegmentedVideoPlayer(
    private val onVideoSizeChanged: (width: Int, height: Int) -> Unit,
    private val onRevealRequested: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var surface: Surface? = null
    private var videoFile: File? = null
    private var videoConfig: PopupVideoConfig? = null
    private var activeSegment: PopupVideoSegment? = null
    private var endBehavior: PopupVideoSegment.EndBehavior = PopupVideoSegment.EndBehavior.LoopWholeVideo
    private var videoDurationMs = 0
    private var prepared = false
    private var holdingAtEnd = false
    private var pausedByLifecycle = false
    private var savedPositionMs = -1
    private var playbackGeneration = 0L
    private var endCheckRunnable: Runnable? = null

    val hasActiveVideo: Boolean get() = videoFile != null
    val segment: PopupVideoSegment? get() = activeSegment
    val isPrepared: Boolean get() = prepared
    val hasPlayer: Boolean get() = mediaPlayer != null

    fun bind(file: File, config: PopupVideoConfig?) {
        reset()
        videoFile = file
        videoConfig = config
        activeSegment = config?.preferredSegment()
        holdingAtEnd = false
        pausedByLifecycle = false
        savedPositionMs = -1
    }

    fun start(surfaceTexture: SurfaceTexture) {
        val file = videoFile ?: return
        releasePlayerOnly()
        val gen = playbackGeneration
        val targetSurface = Surface(surfaceTexture)
        surface = targetSurface
        val mp = MediaPlayer()
        mediaPlayer = mp
        runCatching {
            mp.setSurface(targetSurface)
            mp.setAudioAttributes(SILENT_AUDIO_ATTRIBUTES)
            mp.setDataSource(file.absolutePath)
            mp.setVolume(0f, 0f)
            mp.setOnVideoSizeChangedListener { _, vw, vh ->
                if (gen != playbackGeneration || mediaPlayer !== mp) return@setOnVideoSizeChangedListener
                onVideoSizeChanged(vw, vh)
            }
            mp.setOnInfoListener { _, what, _ ->
                if (gen == playbackGeneration && mediaPlayer === mp && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    onRevealRequested()
                }
                false
            }
            mp.setOnCompletionListener {
                if (gen != playbackGeneration || mediaPlayer !== mp || pausedByLifecycle) return@setOnCompletionListener
                handleSegmentBoundaryReached(mp, gen)
            }
            mp.setOnPreparedListener { preparedPlayer ->
                if (gen != playbackGeneration || mediaPlayer !== preparedPlayer) return@setOnPreparedListener
                onPlayerPrepared(preparedPlayer, gen)
            }
            mp.prepareAsync()
        }.onFailure {
            if (mediaPlayer === mp) {
                releasePlayerOnly()
            } else {
                mp.release()
                targetSurface.release()
            }
        }
    }

    fun pause() {
        pausedByLifecycle = true
        cancelEndCheck()
        val mp = mediaPlayer
        if (mp != null && prepared && !holdingAtEnd) {
            savedPositionMs = runCatching { mp.currentPosition }.getOrDefault(savedPositionMs)
        }
        runCatching { mp?.takeIf { it.isPlaying }?.pause() }
    }

    fun resume(availableSurface: SurfaceTexture?) {
        pausedByLifecycle = false
        val mp = mediaPlayer
        if (mp != null && prepared) {
            val gen = playbackGeneration
            if (holdingAtEnd) {
                seekPlayer(mp, gen, savedPositionMs.coerceAtLeast(0)) { onRevealRequested() }
                return
            }
            when (val behavior = endBehavior) {
                PopupVideoSegment.EndBehavior.LoopWholeVideo -> {
                    runCatching { if (!mp.isPlaying) mp.start() }
                }
                is PopupVideoSegment.EndBehavior.LoopTo -> {
                    val resumeAt = savedPositionMs
                    if (resumeAt >= 0 && resumeAt + FRAME_TOLERANCE_MS >= behavior.endMs) {
                        seekPlayer(mp, gen, behavior.loopStartMs) {
                            runCatching { if (!mp.isPlaying) mp.start() }
                            onRevealRequested()
                            scheduleEndCheck(mp, gen, behavior.endMs, behavior.loopStartMs, expectedPosMs = behavior.loopStartMs)
                        }
                    } else {
                        runCatching { if (!mp.isPlaying) mp.start() }
                        scheduleEndCheck(mp, gen, behavior.endMs, behavior.loopStartMs)
                    }
                }
                is PopupVideoSegment.EndBehavior.HoldAt -> {
                    val resumeAt = savedPositionMs
                    if (resumeAt >= 0 && resumeAt + FRAME_TOLERANCE_MS >= behavior.holdMs) {
                        holdingAtEnd = true
                        savedPositionMs = behavior.holdMs
                        seekPlayer(mp, gen, behavior.holdMs) { onRevealRequested() }
                    } else {
                        runCatching { if (!mp.isPlaying) mp.start() }
                        scheduleEndCheck(mp, gen, behavior.holdMs, null)
                    }
                }
            }
            return
        }
        if (videoFile != null && availableSurface != null && mp == null) {
            start(availableSurface)
        }
    }

    fun onSurfaceDestroyed() {
        val mp = mediaPlayer
        if (mp != null && prepared && !holdingAtEnd) {
            savedPositionMs = runCatching { mp.currentPosition }.getOrDefault(savedPositionMs)
        }
        releasePlayerOnly()
    }

    fun reset() {
        releasePlayerOnly()
        videoFile = null
        videoConfig = null
        activeSegment = null
        endBehavior = PopupVideoSegment.EndBehavior.LoopWholeVideo
        holdingAtEnd = false
        pausedByLifecycle = false
        savedPositionMs = -1
    }

    private fun releasePlayerOnly() {
        playbackGeneration++
        cancelEndCheck()
        prepared = false
        videoDurationMs = 0
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            runCatching { mp.setOnPreparedListener(null) }
            runCatching { mp.setOnSeekCompleteListener(null) }
            runCatching { mp.setOnCompletionListener(null) }
            runCatching { mp.setOnInfoListener(null) }
            runCatching { mp.setOnVideoSizeChangedListener(null) }
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        surface?.release()
        surface = null
    }

    private fun onPlayerPrepared(mp: MediaPlayer, gen: Long) {
        prepared = true
        videoDurationMs = runCatching { mp.duration }.getOrDefault(0).coerceAtLeast(0)
        val normSeg = videoConfig?.preferredSegment()?.normalizedForDuration(videoDurationMs)
        activeSegment = normSeg
        val behavior = normSeg?.resolveEndBehavior(videoDurationMs)
            ?: PopupVideoSegment.EndBehavior.LoopWholeVideo
        endBehavior = behavior

        when (behavior) {
            PopupVideoSegment.EndBehavior.LoopWholeVideo -> {
                mp.isLooping = true
                val resumeAt = savedPositionMs.takeIf { it > 0 && (videoDurationMs <= 0 || it < videoDurationMs) }
                if (resumeAt != null) {
                    seekPlayer(mp, gen, resumeAt) {
                        if (!pausedByLifecycle) runCatching { mp.start() }
                        onRevealRequested()
                    }
                } else if (!pausedByLifecycle) {
                    runCatching { mp.start() }
                }
            }
            is PopupVideoSegment.EndBehavior.HoldAt -> {
                mp.isLooping = false
                val startPos = normSeg!!.resolveStartPositionMs(
                    durationMs = videoDurationMs,
                    savedPositionMs = savedPositionMs.takeIf { it >= 0 },
                    holdingAtEnd = holdingAtEnd,
                )
                if (holdingAtEnd || startPos + FRAME_TOLERANCE_MS >= behavior.holdMs) {
                    holdingAtEnd = true
                    savedPositionMs = behavior.holdMs
                    seekPlayer(mp, gen, behavior.holdMs) { onRevealRequested() }
                } else {
                    beginSegmentedPlayback(mp, gen, startPos, behavior.holdMs, null)
                }
            }
            is PopupVideoSegment.EndBehavior.LoopTo -> {
                mp.isLooping = false
                val startPos = normSeg!!.resolveStartPositionMs(
                    durationMs = videoDurationMs,
                    savedPositionMs = savedPositionMs.takeIf { it >= 0 },
                    holdingAtEnd = false,
                )
                beginSegmentedPlayback(mp, gen, startPos, behavior.endMs, behavior.loopStartMs)
            }
        }
    }

    private fun beginSegmentedPlayback(
        mp: MediaPlayer,
        gen: Long,
        startMs: Int,
        endMs: Int,
        loopStartMs: Int?,
    ) {
        if (startMs > 0) {
            seekPlayer(mp, gen, startMs) {
                if (!pausedByLifecycle) {
                    runCatching { mp.start() }
                    scheduleEndCheck(mp, gen, endMs, loopStartMs, expectedPosMs = startMs)
                }
                onRevealRequested()
            }
        } else {
            if (!pausedByLifecycle) {
                runCatching { mp.start() }
                scheduleEndCheck(mp, gen, endMs, loopStartMs, expectedPosMs = 0)
            } else {
                onRevealRequested()
            }
        }
    }

    private fun scheduleEndCheck(
        mp: MediaPlayer,
        gen: Long,
        endMs: Int,
        loopStartMs: Int?,
        expectedPosMs: Int? = null,
    ) {
        cancelEndCheck()
        if (pausedByLifecycle || endMs <= 0) return
        // Use expectedPosMs immediately after seekComplete to avoid stale decoder position causing
        // a tight 16ms re-check/re-seek loop on OEM MediaPlayer implementations (#10).
        val curPos = expectedPosMs ?: runCatching { mp.currentPosition }.getOrDefault(0).coerceAtLeast(0)
        val delayMs = (endMs - curPos).toLong().coerceAtLeast(FRAME_TOLERANCE_MS.toLong())
        val task = Runnable {
            if (gen != playbackGeneration || mediaPlayer !== mp || !prepared || pausedByLifecycle || holdingAtEnd) {
                return@Runnable
            }
            val pos = runCatching { mp.currentPosition }.getOrDefault(endMs)
            val playing = runCatching { mp.isPlaying }.getOrDefault(false)
            if (pos + FRAME_TOLERANCE_MS < endMs) {
                if (playing) scheduleEndCheck(mp, gen, endMs, loopStartMs)
                return@Runnable
            }
            handleSegmentBoundaryReached(mp, gen)
        }
        endCheckRunnable = task
        main.postDelayed(task, delayMs)
    }

    private fun handleSegmentBoundaryReached(mp: MediaPlayer, gen: Long) {
        if (gen != playbackGeneration || mediaPlayer !== mp || !prepared) return
        cancelEndCheck()
        when (val behavior = endBehavior) {
            PopupVideoSegment.EndBehavior.LoopWholeVideo -> Unit
            is PopupVideoSegment.EndBehavior.LoopTo -> {
                savedPositionMs = behavior.loopStartMs
                seekPlayer(mp, gen, behavior.loopStartMs, forceSeek = true) {
                    if (!pausedByLifecycle) {
                        runCatching { if (!mp.isPlaying) mp.start() }
                        scheduleEndCheck(mp, gen, behavior.endMs, behavior.loopStartMs, expectedPosMs = behavior.loopStartMs)
                    }
                }
            }
            is PopupVideoSegment.EndBehavior.HoldAt -> {
                holdingAtEnd = true
                savedPositionMs = behavior.holdMs
                runCatching { if (mp.isPlaying) mp.pause() }
                seekPlayer(mp, gen, behavior.holdMs) { onRevealRequested() }
            }
        }
    }

    private fun seekPlayer(
        mp: MediaPlayer,
        gen: Long,
        targetMs: Int,
        forceSeek: Boolean = false,
        onDone: () -> Unit,
    ) {
        val clamped = targetMs.coerceAtLeast(0).let {
            if (videoDurationMs > 0) it.coerceAtMost(videoDurationMs) else it
        }
        val current = runCatching { mp.currentPosition }.getOrDefault(-1)
        if (!forceSeek && current >= 0 && abs(current - clamped) <= FRAME_TOLERANCE_MS) {
            onDone()
            return
        }
        mp.setOnSeekCompleteListener { completed ->
            if (gen != playbackGeneration || mediaPlayer !== completed) return@setOnSeekCompleteListener
            onDone()
        }
        val ok = runCatching {
            mp.seekTo(clamped.toLong(), MediaPlayer.SEEK_CLOSEST)
            true
        }.getOrDefault(false)
        if (!ok) onDone()
    }

    private fun cancelEndCheck() {
        endCheckRunnable?.let(main::removeCallbacks)
        endCheckRunnable = null
    }

    companion object {
        private const val FRAME_TOLERANCE_MS = 16

        /**
         * Explicit silent audio attributes; combined with setVolume(0f, 0f) and zero audio-focus
         * requests so earbud audio playback is never ducked or interrupted.
         */
        private val SILENT_AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }
}
