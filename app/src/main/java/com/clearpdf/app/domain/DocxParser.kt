package com.clearpdf.app.domain

import org.w3c.dom.Element

data class ParsedDocx(
    val blocks: List<DocxBlock>,
    val mediaByKey: Map<String, MediaAsset>
)

sealed class DocxBlock {
    data class Paragraph(
        val headingLevel: Int? = null,
        val alignment: String? = null,
        val indentLeftPt: Float = 0f,
        val listType: DocxListType? = null,
        val listLevel: Int = 0,
        val runs: List<DocxInline> = emptyList()
    ) : DocxBlock()

    data class Table(
        val rows: List<DocxTableRow>
    ) : DocxBlock()

    data object PageBreak : DocxBlock()
}

enum class DocxListType {
    BULLET,
    NUMBERED
}

data class DocxTableRow(
    val cells: List<DocxTableCell>
)

data class DocxTableCell(
    val colSpan: Int,
    val backgroundHex: String?,
    val blocks: List<DocxBlock>
)

sealed class DocxInline {
    data class Text(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val colorHex: String? = null,
        val highlight: String? = null,
        val fontSizePt: Float? = null,
        val vertAlign: String? = null
    ) : DocxInline()

    data class Link(
        val href: String,
        val children: List<DocxInline>
    ) : DocxInline()

    data class Image(
        val mediaKey: String,
        val alt: String = ""
    ) : DocxInline()

    data object LineBreak : DocxInline()
    data object Tab : DocxInline()
}

object DocxParser {
    private const val DOC_PATH = "word/document.xml"
    private const val DOC_RELS_PATH = "word/_rels/document.xml.rels"
    private const val NUMBERING_PATH = "word/numbering.xml"
    private const val STYLES_PATH = "word/styles.xml"

    private val HIGHLIGHT_COLORS = mapOf(
        "yellow" to "#FFF59D",
        "green" to "#C8E6C9",
        "cyan" to "#B2EBF2",
        "magenta" to "#F8BBD0",
        "blue" to "#BBDEFB",
        "red" to "#FFCDD2",
        "darkblue" to "#90CAF9",
        "darkcyan" to "#80DEEA",
        "darkgreen" to "#A5D6A7",
        "darkmagenta" to "#E1BEE7",
        "darkred" to "#EF9A9A",
        "darkyellow" to "#FFE082",
        "darkgray" to "#CFD8DC",
        "lightgray" to "#ECEFF1"
    )

    fun parse(archive: OoxmlArchive): ParsedDocx? {
        val doc = archive.getXml(DOC_PATH) ?: return null
        val body = OoxmlXml.firstChild(doc.documentElement, "body") ?: return null

        val rels = archive.getRelationships(DOC_RELS_PATH)
        val numberingMap = parseNumberingMap(archive)
        val styleHeadings = parseStyleHeadings(archive)

        val blocks = ArrayList<DocxBlock>()
        for (child in OoxmlXml.childElements(body)) {
            when (OoxmlXml.localName(child)) {
                "p" -> parseParagraph(child, archive, rels, numberingMap, styleHeadings, blocks)
                "tbl" -> blocks.add(parseTable(child, archive, rels, numberingMap, styleHeadings))
                "sdt" -> {
                    val content = OoxmlXml.firstChild(child, "sdtContent")
                    if (content != null) {
                        for (inner in OoxmlXml.childElements(content)) {
                            when (OoxmlXml.localName(inner)) {
                                "p" -> parseParagraph(inner, archive, rels, numberingMap, styleHeadings, blocks)
                                "tbl" -> blocks.add(parseTable(inner, archive, rels, numberingMap, styleHeadings))
                            }
                        }
                    }
                }
            }
        }

        return ParsedDocx(blocks = blocks, mediaByKey = archive.mediaByKey)
    }

