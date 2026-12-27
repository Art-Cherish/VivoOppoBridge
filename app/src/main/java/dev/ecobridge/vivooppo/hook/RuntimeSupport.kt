package dev.ecobridge.vivooppo.hook

import android.app.Application
import android.content.Context
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import dev.ecobridge.vivooppo.ipc.BridgeClient

internal object RuntimeSupport {
    fun currentApplication(): Application? {
        runCatching {
            XposedHelpers.callStaticMethod(
                XposedHelpers.findClass("android.app.ActivityThread", null),
                "currentApplication",
            ) as? Application
        }.getOrNull()?.let { return it }
        return runCatching {
            Class.forName("android.app.ActivityThread")
                .getDeclaredMethod("currentApplication")
                .invoke(null) as? Application
        }.getOrNull()
    }
}

/** Xposed log plus a bounded, user-visible diagnostic ring stored by BridgeProvider. */
internal object BridgeLog {
    @Volatile private var context: Context? = null

    fun bind(context: Context) {
        this.context = context.applicationContext
    }

    fun info(tag: String, message: String) = write(tag, message, false)
    fun warn(tag: String, message: String, error: Throwable? = null) =
        write(tag, error?.let { "$message: ${it.javaClass.simpleName}: ${it.message}" } ?: message, true)

    private fun write(tag: String, message: String, error: Boolean) {
        XposedBridge.log("[VivoOppoBridge] $tag: $message")
        val ctx = context ?: RuntimeSupport.currentApplication()?.also {
            context = it.applicationContext
        }
        if (ctx != null) {
            runCatching { BridgeClient.log(ctx, tag, message) }
        }
    }
}
