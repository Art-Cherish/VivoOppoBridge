package dev.ecobridge.vivooppo.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.view.MotionEvent
import android.view.TextureView
import dev.ecobridge.vivooppo.ui.render.FilamentTextureRenderer
import java.io.File
import kotlin.math.PI

/**
 * Interactive transparent [TextureView] delegating Filament rendering to [FilamentTextureRenderer]
 * while keeping touch-drag orbit and `SurfaceTexture` lifecycle ownership in the View layer.
 *
 * Adapted from pzcn/OPods `ModelTextures.kt` & `ProductVisuals.kt` (GPL-3.0-only).
 */
internal class PopupModelTextureView(
    context: Context,
    private val onFirstFrame: () -> Unit = {},
    private val onError: () -> Unit = {},
) : TextureView(context), TextureView.SurfaceTextureListener {

    private var modelFile: File? = null
    private var renderer: FilamentTextureRenderer? = null
    private var firstFramePending = true
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var dragging = false

    @Volatile private var yaw = 0.0
    @Volatile private var pitch = PopupFilamentModel.HOME_PITCH
    @Volatile private var paused = false

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun bind(file: File) {
        if (modelFile == file && renderer != null) {
            resume()
            return
        }
        releaseRenderer(releaseSurfaceTexture = false)
        modelFile = file
        yaw = 0.0
        pitch = PopupFilamentModel.HOME_PITCH
        paused = false
        firstFramePending = true
        if (isAvailable) {
            surfaceTexture?.let { startRenderer(it, width, height) }
        }
    }

    fun pause() {
        paused = true
        renderer?.setPaused(true)
    }

    fun resume() {
        paused = false
        renderer?.setPaused(false)
    }

    fun release() {
        modelFile = null
        releaseRenderer(releaseSurfaceTexture = false)
    }

    private fun releaseRenderer(releaseSurfaceTexture: Boolean) {
        val old = renderer ?: return
        renderer = null
        old.close(releaseSurfaceTexture = releaseSurfaceTexture)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (renderer == null) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                lastTouchX = event.x
                lastTouchY = event.y
                parent?.requestDisallowInterceptTouchEvent(true)
                renderer?.setDragging(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                val dx = event.x - lastTouchX
                val dy = event.y - lastTouchY
                lastTouchX = event.x
                lastTouchY = event.y
                val scale = 2.0 * PI / width.coerceAtLeast(180).toDouble()
                yaw += dx * scale
                pitch = (pitch + dy * scale * 0.7).coerceIn(-0.65, 0.95)
                renderer?.setPose(yaw, pitch)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                renderer?.setDragging(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (modelFile != null) startRenderer(texture, width, height)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        texture.setDefaultBufferSize(w, h)
        renderer?.resize(w, h)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (renderer == null) return true
        releaseRenderer(releaseSurfaceTexture = true)
        return false
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (firstFramePending) {
            firstFramePending = false
            onFirstFrame()
        }
    }

    override fun onDetachedFromWindow() {
        releaseRenderer(releaseSurfaceTexture = false)
        super.onDetachedFromWindow()
    }

    private fun startRenderer(texture: SurfaceTexture, rawW: Int, rawH: Int) {
        val file = modelFile ?: return
        releaseRenderer(releaseSurfaceTexture = false)
        val w = rawW.coerceAtLeast(1)
        val h = rawH.coerceAtLeast(1)
        texture.setDefaultBufferSize(w, h)
        firstFramePending = true
        val rate = (display?.refreshRate ?: 60f).coerceIn(60f, 144f)
        renderer = FilamentTextureRenderer(
            app = context.applicationContext,
            texture = texture,
            file = file,
            initialWidth = w,
            initialHeight = h,
            refreshRate = rate,
            initialYaw = yaw,
            initialPitch = pitch,
            initialPaused = paused,
            onPoseUpdated = { nextYaw, nextPitch ->
                yaw = nextYaw
                pitch = nextPitch
            },
            onFailure = { sender ->
                if (renderer === sender) onError()
            },
        )
    }
}
