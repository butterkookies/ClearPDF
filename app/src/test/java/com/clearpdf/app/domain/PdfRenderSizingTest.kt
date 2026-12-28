package com.clearpdf.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfRenderSizingTest {

    @Test
    fun computeDisplayHeightPreservesAspectRatio() {
        // US Letter 612x792 at width 1080
        val height = PdfRenderSizing.computeDisplayHeight(612, 792, 1080)
        assertEquals(1398, height)
    }

    @Test
    fun computeDisplayHeightFallsBackToA4WhenDimensionsZero() {
        val height = PdfRenderSizing.computeDisplayHeight(0, 0, 1000)
        assertEquals(1414, height)
    }

    @Test
    fun computeRenderDimensionsRespectsMaxDimensionCap() {
        val (w, h) = PdfRenderSizing.computeRenderDimensions(
            pageWidth = 595,
            pageHeight = 842,
            viewportWidthPx = 1080,
            zoomScale = 4.5f,
            maxDimensionPx = 2560
        )
        assertTrue(w <= 2560)
        assertTrue(h <= 2560)
        assertEquals(2560, h)
    }

    @Test
    fun bucketZoomScaleGroupsNearbyScales() {
        assertEquals(1.0f, PdfRenderSizing.bucketZoomScale(1.05f), 0.001f)
        assertEquals(1.75f, PdfRenderSizing.bucketZoomScale(1.6f), 0.001f)
        assertEquals(2.5f, PdfRenderSizing.bucketZoomScale(2.5f), 0.001f)
        assertEquals(4.5f, PdfRenderSizing.bucketZoomScale(5.0f), 0.001f)
    }

    @Test
    fun computeCacheSizeBytesRespectsFloorAndCeiling() {
        val tinyHeap = 48L * 1024L * 1024L
        assertEquals(16 * 1024 * 1024, PdfRenderSizing.computeCacheSizeBytes(tinyHeap))

        val hugeHeap = 1024L * 1024L * 1024L
        assertEquals(96 * 1024 * 1024, PdfRenderSizing.computeCacheSizeBytes(hugeHeap))

        val mediumHeap = 256L * 1024L * 1024L
        val expected = (mediumHeap / 6L).toInt()
        assertEquals(expected, PdfRenderSizing.computeCacheSizeBytes(mediumHeap))
    }
}
