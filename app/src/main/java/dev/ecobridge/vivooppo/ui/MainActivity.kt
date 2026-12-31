package dev.ecobridge.vivooppo.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.ecobridge.vivooppo.R
import dev.ecobridge.vivooppo.ipc.BridgeAction
import dev.ecobridge.vivooppo.ipc.BridgeSettings
import dev.ecobridge.vivooppo.protocol.NoiseMode
import dev.ecobridge.vivooppo.ui.format.UiFormatters
import dev.ecobridge.vivooppo.ui.main.MainSections
import dev.ecobridge.vivooppo.ui.main.MainUiState
import dev.ecobridge.vivooppo.ui.main.MainViewController
import dev.ecobridge.vivooppo.ui.media.PopupPresetStore
import dev.ecobridge.vivooppo.ui.theme.UiTokens
import dev.ecobridge.vivooppo.ui.theme.UiViewFactory

/**
 * Companion dashboard Activity delegating business logic to [MainViewController], layout cards to
 * [MainSections], and tokens/formatters to [UiTokens] / [UiFormatters].
 * Keeps the public class name `dev.ecobridge.vivooppo.ui.MainActivity` unchanged.
 */
class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var palette: UiTokens.Palette
    private lateinit var controller: MainViewController

    private lateinit var statusBadge: TextView
    private lateinit var statusMetaView: TextView
    private lateinit var leftBatView: TextView
    private lateinit var caseBatView: TextView
    private lateinit var rightBatView: TextView
    private lateinit var connectionPopupSwitch: Switch
    private lateinit var popupHeroStatus: TextView
    private lateinit var popupPermStatus: TextView
    private lateinit var macInput: EditText
    private lateinit var matchByName: CheckBox
    private lateinit var verbose: CheckBox
    private lateinit var enabled: CheckBox
    private lateinit var logView: TextView
    private val presetButtons = LinkedHashMap<PopupPresetStore.Preset, Button>()

    private var suppressPopupSwitchCallback = false
    private var lastRendered: MainUiState? = null

    private val refreshTick = object : Runnable {
        override fun run() {
            controller.refresh(forceMediaRescan = false)
            handler.postDelayed(this, UiTokens.MotionMs.MAIN_POLL)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val darkMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        palette = UiTokens.palette(darkMode)
        configureSystemBars(darkMode)

        controller = MainViewController(
            activity = this,
            onStateChanged = ::renderState,
            onSettingsLoaded = ::populateSettings,
        )
        setContentView(buildContent())
        populateSettings(controller.loadedSettings)
    }

    override fun onResume() {
        super.onResume()
        ConnectionPopupController.setAppInForeground(true)
        controller.syncSettingsOnResume()
        lastRendered = null
        handler.removeCallbacks(refreshTick)
        controller.refresh(forceMediaRescan = true)
        handler.postDelayed(refreshTick, UiTokens.MotionMs.MAIN_POLL)
    }

    override fun onPause() {
        ConnectionPopupController.setAppInForeground(false)
        handler.removeCallbacks(refreshTick)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshTick)
        if (::controller.isInitialized) controller.release()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        controller.handlePickerResult(requestCode, resultCode, data)
    }

    @Suppress("DEPRECATION")
    private fun configureSystemBars(darkMode: Boolean) {
        window.statusBarColor = palette.windowBg
        window.navigationBarColor = palette.windowBg
        window.decorView.setBackgroundColor(palette.windowBg)
        window.insetsController?.let { ctl ->
            val lightFlag = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            ctl.setSystemBarsAppearance(if (darkMode) 0 else lightFlag, lightFlag)
        }
    }

    private fun buildContent(): ScrollView {
        val hPad = UiTokens.dp(this, UiTokens.SpacingDp.PAGE_HORIZONTAL)
        val vPad = UiTokens.dp(this, UiTokens.SpacingDp.PAGE_VERTICAL)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.windowBg)
            setPadding(hPad, vPad, hPad, vPad)
        }

        root.addView(MainSections.header(this, palette))
        root.addView(buildStatusCard())
        root.addView(buildControlsCard())
        root.addView(buildPopupHeroCard())
        root.addView(buildSettingsCard())
        root.addView(buildLogsCard())

        return ScrollView(this).apply {
            setBackgroundColor(palette.windowBg)
            isFillViewport = true
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            addView(root)
        }
    }

    private fun buildStatusCard(): LinearLayout = MainSections.card(this, palette).apply {
        val topRow = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                MainSections.sectionTitle(this@MainActivity, palette, getString(R.string.main_section_status)),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            statusBadge = MainSections.badge(this@MainActivity, palette)
            addView(statusBadge)
        }
        addView(topRow)

        val gap = UiTokens.dp(this@MainActivity, 8)
        val (leftCol, leftTxt) = MainSections.batteryColumn(this@MainActivity, palette, "左耳")
        val (caseCol, caseTxt) = MainSections.batteryColumn(this@MainActivity, palette, getString(R.string.main_slot_case))
        val (rightCol, rightTxt) = MainSections.batteryColumn(this@MainActivity, palette, "右耳")
        leftBatView = leftTxt
        caseBatView = caseTxt
        rightBatView = rightTxt
        addView(
            LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = MainSections.matchWidth(this@MainActivity, topDp = 12)
                addView(leftCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(caseCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gap })
                addView(rightCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = gap })
            },
        )

        statusMetaView = TextView(this@MainActivity).apply {
            textSize = UiTokens.TextSp.CAPTION
            setTextColor(palette.textSecondary)
            setLineSpacing(UiTokens.dpFloat(this@MainActivity, 3f), 1f)
            setTextIsSelectable(true)
        }
        addView(statusMetaView, MainSections.matchWidth(this@MainActivity, topDp = 10))
        addView(MainSections.divider(this@MainActivity, palette, verticalDp = 12))

        connectionPopupSwitch = MainSections.popupSwitch(this@MainActivity, palette).apply {
            setOnCheckedChangeListener { _, isChecked ->
                if (suppressPopupSwitchCallback) return@setOnCheckedChangeListener
                updatePopupSwitchUi(isChecked)
                controller.toggleConnectionPopup(isChecked) { revert -> updatePopupSwitchUi(revert) }
            }
        }
        addView(connectionPopupSwitch)
    }

    private fun buildControlsCard(): LinearLayout = MainSections.card(this, palette).apply {
        addView(MainSections.sectionTitle(this@MainActivity, palette, getString(R.string.main_section_controls)))
        addView(MainSections.actionRow(
            this@MainActivity, palette, topDp = 10,
            specs = arrayOf(
                Triple("降噪", false) { controller.sendControl(BridgeAction.SET_NOISE, NoiseMode.ANC.vivoWireValue) },
                Triple("关闭", false) { controller.sendControl(BridgeAction.SET_NOISE, NoiseMode.OFF.vivoWireValue) },
                Triple("通透", false) { controller.sendControl(BridgeAction.SET_NOISE, NoiseMode.TRANSPARENCY.vivoWireValue) },
            ),
        ))
        addView(MainSections.actionRow(
            this@MainActivity, palette, topDp = 8,
            specs = arrayOf(
                Triple("空间：关", false) { controller.sendControl(BridgeAction.SET_SPATIAL, 0) },
                Triple("固定", false) { controller.sendControl(BridgeAction.SET_SPATIAL, 1) },
                Triple("头动", false) { controller.sendControl(BridgeAction.SET_SPATIAL, 2) },
            ),
        ))
        addView(MainSections.caption(this@MainActivity, palette, getString(R.string.main_experimental_hint)))
        addView(MainSections.actionRow(
            this@MainActivity, palette, topDp = 8,
            specs = arrayOf(
                Triple("低延迟：开", false) { controller.sendControl(BridgeAction.SET_GAME, 1) },
                Triple("低延迟：关", false) { controller.sendControl(BridgeAction.SET_GAME, 0) },
                Triple("重新查询", false) { controller.sendControl(BridgeAction.REFRESH, 0) },
            ),
        ))
        addView(MainSections.fullButton(
            context = this@MainActivity,
            palette = palette,
            label = getString(R.string.main_action_reclaim),
            primary = false,
            topDp = 10,
        ) { controller.sendControl(BridgeAction.RECONNECT, 0) })
    }

    private fun buildPopupHeroCard(): LinearLayout = MainSections.card(this, palette).apply {
        addView(MainSections.sectionTitle(this@MainActivity, palette, getString(R.string.main_section_popup)))
        popupHeroStatus = MainSections.caption(this@MainActivity, palette, "", topDp = 6).apply {
            setTextColor(palette.textSecondary)
        }
        addView(popupHeroStatus)
        popupPermStatus = MainSections.caption(this@MainActivity, palette, "", topDp = 2)
        addView(popupPermStatus)

        addView(MainSections.buildPresetRow(this@MainActivity, palette, presetButtons, controller::switchPreset))
        addView(MainSections.actionRow(
            this@MainActivity, palette, topDp = 10,
            specs = arrayOf(
                Triple(getString(R.string.main_action_preview), true) { controller.previewPopup() },
                Triple(getString(R.string.main_action_import_earbuds), false) { controller.openHeroMediaPicker(PopupHeroMediaStore.Slot.EARBUDS) },
                Triple(getString(R.string.main_action_import_case), false) { controller.openHeroMediaPicker(PopupHeroMediaStore.Slot.CASE) },
            ),
        ))
        addView(MainSections.actionRow(
            this@MainActivity, palette, topDp = 8,
            specs = arrayOf(
                Triple(getString(R.string.main_action_import_full), false) { controller.openHeroMediaPicker(PopupHeroMediaStore.Slot.FULL) },
                Triple(getString(R.string.main_action_import_config), false) { controller.openConfigSlotChooser() },
                Triple(getString(R.string.main_action_reset_media), false) { controller.clearHeroMedia() },
            ),
        ))
        addView(MainSections.actionRow(
            this@MainActivity, palette, topDp = 8,
            specs = arrayOf(
                Triple(getString(R.string.main_action_overlay_perm), false) { controller.openOverlayPermission() },
                Triple(getString(R.string.main_action_notify_perm), false) { controller.requestNotificationPermission() },
            ),
        ))
        addView(MainSections.caption(this@MainActivity, palette, getString(R.string.main_media_hint), topDp = 10))
    }

    private fun buildSettingsCard(): LinearLayout = MainSections.card(this, palette).apply {
        addView(MainSections.sectionTitle(this@MainActivity, palette, getString(R.string.main_section_settings)))
        addView(MainSections.caption(this@MainActivity, palette, getString(R.string.main_mac_label), topDp = 8))
        macInput = MainSections.macInput(this@MainActivity, palette)
        addView(macInput)
        matchByName = MainSections.styledCheckBox(this@MainActivity, palette, R.string.main_opt_match_name)
        verbose = MainSections.styledCheckBox(this@MainActivity, palette, R.string.main_opt_verbose)
        enabled = MainSections.styledCheckBox(this@MainActivity, palette, R.string.main_opt_enabled)
        addView(matchByName)
        addView(verbose)
        addView(enabled)
        addView(MainSections.fullButton(
            context = this@MainActivity,
            palette = palette,
            label = getString(R.string.main_action_save),
            primary = true,
            topDp = 12,
        ) {
            controller.saveSettings(
                rawMac = macInput.text.toString(),
                matchByName = matchByName.isChecked,
                verboseLogging = verbose.isChecked,
                enabled = enabled.isChecked,
                connectionPopupEnabled = connectionPopupSwitch.isChecked,
            )
        })
        addView(MainSections.caption(this@MainActivity, palette, getString(R.string.main_scope_hint), topDp = 10))
    }

    private fun buildLogsCard(): LinearLayout = MainSections.card(this, palette).apply {
        val row = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                MainSections.sectionTitle(this@MainActivity, palette, getString(R.string.main_section_logs)),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            val clearBtn = UiViewFactory.createPillButton(
                context = this@MainActivity,
                label = getString(R.string.main_action_clear_logs),
                bgColor = palette.buttonSecondaryBg,
                rippleColor = palette.buttonSecondaryRipple,
                textColor = palette.textSecondary,
                radiusDp = UiTokens.RadiusDp.SM,
                textSp = UiTokens.TextSp.CAPTION,
                bold = false,
                horizontalPaddingDp = 12,
                onClick = controller::clearLogs,
            )
            addView(clearBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, UiTokens.dp(this@MainActivity, 32)))
        }
        addView(row)
        logView = MainSections.logConsole(this@MainActivity, palette)
        addView(logView)
    }

    private fun populateSettings(settings: BridgeSettings) {
        if (macInput.text.toString() != settings.targetMac && !macInput.hasFocus()) {
            macInput.setText(settings.targetMac)
        }
        matchByName.isChecked = settings.matchByName
        verbose.isChecked = settings.verboseLogging
        enabled.isChecked = settings.enabled
        updatePopupSwitchUi(settings.connectionPopupEnabled)
    }

    private fun updatePopupSwitchUi(popupEnabled: Boolean) {
        suppressPopupSwitchCallback = true
        connectionPopupSwitch.isChecked = popupEnabled
        connectionPopupSwitch.text = getString(
            if (popupEnabled) R.string.main_popup_toggle_on else R.string.main_popup_toggle_off,
        )
        suppressPopupSwitchCallback = false
    }

    private fun renderState(next: MainUiState) {
        val prev = lastRendered
        if (prev == next) return
        lastRendered = next

        if (prev?.bridgeState != next.bridgeState) {
            val state = next.bridgeState
            val connected = next.isConnected
            statusBadge.text = getString(
                if (connected) R.string.main_badge_connected else R.string.main_badge_disconnected,
            )
            MainSections.updateBadgeStyle(this, statusBadge, palette, positive = connected)
            if (state == null) {
                leftBatView.text = UiFormatters.UNKNOWN_BATTERY
                caseBatView.text = UiFormatters.UNKNOWN_BATTERY
                rightBatView.text = UiFormatters.UNKNOWN_BATTERY
                statusMetaView.text = getString(R.string.main_status_empty)
            } else {
                leftBatView.text = UiFormatters.formatBatteryPercent(state.leftBattery)
                caseBatView.text = UiFormatters.formatBatteryPercent(state.caseBattery)
                rightBatView.text = UiFormatters.formatBatteryPercent(state.rightBattery)
                statusMetaView.text = buildString {
                    appendLine("${state.name.ifBlank { "OPPO Enco X3" }}  ·  ${state.mac}  ·  ${state.transport}")
                    append(
                        "降噪：${UiFormatters.formatNoiseMode(state.noiseMode)}" +
                            "  ·  空间：${state.spatialAudioMode}" +
                            "  ·  低延迟：${UiFormatters.formatGameMode(state.gameModeEnabled)}" +
                            "  ·  充电位 ${UiFormatters.formatChargingFlags(state.chargingFlags)}" +
                            "  ·  ${UiFormatters.formatClockTime(state.updatedAt)}",
                    )
                }
            }
        }

        if (prev?.overlayGranted != next.overlayGranted || prev?.notificationGranted != next.notificationGranted) {
            val on = getString(R.string.main_perm_on)
            val off = getString(R.string.main_perm_off)
            popupPermStatus.text = "弹窗权限：悬浮窗 ${if (next.overlayGranted) on else off} · 通知降级 ${if (next.notificationGranted) on else off}"
        }

        if (prev?.heroSummary != next.heroSummary || prev?.importing != next.importing) {
            popupHeroStatus.text = if (next.importing) {
                "正在导入与校验本地素材..."
            } else {
                "弹窗主视觉：${next.heroSummary}"
            }
        }

        if (prev?.activePreset != next.activePreset || prev?.presetAvailability != next.presetAvailability) {
            presetButtons.forEach { (preset, button) ->
                MainSections.stylePresetButton(
                    context = this,
                    palette = palette,
                    button = button,
                    preset = preset,
                    selected = preset == next.activePreset,
                    hasMedia = next.presetAvailability[preset] == true,
                )
            }
        }

        if (prev?.logs != next.logs) {
            logView.text = UiFormatters.formatCompactLogLines(
                entries = next.logs,
                emptyText = getString(R.string.main_logs_empty),
            )
        }
    }
}
