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
import dev.ecobridge.vivooppo.R
import dev.ecobridge.vivooppo.ipc.BridgeSettings
import dev.ecobridge.vivooppo.ui.PopupHeroMediaStore
import dev.ecobridge.vivooppo.ui.media.PopupPresetStore
import dev.ecobridge.vivooppo.ui.theme.UiTokens
import dev.ecobridge.vivooppo.ui.theme.UiViewFactory

/**
 * Secondary bottom-sheet dialogs consolidating popup-media management and target bridge settings,
 * keeping [MainActivity] uncluttered while preserving every existing capability.
 */
internal object MainDialogs {
    fun showPopupMediaDialog(
        activity: Activity,
        palette: UiTokens.Palette,
        state: MainUiState,
        controller: MainViewController,
    ) {
        val dialog = createBottomSheet(activity)
        val root = sheetContainer(activity, palette, activity.getString(R.string.main_section_popup))

        root.addView(
            MainSections.caption(
                activity, palette,
                "弹窗主视觉：${state.heroSummary}",
                topDp = 4,
            ).apply { setTextColor(palette.textSecondary) },
        )
        val on = activity.getString(R.string.main_perm_on)
        val off = activity.getString(R.string.main_perm_off)
        root.addView(
            MainSections.caption(
                activity, palette,
                "权限：悬浮窗 ${if (state.overlayGranted) on else off} · 通知降级 ${if (state.notificationGranted) on else off}",
                topDp = 2,
            ),
        )

        val presetButtons = LinkedHashMap<PopupPresetStore.Preset, Button>()
        root.addView(
            MainSections.buildPresetRow(activity, palette, presetButtons) { preset ->
                controller.switchPreset(preset)
                presetButtons.forEach { (p, btn) ->
                    MainSections.stylePresetButton(
                        activity, palette, btn, p,
                        selected = p == preset,
                        hasMedia = state.presetAvailability[p] == true,
                    )
                }
            },
        )
        presetButtons.forEach { (preset, btn) ->
            MainSections.stylePresetButton(
                activity, palette, btn, preset,
                selected = preset == state.activePreset,
                hasMedia = state.presetAvailability[preset] == true,
            )
        }

        root.addView(
            MainSections.actionRow(
                activity, palette, topDp = 10,
                specs = arrayOf(
                    Triple(activity.getString(R.string.main_action_preview), true) {
                        dialog.dismiss()
                        controller.previewPopup()
                    },
                    Triple(activity.getString(R.string.main_action_import_earbuds), false) {
                        dialog.dismiss()
                        controller.openHeroMediaPicker(PopupHeroMediaStore.Slot.EARBUDS)
                    },
                    Triple(activity.getString(R.string.main_action_import_case), false) {
                        dialog.dismiss()
                        controller.openHeroMediaPicker(PopupHeroMediaStore.Slot.CASE)
                    },
                ),
            ),
        )
        root.addView(
            MainSections.actionRow(
                activity, palette, topDp = 8,
                specs = arrayOf(
                    Triple(activity.getString(R.string.main_action_import_full), false) {
                        dialog.dismiss()
                        controller.openHeroMediaPicker(PopupHeroMediaStore.Slot.FULL)
                    },
                    Triple(activity.getString(R.string.main_action_import_config), false) {
                        dialog.dismiss()
                        controller.openConfigSlotChooser()
                    },
                    Triple(activity.getString(R.string.main_action_reset_media), false) {
                        dialog.dismiss()
                        controller.clearHeroMedia()
                    },
                ),
            ),
        )
        root.addView(
            MainSections.actionRow(
                activity, palette, topDp = 8,
                specs = arrayOf(
                    Triple(activity.getString(R.string.main_action_overlay_perm), false) {
                        controller.openOverlayPermission()
                    },
                    Triple(activity.getString(R.string.main_action_notify_perm), false) {
                        controller.requestNotificationPermission()
                    },
                ),
            ),
        )
        root.addView(MainSections.caption(activity, palette, activity.getString(R.string.main_media_hint), topDp = 10))
        root.addView(
            MainSections.fullButton(activity, palette, "关闭", primary = false, topDp = 12) { dialog.dismiss() },
        )

        showSheet(activity, dialog, root)
    }

