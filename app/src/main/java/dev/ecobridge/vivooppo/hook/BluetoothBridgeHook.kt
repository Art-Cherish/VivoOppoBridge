package dev.ecobridge.vivooppo.hook

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.ecobridge.vivooppo.config.BridgeConfig
import dev.ecobridge.vivooppo.ipc.BridgeAction
import dev.ecobridge.vivooppo.ipc.BridgeClient
import dev.ecobridge.vivooppo.ipc.BridgeControl
import dev.ecobridge.vivooppo.ipc.BridgeProvider
import dev.ecobridge.vivooppo.ipc.BridgeSettings
import dev.ecobridge.vivooppo.ipc.BridgeState
import dev.ecobridge.vivooppo.protocol.BridgeSession
import dev.ecobridge.vivooppo.protocol.EarbudSnapshot
import dev.ecobridge.vivooppo.protocol.GaiaOppoCodec
import dev.ecobridge.vivooppo.protocol.NoiseMode
import org.json.JSONObject

/**
 * Owns the single OPPO RFCOMM control channel in com.android.bluetooth. Audio continues to use
 * Android A2DP/HFP; only the private status/control socket is opened here. Normalized snapshots
 * are published through BridgeProvider so UI/ConnectCenter hooks never parse vendor frames.
 */
