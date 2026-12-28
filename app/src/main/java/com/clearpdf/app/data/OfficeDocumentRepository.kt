package com.clearpdf.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.clearpdf.app.domain.ArchiveReadResult
import com.clearpdf.app.domain.DocumentType
import com.clearpdf.app.domain.DocxHtmlRenderer
import com.clearpdf.app.domain.DocxParser
import com.clearpdf.app.domain.MediaAsset
import com.clearpdf.app.domain.OoxmlArchive
import com.clearpdf.app.domain.ParsedDocx
import com.clearpdf.app.domain.ParsedPptx
import com.clearpdf.app.domain.PptxHtmlRenderer
import com.clearpdf.app.domain.PptxParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed class OfficeOpenResult {
    data class Success(val document: LoadedOfficeDocument) : OfficeOpenResult()
    data class Error(val reason: OfficeErrorReason, val cause: Throwable? = null) : OfficeOpenResult()
}

enum class OfficeErrorReason {
    UNAVAILABLE,
    CORRUPTED,
    ENCRYPTED_OR_LEGACY,
    TOO_LARGE
}

class LoadedOfficeDocument(
    val docType: DocumentType,
    val displayName: String,
    val fileSizeBytes: Long,
    val pageCount: Int,
    val mediaByKey: Map<String, MediaAsset>,
    private val docx: ParsedDocx? = null,
    private val pptx: ParsedPptx? = null
) {
    fun renderHtml(nightMode: Boolean): String {
        return when {
            docx != null -> DocxHtmlRenderer.render(docx, nightMode)
            pptx != null -> PptxHtmlRenderer.render(pptx, nightMode)
            else -> ""
        }
    }
}

class OfficeDocumentRepository(private val context: Context) {

    suspend fun open(uri: Uri, hintType: DocumentType? = null): OfficeOpenResult =
        withContext(Dispatchers.IO) {
            val metadata = queryMetadata(uri)
            val mimeType = try {
                context.contentResolver.getType(uri)
            } catch (_: Exception) {
                null
            }
            val detectedHint = hintType ?: DocumentType.fromMimeAndName(mimeType, metadata.displayName)

            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: return@withContext OfficeOpenResult.Error(OfficeErrorReason.UNAVAILABLE)

                val archiveResult = input.use { stream ->
                    OoxmlArchive.read(stream)
                }

                val archive = when (archiveResult) {
                    is ArchiveReadResult.Success -> archiveResult.archive
                    ArchiveReadResult.EncryptedOrLegacy -> {
                        return@withContext OfficeOpenResult.Error(OfficeErrorReason.ENCRYPTED_OR_LEGACY)
                    }
                    ArchiveReadResult.TooLarge -> {
                        return@withContext OfficeOpenResult.Error(OfficeErrorReason.TOO_LARGE)
                    }
                    ArchiveReadResult.Corrupted -> {
                        return@withContext OfficeOpenResult.Error(OfficeErrorReason.CORRUPTED)
                    }
                }

                val actualType = archive.detectDocumentType() ?: detectedHint
                when (actualType) {
                    DocumentType.DOCX -> {
                        val parsed = DocxParser.parse(archive)
                            ?: return@withContext OfficeOpenResult.Error(OfficeErrorReason.CORRUPTED)
                        OfficeOpenResult.Success(
                            LoadedOfficeDocument(
                                docType = DocumentType.DOCX,
                                displayName = metadata.displayName,
                                fileSizeBytes = metadata.sizeBytes,
                                pageCount = 0,
                                mediaByKey = parsed.mediaByKey,
                                docx = parsed
                            )
                        )
                    }
                    DocumentType.PPTX -> {
                        val parsed = PptxParser.parse(archive)
                            ?: return@withContext OfficeOpenResult.Error(OfficeErrorReason.CORRUPTED)
                        OfficeOpenResult.Success(
                            LoadedOfficeDocument(
                                docType = DocumentType.PPTX,
                                displayName = metadata.displayName,
                                fileSizeBytes = metadata.sizeBytes,
                                pageCount = parsed.slides.size,
                                mediaByKey = parsed.mediaByKey,
                                pptx = parsed
                            )
                        )
                    }
                    else -> OfficeOpenResult.Error(OfficeErrorReason.CORRUPTED)
                }
            } catch (ex: Exception) {
                OfficeOpenResult.Error(OfficeErrorReason.UNAVAILABLE, ex)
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
            ?: "Document"

        return UriMetadata(
            displayName = name?.takeIf { it.isNotBlank() } ?: fallbackName,
            sizeBytes = size
        )
    }

    private data class UriMetadata(
        val displayName: String,
        val sizeBytes: Long
    )
}