    private fun parseParagraph(
        el: Element,
        archive: OoxmlArchive,
        rels: Map<String, RelEntry>,
        numberingMap: Map<String, Map<Int, DocxListType>>,
        styleHeadings: Map<String, Int>,
        outBlocks: MutableList<DocxBlock>
    ) {
        val pPr = OoxmlXml.firstChild(el, "pPr")
        val pStyleVal = OoxmlXml.attr(OoxmlXml.firstChild(pPr, "pStyle"), "val")
        val headingLevel = resolveHeadingLevel(pStyleVal, styleHeadings)

        val jcVal = OoxmlXml.attr(OoxmlXml.firstChild(pPr, "jc"), "val")?.lowercase()
        val alignment = when (jcVal) {
            "center" -> "center"
            "right", "end" -> "right"
            "both", "distribute" -> "justify"
            "left", "start" -> "left"
            else -> null
        }

        val indEl = OoxmlXml.firstChild(pPr, "ind")
        val leftTwips = (OoxmlXml.attr(indEl, "left") ?: OoxmlXml.attr(indEl, "start"))?.toFloatOrNull() ?: 0f
        val indentLeftPt = (leftTwips / 20f).coerceIn(0f, 180f)

        var listType: DocxListType? = null
        var listLevel = 0
        val numPr = OoxmlXml.firstChild(pPr, "numPr")
        if (numPr != null) {
            val ilvl = OoxmlXml.attr(OoxmlXml.firstChild(numPr, "ilvl"), "val")?.toIntOrNull() ?: 0
            val numId = OoxmlXml.attr(OoxmlXml.firstChild(numPr, "numId"), "val")
            if (numId != null && numId != "0") {
                listLevel = ilvl.coerceIn(0, 6)
                listType = numberingMap[numId]?.get(listLevel)
                    ?: numberingMap[numId]?.get(0)
                    ?: DocxListType.BULLET
            }
        }

        val runs = ArrayList<DocxInline>()
        var hasPageBreak = false

        for (child in OoxmlXml.childElements(el)) {
            when (OoxmlXml.localName(child)) {
                "r" -> {
                    val pageBreakInRun = parseRun(child, archive, rels, runs)
                    if (pageBreakInRun) hasPageBreak = true
                }
                "hyperlink" -> {
                    val rId = OoxmlXml.relIdAttr(child, "id")
                    val href = rId?.let { rels[it] }?.takeIf { it.isExternal }
                        ?.let { OoxmlXml.sanitizeExternalHref(it.target) }
                    val linkChildren = ArrayList<DocxInline>()
                    for (linkChild in OoxmlXml.childElements(child)) {
                        if (OoxmlXml.localName(linkChild) == "r") {
                            if (parseRun(linkChild, archive, rels, linkChildren)) {
                                hasPageBreak = true
                            }
                        }
                    }
                    if (href != null && linkChildren.isNotEmpty()) {
                        runs.add(DocxInline.Link(href, linkChildren))
                    } else {
                        runs.addAll(linkChildren)
                    }
                }
            }
        }

        if (runs.isNotEmpty()) {
            outBlocks.add(
                DocxBlock.Paragraph(
                    headingLevel = headingLevel,
                    alignment = alignment,
                    indentLeftPt = indentLeftPt,
                    listType = listType,
                    listLevel = listLevel,
                    runs = runs
                )
            )
        } else if (headingLevel == null && listType == null && !hasPageBreak) {
            // Preserve intentional blank spacing paragraph minimally.
            outBlocks.add(DocxBlock.Paragraph(runs = listOf(DocxInline.Text(""))))
        }

        if (hasPageBreak) {
            outBlocks.add(DocxBlock.PageBreak)
        }
    }