@SuppressLint("MissingPermission")
object BluetoothBridgeHook {
    private const val TAG = "BT"
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var app: Context? = null
    @Volatile private var receiver: BroadcastReceiver? = null
    @Volatile private var activeThread: ConnectionThread? = null
    @Volatile private var activeSession: BridgeSession? = null
    @Volatile private var activeMac: String? = null
    private var setupAttempt = 0
    @Volatile private var pendingClassLoader: ClassLoader? = null
    @Volatile private var lastKnownMac: String? = null
    private var reconnectToken: Long = 0L
    @Volatile private var reconnectMac: String? = null
    @Volatile private var reconnectUntil: Long = 0L

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        BridgeLog.info(TAG, "Bluetooth hook loading")
        pendingClassLoader = lpparam.classLoader
        main.postDelayed({ trySetup() }, 1200L)
    }

    private fun trySetup() {
        val ctx = RuntimeSupport.currentApplication()
        if (ctx == null) {
            if (++setupAttempt <= 8) main.postDelayed({ trySetup() }, 800L)
            else BridgeLog.warn(TAG, "currentApplication unavailable; Bluetooth hook inactive")
            return
        }
        if (receiver != null) return
        app = ctx.applicationContext
        BridgeLog.bind(ctx)
        pendingClassLoader?.let { loader ->
            pendingClassLoader = null
            runCatching { VivoBatteryHelperBridge.install(loader) }
                .onFailure { BridgeLog.warn(TAG, "VivoBatteryHelper bridge install failed", it) }
        }
        registerReceiver(ctx)
        BridgeLog.info(TAG, "Bluetooth hook ready")
        scanConnectedProfiles()
        drainPendingControls(null)
    }

    private fun registerReceiver(context: Context) {
        val rec = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                runCatching { onBroadcast(ctx, intent) }
                    .onFailure { BridgeLog.warn(TAG, "broadcast handler failed", it) }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BridgeProvider.ACTION_CONTROL)
            addAction(BridgeProvider.ACTION_RECONFIGURE)
        }
        try {
            context.registerReceiver(rec, filter, null, main, Context.RECEIVER_EXPORTED)
            receiver = rec
        } catch (t: Throwable) {
            BridgeLog.warn(TAG, "registerReceiver failed", t)
        }
    }

    private fun onBroadcast(context: Context, intent: Intent) {
        val action = intent.action ?: return
        when (action) {
            BridgeProvider.ACTION_CONTROL -> {
                val id = runCatching { JSONObject(intent.getStringExtra("control_json") ?: "") }
                    .getOrNull()?.optString("id")
                if (!id.isNullOrEmpty()) drainPendingControls(id)
            }
            BridgeProvider.ACTION_RECONFIGURE -> {
                val settings = BridgeClient.getSettings(context)
                BridgeLog.info(TAG, "settings changed enabled=${settings.enabled} target=${settings.targetMac}")
                if (!settings.enabled) {
                    cancelReconnectWindow()
                    stopActive("disabled")
                }
                else if (activeThread == null) scanConnectedProfiles()
            }
            BluetoothAdapter.ACTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                if (state == BluetoothAdapter.STATE_OFF) {
                    cancelReconnectWindow()
                    stopActive("bluetooth off")
                }
                if (state == BluetoothAdapter.STATE_ON) main.postDelayed({ scanConnectedProfiles() }, 800L)
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                val device = intent.bluetoothDevice() ?: return
                BridgeLog.info(TAG, "ACL connected ${device.address}")
                maybeStart(device)
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val device = intent.bluetoothDevice() ?: return
                if (device.address.equals(activeMac, ignoreCase = true)) {
                    BridgeLog.info(TAG, "ACL disconnected ${device.address}")
                    stopActive("acl disconnected")
                }
            }
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                val device = intent.bluetoothDevice() ?: return
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                if (state == BluetoothProfile.STATE_CONNECTED) maybeStart(device)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.bluetoothDevice(): BluetoothDevice? =
        getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

    @Suppress("DEPRECATION")
    private fun scanConnectedProfiles() {
        val ctx = app ?: return
        val settings = BridgeClient.getSettings(ctx)
        if (!settings.enabled) return
        val connected = HashSet<String>()
        val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter
        if (manager != null && adapter != null) {
            runCatching {
                val method = manager.javaClass.getMethod("getConnectedDevices", Int::class.javaPrimitiveType)
                for (profile in listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP)) {
                    @Suppress("UNCHECKED_CAST")
                    val devices = method.invoke(manager, profile) as? List<BluetoothDevice> ?: emptyList()
                    devices.forEach { connected += it.address.uppercase() }
                }
            }.onFailure { BridgeLog.warn(TAG, "getConnectedDevices unavailable", it) }
            val bonded = runCatching { adapter.bondedDevices }.getOrNull().orEmpty()
            for (device in bonded) {
                if (device.address.uppercase() !in connected) continue
                maybeStart(device)
            }
        }
    }

    @Synchronized
    private fun maybeStart(device: BluetoothDevice) {
        val ctx = app ?: return
        val settings = BridgeClient.getSettings(ctx)
        if (!settings.enabled) return
        if (!BridgeConfig.isTargetEncoDevice(device, null, settings)) return
        val mac = device.address.uppercase()
        if (activeThread?.isAlive == true && activeMac == mac) return
        stopActiveLocked("replace session")
        val token = reconnectToken.takeIf {
            reconnectMac == mac && SystemClock.elapsedRealtime() < reconnectUntil
        }
        startSessionLocked(ctx, device, mac, settings, token)
    }

    private fun startSessionLocked(
        context: Context,
        device: BluetoothDevice,
        mac: String,
        settings: BridgeSettings,
        reclaimToken: Long?,
    ) {
        val thread = ConnectionThread(context, device, mac, settings, reclaimToken)
        activeThread = thread
        activeMac = mac
        lastKnownMac = mac
        thread.start()
    }

    private class ConnectionThread(
        private val context: Context,
        private val device: BluetoothDevice,
        val mac: String,
        private val settings: BridgeSettings,
        val reclaimToken: Long?,
    ) : Thread("VivoOppoBridge-RFCOMM-${device.address}") {
        @Volatile var stopped = false
        @Volatile var everConnected = false
        val displayName: String = runCatching { device.name }.getOrNull().orEmpty()
        @Volatile private var socket: BluetoothSocket? = null
        private var finalTransport = "DISCONNECTED"

        fun stop(reason: String) {
            if (stopped) return
            stopped = true
            BridgeLog.info(TAG, "Stopping session $mac: $reason")
            runCatching { socket?.close() }
            interrupt()
        }

        override fun run() {
            val ctx = app ?: return
            finalTransport = "CONNECTING"
            publish(ctx, null, false, "CONNECTING")
            try {
                val candidate = device.createRfcommSocketToServiceRecord(BridgeConfig.OPPO_RFCOMM_UUID)
                socket = candidate
                val timeout = Runnable {
                    if (!stopped) {
                        BridgeLog.warn(TAG, "RFCOMM connect timeout $mac")
                        runCatching { candidate.close() }
                    }
                }
                main.postDelayed(timeout, CONNECT_TIMEOUT_MS)
                try {
                    candidate.connect()
                } finally {
                    main.removeCallbacks(timeout)
                }
                if (stopped) return
                everConnected = true

                val output = candidate.outputStream
                val writeLock = Any()
                val session = BridgeSession(
                    oppoWriter = { frame ->
                        synchronized(writeLock) {
                            output.write(frame)
                            output.flush()
                        }
                    },
                    onStateChanged = { snapshot ->
                        publish(ctx, snapshot, connected = true, transport = "CONNECTED")
                    },
                    logger = { message ->
                        if (settings.verboseLogging) BridgeLog.info("$TAG-Protocol", message)
                    },
                )
                synchronized(this@BluetoothBridgeHook) {
                    if (stopped || activeThread !== this) return
                    activeSession = session
                }
                onSessionReady(this)
                finalTransport = "CONNECTED"
                publish(ctx, session.snapshot(), connected = true, transport = "CONNECTED")
                session.begin()
                drainPendingControls(null)
                BridgeLog.info(TAG, "OPPO RFCOMM connected $mac")

                val input = candidate.inputStream
                val buffer = ByteArray(1024)
                while (!stopped) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    session.handleOppoRx(buffer.copyOf(count))
                }
                if (!stopped) finalTransport = "EOF"
            } catch (t: Throwable) {
                if (!stopped) {
                    finalTransport = "ERROR"
                    BridgeLog.warn(TAG, "RFCOMM session failed for $mac", t)
                    publish(ctx, null, false, "ERROR")
                }
            } finally {
                runCatching { socket?.close() }
                onThreadFinished(this, ctx, finalTransport)
            }
        }
    }

    @Synchronized
    private fun stopActive(reason: String) = stopActiveLocked(reason)

    private fun stopActiveLocked(reason: String) {
        val thread = activeThread
        activeThread = null
        activeSession = null
        val mac = activeMac
        activeMac = null
        thread?.stop(reason)
        if (mac != null) {
            app?.let { publish(it, null, false, "DISCONNECTED", macOverride = mac) }
        }
    }

    @Synchronized
    private fun onThreadFinished(thread: ConnectionThread, context: Context, transport: String) {
        if (activeThread !== thread) return
        val mac = activeMac ?: thread.mac
        val reclaim = thread.reclaimToken
        val shouldRetry = !thread.everConnected && reclaim != null &&
            reclaim == reconnectToken && reconnectMac == mac &&
            SystemClock.elapsedRealtime() < reconnectUntil
        activeThread = null
        activeSession = null
        activeMac = null
        publish(context, null, false, transport, macOverride = mac)
        val retryToken = if (shouldRetry) reclaim else null
        if (retryToken != null) {
            BridgeLog.info(TAG, "manual reconnect retry queued for $mac after $transport")
            main.postDelayed({ retryReconnect(retryToken, mac) }, RECONNECT_RETRY_DELAY_MS)
        }
    }

    /**
     * Manual reclaim from ConnectCenter's Connect button. A2DP/HFP can remain connected when
     * HeyMelody steals the private RFCOMM socket, so the normal connection broadcasts never fire.
     * Keep a short retry window while the original observer reconnects profiles.
     */
    @Synchronized
    private fun requestReconnect(mac: String): Boolean {
        val ctx = app ?: return false
        val settings = BridgeClient.getSettings(ctx)
        if (!settings.enabled) return false
        val normalized = mac.trim().uppercase()
        if (normalized.isEmpty()) return false
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return false
        val device = runCatching { adapter.getRemoteDevice(normalized) }.getOrNull() ?: return false
        if (!BridgeConfig.isTargetEncoDevice(device, null, settings)) {
            BridgeLog.warn(TAG, "manual reconnect refused: $normalized is not the configured target")
            return false
        }
        val token = ++reconnectToken
        reconnectMac = normalized
        reconnectUntil = SystemClock.elapsedRealtime() + RECONNECT_WINDOW_MS
        BridgeLog.info(TAG, "manual reconnect requested for $normalized")
        stopActiveLocked("manual reconnect")
        startSessionLocked(ctx, device, normalized, settings, token)
        return true
    }

    @Synchronized
    private fun retryReconnect(token: Long, mac: String) {
        if (token != reconnectToken || reconnectMac != mac ||
            SystemClock.elapsedRealtime() >= reconnectUntil
        ) return
        if (activeThread?.isAlive == true) return
        val ctx = app ?: return
        val settings = BridgeClient.getSettings(ctx)
        if (!settings.enabled) return
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return
        val device = runCatching { adapter.getRemoteDevice(mac) }.getOrNull() ?: return
        if (!BridgeConfig.isTargetEncoDevice(device, null, settings)) return
        BridgeLog.info(TAG, "retrying manual RFCOMM reclaim for $mac")
        startSessionLocked(ctx, device, mac, settings, token)
    }

    @Synchronized
    private fun onSessionReady(thread: ConnectionThread) {
        val token = thread.reclaimToken ?: return
        if (token == reconnectToken && reconnectMac == thread.mac) {
            reconnectUntil = 0L
            reconnectMac = null
            BridgeLog.info(TAG, "manual reconnect succeeded for ${thread.mac}")
        }
    }

    @Synchronized
    private fun cancelReconnectWindow() {
        reconnectToken++
        reconnectMac = null
        reconnectUntil = 0L
    }

    private fun publish(
        context: Context,
        snapshot: EarbudSnapshot?,
        connected: Boolean,
        transport: String,
        macOverride: String? = null,
    ) {
        val snap = snapshot ?: EarbudSnapshot()
        val mac = macOverride ?: activeMac ?: return
        lastKnownMac = mac
        val name = runCatching {
            (app?.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
                ?.adapter?.getRemoteDevice(mac)?.name
        }.getOrNull() ?: activeThread?.displayName?.takeIf { it.isNotBlank() } ?: mac
        val state = BridgeState(
            mac = mac,
            name = name,
            leftBattery = snap.leftBattery,
            rightBattery = snap.rightBattery,
            caseBattery = snap.caseBattery,
            chargingFlags = snap.chargingFlags,
            noiseMode = snap.noiseMode,
            spatialAudioMode = snap.spatialAudioMode,
            gameModeEnabled = snap.gameModeEnabled,
            connected = connected,
            transport = transport,
            updatedAt = System.currentTimeMillis(),
        )
        if (!BridgeClient.publishState(context, state)) {
            BridgeLog.warn(TAG, "state publish failed: provider unavailable")
        }
        // Creates/binds the ConnectCenter tile and publishes propertyChange through vivo's own
        // Bluetooth helper. This must run even before the first battery response (tile creation).
        VivoBatteryHelperBridge.publish(state)
    }

    private fun drainPendingControls(onlyId: String?) {
        val ctx = app ?: return
        val now = System.currentTimeMillis()
        for (control in BridgeClient.takePendingControls(ctx)) {
            if (onlyId != null && control.id != onlyId) continue
            if (now - control.createdAt > BridgeProvider.CONTROL_TTL_MS) {
                BridgeClient.ackControl(ctx, control.id)
                continue
            }
            if (control.action == BridgeAction.RECONNECT) {
                val target = control.mac.trim().uppercase().ifEmpty {
                    lastKnownMac ?: BridgeClient.getState(ctx)?.mac.orEmpty()
                }
                if (target.isNotEmpty() && requestReconnect(target)) {
                    BridgeClient.ackControl(ctx, control.id)
                    BridgeLog.info(TAG, "control accepted RECONNECT target=$target")
                }
                continue
            }
            val session = activeSession ?: continue
            val mac = activeMac ?: continue
            if (control.mac.isNotEmpty() && !control.mac.equals(mac, ignoreCase = true)) continue
            val accepted = runCatching { executeControl(session, control) }.getOrDefault(false)
            if (accepted) {
                BridgeClient.ackControl(ctx, control.id)
                BridgeLog.info(TAG, "control accepted ${control.action} value=${control.value}")
            }
        }
    }

    private fun executeControl(session: BridgeSession, control: BridgeControl): Boolean {
        return when (control.action) {
            BridgeAction.SET_NOISE -> {
                val mode = NoiseMode.fromVivoWire(control.value) ?: return false
                session.requestNoiseMode(mode)
                true
            }
            BridgeAction.SET_SPATIAL -> {
                if (control.value !in 0..2) return false
                session.requestSpatialAudioMode(control.value)
                true
            }
            BridgeAction.SET_GAME -> {
                session.requestGameMode(control.value != 0)
                true
            }
            BridgeAction.REFRESH -> {
                session.requestRefresh()
                true
            }
            BridgeAction.RECONNECT -> false
        }
    }

    private const val CONNECT_TIMEOUT_MS = 10_000L
    private const val RECONNECT_WINDOW_MS = 25_000L
    private const val RECONNECT_RETRY_DELAY_MS = 800L
}
