package dev.ecobridge.vivooppo.ui.media

import kotlin.math.max
import kotlin.math.min

/**
 * Pure JVM video scaling and center-crop offset math matching `TextureView.setTransform`.
 * Extracted from SlotMediaView so cropping and clamping are directly unit-testable.
 */
object VideoTransformMath {
    data class TransformSpec(
        val scaleX: Float,
        val scaleY: Float,
        val pivotX: Float,
        val pivotY: Float,
        val translateX: Float,
        val translateY: Float,
    )

    fun compute(
        viewW: Int,
        viewH: Int,
        videoW: Int,
        videoH: Int,
        autoCrop: Boolean,
        offsetX: Int = 0,
        offsetY: Int = 0,
    ): TransformSpec? {
        if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) return null
        val fw = viewW.toFloat()
        val fh = viewH.toFloat()
        val vw = videoW.toFloat()
        val vh = videoH.toFloat()
        val pivotX = fw * 0.5f
        val pivotY = fh * 0.5f

        if (!autoCrop) {
            val scale = min(fw / vw, fh / vh)
            val scaledW = vw * scale
            val scaledH = vh * scale
            return TransformSpec(
                scaleX = scaledW / fw,
                scaleY = scaledH / fh,
                pivotX = pivotX,
                pivotY = pivotY,
                translateX = 0f,
                translateY = 0f,
            )
        }

        val scale = max(fw / vw, fh / vh)
        val scaledW = vw * scale
        val scaledH = vh * scale
        val maxDx = ((scaledW - fw) * 0.5f).coerceAtLeast(0f)
        val maxDy = ((scaledH - fh) * 0.5f).coerceAtLeast(0f)
        return TransformSpec(
            scaleX = scaledW / fw,
            scaleY = scaledH / fh,
            pivotX = pivotX,
            pivotY = pivotY,
            translateX = offsetX.toFloat().coerceIn(-maxDx, maxDx),
            translateY = offsetY.toFloat().coerceIn(-maxDy, maxDy),
        )
    }
}
