package com.clearpdf.app.domain

data class RecentDocument(
    val uriString: String,
    val displayName: String,
    val fileSizeBytes: Long,
    val lastPage: Int,
    val pageCount: Int,
    val lastOpenedAt: Long,
    val hasPersistablePermission: Boolean,
    val docType: DocumentType = DocumentType.PDF
) {
    fun fingerprintKey(): String = fingerprint(displayName, fileSizeBytes)

    companion object {
        fun fingerprint(displayName: String, fileSizeBytes: Long): String {
            return "$displayName|$fileSizeBytes"
        }
    }
}
