package dev.ecobridge.vivooppo.ui.theme

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.Button

/** Shared button/card styling helpers backed by [UiTokens]. Reused by popup and main screens. */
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
        setStroke(UiTokens.dp(context, strokeWidthDp), strokeColor)
    }

    fun rippleButtonBackground(
        context: Context,
        bgColor: Int,
        rippleColor: Int,
        radiusDp: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthDp: Int = 0,
    ): RippleDrawable {
        val radius = UiTokens.dp(context, radiusDp).toFloat()
        val shape = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = radius
            if (strokeWidthDp > 0 && strokeColor != Color.TRANSPARENT) {
                setStroke(UiTokens.dp(context, strokeWidthDp), strokeColor)
            }
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radius
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), shape, mask)
    }

    fun createPillButton(
        context: Context,
        label: String,
        bgColor: Int,
        rippleColor: Int,
        textColor: Int,
        radiusDp: Int = UiTokens.RadiusDp.PILL,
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

    private fun buildPressScaleAnimator(target: View): StateListAnimator {
        val press = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(target, View.SCALE_X, 0.965f),
                ObjectAnimator.ofFloat(target, View.SCALE_Y, 0.965f),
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