    fun showBridgeSettingsDialog(
        activity: Activity,
        palette: UiTokens.Palette,
        current: BridgeSettings,
        connectionPopupEnabled: Boolean,
        controller: MainViewController,
    ) {
        val dialog = createBottomSheet(activity)
        val root = sheetContainer(activity, palette, activity.getString(R.string.main_section_settings))

        root.addView(MainSections.caption(activity, palette, activity.getString(R.string.main_mac_label), topDp = 6))
        val macInput = MainSections.macInput(activity, palette).apply { setText(current.targetMac) }
        root.addView(macInput)

        val matchByName = MainSections.styledCheckBox(activity, palette, R.string.main_opt_match_name).apply {
            isChecked = current.matchByName
        }
        val verbose = MainSections.styledCheckBox(activity, palette, R.string.main_opt_verbose).apply {
            isChecked = current.verboseLogging
        }
        val enabled = MainSections.styledCheckBox(activity, palette, R.string.main_opt_enabled).apply {
            isChecked = current.enabled
        }
        root.addView(matchByName)
        root.addView(verbose)
        root.addView(enabled)
        root.addView(MainSections.caption(activity, palette, activity.getString(R.string.main_scope_hint), topDp = 8))

        val gap = UiTokens.dp(activity, 8)
        root.addView(
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = MainSections.matchWidth(activity, topDp = 14)
                addView(
                    UiViewFactory.createPillButton(
                        context = activity,
                        label = "取消",
                        bgColor = palette.buttonSecondaryBg,
                        rippleColor = palette.buttonSecondaryRipple,
                        textColor = palette.buttonSecondaryText,
                        radiusDp = UiTokens.RadiusDp.BADGE,
                        textSp = UiTokens.TextSp.BUTTON,
                        bold = false,
                        onClick = { dialog.dismiss() },
                    ),
                    LinearLayout.LayoutParams(0, UiTokens.dp(activity, 44), 1f),
                )
                addView(
                    UiViewFactory.createPillButton(
                        context = activity,
                        label = activity.getString(R.string.main_action_save),
                        bgColor = palette.accent,
                        rippleColor = palette.accentRipple,
                        textColor = Color.WHITE,
                        radiusDp = UiTokens.RadiusDp.BADGE,
                        textSp = UiTokens.TextSp.BUTTON,
                        bold = true,
                        onClick = {
                            controller.saveSettings(
                                rawMac = macInput.text.toString(),
                                matchByName = matchByName.isChecked,
                                verboseLogging = verbose.isChecked,
                                enabled = enabled.isChecked,
                                connectionPopupEnabled = connectionPopupEnabled,
                            )
                            dialog.dismiss()
                        },
                    ),
                    LinearLayout.LayoutParams(0, UiTokens.dp(activity, 44), 1.3f).apply { marginStart = gap },
                )
            },
        )