    private fun parseRun(
        el: Element,
        archive: OoxmlArchive,
        rels: Map<String, RelEntry>,
        out: MutableList<DocxInline>
    ): Boolean {
        val rPr = OoxmlXml.firstChild(el, "rPr")
        val bold = OoxmlXml.isToggleEnabled(OoxmlXml.firstChild(rPr, "b"))
        val italic = OoxmlXml.isToggleEnabled(OoxmlXml.firstChild(rPr, "i"))
        val underlineEl = OoxmlXml.firstChild(rPr, "u")
        val underline = underlineEl != null &&
            !OoxmlXml.attr(underlineEl, "val").equals("none", ignoreCase = true)
        val strike = OoxmlXml.isToggleEnabled(OoxmlXml.firstChild(rPr, "strike")) ||
            OoxmlXml.isToggleEnabled(OoxmlXml.firstChild(rPr, "dstrike"))
        val colorHex = OoxmlXml.sanitizeHexColor(OoxmlXml.attr(OoxmlXml.firstChild(rPr, "color"), "val"))
        val highlightName = OoxmlXml.attr(OoxmlXml.firstChild(rPr, "highlight"), "val")?.lowercase()
        val highlight = highlightName?.let { HIGHLIGHT_COLORS[it] }
        val szHalfPts = OoxmlXml.attr(OoxmlXml.firstChild(rPr, "sz"), "val")?.toFloatOrNull()
        val fontSizePt = szHalfPts?.let { (it / 2f).coerceIn(7f, 72f) }
        val vertAlign = OoxmlXml.attr(OoxmlXml.firstChild(rPr, "vertAlign"), "val")?.lowercase()

        var hasPageBreak = false

        for (child in OoxmlXml.childElements(el)) {
            when (OoxmlXml.localName(child)) {
                "t" -> {
                    val txt = child.textContent ?: ""
                    if (txt.isNotEmpty()) {
                        out.add(
                            DocxInline.Text(
                                text = txt,
                                bold = bold,
                                italic = italic,
                                underline = underline,
                                strike = strike,
                                colorHex = colorHex,
                                highlight = highlight,
                                fontSizePt = fontSizePt,
                                vertAlign = vertAlign
                            )
                        )
                    }
                }
                "tab" -> out.add(DocxInline.Tab)
                "br" -> {
                    if (OoxmlXml.attr(child, "type").equals("page", ignoreCase = true)) {
                        hasPageBreak = true
                    } else {
                        out.add(DocxInline.LineBreak)
                    }
                }
                "drawing", "pict" -> {
                    val blips = OoxmlXml.findDescendants(child, "blip")
                    for (blip in blips) {
                        val embedId = OoxmlXml.attr(blip, "embed") ?: continue
                        resolveImageAsset(embedId, archive, rels)?.let { key ->
                            out.add(DocxInline.Image(mediaKey = key))
                        }
                    }
                    val vmlImages = OoxmlXml.findDescendants(child, "imagedata")
                    for (imgData in vmlImages) {
                        val rId = OoxmlXml.relIdAttr(imgData, "id") ?: continue
                        resolveImageAsset(rId, archive, rels)?.let { key ->
                            out.add(DocxInline.Image(mediaKey = key))
                        }
                    }
                }
            }
        }

        return hasPageBreak
    }

    private fun parseTable(
        el: Element,
        archive: OoxmlArchive,
        rels: Map<String, RelEntry>,
        numberingMap: Map<String, Map<Int, DocxListType>>,
        styleHeadings: Map<String, Int>
    ): DocxBlock.Table {
        val rows = ArrayList<DocxTableRow>()
        for (tr in OoxmlXml.childElements(el, "tr")) {
            val cells = ArrayList<DocxTableCell>()
            for (tc in OoxmlXml.childElements(tr, "tc")) {
                val tcPr = OoxmlXml.firstChild(tc, "tcPr")
                val gridSpan = OoxmlXml.attr(OoxmlXml.firstChild(tcPr, "gridSpan"), "val")
                    ?.toIntOrNull()?.coerceIn(1, 20) ?: 1
                val bgHex = OoxmlXml.sanitizeHexColor(
                    OoxmlXml.attr(OoxmlXml.firstChild(tcPr, "shd"), "fill")
                )

                val cellBlocks = ArrayList<DocxBlock>()
                for (child in OoxmlXml.childElements(tc)) {
                    when (OoxmlXml.localName(child)) {
                        "p" -> parseParagraph(child, archive, rels, numberingMap, styleHeadings, cellBlocks)
                        "tbl" -> cellBlocks.add(parseTable(child, archive, rels, numberingMap, styleHeadings))
                    }
                }
                cells.add(DocxTableCell(colSpan = gridSpan, backgroundHex = bgHex, blocks = cellBlocks))
            }
            if (cells.isNotEmpty()) {
                rows.add(DocxTableRow(cells))
            }
        }
        return DocxBlock.Table(rows)
    }

