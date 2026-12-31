package dev.ecobridge.vivooppo.hook

import android.bluetooth.BluetoothDevice
import dev.ecobridge.vivooppo.ipc.A2dpCodecCapability
import dev.ecobridge.vivooppo.ipc.A2dpCodecConstants
import dev.ecobridge.vivooppo.ipc.A2dpCodecRequest
import dev.ecobridge.vivooppo.ipc.A2dpCodecSnapshot

/**
 * Reflection helper running inside `com.android.bluetooth` to query and change the active
 * `A2dpService` codec configuration and perform A2DP-only reconnects for renegotiation.
 */
internal object BluetoothA2dpController {
    private const val TAG = "BT-A2DP"
    const val ACTION_CODEC_CONFIG_CHANGED = "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
    const val EXTRA_CODEC_STATUS = "android.bluetooth.extra.CODEC_STATUS"
    private const val A2DP_SERVICE_CLASS = "com.android.bluetooth.a2dp.A2dpService"
    private const val CODEC_CONFIG_CLASS = "android.bluetooth.BluetoothCodecConfig"
    private const val OPTIONAL_CODECS_PREF_ENABLED = 1

    private fun a2dpService(loader: ClassLoader?): Any? {
        if (loader == null) return null
        return runCatching {
            loader.loadClass(A2DP_SERVICE_CLASS).getMethod("getA2dpService").invoke(null)
        }.getOrNull()
    }

    fun isConnected(loader: ClassLoader?, device: BluetoothDevice): Boolean {
        val svc = a2dpService(loader) ?: return false
        return runCatching {
            @Suppress("UNCHECKED_CAST")
            val devices = svc.javaClass.getMethod("getConnectedDevices").invoke(svc) as? List<BluetoothDevice>
            devices?.any { it.address.equals(device.address, ignoreCase = true) } == true
        }.getOrDefault(false)
    }

    fun readCodecSnapshot(loader: ClassLoader?, device: BluetoothDevice): A2dpCodecSnapshot? {
        val svc = a2dpService(loader) ?: return null
        val status = runCatching {
            svc.javaClass.getMethod("getCodecStatus", BluetoothDevice::class.java).invoke(svc, device)
        }.onFailure {
            BridgeLog.warn(TAG, "getCodecStatus failed: ${it.message}")
        }.getOrNull() ?: return null
        return parseCodecStatus(status)
    }

    fun parseCodecStatus(status: Any?): A2dpCodecSnapshot? {
        if (status == null) return null
        return runCatching {
            val current = invokeNoArg(status, "getCodecConfig") ?: return null
            val rawSelectable = invokeNoArg(status, "getCodecsSelectableCapabilities") as? List<*>
            val capabilities = rawSelectable.orEmpty().mapNotNull(::parseCapability)
                .distinctBy { it.codecType }
                .sortedByDescending { codecRank(it.codecType, it.codecName) }
            A2dpCodecSnapshot(
                codecType = invokeInt(current, "getCodecType", -1),
                codecName = invokeString(current, "getCodecName"),
                sampleRateMask = invokeInt(current, "getSampleRate", 0),
                bitsPerSampleMask = invokeInt(current, "getBitsPerSample", 0),
                channelModeMask = invokeInt(current, "getChannelMode", 0),
                codecSpecific1 = invokeLong(current, "getCodecSpecific1", 0L),
                codecSpecific2 = invokeLong(current, "getCodecSpecific2", 0L),
                codecSpecific3 = invokeLong(current, "getCodecSpecific3", 0L),
                codecSpecific4 = invokeLong(current, "getCodecSpecific4", 0L),
                selectable = capabilities,
            )
        }.onFailure {
            BridgeLog.warn(TAG, "parseCodecStatus failed: ${it.message}")
        }.getOrNull()
    }

