package dev.ecobridge.vivooppo.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Renders one user-supplied high-quality product asset: static PNG/JPG, animated WebP/GIF, or
 * muted MP4/WebM video (never requests audio focus so earbud playback is undisturbed).
 *
 * When a [PopupVideoConfig] is attached, video playback mirrors HeyMelody's segmented timeline
 * rules: seek to `startTime` (SEEK_CLOSEST), loop between `loopTime` and `endTime` if `loopTime`
 * is specified, or pause/hold cleanly on `endTime` when `loopTime` is omitted.
 */
class SlotMediaView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs), TextureView.SurfaceTextureListener {

    private val main = Handler(Looper.getMainLooper())
    private val imageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        visibility = View.GONE
    }
    private val textureView = TextureView(context).apply {
        visibility = View.GONE
        isOpaque = false
    }

    private var activeDrawable: Drawable? = null
    private var modelView: PopupModelTextureView? = null
    var onModelError: (() -> Unit)? = null
    private var videoFile: File? = null
    private var videoConfig: PopupVideoConfig? = null
    private var activeSegment: PopupVideoSegment? = null
    private var endBehavior: PopupVideoSegment.EndBehavior = PopupVideoSegment.EndBehavior.LoopWholeVideo
    private var mediaPlayer: MediaPlayer? = null
    private var surface: Surface? = null
    private var videoWidth = 0
    private var videoHeight = 0
    private var videoDurationMs = 0
    private var prepared = false
    private var holdingAtEnd = false
    private var pausedByLifecycle = false
    private var savedPositionMs = -1
    private var playbackGeneration = 0L
    private var endCheckRunnable: Runnable? = null

    init {
        addView(imageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(textureView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        textureView.surfaceTextureListener = this
    }

    fun bind(media: PopupHeroMediaStore.LoadedMedia) {
        release()
        when (media) {
            is PopupHeroMediaStore.LoadedMedia.Image -> {
                videoFile = null
                videoConfig = null
                activeSegment = null
                modelView?.visibility = View.GONE
                textureView.visibility = View.GONE
                imageView.visibility = View.VISIBLE
                activeDrawable = media.drawable
                imageView.setImageDrawable(media.drawable)
                if (media.drawable is AnimatedImageDrawable) {
                    media.drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                    media.drawable.start()
                }
            }
            is PopupHeroMediaStore.LoadedMedia.Video -> {
                imageView.setImageDrawable(null)
                imageView.visibility = View.GONE
                modelView?.visibility = View.GONE
                videoFile = media.file
                videoConfig = media.config
                activeSegment = media.config?.preferredSegment()
                holdingAtEnd = false
                pausedByLifecycle = false
                savedPositionMs = -1
                textureView.alpha = 0f
                textureView.visibility = View.VISIBLE
                if (textureView.isAvailable) {
                    textureView.surfaceTexture?.let(::startPlayer)
                }
            }
            is PopupHeroMediaStore.LoadedMedia.Model -> {
                imageView.setImageDrawable(null)
                imageView.visibility = View.GONE
                textureView.visibility = View.GONE
                val view = modelView ?: PopupModelTextureView(
                    context = context,
                    onFirstFrame = {
                        modelView?.animate()?.alpha(1f)?.setDuration(140L)?.start()
                    },
                    onError = {
                        modelView?.visibility = View.GONE
                        onModelError?.invoke()
                    },
                ).also { created ->
                    modelView = created
                    addView(created, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                }
                view.alpha = 0f
                view.visibility = View.VISIBLE
                view.bind(media.file)
            }
        }
    }

    fun pause() {
        pausedByLifecycle = true
        cancelEndCheck()
        modelView?.pause()
        val mp = mediaPlayer
        if (mp != null && prepared && !holdingAtEnd) {
            savedPositionMs = runCatching { mp.currentPosition }.getOrDefault(savedPositionMs)
        }
        runCatching { mp?.takeIf { it.isPlaying }?.pause() }
        val d = activeDrawable
        if (d is AnimatedImageDrawable) d.stop()
    }

    fun resume() {
        pausedByLifecycle = false
        modelView?.takeIf { it.visibility == View.VISIBLE }?.resume()
        val d = activeDrawable
        if (d is AnimatedImageDrawable) d.start()
        val mp = mediaPlayer
        if (mp != null && prepared) {
            val gen = playbackGeneration
            if (holdingAtEnd) {
                val holdMs = savedPositionMs.coerceAtLeast(0)
                seekPlayer(mp, gen, holdMs) {
                    revealVideo()
                }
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
                            revealVideo()
                            scheduleEndCheck(mp, gen, behavior.endMs, behavior.loopStartMs)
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
                        seekPlayer(mp, gen, behavior.holdMs) {
                            revealVideo()
                        }
                    } else {
                        runCatching { if (!mp.isPlaying) mp.start() }
                        scheduleEndCheck(mp, gen, behavior.holdMs, null)
                    }
                }
            }
            return
        }
        if (videoFile != null && textureView.isAvailable && mp == null) {
            textureView.surfaceTexture?.let(::startPlayer)
        }
    }

    fun release() {
        val d = activeDrawable
        if (d is AnimatedImageDrawable) d.stop()
        activeDrawable = null
        imageView.setImageDrawable(null)
        modelView?.release()
        modelView?.visibility = View.GONE

        releasePlayerOnly()
        videoFile = null
        videoConfig = null
        activeSegment = null
        endBehavior = PopupVideoSegment.EndBehavior.LoopWholeVideo
        holdingAtEnd = false
        pausedByLifecycle = false
        savedPositionMs = -1
        videoWidth = 0
        videoHeight = 0
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        if (videoFile != null) startPlayer(st)
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        applyVideoTransform(width, height)
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        val mp = mediaPlayer
        if (mp != null && prepared && !holdingAtEnd) {
            savedPositionMs = runCatching { mp.currentPosition }.getOrDefault(savedPositionMs)
        }
        releasePlayerOnly()
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit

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

    private fun startPlayer(st: SurfaceTexture) {
        val file = videoFile ?: return
        releasePlayerOnly()
        val gen = playbackGeneration
        val s = Surface(st)
        surface = s
        val mp = MediaPlayer()
        mediaPlayer = mp
        runCatching {
            mp.setSurface(s)
            mp.setAudioAttributes(SILENT_AUDIO_ATTRIBUTES)
            mp.setDataSource(file.absolutePath)
            mp.setVolume(0f, 0f)
            mp.setOnVideoSizeChangedListener { _, vw, vh ->
                if (gen != playbackGeneration || mediaPlayer !== mp) return@setOnVideoSizeChangedListener
                videoWidth = vw
                videoHeight = vh
                applyVideoTransform(textureView.width, textureView.height)
            }
            mp.setOnInfoListener { _, what, _ ->
                if (gen == playbackGeneration && mediaPlayer === mp && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    revealVideo()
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
            if (mediaPlayer === mp) releasePlayerOnly()
            else {
                mp.release()
                s.release()
            }
        }
    }

    private fun onPlayerPrepared(mp: MediaPlayer, gen: Long) {
        prepared = true
        videoDurationMs = runCatching { mp.duration }.getOrDefault(0).coerceAtLeast(0)
        val rawSeg = videoConfig?.preferredSegment()
        val normSeg = rawSeg?.normalizedForDuration(videoDurationMs)
        activeSegment = normSeg
        val behavior = normSeg?.resolveEndBehavior(videoDurationMs)
            ?: PopupVideoSegment.EndBehavior.LoopWholeVideo
        endBehavior = behavior
        applyVideoTransform(textureView.width, textureView.height)

        when (behavior) {
            PopupVideoSegment.EndBehavior.LoopWholeVideo -> {
                mp.isLooping = true
                val resumeAt = savedPositionMs.takeIf { it > 0 && (videoDurationMs <= 0 || it < videoDurationMs) }
                if (resumeAt != null) {
                    seekPlayer(mp, gen, resumeAt) {
                        if (!pausedByLifecycle) runCatching { mp.start() }
                        revealVideo()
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
                    seekPlayer(mp, gen, behavior.holdMs) {
                        revealVideo()
                    }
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
                    scheduleEndCheck(mp, gen, endMs, loopStartMs)
                }
                revealVideo()
            }
        } else {
            if (!pausedByLifecycle) {
                runCatching { mp.start() }
                scheduleEndCheck(mp, gen, endMs, loopStartMs)
            } else {
                revealVideo()
            }
        }
    }

    private fun scheduleEndCheck(mp: MediaPlayer, gen: Long, endMs: Int, loopStartMs: Int?) {
        cancelEndCheck()
        if (pausedByLifecycle || endMs <= 0) return
        val curPos = runCatching { mp.currentPosition }.getOrDefault(0).coerceAtLeast(0)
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
                        scheduleEndCheck(mp, gen, behavior.endMs, behavior.loopStartMs)
                    }
                }
            }
            is PopupVideoSegment.EndBehavior.HoldAt -> {
                holdingAtEnd = true
                savedPositionMs = behavior.holdMs
                runCatching { if (mp.isPlaying) mp.pause() }
                seekPlayer(mp, gen, behavior.holdMs) {
                    revealVideo()
                }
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

    private fun revealVideo() {
        if (textureView.alpha < 1f) {
            textureView.animate().alpha(1f).setDuration(140L).start()
        }
    }

    private fun applyVideoTransform(viewW: Int, viewH: Int) {
        if (viewW <= 0 || viewH <= 0 || videoWidth <= 0 || videoHeight <= 0) return
        val seg = activeSegment
        val vw = videoWidth.toFloat()
        val vh = videoHeight.toFloat()
        val fw = viewW.toFloat()
        val fh = viewH.toFloat()

        if (seg?.autoCrop == true) {
            val scale = max(fw / vw, fh / vh)
            val matrix = Matrix().apply {
                preTranslate((fw - vw) * 0.5f, (fh - vh) * 0.5f)
                preScale(vw / fw, vh / fh)
                postScale(scale, scale, fw * 0.5f, fh * 0.5f)
                val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                val (rawOx, rawOy) = seg.resolveOffset(isLand)
                val maxDx = ((vw * scale) - fw) * 0.5f
                val maxDy = ((vh * scale) - fh) * 0.5f
                val dx = rawOx.toFloat().coerceIn(-abs(maxDx), abs(maxDx))
                val dy = rawOy.toFloat().coerceIn(-abs(maxDy), abs(maxDy))
                if (dx != 0f || dy != 0f) postTranslate(dx, dy)
            }
            textureView.setTransform(matrix)
            return
        }

        val scale = min(fw / vw, fh / vh)
        val scaledW = vw * scale
        val scaledH = vh * scale
        val matrix = Matrix().apply {
            setScale(scaledW / fw, scaledH / fh, fw * 0.5f, fh * 0.5f)
        }
        textureView.setTransform(matrix)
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
