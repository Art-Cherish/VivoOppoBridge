package dev.ecobridge.vivooppo.ipc

import android.content.Context
import android.os.Bundle

/** Client helpers usable from the launcher process and from code injected into system packages. */
object BridgeClient {
    private fun call(context: Context, method: String, extras: Bundle? = null): Bundle? =
        runCatching {
            context.applicationContext ?: context
        }.getOrNull()?.let { ctx ->
            runCatching {
                ctx.contentResolver.call(BridgeProvider.uri(), method, null, extras)
            }.getOrNull()
        }

    fun getState(context: Context): BridgeState? =
        BridgeState.fromJson(call(context, "get_state")?.getString("json"))

    fun publishState(context: Context, state: BridgeState): Boolean {
        val b = Bundle().apply { putString("json", state.toJson()) }
        return call(context, "publish_state", b)?.getBoolean("ok") == true
    }

    fun getSettings(context: Context): BridgeSettings =
        BridgeSettings.fromJson(call(context, "get_settings")?.getString("json"))

    fun saveSettings(context: Context, settings: BridgeSettings): Boolean {
        val b = Bundle().apply { putString("json", settings.toJson()) }
        return call(context, "save_settings", b)?.getBoolean("ok") == true
    }

    fun enqueueControl(context: Context, control: BridgeControl): Boolean {
        val b = Bundle().apply { putString("json", control.toJson().toString()) }
        return call(context, "enqueue_control", b)?.getBoolean("ok") == true
    }

    fun takePendingControls(context: Context): List<BridgeControl> {
        val raw = call(context, "take_controls")?.getString("json") ?: return emptyList()
        return bridgeArray(raw).mapNotNull(::parseControl)
    }

    fun ackControl(context: Context, id: String) {
        call(context, "ack_control", Bundle().apply { putString("id", id) })
    }

    fun log(context: Context, tag: String, message: String) {
        call(context, "log", Bundle().apply {
            putString("tag", tag)
            putString("message", message)
        })
    }

    fun logs(context: Context): List<Pair<Long, Pair<String, String>>> {
        val raw = call(context, "get_logs")?.getString("json") ?: return emptyList()
        return bridgeArray(raw).map {
            it.optLong("time") to (it.optString("tag") to it.optString("message"))
        }
    }

    fun clearLogs(context: Context) {
        call(context, "clear_logs")
    }
}
