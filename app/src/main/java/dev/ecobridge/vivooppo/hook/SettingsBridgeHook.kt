package dev.ecobridge.vivooppo.hook

import android.bluetooth.BluetoothDevice
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.ecobridge.vivooppo.config.BridgeConfig
import dev.ecobridge.vivooppo.ipc.BridgeClient

/** Lets Settings route an OPPO Enco X3 into the native vivo TWS entry after protocol opt-in. */
object SettingsBridgeHook {
    private const val TAG = "Settings"

    fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        val names = listOf(
            "com.vivo.settings.bluetooth.utils.VivoBluetoothUtils",
            "com.android.settings.bluetooth.VivoBluetoothUtils",
        )
        var hooked = 0
        for (className in names) {
            val cls = XposedHelpers.findClassIfExists(className, lpparam.classLoader) ?: continue
            cls.declaredMethods.filter { it.name == "isVivoEarphone" }.forEach { method ->
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.result == true) return
                        val device = param.args.firstOrNull { it is BluetoothDevice } as? BluetoothDevice ?: return
                        if (!BridgeConfig.isTargetEncoDevice(device, null, currentSettings(), allowCached = false)) return
                        param.result = true
                    }
                })
                hooked++
            }
        }
        if (hooked > 0) BridgeLog.info(TAG, "hooked $hooked isVivoEarphone method(s)")
        else BridgeLog.warn(TAG, "VivoBluetoothUtils not found; Settings hook skipped")
    }

    private fun currentSettings() =
        RuntimeSupport.currentApplication()?.let(BridgeClient::getSettings)
            ?: dev.ecobridge.vivooppo.ipc.BridgeSettings()
}
