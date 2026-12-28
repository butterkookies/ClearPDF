package com.clearpdf.app.domain

enum class DocumentType(
    val mimeType: String,
    val label: String
) {
    PDF(
        mimeType = "application/pdf",
        label = "PDF"
    ),
    DOCX(
        mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        label = "DOCX"
    ),
    PPTX(
        mimeType = "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        label = "PPTX"
    );

    companion object {
        val ALL_SUPPORTED_MIME_TYPES: Array<String> = arrayOf(
            PDF.mimeType,
            DOCX.mimeType,
            PPTX.mimeType
        )

        fun fromMimeAndName(mimeType: String?, fileName: String?): DocumentType? {
            val normalizedMime = mimeType?.trim()?.lowercase()?.substringBefore(';')
            when (normalizedMime) {
                PDF.mimeType -> return PDF
                DOCX.mimeType -> return DOCX
                PPTX.mimeType -> return PPTX
            }

            val ext = fileName?.trim()?.lowercase()?.substringAfterLast('.', missingDelimiterValue = "")
            return when (ext) {
                "pdf" -> PDF
                "docx" -> DOCX
                "pptx" -> PPTX
                else -> null
            }
        }

        fun fromStoredName(raw: String?, fallbackFileName: String?): DocumentType {
            if (!raw.isNullOrBlank()) {
                entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }?.let { return it }
            }
            return fromMimeAndName(null, fallbackFileName) ?: PDF
        }
    }
}
