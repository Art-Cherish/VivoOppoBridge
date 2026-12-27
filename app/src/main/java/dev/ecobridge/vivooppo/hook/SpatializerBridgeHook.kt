package dev.ecobridge.vivooppo.hook

import android.media.Spatializer
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.ecobridge.vivooppo.ipc.BridgeAction
import dev.ecobridge.vivooppo.ipc.BridgeClient
import dev.ecobridge.vivooppo.ipc.BridgeControl
import dev.ecobridge.vivooppo.ipc.BridgeState

/**
 * Experimental bridge from the host's Spatializer switches. The 0x0422 command is not part of
 * HyperEars' verified Enco domain, so the UI labels this experimental and every call is gated on
 * an active Enco X3 bridge session.
 */
object SpatializerBridgeHook {
    private const val TAG = "Spatializer"

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        var hooks = 0
        runCatching {
            XposedHelpers.findAndHookMethod(Spatializer::class.java, "isAvailable", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (activeState() != null) param.result = true
                }
            })
            hooks++
        }.onFailure { BridgeLog.info(TAG, "isAvailable unavailable: ${it.message}") }

        runCatching {
            XposedHelpers.findAndHookMethod(
                Spatializer::class.java,
                "setEnabled",
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val enabled = param.args.getOrNull(0) as? Boolean ?: return
                        val state = activeState() ?: return
                        val ctx = RuntimeSupport.currentApplication() ?: return
                        val mode = if (!enabled) 0
                        else if (BridgeClient.getSettings(ctx).spatialHeadTracking) 2 else 1
                        enqueue(ctx, state, mode)
                    }
                },
            )
            hooks++
        }.onFailure { BridgeLog.info(TAG, "setEnabled unavailable: ${it.message}") }

        runCatching {
            XposedHelpers.findAndHookMethod(
                Spatializer::class.java,
                "setHeadTrackerEnabled",
                Boolean::class.javaPrimitiveType,
                "android.media.AudioDeviceAttributes",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val enabled = param.args.getOrNull(0) as? Boolean ?: return
                        val state = activeState() ?: return
                        val ctx = RuntimeSupport.currentApplication() ?: return
                        val mode = when {
                            enabled -> 2
                            state.spatialAudioMode > 0 -> 1
                            else -> return
                        }
                        enqueue(ctx, state, mode)
                    }
                },
            )
            hooks++
        }.onFailure { BridgeLog.info(TAG, "setHeadTrackerEnabled unavailable: ${it.message}") }

        runCatching {
            XposedHelpers.findAndHookMethod(Spatializer::class.java, "isHeadTrackerAvailable", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (activeState() != null) param.result = true
                }
            })
            hooks++
        }.onFailure { BridgeLog.info(TAG, "isHeadTrackerAvailable unavailable: ${it.message}") }

        BridgeLog.info(TAG, "installed $hooks experimental Spatializer hook(s) in ${lpparam.packageName}")
    }

    private fun activeState(): BridgeState? {
        val ctx = RuntimeSupport.currentApplication() ?: return null
        return BridgeClient.getState(ctx)?.takeIf { it.connected }
    }

    private fun enqueue(context: android.content.Context, state: BridgeState, mode: Int) {
        BridgeClient.enqueueControl(
            context,
            BridgeControl(mac = state.mac, action = BridgeAction.SET_SPATIAL, value = mode),
        )
    }
}
