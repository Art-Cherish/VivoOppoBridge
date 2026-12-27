package dev.ecobridge.vivooppo.ui

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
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
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    override fun onPause() {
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

        container.addView(section("耳机控制（经蓝牙桥发送）"))
        container.addView(buttonRow(
            "降噪" to { send(BridgeAction.SET_NOISE, NoiseMode.ANC.vivoWireValue) },
            "关闭" to { send(BridgeAction.SET_NOISE, NoiseMode.OFF.vivoWireValue) },
            "通透" to { send(BridgeAction.SET_NOISE, NoiseMode.TRANSPARENCY.vivoWireValue) },
        ))
        container.addView(buttonRow(
            "空间音频：关闭" to { send(BridgeAction.SET_SPATIAL, 0) },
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
}
