package dev.ecobridge.vivooppo.config

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import dev.ecobridge.vivooppo.ipc.BridgeSettings
import java.util.UUID

/** Shared protocol constants and purely local target matching. */
@SuppressLint("MissingPermission")
object BridgeConfig {
    const val MODULE_PACKAGE = "dev.ecobridge.vivooppo"
    const val DEFAULT_SPOOF_MODEL_NAME = "vivo TWS 4"
    const val BLUETOOTH_PACKAGE = "com.android.bluetooth"
    const val CONNECT_CENTER_PACKAGE = "com.vivo.connbase.connectcenter"
    const val VIVO_TWS_PACKAGE = "com.android.vivo.tws.vivotws"
    const val SETTINGS_PACKAGE = "com.android.settings"

    val VIVO_GAIA_UUID: UUID = UUID.fromString("00000837-d102-11e1-9b23-00025b00a5a5")
    val OPPO_RFCOMM_UUID: UUID = UUID.fromString("0000079a-d102-11e1-9b23-00025b00a5a5")
    val OPPO_ALT_SPP_UUID: UUID = UUID.fromString("00001107-d102-11e1-9b23-00025b00a5a5")
    const val OPPO_VENDOR_ID = 1946
    const val OPPO_OESF_MASK = 0x3F

    private val confirmedTargetMacs = HashSet<String>()

    @Synchronized
    fun registerConfirmedMac(mac: String?) {
        if (!mac.isNullOrBlank()) confirmedTargetMacs.add(mac.uppercase())
    }

    @Synchronized
    fun isConfirmedMac(mac: String?): Boolean =
        !mac.isNullOrBlank() && confirmedTargetMacs.contains(mac.uppercase())

    /** Accept the exact retail identifiers only, avoiding a broad "any OPPO enco" takeover. */
    fun normalizedModelName(rawName: String): String =
        rawName.lowercase().filter { it.isLetterOrDigit() }

    fun isEncoX3Name(rawName: String?): Boolean {
        if (rawName.isNullOrBlank()) return false
        val normalized = normalizedModelName(rawName)
        return normalized.contains("encox3") && !normalized.contains("encox3i") &&
            !normalized.contains("encox3s")
    }

    fun isTargetEncoDevice(
        device: BluetoothDevice?,
        rawNameHint: String? = null,
        settings: BridgeSettings? = null,
        allowCached: Boolean = true,
    ): Boolean {
        if (device == null) return false
        val mac = runCatching { device.address?.uppercase() }.getOrNull().orEmpty()
        if (mac.isEmpty()) return false
        val config = settings ?: BridgeSettings()
        if (!config.enabled) return false
        val configuredMac = config.targetMac.trim().uppercase()
        if (configuredMac.isNotEmpty()) {
            if (!configuredMac.matches(Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$"))) return false
            if (mac != configuredMac) return false
            registerConfirmedMac(mac)
            return true
        }
        if (!config.matchByName) return false
        // A previously confirmed MAC survives a raw-name lookup failure, but only while the
        // current settings still permit name-based matching (or the exact MAC was configured).
        if (allowCached && isConfirmedMac(mac)) return true
        val hint = rawNameHint ?: runCatching { device.name }.getOrNull()
        if (isEncoX3Name(hint)) {
            registerConfirmedMac(mac)
            return true
        }
        return false
    }

    fun isTargetEncoDevice(device: BluetoothDevice?, settings: BridgeSettings?): Boolean =
        isTargetEncoDevice(device, null, settings)
}
