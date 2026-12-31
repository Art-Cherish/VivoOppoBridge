package dev.ecobridge.vivooppo.ui.main

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import dev.ecobridge.vivooppo.R
import dev.ecobridge.vivooppo.ui.media.PopupPresetStore
import dev.ecobridge.vivooppo.ui.theme.UiTokens
import dev.ecobridge.vivooppo.ui.theme.UiViewFactory

/**
 * Pure presentational card builders shared by [MainActivity].
 * Uses [UiTokens], [UiViewFactory], and `strings.xml` so spacing, radii, ripples, and dark/light
 * palettes stay unified with `ConnectionPopupActivity`.
 */
internal object MainSections {
    fun card(context: Context, palette: UiTokens.Palette, topMarginDp: Int = UiTokens.SpacingDp.SECTION_GAP): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = UiTokens.dp(context, UiTokens.SpacingDp.CARD_PADDING)
            setPadding(pad, pad, pad, pad)
            background = UiViewFactory.cardBackground(
                context = context,
                color = palette.cardBg,
                strokeColor = palette.cardStroke,
                radiusDp = UiTokens.RadiusDp.CARD,
            )
            elevation = UiTokens.dpFloat(context, UiTokens.ElevationDp.CARD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = UiTokens.dp(context, topMarginDp)
            }
        }

    fun sectionTitle(context: Context, palette: UiTokens.Palette, text: String): TextView =
        TextView(context).apply {
            this.text = text
            textSize = UiTokens.TextSp.SECTION
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
        }

    fun caption(context: Context, palette: UiTokens.Palette, text: String, topDp: Int = 6): TextView =
        TextView(context).apply {
            this.text = text
            textSize = UiTokens.TextSp.CAPTION
            setTextColor(palette.textMuted)
            setLineSpacing(UiTokens.dpFloat(context, 2f), 1f)
            layoutParams = matchWidth(context, topDp)
        }

    fun divider(context: Context, palette: UiTokens.Palette, verticalDp: Int = 12): View =
        View(context).apply {
            setBackgroundColor(palette.divider)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                UiTokens.dp(context, 1).coerceAtLeast(1),
            ).apply {
                topMargin = UiTokens.dp(context, verticalDp)
                bottomMargin = UiTokens.dp(context, verticalDp)
            }
        }

    fun badge(context: Context, palette: UiTokens.Palette): TextView =
        TextView(context).apply {
            textSize = UiTokens.TextSp.CAPTION
            setTypeface(typeface, Typeface.BOLD)
            val hp = UiTokens.dp(context, 10)
            val vp = UiTokens.dp(context, 4)
            setPadding(hp, vp, hp, vp)
            updateBadgeStyle(context, this, palette, positive = false)
        }

    fun updateBadgeStyle(
        context: Context,
        view: TextView,
        palette: UiTokens.Palette,
        positive: Boolean,
    ) {
        view.setTextColor(if (positive) palette.success else palette.textMuted)
        view.background = GradientDrawable().apply {
            setColor(if (positive) palette.successSoftBg else palette.buttonSecondaryBg)
            cornerRadius = UiTokens.dp(context, UiTokens.RadiusDp.BADGE).toFloat()
        }
    }

    fun batteryColumn(
        context: Context,
        palette: UiTokens.Palette,
        label: String,
    ): Pair<LinearLayout, TextView> {
        val valueView = TextView(context).apply {
            text = "—"
            textSize = UiTokens.TextSp.POPUP_TITLE
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
            gravity = Gravity.CENTER
        }
        val labelView = TextView(context).apply {
            text = label
            textSize = UiTokens.TextSp.CAPTION
            setTextColor(palette.textMuted)
            gravity = Gravity.CENTER
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val vp = UiTokens.dp(context, 10)
            setPadding(UiTokens.dp(context, 4), vp, UiTokens.dp(context, 4), vp)
            background = GradientDrawable().apply {
                setColor(palette.logBg)
                cornerRadius = UiTokens.dp(context, UiTokens.RadiusDp.MD).toFloat()
            }
            addView(valueView)
            addView(labelView, matchWidth(context, topDp = 2))
        }
        return col to valueView
    }

    fun actionRow(
        context: Context,
        palette: UiTokens.Palette,
        topDp: Int = 8,
        heightDp: Int = UiTokens.SpacingDp.BUTTON_HEIGHT,
        vararg specs: Triple<String, Boolean, () -> Unit>,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = matchWidth(context, topDp)
        val gap = UiTokens.dp(context, 6)
        specs.forEachIndexed { index, (label, primary, onClick) ->
            val btn = UiViewFactory.createPillButton(
                context = context,
                label = label,
                bgColor = if (primary) palette.accent else palette.buttonSecondaryBg,
                rippleColor = if (primary) palette.accentRipple else palette.buttonSecondaryRipple,
                textColor = if (primary) Color.WHITE else palette.buttonSecondaryText,
                radiusDp = UiTokens.RadiusDp.BADGE,
                textSp = UiTokens.TextSp.BUTTON,
                bold = primary,
                horizontalPaddingDp = 6,
                onClick = onClick,
            )
            addView(
                btn,
                LinearLayout.LayoutParams(0, UiTokens.dp(context, heightDp), 1f).apply {
                    if (index > 0) marginStart = gap
                },
            )
        }
    }

    fun fullButton(
        context: Context,
        palette: UiTokens.Palette,
        label: String,
        primary: Boolean,
        topDp: Int = 10,
        onClick: () -> Unit,
    ): Button = UiViewFactory.createPillButton(
        context = context,
        label = label,
        bgColor = if (primary) palette.accent else palette.accentSoftBg,
        rippleColor = if (primary) palette.accentRipple else palette.buttonSecondaryRipple,
        textColor = if (primary) Color.WHITE else palette.accent,
        radiusDp = UiTokens.RadiusDp.BADGE,
        textSp = UiTokens.TextSp.BUTTON,
        bold = true,
        onClick = onClick,
    ).apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            UiTokens.dp(context, UiTokens.SpacingDp.BUTTON_HEIGHT),
        ).apply { topMargin = UiTokens.dp(context, topDp) }
    }

    fun buildPresetRow(
        context: Context,
        palette: UiTokens.Palette,
        targetMap: MutableMap<PopupPresetStore.Preset, Button>,
        onSelect: (PopupPresetStore.Preset) -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = matchWidth(context, topDp = 10)
        val gap = UiTokens.dp(context, 6)
        PopupPresetStore.Preset.entries.forEachIndexed { index, preset ->
            val btn = UiViewFactory.createPillButton(
                context = context,
                label = presetShortLabel(preset),
                bgColor = palette.buttonSecondaryBg,
                rippleColor = palette.buttonSecondaryRipple,
                textColor = palette.buttonSecondaryText,
                radiusDp = UiTokens.RadiusDp.BADGE,
                textSp = UiTokens.TextSp.CAPTION,
                bold = true,
                horizontalPaddingDp = 4,
                onClick = { onSelect(preset) },
            )
            targetMap[preset] = btn
            addView(
                btn,
                LinearLayout.LayoutParams(0, UiTokens.dp(context, UiTokens.SpacingDp.CHIP_HEIGHT), 1f).apply {
                    if (index > 0) marginStart = gap
                },
            )
        }
    }

    fun stylePresetButton(
        context: Context,
        palette: UiTokens.Palette,
        button: Button,
        preset: PopupPresetStore.Preset,
        selected: Boolean,
        hasMedia: Boolean,
    ) {
        val base = presetShortLabel(preset)
        button.text = when {
            selected -> "✓ $base"
            !hasMedia -> "$base(空)"
            else -> base
        }
        val bgColor = when {
            selected -> palette.accent
            hasMedia -> palette.buttonSecondaryBg
            else -> palette.buttonDisabledBg
        }
        val fgColor = when {
            selected -> Color.WHITE
            hasMedia -> palette.buttonSecondaryText
            else -> palette.buttonDisabledText
        }
        val ripple = if (selected) palette.accentRipple else palette.buttonSecondaryRipple
        button.background = UiViewFactory.rippleButtonBackground(
            context = context,
            bgColor = bgColor,
            rippleColor = ripple,
            radiusDp = UiTokens.RadiusDp.BADGE,
            strokeColor = if (selected) Color.TRANSPARENT else palette.cardStroke,
            strokeWidthDp = if (selected) 0 else 1,
        )
        button.setTextColor(fgColor)
    }

    fun macInput(context: Context, palette: UiTokens.Palette): EditText =
        EditText(context).apply {
            hint = context.getString(R.string.main_mac_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            isSingleLine = true
            textSize = UiTokens.TextSp.BODY
            setTextColor(palette.textPrimary)
            setHintTextColor(palette.textMuted)
            typeface = Typeface.MONOSPACE
            val hp = UiTokens.dp(context, 12)
            val vp = UiTokens.dp(context, 10)
            setPadding(hp, vp, hp, vp)
            background = UiViewFactory.cardBackground(
                context = context,
                color = palette.logBg,
                strokeColor = palette.cardStroke,
                radiusDp = UiTokens.RadiusDp.MD,
            )
            layoutParams = matchWidth(context, topDp = 6)
        }

    fun styledCheckBox(context: Context, palette: UiTokens.Palette, textRes: Int): CheckBox =
        CheckBox(context).apply {
            text = context.getString(textRes)
            textSize = UiTokens.TextSp.BODY
            setTextColor(palette.textSecondary)
            layoutParams = matchWidth(context, topDp = 4)
        }

    fun popupSwitch(context: Context, palette: UiTokens.Palette): Switch =
        Switch(context).apply {
            textSize = UiTokens.TextSp.BODY
            setTextColor(palette.textPrimary)
            layoutParams = matchWidth(context, topDp = 2)
        }

    fun header(context: Context, palette: UiTokens.Palette): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val title = TextView(context).apply {
                text = context.getString(R.string.main_header_title)
                textSize = UiTokens.TextSp.HERO_TITLE + 1f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(palette.textPrimary)
                gravity = Gravity.CENTER
            }
            addView(title, matchWidth(context, topDp = 2))
        }

    fun navRow(
        context: Context,
        palette: UiTokens.Palette,
        title: String,
        subtitleView: TextView,
        onClick: () -> Unit,
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        val hp = UiTokens.dp(context, 12)
        val vp = UiTokens.dp(context, 11)
        setPadding(hp, vp, hp, vp)
        background = UiViewFactory.rippleButtonBackground(
            context = context,
            bgColor = palette.logBg,
            rippleColor = palette.buttonSecondaryRipple,
            radiusDp = UiTokens.RadiusDp.MD,
            strokeColor = palette.cardStroke,
            strokeWidthDp = 1,
        )
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                TextView(context).apply {
                    text = title
                    textSize = UiTokens.TextSp.BODY
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(palette.textPrimary)
                },
            )
            addView(subtitleView, matchWidth(context, topDp = 2))
        }
        addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(
            TextView(context).apply {
                text = "›"
                textSize = 20f
                setTextColor(palette.textMuted)
            },
        )
        setOnClickListener { onClick() }
    }

    fun styleSegmentPill(
        context: Context,
        palette: UiTokens.Palette,
        button: Button,
        selected: Boolean,
    ) {
        button.background = UiViewFactory.rippleButtonBackground(
            context = context,
            bgColor = if (selected) palette.accent else palette.buttonSecondaryBg,
            rippleColor = if (selected) palette.accentRipple else palette.buttonSecondaryRipple,
            radiusDp = UiTokens.RadiusDp.BADGE,
        )
        button.setTextColor(if (selected) Color.WHITE else palette.buttonSecondaryText)
    }

    fun logConsole(context: Context, palette: UiTokens.Palette): TextView =
        TextView(context).apply {
            textSize = UiTokens.TextSp.LOG
            typeface = Typeface.MONOSPACE
            setTextColor(palette.logText)
            setTextIsSelectable(true)
            val pad = UiTokens.dp(context, 12)
            setPadding(pad, pad, pad, pad)
            setLineSpacing(UiTokens.dpFloat(context, 2f), 1f)
            background = GradientDrawable().apply {
                setColor(palette.logBg)
                cornerRadius = UiTokens.dp(context, UiTokens.RadiusDp.MD).toFloat()
            }
            layoutParams = matchWidth(context, topDp = 10)
        }

    fun matchWidth(context: Context, topDp: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = UiTokens.dp(context, topDp) }

    // Concise labels fit comfortably in a 3-column mobile row without clipping (fixes ✓ 方案1：模).
    private fun presetShortLabel(preset: PopupPresetStore.Preset): String = when (preset) {
        PopupPresetStore.Preset.MODEL -> "1 模型"
        PopupPresetStore.Preset.IMAGES -> "2 图片"
        PopupPresetStore.Preset.VIDEO -> "3 视频"
    }
}
