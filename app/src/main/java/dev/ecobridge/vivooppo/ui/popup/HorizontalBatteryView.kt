package dev.ecobridge.vivooppo.ui.popup

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import dev.ecobridge.vivooppo.ui.format.UiFormatters
import dev.ecobridge.vivooppo.ui.theme.UiTokens

/**
 * Minimalist horizontal battery icon with terminal nub, optional geometric charging bolt,
 * and crisp numeric percentage directly underneath. Uses [UiTokens] and [UiFormatters].
 */
internal class HorizontalBatteryView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = UiTokens.spPx(context, UiTokens.TextSp.BATTERY)
    }
    private val bodyRect = RectF()
    private val fillRect = RectF()
    private val nubRect = RectF()
    private val boltPath = Path()

    private var palette: UiTokens.Palette = UiTokens.LightPalette
    private var percent = -1
    private var charging = false

    fun setDarkMode(dark: Boolean) {
        val next = UiTokens.palette(dark)
        if (palette === next) return
        palette = next
        invalidate()
    }

    fun setBattery(nextPercent: Int, isCharging: Boolean) {
        if (percent == nextPercent && charging == isCharging) return
        percent = nextPercent
        charging = isCharging
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val ink = palette.textPrimary
        val muted = palette.textMuted
        val outline = palette.batteryOutline
        val known = UiFormatters.isKnownBattery(percent)

        val bodyW = 20f * d
        val bodyH = 9.5f * d
        val nubW = 1.9f * d
        val nubH = 4.0f * d
        val boltOffset = if (charging && known) 7.5f * d else 0f
        val totalIconW = bodyW + 1.1f * d + nubW + boltOffset

        val iconLeft = (width - totalIconW) * 0.5f
        val iconTop = 3.0f * d

        bodyRect.set(iconLeft, iconTop, iconLeft + bodyW, iconTop + bodyH)
        strokePaint.color = outline
        strokePaint.strokeWidth = 1.15f * d
        canvas.drawRoundRect(bodyRect, 2.2f * d, 2.2f * d, strokePaint)

        val nubLeft = bodyRect.right + 1.0f * d
        nubRect.set(
            nubLeft,
            bodyRect.centerY() - nubH * 0.5f,
            nubLeft + nubW,
            bodyRect.centerY() + nubH * 0.5f,
        )
        fillPaint.color = outline
        canvas.drawRoundRect(nubRect, 0.9f * d, 0.9f * d, fillPaint)

        if (known) {
            val inset = 2.0f * d
            val maxW = (bodyRect.width() - inset * 2f).coerceAtLeast(0f)
            val fillW = (maxW * (percent / 100f)).coerceAtLeast(if (percent > 0) 2.2f * d else 0f)
            if (fillW > 0f) {
                fillRect.set(
                    bodyRect.left + inset,
                    bodyRect.top + inset,
                    bodyRect.left + inset + fillW,
                    bodyRect.bottom - inset,
                )
                fillPaint.color = when {
                    percent <= 15 -> palette.danger
                    percent <= 30 -> palette.warning
                    else -> ink
                }
                canvas.drawRoundRect(fillRect, 1.1f * d, 1.1f * d, fillPaint)
            }
        }

        if (charging && known) {
            val bx = nubRect.right + 4.3f * d
            val by = bodyRect.centerY()
            boltPath.reset()
            boltPath.moveTo(bx + 0.9f * d, by - 4.3f * d)
            boltPath.lineTo(bx - 2.3f * d, by + 0.4f * d)
            boltPath.lineTo(bx + 0.1f * d, by + 0.4f * d)
            boltPath.lineTo(bx - 1.0f * d, by + 4.3f * d)
            boltPath.lineTo(bx + 2.3f * d, by - 0.5f * d)
            boltPath.lineTo(bx - 0.1f * d, by - 0.5f * d)
            boltPath.close()
            fillPaint.color = ink
            canvas.drawPath(boltPath, fillPaint)
        }

        val label = UiFormatters.formatBatteryValue(percent)
        textPaint.color = if (known) ink else muted
        val textCenterX = if (charging && known) bodyRect.centerX() + 1.5f * d else width * 0.5f
        val baseline = bodyRect.bottom + 14.0f * d
        canvas.drawText(label, textCenterX, baseline, textPaint)
    }
}
