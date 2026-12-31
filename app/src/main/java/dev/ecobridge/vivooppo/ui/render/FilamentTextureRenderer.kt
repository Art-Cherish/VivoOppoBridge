package dev.ecobridge.vivooppo.ui.render

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Choreographer
import android.view.Surface
import dev.ecobridge.vivooppo.ui.PopupFilamentModel
import dev.ecobridge.vivooppo.ui.PopupModelDocument
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI

/**
 * Dedicated Filament render-thread controller driving a [SurfaceTexture] with vsync turntable
 * spin and interactive orbit pose updates.
 *
 * Adapted from pzcn/OPods `ModelTextures.kt` (GPL-3.0-only).
 * Only releases the underlying [SurfaceTexture] when the caller transfers ownership via
 * [close]`(releaseSurfaceTexture = true)` from `onSurfaceTextureDestroyed`.
 */
internal class FilamentTextureRenderer(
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
    private val onFailure: (FilamentTextureRenderer) -> Unit,
) {
    private val thread = HandlerThread(
        "VivoOppoBridge-Filament",
        Process.THREAD_PRIORITY_DISPLAY,
    ).apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(app.mainLooper)
    private val surface = Surface(texture)
    private val scheduled = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val textureReleased = AtomicBoolean(false)
    private var model: PopupFilamentModel? = null
    private var lastFrameNanos = 0L
    private var spinElapsedSec = 0.0
    private var resumeSpinAtNanos = 0L

    @Volatile private var paused = initialPaused
    @Volatile private var dragging = false
    @Volatile private var yaw = initialYaw
    @Volatile private var pitch = initialPitch
    @Volatile private var width = initialWidth
    @Volatile private var height = initialHeight

    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        scheduled.set(false)
        if (closed.get()) return@FrameCallback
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
            main.post { if (!closed.get()) onFailure(this) }
        }
    }

    private val scheduleTask = Runnable {
        if (!closed.get() && !paused) {
            Choreographer.getInstance().postFrameCallback(frameCallback)
        } else {
            scheduled.set(false)
        }
    }

    init {
        worker.post {
            if (closed.get()) return@post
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
                main.post { if (!closed.get()) onFailure(this) }
            }
        }
    }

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
        if (closed.get() || (w == width && h == height)) return
        width = w
        height = h
        requestFrame()
    }

    fun close(releaseSurfaceTexture: Boolean) {
        if (!closed.compareAndSet(false, true)) return
        val shouldReleaseTexture = releaseSurfaceTexture && textureReleased.compareAndSet(false, true)
        worker.post {
            try {
                Choreographer.getInstance().removeFrameCallback(frameCallback)
                model?.close()
                model = null
            } finally {
                surface.release()
                if (shouldReleaseTexture) {
                    runCatching { texture.release() }
                }
                thread.quitSafely()
            }
        }
    }

    private fun requestFrame() {
        if (!closed.get() && !paused && scheduled.compareAndSet(false, true)) {
            worker.post(scheduleTask)
        }
    }

    companion object {
        // Matches OPods's calm dashboard turntable speed (1 full turn every 14 seconds).
        private const val AUTO_SPIN_TURNS_PER_SEC = 1.0 / 14.0
        private const val DRAG_RESUME_DELAY_NANOS = 1_200_000_000L
    }
}