    private fun resolveImageAsset(
        rId: String,
        archive: OoxmlArchive,
        rels: Map<String, RelEntry>
    ): String? {
        val rel = rels[rId] ?: return null
        if (rel.isExternal) return null
        val targetPath = OoxmlArchive.resolveTargetPath(DOC_PATH, rel.target)
        return archive.mediaByPath[targetPath]?.key
    }

    private fun parseNumberingMap(archive: OoxmlArchive): Map<String, Map<Int, DocxListType>> {
        val doc = archive.getXml(NUMBERING_PATH) ?: return emptyMap()
        val root = doc.documentElement ?: return emptyMap()

        val abstractFormats = HashMap<String, Map<Int, DocxListType>>()
        for (abs in OoxmlXml.childElements(root, "abstractNum")) {
            val absId = OoxmlXml.attr(abs, "abstractNumId") ?: continue
            val levels = HashMap<Int, DocxListType>()
            for (lvl in OoxmlXml.childElements(abs, "lvl")) {
                val ilvl = OoxmlXml.attr(lvl, "ilvl")?.toIntOrNull() ?: continue
                val numFmt = OoxmlXml.attr(OoxmlXml.firstChild(lvl, "numFmt"), "val")?.lowercase()
                levels[ilvl] = when (numFmt) {
                    "decimal", "lowerletter", "upperletter", "lowerroman", "upperroman",
                    "decimalzero", "ordinal" -> DocxListType.NUMBERED
                    else -> DocxListType.BULLET
                }
            }
            abstractFormats[absId] = levels
        }

        val numMap = HashMap<String, Map<Int, DocxListType>>()
        for (num in OoxmlXml.childElements(root, "num")) {
            val numId = OoxmlXml.attr(num, "numId") ?: continue
            val absId = OoxmlXml.attr(OoxmlXml.firstChild(num, "abstractNumId"), "val") ?: continue
            abstractFormats[absId]?.let { numMap[numId] = it }
        }
        return numMap
    }

    private fun parseStyleHeadings(archive: OoxmlArchive): Map<String, Int> {
        val doc = archive.getXml(STYLES_PATH) ?: return emptyMap()
        val root = doc.documentElement ?: return emptyMap()
        val map = HashMap<String, Int>()
        for (style in OoxmlXml.childElements(root, "style")) {
            val styleId = OoxmlXml.attr(style, "styleId") ?: continue
            val name = OoxmlXml.attr(OoxmlXml.firstChild(style, "name"), "val") ?: continue
            headingLevelFromName(name)?.let { map[styleId] = it }
        }
        return map
    }

    private fun resolveHeadingLevel(styleId: String?, styleHeadings: Map<String, Int>): Int? {
        if (styleId.isNullOrBlank()) return null
        return styleHeadings[styleId] ?: headingLevelFromName(styleId)
    }

    private fun headingLevelFromName(name: String): Int? {
        val clean = name.trim().lowercase().replace(" ", "")
        return when (clean) {
            "title", "heading1" -> 1
            "subtitle", "heading2" -> 2
            "heading3" -> 3
            "heading4" -> 4
            "heading5" -> 5
            "heading6" -> 6
            else -> null
        }
    }
}

object DocxHtmlRenderer {