        showSheet(activity, dialog, root)
    }

    /**
     * Centered confirmation dialog for manual Hi-Res toggle with red glass oval Confirm and
     * white glass oval Cancel buttons.
     */
    fun showHiResConfirmDialog(
        activity: Activity,
        palette: UiTokens.Palette,
        enable: Boolean,
        onConfirm: () -> Unit,
    ) {
        val dialog = Dialog(activity).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = UiTokens.dp(activity, 22)
            setPadding(pad, pad, pad, pad)
            background = UiViewFactory.cardBackground(
                context = activity,
                color = if (palette.isDark) Color.argb(232, 30, 34, 42) else Color.argb(242, 255, 255, 255),
                strokeColor = if (palette.isDark) Color.argb(72, 255, 255, 255) else Color.argb(46, 15, 23, 42),
                radiusDp = UiTokens.RadiusDp.POPUP_CARD,
            )
            elevation = UiTokens.dpFloat(activity, 14f)
        }

        root.addView(
            TextView(activity).apply {
                text = if (enable) "开启 Hi-Res 模式？" else "关闭 Hi-Res 模式？"
                textSize = UiTokens.TextSp.POPUP_TITLE
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(palette.textPrimary)
                gravity = Gravity.CENTER
            },
        )
        root.addView(
            TextView(activity).apply {
                text = if (enable) {
                    "开启后将与空间音频互斥；耳机重连上线后将保持默认 LHDC V5（48k / 24bit），不会自动更改采样率。"
                } else {
                    "关闭后将退出 Hi-Res 模式，高采样率（96k / 192k）可能变为不可选，耳机可能短暂重连。"
                }
                textSize = UiTokens.TextSp.BODY
                setTextColor(palette.textSecondary)
                gravity = Gravity.CENTER
                setLineSpacing(UiTokens.dpFloat(activity, 3f), 1f)
                layoutParams = MainSections.matchWidth(activity, topDp = 10)
            },
        )

        val gap = UiTokens.dp(activity, 10)
        val buttons = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = MainSections.matchWidth(activity, topDp = 18)

            val cancelBtn = UiViewFactory.createPillButton(
                context = activity,
                label = "取消",
                bgColor = Color.WHITE,
                rippleColor = Color.argb(32, 0, 0, 0),
                textColor = Color.parseColor("#1E293B"),
                radiusDp = UiTokens.RadiusDp.BADGE,
                textSp = UiTokens.TextSp.BUTTON,
                bold = true,
                onClick = { dialog.dismiss() },
            ).apply {
                background = UiViewFactory.whiteGlassBackground(
                    context = activity,
                    rippleColor = Color.argb(32, 0, 0, 0),
                    radiusDp = UiTokens.RadiusDp.BADGE,
                )
            }

            val confirmBtn = UiViewFactory.createPillButton(
                context = activity,
                label = "确认",
                bgColor = Color.parseColor("#EF4444"),
                rippleColor = Color.argb(64, 255, 255, 255),
                textColor = Color.WHITE,
                radiusDp = UiTokens.RadiusDp.BADGE,
                textSp = UiTokens.TextSp.BUTTON,
                bold = true,
                onClick = {
                    dialog.dismiss()
                    onConfirm()
                },
            )

            addView(cancelBtn, LinearLayout.LayoutParams(0, UiTokens.dp(activity, 44), 1f))
            addView(confirmBtn, LinearLayout.LayoutParams(0, UiTokens.dp(activity, 44), 1f).apply { marginStart = gap })
        }
        root.addView(buttons)

        dialog.setContentView(root)
        dialog.window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setGravity(Gravity.CENTER)
            val outer = UiTokens.dp(activity, 26)
            win.decorView.setPadding(outer, outer, outer, outer)
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    private fun createBottomSheet(activity: Activity): Dialog =
        Dialog(activity).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }

    private fun sheetContainer(
        activity: Activity,
        palette: UiTokens.Palette,
        title: String,
    ): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val pad = UiTokens.dp(activity, 20)
        setPadding(pad, pad, pad, pad)
        background = UiViewFactory.cardBackground(
            context = activity,
            color = palette.cardBg,
            strokeColor = palette.cardStroke,
            radiusDp = UiTokens.RadiusDp.POPUP_CARD,
        )
        addView(
            TextView(activity).apply {
                text = title
                textSize = UiTokens.TextSp.POPUP_TITLE
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(palette.textPrimary)
            },
        )
    }

    private fun showSheet(activity: Activity, dialog: Dialog, content: LinearLayout) {
        dialog.setContentView(content)
        dialog.window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.setGravity(Gravity.BOTTOM)
            val outer = UiTokens.dp(activity, 12)
            win.decorView.setPadding(outer, outer, outer, outer + UiTokens.dp(activity, 8))
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }
}
