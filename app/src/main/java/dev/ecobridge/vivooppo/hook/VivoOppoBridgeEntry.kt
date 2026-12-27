package dev.ecobridge.vivooppo.hook

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.callbacks.XC_LoadPackage
import dev.ecobridge.vivooppo.config.BridgeConfig

/** Classic Xposed API 82 entry point; compatible with current LSPosed 1.9/2.x loaders. */
class VivoOppoBridgeEntry : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val pkg = lpparam.packageName ?: return
        runCatching {
            when (pkg) {
                BridgeConfig.BLUETOOTH_PACKAGE -> BluetoothBridgeHook.install(lpparam)
                BridgeConfig.SETTINGS_PACKAGE -> SettingsBridgeHook.install(lpparam)
                BridgeConfig.CONNECT_CENTER_PACKAGE -> {
                    ControlCenterBridgeHook.install(lpparam)
                    SpatializerBridgeHook.install(lpparam)
                }
                BridgeConfig.VIVO_TWS_PACKAGE -> {
                    VivoTwsBridgeHook.install(lpparam)
                    SpatializerBridgeHook.install(lpparam)
                }
            }
        }.onFailure {
            BridgeLog.warn("Entry", "failed to install hook for $pkg", it)
        }
    }
}
