package dev.ecobridge.vivooppo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupVideoConfigTest {
    @Test
    fun parsesFlatSegmentJson() {
        val raw = """
            {
              "startTime": 200,
              "loopTime": 1200,
              "endTime": 2800,
              "autoCrop": true,
              "backgroundColor": "#FFFFFF",
              "backgroundColorNight": "#1C1F26",
              "videoOffsetX": -12,
              "videoOffsetY": 8,
              "videoLandOffsetX": 4,
              "videoLandOffsetY": -6
            }
        """.trimIndent()
        val config = PopupVideoConfig.parseJson(raw).getOrThrow()
        val seg = config.preferredSegment()!!
        assertEquals(200, seg.startTimeMs)
        assertEquals(1200, seg.loopTimeMs)
        assertEquals(2800, seg.endTimeMs)
        assertTrue(seg.autoCrop)
        assertEquals(0xFFFFFFFF.toInt(), seg.resolveBackgroundColorArgb(darkMode = false))
        assertEquals(0xFF1C1F26.toInt(), seg.resolveBackgroundColorArgb(darkMode = true))
        assertEquals(-12 to 8, seg.resolveOffset(isLandscape = false))
        assertEquals(4 to -6, seg.resolveOffset(isLandscape = true))
    }

    @Test
    fun parsesHeyMelodyDiscoveryStatesAndInheritsTopLevelVideoRes() {
        val raw = """
            {
              "videoRes": {
                "backgroundColor": "#F5F7FA",
                "nightBackgroundColor": "#14161A"
              },
              "videoOffsetY": 16,
              "discoveryStates": {
                "readyState": {
                  "startTime": 0,
                  "endTime": 1000
                },
                "connectedState": {
                  "startTime": 1000,
                  "loopTime": 1500,
                  "endTime": 3200,
                  "continueTime": 800,
                  "autoCrop": true
                }
              }
            }
        """.trimIndent()
        val config = PopupVideoConfig.parseJson(raw).getOrThrow()
        val preferred = config.preferredSegment()!!
        assertEquals(1000, preferred.startTimeMs)
        assertEquals(1500, preferred.loopTimeMs)
        assertEquals(3200, preferred.endTimeMs)
        assertEquals(800, preferred.continueTimeMs)
        assertTrue(preferred.autoCrop)
        assertEquals(0xFFF5F7FA.toInt(), preferred.resolveBackgroundColorArgb(darkMode = false))
        assertEquals(0xFF14161A.toInt(), preferred.resolveBackgroundColorArgb(darkMode = true))
        assertEquals(0 to 16, preferred.resolveOffset(isLandscape = false))
        assertEquals(0, config.ready!!.startTimeMs)
        assertEquals(1000, config.ready.endTimeMs)
    }

    @Test
    fun picksHighestMinVersionFromDiscoveryStateList() {
        val raw = """
            {
              "discoveryStateList": [
                {
                  "minVersion": 10,
                  "connectedState": { "startTime": 100, "endTime": 900 }
                },
                {
                  "minVersion": 20,
                  "connectedState": { "startTime": 500, "loopTime": 1000, "endTime": 2500 }
                }
              ]
            }
        """.trimIndent()
        val config = PopupVideoConfig.parseJson(raw).getOrThrow()
        val seg = config.preferredSegment()!!
        assertEquals(500, seg.startTimeMs)
        assertEquals(1000, seg.loopTimeMs)
        assertEquals(2500, seg.endTimeMs)
    }

    @Test
    fun resolvesEndBehaviorsAndClampsToActualDuration() {
        val loopSeg = PopupVideoSegment(startTimeMs = 100, loopTimeMs = 1000, endTimeMs = 4000)
        assertEquals(
            PopupVideoSegment.EndBehavior.LoopTo(loopStartMs = 1000, endMs = 3000),
            loopSeg.resolveEndBehavior(durationMs = 3000),
        )

        val holdSeg = PopupVideoSegment(startTimeMs = 0, loopTimeMs = null, endTimeMs = 2400)
        assertEquals(
            PopupVideoSegment.EndBehavior.HoldAt(holdMs = 2400),
            holdSeg.resolveEndBehavior(durationMs = 5000),
        )

        val immediateHold = PopupVideoSegment(startTimeMs = 2000, loopTimeMs = null, endTimeMs = 2000)
        assertEquals(
            PopupVideoSegment.EndBehavior.HoldAt(holdMs = 2000),
            immediateHold.resolveEndBehavior(durationMs = 3000),
        )

        val defaultLoop = PopupVideoSegment()
        assertEquals(
            PopupVideoSegment.EndBehavior.LoopWholeVideo,
            defaultLoop.resolveEndBehavior(durationMs = 3000),
        )

        val clampedLoop = PopupVideoSegment(startTimeMs = 500, loopTimeMs = 2500, endTimeMs = 4000)
        val norm = clampedLoop.normalizedForDuration(durationMs = 2000)
        assertEquals(500, norm.startTimeMs)
        assertEquals(2000, norm.endTimeMs)
        assertNull(norm.loopTimeMs)
        assertEquals(PopupVideoSegment.EndBehavior.HoldAt(2000), norm.resolveEndBehavior(2000))
    }

    @Test
    fun resolvesResumePositionAcrossLifecyclePausesAndHoldState() {
        val seg = PopupVideoSegment(startTimeMs = 500, loopTimeMs = 1200, endTimeMs = 3000)
        assertEquals(500, seg.resolveStartPositionMs(durationMs = 4000, savedPositionMs = null, holdingAtEnd = false))
        assertEquals(1800, seg.resolveStartPositionMs(durationMs = 4000, savedPositionMs = 1800, holdingAtEnd = false))
        assertEquals(500, seg.resolveStartPositionMs(durationMs = 4000, savedPositionMs = 3500, holdingAtEnd = false))
        assertEquals(500, seg.resolveStartPositionMs(durationMs = 4000, savedPositionMs = 100, holdingAtEnd = false))
        assertEquals(3000, seg.resolveStartPositionMs(durationMs = 4000, savedPositionMs = 2990, holdingAtEnd = true))
    }

    @Test
    fun rejectsMalformedOrInvalidConfigs() {
        assertTrue(PopupVideoConfig.parseJson("").isFailure)
        assertTrue(PopupVideoConfig.parseJson("{}").isFailure)
        assertTrue(PopupVideoConfig.parseJson("""{"foo":"bar"}""").isFailure)
        assertTrue(PopupVideoConfig.parseJson("""{"startTime":-10,"endTime":1000}""").isFailure)
        assertTrue(PopupVideoConfig.parseJson("""{"startTime":2000,"endTime":1000}""").isFailure)
        assertTrue(PopupVideoConfig.parseJson("""{"startTime":0,"loopTime":2000,"endTime":2000}""").isFailure)
        assertTrue(PopupVideoConfig.parseJson("""{"startTime":0,"loopTime":"abc","endTime":2000}""").isFailure)
        assertFalse(PopupVideoConfig.parseJson("""{"backgroundColor":"#123456"}""").getOrThrow().preferredSegment()!!.hasExplicitTimeline)
        assertNull(PopupVideoConfig.parseHexColorArgb("not-a-color"))
        assertEquals(0x80112233.toInt(), PopupVideoConfig.parseHexColorArgb("#80112233"))
    }
}
