package dev.ecobridge.vivooppo.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import dev.ecobridge.vivooppo.ui.media.SegmentedVideoPlayer
import dev.ecobridge.vivooppo.ui.media.VideoTransformMath
import dev.ecobridge.vivooppo.ui.theme.UiTokens

/**
 * Thin View wrapper hosting one user-supplied hero visual: static/animated image, muted
 * segmented video ([SegmentedVideoPlayer]), or interactive 3D model ([PopupModelTextureView]).
 */
class SlotMediaView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs), TextureView.SurfaceTextureListener {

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
    private var videoWidth = 0
    private var videoHeight = 0

    var onModelError: (() -> Unit)? = null

    private val videoPlayer = SegmentedVideoPlayer(
        onVideoSizeChanged = { vw, vh ->
            videoWidth = vw
            videoHeight = vh
            applyVideoTransform(textureView.width, textureView.height)
        },
        onRevealRequested = { revealVideo() },
    )

    init {
        addView(imageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(textureView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        textureView.surfaceTextureListener = this
    }

    fun bind(media: PopupHeroMediaStore.LoadedMedia) {
        release()
        when (media) {
            is PopupHeroMediaStore.LoadedMedia.Image -> {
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
                videoPlayer.bind(media.file, media.config)
                textureView.alpha = 0f
                textureView.visibility = View.VISIBLE
                if (textureView.isAvailable) {
                    textureView.surfaceTexture?.let(videoPlayer::start)
                }
            }
            is PopupHeroMediaStore.LoadedMedia.Model -> {
                imageView.setImageDrawable(null)
                imageView.visibility = View.GONE
                textureView.visibility = View.GONE
                val view = modelView ?: PopupModelTextureView(
                    context = context,
                    onFirstFrame = {
                        modelView?.animate()?.alpha(1f)?.setDuration(UiTokens.MotionMs.FADE_REVEAL)?.start()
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
        modelView?.pause()
        videoPlayer.pause()
        val drawable = activeDrawable
        if (drawable is AnimatedImageDrawable) drawable.stop()
    }

    fun resume() {
        modelView?.takeIf { it.visibility == View.VISIBLE }?.resume()
        val drawable = activeDrawable
        if (drawable is AnimatedImageDrawable) drawable.start()
        videoPlayer.resume(textureView.takeIf { it.isAvailable }?.surfaceTexture)
    }

    fun release() {
        val drawable = activeDrawable
        if (drawable is AnimatedImageDrawable) drawable.stop()
        activeDrawable = null
        imageView.setImageDrawable(null)
        modelView?.release()
        modelView?.visibility = View.GONE
        videoPlayer.reset()
        videoWidth = 0
        videoHeight = 0
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        if (videoPlayer.hasActiveVideo) videoPlayer.start(st)
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        applyVideoTransform(width, height)
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        videoPlayer.onSurfaceDestroyed()
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit

    private fun revealVideo() {
        if (textureView.alpha < 1f) {
            textureView.animate().alpha(1f).setDuration(UiTokens.MotionMs.FADE_REVEAL).start()
        }
    }

    private fun applyVideoTransform(viewW: Int, viewH: Int) {
        val seg = videoPlayer.segment
        val isLand = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val (offsetX, offsetY) = seg?.resolveOffset(isLand) ?: (0 to 0)
        val spec = VideoTransformMath.compute(
            viewW = viewW,
            viewH = viewH,
            videoW = videoWidth,
            videoH = videoHeight,
            autoCrop = seg?.autoCrop == true,
            offsetX = offsetX,
            offsetY = offsetY,
        ) ?: return
        val matrix = Matrix().apply {
            setScale(spec.scaleX, spec.scaleY, spec.pivotX, spec.pivotY)
            if (spec.translateX != 0f || spec.translateY != 0f) {
                postTranslate(spec.translateX, spec.translateY)
            }
        }
        textureView.setTransform(matrix)
    }
}
