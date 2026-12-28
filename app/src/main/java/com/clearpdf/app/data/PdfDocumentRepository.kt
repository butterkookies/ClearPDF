package com.clearpdf.app.data

import android.content.Context
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.clearpdf.app.domain.PageDimensions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

sealed class OpenResult {
    data class Success(val handle: PdfDocumentHandle) : OpenResult()
    data object PasswordRequired : OpenResult()
    data class Error(val reason: OpenErrorReason, val cause: Throwable? = null) : OpenResult()
}

enum class OpenErrorReason {
    UNAVAILABLE,
    CORRUPTED,
    PASSWORD_UNSUPPORTED
}

class PdfDocumentRepository(private val context: Context) {

    private val cacheSubDir: File by lazy {
        File(context.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
    }

    suspend fun open(uri: Uri, password: String? = null): OpenResult = withContext(Dispatchers.IO) {
        cleanupStaleCacheFiles()

        val metadata = queryMetadata(uri)
        var tempFile: File? = null
        var pfd: ParcelFileDescriptor? = null

        try {
            pfd = try {
                context.contentResolver.openFileDescriptor(uri, "r")
            } catch (_: Exception) {
                null
            }

            if (pfd != null) {
                try {
                    val renderer = createRenderer(pfd, password)
                    return@withContext buildSuccess(renderer, pfd, null, metadata)
                } catch (sec: SecurityException) {
                    closeQuietly(pfd)
                    return@withContext handleSecurityException(sec, password)
                } catch (_: IOException) {
                    // Non-seekable stream (e.g. pipe from mail/chat/cloud app); fall back to cache copy.
                    closeQuietly(pfd)
                    pfd = null
                }
            }

            tempFile = copyToTempFile(uri)
                ?: return@withContext OpenResult.Error(OpenErrorReason.UNAVAILABLE)

            val filePfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd = filePfd
            val renderer = createRenderer(filePfd, password)
            buildSuccess(renderer, filePfd, tempFile, metadata)
        } catch (sec: SecurityException) {
            closeQuietly(pfd)
            tempFile?.delete()
            handleSecurityException(sec, password)
        } catch (io: IOException) {
            closeQuietly(pfd)
            tempFile?.delete()
            OpenResult.Error(OpenErrorReason.CORRUPTED, io)
        } catch (ex: Exception) {
            closeQuietly(pfd)
            tempFile?.delete()
            OpenResult.Error(OpenErrorReason.UNAVAILABLE, ex)
        }
    }

    private fun createRenderer(
        pfd: ParcelFileDescriptor,
        password: String?
    ): PdfRenderer {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && !password.isNullOrEmpty()) {
            val params = LoadParams.Builder()
                .setPassword(password)
                .build()
            PdfRenderer(pfd, params)
        } else {
            PdfRenderer(pfd)
        }
    }

    private fun handleSecurityException(
        sec: SecurityException,
        password: String?
    ): OpenResult {
        val message = sec.message.orEmpty().lowercase()
        val isPasswordRelated = message.contains("password") ||
            !password.isNullOrEmpty() ||
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

        return if (isPasswordRelated) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                OpenResult.PasswordRequired
            } else {
                OpenResult.Error(OpenErrorReason.PASSWORD_UNSUPPORTED, sec)
            }
        } else {
            OpenResult.Error(OpenErrorReason.UNAVAILABLE, sec)
        }
    }

    private fun buildSuccess(
        renderer: PdfRenderer,
        pfd: ParcelFileDescriptor,
        tempFile: File?,
        metadata: UriMetadata
    ): OpenResult {
        val pageCount = renderer.pageCount
        if (pageCount <= 0) {
            try {
                renderer.close()
            } catch (_: Exception) {
            }
            closeQuietly(pfd)
            tempFile?.delete()
            return OpenResult.Error(OpenErrorReason.CORRUPTED)
        }

        val probeCount = pageCount.coerceAtMost(MAX_EAGER_DIMENSION_PROBE)
        val initialDims = ArrayList<PageDimensions>(probeCount)
        for (i in 0 until probeCount) {
            renderer.openPage(i).use { page ->
                initialDims.add(PageDimensions(page.width, page.height))
            }
        }

        val finalSize = if (metadata.sizeBytes > 0L) {
            metadata.sizeBytes
        } else {
            tempFile?.length() ?: 0L
        }

        val handle = PdfDocumentHandle(
            renderer = renderer,
            fileDescriptor = pfd,
            tempFile = tempFile,
            displayName = metadata.displayName,
            fileSizeBytes = finalSize,
            initialDimensions = initialDims
        )
        return OpenResult.Success(handle)
    }

    private fun copyToTempFile(uri: Uri): File? {
        val target = File(cacheSubDir, "pdf_${System.currentTimeMillis()}.pdf")
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { src ->
                FileOutputStream(target).use { dst ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = src.read(buffer)
                        if (read < 0) break
                        dst.write(buffer, 0, read)
                    }
                    dst.flush()
                }
            }
            if (target.length() > 0L) target else {
                target.delete()
                null
            }
        } catch (_: Exception) {
            target.delete()
            null
        }
    }

    private fun queryMetadata(uri: Uri): UriMetadata {
        var name: String? = null
        var size = 0L

        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            name = cursor.getString(nameIdx)
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            size = cursor.getLong(sizeIdx)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (size <= 0L && uri.scheme == "file") {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val file = File(path)
                if (file.exists()) {
                    size = file.length()
                    if (name.isNullOrBlank()) {
                        name = file.name
                    }
                }
            }
        }

        val fallbackName = uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.takeIf { it.isNotBlank() }
            ?: "Document.pdf"

        return UriMetadata(
            displayName = name?.takeIf { it.isNotBlank() } ?: fallbackName,
            sizeBytes = size
        )
    }

    private fun cleanupStaleCacheFiles() {
        val cutoff = System.currentTimeMillis() - STALE_CACHE_MS
        cacheSubDir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    private fun closeQuietly(pfd: ParcelFileDescriptor?) {
        try {
            pfd?.close()
        } catch (_: Exception) {
        }
    }

    private data class UriMetadata(
        val displayName: String,
        val sizeBytes: Long
    )

    companion object {
        private const val CACHE_DIR_NAME = "pdf_cache"
        private const val STALE_CACHE_MS = 60L * 60L * 1000L
        private const val MAX_EAGER_DIMENSION_PROBE = 150
    }
}
