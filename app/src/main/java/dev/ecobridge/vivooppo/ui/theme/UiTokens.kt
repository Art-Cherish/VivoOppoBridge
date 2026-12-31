package dev.ecobridge.vivooppo.ui.theme

import android.content.Context
import android.graphics.Color
import android.util.TypedValue

/**
 * Centralized design tokens (palette, spacing, radii, typography, and motion) shared across
 * MainActivity and ConnectionPopupActivity. Keeps light and dark palettes aligned in one place
 * instead of scattering raw hex strings and dp/sp magic numbers across UI classes.
 */
object UiTokens {
    data class Palette(
        val isDark: Boolean,
        val windowBg: Int,
        val cardBg: Int,
        val cardElevatedBg: Int,
        val cardStroke: Int,
        val divider: Int,
        val textPrimary: Int,
        val textSecondary: Int,
        val textMuted: Int,
        val accent: Int,
        val accentRipple: Int,
        val accentSoftBg: Int,
        val buttonSecondaryBg: Int,
        val buttonSecondaryText: Int,
        val buttonSecondaryRipple: Int,
        val buttonDisabledBg: Int,
        val buttonDisabledText: Int,
        val success: Int,
        val successSoftBg: Int,
        val warning: Int,
        val danger: Int,
        val dangerSoftBg: Int,
        val scrim: Int,
        val batteryOutline: Int,
        val logBg: Int,
        val logText: Int,
    )

    val LightPalette = Palette(
        isDark = false,
        windowBg = Color.parseColor("#F3F5F9"),
        cardBg = Color.parseColor("#FFFFFFFF"),
        cardElevatedBg = Color.parseColor("#FFFFFFFF"),
        cardStroke = Color.parseColor("#120F172A"),
        divider = Color.parseColor("#140F172A"),
        textPrimary = Color.parseColor("#14181F"),
        textSecondary = Color.parseColor("#4B5563"),
        textMuted = Color.parseColor("#6B7280"),
        accent = Color.parseColor("#0077FF"),
        accentRipple = Color.parseColor("#38FFFFFF"),
        accentSoftBg = Color.parseColor("#140077FF"),
        buttonSecondaryBg = Color.parseColor("#EEF1F6"),
        buttonSecondaryText = Color.parseColor("#14181F"),
        buttonSecondaryRipple = Color.parseColor("#1A000000"),
        buttonDisabledBg = Color.parseColor("#F3F4F6"),
        buttonDisabledText = Color.parseColor("#9AA4B2"),
        success = Color.parseColor("#10B981"),
        successSoftBg = Color.parseColor("#1A10B981"),
        warning = Color.parseColor("#F59E0B"),
        danger = Color.parseColor("#EF4444"),
        dangerSoftBg = Color.parseColor("#1AEF4444"),
        scrim = Color.argb(68, 0, 0, 0),
        batteryOutline = Color.parseColor("#2B313B"),
        logBg = Color.parseColor("#F7F8FB"),
        logText = Color.parseColor("#27303F"),
    )

    val DarkPalette = Palette(
        isDark = true,
        windowBg = Color.parseColor("#101216"),
        cardBg = Color.parseColor("#1C1F26"),
        cardElevatedBg = Color.parseColor("#22262F"),
        cardStroke = Color.parseColor("#24FFFFFF"),
        divider = Color.parseColor("#1FFFFFFF"),
        textPrimary = Color.parseColor("#F3F4F6"),
        textSecondary = Color.parseColor("#C2C9D4"),
        textMuted = Color.parseColor("#9AA4B2"),
        accent = Color.parseColor("#2B8BFF"),
        accentRipple = Color.parseColor("#38FFFFFF"),
        accentSoftBg = Color.parseColor("#292B8BFF"),
        buttonSecondaryBg = Color.parseColor("#2B303A"),
        buttonSecondaryText = Color.parseColor("#E5E7EB"),
        buttonSecondaryRipple = Color.parseColor("#2EFFFFFF"),
        buttonDisabledBg = Color.parseColor("#232730"),
        buttonDisabledText = Color.parseColor("#6B7280"),
        success = Color.parseColor("#34D399"),
        successSoftBg = Color.parseColor("#2434D399"),
        warning = Color.parseColor("#FBBF24"),
        danger = Color.parseColor("#F87171"),
        dangerSoftBg = Color.parseColor("#24F87171"),
        scrim = Color.argb(148, 0, 0, 0),
        batteryOutline = Color.parseColor("#B0BAC9"),
        logBg = Color.parseColor("#14171D"),
        logText = Color.parseColor("#CBD5E1"),
    )

    fun palette(darkMode: Boolean): Palette = if (darkMode) DarkPalette else LightPalette

    object SpacingDp {
        const val XXS = 2
        const val XS = 4
        const val SM = 6
        const val MD = 8
        const val LG = 12
        const val XL = 16
        const val XXL = 20
        const val PAGE_HORIZONTAL = 16
        const val PAGE_VERTICAL = 14
        const val SECTION_GAP = 14
        const val CARD_PADDING = 16
        const val POPUP_OUTER_MARGIN = 10
        const val POPUP_TOP_PADDING = 24
        const val POPUP_CARD_TOP_PADDING = 20
        const val POPUP_HERO_HEIGHT = 136
        const val POPUP_BATTERY_WIDTH = 44
        const val POPUP_BATTERY_HEIGHT = 32
        const val POPUP_MAX_CARD_WIDTH = 420
        const val BUTTON_HEIGHT = 42
        const val POPUP_BUTTON_HEIGHT = 46
        const val CHIP_HEIGHT = 38
    }

    object RadiusDp {
        const val SM = 10
        const val MD = 12
        const val LG = 16
        const val CARD = 20
        const val PILL = 23
        const val POPUP_CARD = 32
        const val BADGE = 999
    }

    object TextSp {
        const val LOG = 11.5f
        const val BATTERY = 11.5f
        const val CAPTION = 12f
        const val BODY = 13.5f
        const val BUTTON = 13.5f
        const val POPUP_BUTTON = 15f
        const val SECTION = 15f
        const val POPUP_TITLE = 17f
        const val HERO_TITLE = 20f
    }

    object ElevationDp {
        const val CARD = 1f
        const val POPUP_CARD = 18f
    }

    object MotionMs {
        const val PRESS_DOWN = 75L
        const val PRESS_RELEASE = 130L
        const val FADE_REVEAL = 140L
        const val POPUP_SCRIM_IN = 220L
        const val POPUP_SCRIM_OUT = 180L
        const val POPUP_CARD_IN = 340L
        const val POPUP_CARD_OUT = 210L
        const val POPUP_AUTO_DISMISS = 9000L
        const val POPUP_LIVE_POLL = 700L
        const val MAIN_POLL = 800L
        const val TURNTABLE_PERIOD = 5800L
    }

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun dpFloat(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    fun spPx(context: Context, value: Float): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            value,
            context.resources.displayMetrics,
        )
}
