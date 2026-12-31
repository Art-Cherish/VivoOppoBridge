package dev.ecobridge.vivooppo.ipc

import android.app.ActivityManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import dev.ecobridge.vivooppo.ui.ConnectionPopupController
import org.json.JSONArray
import org.json.JSONObject

/**
 * Small, allow-list guarded IPC surface shared by the module hooks and the configuration app.
 *
 * Bluetooth owns hardware I/O. Other processes only publish normalized state, enqueue a typed
 * control and read logs/settings. Pending controls are persisted so a cold Bluetooth process does
 * not lose a click when the transient broadcast cannot be delivered.
 */
class BridgeProvider : ContentProvider() {
    private lateinit var prefs: android.content.SharedPreferences

    override fun onCreate(): Boolean {
        prefs = requireContext().getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val result = Bundle()
        if (!isAllowedCaller()) {
            result.putBoolean("ok", false)
            result.putString("error", "caller is not a trusted system process")
            return result
        }
        return try {
            when (method) {
                "get_state" -> {
                    result.putString("json", prefs.getString(KEY_STATE, null))
                    result.putBoolean("ok", true)
                }
                "publish_state" -> {
                    val json = extras?.getString("json")
                    val previous = BridgeState.fromJson(prefs.getString(KEY_STATE, null))
                    prefs.edit().putString(KEY_STATE, json).apply()
                    if (!json.isNullOrBlank()) {
                        broadcastState(json)
                        val next = BridgeState.fromJson(json)
                        if (next != null && next.connected) {
                            val settings = BridgeSettings.fromJson(prefs.getString(KEY_SETTINGS, null))
                            ConnectionPopupController.onBridgeConnected(
                                requireContext(),
                                previous,
                                next,
                                settings,
                            )
                        } else {
                            ConnectionPopupController.cancelPending(requireContext())
                        }
                    }
                    result.putBoolean("ok", true)
                }
                "get_settings" -> {
                    result.putString("json", prefs.getString(KEY_SETTINGS, BridgeSettings().toJson()))
                    result.putBoolean("ok", true)
                }
                "save_settings" -> {
                    val json = extras?.getString("json")
                    val settings = BridgeSettings.fromJson(json)
                    prefs.edit().putString(KEY_SETTINGS, settings.toJson()).apply()
                    if (!settings.connectionPopupEnabled || !settings.enabled) {
                        ConnectionPopupController.cancelPending(requireContext())
                    }
                    runCatching {
                        requireContext().sendBroadcast(
                            Intent(ACTION_RECONFIGURE)
                                .setPackage("com.android.bluetooth")
                                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES),
                        )
                    }
                    result.putBoolean("ok", true)
                }
                "enqueue_control" -> {
                    val raw = extras?.getString("json")
                    val control = raw?.let { parseControl(JSONObject(it)) }
                    if (control == null) {
                        result.putBoolean("ok", false)
                        result.putString("error", "invalid control")
                    } else {
                        appendControl(control)
                        if (control.action == BridgeAction.RECONNECT) stopCompetingControlApp()
                        sendControlBroadcast(control)
                        result.putBoolean("ok", true)
                    }
                }
                "take_controls" -> {
                    result.putString("json", prefs.getString(KEY_CONTROLS, "[]"))
                    result.putBoolean("ok", true)
                }
                "ack_control" -> {
                    val id = extras?.getString("id") ?: arg
                    removeControl(id)
                    result.putBoolean("ok", true)
                }
                "log" -> {
                    appendLog(extras?.getString("tag") ?: "Bridge", extras?.getString("message") ?: "")
                    result.putBoolean("ok", true)
                }
                "get_logs" -> {
                    result.putString("json", prefs.getString(KEY_LOGS, "[]"))
                    result.putBoolean("ok", true)
                }
                "clear_logs" -> {
                    prefs.edit().putString(KEY_LOGS, "[]").apply()
                    result.putBoolean("ok", true)
                }
                else -> {
                    result.putBoolean("ok", false)
                    result.putString("error", "unknown method")
                }
            }
            result
        } catch (t: Throwable) {
            result.putBoolean("ok", false)
            result.putString("error", t.message ?: t.javaClass.simpleName)
            result
        }
    }

    @Synchronized
    private fun appendControl(control: BridgeControl) {
        val list = bridgeArray(prefs.getString(KEY_CONTROLS, "[]"))
        list.removeAll { it.optString("id") == control.id }
        list += control.toJson()
        // Bound stale actions so a long-offline module cannot replay hours-old clicks forever.
        val now = System.currentTimeMillis()
        val retained = list.filter { now - it.optLong("createdAt", now) <= CONTROL_TTL_MS }
        prefs.edit().putString(KEY_CONTROLS, JSONArray(retained).toString()).apply()
    }

    @Synchronized
    private fun removeControl(id: String?) {
        if (id.isNullOrEmpty()) return
        val list = bridgeArray(prefs.getString(KEY_CONTROLS, "[]"))
        list.removeAll { it.optString("id") == id }
        prefs.edit().putString(KEY_CONTROLS, JSONArray(list).toString()).apply()
    }

    private fun sendControlBroadcast(control: BridgeControl) {
        runCatching {
            val intent = Intent(ACTION_CONTROL)
                .setPackage("com.android.bluetooth")
                .putExtra("control_json", control.toJsonString())
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            requireContext().sendBroadcast(intent)
        }
    }

    /**
     * Explicit user reconnect means this bridge takes control back. HeyMelody may keep a second
     * RFCOMM session in its background process and overwrite mode changes even after we reconnect.
     * Killing only that background process releases its socket; the Bluetooth process then opens
     * the fresh RFCOMM session. This is never called for ordinary noise/battery updates.
     */
    private fun stopCompetingControlApp() {
        runCatching {
            val am = requireContext().getSystemService(ActivityManager::class.java) ?: return
            am.killBackgroundProcesses(COMPETING_CONTROL_PACKAGE)
            appendLog("Provider", "reconnect: requested background stop of $COMPETING_CONTROL_PACKAGE")
        }.onFailure {
            appendLog("Provider", "reconnect: background stop failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun broadcastState(json: String) {
        for (pkg in listOf("com.android.vivo.tws.vivotws", "com.vivo.connbase.connectcenter")) {
            runCatching {
                requireContext().sendBroadcast(
                    Intent(ACTION_STATE)
                        .setPackage(pkg)
                        .putExtra("json", json)
                        .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES),
                )
            }
        }
    }

    @Synchronized
    private fun appendLog(tag: String, message: String) {
        val list = bridgeArray(prefs.getString(KEY_LOGS, "[]"))
        list += JSONObject().apply {
            put("time", System.currentTimeMillis())
            put("tag", tag.take(48))
            put("message", message.take(2000))
        }
        while (list.size > MAX_LOG_LINES) list.removeAt(0)
        prefs.edit().putString(KEY_LOGS, JSONArray(list).toString()).apply()
    }

    private fun isAllowedCaller(): Boolean {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid() || uid == 1000 || uid == 0) return true
        val packages = runCatching { context?.packageManager?.getPackagesForUid(uid) }.getOrNull()
            ?: return false
        return packages.any {
            it == "com.android.bluetooth" ||
                it == "com.android.settings" ||
                it.startsWith("com.vivo.connbase") ||
                it.startsWith("com.android.vivo.tws") ||
                it.startsWith("com.vivo.vivotws")
        }
    }

    private fun BridgeControl.toJsonString(): String = toJson().toString()

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY = "dev.ecobridge.vivooppo.bridge"
        const val ACTION_CONTROL = "dev.ecobridge.vivooppo.action.CONTROL"
        const val ACTION_RECONFIGURE = "dev.ecobridge.vivooppo.action.RECONFIGURE"
        const val ACTION_STATE = "dev.ecobridge.vivooppo.action.STATE"
        const val PREFS = "bridge_runtime"
        const val KEY_STATE = "last_state"
        const val KEY_SETTINGS = "settings"
        const val KEY_CONTROLS = "pending_controls"
        const val KEY_LOGS = "logs"
        const val MAX_LOG_LINES = 300
        const val CONTROL_TTL_MS = 15_000L
        const val COMPETING_CONTROL_PACKAGE = "com.heytap.headset"

        fun uri(): Uri = Uri.parse("content://$AUTHORITY")
    }
}
