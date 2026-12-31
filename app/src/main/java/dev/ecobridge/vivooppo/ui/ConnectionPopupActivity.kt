package dev.ecobridge.vivooppo.ui

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.ecobridge.vivooppo.R
import dev.ecobridge.vivooppo.ipc.BridgeClient
import dev.ecobridge.vivooppo.ipc.BridgeState
import dev.ecobridge.vivooppo.ui.popup.HorizontalBatteryView
import dev.ecobridge.vivooppo.ui.popup.PopupHeroBinder
import dev.ecobridge.vivooppo.ui.theme.UiTokens
import dev.ecobridge.vivooppo.ui.theme.UiViewFactory
import kotlin.math.PI
import kotlin.math.min

/**
 * Translucent bottom-sheet connection popup backed by [UiTokens], [PopupHeroBinder], and
 * [HorizontalBatteryView]. Keeps the public Activity name and Intent extras contract unchanged.
 */
class ConnectionPopupActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var darkMode = false
    private lateinit var palette: UiTokens.Palette
    private var isPreview = false
    private var targetMac = ""
    private var dismissing = false
    private var launchToken = 0L
    private var turntableAnimator: ValueAnimator? = null
    private var budsFloatAnimator: ObjectAnimator? = null
    private var useEarbudsTurntable = false
    private var useCaseTurntable = false
    private var animateEarbudsFloat = false
    private var lastBudsOnly: Boolean? = null

    private lateinit var scrimView: View
    private lateinit var cardView: LinearLayout
    private lateinit var fullMediaView: SlotMediaView
    private lateinit var rightSlotHolder: FrameLayout
    private lateinit var earbudsMediaView: SlotMediaView
    private lateinit var caseMediaView: SlotMediaView
    private lateinit var earbudsTurntable: AgslTurntableView
    private lateinit var caseTurntable: AgslTurntableView
    private lateinit var heroBinder: PopupHeroBinder
    private lateinit var caseBatteryGroup: FrameLayout
    private lateinit var leftBattery: HorizontalBatteryView
    private lateinit var rightBattery: HorizontalBatteryView
    private lateinit var caseBattery: HorizontalBatteryView
    private lateinit var titleView: TextView

    private val autoDismissRunnable = Runnable { dismissWithAnimation() }
    private val livePollRunnable = object : Runnable {
        override fun run() {
            if (isPreview || dismissing) return
            val fresh = BridgeClient.getState(this@ConnectionPopupActivity)
            if (fresh != null && fresh.mac.equals(targetMac, ignoreCase = true)) {
                if (!fresh.connected) {
                    dismissWithAnimation()
                    return
                }
                bindState(fresh)
            }
            main.postDelayed(this, UiTokens.MotionMs.POPUP_LIVE_POLL)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        darkMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        palette = UiTokens.palette(darkMode)
        configureTranslucentWindow()

        buildViews()
        val initial = applyIntentState(intent)
        if (initial == null) {
            finishWithoutAnimation()
            return
        }
        ConnectionPopupController.onPopupActivityVisible(launchToken)
        val budsOnly = ConnectionPopupPolicy.shouldShowEarbudsOnly(initial)
        lastBudsOnly = budsOnly
        applyHeroBindResult(heroBinder.bind(darkMode, budsOnly))
        bindState(initial)
        playEntrance()
        startAnimationsIfNeeded()
        scheduleAutoDismiss()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dismissing = false
        main.removeCallbacks(autoDismissRunnable)
        main.removeCallbacks(livePollRunnable)
        val initial = applyIntentState(intent)
        if (initial == null) {
            finishWithoutAnimation()
            return
        }
        ConnectionPopupController.onPopupActivityVisible(launchToken)
        val budsOnly = ConnectionPopupPolicy.shouldShowEarbudsOnly(initial)
        lastBudsOnly = budsOnly
        applyHeroBindResult(heroBinder.bind(darkMode, budsOnly))
        bindState(initial)
        playEntrance()
        startAnimationsIfNeeded()
        scheduleAutoDismiss()
        if (!isPreview) main.postDelayed(livePollRunnable, UiTokens.MotionMs.POPUP_LIVE_POLL)
    }

    override fun onResume() {
        super.onResume()
        ConnectionPopupController.onPopupActivityVisible(launchToken)
        startAnimationsIfNeeded()
        if (!isPreview && !dismissing) {
            main.removeCallbacks(livePollRunnable)
            main.postDelayed(livePollRunnable, UiTokens.MotionMs.POPUP_LIVE_POLL)
        }
    }

    override fun onPause() {
        main.removeCallbacks(livePollRunnable)
        pauseAnimations()
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacks(autoDismissRunnable)
        main.removeCallbacks(livePollRunnable)
        cancelCardAnimations()
        stopTurntable()
        stopBudsFloat()
        if (::fullMediaView.isInitialized) fullMediaView.release()
        if (::earbudsMediaView.isInitialized) earbudsMediaView.release()
        if (::caseMediaView.isInitialized) caseMediaView.release()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            main.removeCallbacks(autoDismissRunnable)
        }
        return super.dispatchTouchEvent(ev)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        dismissWithAnimation()
    }

    @Suppress("DEPRECATION")
    private fun configureTranslucentWindow() {
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.setDecorFitsSystemWindows(false)
        window.attributes = window.attributes.apply {
            width = WindowManager.LayoutParams.MATCH_PARENT
            height = WindowManager.LayoutParams.MATCH_PARENT
            gravity = Gravity.CENTER
            dimAmount = 0f
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun applyIntentState(src: Intent): BridgeState? {
        launchToken = src.getLongExtra(EXTRA_TOKEN, 0L)
        isPreview = src.getBooleanExtra(EXTRA_PREVIEW, false)
        targetMac = src.getStringExtra(EXTRA_MAC).orEmpty()
        val live = BridgeClient.getState(this)
        if (isPreview) {
            return if (live != null && live.connected && live.mac.isNotBlank()) {
                targetMac = live.mac
                live
            } else {
                previewState()
            }
        }
        val state = live?.takeIf { it.connected } ?: return null
        if (targetMac.isNotEmpty() && !state.mac.equals(targetMac, ignoreCase = true)) {
            return null
        }
        targetMac = state.mac
        return state
    }

    private fun buildViews() {
        val outer = dp(UiTokens.SpacingDp.POPUP_OUTER_MARGIN)
        val topPad = dp(UiTokens.SpacingDp.POPUP_TOP_PADDING)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        scrimView = View(this).apply {
            setBackgroundColor(palette.scrim)
            alpha = 0f
            setOnClickListener { dismissWithAnimation() }
        }
        root.addView(scrimView, matchParent())

        val sheetHolder = FrameLayout(this).apply {
            setPadding(outer, topPad, outer, outer)
            clipToPadding = false
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(outer + bars.left, topPad + bars.top, outer + bars.right, outer + bars.bottom)
                insets
            }
        }
        root.addView(sheetHolder, matchParent())

        cardView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(
                dp(UiTokens.SpacingDp.CARD_PADDING),
                dp(UiTokens.SpacingDp.POPUP_CARD_TOP_PADDING),
                dp(UiTokens.SpacingDp.CARD_PADDING),
                dp(UiTokens.SpacingDp.CARD_PADDING),
            )
            isClickable = true
            background = UiViewFactory.cardBackground(
                context = this@ConnectionPopupActivity,
                color = palette.cardBg,
                strokeColor = palette.cardStroke,
                radiusDp = UiTokens.RadiusDp.POPUP_CARD,
            )
            elevation = UiTokens.dpFloat(this@ConnectionPopupActivity, UiTokens.ElevationDp.POPUP_CARD)
        }

        val heroStage = FrameLayout(this)
        fullMediaView = SlotMediaView(this).apply {
            visibility = View.GONE
            onModelError = {
                applyHeroBindResult(heroBinder.fallbackFromFullModel())
                startAnimationsIfNeeded()
            }
        }
        heroStage.addView(fullMediaView, matchParent())

        val dualRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val leftSlotHolder = FrameLayout(this)
        earbudsTurntable = AgslTurntableView(this, initialMode = AgslTurntableView.Mode.EARBUDS).apply {
            setDarkMode(darkMode)
        }
        earbudsMediaView = SlotMediaView(this).apply {
            visibility = View.GONE
            onModelError = {
                heroBinder.fallbackEarbudsToTurntable()
                useEarbudsTurntable = true
                startAnimationsIfNeeded()
            }
        }
        leftSlotHolder.addView(earbudsTurntable, matchParent())
        leftSlotHolder.addView(earbudsMediaView, matchParent())

        val rightSlotHolder = FrameLayout(this).also { this.rightSlotHolder = it }
        caseTurntable = AgslTurntableView(this, initialMode = AgslTurntableView.Mode.CASE).apply {
            setDarkMode(darkMode)
        }
        caseMediaView = SlotMediaView(this).apply {
            visibility = View.GONE
            onModelError = {
                heroBinder.fallbackCaseToTurntable()
                useCaseTurntable = true
                startAnimationsIfNeeded()
            }
        }
        rightSlotHolder.addView(caseTurntable, matchParent())
        rightSlotHolder.addView(caseMediaView, matchParent())

        dualRow.addView(leftSlotHolder, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        dualRow.addView(rightSlotHolder, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        heroStage.addView(dualRow, matchParent())

        heroBinder = PopupHeroBinder(
            context = this,
            fullMediaView = fullMediaView,
            dualRow = dualRow,
            rightSlotHolder = rightSlotHolder,
            earbudsMediaView = earbudsMediaView,
            caseMediaView = caseMediaView,
            earbudsTurntable = earbudsTurntable,
            caseTurntable = caseTurntable,
        )

        cardView.addView(
            heroStage,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(UiTokens.SpacingDp.POPUP_HERO_HEIGHT),
            ),
        )
        cardView.addView(buildBatteryRow(), matchWidth(UiTokens.SpacingDp.SM))

        titleView = TextView(this).apply {
            textSize = UiTokens.TextSp.POPUP_TITLE
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(palette.textPrimary)
        }
        cardView.addView(titleView, matchWidth(UiTokens.SpacingDp.XXL))
        cardView.addView(buildActionsRow(), matchWidth(topDp = 22))

        val maxCardWidth = min(
            resources.displayMetrics.widthPixels - dp(UiTokens.SpacingDp.POPUP_OUTER_MARGIN * 2),
            dp(UiTokens.SpacingDp.POPUP_MAX_CARD_WIDTH),
        )
        sheetHolder.addView(
            cardView,
            FrameLayout.LayoutParams(
                maxCardWidth,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ),
        )
        setContentView(root)
    }

    private fun buildBatteryRow(): LinearLayout {
        val batteryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val budsBatteryGroup = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val bw = dp(UiTokens.SpacingDp.POPUP_BATTERY_WIDTH)
        val bh = dp(UiTokens.SpacingDp.POPUP_BATTERY_HEIGHT)
        leftBattery = HorizontalBatteryView(this).apply { setDarkMode(darkMode) }
        rightBattery = HorizontalBatteryView(this).apply { setDarkMode(darkMode) }
        budsBatteryGroup.addView(leftBattery, LinearLayout.LayoutParams(bw, bh).apply { marginEnd = dp(UiTokens.SpacingDp.MD) })
        budsBatteryGroup.addView(rightBattery, LinearLayout.LayoutParams(bw, bh).apply { marginStart = dp(UiTokens.SpacingDp.MD) })

        caseBatteryGroup = FrameLayout(this)
        caseBattery = HorizontalBatteryView(this).apply { setDarkMode(darkMode) }
        caseBatteryGroup.addView(caseBattery, FrameLayout.LayoutParams(bw, bh, Gravity.CENTER))

        batteryRow.addView(budsBatteryGroup, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        batteryRow.addView(caseBatteryGroup, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return batteryRow
    }

    private fun buildActionsRow(): LinearLayout {
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnH = dp(UiTokens.SpacingDp.POPUP_BUTTON_HEIGHT)
        val gap = dp(UiTokens.SpacingDp.SM)
        val settingsButton = UiViewFactory.createPillButton(
            context = this,
            label = getString(R.string.popup_action_settings),
            bgColor = palette.buttonSecondaryBg,
            rippleColor = palette.buttonSecondaryRipple,
            textColor = palette.buttonSecondaryText,
        ) {
            startActivity(
                Intent(this@ConnectionPopupActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
            dismissWithAnimation()
        }
        val doneButton = UiViewFactory.createPillButton(
            context = this,
            label = getString(R.string.popup_action_done),
            bgColor = palette.accent,
            rippleColor = palette.accentRipple,
            textColor = Color.WHITE,
        ) {
            dismissWithAnimation()
        }
        actions.addView(settingsButton, LinearLayout.LayoutParams(0, btnH, 1f).apply { marginEnd = gap })
        actions.addView(doneButton, LinearLayout.LayoutParams(0, btnH, 1f).apply { marginStart = gap })
        return actions
    }

    private fun applyHeroBindResult(result: PopupHeroBinder.Result) {
        useEarbudsTurntable = result.useEarbudsTurntable
        useCaseTurntable = result.useCaseTurntable
        animateEarbudsFloat = result.animateEarbudsFloat
        if (!animateEarbudsFloat) stopBudsFloat()
        applyCardBackground(result.customCardBgColor ?: palette.cardBg)
    }

    private fun applyCardBackground(color: Int) {
        if (!::cardView.isInitialized) return
        val bg = cardView.background
        if (bg is GradientDrawable) {
            bg.setColor(color)
            bg.setStroke(dp(1), palette.cardStroke)
        } else {
            cardView.background = UiViewFactory.cardBackground(
                context = this,
                color = color,
                strokeColor = palette.cardStroke,
                radiusDp = UiTokens.RadiusDp.POPUP_CARD,
            )
        }
    }

    private fun startAnimationsIfNeeded() {
        fullMediaView.takeIf { it.visibility == View.VISIBLE }?.resume()
        earbudsMediaView.takeIf { it.visibility == View.VISIBLE }?.resume()
        caseMediaView.takeIf { it.visibility == View.VISIBLE }?.resume()

        if (animateEarbudsFloat && earbudsMediaView.visibility == View.VISIBLE) {
            startBudsFloat()
        } else {
            stopBudsFloat()
        }

        if (!useEarbudsTurntable && !useCaseTurntable) {
            stopTurntable()
            return
        }
        if (turntableAnimator?.isRunning == true) return
        stopTurntable()
        turntableAnimator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = UiTokens.MotionMs.TURNTABLE_PERIOD
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val angle = anim.animatedValue as Float
                if (useEarbudsTurntable) earbudsTurntable.setRotationAngle(angle)
                if (useCaseTurntable) caseTurntable.setRotationAngle(angle)
            }
            start()
        }
    }

    private fun pauseAnimations() {
        stopTurntable()
        stopBudsFloat()
        fullMediaView.pause()
        earbudsMediaView.pause()
        caseMediaView.pause()
    }

    private fun startBudsFloat() {
        if (budsFloatAnimator?.isRunning == true) return
        stopBudsFloat()
        val amp = UiTokens.dpFloat(this, 4.5f)
        earbudsMediaView.scaleX = 0.94f
        earbudsMediaView.scaleY = 0.94f
        earbudsMediaView.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(420L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        budsFloatAnimator = ObjectAnimator.ofFloat(earbudsMediaView, View.TRANSLATION_Y, -amp, amp).apply {
            duration = 1_800L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stopBudsFloat() {
        budsFloatAnimator?.cancel()
        budsFloatAnimator = null
        if (::earbudsMediaView.isInitialized) {
            earbudsMediaView.animate().cancel()
            earbudsMediaView.translationY = 0f
            earbudsMediaView.scaleX = 1f
            earbudsMediaView.scaleY = 1f
        }
    }

    private fun stopTurntable() {
        turntableAnimator?.cancel()
        turntableAnimator = null
    }

    private fun bindState(state: BridgeState) {
        val name = state.name.ifBlank { "OPPO Enco X3" }
        titleView.text = if (isPreview && !state.connected) {
            getString(R.string.popup_connected_preview_title, name)
        } else {
            getString(R.string.popup_connected_title, name)
        }
        val budsOnly = ConnectionPopupPolicy.shouldShowEarbudsOnly(state)
        caseBatteryGroup.visibility = if (budsOnly) View.GONE else View.VISIBLE
        if (lastBudsOnly != budsOnly) {
            lastBudsOnly = budsOnly
            applyHeroBindResult(heroBinder.bind(darkMode, budsOnly))
            startAnimationsIfNeeded()
        }
        leftBattery.setBattery(state.leftBattery, state.chargingFlags and 0x01 != 0)
        rightBattery.setBattery(state.rightBattery, state.chargingFlags and 0x02 != 0)
        caseBattery.setBattery(state.caseBattery, state.chargingFlags and 0x04 != 0)
    }

    private fun playEntrance() {
        cancelCardAnimations()
        scrimView.alpha = 0f
        cardView.alpha = 0f
        cardView.translationY = dp(140).toFloat()
        cardView.scaleX = 0.985f
        cardView.scaleY = 0.985f

        scrimView.animate()
            .alpha(1f)
            .setDuration(UiTokens.MotionMs.POPUP_SCRIM_IN)
            .setInterpolator(DecelerateInterpolator())
            .start()
        cardView.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(UiTokens.MotionMs.POPUP_CARD_IN)
            .setInterpolator(PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f))
            .start()
    }

    private fun dismissWithAnimation() {
        if (dismissing) return
        dismissing = true
        main.removeCallbacks(autoDismissRunnable)
        main.removeCallbacks(livePollRunnable)
        if (!::cardView.isInitialized) {
            finishWithoutAnimation()
            return
        }
        // Cancel any in-flight entrance animation before animating out (#7).
        cancelCardAnimations()
        scrimView.animate().alpha(0f).setDuration(UiTokens.MotionMs.POPUP_SCRIM_OUT).start()
        cardView.animate()
            .alpha(0f)
            .translationY(dp(120).toFloat())
            .setDuration(UiTokens.MotionMs.POPUP_CARD_OUT)
            .setInterpolator(PathInterpolator(0.4f, 0.0f, 1.0f, 1.0f))
            .withEndAction { finishWithoutAnimation() }
            .start()
    }

    private fun cancelCardAnimations() {
        if (::scrimView.isInitialized) scrimView.animate().cancel()
        if (::cardView.isInitialized) cardView.animate().cancel()
    }

    private fun scheduleAutoDismiss() {
        main.removeCallbacks(autoDismissRunnable)
        main.postDelayed(autoDismissRunnable, UiTokens.MotionMs.POPUP_AUTO_DISMISS)
    }

    private fun finishWithoutAnimation() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun previewState() = BridgeState(
        mac = "00:00:00:00:00:00",
        name = "OPPO Enco X3",
        leftBattery = 100,
        rightBattery = 100,
        caseBattery = 100,
        chargingFlags = 0x03,
        connected = false,
        transport = "PREVIEW",
        updatedAt = System.currentTimeMillis(),
    )

    private fun matchParent() = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
    )

    private fun matchWidth(topDp: Int = 0) =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(topDp) }

    private fun dp(value: Int): Int = UiTokens.dp(this, value)

    companion object {
        private const val EXTRA_MAC = "extra_mac"
        private const val EXTRA_PREVIEW = "extra_preview"
        private const val EXTRA_TOKEN = "extra_token"

        fun createIntent(
            context: Context,
            mac: String,
            preview: Boolean,
            token: Long,
        ): Intent = Intent(context, ConnectionPopupActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
            )
            putExtra(EXTRA_MAC, mac)
            putExtra(EXTRA_PREVIEW, preview)
            putExtra(EXTRA_TOKEN, token)
        }
    }
}
