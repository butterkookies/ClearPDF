package com.clearpdf.app.data

import com.clearpdf.app.domain.DocumentType
import com.clearpdf.app.domain.RecentDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentDocumentsStoreTest {

    @Test
    fun encodeDecodeRecentsRoundTrip() {
        val docs = listOf(
            RecentDocument(
                uriString = "content://downloads/1",
                displayName = "Report.pdf",
                fileSizeBytes = 102400L,
                lastPage = 3,
                pageCount = 12,
                lastOpenedAt = 2000L,
                hasPersistablePermission = true
            ),
            RecentDocument(
                uriString = "content://downloads/2",
                displayName = "Notes.pdf",
                fileSizeBytes = 4096L,
                lastPage = 0,
                pageCount = 2,
                lastOpenedAt = 1000L,
                hasPersistablePermission = false
            )
        )

        val json = RecentDocumentsCodec.encodeRecents(docs)
        val decoded = RecentDocumentsCodec.decodeRecents(json)
        assertEquals(docs, decoded)
    }

    @Test
    fun upsertDeduplicatesAndMovesToFront() {
        val old = RecentDocument("content://a", "A.pdf", 100L, 1, 5, 100L, true)
        val other = RecentDocument("content://b", "B.pdf", 200L, 2, 10, 200L, true)
        val updated = old.copy(lastPage = 4, lastOpenedAt = 300L)

        val result = RecentDocumentsCodec.upsertRecent(listOf(other, old), updated)
        assertEquals(2, result.size)
        assertEquals("content://a", result[0].uriString)
        assertEquals(4, result[0].lastPage)
    }

    @Test
    fun upsertCapsMaximumSize() {
        val existing = (1..35).map { i ->
            RecentDocument("content://$i", "Doc$i.pdf", i.toLong(), 0, 1, i.toLong(), true)
        }
        val incoming = RecentDocument("content://99", "Newest.pdf", 99L, 0, 1, 99L, true)

        val result = RecentDocumentsCodec.upsertRecent(existing, incoming, maxCount = 30)
        assertEquals(30, result.size)
        assertEquals("content://99", result.first().uriString)
    }

    @Test
    fun resolveSavedPageFallsBackToFingerprint() {
        val progress = mapOf(
            RecentDocument.fingerprint("Invoice.pdf", 55512L) to 7
        )
        val resolved = RecentDocumentsCodec.resolveSavedPage(
            uriString = "content://temp-provider/new-token",
            fingerprintKey = RecentDocument.fingerprint("Invoice.pdf", 55512L),
            progress = progress
        )
        assertEquals(7, resolved)
    }

    @Test
    fun decodeRecentsHandlesInvalidJsonGracefully() {
        assertTrue(RecentDocumentsCodec.decodeRecents("not json").isEmpty())
        assertTrue(RecentDocumentsCodec.decodeRecents(null).isEmpty())
        assertTrue(RecentDocumentsCodec.decodeProgress("{broken").isEmpty())
    }

    @Test
    fun encodeDecodePreservesDocTypeAndSupportsLegacyEntries() {
        val docs = listOf(
            RecentDocument("content://1", "deck.pptx", 5000L, 2, 10, 3000L, true, DocumentType.PPTX),
            RecentDocument("content://2", "brief.docx", 3000L, 0, 0, 2000L, true, DocumentType.DOCX)
        )
        val decoded = RecentDocumentsCodec.decodeRecents(RecentDocumentsCodec.encodeRecents(docs))
        assertEquals(DocumentType.PPTX, decoded[0].docType)
        assertEquals(DocumentType.DOCX, decoded[1].docType)

        val legacyJson = """[{"uri":"content://old","name":"legacy.pdf","size":100,"lastPage":1,"pageCount":5,"openedAt":1000,"persistable":true}]"""
        val legacy = RecentDocumentsCodec.decodeRecents(legacyJson)
        assertEquals(1, legacy.size)
        assertEquals(DocumentType.PDF, legacy[0].docType)
    }
}
