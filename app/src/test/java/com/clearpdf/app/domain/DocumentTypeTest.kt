package com.clearpdf.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentTypeTest {

    @Test
    fun detectsTypeFromMimeTypes() {
        assertEquals(DocumentType.PDF, DocumentType.fromMimeAndName("application/pdf", null))
        assertEquals(
            DocumentType.DOCX,
            DocumentType.fromMimeAndName(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                null
            )
        )
        assertEquals(
            DocumentType.PPTX,
            DocumentType.fromMimeAndName(
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                null
            )
        )
    }

    @Test
    fun detectsTypeFromFileExtensionWhenMimeGeneric() {
        assertEquals(DocumentType.PDF, DocumentType.fromMimeAndName("application/octet-stream", "manual.PDF"))
        assertEquals(DocumentType.DOCX, DocumentType.fromMimeAndName("application/octet-stream", "notes.docx"))
        assertEquals(DocumentType.PPTX, DocumentType.fromMimeAndName("application/octet-stream", "deck.pptx"))
        assertNull(DocumentType.fromMimeAndName("application/octet-stream", "image.png"))
    }

    @Test
    fun fromStoredNameHandlesLegacyEntries() {
        assertEquals(DocumentType.PDF, DocumentType.fromStoredName(null, "old_report.pdf"))
        assertEquals(DocumentType.DOCX, DocumentType.fromStoredName("", "essay.docx"))
        assertEquals(DocumentType.PPTX, DocumentType.fromStoredName("PPTX", "slides.bin"))
    }
}
