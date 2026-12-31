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
import dev.ecobridge.vivooppo.ipc.A2dpCodecConstants
import dev.ecobridge.vivooppo.ipc.A2dpCodecRequest
import dev.ecobridge.vivooppo.ipc.A2dpCodecSnapshot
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
    private val audioProfiles = AudioProfileTracker()
    private val disconnectChecks = HashMap<String, Runnable>()
    private var watchdogScheduled = false
    private var classLoaderRef: ClassLoader? = null
    @Volatile private var lastCodecSnapshot: A2dpCodecSnapshot? = null
    @Volatile private var lastSnapshot: EarbudSnapshot = EarbudSnapshot()
    @Volatile private var spatialFlowToken: Long = 0L
    @Volatile private var pendingPostReconnectSpatialMode: Int? = null

    private val watchdogRunnable = object : Runnable {
        override fun run() {
            watchdogScheduled = false
            runCatching { reconcileConnectionState("watchdog") }
                .onFailure { BridgeLog.warn(TAG, "watchdog reconcile failed", it) }
            scheduleWatchdogIfNeeded()
        }
    }

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        BridgeLog.info(TAG, "Bluetooth hook loading")
        pendingClassLoader = lpparam.classLoader
        classLoaderRef = lpparam.classLoader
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
            addAction(BluetoothA2dpController.ACTION_CODEC_CONFIG_CHANGED)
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
                    disconnectTrackedDevices("disabled")
                } else {
                    scanConnectedProfiles()
                }
            }
            BluetoothAdapter.ACTION_STATE_CHANGED -> {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) {
                    cancelReconnectWindow()
                    audioProfiles.clear()
                    clearDisconnectChecks()
                    disconnectTrackedDevices(if (state == BluetoothAdapter.STATE_TURNING_OFF) "bluetooth turning off" else "bluetooth off")
                }
                if (state == BluetoothAdapter.STATE_ON) main.postDelayed({ scanConnectedProfiles() }, 800L)
            }
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                val device = intent.bluetoothDevice() ?: return
                BridgeLog.info(TAG, "ACL connected ${device.address}")
                disconnectChecks.remove(AudioProfileTracker.normalize(device.address))?.let(main::removeCallbacks)
                maybeStart(device)
            }
            BluetoothA2dpController.ACTION_CODEC_CONFIG_CHANGED -> {
                val device = intent.bluetoothDevice() ?: return
                val mac = AudioProfileTracker.normalize(device.address) ?: return
                if (!AudioProfileTracker.matchesDisconnectCandidate(mac, activeMac, lastKnownMac, BridgeClient.getState(context)?.mac)) {
                    return
                }
                val rawStatus = runCatching {
                    intent.extras?.get(BluetoothA2dpController.EXTRA_CODEC_STATUS)
                }.getOrNull()
                val snap = BluetoothA2dpController.parseCodecStatus(rawStatus)
                    ?: BluetoothA2dpController.readCodecSnapshot(classLoaderRef, device)
                    ?: return
                lastCodecSnapshot = snap
                BridgeLog.info(TAG, "A2DP codec changed: ${snap.summaryShort()}")
                if (activeMac == mac) {
                    publish(context, lastSnapshot, connected = true, transport = "CONNECTED", macOverride = mac)
                }
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val device = intent.bluetoothDevice() ?: return
                val mac = AudioProfileTracker.normalize(device.address) ?: return
                val persisted = BridgeClient.getState(context)?.takeIf { it.connected }?.mac
                val hasRecord = VivoBatteryHelperBridge.hasRecord(mac) && BridgeConfig.isConfirmedMac(mac)
                if (hasRecord || AudioProfileTracker.matchesDisconnectCandidate(mac, activeMac, lastKnownMac, persisted)) {
                    BridgeLog.info(TAG, "ACL disconnected $mac")
                    finishDisconnect(mac, "acl disconnected")
                }
            }
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                val device = intent.bluetoothDevice() ?: return
                val mac = AudioProfileTracker.normalize(device.address) ?: return
                val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                val profile = if (action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) {
                    AudioProfileTracker.Profile.A2DP
                } else {
                    AudioProfileTracker.Profile.HEADSET
                }
                when (state) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        disconnectChecks.remove(mac)?.let(main::removeCallbacks)
                        audioProfiles.update(mac, profile, connected = true)
                        if (profile == AudioProfileTracker.Profile.A2DP) {
                            BluetoothA2dpController.readCodecSnapshot(classLoaderRef, device)?.let { snap ->
                                lastCodecSnapshot = snap
                                if (activeMac == mac) {
                                    publish(context, lastSnapshot, connected = true, transport = "CONNECTED", macOverride = mac)
                                }
                            }
                        }
                        maybeStart(device)
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        audioProfiles.update(mac, profile, connected = false)
                        val persisted = BridgeClient.getState(context)?.takeIf { it.connected }?.mac
                        val tracked = (VivoBatteryHelperBridge.hasRecord(mac) && BridgeConfig.isConfirmedMac(mac)) ||
                            AudioProfileTracker.matchesDisconnectCandidate(mac, activeMac, lastKnownMac, persisted)
                        if (!tracked) return
                        if (audioProfiles.bothDisconnected(mac)) {
                            BridgeLog.info(TAG, "Both A2DP/HFP disconnected for $mac")
                            finishDisconnect(mac, "profiles disconnected")
                        } else if (audioProfiles.shouldVerifyRemainingProfile(mac, profile)) {
                            verifyRemainingProfile(context, device, audioProfiles.otherProfile(profile))
                        }
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.bluetoothDevice(): BluetoothDevice? =
        getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)

    @Suppress("DEPRECATION")
    private fun queryConnectedProfileMacs(ctx: Context): Pair<Boolean, Set<String>> {
        val connected = HashSet<String>()
        var queriedAny = false
        val loader = classLoaderRef
        if (loader != null) {
            for ((clsName, getter) in listOf(
                "com.android.bluetooth.hfp.HeadsetService" to "getHeadsetService",
                "com.android.bluetooth.a2dp.A2dpService" to "getA2dpService",
            )) {
                runCatching {
                    val svc = loader.loadClass(clsName).getMethod(getter).invoke(null) ?: return@runCatching
                    @Suppress("UNCHECKED_CAST")
                    val devices = svc.javaClass.getMethod("getConnectedDevices").invoke(svc) as? List<BluetoothDevice>
                    if (devices != null) {
                        queriedAny = true
                        devices.forEach { d -> AudioProfileTracker.normalize(d.address)?.let(connected::add) }
                    }
                }
            }
        }
        val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter
        if (!queriedAny && adapter != null) {
            val bonded = runCatching { adapter.bondedDevices }.getOrNull().orEmpty()
            var anyAclProbe = false
            for (device in bonded) {
                val isConn = runCatching {
                    device.javaClass.getMethod("isConnected").invoke(device) as? Boolean
                }.getOrNull()
                if (isConn != null) {
                    anyAclProbe = true
                    if (isConn) AudioProfileTracker.normalize(device.address)?.let(connected::add)
                }
            }
            if (anyAclProbe) queriedAny = true
        }
        return queriedAny to connected
    }

    @Suppress("DEPRECATION")
    private fun scanConnectedProfiles() {
        val ctx = app ?: return
        val settings = BridgeClient.getSettings(ctx)
        if (!settings.enabled) {
            disconnectTrackedDevices("disabled")
            return
        }
        val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = manager?.adapter ?: return
        val (queried, connected) = queryConnectedProfileMacs(ctx)
        if (queried) {
            val persisted = BridgeClient.getState(ctx)?.takeIf { it.connected }?.mac
            val stale = AudioProfileTracker.staleConnectedMac(activeMac, persisted, connected)
            if (stale != null) {
                BridgeLog.info(TAG, "Profile scan found stale connected state for $stale; disconnecting")
                finishDisconnect(stale, "profile scan disconnected")
            } else if (lastKnownMac != null &&
                AudioProfileTracker.normalize(lastKnownMac) !in connected &&
                VivoBatteryHelperBridge.hasRecord(lastKnownMac!!)
            ) {
                finishDisconnect(lastKnownMac!!, "stale record cleanup")
            }
        }
        val bonded = runCatching { adapter.bondedDevices }.getOrNull().orEmpty()
        for (device in bonded) {
            if (device.address.uppercase() !in connected) continue
            maybeStart(device)
        }
        scheduleWatchdogIfNeeded()
    }

    private fun verifyRemainingProfile(
        context: Context,
        device: BluetoothDevice,
        other: AudioProfileTracker.Profile,
    ) {
        val mac = AudioProfileTracker.normalize(device.address) ?: return
        if (disconnectChecks.containsKey(mac)) return
        val check = Runnable {
            disconnectChecks.remove(mac)
            val (queried, connected) = queryConnectedProfileMacs(context)
            val aclConnected = runCatching {
                device.javaClass.getMethod("isConnected").invoke(device) as? Boolean
            }.getOrNull()
            if (aclConnected == false || (queried && mac !in connected)) {
                BridgeLog.info(TAG, "Verified disconnect for $mac (other=$other acl=$aclConnected queried=$queried)")
                finishDisconnect(mac, "remaining profile disconnected")
            }
        }
        disconnectChecks[mac] = check
        main.postDelayed(check, PROFILE_CHECK_DELAY_MS)
    }

    private fun reconcileConnectionState(reason: String) {
        val ctx = app ?: return
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val persisted = BridgeClient.getState(ctx)?.takeIf { it.connected }?.mac
        val candidate = AudioProfileTracker.normalize(activeMac)
            ?: AudioProfileTracker.normalize(persisted)
            ?: AudioProfileTracker.normalize(lastKnownMac)?.takeIf { VivoBatteryHelperBridge.hasRecord(it) }
            ?: return
        if (adapter == null || !adapter.isEnabled) {
            finishDisconnect(candidate, "$reason: bluetooth off")
            return
        }
        val (queried, connected) = queryConnectedProfileMacs(ctx)
        val device = runCatching { adapter.getRemoteDevice(candidate) }.getOrNull()
        val aclConnected = device?.let {
            runCatching { it.javaClass.getMethod("isConnected").invoke(it) as? Boolean }.getOrNull()
        }
        if (aclConnected == false || (queried && candidate !in connected)) {
            BridgeLog.info(TAG, "Reconcile detected disconnect for $candidate ($reason, acl=$aclConnected, queried=$queried)")
            finishDisconnect(candidate, "$reason disconnected")
        }
    }

    private fun scheduleWatchdogIfNeeded() {
        val ctx = app ?: return
        if (watchdogScheduled) return
        val hasCandidate = activeMac != null ||
            BridgeClient.getState(ctx)?.connected == true ||
            (lastKnownMac != null && VivoBatteryHelperBridge.hasRecord(lastKnownMac!!))
        if (!hasCandidate) return
        watchdogScheduled = true
        main.postDelayed(watchdogRunnable, RECONCILE_INTERVAL_MS)
    }

    private fun clearDisconnectChecks() {
        disconnectChecks.values.forEach(main::removeCallbacks)
        disconnectChecks.clear()
    }

    private fun finishDisconnect(mac: String, reason: String) {
        val normalized = AudioProfileTracker.normalize(mac) ?: return
        disconnectChecks.remove(normalized)?.let(main::removeCallbacks)
        audioProfiles.remove(normalized)
        synchronized(this) {
            if (AudioProfileTracker.normalize(activeMac) == normalized) {
                stopActiveLocked(reason)
                return
            }
        }
        app?.let { publish(it, null, false, "DISCONNECTED", macOverride = normalized) }
    }

    private fun disconnectTrackedDevices(reason: String) {
        val targets = LinkedHashSet<String>()
        AudioProfileTracker.normalize(activeMac)?.let(targets::add)
        AudioProfileTracker.normalize(lastKnownMac)?.let(targets::add)
        app?.let { ctx ->
            BridgeClient.getState(ctx)?.takeIf { it.connected }?.mac?.let {
                AudioProfileTracker.normalize(it)?.let(targets::add)
            }
        }
        for (mac in targets) {
            finishDisconnect(mac, reason)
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
        scheduleWatchdogIfNeeded()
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
                        publishIfActive(this, ctx, snapshot)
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
                publishIfActive(this, ctx, session.snapshot())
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
                }
            } finally {
                runCatching { socket?.close() }
                onThreadFinished(this, ctx, finalTransport)
            }
        }
    }

    @Synchronized
    private fun publishIfActive(thread: ConnectionThread, context: Context, snapshot: EarbudSnapshot) {
        if (thread.stopped || activeThread !== thread) return
        publish(context, snapshot, connected = true, transport = "CONNECTED", macOverride = thread.mac)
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
        val token = thread.reclaimToken
        if (token != null && token == reconnectToken && reconnectMac == thread.mac) {
            reconnectUntil = 0L
            reconnectMac = null
            BridgeLog.info(TAG, "manual reconnect succeeded for ${thread.mac}")
        }
        val pendingMode = pendingPostReconnectSpatialMode
        if (pendingMode != null && activeMac == thread.mac) {
            val flowToken = spatialFlowToken
            pendingPostReconnectSpatialMode = null
            main.postDelayed({
                if (flowToken == spatialFlowToken && activeMac == thread.mac) {
                    activeSession?.requestSpatialAudioMode(pendingMode)
                    BridgeLog.info(TAG, "spatial flow: re-applied mode=$pendingMode after RFCOMM reconnect")
                }
            }, 350L)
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
        if (connected) lastSnapshot = snap
        val mac = macOverride ?: activeMac ?: return
        lastKnownMac = mac
        val device = runCatching {
            (app?.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
                ?.adapter?.getRemoteDevice(mac)
        }.getOrNull()
        val name = runCatching { device?.name }.getOrNull()
            ?: activeThread?.displayName?.takeIf { it.isNotBlank() } ?: mac
        val codec = if (connected && device != null) {
            BluetoothA2dpController.readCodecSnapshot(classLoaderRef, device)?.also { lastCodecSnapshot = it }
                ?: lastCodecSnapshot
        } else {
            lastCodecSnapshot
        }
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
            hiResEnabled = snap.hiResEnabled,
            a2dpCodec = codec,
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
            if (control.action == BridgeAction.FIND_EARPHONE) {
                val target = control.mac.trim().uppercase().ifEmpty {
                    activeMac ?: lastKnownMac ?: BridgeClient.getState(ctx)?.mac.orEmpty()
                }
                if (control.value == 0) {
                    FindEarphoneRinger.stop(notify = false)
                    if (target.isNotEmpty()) VivoBatteryHelperBridge.reportFindState(target, false)
                    BridgeClient.ackControl(ctx, control.id)
                    BridgeLog.info(TAG, "find earphone STOP for $target")
                } else {
                    val live = BridgeClient.getState(ctx)
                    val isConnected = live?.connected == true &&
                        (target.isEmpty() || live.mac.equals(target, ignoreCase = true))
                    if (isConnected) {
                        val ringMac = target.ifEmpty { live!!.mac }
                        FindEarphoneRinger.start { ringing ->
                            VivoBatteryHelperBridge.reportFindState(ringMac, ringing)
                        }
                        BridgeClient.ackControl(ctx, control.id)
                        BridgeLog.info(TAG, "find earphone START for $ringMac")
                    } else {
                        BridgeClient.ackControl(ctx, control.id)
                        BridgeLog.info(TAG, "find earphone START ignored: device disconnected")
                    }
                }
                continue
            }
            if (control.action == BridgeAction.SET_A2DP_CODEC) {
                val targetMac = control.mac.trim().uppercase().ifEmpty {
                    activeMac ?: lastKnownMac ?: BridgeClient.getState(ctx)?.mac.orEmpty()
                }
                val req = A2dpCodecRequest.fromJson(control.payload)
                val device = getRemoteDevice(ctx, targetMac)
                if (req != null && device != null) {
                    val current = BluetoothA2dpController.readCodecSnapshot(classLoaderRef, device) ?: lastCodecSnapshot
                    val ok = BluetoothA2dpController.applyCodecConfig(classLoaderRef, device, req, current)
                    BridgeClient.ackControl(ctx, control.id)
                    if (ok) {
                        main.postDelayed({
                            BluetoothA2dpController.readCodecSnapshot(classLoaderRef, device)?.let { fresh ->
                                lastCodecSnapshot = fresh
                                publish(ctx, lastSnapshot, connected = activeMac == targetMac, transport = if (activeMac == targetMac) "CONNECTED" else "DISCONNECTED", macOverride = targetMac)
                            }
                        }, 700L)
                    }
                } else {
                    BridgeClient.ackControl(ctx, control.id)
                    BridgeLog.info(TAG, "A2DP codec request ignored: invalid payload or device")
                }
                continue
            }
            if (control.action == BridgeAction.A2DP_RECONNECT) {
                val targetMac = control.mac.trim().uppercase().ifEmpty {
                    activeMac ?: lastKnownMac ?: BridgeClient.getState(ctx)?.mac.orEmpty()
                }
                val device = getRemoteDevice(ctx, targetMac)
                BridgeClient.ackControl(ctx, control.id)
                if (device != null) triggerA2dpReconnect(device)
                continue
            }
            val session = activeSession ?: continue
            val mac = activeMac ?: continue
            if (control.mac.isNotEmpty() && !control.mac.equals(mac, ignoreCase = true)) continue
            val accepted = runCatching { executeControl(ctx, mac, session, control) }.getOrDefault(false)
            if (accepted) {
                BridgeClient.ackControl(ctx, control.id)
                BridgeLog.info(TAG, "control accepted ${control.action} value=${control.value}")
            }
        }
    }

    private fun executeControl(
        ctx: Context,
        mac: String,
        session: BridgeSession,
        control: BridgeControl,
    ): Boolean {
        return when (control.action) {
            BridgeAction.SET_NOISE -> {
                val mode = NoiseMode.fromVivoWire(control.value) ?: return false
                session.requestNoiseMode(mode)
                true
            }
            BridgeAction.SET_SPATIAL -> {
                if (control.value !in 0..2) return false
                startSpatialAudioFlow(ctx, mac, control.value)
                true
            }
            BridgeAction.SET_HI_RES -> {
                val enable = control.value != 0
                startManualHiResFlow(ctx, mac, enable)
                true
            }
            BridgeAction.SET_GAME -> {
                session.requestGameMode(control.value != 0)
                true
            }
            BridgeAction.REFRESH -> {
                session.requestRefresh()
                getRemoteDevice(ctx, mac)?.let { dev ->
                    BluetoothA2dpController.readCodecSnapshot(classLoaderRef, dev)?.let { snap ->
                        lastCodecSnapshot = snap
                        publish(ctx, lastSnapshot, connected = activeMac == mac, transport = "CONNECTED", macOverride = mac)
                    }
                }
                true
            }
            BridgeAction.RECONNECT,
            BridgeAction.FIND_EARPHONE,
            BridgeAction.SET_A2DP_CODEC,
            BridgeAction.A2DP_RECONNECT,
            -> false
        }
    }

    private fun getRemoteDevice(ctx: Context, mac: String): BluetoothDevice? {
        if (mac.isBlank()) return null
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return null
        return runCatching { adapter.getRemoteDevice(mac) }.getOrNull()
    }

    private fun triggerA2dpReconnect(device: BluetoothDevice, onConnectedCheck: (() -> Unit)? = null) {
        BridgeLog.info(TAG, "A2DP codec reconnect start")
        BluetoothA2dpController.disconnectA2dp(classLoaderRef, device)
        main.postDelayed({
            BluetoothA2dpController.connectA2dp(classLoaderRef, device)
            onConnectedCheck?.invoke()
        }, A2DP_RECONNECT_GAP_MS)
    }

    /**
     * Automates mutual exclusion between Spatial Audio (0x0422) and Hi-Res (0x0403 [0x18]):
     * - Enable (mode 1/2): Hi-Res OFF -> Spatial ON -> A2DP reconnect -> verify/force AAC.
     * - Disable (mode 0): Spatial OFF -> Hi-Res ON -> A2DP reconnect -> LHDC V5 96kHz 24bit.
     */
    private fun startSpatialAudioFlow(ctx: Context, mac: String, mode: Int) {
        val token = ++spatialFlowToken
        pendingPostReconnectSpatialMode = null
        val device = getRemoteDevice(ctx, mac)

        if (mode > 0) {
            BridgeLog.info(TAG, "spatial flow: 开启空间音频 (关 Hi-Res -> 开空间 -> 重连确认 AAC)")
            activeSession?.requestHiRes(false)
            main.postDelayed({
                if (token != spatialFlowToken) return@postDelayed
                activeSession?.requestSpatialAudioMode(mode)
            }, SPATIAL_STEP_DELAY_MS)
            main.postDelayed({
                if (token != spatialFlowToken || device == null) return@postDelayed
                val snap = BluetoothA2dpController.readCodecSnapshot(classLoaderRef, device) ?: lastCodecSnapshot
                snap?.findAacCapability()?.let { aac ->
                    val req = A2dpCodecRequest(
                        codecType = aac.codecType,
                        sampleRateMask = aac.defaultSampleRateMask(44100),
                        bitsPerSampleMask = aac.defaultBitsMask(16),
                        channelModeMask = aac.preferredChannelMode(),
                    )
                    BluetoothA2dpController.applyCodecConfig(classLoaderRef, device, req, snap)
                }
                pendingPostReconnectSpatialMode = mode
                triggerA2dpReconnect(device) {
                    verifyAacAfterReconnect(ctx, mac, device, mode, token, attempt = 0)
                }
            }, SPATIAL_RECONNECT_START_MS)
        } else {
            BridgeLog.info(TAG, "spatial flow: 关闭空间音频 (关空间 -> 开 Hi-Res -> 等待上线检查状态)")
            activeSession?.requestSpatialAudioMode(0)
            enableHiResWithRetryAndCheckOnline(ctx, mac, device, token, attempt = 0)
        }
    }

    private fun startManualHiResFlow(ctx: Context, mac: String, enable: Boolean) {
        val token = ++spatialFlowToken
        pendingPostReconnectSpatialMode = null
        val device = getRemoteDevice(ctx, mac)
        if (enable) {
            if (lastSnapshot.spatialAudioMode > 0) {
                BridgeLog.info(TAG, "Hi-Res: 手动开启 (先关空间音频 -> 开 Hi-Res -> 等待上线)")
                activeSession?.requestSpatialAudioMode(0)
                enableHiResWithRetryAndCheckOnline(ctx, mac, device, token, attempt = 0)
            } else {
                BridgeLog.info(TAG, "Hi-Res: 手动开启")
                activeSession?.requestHiRes(true)
                main.postDelayed({
                    if (token != spatialFlowToken) return@postDelayed
                    if (lastSnapshot.hiResEnabled != true) {
                        enableHiResWithRetryAndCheckOnline(ctx, mac, device, token, attempt = 1)
                    } else if (device != null) {
                        verifyOnlineStatusAfterReconnect(ctx, mac, device, token, attempt = 0)
                    }
                }, 900L)
            }
        } else {
            BridgeLog.info(TAG, "Hi-Res: 手动关闭")
            activeSession?.requestHiRes(false)
            if (device != null) {
                main.postDelayed({
                    if (token != spatialFlowToken) return@postDelayed
                    BluetoothA2dpController.readCodecSnapshot(classLoaderRef, device)?.let { snap ->
                        lastCodecSnapshot = snap
                        publish(ctx, lastSnapshot, connected = activeMac == mac, transport = if (activeMac == mac) "CONNECTED" else "DISCONNECTED", macOverride = mac)
                    }
                }, 2200L)
            }
        }
    }

    private fun enableHiResWithRetryAndCheckOnline(
        ctx: Context,
        mac: String,
        device: BluetoothDevice?,
        token: Long,
        attempt: Int,
    ) {
        val waitMs = if (attempt == 0) 1100L else 950L
        main.postDelayed({
            if (token != spatialFlowToken) return@postDelayed
            if (lastSnapshot.hiResEnabled == true) {
                BridgeLog.info(TAG, "spatial flow: Hi-Res 已开启，等待上线检查状态")
                if (device != null) {
                    verifyOnlineStatusAfterReconnect(ctx, mac, device, token, attempt = 0)
                }
                return@postDelayed
            }
            if (attempt >= 3) {
                BridgeLog.info(TAG, "spatial flow: Hi-Res 开启未确认，检查当前状态")
                if (device != null) {
                    verifyOnlineStatusAfterReconnect(ctx, mac, device, token, attempt = 0)
                }
                return@postDelayed
            }
            BridgeLog.info(TAG, "spatial flow: 发送开启 Hi-Res (尝试 ${attempt + 1}/3)")
            activeSession?.requestHiRes(true)
            // Check 0x810D readback after 850 ms before checking online state or retrying.
            main.postDelayed({
                if (token != spatialFlowToken) return@postDelayed
                if (lastSnapshot.hiResEnabled == true) {
                    BridgeLog.info(TAG, "spatial flow: Hi-Res 已开启，等待上线检查状态")
                    if (device != null) {
                        verifyOnlineStatusAfterReconnect(ctx, mac, device, token, attempt = 0)
                    }
                } else {
                    enableHiResWithRetryAndCheckOnline(ctx, mac, device, token, attempt + 1)
                }
            }, 850L)
        }, waitMs)
    }

    private fun verifyAacAfterReconnect(
        ctx: Context,
        mac: String,
        device: BluetoothDevice,
        mode: Int,
        token: Long,
        attempt: Int,
    ) {
        val delayMs = if (attempt == 0) 2400L else 1800L
        main.postDelayed({
            if (token != spatialFlowToken) return@postDelayed
            if (!BluetoothA2dpController.isConnected(classLoaderRef, device)) {
                if (attempt < 4) {
                    verifyAacAfterReconnect(ctx, mac, device, mode, token, attempt + 1)
                } else {
                    BridgeLog.info(TAG, "spatial flow: 重连超时，未检测到 A2DP 连接")
                }
                return@postDelayed
            }
            val snap = BluetoothA2dpController.readCodecSnapshot(classLoaderRef, device)
            if (snap != null) lastCodecSnapshot = snap
            if (snap != null && snap.isAac) {
                BridgeLog.info(TAG, "spatial flow: 已确认编码 ${snap.summaryShort()}")
                activeSession?.requestSpatialAudioMode(mode)
                pendingPostReconnectSpatialMode = null
                publish(ctx, lastSnapshot, connected = activeMac == mac, transport = "CONNECTED", macOverride = mac)
            } else if (attempt < 3 && snap != null) {
                snap.findAacCapability()?.let { aac ->
                    val req = A2dpCodecRequest(
                        codecType = aac.codecType,
                        sampleRateMask = aac.defaultSampleRateMask(44100),
                        bitsPerSampleMask = aac.defaultBitsMask(16),
                        channelModeMask = aac.preferredChannelMode(),
                    )
                    BluetoothA2dpController.applyCodecConfig(classLoaderRef, device, req, snap)
                }
                verifyAacAfterReconnect(ctx, mac, device, mode, token, attempt + 1)
            } else {
                BridgeLog.info(TAG, "spatial flow: 当前编码仍为 ${snap?.summaryShort() ?: "未知"}")
                pendingPostReconnectSpatialMode = null
                publish(ctx, lastSnapshot, connected = activeMac == mac, transport = "CONNECTED", macOverride = mac)
            }
        }, delayMs)
    }

    private fun verifyOnlineStatusAfterReconnect(
        ctx: Context,
        mac: String,
        device: BluetoothDevice,
        token: Long,
        attempt: Int,
    ) {
        val delayMs = if (attempt == 0) 2400L else 1800L
        main.postDelayed({
            if (token != spatialFlowToken) return@postDelayed
            if (!BluetoothA2dpController.isConnected(classLoaderRef, device) || activeSession == null) {
                if (attempt < 5) {
                    verifyOnlineStatusAfterReconnect(ctx, mac, device, token, attempt + 1)
                } else {
                    BridgeLog.info(TAG, "spatial flow: 等待上线超时，未检测到完整连接")
                }
                return@postDelayed
            }
            val snap = BluetoothA2dpController.readCodecSnapshot(classLoaderRef, device)
            if (snap != null) lastCodecSnapshot = snap
            // Keep default sample rate/bit depth untouched (Enco X3 defaults to LHDC V5 48k/24bit with Hi-Res on).
            if (snap != null && !snap.isLhdcV5 && attempt < 3) {
                snap.findLhdcV5Capability()?.let { lhdc ->
                    val req = A2dpCodecRequest(
                        codecType = lhdc.codecType,
                        sampleRateMask = lhdc.defaultSampleRateMask(48000),
                        bitsPerSampleMask = lhdc.defaultBitsMask(24),
                        channelModeMask = lhdc.preferredChannelMode(),
                    )
                    BluetoothA2dpController.applyCodecConfig(classLoaderRef, device, req, snap)
                }
                verifyOnlineStatusAfterReconnect(ctx, mac, device, token, attempt + 1)
                return@postDelayed
            }
            activeSession?.requestRefresh()
            BridgeLog.info(
                TAG,
                "spatial flow: 上线检查完成 codec=${snap?.summaryShort() ?: "未知"} hiRes=${lastSnapshot.hiResEnabled}（未自动改采样率）",
            )
            publish(ctx, lastSnapshot, connected = activeMac == mac, transport = "CONNECTED", macOverride = mac)
        }, delayMs)
    }

    private const val CONNECT_TIMEOUT_MS = 10_000L
    private const val RECONNECT_WINDOW_MS = 25_000L
    private const val RECONNECT_RETRY_DELAY_MS = 800L
    private const val PROFILE_CHECK_DELAY_MS = 800L
    private const val RECONCILE_INTERVAL_MS = 15_000L
    private const val SPATIAL_STEP_DELAY_MS = 350L
    private const val SPATIAL_RECONNECT_START_MS = 800L
    private const val A2DP_RECONNECT_GAP_MS = 1500L
}
