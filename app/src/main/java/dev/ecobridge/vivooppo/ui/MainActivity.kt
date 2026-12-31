package dev.ecobridge.vivooppo.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.ecobridge.vivooppo.R
import dev.ecobridge.vivooppo.ipc.BridgeAction
import dev.ecobridge.vivooppo.ipc.BridgeSettings
import dev.ecobridge.vivooppo.protocol.NoiseMode
import dev.ecobridge.vivooppo.ui.format.UiFormatters
import dev.ecobridge.vivooppo.ui.main.AudioCodecSheet
import dev.ecobridge.vivooppo.ui.main.GlassNoiseSegmentView
import dev.ecobridge.vivooppo.ui.main.MainDialogs
import dev.ecobridge.vivooppo.ui.main.MainSections
import dev.ecobridge.vivooppo.ui.main.MainUiState
import dev.ecobridge.vivooppo.ui.main.MainViewController
import dev.ecobridge.vivooppo.ui.theme.UiTokens
import dev.ecobridge.vivooppo.ui.theme.UiViewFactory
import kotlin.math.PI

/**
 * Companion dashboard Activity redesigned around a centered concise header, interactive Enco X3
 * hero model, glassmorphic elastic 3-mode ANC pill switcher, automatic spatial/Hi-Res switching,
 * and consolidated secondary bottom sheets for codec/sample-rate/bit-depth and settings.
 */
