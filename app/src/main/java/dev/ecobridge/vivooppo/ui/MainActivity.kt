package dev.ecobridge.vivooppo.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.ecobridge.vivooppo.ipc.BridgeAction
import dev.ecobridge.vivooppo.ipc.BridgeClient
import dev.ecobridge.vivooppo.ipc.BridgeControl
import dev.ecobridge.vivooppo.ipc.BridgeSettings
import dev.ecobridge.vivooppo.ipc.BridgeState
import dev.ecobridge.vivooppo.protocol.NoiseMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Configuration, live state and bounded protocol diagnostics for the module. */
class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var currentState: BridgeState? = null

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var macInput: EditText
    private lateinit var matchByName: CheckBox
    private lateinit var verbose: CheckBox
    private lateinit var enabled: CheckBox
    private lateinit var connectionPopupSwitch: Switch
    private lateinit var popupHeroStatus: TextView
    private lateinit var popupPermStatus: TextView
    private var suppressPopupSwitchCallback = false
    private var loadedSettings = BridgeSettings()

    private val refresh = object : Runnable {
        override fun run() {
            refreshLiveViews()
            handler.postDelayed(this, 800L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadedSettings = BridgeClient.getSettings(this)
        setContentView(buildContent())
        populateSettings()
    }

    override fun onResume() {
        super.onResume()
        ConnectionPopupController.setAppInForeground(true)
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    override fun onPause() {
        ConnectionPopupController.setAppInForeground(false)
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun buildContent(): ScrollView {
        val pad = dp(18)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        container.addView(title("VivoOppoBridge · Enco X3"))
        container.addView(body(
            "在临时 Root + LSPosed 环境中，由蓝牙进程维护 OPPO 私有 RFCOMM 会话，" +
                "并把电量、降噪与低延迟状态桥接到 OriginOS。音频仍走系统 A2DP/HFP。",
        ))

        container.addView(section("当前状态"))
        statusView = TextView(this).apply { textSize = 15f; setTextIsSelectable(true) }
        container.addView(statusView)

        connectionPopupSwitch = Switch(this).apply {
            textSize = 15f
            setPadding(0, dp(10), 0, dp(4))
            setOnCheckedChangeListener { _, isChecked ->
                if (suppressPopupSwitchCallback) return@setOnCheckedChangeListener
                applyConnectionPopupToggle(isChecked)
            }
        }
        container.addView(connectionPopupSwitch, fullWidth(top = 6))

        container.addView(section("耳机控制（经蓝牙桥发送）"))
        container.addView(buttonRow(
            "降噪" to { send(BridgeAction.SET_NOISE, NoiseMode.ANC.vivoWireValue) },
            "关闭" to { send(BridgeAction.SET_NOISE, NoiseMode.OFF.vivoWireValue) },
            "通透" to { send(BridgeAction.SET_NOISE, NoiseMode.TRANSPARENCY.vivoWireValue) },
        ))
        container.addView(buttonRow(
            "空间：关" to { send(BridgeAction.SET_SPATIAL, 0) },
            "固定" to { send(BridgeAction.SET_SPATIAL, 1) },
            "头动" to { send(BridgeAction.SET_SPATIAL, 2) },
        ))
        container.addView(body("空间音频 0x0422 与低延迟 0x0403 来自工程参考资料，尚需 Enco X3 真机逐字节确认；未确认时请只把它当作诊断按钮。"))
        container.addView(buttonRow(
            "低延迟：开" to { send(BridgeAction.SET_GAME, 1) },
            "低延迟：关" to { send(BridgeAction.SET_GAME, 0) },
            "重新查询" to { send(BridgeAction.REFRESH, 0) },
        ))
        container.addView(Button(this).apply {
            text = "重新连接并抢回耳机控制"
            setOnClickListener { send(BridgeAction.RECONNECT, 0) }
        }, fullWidth(top = 12))

        container.addView(section("目标与作用域"))
        container.addView(body("目标 MAC（留空按名称匹配）："))
        macInput = EditText(this).apply {
            hint = "AA:BB:CC:DD:EE:FF（可留空）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            isSingleLine = true
        }
        container.addView(macInput)
        matchByName = CheckBox(this).apply { text = "未填 MAC 时按设备名称匹配 Enco X3（排除 X3i/X3s）" }
        container.addView(matchByName)
        verbose = CheckBox(this).apply { text = "记录详细协议收发日志（仅十六进制帧与状态）" }
        container.addView(verbose)
        enabled = CheckBox(this).apply { text = "启用蓝牙桥会话" }
        container.addView(enabled)

        popupHeroStatus = TextView(this).apply { textSize = 12.5f }
        container.addView(popupHeroStatus, fullWidth(top = 4))
        popupPermStatus = TextView(this).apply { textSize = 12.5f }
        container.addView(popupPermStatus, fullWidth(top = 2))
        container.addView(buttonRow(
            "预览弹窗" to { ConnectionPopupController.preview(this@MainActivity, currentState) },
            "导入双耳" to { openHeroMediaPicker(PopupHeroMediaStore.Slot.EARBUDS, REQ_PICK_EARBUDS_MEDIA) },
            "导入充电盒" to { openHeroMediaPicker(PopupHeroMediaStore.Slot.CASE, REQ_PICK_CASE_MEDIA) },
        ))
        container.addView(buttonRow(
            "导入整幅" to { openHeroMediaPicker(PopupHeroMediaStore.Slot.FULL, REQ_PICK_FULL_MEDIA) },
            "导入视频配置" to { openConfigSlotChooser() },
            "恢复默认" to { clearHeroImage() },
        ))
        container.addView(buttonRow(
            "悬浮窗权限" to { openOverlayPermission() },
            "通知权限" to { requestNotificationPermission() },
        ))
        container.addView(body("支持导入你自己的透明 PNG / WebP / GIF、MP4/WebM 视频，或自包含 .glb / .vfxms 3D 模型（图片上限 12MB，视频/模型上限 24MB，支持拖动旋转）；可选导入欢律风格 JSON 视频配置（上限 256KB）。仅存于应用私有目录，不会进入仓库。"))

        val save = Button(this).apply {
            text = "保存配置"
            setOnClickListener {
                val mac = macInput.text.toString().trim().uppercase()
                if (mac.isNotEmpty() && !mac.matches(Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$"))) {
                    Toast.makeText(this@MainActivity, "MAC 格式无效", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val next = loadedSettings.copy(
                    targetMac = mac,
                    matchByName = matchByName.isChecked,
                    verboseLogging = verbose.isChecked,
                    enabled = enabled.isChecked,
                    connectionPopupEnabled = connectionPopupSwitch.isChecked,
                )
                if (BridgeClient.saveSettings(this@MainActivity, next)) {
                    loadedSettings = next
                    Toast.makeText(this@MainActivity, "已保存；请断开并重连耳机", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "保存失败：Provider 不可用", Toast.LENGTH_SHORT).show()
                }
            }
        }
        container.addView(save, fullWidth(top = 14))
        container.addView(body("LSPosed 作用域：com.android.bluetooth、com.vivo.connbase.connectcenter、com.android.vivo.tws.vivotws、com.android.settings。首次启用或系统更新后建议重启手机。"))

        container.addView(section("最近日志"))
        logView = TextView(this).apply {
            textSize = 11.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        container.addView(logView)
        container.addView(Button(this).apply {
            text = "清空日志"
            setOnClickListener {
                BridgeClient.clearLogs(this@MainActivity)
                refreshLiveViews()
            }
        })

        return ScrollView(this).apply { addView(container) }
    }

    private fun populateSettings() {
        macInput.setText(loadedSettings.targetMac)
        matchByName.isChecked = loadedSettings.matchByName
        verbose.isChecked = loadedSettings.verboseLogging
        enabled.isChecked = loadedSettings.enabled
        updatePopupSwitchUi(loadedSettings.connectionPopupEnabled)
    }

    private fun updatePopupSwitchUi(popupEnabled: Boolean) {
        suppressPopupSwitchCallback = true
        connectionPopupSwitch.isChecked = popupEnabled
        connectionPopupSwitch.text = if (popupEnabled) {
            "连接弹窗：已开启"
        } else {
            "连接弹窗：已关闭（不再自动弹出）"
        }
        suppressPopupSwitchCallback = false
    }

    private fun applyConnectionPopupToggle(popupEnabled: Boolean) {
        val previous = loadedSettings
        val next = previous.copy(connectionPopupEnabled = popupEnabled)
        if (BridgeClient.saveSettings(this, next)) {
            loadedSettings = next
            updatePopupSwitchUi(popupEnabled)
            if (!popupEnabled) {
                ConnectionPopupController.cancelPending(this)
            }
            Toast.makeText(
                this,
                if (popupEnabled) "已开启连接弹窗" else "已关闭连接弹窗（立即生效）",
                Toast.LENGTH_SHORT,
            ).show()
        } else {
            updatePopupSwitchUi(previous.connectionPopupEnabled)
            Toast.makeText(this, "保存失败：Provider 不可用", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "无法打开悬浮窗设置页面", Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun openHeroMediaPicker(slot: PopupHeroMediaStore.Slot, requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf("image/*", "video/mp4", "video/webm", "model/gltf-binary", "application/octet-stream"),
            )
        }
        runCatching { startActivityForResult(intent, requestCode) }.onFailure {
            Toast.makeText(this, "无法打开系统文件选择器 (${slotLabel(slot)})", Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearHeroImage() {
        if (PopupHeroMediaStore.clearAll(this)) {
            Toast.makeText(this, "已清除自定义素材并恢复默认", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "清理素材失败", Toast.LENGTH_SHORT).show()
        }
        refreshLiveViews()
    }

    @Suppress("DEPRECATION")
    private fun openConfigSlotChooser() {
        val slots = arrayOf(
            PopupHeroMediaStore.Slot.FULL to "整幅（推荐）",
            PopupHeroMediaStore.Slot.EARBUDS to "双耳",
            PopupHeroMediaStore.Slot.CASE to "充电盒",
        )
        AlertDialog.Builder(this)
            .setTitle("选择视频配置对应的槽位")
            .setItems(slots.map { it.second }.toTypedArray()) { _, which ->
                val slot = slots[which].first
                val reqCode = when (slot) {
                    PopupHeroMediaStore.Slot.FULL -> REQ_PICK_FULL_CONFIG
                    PopupHeroMediaStore.Slot.EARBUDS -> REQ_PICK_EARBUDS_CONFIG
                    PopupHeroMediaStore.Slot.CASE -> REQ_PICK_CASE_CONFIG
                }
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
                }
                runCatching { startActivityForResult(intent, reqCode) }.onFailure {
                    Toast.makeText(this, "无法打开系统文件选择器 (${slotLabel(slot)}配置)", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val configSlot = when (requestCode) {
            REQ_PICK_FULL_CONFIG -> PopupHeroMediaStore.Slot.FULL
            REQ_PICK_EARBUDS_CONFIG -> PopupHeroMediaStore.Slot.EARBUDS
            REQ_PICK_CASE_CONFIG -> PopupHeroMediaStore.Slot.CASE
            else -> null
        }
        if (configSlot != null) {
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            PopupHeroMediaStore.importConfigFromUri(this, configSlot, uri)
                .onSuccess { cfg ->
                    val seg = cfg.preferredSegment()
                    val detail = if (seg?.hasExplicitTimeline == true) {
                        "start=${seg.startTimeMs}ms, loop=${seg.loopTimeMs ?: "hold"}ms, end=${seg.endTimeMs ?: "EOF"}ms"
                    } else {
                        "整段循环"
                    }
                    Toast.makeText(this, "已导入${slotLabel(configSlot)}视频配置（$detail）", Toast.LENGTH_SHORT).show()
                    refreshLiveViews()
                }
                .onFailure {
                    Toast.makeText(this, "配置导入失败：${it.message ?: it.javaClass.simpleName}", Toast.LENGTH_SHORT).show()
                }
            return
        }
        val slot = when (requestCode) {
            REQ_PICK_FULL_MEDIA -> PopupHeroMediaStore.Slot.FULL
            REQ_PICK_EARBUDS_MEDIA -> PopupHeroMediaStore.Slot.EARBUDS
            REQ_PICK_CASE_MEDIA -> PopupHeroMediaStore.Slot.CASE
            else -> return
        }
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        PopupHeroMediaStore.importFromUri(this, slot, uri)
            .onSuccess { kind ->
                val label = when (kind) {
                    PopupHeroMediaStore.MediaKind.MODEL -> "3D 模型"
                    PopupHeroMediaStore.MediaKind.VIDEO -> "视频"
                    PopupHeroMediaStore.MediaKind.IMAGE -> "图片/动图"
                }
                Toast.makeText(this, "已导入${slotLabel(slot)}$label，点「预览弹窗」查看", Toast.LENGTH_SHORT).show()
                refreshLiveViews()
            }
            .onFailure {
                Toast.makeText(this, "导入失败：${it.message ?: it.javaClass.simpleName}", Toast.LENGTH_SHORT).show()
            }
    }

    private fun slotLabel(slot: PopupHeroMediaStore.Slot): String = when (slot) {
        PopupHeroMediaStore.Slot.FULL -> "整幅"
        PopupHeroMediaStore.Slot.EARBUDS -> "双耳"
        PopupHeroMediaStore.Slot.CASE -> "充电盒"
    }

    private fun requestNotificationPermission() {
        if (!ConnectionPopupController.hasNotificationPermission(this)) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0x4502)
            return
        }
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "通知权限已开启或系统页面不可用", Toast.LENGTH_SHORT).show()
        }
    }

    private fun send(action: BridgeAction, value: Int) {
        val state = currentState
        if (state == null || state.mac.isBlank()) {
            Toast.makeText(this, "尚无目标耳机；请先连接一次 OPPO Enco X3", Toast.LENGTH_SHORT).show()
            return
        }
        if (action != BridgeAction.RECONNECT && !state.connected) {
            Toast.makeText(this, "蓝牙桥当前未连接；请确认耳机已连接且作用域已启用", Toast.LENGTH_SHORT).show()
            return
        }
        val accepted = BridgeClient.enqueueControl(
            this,
            BridgeControl(mac = state.mac, action = action, value = value),
        )
        Toast.makeText(
            this,
            if (accepted) {
                if (action == BridgeAction.RECONNECT) "已请求重新占用耳机控制通道"
                else "已排队：${action.name}，等待耳机状态回读"
            } else "控制未接受",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun refreshLiveViews() {
        val state = BridgeClient.getState(this)
        currentState = state
        val overlayOk = if (ConnectionPopupController.hasOverlayPermission(this)) "已开启" else "未开启"
        val notifyOk = if (ConnectionPopupController.hasNotificationPermission(this)) "已开启" else "未开启"
        popupPermStatus.text = "弹窗权限：悬浮窗 $overlayOk · 通知降级 $notifyOk"
        popupHeroStatus.text = "弹窗主视觉：${PopupHeroMediaStore.summary(this)}"
        statusView.text = if (state == null) {
            "尚无蓝牙桥状态。请启用模块与作用域，重启后连接 OPPO Enco X3。"
        } else {
            val noise = when (state.noiseMode) {
                NoiseMode.ANC -> "降噪"
                NoiseMode.OFF -> "关闭"
                NoiseMode.TRANSPARENCY -> "通透"
                null -> "未读到"
            }
            val game = when (state.gameModeEnabled) {
                true -> "开"
                false -> "关"
                null -> "未读到"
            }
            val updated = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(state.updatedAt))
            buildString {
                appendLine("桥接：${if (state.connected) "已连接" else "未连接"}（${state.transport}）")
                appendLine("设备：${state.name.ifBlank { "OPPO Enco X3" }}  ${state.mac}")
                appendLine("电量：左 ${pct(state.leftBattery)}  右 ${pct(state.rightBattery)}  盒 ${pct(state.caseBattery)}  充电位 0x${"%02X".format(state.chargingFlags)}")
                appendLine("降噪：$noise  空间：${state.spatialAudioMode}  低延迟：$game")
                append("更新时间：$updated")
            }
        }
        val rows = BridgeClient.logs(this).takeLast(14)
        logView.text = if (rows.isEmpty()) "暂无日志" else rows.joinToString("\n") { (time, pair) ->
            val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(time))
            "$stamp [${pair.first}] ${pair.second}"
        }
    }

    private fun pct(value: Int): String = if (value in 0..100) "$value%" else "--"

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        textSize = 21f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun section(text: String) = TextView(this).apply {
        this.text = text
        textSize = 17f
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(22), 0, dp(6))
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setPadding(0, dp(4), 0, dp(6))
    }

    private fun buttonRow(vararg spec: Pair<String, () -> Unit>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            spec.forEach { (label, action) ->
                addView(Button(this@MainActivity).apply {
                    text = label
                    maxLines = 1
                    isAllCaps = false
                    setOnClickListener { action() }
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
            }
        }

    private fun fullWidth(top: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { topMargin = dp(top) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_PICK_FULL_MEDIA = 0x4503
        private const val REQ_PICK_EARBUDS_MEDIA = 0x4504
        private const val REQ_PICK_CASE_MEDIA = 0x4505
        private const val REQ_PICK_FULL_CONFIG = 0x4506
        private const val REQ_PICK_EARBUDS_CONFIG = 0x4507
        private const val REQ_PICK_CASE_CONFIG = 0x4508
    }
}
