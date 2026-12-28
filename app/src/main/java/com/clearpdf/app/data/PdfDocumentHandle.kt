package com.clearpdf.app.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.clearpdf.app.domain.PageDimensions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class PdfDocumentHandle internal constructor(
    private val renderer: PdfRenderer,
    private val fileDescriptor: ParcelFileDescriptor,
    private val tempFile: File?,
    val displayName: String,
    val fileSizeBytes: Long,
    initialDimensions: List<PageDimensions>
) {
    val pageCount: Int = renderer.pageCount

    private val dimensions: Array<PageDimensions?> = Array(pageCount) { index ->
        initialDimensions.getOrNull(index)
    }
    private val fallbackDimensions: PageDimensions =
        initialDimensions.firstOrNull() ?: PageDimensions(width = 595, height = 842)

    private val renderMutex = Mutex()
    private val closed = AtomicBoolean(false)

    fun getPageDimensions(pageIndex: Int): PageDimensions {
        if (pageIndex !in 0 until pageCount) return fallbackDimensions
        return dimensions[pageIndex] ?: fallbackDimensions
    }

    suspend fun renderPage(
        pageIndex: Int,
        targetWidth: Int,
        targetHeight: Int
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (closed.get() || pageIndex !in 0 until pageCount) return@withContext null

        renderMutex.withLock {
            if (closed.get()) return@withLock null
            val safeWidth = targetWidth.coerceAtLeast(1)
            val safeHeight = targetHeight.coerceAtLeast(1)

            try {
                renderer.openPage(pageIndex).use { page ->
                    if (dimensions[pageIndex] == null && page.width > 0 && page.height > 0) {
                        dimensions[pageIndex] = PageDimensions(page.width, page.height)
                    }
                    val bitmap = Bitmap.createBitmap(
                        safeWidth,
                        safeHeight,
                        Bitmap.Config.ARGB_8888
                    )
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            } catch (_: IllegalStateException) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }

    suspend fun close() = withContext(Dispatchers.IO) {
        if (!closed.compareAndSet(false, true)) return@withContext
        renderMutex.withLock {
            try {
                renderer.close()
            } catch (_: Exception) {
            }
            try {
                fileDescriptor.close()
            } catch (_: Exception) {
            }
            try {
                tempFile?.delete()
            } catch (_: Exception) {
            }
        }
    }
}
