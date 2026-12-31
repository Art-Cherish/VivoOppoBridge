package dev.ecobridge.vivooppo.ui.main

import android.animation.ArgbEvaluator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import dev.ecobridge.vivooppo.protocol.NoiseMode
import dev.ecobridge.vivooppo.ui.theme.UiTokens
import kotlin.math.abs
import kotlin.math.min

/**
 * Glassmorphic elongated pill switcher for the 3 noise modes (降噪 | 关闭 | 通透).
 *
 * Uses a custom damped-harmonic spring driven by [Choreographer] (no extra AndroidX dependency)
 * so switching modes animates with a lively, elastic blue capsule glide, subtle squash-and-stretch,
 * and smooth text color cross-fade.
 */
internal class GlassNoiseSegmentView(
    context: Context,
    private val palette: UiTokens.Palette,
    private val onModeSelected: (NoiseMode) -> Unit,
) : View(context), Choreographer.FrameCallback {

    private val modes = listOf(NoiseMode.ANC, NoiseMode.OFF, NoiseMode.TRANSPARENCY)
    private val labels = listOf("降噪", "关闭", "通透")

    private val glassFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = UiTokens.dpFloat(context, 1.25f)
    }
    private val glassSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = UiTokens.spPx(context, UiTokens.TextSp.BUTTON + 0.5f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val trackRect = RectF()
    private val innerRect = RectF()
    private val pillRect = RectF()
    private val argb = ArgbEvaluator()

    private var selectedIndex = 1
    private var springPos = 1f
    private var springVel = 0f
    private var targetPos = 1f
    private var pressScale = 1f
    private var lastFrameNanos = 0L
    private var animating = false

    private val trackInsetPx = UiTokens.dpFloat(context, 5.5f)

    init {
        isClickable = true
        elevation = UiTokens.dpFloat(context, 8f)
        contentDescription = "降噪模式切换"
    }

    fun setSelectedMode(mode: NoiseMode?, animate: Boolean) {
        val target = modes.indexOf(mode ?: NoiseMode.OFF).coerceAtLeast(0)
        if (target == selectedIndex && (!animate || abs(targetPos - target) < 0.001f)) return
        selectedIndex = target
        targetPos = target.toFloat()
        if (!animate || !isLaidOut) {
            stopSpring()
            springPos = targetPos
            springVel = 0f
            invalidate()
        } else {
            startSpring()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredH = UiTokens.dp(context, 56)
        val w = resolveSize(MeasureSpec.getSize(widthMeasureSpec), widthMeasureSpec)
        val h = resolveSize(desiredH, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val strokeHalf = glassBorderPaint.strokeWidth / 2f
        trackRect.set(strokeHalf, strokeHalf, w - strokeHalf, h - strokeHalf)
        innerRect.set(
            trackInsetPx,
            trackInsetPx,
            w - trackInsetPx,
            h - trackInsetPx,
        )
        rebuildGlassShaders(w.toFloat(), h.toFloat())
    }

    private fun rebuildGlassShaders(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        if (palette.isDark) {
            glassFillPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(
                    Color.argb(145, 58, 66, 82),
                    Color.argb(110, 34, 39, 49),
                    Color.argb(128, 44, 51, 64),
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
            glassBorderPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                Color.argb(110, 255, 255, 255),
                Color.argb(38, 255, 255, 255),
                Shader.TileMode.CLAMP,
            )
            glassSheenPaint.shader = LinearGradient(
                0f, 0f, 0f, h * 0.52f,
                Color.argb(46, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Shader.TileMode.CLAMP,
            )
        } else {
            glassFillPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(
                    Color.argb(218, 255, 255, 255),
                    Color.argb(195, 228, 236, 248),
                    Color.argb(218, 244, 248, 254),
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
            glassBorderPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                Color.argb(66, 100, 116, 139),
                Color.argb(46, 15, 23, 42),
                Shader.TileMode.CLAMP,
            )
            glassSheenPaint.shader = LinearGradient(
                0f, 0f, 0f, h * 0.48f,
                Color.argb(150, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Shader.TileMode.CLAMP,
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val outerRadius = trackRect.height() / 2f
        canvas.drawRoundRect(trackRect, outerRadius, outerRadius, glassFillPaint)
        canvas.drawRoundRect(trackRect, outerRadius, outerRadius, glassSheenPaint)
        canvas.drawRoundRect(trackRect, outerRadius, outerRadius, glassBorderPaint)

        // Elastic blue oval capsule indicator.
        val segWidth = innerRect.width() / modes.size.toFloat()
        val clampedCenterPos = springPos.coerceIn(-0.18f, (modes.size - 1) + 0.18f)
        val centerX = innerRect.left + (clampedCenterPos + 0.5f) * segWidth
        val centerY = innerRect.centerY()

        // Squash-and-stretch proportional to spring velocity for a playful Q-elastic feel.
        val speedFactor = min(abs(springVel) * 0.032f, 0.14f)
        val stretchX = (1f + speedFactor) * pressScale
        val squashY = (1f - speedFactor * 0.42f) * (2f - pressScale.coerceAtMost(1f)).coerceAtMost(1.03f)
        val pillHalfW = (segWidth * 0.5f - UiTokens.dpFloat(context, 1f)) * stretchX
        val pillHalfH = (innerRect.height() * 0.5f) * squashY

        pillRect.set(centerX - pillHalfW, centerY - pillHalfH, centerX + pillHalfW, centerY + pillHalfH)
        val pillRadius = pillRect.height() / 2f

        // Soft blue glow beneath the active capsule, kept strictly inside the glass rim.
        pillGlowPaint.color = Color.argb(if (palette.isDark) 72 else 48, 0x00, 0x77, 0xFF)
        val glowOffset = UiTokens.dpFloat(context, 1.5f)
        canvas.drawRoundRect(
            pillRect.left,
            pillRect.top + glowOffset,
            pillRect.right,
            pillRect.bottom + glowOffset,
            pillRadius,
            pillRadius,
            pillGlowPaint,
        )

        pillPaint.shader = LinearGradient(
            pillRect.left, pillRect.top, pillRect.left, pillRect.bottom,
            if (palette.isDark) Color.parseColor("#3B9BFF") else Color.parseColor("#1D8BFF"),
            if (palette.isDark) Color.parseColor("#1C72F5") else Color.parseColor("#0066F5"),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillPaint)

        // Subtle glass highlight sheen along top edge of active capsule.
        pillSheenPaint.shader = LinearGradient(
            pillRect.left, pillRect.top, pillRect.left, pillRect.centerY() + pillHalfH * 0.15f,
            Color.argb(72, 255, 255, 255),
            Color.argb(0, 255, 255, 255),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillSheenPaint)

        // Centered labels with smooth color transition as the capsule glides across each slot.
        val fm = textPaint.fontMetrics
        val baseline = innerRect.centerY() - (fm.ascent + fm.descent) / 2f
        val inactiveColor = if (palette.isDark) Color.argb(210, 229, 231, 235) else Color.parseColor("#334155")
        for (i in modes.indices) {
            val slotCenterX = innerRect.left + (i + 0.5f) * segWidth
            val dist = abs(springPos - i.toFloat()).coerceIn(0f, 1f)
            val fraction = 1f - dist
            textPaint.color = argb.evaluate(fraction, inactiveColor, Color.WHITE) as Int
            canvas.drawText(labels[i], slotCenterX, baseline, textPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressScale = 0.965f
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                pressScale = 1f
                val segWidth = (innerRect.width() / modes.size.toFloat()).coerceAtLeast(1f)
                val idx = ((event.x - innerRect.left) / segWidth).toInt().coerceIn(0, modes.lastIndex)
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                val mode = modes[idx]
                selectedIndex = idx
                targetPos = idx.toFloat()
                // Small velocity kick makes even repeated taps feel springy.
                springVel += if (idx > springPos) 1.6f else if (idx < springPos) -1.6f else 0.9f
                startSpring()
                onModeSelected(mode)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressScale = 1f
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun startSpring() {
        if (animating) return
        animating = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun stopSpring() {
        if (!animating) return
        animating = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!animating) return
        val dt = if (lastFrameNanos == 0L) {
            1f / 60f
        } else {
            ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
        }
        lastFrameNanos = frameTimeNanos

        // Underdamped spring: crisp glide with a playful Q-elastic overshoot.
        val stiffness = 270f
        val damping = 16.2f
        val force = (targetPos - springPos) * stiffness - springVel * damping
        springVel += force * dt
        springPos += springVel * dt

        if (abs(targetPos - springPos) < 0.0015f && abs(springVel) < 0.008f) {
            springPos = targetPos
            springVel = 0f
            animating = false
            invalidate()
            return
        }
        invalidate()
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun onDetachedFromWindow() {
        stopSpring()
        super.onDetachedFromWindow()
    }
}