    fun applyCodecConfig(
        loader: ClassLoader?,
        device: BluetoothDevice,
        request: A2dpCodecRequest,
        current: A2dpCodecSnapshot?,
    ): Boolean {
        val svc = a2dpService(loader) ?: run {
            BridgeLog.warn(TAG, "A2dpService unavailable for codec change")
            return false
        }
        val cap = current?.findCapability(request.codecType)
        val sampleRate = when {
            request.sampleRateMask != 0 && (cap == null || (cap.sampleRateMask and request.sampleRateMask) != 0) ->
                request.sampleRateMask
            cap != null -> cap.defaultSampleRateMask()
            else -> request.sampleRateMask
        }
        val bits = when {
            request.bitsPerSampleMask != 0 && (cap == null || (cap.bitsPerSampleMask and request.bitsPerSampleMask) != 0) ->
                request.bitsPerSampleMask
            cap != null -> cap.defaultBitsMask()
            else -> request.bitsPerSampleMask
        }
        val channelMode = when {
            request.channelModeMask != 0 && (cap == null || (cap.channelModeMask and request.channelModeMask) != 0) ->
                request.channelModeMask
            cap != null -> cap.preferredChannelMode()
            else -> A2dpCodecConstants.CHANNEL_MODE_STEREO
        }

        // Preserve vendor-specific fields only when keeping the same codec type (e.g. LHDC V5 rate change).
        val sameCodec = current != null && current.codecType == request.codecType
        val sp1 = if (sameCodec) current!!.codecSpecific1 else 0L
        val sp2 = if (sameCodec) current!!.codecSpecific2 else 0L
        val sp3 = if (sameCodec) current!!.codecSpecific3 else 0L
        val sp4 = if (sameCodec) current!!.codecSpecific4 else 0L

        if (request.codecType != A2dpCodecConstants.CODEC_TYPE_SBC &&
            request.codecType != A2dpCodecConstants.CODEC_TYPE_AAC
        ) {
            runCatching {
                svc.javaClass.getMethod(
                    "setOptionalCodecsEnabled",
                    BluetoothDevice::class.java,
                    Int::class.javaPrimitiveType,
                ).invoke(svc, device, OPTIONAL_CODECS_PREF_ENABLED)
            }
        }

        val config = buildCodecConfig(
            loader = loader,
            codecType = request.codecType,
            sampleRate = sampleRate,
            bitsPerSample = bits,
            channelMode = channelMode,
            sp1 = sp1,
            sp2 = sp2,
            sp3 = sp3,
            sp4 = sp4,
        ) ?: return false

        val ok = runCatching {
            val setter = svc.javaClass.methods.firstOrNull {
                it.name == "setCodecConfigPreference" && it.parameterTypes.size == 2
            } ?: error("setCodecConfigPreference method missing")
            setter.invoke(svc, device, config)
            true
        }.onFailure {
            BridgeLog.warn(TAG, "setCodecConfigPreference failed: ${it.message}")
        }.getOrDefault(false)

        if (ok) {
            val name = cap?.displayName() ?: A2dpCodecConstants.formatCodecName(request.codecType)
            val hz = A2dpCodecConstants.formatSampleRateShort(A2dpCodecConstants.sampleRateMaskToHz(sampleRate))
            val bitNum = A2dpCodecConstants.bitsMaskToBits(bits)
            BridgeLog.info(TAG, "A2DP codec applied $name · $hz · ${bitNum}bit")
        }
        return ok
    }

    fun disconnectA2dp(loader: ClassLoader?, device: BluetoothDevice): Boolean {
        val svc = a2dpService(loader) ?: return false
        return runCatching {
            val m = svc.javaClass.getMethod("disconnect", BluetoothDevice::class.java)
            (m.invoke(svc, device) as? Boolean) ?: true
        }.onFailure {
            BridgeLog.warn(TAG, "A2DP disconnect failed: ${it.message}")
        }.getOrDefault(false)
    }

    fun connectA2dp(loader: ClassLoader?, device: BluetoothDevice): Boolean {
        val svc = a2dpService(loader) ?: return false
        return runCatching {
            val m = svc.javaClass.getMethod("connect", BluetoothDevice::class.java)
            (m.invoke(svc, device) as? Boolean) ?: true
        }.onFailure {
            BridgeLog.warn(TAG, "A2DP connect failed: ${it.message}")
        }.getOrDefault(false)
    }

