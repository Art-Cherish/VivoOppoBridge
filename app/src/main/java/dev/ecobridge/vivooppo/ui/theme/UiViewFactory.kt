package dev.ecobridge.vivooppo.ui.theme

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.Button

/**
 * Shared translucent glassmorphism button and card styling helpers backed by [UiTokens].
 * Reused across MainActivity, secondary dialogs, and ConnectionPopupActivity.
 */
internal object UiViewFactory {
    fun cardBackground(
        context: Context,
        color: Int,
        strokeColor: Int,
        radiusDp: Int,
        strokeWidthDp: Int = 1,
    ): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = UiTokens.dp(context, radiusDp).toFloat()
        setStroke(UiTokens.dp(context, strokeWidthDp).coerceAtLeast(1), strokeColor)
    }

    /**
     * Builds a translucent frosted-glass button background with subtle vertical tint gradient,
     * specular top-edge sheen, crisp glass rim, and ripple feedback.
     */
    fun rippleButtonBackground(
        context: Context,
        bgColor: Int,
        rippleColor: Int,
        radiusDp: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthDp: Int = 0,
    ): RippleDrawable {
        val radius = UiTokens.dp(context, radiusDp).toFloat()
        val lum = luminance(bgColor)
        val baseAlpha = Color.alpha(bgColor).coerceAtLeast(1)
        val glassTop = when {
            baseAlpha < 40 -> bgColor
            lum < 0.48 -> adjustColor(bgColor, alpha = (baseAlpha * 0.86f).toInt().coerceIn(190, 232), brighten = 0.16f)
            else -> adjustColor(bgColor, alpha = (baseAlpha * 0.78f).toInt().coerceIn(132, 212), brighten = 0.10f)
        }
        val glassBottom = when {
            baseAlpha < 40 -> bgColor
            lum < 0.48 -> adjustColor(bgColor, alpha = (baseAlpha * 0.90f).toInt().coerceIn(200, 240), brighten = -0.06f)
            else -> adjustColor(bgColor, alpha = (baseAlpha * 0.72f).toInt().coerceIn(112, 198), brighten = -0.04f)
        }
        val effectiveStrokeColor = when {
            strokeWidthDp > 0 && strokeColor != Color.TRANSPARENT -> strokeColor
            lum < 0.48 -> Color.argb(92, 255, 255, 255)
            else -> Color.argb(54, 71, 85, 105)
        }
        val strokePx = UiTokens.dp(context, if (strokeWidthDp > 0) strokeWidthDp else 1).coerceAtLeast(1)

        val body = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(glassTop, glassBottom)).apply {
            cornerRadius = radius
            setStroke(strokePx, effectiveStrokeColor)
        }
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.argb(if (lum < 0.48) 76 else 118, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
            ),
        ).apply {
            cornerRadius = radius
        }
        val layers = LayerDrawable(arrayOf<Drawable>(body, sheen)).apply {
            val inset = strokePx
            setLayerInset(1, inset, inset, inset, inset * 3)
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radius
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), layers, mask)
    }

    /** Crisp translucent white glass oval capsule (used for Cancel buttons on dialogs). */
    fun whiteGlassBackground(
        context: Context,
        rippleColor: Int,
        radiusDp: Int = UiTokens.RadiusDp.BADGE,
    ): RippleDrawable {
        val radius = UiTokens.dp(context, radiusDp).toFloat()
        val strokePx = UiTokens.dp(context, 1).coerceAtLeast(1)
        val body = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(242, 255, 255, 255), Color.argb(220, 240, 244, 250)),
        ).apply {
            cornerRadius = radius
            setStroke(strokePx, Color.argb(64, 15, 23, 42))
        }
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(130, 255, 255, 255), Color.argb(0, 255, 255, 255)),
        ).apply { cornerRadius = radius }
        val layers = LayerDrawable(arrayOf<Drawable>(body, sheen)).apply {
            setLayerInset(1, strokePx, strokePx, strokePx, strokePx * 3)
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radius
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), layers, mask)
    }

    fun createPillButton(
        context: Context,
        label: String,
        bgColor: Int,
        rippleColor: Int,
        textColor: Int,
        radiusDp: Int = UiTokens.RadiusDp.BADGE,
        textSp: Float = UiTokens.TextSp.POPUP_BUTTON,
        bold: Boolean = true,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthDp: Int = 0,
        horizontalPaddingDp: Int = 10,
        onClick: () -> Unit,
    ): Button = Button(context).apply {
        text = label
        textSize = textSp
        isAllCaps = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        val hp = UiTokens.dp(context, horizontalPaddingDp)
        setPadding(hp, 0, hp, 0)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setTextColor(textColor)
        background = rippleButtonBackground(
            context = context,
            bgColor = bgColor,
            rippleColor = rippleColor,
            radiusDp = radiusDp,
            strokeColor = strokeColor,
            strokeWidthDp = strokeWidthDp,
        )
        stateListAnimator = buildPressScaleAnimator(this)
        setOnClickListener { onClick() }
    }

    private fun luminance(color: Int): Double =
        (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0

    private fun adjustColor(color: Int, alpha: Int, brighten: Float): Int {
        fun ch(v: Int): Int = if (brighten >= 0f) {
            (v + (255 - v) * brighten).toInt().coerceIn(0, 255)
        } else {
            (v * (1f + brighten)).toInt().coerceIn(0, 255)
        }
        return Color.argb(alpha.coerceIn(0, 255), ch(Color.red(color)), ch(Color.green(color)), ch(Color.blue(color)))
    }

    private fun buildPressScaleAnimator(target: View): StateListAnimator {
        val press = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(target, View.SCALE_X, 0.96f),
                ObjectAnimator.ofFloat(target, View.SCALE_Y, 0.96f),
            )
            duration = UiTokens.MotionMs.PRESS_DOWN
            interpolator = DecelerateInterpolator()
        }
        val release = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(target, View.SCALE_X, 1.0f),
                ObjectAnimator.ofFloat(target, View.SCALE_Y, 1.0f),
            )
            duration = UiTokens.MotionMs.PRESS_RELEASE
            interpolator = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
        }
        return StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed), press)
            addState(intArrayOf(), release)
        }
    }
}
