package dev.ecobridge.vivooppo.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Choreographer
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI

/**
 * Interactive transparent [TextureView] rendering a user-imported `.glb` / `.vfxms` 3D model
 * on a dedicated Filament render thread, with smooth vsync turntable spin and touch-drag orbit.
 *
 * Adapted from pzcn/OPods `ModelTextures.kt` & `ProductVisuals.kt` (GPL-3.0-only).
 */
internal class PopupModelTextureView(
    context: Context,
    private val onFirstFrame: () -> Unit = {},
    private val onError: () -> Unit = {},
) : TextureView(context), TextureView.SurfaceTextureListener {

    private var modelFile: File? = null
    private var renderer: Renderer? = null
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
        releaseRenderer()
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
        releaseRenderer()
    }

    private fun releaseRenderer() {
        val old = renderer ?: return
        renderer = null
        old.close()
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
        val old = renderer ?: return true
        renderer = null
        old.close()
        return false
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (firstFramePending) {
            firstFramePending = false
            onFirstFrame()
        }
    }

    override fun onDetachedFromWindow() {
        releaseRenderer()
        super.onDetachedFromWindow()
    }

    private fun startRenderer(texture: SurfaceTexture, rawW: Int, rawH: Int) {
        val file = modelFile ?: return
        releaseRenderer()
        val w = rawW.coerceAtLeast(1)
        val h = rawH.coerceAtLeast(1)
        texture.setDefaultBufferSize(w, h)
        firstFramePending = true
        val rate = (display?.refreshRate ?: 60f).coerceIn(60f, 144f)
        renderer = Renderer(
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

    private class Renderer(
        app: Context,
        private val texture: SurfaceTexture,
        file: File,
        initialWidth: Int,
        initialHeight: Int,
        refreshRate: Float,
        initialYaw: Double,
        initialPitch: Double,
        initialPaused: Boolean,
        private val onPoseUpdated: (Double, Double) -> Unit,
        private val onFailure: (Renderer) -> Unit,
    ) {
        private val thread = HandlerThread(
            "VivoOppoBridge-Filament",
            Process.THREAD_PRIORITY_DISPLAY,
        ).apply { start() }
        private val worker = Handler(thread.looper)
        private val main = Handler(app.mainLooper)
        private val surface = Surface(texture)
        private val scheduled = AtomicBoolean(false)
        private var model: PopupFilamentModel? = null
        private var lastFrameNanos = 0L
        private var spinElapsedSec = 0.0
        private var resumeSpinAtNanos = 0L

        @Volatile private var closed = false
        @Volatile private var paused = initialPaused
        @Volatile private var dragging = false
        @Volatile private var yaw = initialYaw
        @Volatile private var pitch = initialPitch
        @Volatile private var width = initialWidth
        @Volatile private var height = initialHeight

        fun setPose(nextYaw: Double, nextPitch: Double) {
            yaw = nextYaw
            pitch = nextPitch
            requestFrame()
        }

        fun setDragging(active: Boolean) {
            dragging = active
            if (!active) {
                resumeSpinAtNanos = System.nanoTime() + DRAG_RESUME_DELAY_NANOS
                spinElapsedSec = 0.0
            }
            requestFrame()
        }

        fun setPaused(value: Boolean) {
            if (paused == value) return
            paused = value
            if (value) {
                worker.post {
                    Choreographer.getInstance().removeFrameCallback(frameCallback)
                    scheduled.set(false)
                }
            } else {
                lastFrameNanos = 0L
                spinElapsedSec = 0.0
                requestFrame()
            }
        }

        fun resize(w: Int, h: Int) {
            if (closed || (w == width && h == height)) return
            width = w
            height = h
            requestFrame()
        }

        private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
            scheduled.set(false)
            if (closed) return@FrameCallback
            val scene = model ?: return@FrameCallback
            val dt = if (lastFrameNanos > 0L) {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).coerceIn(0.0, 0.1)
            } else {
                0.0
            }
            lastFrameNanos = frameTimeNanos

            val spinning = !paused && !dragging && frameTimeNanos >= resumeSpinAtNanos
            if (spinning && dt > 0.0) {
                spinElapsedSec += dt
                val t = (spinElapsedSec / 0.65).coerceIn(0.0, 1.0)
                val eased = (3.0 - 2.0 * t) * t * t
                yaw += 2.0 * PI * AUTO_SPIN_TURNS_PER_SEC * dt * eased
                onPoseUpdated(yaw, pitch)
            }

            runCatching {
                scene.resize(width, height)
                val rendered = scene.draw(yaw, pitch, frameTimeNanos)
                if (!rendered || (!paused && !dragging)) {
                    requestFrame()
                }
            }.onFailure {
                main.post { if (!closed) onFailure(this) }
            }
        }

        private val scheduleTask = Runnable {
            if (!closed && !paused) {
                Choreographer.getInstance().postFrameCallback(frameCallback)
            } else {
                scheduled.set(false)
            }
        }

        init {
            worker.post {
                if (closed) return@post
                runCatching {
                    require(file.length() in 28L..PopupModelDocument.MAX_MODEL_BYTES)
                    val document = checkNotNull(PopupModelDocument.parse(file.readBytes())) {
                        "无效的 3D 模型文件"
                    }
                    val created = PopupFilamentModel.create(document, width, height, refreshRate)
                    model = created
                    created.attach(surface)
                    // Always draw the initial frame immediately even if paused shortly after.
                    created.draw(yaw, pitch, System.nanoTime())
                    if (!paused) requestFrame()
                }.onFailure {
                    main.post { if (!closed) onFailure(this) }
                }
            }
        }

        private fun requestFrame() {
            if (!closed && !paused && scheduled.compareAndSet(false, true)) {
                worker.post(scheduleTask)
            }
        }

        fun close() {
            closed = true
            worker.post {
                try {
                    Choreographer.getInstance().removeFrameCallback(frameCallback)
                    model?.close()
                    model = null
                } finally {
                    surface.release()
                    texture.release()
                    thread.quitSafely()
                }
            }
        }
    }

    companion object {
        // Matches OPods's calm dashboard turntable speed (1 full turn every 14 seconds).
        private const val AUTO_SPIN_TURNS_PER_SEC = 1.0 / 14.0
        private const val DRAG_RESUME_DELAY_NANOS = 1_200_000_000L
    }
}