    private fun buildCodecConfig(
        loader: ClassLoader?,
        codecType: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        channelMode: Int,
        sp1: Long,
        sp2: Long,
        sp3: Long,
        sp4: Long,
    ): Any? {
        val cls = runCatching {
            loader?.loadClass(CODEC_CONFIG_CLASS) ?: Class.forName(CODEC_CONFIG_CLASS)
        }.getOrNull() ?: return null

        // Prefer Builder API (Android 13-17), fall back to full constructor if hidden builder differs.
        runCatching {
            val builderCls = runCatching {
                loader?.loadClass("$CODEC_CONFIG_CLASS\$Builder")
                    ?: Class.forName("$CODEC_CONFIG_CLASS\$Builder")
            }.getOrThrow()
            val builder = builderCls.getDeclaredConstructor().newInstance()
            builderCls.getMethod("setCodecType", Int::class.javaPrimitiveType).invoke(builder, codecType)
            builderCls.getMethod("setCodecPriority", Int::class.javaPrimitiveType)
                .invoke(builder, A2dpCodecConstants.CODEC_PRIORITY_HIGHEST)
            builderCls.getMethod("setSampleRate", Int::class.javaPrimitiveType).invoke(builder, sampleRate)
            builderCls.getMethod("setBitsPerSample", Int::class.javaPrimitiveType).invoke(builder, bitsPerSample)
            builderCls.getMethod("setChannelMode", Int::class.javaPrimitiveType).invoke(builder, channelMode)
            builderCls.getMethod("setCodecSpecific1", Long::class.javaPrimitiveType).invoke(builder, sp1)
            builderCls.getMethod("setCodecSpecific2", Long::class.javaPrimitiveType).invoke(builder, sp2)
            builderCls.getMethod("setCodecSpecific3", Long::class.javaPrimitiveType).invoke(builder, sp3)
            builderCls.getMethod("setCodecSpecific4", Long::class.javaPrimitiveType).invoke(builder, sp4)
            return builderCls.getMethod("build").invoke(builder)
        }

        return runCatching {
            val ctor = cls.getDeclaredConstructor(
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
            )
            ctor.isAccessible = true
            ctor.newInstance(
                codecType,
                A2dpCodecConstants.CODEC_PRIORITY_HIGHEST,
                sampleRate,
                bitsPerSample,
                channelMode,
                sp1,
                sp2,
                sp3,
                sp4,
            )
        }.onFailure {
            BridgeLog.warn(TAG, "BluetoothCodecConfig construct failed: ${it.message}")
        }.getOrNull()
    }

    private fun parseCapability(obj: Any?): A2dpCodecCapability? {
        if (obj == null) return null
        val type = invokeInt(obj, "getCodecType", -1)
        if (type < 0) return null
        return A2dpCodecCapability(
            codecType = type,
            codecName = invokeString(obj, "getCodecName"),
            sampleRateMask = invokeInt(obj, "getSampleRate", 0),
            bitsPerSampleMask = invokeInt(obj, "getBitsPerSample", 0),
            channelModeMask = invokeInt(obj, "getChannelMode", 0),
        )
    }

    private fun codecRank(codecType: Int, codecName: String): Int = when {
        A2dpCodecConstants.isLhdcV5(codecType, codecName) -> 100
        codecType == A2dpCodecConstants.CODEC_TYPE_LDAC -> 90
        codecType == A2dpCodecConstants.CODEC_TYPE_APTX_ADAPTIVE -> 80
        codecType == A2dpCodecConstants.CODEC_TYPE_APTX_HD -> 70
        codecType == A2dpCodecConstants.CODEC_TYPE_APTX -> 60
        A2dpCodecConstants.isAac(codecType, codecName) -> 50
        codecType == A2dpCodecConstants.CODEC_TYPE_SBC -> 10
        else -> 20
    }

    private fun invokeNoArg(target: Any, method: String): Any? =
        runCatching { target.javaClass.getMethod(method).invoke(target) }.getOrNull()

    private fun invokeInt(target: Any, method: String, default: Int): Int =
        (invokeNoArg(target, method) as? Int) ?: default

    private fun invokeLong(target: Any, method: String, default: Long): Long =
        (invokeNoArg(target, method) as? Long) ?: default

    private fun invokeString(target: Any, method: String): String =
        (invokeNoArg(target, method) as? String).orEmpty()
}
