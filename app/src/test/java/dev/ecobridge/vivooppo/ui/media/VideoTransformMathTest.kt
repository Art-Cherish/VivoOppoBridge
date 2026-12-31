package dev.ecobridge.vivooppo.ui.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoTransformMathTest {
    @Test
    fun returnsNullWhenDimensionsAreInvalid() {
        assertNull(VideoTransformMath.compute(0, 544, 960, 1040, autoCrop = true))
        assertNull(VideoTransformMath.compute(1232, 544, -1, 1040, autoCrop = false))
    }

    @Test
    fun fitCenterPreservesAspectInsideWideHeroStage() {
        val spec = VideoTransformMath.compute(
            viewW = 1232,
            viewH = 544,
            videoW = 960,
            videoH = 1040,
            autoCrop = false,
            offsetY = 336,
        )!!
        val expectedScaleX = (960f * (544f / 1040f)) / 1232f
        assertEquals(expectedScaleX, spec.scaleX, 0.0005f)
        assertEquals(1.0f, spec.scaleY, 0.0005f)
        assertEquals(616f, spec.pivotX, 0.001f)
        assertEquals(272f, spec.pivotY, 0.001f)
        assertEquals(0f, spec.translateX, 0.001f)
        assertEquals(0f, spec.translateY, 0.001f)
    }

    @Test
    fun autoCropFillsWidthCentersAndClampsOffsets() {
        val spec = VideoTransformMath.compute(
            viewW = 1232,
            viewH = 544,
            videoW = 960,
            videoH = 1040,
            autoCrop = true,
            offsetX = 100,
            offsetY = 336,
        )!!
        assertEquals(1.0f, spec.scaleX, 0.0005f)
        val expectedScaleY = (1040f * (1232f / 960f)) / 544f
        assertEquals(expectedScaleY, spec.scaleY, 0.0005f)
        assertEquals(0f, spec.translateX, 0.001f)
        assertEquals(336f, spec.translateY, 0.001f)

        val clamped = VideoTransformMath.compute(
            viewW = 1232,
            viewH = 544,
            videoW = 960,
            videoH = 1040,
            autoCrop = true,
            offsetY = 9999,
        )!!
        val maxDy = ((1040f * (1232f / 960f)) - 544f) * 0.5f
        assertEquals(maxDy, clamped.translateY, 0.01f)
    }
}
