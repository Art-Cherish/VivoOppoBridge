package dev.ecobridge.vivooppo.ui

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.ecobridge.vivooppo.R
import dev.ecobridge.vivooppo.ipc.BridgeClient
import dev.ecobridge.vivooppo.ipc.BridgeState
import kotlin.math.PI
import kotlin.math.min

/**
 * Pixel-calibrated bottom-sheet connection popup matching the measured reference proportions
 * (360dp x 792dp logical screen: ~340dp wide x ~322dp tall rounded card, 136dp dual hero stage,
 * compact horizontal battery bars with adjacent lightning bolts, single title line, and 46dp
 * Settings / Done pill buttons with real ripple + press-scale feedback).
 *
 * Hero stage priority:
 * 1. User-supplied FULL slot (wide image / animated WebP / GIF / MP4 loop).
 * 2. Independent EARBUDS (left) and CASE (right) high-resolution media slots.
 * 3. Built-in AGSL 3D SDF fallback only for slots without imported product media.
 */
class ConnectionPopupActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var darkMode = false
    private var isPreview = false
    private var targetMac = ""
    private var dismissing = false
    private var launchToken = 0L
    private var turntableAnimator: ValueAnimator? = null
    private var useEarbudsTurntable = false
    private var useCaseTurntable = false

    private var defaultCardBg = Color.WHITE
    private var defaultCardStroke = Color.TRANSPARENT

    private lateinit var scrimView: View
    private lateinit var cardView: LinearLayout
    private lateinit var fullMediaView: SlotMediaView
    private lateinit var dualRow: LinearLayout
    private lateinit var earbudsMediaView: SlotMediaView
    private lateinit var caseMediaView: SlotMediaView
    private lateinit var earbudsTurntable: AgslTurntableView
    private lateinit var caseTurntable: AgslTurntableView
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
            main.postDelayed(this, LIVE_POLL_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        darkMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        configureTranslucentWindow()

        buildViews()
        val initial = applyIntentState(intent)
        if (initial == null) {
            finishWithoutAnimation()
            return
        }
        ConnectionPopupController.onPopupActivityVisible(launchToken)
        bindHeroMedia()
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
        bindHeroMedia()
        bindState(initial)
        playEntrance()
        startAnimationsIfNeeded()
        scheduleAutoDismiss()
        if (!isPreview) main.postDelayed(livePollRunnable, LIVE_POLL_INTERVAL_MS)
    }

    override fun onResume() {
        super.onResume()
        ConnectionPopupController.onPopupActivityVisible(launchToken)
        startAnimationsIfNeeded()
        if (!isPreview && !dismissing) {
            main.removeCallbacks(livePollRunnable)
            main.postDelayed(livePollRunnable, LIVE_POLL_INTERVAL_MS)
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
        stopTurntable()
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
        val cardBg = if (darkMode) Color.parseColor("#1C1F26") else Color.parseColor("#FFFFFFFF")
        val cardStroke = if (darkMode) Color.parseColor("#24FFFFFF") else Color.parseColor("#0D0F172A")
        defaultCardBg = cardBg
        defaultCardStroke = cardStroke
        val primaryText = if (darkMode) Color.parseColor("#F3F4F6") else Color.parseColor("#14181F")
        val secondaryBtnBg = if (darkMode) Color.parseColor("#2B303A") else Color.parseColor("#F2F4F7")
        val secondaryBtnText = if (darkMode) Color.parseColor("#E5E7EB") else Color.parseColor("#14181F")
        val secondaryRipple = if (darkMode) Color.parseColor("#2EFFFFFF") else Color.parseColor("#1A000000")
        val primaryBlue = Color.parseColor("#0077FF")
        val primaryRipple = Color.parseColor("#38FFFFFF")

        val root = FrameLayout(this).apply { setBackgroundColor(Color.TRANSPARENT) }
        // Airy scrim calibrated to reference video (~27% black in light mode).
        scrimView = View(this).apply {
            setBackgroundColor(Color.argb(if (darkMode) 148 else 68, 0, 0, 0))
            alpha = 0f
            setOnClickListener { dismissWithAnimation() }
        }
        root.addView(scrimView, matchParent())

        val sheetHolder = FrameLayout(this).apply {
            setPadding(dp(10), dp(24), dp(10), dp(10))
            clipToPadding = false
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(
                    dp(10) + bars.left,
                    dp(24) + bars.top,
                    dp(10) + bars.right,
                    dp(10) + bars.bottom,
                )
                insets
            }
        }
        root.addView(sheetHolder, matchParent())

        cardView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(20), dp(16), dp(16))
            isClickable = true
            background = GradientDrawable().apply {
                setColor(cardBg)
                cornerRadius = dp(32).toFloat()
                setStroke(dp(1), cardStroke)
            }
            elevation = dp(18).toFloat()
        }

        // Measured 136dp hero stage (~42% of ~322dp card height).
        val heroStage = FrameLayout(this)
        fullMediaView = SlotMediaView(this).apply {
            visibility = View.GONE
            onModelError = { fallbackFromFullModel() }
        }
        heroStage.addView(fullMediaView, matchParent())

        dualRow = LinearLayout(this).apply {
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
                earbudsMediaView.visibility = View.GONE
                earbudsTurntable.visibility = View.VISIBLE
                useEarbudsTurntable = true
                startAnimationsIfNeeded()
            }
        }
        leftSlotHolder.addView(earbudsTurntable, matchParent())
        leftSlotHolder.addView(earbudsMediaView, matchParent())

        val rightSlotHolder = FrameLayout(this)
        caseTurntable = AgslTurntableView(this, initialMode = AgslTurntableView.Mode.CASE).apply {
            setDarkMode(darkMode)
        }
        caseMediaView = SlotMediaView(this).apply {
            visibility = View.GONE
            onModelError = {
                caseMediaView.visibility = View.GONE
                caseTurntable.visibility = View.VISIBLE
                useCaseTurntable = true
                startAnimationsIfNeeded()
            }
        }
        rightSlotHolder.addView(caseTurntable, matchParent())
        rightSlotHolder.addView(caseMediaView, matchParent())

        dualRow.addView(leftSlotHolder, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        dualRow.addView(rightSlotHolder, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        heroStage.addView(dualRow, matchParent())

        cardView.addView(
            heroStage,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(136),
            ),
        )

        // Compact horizontal battery row directly beneath the two hero columns.
        val batteryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val budsBatteryGroup = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        leftBattery = HorizontalBatteryView(this).apply { setDarkMode(darkMode) }
        rightBattery = HorizontalBatteryView(this).apply { setDarkMode(darkMode) }
        budsBatteryGroup.addView(
            leftBattery,
            LinearLayout.LayoutParams(dp(44), dp(32)).apply { marginEnd = dp(8) },
        )
        budsBatteryGroup.addView(
            rightBattery,
            LinearLayout.LayoutParams(dp(44), dp(32)).apply { marginStart = dp(8) },
        )

        val caseBatteryGroup = FrameLayout(this)
        caseBattery = HorizontalBatteryView(this).apply { setDarkMode(darkMode) }
        caseBatteryGroup.addView(
            caseBattery,
            FrameLayout.LayoutParams(dp(44), dp(32), Gravity.CENTER),
        )

        batteryRow.addView(
            budsBatteryGroup,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        batteryRow.addView(
            caseBatteryGroup,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        cardView.addView(batteryRow, matchWidth(topDp = 6))

        // Single calm connection title line.
        titleView = TextView(this).apply {
            textSize = 17f
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(primaryText)
        }
        cardView.addView(titleView, matchWidth(topDp = 20))

        // Bottom dual pill buttons with real ripple + subtle spring press scale feedback.
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val settingsButton = createPillButton(
            label = getString(R.string.popup_action_settings),
            bgColor = secondaryBtnBg,
            rippleColor = secondaryRipple,
            textColor = secondaryBtnText,
        ) {
            startActivity(
                Intent(this@ConnectionPopupActivity, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
            dismissWithAnimation()
        }
        val doneButton = createPillButton(
            label = getString(R.string.popup_action_done),
            bgColor = primaryBlue,
            rippleColor = primaryRipple,
            textColor = Color.WHITE,
        ) {
            dismissWithAnimation()
        }
        actions.addView(settingsButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) })
        actions.addView(doneButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(6) })
        cardView.addView(actions, matchWidth(topDp = 22))

        val maxCardWidth = min(resources.displayMetrics.widthPixels - dp(20), dp(420))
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

    private fun createPillButton(
        label: String,
        bgColor: Int,
        rippleColor: Int,
        textColor: Int,
        onClick: () -> Unit,
    ): Button = Button(this).apply {
        text = label
        textSize = 15f
        isAllCaps = false
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(textColor)
        val shape = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(23).toFloat()
        }
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = dp(23).toFloat()
        }
        background = RippleDrawable(ColorStateList.valueOf(rippleColor), shape, mask)
        stateListAnimator = buildPressScaleAnimator(this)
        setOnClickListener { onClick() }
    }

    private fun buildPressScaleAnimator(target: View): StateListAnimator {
        val press = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(target, View.SCALE_X, 0.965f),
                ObjectAnimator.ofFloat(target, View.SCALE_Y, 0.965f),
            )
            duration = 75L
            interpolator = DecelerateInterpolator()
        }
        val release = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(target, View.SCALE_X, 1.0f),
                ObjectAnimator.ofFloat(target, View.SCALE_Y, 1.0f),
            )
            duration = 130L
            interpolator = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
        }
        return StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed), press)
            addState(intArrayOf(), release)
        }
    }

    private fun bindHeroMedia() {
        fullMediaView.release()
        earbudsMediaView.release()
        caseMediaView.release()

        val full = PopupHeroMediaStore.load(this, PopupHeroMediaStore.Slot.FULL)
        if (full != null) {
            useEarbudsTurntable = false
            useCaseTurntable = false
            dualRow.visibility = View.GONE
            fullMediaView.visibility = View.VISIBLE
            val customBg = (full as? PopupHeroMediaStore.LoadedMedia.Video)
                ?.config?.preferredSegment()?.resolveBackgroundColorArgb(darkMode)
            applyCardBackground(customBg ?: defaultCardBg)
            fullMediaView.bind(full)
            return
        }

        applyCardBackground(defaultCardBg)
        fullMediaView.visibility = View.GONE
        dualRow.visibility = View.VISIBLE

        val earbuds = PopupHeroMediaStore.load(this, PopupHeroMediaStore.Slot.EARBUDS)
        if (earbuds != null) {
            useEarbudsTurntable = false
            earbudsTurntable.visibility = View.GONE
            earbudsMediaView.visibility = View.VISIBLE
            earbudsMediaView.bind(earbuds)
        } else {
            useEarbudsTurntable = true
            earbudsMediaView.visibility = View.GONE
            earbudsTurntable.visibility = View.VISIBLE
        }

        val caseMedia = PopupHeroMediaStore.load(this, PopupHeroMediaStore.Slot.CASE)
        if (caseMedia != null) {
            useCaseTurntable = false
            caseTurntable.visibility = View.GONE
            caseMediaView.visibility = View.VISIBLE
            caseMediaView.bind(caseMedia)
        } else {
            useCaseTurntable = true
            caseMediaView.visibility = View.GONE
            caseTurntable.visibility = View.VISIBLE
        }
    }

    private fun fallbackFromFullModel() {
        applyCardBackground(defaultCardBg)
        fullMediaView.visibility = View.GONE
        dualRow.visibility = View.VISIBLE
        val earbuds = PopupHeroMediaStore.load(this, PopupHeroMediaStore.Slot.EARBUDS)
        if (earbuds != null && earbuds !is PopupHeroMediaStore.LoadedMedia.Model) {
            useEarbudsTurntable = false
            earbudsTurntable.visibility = View.GONE
            earbudsMediaView.visibility = View.VISIBLE
            earbudsMediaView.bind(earbuds)
        } else {
            useEarbudsTurntable = true
            earbudsMediaView.visibility = View.GONE
            earbudsTurntable.visibility = View.VISIBLE
        }
        val caseMedia = PopupHeroMediaStore.load(this, PopupHeroMediaStore.Slot.CASE)
        if (caseMedia != null && caseMedia !is PopupHeroMediaStore.LoadedMedia.Model) {
            useCaseTurntable = false
            caseTurntable.visibility = View.GONE
            caseMediaView.visibility = View.VISIBLE
            caseMediaView.bind(caseMedia)
        } else {
            useCaseTurntable = true
            caseMediaView.visibility = View.GONE
            caseTurntable.visibility = View.VISIBLE
        }
        startAnimationsIfNeeded()
    }

    private fun applyCardBackground(color: Int) {
        if (!::cardView.isInitialized) return
        val bg = cardView.background
        if (bg is GradientDrawable) {
            bg.setColor(color)
            bg.setStroke(dp(1), defaultCardStroke)
        } else {
            cardView.background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(32).toFloat()
                setStroke(dp(1), defaultCardStroke)
            }
        }
    }

    private fun startAnimationsIfNeeded() {
        fullMediaView.takeIf { it.visibility == View.VISIBLE }?.resume()
        earbudsMediaView.takeIf { it.visibility == View.VISIBLE }?.resume()
        caseMediaView.takeIf { it.visibility == View.VISIBLE }?.resume()

        if (!useEarbudsTurntable && !useCaseTurntable) {
            stopTurntable()
            return
        }
        if (turntableAnimator?.isRunning == true) return
        stopTurntable()
        turntableAnimator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
            duration = TURNTABLE_PERIOD_MS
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
        fullMediaView.pause()
        earbudsMediaView.pause()
        caseMediaView.pause()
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
        leftBattery.setBattery(state.leftBattery, state.chargingFlags and 0x01 != 0)
        rightBattery.setBattery(state.rightBattery, state.chargingFlags and 0x02 != 0)
        caseBattery.setBattery(state.caseBattery, state.chargingFlags and 0x04 != 0)
    }

    private fun playEntrance() {
        scrimView.alpha = 0f
        cardView.alpha = 0f
        cardView.translationY = dp(140).toFloat()
        cardView.scaleX = 0.985f
        cardView.scaleY = 0.985f

        scrimView.animate()
            .alpha(1f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        cardView.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(340L)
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
        scrimView.animate().alpha(0f).setDuration(180L).start()
        cardView.animate()
            .alpha(0f)
            .translationY(dp(120).toFloat())
            .setDuration(210L)
            .setInterpolator(PathInterpolator(0.4f, 0.0f, 1.0f, 1.0f))
            .withEndAction { finishWithoutAnimation() }
            .start()
    }

    private fun scheduleAutoDismiss() {
        main.removeCallbacks(autoDismissRunnable)
        main.postDelayed(autoDismissRunnable, AUTO_DISMISS_MS)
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_MAC = "extra_mac"
        private const val EXTRA_PREVIEW = "extra_preview"
        private const val EXTRA_TOKEN = "extra_token"
        private const val AUTO_DISMISS_MS = 9000L
        private const val LIVE_POLL_INTERVAL_MS = 700L
        private const val TURNTABLE_PERIOD_MS = 5800L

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

/**
 * Minimalist horizontal battery icon with terminal nub, optional adjacent geometric charging bolt
 * (zero raw emoji), and crisp numeric percentage directly underneath.
 */
private class HorizontalBatteryView @JvmOverloads constructor(
    context: Context,
    attrs: android.util.AttributeSet? = null,
) : View(context, attrs) {
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val bodyRect = RectF()
    private val fillRect = RectF()
    private val nubRect = RectF()
    private val boltPath = Path()

    private var darkMode = false
    private var percent = -1
    private var charging = false

    fun setDarkMode(dark: Boolean) {
        if (darkMode == dark) return
        darkMode = dark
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
        val ink = if (darkMode) Color.parseColor("#F1F5F9") else Color.parseColor("#181C22")
        val muted = if (darkMode) Color.parseColor("#9AA4B2") else Color.parseColor("#6B7280")
        val outline = if (darkMode) Color.parseColor("#B0BAC9") else Color.parseColor("#2B313B")

        val bodyW = 20f * d
        val bodyH = 9.5f * d
        val nubW = 1.9f * d
        val nubH = 4.0f * d
        val boltOffset = if (charging && percent in 0..100) 7.5f * d else 0f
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

        if (percent in 0..100) {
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
                    percent <= 15 -> Color.parseColor("#EF4444")
                    percent <= 30 -> Color.parseColor("#F59E0B")
                    else -> ink
                }
                canvas.drawRoundRect(fillRect, 1.1f * d, 1.1f * d, fillPaint)
            }
        }

        if (charging && percent in 0..100) {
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

        val label = if (percent in 0..100) percent.toString() else "—"
        textPaint.color = if (percent in 0..100) ink else muted
        textPaint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            11.5f,
            resources.displayMetrics,
        )
        val textCenterX = if (charging && percent in 0..100) bodyRect.centerX() + 1.5f * d else width * 0.5f
        val baseline = bodyRect.bottom + 14.0f * d
        canvas.drawText(label, textCenterX, baseline, textPaint)
    }
}
