package com.clearpdf.app.domain

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PageDimensions(
    val width: Int,
    val height: Int
)

object PdfRenderSizing {
    private const val DEFAULT_A4_RATIO = 1.4142135f
    private const val MIN_CACHE_BYTES = 16L * 1024L * 1024L
    private const val MAX_CACHE_BYTES = 96L * 1024L * 1024L

    private val ZOOM_BUCKETS = floatArrayOf(1.0f, 1.75f, 2.5f, 3.5f, 4.5f)

    fun bucketZoomScale(zoomScale: Float): Float {
        val clamped = zoomScale.coerceIn(1.0f, 5.0f)
        for (bucket in ZOOM_BUCKETS) {
            if (clamped <= bucket + 0.12f) {
                return bucket
            }
        }
        return ZOOM_BUCKETS.last()
    }

    fun computeDisplayHeight(
        pageWidth: Int,
        pageHeight: Int,
        targetWidthPx: Int
    ): Int {
        val safeTargetWidth = max(1, targetWidthPx)
        val ratio = if (pageWidth > 0 && pageHeight > 0) {
            pageHeight.toFloat() / pageWidth.toFloat()
        } else {
            DEFAULT_A4_RATIO
        }
        return max(1, (safeTargetWidth * ratio).roundToInt())
    }

    fun computeRenderDimensions(
        pageWidth: Int,
        pageHeight: Int,
        viewportWidthPx: Int,
        zoomScale: Float,
        maxDimensionPx: Int = 2560
    ): Pair<Int, Int> {
        val safeViewport = max(1, viewportWidthPx)
        val safeMaxDim = max(256, maxDimensionPx)
        val bucket = bucketZoomScale(zoomScale)

        val ratio = if (pageWidth > 0 && pageHeight > 0) {
            pageHeight.toFloat() / pageWidth.toFloat()
        } else {
            DEFAULT_A4_RATIO
        }

        var width = (safeViewport * bucket).roundToInt().coerceAtLeast(1)
        var height = (width * ratio).roundToInt().coerceAtLeast(1)

        val largest = max(width, height)
        if (largest > safeMaxDim) {
            val downscale = safeMaxDim.toFloat() / largest.toFloat()
            width = max(1, (width * downscale).roundToInt())
            height = max(1, (height * downscale).roundToInt())
        }

        return width to height
    }

    fun computeCacheSizeBytes(maxHeapBytes: Long): Int {
        val target = maxHeapBytes / 6L
        return min(max(target, MIN_CACHE_BYTES), MAX_CACHE_BYTES).toInt()
    }
}
