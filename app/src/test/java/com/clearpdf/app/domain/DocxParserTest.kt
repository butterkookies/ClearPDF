package com.clearpdf.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocxParserTest {

    @Test
    fun parsesHeadingsRunsListsTablesImagesAndEscapesHtml() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val zipBytes = buildZip(
            mapOf(
                "word/document.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                                xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                      <w:body>
                        <w:p>
                          <w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
                          <w:r><w:t>Project Brief</w:t></w:r>
                        </w:p>
                        <w:p>
                          <w:r>
                            <w:rPr><w:b/><w:i/><w:color w:val="2B5B84"/></w:rPr>
                            <w:t>Hello &lt;script&gt;alert(1)&lt;/script&gt;</w:t>
                          </w:r>
                        </w:p>
                        <w:p>
                          <w:hyperlink r:id="rId2">
                            <w:r><w:t>Open Link</w:t></w:r>
                          </w:hyperlink>
                        </w:p>
                        <w:p>
                          <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
                          <w:r><w:t>First item</w:t></w:r>
                        </w:p>
                        <w:p>
                          <w:r><w:drawing><a:blip r:embed="rId1"/></w:drawing></w:r>
                        </w:p>
                        <w:tbl>
                          <w:tr>
                            <w:tc>
                              <w:tcPr><w:gridSpan w:val="2"/></w:tcPr>
                              <w:p><w:r><w:t>Merged Cell</w:t></w:r></w:p>
                            </w:tc>
                          </w:tr>
                        </w:tbl>
                      </w:body>
                    </w:document>
                """.trimIndent().toByteArray(),
                "word/_rels/document.xml.rels" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/logo.png"/>
                      <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://example.com" TargetMode="External"/>
                    </Relationships>
                """.trimIndent().toByteArray(),
                "word/numbering.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:abstractNum w:abstractNumId="10">
                        <w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/></w:lvl>
                      </w:abstractNum>
                      <w:num w:numId="1"><w:abstractNumId w:val="10"/></w:num>
                    </w:numbering>
                """.trimIndent().toByteArray(),
                "word/media/logo.png" to pngBytes
            )
        )

        val result = OoxmlArchive.read(ByteArrayInputStream(zipBytes))
        assertTrue(result is ArchiveReadResult.Success)
        val archive = (result as ArchiveReadResult.Success).archive
        assertEquals(DocumentType.DOCX, archive.detectDocumentType())

        val parsed = DocxParser.parse(archive)
        assertNotNull(parsed)
        val html = DocxHtmlRenderer.render(parsed!!, nightMode = false)

        assertTrue(html.contains("<h1"))
        assertTrue(html.contains("Project Brief"))
        assertTrue(html.contains("<strong>"))
        assertTrue(html.contains("<em>"))
        assertTrue(html.contains("#2B5B84"))
        assertFalse(html.contains("<script>alert(1)</script>"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertTrue(html.contains("""href="https://example.com""""))
        assertTrue(html.contains("<ol>"))
        assertTrue(html.contains("First item"))
        assertTrue(html.contains("""colspan="2""""))
        assertTrue(html.contains("Merged Cell"))
        assertTrue(html.contains("https://appassets.clearpdf.local/media/word_media_logo.png"))
    }

    @Test
    fun detectsOle2LegacyOrEncryptedFile() {
        val oleHeader = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte(),
            0x00, 0x00
        )
        val result = OoxmlArchive.read(ByteArrayInputStream(oleHeader))
        assertEquals(ArchiveReadResult.EncryptedOrLegacy, result)
    }

    @Test
    fun rejectsCorruptedNonZipBytes() {
        val result = OoxmlArchive.read(ByteArrayInputStream("not a docx".toByteArray()))
        assertEquals(ArchiveReadResult.Corrupted, result)
    }

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
