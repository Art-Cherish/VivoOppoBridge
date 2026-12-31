package dev.ecobridge.vivooppo.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.util.AttributeSet
import android.view.View
import dev.ecobridge.vivooppo.ui.render.AgslTurntableShaders

/**
 * Real-time GPU 3D turntable renderer built on Android 13+ AGSL (RuntimeShader).
 * Shader source lives in [AgslTurntableShaders] so this View only owns shader lifecycle and uniforms.
 *
 * All geometry, materials, and shaders are 100% original procedural code with zero bundled
 * vendor meshes, textures, or trademarks.
 */
class AgslTurntableView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    initialMode: Mode = Mode.EARBUDS,
) : View(context, attrs) {

    enum class Mode { EARBUDS, CASE }

    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var mode: Mode = initialMode
    private var runtimeShader: RuntimeShader? = null
    private var angleRad = 0f
    private var darkMode = false
    private var shaderFailed = false

    init {
        initShader()
    }

    fun setMode(newMode: Mode) {
        if (mode == newMode && runtimeShader != null) return
        mode = newMode
        shaderFailed = false
        initShader()
        invalidate()
    }

    private fun initShader() {
        val src = when (mode) {
            Mode.EARBUDS -> AgslTurntableShaders.EARBUDS_AGSL
            Mode.CASE -> AgslTurntableShaders.CASE_AGSL
        }
        runCatching {
            val shader = RuntimeShader(src)
            runtimeShader = shader
            shaderPaint.shader = shader
        }.onFailure {
            shaderFailed = true
            runtimeShader = null
            shaderPaint.shader = null
        }
    }

    fun setDarkMode(dark: Boolean) {
        if (darkMode == dark) return
        darkMode = dark
        invalidate()
    }

    fun setRotationAngle(radians: Float) {
        angleRad = radians
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || shaderFailed) return
        val shader = runtimeShader ?: return
        shader.setFloatUniform("uResolution", w, h)
        shader.setFloatUniform("uAngle", angleRad)
        shader.setFloatUniform("uDark", if (darkMode) 1.0f else 0.0f)
        canvas.drawRect(0f, 0f, w, h, shaderPaint)
    }
}
