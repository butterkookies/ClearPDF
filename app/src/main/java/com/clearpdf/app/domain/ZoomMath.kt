package com.clearpdf.app.domain

data class ZoomState(
    val scale: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f
)

object ZoomMath {
    const val DEFAULT_MIN_SCALE = 1f
    const val DEFAULT_MAX_SCALE = 5f
    const val DEFAULT_DOUBLE_TAP_SCALE = 2.5f

    fun clampPan(
        scale: Float,
        panX: Float,
        panY: Float,
        viewportW: Float,
        viewportH: Float
    ): Pair<Float, Float> {
        if (scale <= 1f || viewportW <= 0f || viewportH <= 0f) {
            return 0f to 0f
        }
        val maxPanX = (viewportW * (scale - 1f)) / 2f
        val maxPanY = (viewportH * (scale - 1f)) / 2f
        return panX.coerceIn(-maxPanX, maxPanX) to panY.coerceIn(-maxPanY, maxPanY)
    }

    fun applyPinch(
        current: ZoomState,
        scaleDelta: Float,
        focusX: Float,
        focusY: Float,
        viewportW: Float,
        viewportH: Float,
        minScale: Float = DEFAULT_MIN_SCALE,
        maxScale: Float = DEFAULT_MAX_SCALE
    ): ZoomState {
        if (viewportW <= 0f || viewportH <= 0f) {
            return current
        }
        val newScale = (current.scale * scaleDelta).coerceIn(minScale, maxScale)
        if (newScale <= 1.001f) {
            return ZoomState(scale = 1f, panX = 0f, panY = 0f)
        }
        val centerX = viewportW / 2f
        val centerY = viewportH / 2f
        val dx = focusX - centerX
        val dy = focusY - centerY
        val factor = newScale / current.scale

        val rawPanX = dx - (dx - current.panX) * factor
        val rawPanY = dy - (dy - current.panY) * factor
        val (clampedX, clampedY) = clampPan(newScale, rawPanX, rawPanY, viewportW, viewportH)
        return ZoomState(scale = newScale, panX = clampedX, panY = clampedY)
    }

    fun nextDoubleTapTarget(
        currentScale: Float,
        focusX: Float,
        focusY: Float,
        viewportW: Float,
        viewportH: Float,
        zoomedScale: Float = DEFAULT_DOUBLE_TAP_SCALE
    ): ZoomState {
        if (currentScale > 1.15f) {
            return ZoomState(scale = 1f, panX = 0f, panY = 0f)
        }
        val safeZoom = zoomedScale.coerceIn(DEFAULT_MIN_SCALE, DEFAULT_MAX_SCALE)
        val centerX = viewportW / 2f
        val centerY = viewportH / 2f
        val rawPanX = (centerX - focusX) * (safeZoom - 1f)
        val rawPanY = (centerY - focusY) * (safeZoom - 1f)
        val (clampedX, clampedY) = clampPan(safeZoom, rawPanX, rawPanY, viewportW, viewportH)
        return ZoomState(scale = safeZoom, panX = clampedX, panY = clampedY)
    }
}
