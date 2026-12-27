package dev.ecobridge.vivooppo.ui

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import dev.ecobridge.vivooppo.R
import dev.ecobridge.vivooppo.ipc.BridgeClient
import dev.ecobridge.vivooppo.ipc.BridgeSettings
import dev.ecobridge.vivooppo.ipc.BridgeState

/**
 * Coordinates Option B (translucent singleInstance ConnectionPopupActivity) with a clean
 * notification fallback when Android/OriginOS silently blocks background Activity launch.
 *
 * It never copies proprietary assets from HeyMelody and only reacts to genuine disconnected ->
 * connected transitions normalized by BridgeProvider.
 */
object ConnectionPopupController {
    private const val CHANNEL_ID = "earbud_connection_success"
    private const val NOTIFICATION_ID = 0x45436F
    private const val SETTLE_DELAY_MS = 450L
    private const val LAUNCH_CONFIRM_TIMEOUT_MS = 650L

    private val main = Handler(Looper.getMainLooper())
    private var generation = 0L
    private var lastConfirmedToken = 0L
    private var lastShownAtMs = 0L
    private var lastShownMac = ""
    private var appContext: Context? = null

    @Volatile private var appInForeground = false

    fun setAppInForeground(foreground: Boolean) {
        appInForeground = foreground
    }

    /** Called by ConnectionPopupActivity once it actually appears on screen. */
    fun onPopupActivityVisible(token: Long) {
        synchronized(this) {
            if (token > lastConfirmedToken) lastConfirmedToken = token
        }
        appContext?.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    /** Cancels any queued background popup and clears its fallback notification. */
    fun cancelPending(context: Context? = null) {
        synchronized(this) { ++generation }
        val app = context?.applicationContext ?: appContext
        app?.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    /** Checks policy and schedules the animated popup dialog after initial battery/noise burst. */
    fun onBridgeConnected(
        context: Context,
        previous: BridgeState?,
        next: BridgeState,
        settings: BridgeSettings? = null,
    ) {
        if (appInForeground) return
        val app = context.applicationContext
        appContext = app
        val effectiveSettings = settings ?: BridgeClient.getSettings(app)
        val now = System.currentTimeMillis()
        val allowed = synchronized(this) {
            ConnectionPopupPolicy.shouldShowOnTransition(
                previous = previous,
                next = next,
                settings = effectiveSettings,
                nowMs = now,
                lastShownAtMs = lastShownAtMs,
                lastShownMac = lastShownMac,
            ).also { ok ->
                if (ok) {
                    lastShownAtMs = now
                    lastShownMac = next.mac.trim().uppercase()
                }
            }
        }
        if (!allowed) return

        val token = synchronized(this) { ++generation }
        main.postDelayed({
            if (token != synchronized(this) { generation }) return@postDelayed
            if (appInForeground) return@postDelayed
            val latestSettings = BridgeClient.getSettings(app)
            if (!latestSettings.enabled || !latestSettings.connectionPopupEnabled) return@postDelayed
            val latest = BridgeClient.getState(app) ?: return@postDelayed
            if (!latest.connected || !latest.mac.equals(next.mac, ignoreCase = true)) {
                return@postDelayed
            }
            launchDialogWithFallback(app, latest, token)
        }, SETTLE_DELAY_MS)
    }

    /** Manual preview from MainActivity (bypasses foreground check and cooldown). */
    fun preview(context: Context, current: BridgeState?) {
        val app = context.applicationContext
        appContext = app
        val token = synchronized(this) { ++generation }
        val mac = current?.mac.orEmpty()
        val intent = ConnectionPopupActivity.createIntent(app, mac, preview = true, token = token)
        runCatching {
            app.startActivity(intent)
            BridgeClient.log(app, "Popup", "preview dialog launched")
        }.onFailure {
            BridgeClient.log(app, "Popup", "preview launch failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    fun hasOverlayPermission(context: Context): Boolean =
        Settings.canDrawOverlays(context.applicationContext)

    fun hasNotificationPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun launchDialogWithFallback(context: Context, state: BridgeState, token: Long) {
        val intent = ConnectionPopupActivity.createIntent(context, state.mac, preview = false, token = token)
        val started = runCatching {
            context.startActivity(intent)
            BridgeClient.log(context, "Popup", "requested ConnectionPopupActivity for ${state.mac}")
            true
        }.getOrElse {
            BridgeClient.log(
                context,
                "Popup",
                "activity launch failed: ${it.javaClass.simpleName}: ${it.message}",
            )
            false
        }
        if (!started) {
            postNotificationFallback(context, state, token)
            return
        }
        // OriginOS may silently suppress BAL without throwing. Fall back to a heads-up
        // notification only if the dialog did not report visible within the confirmation window.
        main.postDelayed({
            val confirmed = synchronized(this) { lastConfirmedToken >= token }
            if (!confirmed) {
                BridgeClient.log(
                    context,
                    "Popup",
                    "background popup not confirmed; posting heads-up fallback for ${state.mac}",
                )
                postNotificationFallback(context, state, token)
            }
        }, LAUNCH_CONFIRM_TIMEOUT_MS)
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "耳机连接提示",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "OPPO Enco X3 通过 VivoOppoBridge 连接成功时提示（后台弹窗受限时降级）"
                setShowBadge(true)
                enableVibration(false)
            },
        )
    }

    private fun postNotificationFallback(context: Context, state: BridgeState, token: Long) {
        if (!hasNotificationPermission(context)) {
            BridgeClient.log(context, "Popup", "notification permission missing; fallback skipped")
            return
        }
        ensureChannel(context)
        val battery = "左耳 ${pct(state.leftBattery)} · 充电盒 ${pct(state.caseBattery)} · 右耳 ${pct(state.rightBattery)}"
        val popupIntent = ConnectionPopupActivity.createIntent(context, state.mac, preview = false, token = token)
        val pendingIntent = PendingIntent.getActivity(
            context,
            0x4501,
            popupIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_earbuds)
            .setContentTitle("${state.name.ifBlank { "OPPO Enco X3" }} 已连接")
            .setContentText(battery)
            .setStyle(Notification.BigTextStyle().bigText("耳机已连接，点击查看动画卡片\n$battery"))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setShowWhen(true)
            .setTimeoutAfter(8000L)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
        }.onFailure {
            BridgeClient.log(context, "Popup", "fallback notification failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun pct(value: Int): String = if (value in 0..100) "$value%" else "—"
}
