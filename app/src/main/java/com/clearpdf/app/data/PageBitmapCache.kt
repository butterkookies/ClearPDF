package com.clearpdf.app.data

import android.graphics.Bitmap
import android.util.LruCache
import com.clearpdf.app.domain.PdfRenderSizing

class PageBitmapCache(
    maxBytes: Int = PdfRenderSizing.computeCacheSizeBytes(Runtime.getRuntime().maxMemory())
) {
    private val cache = object : LruCache<String, Bitmap>(maxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.allocationByteCount
        }
    }

    private fun key(pageIndex: Int, renderWidth: Int): String = "$pageIndex@$renderWidth"

    fun get(pageIndex: Int, renderWidth: Int): Bitmap? {
        val bitmap = cache.get(key(pageIndex, renderWidth))
        return if (bitmap != null && !bitmap.isRecycled) bitmap else null
    }

    fun getBestAvailable(pageIndex: Int): Bitmap? {
        val prefix = "$pageIndex@"
        var best: Bitmap? = null
        val snapshot = cache.snapshot()
        for ((k, bmp) in snapshot) {
            if (k.startsWith(prefix) && !bmp.isRecycled) {
                if (best == null || bmp.width > best.width) {
                    best = bmp
                }
            }
        }
        return best
    }

    fun put(pageIndex: Int, renderWidth: Int, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            cache.put(key(pageIndex, renderWidth), bitmap)
        }
    }

    fun clear() {
        cache.evictAll()
    }
}
