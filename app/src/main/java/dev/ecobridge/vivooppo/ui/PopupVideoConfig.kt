package dev.ecobridge.vivooppo.ui

import org.json.JSONArray
import org.json.JSONObject

/**
 * Optional video timeline and presentation metadata compatible with HeyMelody's popup JSON schema
 * (`discoveryStates` / `discoveryStateList` / `videoRes`) as well as a flat single-segment JSON.
 *
 * Kept free of Android framework imports so parsing and timeline rules are directly unit-tested
 * on the JVM. Proprietary media and configs are never bundled in the APK or committed to Git;
 * users import their own files into app-private storage via [PopupHeroMediaStore].
 */
data class PopupVideoSegment(
    val startTimeMs: Int = 0,
    val loopTimeMs: Int? = null,
    val endTimeMs: Int? = null,
    val continueTimeMs: Int? = null,
    val autoCrop: Boolean = false,
    val backgroundColorHex: String? = null,
    val backgroundColorNightHex: String? = null,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
    val landOffsetX: Int = 0,
    val landOffsetY: Int = 0,
) {
    sealed class EndBehavior {
        /** Loop continuously using MediaPlayer.isLooping (no explicit segment boundaries). */
        data object LoopWholeVideo : EndBehavior()

        /** Seek back to [loopStartMs] and continue playing once [endMs] is reached. */
        data class LoopTo(val loopStartMs: Int, val endMs: Int) : EndBehavior()

        /** Pause and hold cleanly on [holdMs] once [holdMs] is reached. */
        data class HoldAt(val holdMs: Int) : EndBehavior()
    }

    /** Returns true if any explicit segment boundary or loop marker is configured. */
    val hasExplicitTimeline: Boolean
        get() = startTimeMs > 0 || loopTimeMs != null || endTimeMs != null

    /** Clamps timeline markers against the actual video [durationMs] reported by MediaPlayer. */
    fun normalizedForDuration(durationMs: Int): PopupVideoSegment {
        val safeDuration = durationMs.coerceAtLeast(0)
        val hasDuration = safeDuration > 0
        val clampedStart = startTimeMs.coerceAtLeast(0).let {
            if (hasDuration) it.coerceAtMost(safeDuration) else it
        }
        val clampedEnd = endTimeMs?.let { rawEnd ->
            val nonNeg = rawEnd.coerceAtLeast(clampedStart)
            if (hasDuration) nonNeg.coerceAtMost(safeDuration) else nonNeg
        }
        val clampedLoop = loopTimeMs?.let { rawLoop ->
            val nonNeg = rawLoop.coerceAtLeast(0).let {
                if (hasDuration) it.coerceAtMost(safeDuration) else it
            }
            val upperBound = clampedEnd ?: safeDuration.takeIf { it > 0 }
            if (upperBound != null && nonNeg >= upperBound) null else nonNeg
        }
        return copy(
            startTimeMs = clampedStart,
            loopTimeMs = clampedLoop,
            endTimeMs = clampedEnd,
        )
    }

    /** Determines playback behavior once the active segment reaches its end position. */
    fun resolveEndBehavior(durationMs: Int): EndBehavior {
        val norm = normalizedForDuration(durationMs)
        if (!norm.hasExplicitTimeline) return EndBehavior.LoopWholeVideo

        val effectiveEnd = norm.endTimeMs ?: durationMs.takeIf { it > 0 }
        if (effectiveEnd == null) {
            return if (norm.loopTimeMs != null) {
                EndBehavior.LoopTo(norm.loopTimeMs, 0)
            } else {
                EndBehavior.LoopWholeVideo
            }
        }
        if (norm.startTimeMs >= effectiveEnd) {
            return EndBehavior.HoldAt(effectiveEnd)
        }
        val loopStart = norm.loopTimeMs
        return if (loopStart != null && loopStart < effectiveEnd) {
            EndBehavior.LoopTo(loopStartMs = loopStart, endMs = effectiveEnd)
        } else {
            EndBehavior.HoldAt(holdMs = effectiveEnd)
        }
    }

    /** Computes the initial seek target when playback starts or resumes after a lifecycle pause. */
    fun resolveStartPositionMs(
        durationMs: Int,
        savedPositionMs: Int?,
        holdingAtEnd: Boolean,
    ): Int {
        val norm = normalizedForDuration(durationMs)
        if (holdingAtEnd) {
            val end = norm.endTimeMs ?: savedPositionMs ?: durationMs.coerceAtLeast(0)
            return end.coerceAtLeast(0).let {
                if (durationMs > 0) it.coerceAtMost(durationMs) else it
            }
        }
        if (savedPositionMs != null && savedPositionMs >= 0) {
            val upper = norm.endTimeMs ?: durationMs.takeIf { it > 0 }
            val minPos = norm.startTimeMs
            if (upper == null || savedPositionMs in minPos until upper) {
                return savedPositionMs.coerceAtLeast(minPos)
            }
        }
        return norm.startTimeMs
    }

    fun resolveBackgroundColorArgb(darkMode: Boolean): Int? {
        val primary = if (darkMode) backgroundColorNightHex else backgroundColorHex
        val fallback = if (darkMode) backgroundColorHex else backgroundColorNightHex
        return PopupVideoConfig.parseHexColorArgb(primary) ?: PopupVideoConfig.parseHexColorArgb(fallback)
    }

    fun resolveOffset(isLandscape: Boolean): Pair<Int, Int> =
        if (isLandscape) landOffsetX to landOffsetY else offsetX to offsetY
}

