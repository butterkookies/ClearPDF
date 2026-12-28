package com.clearpdf.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomMathTest {

    @Test
    fun clampPanReturnsZeroAtBaseScale() {
        val (x, y) = ZoomMath.clampPan(
            scale = 1f,
            panX = 120f,
            panY = -80f,
            viewportW = 1000f,
            viewportH = 2000f
        )
        assertEquals(0f, x, 0.001f)
        assertEquals(0f, y, 0.001f)
    }

    @Test
    fun clampPanRespectsViewportBoundsWhenZoomed() {
        val (x, y) = ZoomMath.clampPan(
            scale = 2f,
            panX = 999f,
            panY = -1500f,
            viewportW = 1000f,
            viewportH = 2000f
        )
        // maxPanX = 1000 * (2 - 1) / 2 = 500, maxPanY = 2000 * (2 - 1) / 2 = 1000
        assertEquals(500f, x, 0.001f)
        assertEquals(-1000f, y, 0.001f)
    }

    @Test
    fun applyPinchClampsToMinAndMaxScale() {
        val zoomedOut = ZoomMath.applyPinch(
            current = ZoomState(scale = 1.2f, panX = 10f, panY = 10f),
            scaleDelta = 0.5f,
            focusX = 500f,
            focusY = 1000f,
            viewportW = 1000f,
            viewportH = 2000f
        )
        assertEquals(1f, zoomedOut.scale, 0.001f)
        assertEquals(0f, zoomedOut.panX, 0.001f)
        assertEquals(0f, zoomedOut.panY, 0.001f)

        val zoomedIn = ZoomMath.applyPinch(
            current = ZoomState(scale = 4f),
            scaleDelta = 2.5f,
            focusX = 500f,
            focusY = 1000f,
            viewportW = 1000f,
            viewportH = 2000f
        )
        assertEquals(ZoomMath.DEFAULT_MAX_SCALE, zoomedIn.scale, 0.001f)
    }

    @Test
    fun applyPinchKeepsFocusPointStableAtCenter() {
        val result = ZoomMath.applyPinch(
            current = ZoomState(scale = 1f, panX = 0f, panY = 0f),
            scaleDelta = 2f,
            focusX = 500f,
            focusY = 1000f,
            viewportW = 1000f,
            viewportH = 2000f
        )
        assertEquals(2f, result.scale, 0.001f)
        assertEquals(0f, result.panX, 0.001f)
        assertEquals(0f, result.panY, 0.001f)
    }

    @Test
    fun applyPinchShiftsPanTowardTopLeftWhenPinchingTopLeft() {
        val result = ZoomMath.applyPinch(
            current = ZoomState(scale = 1f, panX = 0f, panY = 0f),
            scaleDelta = 2f,
            focusX = 250f,
            focusY = 500f,
            viewportW = 1000f,
            viewportH = 2000f
        )
        assertEquals(2f, result.scale, 0.001f)
        assertTrue(result.panX > 0f)
        assertTrue(result.panY > 0f)
    }

    @Test
    fun doubleTapTogglesBetweenBaseAndZoomed() {
        val zoomed = ZoomMath.nextDoubleTapTarget(
            currentScale = 1f,
            focusX = 500f,
            focusY = 1000f,
            viewportW = 1000f,
            viewportH = 2000f
        )
        assertEquals(ZoomMath.DEFAULT_DOUBLE_TAP_SCALE, zoomed.scale, 0.001f)

        val reset = ZoomMath.nextDoubleTapTarget(
            currentScale = zoomed.scale,
            focusX = 300f,
            focusY = 400f,
            viewportW = 1000f,
            viewportH = 2000f
        )
        assertEquals(1f, reset.scale, 0.001f)
        assertEquals(0f, reset.panX, 0.001f)
        assertEquals(0f, reset.panY, 0.001f)
    }
}
