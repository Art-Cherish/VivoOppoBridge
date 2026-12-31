package dev.ecobridge.vivooppo.ui.main

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.ecobridge.vivooppo.ipc.A2dpCodecCapability
import dev.ecobridge.vivooppo.ipc.A2dpCodecConstants
import dev.ecobridge.vivooppo.ipc.A2dpCodecRequest
import dev.ecobridge.vivooppo.ipc.A2dpCodecSnapshot
import dev.ecobridge.vivooppo.ui.theme.UiTokens
import dev.ecobridge.vivooppo.ui.theme.UiViewFactory

/**
 * Secondary bottom-sheet dialog for A2DP codec, sample rate, and bit depth adjustment.
 * Reads all selectable capabilities from the active Bluetooth snapshot and renders unsupported
 * sample rates / bit depths disabled in gray.
 */
internal object AudioCodecSheet {
    fun show(
        activity: Activity,
        palette: UiTokens.Palette,
        snapshot: A2dpCodecSnapshot?,
        spatialMode: Int,
        onApply: (A2dpCodecRequest) -> Unit,
        onReconnectA2dp: () -> Unit,
    ) {
        val selectable = snapshot?.selectable.orEmpty()
        var chosenCodec: A2dpCodecCapability? = selectable.firstOrNull { it.codecType == snapshot?.codecType }
            ?: selectable.firstOrNull()
        var chosenRateHz: Int = snapshot?.sampleRateHz?.takeIf { hz ->
            chosenCodec?.supportsSampleRateHz(hz) == true
        } ?: chosenCodec?.let { A2dpCodecConstants.sampleRateMaskToHz(it.defaultSampleRateMask()) } ?: 0
        var chosenBits: Int = snapshot?.bitsPerSample?.takeIf { bits ->
            chosenCodec?.supportsBits(bits) == true
        } ?: chosenCodec?.let { A2dpCodecConstants.bitsMaskToBits(it.defaultBitsMask()) } ?: 0

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = UiTokens.dp(activity, 20)
            setPadding(pad, pad, pad, pad)
            background = UiViewFactory.cardBackground(
                context = activity,
                color = palette.cardBg,
                strokeColor = palette.cardStroke,
                radiusDp = UiTokens.RadiusDp.POPUP_CARD,
            )
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(activity).apply {
                    text = "音频编码与采样率"
                    textSize = UiTokens.TextSp.POPUP_TITLE
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(palette.textPrimary)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(
                TextView(activity).apply {
                    text = snapshot?.summaryShort() ?: "未读取"
                    textSize = UiTokens.TextSp.CAPTION
                    setTextColor(palette.accent)
                    setTypeface(typeface, Typeface.BOLD)
                },
            )
        }
        root.addView(headerRow)

        val hintView = TextView(activity).apply {
            textSize = UiTokens.TextSp.CAPTION
            setTextColor(palette.textMuted)
            setLineSpacing(UiTokens.dpFloat(activity, 2f), 1f)
            layoutParams = MainSections.matchWidth(activity, topDp = 6)
        }
        root.addView(hintView)

        val codecContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = MainSections.matchWidth(activity, topDp = 8)
        }
        val rateContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = MainSections.matchWidth(activity, topDp = 8)
        }
        val bitsContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = MainSections.matchWidth(activity, topDp = 8)
        }

        root.addView(sectionLabel(activity, palette, "编解码器", topDp = 14))
        root.addView(codecContainer)
        root.addView(sectionLabel(activity, palette, "采样率（不可选档位为灰色）", topDp = 14))
        root.addView(rateContainer)
        root.addView(sectionLabel(activity, palette, "位深（不可选档位为灰色）", topDp = 14))
        root.addView(bitsContainer)

        val applyBtn: Button = UiViewFactory.createPillButton(
            context = activity,
            label = "应用编码",
            bgColor = palette.accent,
            rippleColor = palette.accentRipple,
            textColor = Color.WHITE,
            radiusDp = UiTokens.RadiusDp.PILL,
            textSp = UiTokens.TextSp.BUTTON,
            bold = true,
            onClick = {
                val cap = chosenCodec ?: return@createPillButton
                val rateMask = A2dpCodecConstants.hzToSampleRateMask(chosenRateHz)
                    .takeIf { it != 0 && cap.supportsSampleRateHz(chosenRateHz) }
                    ?: cap.defaultSampleRateMask()
                val bitsMask = A2dpCodecConstants.bitsToMask(chosenBits)
                    .takeIf { it != 0 && cap.supportsBits(chosenBits) }
                    ?: cap.defaultBitsMask()
                onApply(
                    A2dpCodecRequest(
                        codecType = cap.codecType,
                        sampleRateMask = rateMask,
                        bitsPerSampleMask = bitsMask,
                        channelModeMask = cap.preferredChannelMode(),
                    ),
                )
                dialog.dismiss()
            },
        )

        lateinit var renderChips: () -> Unit
        renderChips = {
            val hasCaps = selectable.isNotEmpty()
            applyBtn.isEnabled = hasCaps && chosenCodec != null
            applyBtn.alpha = if (applyBtn.isEnabled) 1f else 0.45f

            hintView.text = when {
                !hasCaps -> "尚未读到当前耳机可选编码，请先连接耳机或点「重连 A2DP / 刷新状态」"
                spatialMode > 0 && chosenCodec?.let { A2dpCodecConstants.isLhdcV5(it.codecType, it.codecName) } == true ->
                    "提示：当前空间音频已开启，切换 LHDC V5 建议先关闭空间音频"
                else -> "仅展示耳机与手机共同协商出的档位；灰色档位当前编码不支持"
            }

            // Codec row
            codecContainer.removeAllViews()
            val gap = UiTokens.dp(activity, 6)
            if (!hasCaps) {
                listOf("LHDC V5", "AAC", "SBC").forEachIndexed { idx, name ->
                    codecContainer.addView(
                        chipButton(activity, palette, name, selected = false, enabled = false) {},
                        LinearLayout.LayoutParams(0, UiTokens.dp(activity, 40), 1f).apply {
                            if (idx > 0) marginStart = gap
                        },
                    )
                }
            } else {
                selectable.forEachIndexed { idx, cap ->
                    val selected = chosenCodec?.codecType == cap.codecType
                    codecContainer.addView(
                        chipButton(activity, palette, cap.displayName(), selected = selected, enabled = true) {
                            chosenCodec = cap
                            if (!cap.supportsSampleRateHz(chosenRateHz)) {
                                chosenRateHz = A2dpCodecConstants.sampleRateMaskToHz(cap.defaultSampleRateMask())
                            }
                            if (!cap.supportsBits(chosenBits)) {
                                chosenBits = A2dpCodecConstants.bitsMaskToBits(cap.defaultBitsMask())
                            }
                            renderChips()
                        },
                        LinearLayout.LayoutParams(0, UiTokens.dp(activity, 40), 1f).apply {
                            if (idx > 0) marginStart = gap
                        },
                    )
                }
            }

            // Sample rate grid (standard 44.1 / 48 / 96 / 192 kHz, plus 88.2 / 176.4 if advertised)
            rateContainer.removeAllViews()
            val rates = chosenCodec?.displaySampleRates() ?: A2dpCodecConstants.STANDARD_SAMPLE_RATES
            val rateChunks = rates.chunked(if (rates.size <= 4) 4 else 3)
            rateChunks.forEachIndexed { rowIdx, rowRates ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = MainSections.matchWidth(activity, topDp = if (rowIdx == 0) 0 else 6)
                }
                rowRates.forEachIndexed { colIdx, hz ->
                    val supported = chosenCodec?.supportsSampleRateHz(hz) == true
                    val selected = supported && chosenRateHz == hz
                    row.addView(
                        chipButton(
                            activity,
                            palette,
                            A2dpCodecConstants.formatSampleRateShort(hz),
                            selected = selected,
                            enabled = supported,
                        ) {
                            chosenRateHz = hz
                            renderChips()
                        },
                        LinearLayout.LayoutParams(0, UiTokens.dp(activity, 40), 1f).apply {
                            if (colIdx > 0) marginStart = gap
                        },
                    )
                }
                rateContainer.addView(row)
            }

            // Bit depth row (16 / 24 / 32 bit)
            bitsContainer.removeAllViews()
            A2dpCodecConstants.ALL_BITS_PER_SAMPLE.forEachIndexed { idx, bits ->
                val supported = chosenCodec?.supportsBits(bits) == true
                val selected = supported && chosenBits == bits
                bitsContainer.addView(
                    chipButton(activity, palette, "${bits} bit", selected = selected, enabled = supported) {
                        chosenBits = bits
                        renderChips()
                    },
                    LinearLayout.LayoutParams(0, UiTokens.dp(activity, 40), 1f).apply {
                        if (idx > 0) marginStart = gap
                    },
                )
            }
        }
        renderChips()

        val gap = UiTokens.dp(activity, 8)
        val buttonsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = MainSections.matchWidth(activity, topDp = 18)
            val cancelBtn = UiViewFactory.createPillButton(
                context = activity,
                label = "取消",
                bgColor = palette.buttonSecondaryBg,
                rippleColor = palette.buttonSecondaryRipple,
                textColor = palette.buttonSecondaryText,
                radiusDp = UiTokens.RadiusDp.PILL,
                textSp = UiTokens.TextSp.BUTTON,
                bold = false,
                onClick = { dialog.dismiss() },
            )
            val reconnectBtn = UiViewFactory.createPillButton(
                context = activity,
                label = "重连A2DP",
                bgColor = palette.accentSoftBg,
                rippleColor = palette.buttonSecondaryRipple,
                textColor = palette.accent,
                radiusDp = UiTokens.RadiusDp.PILL,
                textSp = UiTokens.TextSp.BUTTON,
                bold = true,
                onClick = {
                    onReconnectA2dp()
                    dialog.dismiss()
                },
            )
            addView(cancelBtn, LinearLayout.LayoutParams(0, UiTokens.dp(activity, 44), 1f))
            addView(reconnectBtn, LinearLayout.LayoutParams(0, UiTokens.dp(activity, 44), 1f).apply { marginStart = gap })
            addView(applyBtn, LinearLayout.LayoutParams(0, UiTokens.dp(activity, 44), 1.15f).apply { marginStart = gap })
        }
        root.addView(buttonsRow)

        dialog.setContentView(root)
        dialog.window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setGravity(Gravity.BOTTOM)
            val outer = UiTokens.dp(activity, 12)
            win.decorView.setPadding(outer, outer, outer, outer + UiTokens.dp(activity, 8))
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    private fun sectionLabel(
        activity: Activity,
        palette: UiTokens.Palette,
        title: String,
        topDp: Int,
    ): TextView = TextView(activity).apply {
        text = title
        textSize = UiTokens.TextSp.CAPTION
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(palette.textSecondary)
        layoutParams = MainSections.matchWidth(activity, topDp = topDp)
    }

    private fun chipButton(
        activity: Activity,
        palette: UiTokens.Palette,
        label: String,
        selected: Boolean,
        enabled: Boolean,
        onClick: () -> Unit,
    ): Button = UiViewFactory.createPillButton(
        context = activity,
        label = label,
        bgColor = when {
            selected -> palette.accent
            enabled -> palette.buttonSecondaryBg
            else -> palette.buttonDisabledBg
        },
        rippleColor = if (selected) palette.accentRipple else palette.buttonSecondaryRipple,
        textColor = when {
            selected -> Color.WHITE
            enabled -> palette.buttonSecondaryText
            else -> palette.buttonDisabledText
        },
        radiusDp = UiTokens.RadiusDp.BADGE,
        textSp = UiTokens.TextSp.CAPTION,
        bold = selected || enabled,
        horizontalPaddingDp = 4,
        strokeColor = if (!selected && enabled) palette.cardStroke else Color.TRANSPARENT,
        strokeWidthDp = if (!selected && enabled) 1 else 0,
        onClick = onClick,
    ).apply {
        isEnabled = enabled
        isClickable = enabled
        alpha = if (enabled) 1f else 0.72f
    }
}
