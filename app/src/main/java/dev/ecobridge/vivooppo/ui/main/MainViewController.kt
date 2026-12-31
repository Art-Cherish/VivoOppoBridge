package dev.ecobridge.vivooppo.ui.main

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import dev.ecobridge.vivooppo.R
import dev.ecobridge.vivooppo.ipc.A2dpCodecRequest
import dev.ecobridge.vivooppo.ipc.BridgeAction
import dev.ecobridge.vivooppo.ipc.BridgeClient
import dev.ecobridge.vivooppo.ipc.BridgeControl
import dev.ecobridge.vivooppo.ipc.BridgeSettings
import dev.ecobridge.vivooppo.ipc.BridgeState
import dev.ecobridge.vivooppo.ui.ConnectionPopupController
import dev.ecobridge.vivooppo.ui.PopupHeroMediaStore
import dev.ecobridge.vivooppo.ui.format.UiFormatters
import dev.ecobridge.vivooppo.ui.media.MediaFileClassifier
import dev.ecobridge.vivooppo.ui.media.PopupPresetStore
import java.util.concurrent.Executors

/**
 * Holds business logic, IPC commands, preset caching, and background SAF imports (#4) for
 * [MainActivity] so the Activity stays focused on lifecycle and declarative state rendering.
 */
internal class MainViewController(
    private val activity: Activity,
    private val onStateChanged: (MainUiState) -> Unit,
    private val onSettingsLoaded: (BridgeSettings) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "VivoOppoBridge-MediaIO").apply { isDaemon = true }
    }

    var loadedSettings: BridgeSettings = BridgeClient.getSettings(activity)
        private set
    private var currentBridgeState: BridgeState? = null
    private var cachedPreset: PopupPresetStore.Preset? = null
    private var cachedAvailability: Map<PopupPresetStore.Preset, Boolean> = emptyMap()
    private var cachedHeroSummary: String = ""
    private var importing = false
    private var destroyed = false

    fun refresh(forceMediaRescan: Boolean = false) {
        val bridge = BridgeClient.getState(activity)
        currentBridgeState = bridge
        if (forceMediaRescan || cachedHeroSummary.isEmpty()) {
            rescanMediaMetadata()
        }
        val state = MainUiState(
            bridgeState = bridge,
            overlayGranted = ConnectionPopupController.hasOverlayPermission(activity),
            notificationGranted = ConnectionPopupController.hasNotificationPermission(activity),
            activePreset = cachedPreset,
            presetAvailability = cachedAvailability,
            heroSummary = cachedHeroSummary,
            logs = UiFormatters.simplifyLogEntries(BridgeClient.logs(activity), limit = 8),
            importing = importing,
        )
        onStateChanged(state)
    }

    /** Re-reads persisted settings when returning to foreground without touching unsaved text (#5). */
    fun syncSettingsOnResume() {
        val fresh = BridgeClient.getSettings(activity)
        if (fresh != loadedSettings) {
            loadedSettings = fresh
            onSettingsLoaded(fresh)
        }
    }

    fun toggleConnectionPopup(popupEnabled: Boolean, revertUi: (Boolean) -> Unit) {
        val previous = loadedSettings
        val next = previous.copy(connectionPopupEnabled = popupEnabled)
        if (BridgeClient.saveSettings(activity, next)) {
            loadedSettings = next
            if (!popupEnabled) ConnectionPopupController.cancelPending(activity)
            toast(if (popupEnabled) "已开启连接弹窗" else "已关闭连接弹窗（立即生效）")
        } else {
            revertUi(previous.connectionPopupEnabled)
            toast("保存失败：Provider 不可用")
        }
    }

    fun saveSettings(
        rawMac: String,
        matchByName: Boolean,
        verboseLogging: Boolean,
        enabled: Boolean,
        connectionPopupEnabled: Boolean,
    ) {
        val mac = UiFormatters.normalizeMac(rawMac)
        if (!UiFormatters.isValidMacOrBlank(mac)) {
            toast("MAC 格式无效")
            return
        }
        val next = loadedSettings.copy(
            targetMac = mac,
            matchByName = matchByName,
            verboseLogging = verboseLogging,
            enabled = enabled,
            connectionPopupEnabled = connectionPopupEnabled,
        )
        if (BridgeClient.saveSettings(activity, next)) {
            loadedSettings = next
            onSettingsLoaded(next)
            toast("已保存；请断开并重连耳机")
        } else {
            toast("保存失败：Provider 不可用")
        }
    }

    fun sendControl(action: BridgeAction, value: Int) {
        val state = currentBridgeState
        if (state == null || state.mac.isBlank()) {
            toast("尚无目标耳机；请先连接一次 OPPO Enco X3")
            return
        }
        val allowOffline = action == BridgeAction.RECONNECT ||
            action == BridgeAction.SET_A2DP_CODEC ||
            action == BridgeAction.A2DP_RECONNECT
        if (!allowOffline && !state.connected) {
            toast("蓝牙桥当前未连接；请确认耳机已连接且作用域已启用")
            return
        }
        val accepted = BridgeClient.enqueueControl(
            activity,
            BridgeControl(mac = state.mac, action = action, value = value),
        )
        toast(
            when {
                !accepted -> "控制未接受"
                action == BridgeAction.RECONNECT -> "已请求重新占用耳机控制通道"
                action == BridgeAction.A2DP_RECONNECT -> "已请求重连 A2DP 音频通道"
                action == BridgeAction.SET_SPATIAL && value > 0 -> "正在关 Hi-Res、开空间音频并重连 AAC"
                action == BridgeAction.SET_SPATIAL && value == 0 -> "正在关空间音频、开 Hi-Res 并切 LHDC V5"
                else -> "已下发，等待耳机状态同步"
            },
        )
    }

    fun sendCodecConfig(request: A2dpCodecRequest) {
        val state = currentBridgeState
        if (state == null || state.mac.isBlank()) {
            toast("尚无目标耳机；请先连接一次 OPPO Enco X3")
            return
        }
        val accepted = BridgeClient.enqueueControl(
            activity,
            BridgeControl(
                mac = state.mac,
                action = BridgeAction.SET_A2DP_CODEC,
                payload = request.toJsonString(),
            ),
        )
        toast(if (accepted) "正在应用音频编码设置..." else "编码设置未接受")
    }

    fun previewPopup() {
        ConnectionPopupController.preview(activity, currentBridgeState)
    }

    fun switchPreset(preset: PopupPresetStore.Preset) {
        if (!PopupHeroMediaStore.hasPresetMedia(activity, preset)) {
            toast("${preset.shortLabel} 目录为空（files/popup_presets/${preset.id}/）")
            return
        }
        if (PopupHeroMediaStore.setActivePreset(activity, preset)) {
            toast("已切换至${preset.shortLabel}，点「预览弹窗」查看")
            refresh(forceMediaRescan = true)
        } else {
            toast("切换方案失败")
        }
    }

    fun clearHeroMedia() {
        val hadPreset = PopupHeroMediaStore.activePreset(activity) != null
        if (PopupHeroMediaStore.clearAll(activity)) {
            toast(if (hadPreset) "已切回默认槽位（方案 1/2/3 目录已保留）" else "已清除默认槽位素材并恢复默认")
        } else {
            toast("清理素材失败")
        }
        refresh(forceMediaRescan = true)
    }

    fun openOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${activity.packageName}"),
        )
        runCatching { activity.startActivity(intent) }.onFailure {
            toast("无法打开悬浮窗设置页面")
        }
    }

    fun requestNotificationPermission() {
        if (!ConnectionPopupController.hasNotificationPermission(activity)) {
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY_PERM)
            return
        }
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
        }
        runCatching { activity.startActivity(intent) }.onFailure {
            toast("通知权限已开启或系统页面不可用")
        }
    }

    @Suppress("DEPRECATION")
    fun openHeroMediaPicker(slot: PopupHeroMediaStore.Slot) {
        val req = MainPickerRequest.mediaForSlot(slot)
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("image/*", "video/mp4", "video/webm", "model/gltf-binary", "application/octet-stream"),
            )
        }
        runCatching { activity.startActivityForResult(intent, req.requestCode) }.onFailure {
            toast("无法打开系统文件选择器 (${slotLabel(slot)})")
        }
    }

    @Suppress("DEPRECATION")
    fun openConfigSlotChooser() {
        val slots = arrayOf(
            PopupHeroMediaStore.Slot.FULL to "${slotLabel(PopupHeroMediaStore.Slot.FULL)}（推荐）",
            PopupHeroMediaStore.Slot.EARBUDS to slotLabel(PopupHeroMediaStore.Slot.EARBUDS),
            PopupHeroMediaStore.Slot.CASE to slotLabel(PopupHeroMediaStore.Slot.CASE),
        )
        AlertDialog.Builder(activity)
            .setTitle("选择视频配置对应的槽位")
            .setItems(slots.map { it.second }.toTypedArray()) { _, which ->
                val slot = slots[which].first
                val req = MainPickerRequest.configForSlot(slot)
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(
                        Intent.EXTRA_MIME_TYPES,
                        arrayOf("application/json", "text/plain", "application/octet-stream"),
                    )
                }
                runCatching { activity.startActivityForResult(intent, req.requestCode) }.onFailure {
                    toast("无法打开系统文件选择器 (${slotLabel(slot)}配置)")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** Handles SAF imports on a background thread so large `.vfxms` / `.mp4` files never block UI (#4). */
    fun handlePickerResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val req = MainPickerRequest.fromRequestCode(requestCode) ?: return
        if (resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        val app = activity.applicationContext
        importing = true
        refresh(forceMediaRescan = false)
        ioExecutor.execute {
            if (req.isConfig) {
                val result = PopupHeroMediaStore.importConfigFromUri(app, req.slot, uri)
                main.post {
                    if (destroyed) return@post
                    importing = false
                    result.onSuccess { cfg ->
                        val seg = cfg.preferredSegment()
                        val detail = if (seg?.hasExplicitTimeline == true) {
                            "start=${seg.startTimeMs}ms, loop=${seg.loopTimeMs ?: "hold"}ms, end=${seg.endTimeMs ?: "EOF"}ms"
                        } else {
                            "整段循环"
                        }
                        toast("已导入${slotLabel(req.slot)}视频配置（$detail）")
                    }.onFailure {
                        toast("配置导入失败：${it.message ?: it.javaClass.simpleName}")
                    }
                    refresh(forceMediaRescan = true)
                }
            } else {
                val result = PopupHeroMediaStore.importFromUri(app, req.slot, uri)
                main.post {
                    if (destroyed) return@post
                    importing = false
                    result.onSuccess { kind ->
                        val label = when (kind) {
                            MediaFileClassifier.MediaKind.MODEL -> "3D 模型"
                            MediaFileClassifier.MediaKind.VIDEO -> "视频"
                            MediaFileClassifier.MediaKind.IMAGE -> "图片/动图"
                        }
                        toast("已导入${slotLabel(req.slot)}$label，点「预览弹窗」查看")
                    }.onFailure {
                        toast("导入失败：${it.message ?: it.javaClass.simpleName}")
                    }
                    refresh(forceMediaRescan = true)
                }
            }
        }
    }

    fun clearLogs() {
        BridgeClient.clearLogs(activity)
        refresh(forceMediaRescan = false)
    }

    fun release() {
        destroyed = true
        ioExecutor.shutdownNow()
    }

    private fun rescanMediaMetadata() {
        cachedPreset = PopupHeroMediaStore.activePreset(activity)
        cachedAvailability = PopupPresetStore.Preset.entries.associateWith { preset ->
            PopupHeroMediaStore.hasPresetMedia(activity, preset)
        }
        cachedHeroSummary = PopupHeroMediaStore.summary(activity)
    }

    private fun slotLabel(slot: PopupHeroMediaStore.Slot): String = when (slot) {
        PopupHeroMediaStore.Slot.FULL -> activity.getString(R.string.main_slot_full)
        PopupHeroMediaStore.Slot.EARBUDS -> activity.getString(R.string.main_slot_earbuds)
        PopupHeroMediaStore.Slot.CASE -> activity.getString(R.string.main_slot_case)
    }

    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_NOTIFY_PERM = 0x4502
    }
}