    fun render(doc: ParsedDocx, nightMode: Boolean): String {
        val bgCanvas = if (nightMode) "#0B0C0E" else "#E9E8E3"
        val bgPaper = if (nightMode) "#1B1D21" else "#FFFFFF"
        val fgText = if (nightMode) "#ECEEF2" else "#1E2024"
        val fgMuted = if (nightMode) "#9CA1AA" else "#64686F"
        val border = if (nightMode) "#2D3138" else "#DEDCD6"
        val linkColor = if (nightMode) "#7FB2E5" else "#2B5B84"

        val sb = StringBuilder(4096)
        sb.append(
            """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8">
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes">
              <style>
                * { box-sizing: border-box; }
                html, body {
                  margin: 0;
                  padding: 0;
                  background: $bgCanvas;
                  color: $fgText;
                  font-family: -apple-system, Roboto, "Noto Sans", sans-serif;
                  font-size: 15px;
                  line-height: 1.55;
                  -webkit-text-size-adjust: 100%;
                }
                .page {
                  background: $bgPaper;
                  max-width: 820px;
                  margin: 12px auto 28px auto;
                  padding: 24px 20px 36px 20px;
                  border-radius: 4px;
                  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.12);
                  word-wrap: break-word;
                  overflow-wrap: break-word;
                }
                p { margin: 0 0 0.7em 0; min-height: 0.7em; }
                h1 { font-size: 1.55em; line-height: 1.25; margin: 0.8em 0 0.45em 0; }
                h2 { font-size: 1.32em; line-height: 1.3; margin: 0.75em 0 0.4em 0; }
                h3 { font-size: 1.15em; line-height: 1.32; margin: 0.7em 0 0.35em 0; }
                h4, h5, h6 { font-size: 1.02em; margin: 0.6em 0 0.3em 0; }
                ul, ol { margin: 0.3em 0 0.75em 0; padding-left: 1.5em; }
                li { margin: 0.2em 0; }
                a { color: $linkColor; text-decoration: underline; }
                img {
                  max-width: 100%;
                  height: auto;
                  display: block;
                  margin: 0.6em auto;
                  border-radius: 2px;
                }
                .table-wrap {
                  width: 100%;
                  overflow-x: auto;
                  margin: 0.8em 0;
                }
                table {
                  border-collapse: collapse;
                  width: 100%;
                  min-width: 240px;
                  font-size: 0.94em;
                }
                td, th {
                  border: 1px solid $border;
                  padding: 7px 9px;
                  vertical-align: top;
                  text-align: left;
                }
                td p:last-child { margin-bottom: 0; }
                hr.page-break {
                  border: 0;
                  border-top: 1px dashed $border;
                  margin: 1.6em 0;
                }
                .empty {
                  color: $fgMuted;
                  text-align: center;
                  padding: 40px 12px;
                }
              </style>
            </head>
            <body>
              <div class="page">
            """.trimIndent()
        )

        if (doc.blocks.isEmpty()) {
            sb.append("""<p class="empty">Empty document</p>""")
        } else {
            renderBlocks(doc.blocks, sb, nightMode)
        }

        sb.append(
            """
              </div>
            </body>
            </html>
            """.trimIndent()
        )
        return sb.toString()
    }

    private fun renderBlocks(blocks: List<DocxBlock>, sb: StringBuilder, nightMode: Boolean) {
        var openListType: DocxListType? = null

        fun closeList() {
            if (openListType != null) {
                sb.append(if (openListType == DocxListType.NUMBERED) "</ol>" else "</ul>")
                openListType = null
            }
        }

        for (block in blocks) {
            when (block) {
                is DocxBlock.PageBreak -> {
                    closeList()
                    sb.append("""<hr class="page-break">""")
                }
                is DocxBlock.Table -> {
                    closeList()
                    renderTable(block, sb, nightMode)
                }
                is DocxBlock.Paragraph -> {
                    if (block.listType != null) {
                        if (openListType != block.listType) {
                            closeList()
                            sb.append(if (block.listType == DocxListType.NUMBERED) "<ol>" else "<ul>")
                            openListType = block.listType
                        }
                        val style = buildParagraphStyle(block.alignment, block.listLevel * 14f)
                        sb.append("<li").append(style).append(">")
                        renderInlines(block.runs, sb, nightMode)
                        sb.append("</li>")
                    } else {
                        closeList()
                        val tag = block.headingLevel?.let { "h${it.coerceIn(1, 6)}" } ?: "p"
                        val style = buildParagraphStyle(block.alignment, block.indentLeftPt)
                        sb.append("<").append(tag).append(style).append(">")
                        renderInlines(block.runs, sb, nightMode)
                        sb.append("</").append(tag).append(">")
                    }
                }
            }
        }
        closeList()
    }