class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var darkMode = false
    private lateinit var palette: UiTokens.Palette
    private lateinit var controller: MainViewController

    private lateinit var heroMediaView: SlotMediaView
    private lateinit var heroTurntable: AgslTurntableView
    private var turntableAnimator: ValueAnimator? = null
    private var useHeroTurntable = false

    private lateinit var statusBadge: TextView
    private lateinit var leftBatView: TextView
    private lateinit var caseBatView: TextView
    private lateinit var rightBatView: TextView
    private lateinit var noiseSegment: GlassNoiseSegmentView
    private lateinit var hiResToggleBtn: Button
    private val spatialButtons = LinkedHashMap<Int, Button>()
    private lateinit var codecSubtitleView: TextView
    private lateinit var popupMediaSubtitleView: TextView
    private lateinit var connectionPopupSwitch: Switch
    private lateinit var logView: TextView
    private lateinit var logToggleBtn: Button

    private var suppressPopupSwitchCallback = false
    private var logsExpanded = false
    private var lastRendered: MainUiState? = null
    private var heroBound = false

    private val refreshTick = object : Runnable {
        override fun run() {
            controller.refresh(forceMediaRescan = false)
            handler.postDelayed(this, UiTokens.MotionMs.MAIN_POLL)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        darkMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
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
        bindHeroModel()
    }

    override fun onResume() {
        super.onResume()
        ConnectionPopupController.setAppInForeground(true)
        controller.syncSettingsOnResume()
        if (!heroBound) bindHeroModel()
        startTurntableIfNeeded()
        lastRendered = null
        handler.removeCallbacks(refreshTick)
        controller.refresh(forceMediaRescan = true)
        handler.postDelayed(refreshTick, UiTokens.MotionMs.MAIN_POLL)
    }

    override fun onPause() {
        ConnectionPopupController.setAppInForeground(false)
        handler.removeCallbacks(refreshTick)
        stopTurntable()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshTick)
        stopTurntable()
        if (::heroMediaView.isInitialized) heroMediaView.release()
        if (::controller.isInitialized) controller.release()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        controller.handlePickerResult(requestCode, resultCode, data)
        heroBound = false
    }

    @Suppress("DEPRECATION")
    private fun configureSystemBars(isDark: Boolean) {
        window.statusBarColor = palette.windowBg
        window.navigationBarColor = palette.windowBg
        window.decorView.setBackgroundColor(palette.windowBg)
        window.insetsController?.let { ctl ->
            val lightFlag = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            ctl.setSystemBarsAppearance(if (isDark) 0 else lightFlag, lightFlag)
        }
    }

    private fun buildContent(): ScrollView {
        val hPad = UiTokens.dp(this, UiTokens.SpacingDp.PAGE_HORIZONTAL)
        val vPad = UiTokens.dp(this, UiTokens.SpacingDp.PAGE_VERTICAL)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.windowBg)
            setPadding(hPad, vPad, hPad, vPad + UiTokens.dp(this@MainActivity, 10))
        }

        // 1. Centered concise title bar.
        root.addView(MainSections.header(this, palette))

        // 2. Interactive Enco X3 hero model + compact battery strip.
        root.addView(buildHeroStage())
        root.addView(buildCompactBatteryStrip())

        // 3. Glassmorphic elongated pill ANC switcher with Q-elastic blue capsule.
        noiseSegment = GlassNoiseSegmentView(this, palette) { mode ->
            controller.sendControl(BridgeAction.SET_NOISE, mode.vivoWireValue)
        }
        root.addView(
            noiseSegment,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                UiTokens.dp(this, 56),
            ).apply {
                topMargin = UiTokens.dp(this@MainActivity, 14)
            },
        )

        // 4. Spatial Audio & Audio Quality card (includes codec/sample-rate secondary menu entry).
        root.addView(buildAudioCard())

        // 5. Consolidated Popup & Settings card (Low Latency intentionally hidden).
        root.addView(buildConsolidatedCard())

        // 6. Collapsible Logs card.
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

    private fun buildHeroStage(): FrameLayout {
        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                UiTokens.dp(this@MainActivity, 188),
            ).apply {
                topMargin = UiTokens.dp(this@MainActivity, 4)
            }
        }
        heroTurntable = AgslTurntableView(this, initialMode = AgslTurntableView.Mode.EARBUDS).apply {
            setDarkMode(darkMode)
            visibility = View.GONE
        }
        heroMediaView = SlotMediaView(this).apply {
            onModelError = {
                visibility = View.GONE
                heroTurntable.visibility = View.VISIBLE
                useHeroTurntable = true
                startTurntableIfNeeded()
            }
        }
        stage.addView(
            heroTurntable,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        stage.addView(
            heroMediaView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        return stage
    }

    private fun buildCompactBatteryStrip(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        layoutParams = MainSections.matchWidth(this@MainActivity, topDp = 4)
        val hp = UiTokens.dp(this@MainActivity, 12)
        val vp = UiTokens.dp(this@MainActivity, 8)
        setPadding(hp, vp, hp, vp)
        background = UiViewFactory.cardBackground(
            context = this@MainActivity,
            color = palette.cardBg,
            strokeColor = palette.cardStroke,
            radiusDp = UiTokens.RadiusDp.PILL,
        )

        statusBadge = MainSections.badge(this@MainActivity, palette)
        addView(statusBadge)

        val sep = UiTokens.dp(this@MainActivity, 10)
        leftBatView = compactBatteryChip("L", sep)
        caseBatView = compactBatteryChip("仓", sep)
        rightBatView = compactBatteryChip("R", sep)
    }

    private fun LinearLayout.compactBatteryChip(prefix: String, marginStartPx: Int): TextView {
        val label = TextView(this@MainActivity).apply {
            text = "$prefix —"
            textSize = UiTokens.TextSp.CAPTION
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textSecondary)
        }
        addView(
            label,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = marginStartPx },
        )
        return label
    }

    private fun buildAudioCard(): LinearLayout = MainSections.card(this, palette, topMarginDp = 14).apply {
        addView(MainSections.sectionTitle(this@MainActivity, palette, "空间音频与音质"))

        val spatialRow = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = MainSections.matchWidth(this@MainActivity, topDp = 10)
            val gap = UiTokens.dp(this@MainActivity, 6)
            listOf(0 to "空间：关", 1 to "固定", 2 to "头动").forEachIndexed { idx, (mode, label) ->
                val btn = UiViewFactory.createPillButton(
                    context = this@MainActivity,
                    label = label,
                    bgColor = palette.buttonSecondaryBg,
                    rippleColor = palette.buttonSecondaryRipple,
                    textColor = palette.buttonSecondaryText,
                    radiusDp = UiTokens.RadiusDp.BADGE,
                    textSp = UiTokens.TextSp.BUTTON,
                    bold = true,
                    onClick = { controller.sendControl(BridgeAction.SET_SPATIAL, mode) },
                )
                spatialButtons[mode] = btn
                addView(
                    btn,
                    LinearLayout.LayoutParams(0, UiTokens.dp(this@MainActivity, UiTokens.SpacingDp.CHIP_HEIGHT), 1f).apply {
                        if (idx > 0) marginStart = gap
                    },
                )
            }
        }
        addView(spatialRow)
        addView(MainSections.caption(this@MainActivity, palette, getString(R.string.main_experimental_hint), topDp = 6))
        addView(MainSections.divider(this@MainActivity, palette, verticalDp = 10))

        // Dedicated Hi-Res manual switch row: left "Hi-Res" label, right translucent glass button.
        val hiResRow = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(this@MainActivity).apply {
                    text = "Hi-Res"
                    textSize = UiTokens.TextSp.BODY + 0.5f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(palette.textPrimary)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            hiResToggleBtn = UiViewFactory.createPillButton(
                context = this@MainActivity,
                label = "未读取",
                bgColor = palette.buttonSecondaryBg,
                rippleColor = palette.buttonSecondaryRipple,
                textColor = palette.buttonSecondaryText,
                radiusDp = UiTokens.RadiusDp.BADGE,
                textSp = UiTokens.TextSp.CAPTION,
                bold = true,
                horizontalPaddingDp = 18,
                onClick = {
                    val currentlyOn = lastRendered?.bridgeState?.hiResEnabled == true
                    val targetEnable = !currentlyOn
                    MainDialogs.showHiResConfirmDialog(
                        activity = this@MainActivity,
                        palette = palette,
                        enable = targetEnable,
                    ) {
                        controller.sendControl(BridgeAction.SET_HI_RES, if (targetEnable) 1 else 0)
                    }
                },
            )
            addView(
                hiResToggleBtn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, UiTokens.dp(this@MainActivity, 36)),
            )
        }
        addView(hiResRow)
        addView(MainSections.divider(this@MainActivity, palette, verticalDp = 10))

        codecSubtitleView = TextView(this@MainActivity).apply {
            text = "点击读取并调节编解码器 / 采样率 / 位深"
            textSize = UiTokens.TextSp.CAPTION
            setTextColor(palette.textSecondary)
        }
        addView(
            MainSections.navRow(
                context = this@MainActivity,
                palette = palette,
                title = "音频编码与采样率",
                subtitleView = codecSubtitleView,
            ) {
                val state = lastRendered?.bridgeState
                AudioCodecSheet.show(
                    activity = this@MainActivity,
                    palette = palette,
                    snapshot = state?.a2dpCodec,
                    spatialMode = state?.spatialAudioMode ?: 0,
                    onApply = controller::sendCodecConfig,
                    onReconnectA2dp = { controller.sendControl(BridgeAction.A2DP_RECONNECT, 0) },
                )
            },
        )
    }

    private fun buildConsolidatedCard(): LinearLayout = MainSections.card(this, palette, topMarginDp = 12).apply {
        addView(MainSections.sectionTitle(this@MainActivity, palette, "连接与设置"))

        val popupRow = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = MainSections.matchWidth(this@MainActivity, topDp = 8)
            connectionPopupSwitch = MainSections.popupSwitch(this@MainActivity, palette).apply {
                setOnCheckedChangeListener { _, isChecked ->
                    if (suppressPopupSwitchCallback) return@setOnCheckedChangeListener
                    updatePopupSwitchUi(isChecked)
                    controller.toggleConnectionPopup(isChecked) { revert -> updatePopupSwitchUi(revert) }
                }
            }
            addView(
                connectionPopupSwitch,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = UiTokens.dp(this@MainActivity, 12)
                },
            )
            addView(
                UiViewFactory.createPillButton(
                    context = this@MainActivity,
                    label = getString(R.string.main_action_preview),
                    bgColor = palette.accentSoftBg,
                    rippleColor = palette.buttonSecondaryRipple,
                    textColor = palette.accent,
                    radiusDp = UiTokens.RadiusDp.PILL,
                    textSp = UiTokens.TextSp.CAPTION,
                    bold = true,
                    horizontalPaddingDp = 14,
                    onClick = controller::previewPopup,
                ),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, UiTokens.dp(this@MainActivity, 34)),
            )
        }
        addView(popupRow)

        popupMediaSubtitleView = TextView(this@MainActivity).apply {
            text = "方案切换 · 导入素材 · 弹窗权限"
            textSize = UiTokens.TextSp.CAPTION
            setTextColor(palette.textSecondary)
        }
        addView(
            MainSections.navRow(
                context = this@MainActivity,
                palette = palette,
                title = getString(R.string.main_section_popup),
                subtitleView = popupMediaSubtitleView,
            ) {
                lastRendered?.let { state ->
                    MainDialogs.showPopupMediaDialog(this@MainActivity, palette, state, controller)
                }
            },
            MainSections.matchWidth(this@MainActivity, topDp = 8),
        )

        val settingsSub = TextView(this@MainActivity).apply {
            text = "目标 MAC · 匹配规则 · 详细日志 · 开关"
            textSize = UiTokens.TextSp.CAPTION
            setTextColor(palette.textSecondary)
        }
        addView(
            MainSections.navRow(
                context = this@MainActivity,
                palette = palette,
                title = getString(R.string.main_section_settings),
                subtitleView = settingsSub,
            ) {
                MainDialogs.showBridgeSettingsDialog(
                    activity = this@MainActivity,
                    palette = palette,
                    current = controller.loadedSettings,
                    connectionPopupEnabled = connectionPopupSwitch.isChecked,
                    controller = controller,
                )
            },
            MainSections.matchWidth(this@MainActivity, topDp = 8),
        )

        addView(
            MainSections.actionRow(
                this@MainActivity, palette, topDp = 10,
                specs = arrayOf(
                    Triple("刷新状态", false) { controller.sendControl(BridgeAction.REFRESH, 0) },
                    Triple(getString(R.string.main_action_reclaim), false) { controller.sendControl(BridgeAction.RECONNECT, 0) },
                ),
            ),
        )
    }

    private fun buildLogsCard(): LinearLayout = MainSections.card(this, palette, topMarginDp = 12).apply {
        val row = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                MainSections.sectionTitle(this@MainActivity, palette, getString(R.string.main_section_logs)),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            val gap = UiTokens.dp(this@MainActivity, 6)
            logToggleBtn = UiViewFactory.createPillButton(
                context = this@MainActivity,
                label = "展开",
                bgColor = palette.buttonSecondaryBg,
                rippleColor = palette.buttonSecondaryRipple,
                textColor = palette.textSecondary,
                radiusDp = UiTokens.RadiusDp.BADGE,
                textSp = UiTokens.TextSp.CAPTION,
                bold = false,
                horizontalPaddingDp = 12,
                onClick = {
                    logsExpanded = !logsExpanded
                    logView.visibility = if (logsExpanded) View.VISIBLE else View.GONE
                    logToggleBtn.text = if (logsExpanded) "收起" else "展开"
                },
            )
            addView(logToggleBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, UiTokens.dp(this@MainActivity, 32)))
            addView(
                UiViewFactory.createPillButton(
                    context = this@MainActivity,
                    label = getString(R.string.main_action_clear_logs),
                    bgColor = palette.buttonSecondaryBg,
                    rippleColor = palette.buttonSecondaryRipple,
                    textColor = palette.textSecondary,
                    radiusDp = UiTokens.RadiusDp.BADGE,
                    textSp = UiTokens.TextSp.CAPTION,
                    bold = false,
                    horizontalPaddingDp = 12,
                    onClick = controller::clearLogs,
                ),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, UiTokens.dp(this@MainActivity, 32)).apply {
                    marginStart = gap
                },
            )
        }
        addView(row)
        logView = MainSections.logConsole(this@MainActivity, palette).apply {
            visibility = View.GONE
        }
        addView(logView)
    }

    private fun bindHeroModel() {
        heroBound = true
        val hero = PopupHeroMediaStore.loadMainHero(this)
        if (hero != null) {
            heroTurntable.visibility = View.GONE
            heroMediaView.visibility = View.VISIBLE
            heroMediaView.bind(hero)
            useHeroTurntable = false
            stopTurntable()
        } else {
            heroMediaView.visibility = View.GONE
            heroTurntable.visibility = View.VISIBLE
            useHeroTurntable = true
            startTurntableIfNeeded()
        }
    }

    private fun startTurntableIfNeeded() {
        if (!useHeroTurntable) return
        if (turntableAnimator == null) {
            turntableAnimator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
                duration = UiTokens.MotionMs.TURNTABLE_PERIOD
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    heroTurntable.setRotationAngle(anim.animatedValue as Float)
                }
            }
        }
        if (turntableAnimator?.isRunning != true) turntableAnimator?.start()
    }

    private fun stopTurntable() {
        turntableAnimator?.cancel()
        turntableAnimator = null
    }

    private fun populateSettings(settings: BridgeSettings) {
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

            leftBatView.text = "L ${UiFormatters.formatBatteryPercent(state?.leftBattery ?: -1)}"
            caseBatView.text = "仓 ${UiFormatters.formatBatteryPercent(state?.caseBattery ?: -1)}"
            rightBatView.text = "R ${UiFormatters.formatBatteryPercent(state?.rightBattery ?: -1)}"

            noiseSegment.setSelectedMode(state?.noiseMode, animate = prev != null)

            val spatial = state?.spatialAudioMode ?: 0
            spatialButtons.forEach { (mode, btn) ->
                MainSections.styleSegmentPill(this, palette, btn, selected = mode == spatial)
            }

            val hiRes = state?.hiResEnabled
            hiResToggleBtn.text = when (hiRes) {
                true -> "已开启"
                false -> "已关闭"
                null -> "未读取"
            }
            MainSections.styleSegmentPill(this, palette, hiResToggleBtn, selected = hiRes == true)

            codecSubtitleView.text = state?.a2dpCodec?.summaryShort()?.let { "当前：$it（点此调节）" }
                ?: "尚未读到编码（连接后点此调节）"
        }

        if (prev?.heroSummary != next.heroSummary || prev?.importing != next.importing) {
            popupMediaSubtitleView.text = if (next.importing) {
                "正在导入与校验素材..."
            } else {
                next.heroSummary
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
