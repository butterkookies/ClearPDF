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

class PptxParserTest {

    @Test
    fun respectsPresentationOrderInheritsLayoutAndRendersNotesAndImages() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val zipBytes = buildZip(
            mapOf(
                "ppt/presentation.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <p:sldIdLst>
                        <p:sldId id="256" r:id="rId2"/>
                        <p:sldId id="257" r:id="rId1"/>
                      </p:sldIdLst>
                      <p:sldSz cx="12192000" cy="6858000"/>
                    </p:presentation>
                """.trimIndent().toByteArray(),
                "ppt/_rels/presentation.xml.rels" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
                      <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide2.xml"/>
                    </Relationships>
                """.trimIndent().toByteArray(),
                "ppt/slides/slide2.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                           xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                           xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <p:cSld>
                        <p:bg><p:bgPr><a:solidFill><a:srgbClr val="F0F4F8"/></a:solidFill></p:bgPr></p:bg>
                        <p:spTree>
                          <p:sp>
                            <p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                            <p:spPr/>
                            <p:txBody>
                              <a:p><a:r><a:t>Cover Slide First &lt;b&gt;</a:t></a:r></a:p>
                            </p:txBody>
                          </p:sp>
                          <p:pic>
                            <p:blipFill><a:blip r:embed="rIdImg"/></p:blipFill>
                            <p:spPr>
                              <a:xfrm><a:off x="1000000" y="2500000"/><a:ext cx="3000000" cy="2000000"/></a:xfrm>
                            </p:spPr>
                          </p:pic>
                        </p:spTree>
                      </p:cSld>
                    </p:sld>
                """.trimIndent().toByteArray(),
                "ppt/slides/_rels/slide2.xml.rels" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rIdLay" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
                      <Relationship Id="rIdImg" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/pic1.png"/>
                      <Relationship Id="rIdNotes" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/notesSlide" Target="../notesSlides/notesSlide1.xml"/>
                    </Relationships>
                """.trimIndent().toByteArray(),
                "ppt/slideLayouts/slideLayout1.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <p:sldLayout xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                                 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                      <p:cSld>
                        <p:spTree>
                          <p:sp>
                            <p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                            <p:spPr>
                              <a:xfrm><a:off x="500000" y="400000"/><a:ext cx="10000000" cy="1200000"/></a:xfrm>
                            </p:spPr>
                          </p:sp>
                        </p:spTree>
                      </p:cSld>
                    </p:sldLayout>
                """.trimIndent().toByteArray(),
                "ppt/notesSlides/notesSlide1.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <p:notes xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                             xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                      <p:cSld>
                        <p:spTree>
                          <p:sp>
                            <p:nvSpPr><p:nvPr><p:ph type="body"/></p:nvPr></p:nvSpPr>
                            <p:txBody><a:p><a:r><a:t>Mention Q4 growth.</a:t></a:r></a:p></p:txBody>
                          </p:sp>
                        </p:spTree>
                      </p:cSld>
                    </p:notes>
                """.trimIndent().toByteArray(),
                "ppt/slides/slide1.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                           xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                      <p:cSld>
                        <p:spTree>
                          <p:sp>
                            <p:spPr>
                              <a:xfrm><a:off x="500000" y="500000"/><a:ext cx="8000000" cy="1500000"/></a:xfrm>
                            </p:spPr>
                            <p:txBody>
                              <a:p><a:r><a:t>Second Slide Content</a:t></a:r></a:p>
                            </p:txBody>
                          </p:sp>
                        </p:spTree>
                      </p:cSld>
                    </p:sld>
                """.trimIndent().toByteArray(),
                "ppt/media/pic1.png" to pngBytes
            )
        )

        val result = OoxmlArchive.read(ByteArrayInputStream(zipBytes))
        assertTrue(result is ArchiveReadResult.Success)
        val archive = (result as ArchiveReadResult.Success).archive
        assertEquals(DocumentType.PPTX, archive.detectDocumentType())

        val parsed = PptxParser.parse(archive)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.slides.size)

        val html = PptxHtmlRenderer.render(parsed, nightMode = false)
        val coverPos = html.indexOf("Cover Slide First")
        val secondPos = html.indexOf("Second Slide Content")
        assertTrue("Expected slide2 before slide1 per sldIdLst", coverPos in 0 until secondPos)
        assertFalse(html.contains("Cover Slide First <b>"))
        assertTrue(html.contains("Cover Slide First &lt;b&gt;"))
        assertTrue(html.contains("Mention Q4 growth."))
        assertTrue(html.contains("https://appassets.clearpdf.local/media/ppt_media_pic1.png"))
        assertTrue(html.contains("#F0F4F8"))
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