data class PopupVideoConfig(
    val connected: PopupVideoSegment? = null,
    val backConnected: PopupVideoSegment? = null,
    val ready: PopupVideoSegment? = null,
    val init: PopupVideoSegment? = null,
) {
    /** Picks the most appropriate segment for the connection-success popup card. */
    fun preferredSegment(): PopupVideoSegment? =
        connected ?: backConnected ?: ready ?: init

    companion object {
        const val MAX_CONFIG_BYTES = 256L * 1024L

        fun parseJson(raw: String): Result<PopupVideoConfig> = runCatching {
            val trimmed = raw.trim()
            require(trimmed.isNotEmpty()) { "配置 JSON 为空" }
            val root = JSONObject(trimmed)

            val topVideoRes = root.optJSONObject("videoRes")
            val topBg = readNonBlankString(topVideoRes, "backgroundColor")
                ?: readNonBlankString(root, "backgroundColor")
            val topBgNight = readNonBlankString(topVideoRes, "backgroundColorNight")
                ?: readNonBlankString(topVideoRes, "nightBackgroundColor")
                ?: readNonBlankString(root, "backgroundColorNight")
                ?: readNonBlankString(root, "nightBackgroundColor")
            val topOffsetX = root.optInt("videoOffsetX", 0)
            val topOffsetY = root.optInt("videoOffsetY", 0)
            val topLandOffsetX = root.optInt("videoLandOffsetX", 0)
            val topLandOffsetY = root.optInt("videoLandOffsetY", 0)
            val topAutoCrop = root.optBoolean("autoCrop", false)

            val statesObj = selectDiscoveryStates(root)
            val config = if (statesObj != null) {
                PopupVideoConfig(
                    connected = parseStateSegment(
                        statesObj.optJSONObject("connectedState"),
                        topBg, topBgNight, topOffsetX, topOffsetY, topLandOffsetX, topLandOffsetY, topAutoCrop,
                    ),
                    backConnected = parseStateSegment(
                        statesObj.optJSONObject("backConnectedState"),
                        topBg, topBgNight, topOffsetX, topOffsetY, topLandOffsetX, topLandOffsetY, topAutoCrop,
                    ),
                    ready = parseStateSegment(
                        statesObj.optJSONObject("readyState"),
                        topBg, topBgNight, topOffsetX, topOffsetY, topLandOffsetX, topLandOffsetY, topAutoCrop,
                    ),
                    init = parseStateSegment(
                        statesObj.optJSONObject("initState"),
                        topBg, topBgNight, topOffsetX, topOffsetY, topLandOffsetX, topLandOffsetY, topAutoCrop,
                    ),
                )
            } else {
                val hasFlatKey = listOf(
                    "startTime", "loopTime", "endTime", "continueTime",
                    "autoCrop", "backgroundColor", "backgroundColorNight",
                    "nightBackgroundColor", "videoRes", "bgVideoRes",
                    "videoOffsetX", "videoOffsetY", "videoLandOffsetX", "videoLandOffsetY",
                ).any { root.has(it) && !root.isNull(it) }
                require(hasFlatKey) {
                    "JSON 中未找到可用的视频时间轴配置（startTime / loopTime / endTime 或 discoveryStates）"
                }
                PopupVideoConfig(
                    connected = parseStateSegment(
                        root,
                        topBg, topBgNight, topOffsetX, topOffsetY, topLandOffsetX, topLandOffsetY, topAutoCrop,
                    ),
                )
            }

            require(config.preferredSegment() != null) {
                "JSON 中未找到可用的视频时间轴配置（startTime / loopTime / endTime 或 discoveryStates）"
            }
            config
        }

        private fun selectDiscoveryStates(root: JSONObject): JSONObject? {
            val list: JSONArray? = root.optJSONArray("discoveryStateList")
            if (list != null && list.length() > 0) {
                var bestObj: JSONObject? = null
                var bestVersion = Int.MIN_VALUE
                for (i in 0 until list.length()) {
                    val candidate = list.optJSONObject(i) ?: continue
                    val version = candidate.optInt("minVersion", 0)
                    if (bestObj == null || version > bestVersion) {
                        bestObj = candidate
                        bestVersion = version
                    }
                }
                if (bestObj != null) return bestObj
            }
            return root.optJSONObject("discoveryStates")
        }

        private fun parseStateSegment(
            obj: JSONObject?,
            defaultBg: String?,
            defaultBgNight: String?,
            defaultOffsetX: Int,
            defaultOffsetY: Int,
            defaultLandOffsetX: Int,
            defaultLandOffsetY: Int,
            defaultAutoCrop: Boolean,
        ): PopupVideoSegment? {
            if (obj == null) return null
            val startTime = readOptionalInt(obj, "startTime") ?: 0
            val loopTime = readOptionalInt(obj, "loopTime")
            val endTime = readOptionalInt(obj, "endTime")
            val continueTime = readOptionalInt(obj, "continueTime")

            require(startTime >= 0) { "startTime 不能为负数：$startTime" }
            require(loopTime == null || loopTime >= 0) { "loopTime 不能为负数：$loopTime" }
            require(endTime == null || endTime >= 0) { "endTime 不能为负数：$endTime" }
            require(continueTime == null || continueTime >= 0) { "continueTime 不能为负数：$continueTime" }
            require(endTime == null || endTime >= startTime) {
                "endTime ($endTime) 不能小于 startTime ($startTime)"
            }
            require(loopTime == null || endTime == null || loopTime < endTime) {
                "loopTime ($loopTime) 必须小于 endTime ($endTime)"
            }

            val videoObj = obj.optJSONObject("bgVideoRes") ?: obj.optJSONObject("videoRes")
            val bg = readNonBlankString(videoObj, "backgroundColor")
                ?: readNonBlankString(obj, "backgroundColor")
                ?: defaultBg
            val bgNight = readNonBlankString(videoObj, "backgroundColorNight")
                ?: readNonBlankString(videoObj, "nightBackgroundColor")
                ?: readNonBlankString(obj, "backgroundColorNight")
                ?: readNonBlankString(obj, "nightBackgroundColor")
                ?: defaultBgNight

            return PopupVideoSegment(
                startTimeMs = startTime,
                loopTimeMs = loopTime,
                endTimeMs = endTime,
                continueTimeMs = continueTime,
                autoCrop = if (obj.has("autoCrop")) obj.optBoolean("autoCrop", defaultAutoCrop) else defaultAutoCrop,
                backgroundColorHex = bg,
                backgroundColorNightHex = bgNight,
                offsetX = obj.optInt("videoOffsetX", defaultOffsetX),
                offsetY = obj.optInt("videoOffsetY", defaultOffsetY),
                landOffsetX = obj.optInt("videoLandOffsetX", defaultLandOffsetX),
                landOffsetY = obj.optInt("videoLandOffsetY", defaultLandOffsetY),
            )
        }

        private fun readOptionalInt(obj: JSONObject, key: String): Int? {
            if (!obj.has(key) || obj.isNull(key)) return null
            val raw = obj.get(key)
            return when (raw) {
                is Number -> raw.toInt()
                is String -> raw.trim().toIntOrNull()
                    ?: throw IllegalArgumentException("$key 不是有效整数：$raw")
                else -> throw IllegalArgumentException("$key 不是有效整数：$raw")
            }
        }

        private fun readNonBlankString(obj: JSONObject?, key: String): String? {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return null
            return obj.optString(key, "").trim().takeIf { it.isNotEmpty() }
        }

        /** Parses `#RRGGBB` or `#AARRGGBB` without depending on android.graphics.Color. */
        fun parseHexColorArgb(raw: String?): Int? {
            val cleaned = raw?.trim()?.removePrefix("#") ?: return null
            if (cleaned.length != 6 && cleaned.length != 8) return null
            val parsed = cleaned.toLongOrNull(16) ?: return null
            return if (cleaned.length == 6) {
                (0xFF000000L or parsed).toInt()
            } else {
                parsed.toInt()
            }
        }
    }
}