    private fun renderTable(table: DocxBlock.Table, sb: StringBuilder, nightMode: Boolean) {
        sb.append("""<div class="table-wrap"><table>""")
        for (row in table.rows) {
            sb.append("<tr>")
            for (cell in row.cells) {
                sb.append("<td")
                if (cell.colSpan > 1) {
                    sb.append(""" colspan="${cell.colSpan}"""")
                }
                if (!nightMode && cell.backgroundHex != null && cell.backgroundHex != "#FFFFFF") {
                    sb.append(""" style="background:${cell.backgroundHex}"""")
                }
                sb.append(">")
                renderBlocks(cell.blocks, sb, nightMode)
                sb.append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</table></div>")
    }

    private fun renderInlines(inlines: List<DocxInline>, sb: StringBuilder, nightMode: Boolean) {
        for (inline in inlines) {
            when (inline) {
                is DocxInline.LineBreak -> sb.append("<br>")
                is DocxInline.Tab -> sb.append("&emsp;")
                is DocxInline.Image -> {
                    val safeSrc = OoxmlArchive.MEDIA_URL_PREFIX + OoxmlXml.escapeHtml(inline.mediaKey)
                    val safeAlt = OoxmlXml.escapeHtml(inline.alt)
                    sb.append("""<img src="$safeSrc" alt="$safeAlt">""")
                }
                is DocxInline.Link -> {
                    val safeHref = OoxmlXml.escapeHtml(inline.href)
                    sb.append("""<a href="$safeHref">""")
                    renderInlines(inline.children, sb, nightMode)
                    sb.append("</a>")
                }
                is DocxInline.Text -> {
                    if (inline.text.isEmpty()) continue
                    val styles = ArrayList<String>(4)
                    if (inline.colorHex != null && !(nightMode && isVeryDarkHex(inline.colorHex))) {
                        styles.add("color:${inline.colorHex}")
                    }
                    if (!nightMode && inline.highlight != null) {
                        styles.add("background:${inline.highlight}")
                    }
                    if (inline.fontSizePt != null) {
                        styles.add("font-size:${"%.1f".format(java.util.Locale.US, inline.fontSizePt)}pt")
                    }
                    if (inline.underline) styles.add("text-decoration:underline")
                    if (inline.strike) styles.add("text-decoration:line-through")
                    if (inline.underline && inline.strike) {
                        styles.removeAll { it.startsWith("text-decoration:") }
                        styles.add("text-decoration:underline line-through")
                    }

                    val openTags = StringBuilder()
                    val closeTags = StringBuilder()
                    if (styles.isNotEmpty()) {
                        openTags.append("""<span style="${styles.joinToString(";")}">""")
                        closeTags.insert(0, "</span>")
                    }
                    if (inline.bold) {
                        openTags.append("<strong>")
                        closeTags.insert(0, "</strong>")
                    }
                    if (inline.italic) {
                        openTags.append("<em>")
                        closeTags.insert(0, "</em>")
                    }
                    when (inline.vertAlign) {
                        "superscript" -> {
                            openTags.append("<sup>")
                            closeTags.insert(0, "</sup>")
                        }
                        "subscript" -> {
                            openTags.append("<sub>")
                            closeTags.insert(0, "</sub>")
                        }
                    }
                    sb.append(openTags)
                    sb.append(OoxmlXml.escapeHtml(inline.text))
                    sb.append(closeTags)
                }
            }
        }
    }

    private fun buildParagraphStyle(alignment: String?, indentLeftPt: Float): String {
        val parts = ArrayList<String>(2)
        if (alignment != null) parts.add("text-align:$alignment")
        if (indentLeftPt >= 4f) {
            parts.add("margin-left:${"%.0f".format(java.util.Locale.US, indentLeftPt)}pt")
        }
        return if (parts.isEmpty()) "" else """ style="${parts.joinToString(";")}""""
    }

    internal fun isVeryDarkHex(hex: String): Boolean {
        val clean = hex.removePrefix("#")
        if (clean.length != 6) return false
        val r = clean.substring(0, 2).toIntOrNull(16) ?: return false
        val g = clean.substring(2, 4).toIntOrNull(16) ?: return false
        val b = clean.substring(4, 6).toIntOrNull(16) ?: return false
        val luminance = (0.299 * r + 0.587 * g + 0.114 * b)
        return luminance < 60.0
    }
}
