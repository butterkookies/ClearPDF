package com.clearpdf.app.domain

import org.w3c.dom.Element
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

data class ParsedPptx(
    val slideWidthEmu: Long,
    val slideHeightEmu: Long,
    val slides: List<PptxSlide>,
    val mediaByKey: Map<String, MediaAsset>
)

data class PptxSlide(
    val index: Int,
    val backgroundHex: String?,
    val elements: List<PptxElement>,
    val speakerNotes: String?
)

data class EmuBounds(
    val x: Long,
    val y: Long,
    val cx: Long,
    val cy: Long
)

sealed class PptxElement {
    abstract val bounds: EmuBounds

    data class TextBox(
        override val bounds: EmuBounds,
        val fillHex: String?,
        val paragraphs: List<PptxParagraph>,
        val verticalAlign: String?
    ) : PptxElement()

    data class Picture(
        override val bounds: EmuBounds,
        val mediaKey: String
    ) : PptxElement()

    data class Table(
        override val bounds: EmuBounds,
        val rows: List<List<PptxTableCell>>
    ) : PptxElement()
}

data class PptxTableCell(
    val colSpan: Int,
    val fillHex: String?,
    val paragraphs: List<PptxParagraph>
)

data class PptxParagraph(
    val alignment: String?,
    val bulletChar: String?,
    val isNumbered: Boolean,
    val level: Int,
    val runs: List<PptxRun>
)

data class PptxRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val colorHex: String? = null,
    val fontSizePt: Float? = null,
    val isLineBreak: Boolean = false
)

object PptxParser {
    private const val PRESENTATION_PATH = "ppt/presentation.xml"
    private const val PRESENTATION_RELS_PATH = "ppt/_rels/presentation.xml.rels"
    private const val DEFAULT_SLIDE_WIDTH_EMU = 12_192_000L // 13.333 in (16:9)
    private const val DEFAULT_SLIDE_HEIGHT_EMU = 6_858_000L // 7.5 in (16:9)

    fun parse(archive: OoxmlArchive): ParsedPptx? {
        val presDoc = archive.getXml(PRESENTATION_PATH) ?: return null
        val presRoot = presDoc.documentElement ?: return null
        val presRels = archive.getRelationships(PRESENTATION_RELS_PATH)

        val sldSz = OoxmlXml.firstChild(presRoot, "sldSz")
        val slideW = OoxmlXml.attr(sldSz, "cx")?.toLongOrNull()?.takeIf { it > 0L }
            ?: DEFAULT_SLIDE_WIDTH_EMU
        val slideH = OoxmlXml.attr(sldSz, "cy")?.toLongOrNull()?.takeIf { it > 0L }
            ?: DEFAULT_SLIDE_HEIGHT_EMU

        val slidePaths = ArrayList<String>()
        val sldIdLst = OoxmlXml.firstChild(presRoot, "sldIdLst")
        if (sldIdLst != null) {
            for (sldId in OoxmlXml.childElements(sldIdLst, "sldId")) {
                val rId = OoxmlXml.relIdAttr(sldId, "id") ?: continue
                val rel = presRels[rId] ?: continue
                if (!rel.isExternal) {
                    slidePaths.add(OoxmlArchive.resolveTargetPath(PRESENTATION_PATH, rel.target))
                }
            }
        }

        // Fallback if sldIdLst wasn't present or couldn't resolve any slides.
        if (slidePaths.isEmpty()) {
            slidePaths.addAll(
                archive.xmlEntries.keys
                    .filter { it.matches(Regex("^ppt/slides/slide\\d+\\.xml$", RegexOption.IGNORE_CASE)) }
                    .sortedBy { it.substringAfter("slide").substringBefore(".xml").toIntOrNull() ?: Int.MAX_VALUE }
            )
        }

        val slides = ArrayList<PptxSlide>(slidePaths.size)
        for ((index, slidePath) in slidePaths.withIndex()) {
            val slideDoc = archive.getXml(slidePath) ?: continue
            val slideRoot = slideDoc.documentElement ?: continue
            val slideRelsPath = slidePath.substringBeforeLast('/') +
                "/_rels/" + slidePath.substringAfterLast('/') + ".rels"
            val slideRels = archive.getRelationships(slideRelsPath)

            val layoutPlaceholders = loadLayoutPlaceholders(archive, slidePath, slideRels)
            val speakerNotes = loadSpeakerNotes(archive, slidePath, slideRels)

            val cSld = OoxmlXml.firstChild(slideRoot, "cSld")
            val bgHex = extractBackgroundColor(cSld)
            val spTree = OoxmlXml.firstChild(cSld, "spTree")

            val elements = ArrayList<PptxElement>()
            if (spTree != null) {
                parseShapeTree(
                    parent = spTree,
                    archive = archive,
                    slidePath = slidePath,
                    slideRels = slideRels,
                    layoutPlaceholders = layoutPlaceholders,
                    slideW = slideW,
                    slideH = slideH,
                    transform = GroupTransform.IDENTITY,
                    out = elements
                )
            }

            slides.add(
                PptxSlide(
                    index = index,
                    backgroundHex = bgHex,
                    elements = elements,
                    speakerNotes = speakerNotes
                )
            )
        }

        return ParsedPptx(
            slideWidthEmu = slideW,
            slideHeightEmu = slideH,
            slides = slides,
            mediaByKey = archive.mediaByKey
        )
    }

    private fun parseShapeTree(
        parent: Element,
        archive: OoxmlArchive,
        slidePath: String,
        slideRels: Map<String, RelEntry>,
        layoutPlaceholders: Map<String, EmuBounds>,
        slideW: Long,
        slideH: Long,
        transform: GroupTransform,
        out: MutableList<PptxElement>
    ) {
        for (child in OoxmlXml.childElements(parent)) {
            when (OoxmlXml.localName(child)) {
                "sp" -> parseShape(child, layoutPlaceholders, slideW, slideH, transform)?.let { out.add(it) }
                "pic" -> parsePicture(child, archive, slidePath, slideRels, transform)?.let { out.add(it) }
                "graphicFrame" -> parseGraphicFrame(child, transform)?.let { out.add(it) }
                "grpSp" -> {
                    val grpTransform = parseGroupTransform(child, transform)
                    parseShapeTree(
                        parent = child,
                        archive = archive,
                        slidePath = slidePath,
                        slideRels = slideRels,
                        layoutPlaceholders = layoutPlaceholders,
                        slideW = slideW,
                        slideH = slideH,
                        transform = grpTransform,
                        out = out
                    )
                }
            }
        }
    }

    private fun parseShape(
        sp: Element,
        layoutPlaceholders: Map<String, EmuBounds>,
        slideW: Long,
        slideH: Long,
        transform: GroupTransform
    ): PptxElement.TextBox? {
        val spPr = OoxmlXml.firstChild(sp, "spPr")
        val nvSpPr = OoxmlXml.firstChild(sp, "nvSpPr")
        val ph = OoxmlXml.firstChild(OoxmlXml.firstChild(nvSpPr, "nvPr"), "ph")
        val phType = OoxmlXml.attr(ph, "type")
        val phIdx = OoxmlXml.attr(ph, "idx")

        val rawBounds = extractXfrm(spPr)
            ?: lookupPlaceholderBounds(layoutPlaceholders, phType, phIdx)
            ?: defaultPlaceholderBounds(phType, slideW, slideH)
            ?: return null

        val bounds = transform.apply(rawBounds)
        val fillHex = OoxmlXml.sanitizeHexColor(
            OoxmlXml.attr(
                OoxmlXml.firstChild(OoxmlXml.firstChild(spPr, "solidFill"), "srgbClr"),
                "val"
            )
        )

        val txBody = OoxmlXml.firstChild(sp, "txBody") ?: return null
        val bodyPr = OoxmlXml.firstChild(txBody, "bodyPr")
        val anchor = OoxmlXml.attr(bodyPr, "anchor")?.lowercase()
        val verticalAlign = when (anchor) {
            "ctr" -> "center"
            "b" -> "flex-end"
            else -> "flex-start"
        }

        val isTitle = phType == "title" || phType == "ctrTitle"
        val isBody = phType == "body" || phType == "subTitle"
        val paragraphs = parseTextBody(txBody, isTitle = isTitle, isBodyPlaceholder = isBody)
        if (paragraphs.isEmpty() && fillHex == null) return null

        return PptxElement.TextBox(
            bounds = bounds,
            fillHex = fillHex,
            paragraphs = paragraphs,
            verticalAlign = verticalAlign
        )
    }

    private fun parsePicture(
        pic: Element,
        archive: OoxmlArchive,
        slidePath: String,
        slideRels: Map<String, RelEntry>,
        transform: GroupTransform
    ): PptxElement.Picture? {
        val rawBounds = extractXfrm(OoxmlXml.firstChild(pic, "spPr")) ?: return null
        val blipFill = OoxmlXml.firstChild(pic, "blipFill")
        val blip = OoxmlXml.firstChild(blipFill, "blip") ?: return null
        val embedId = OoxmlXml.attr(blip, "embed") ?: return null
        val rel = slideRels[embedId] ?: return null
        if (rel.isExternal) return null
        val targetPath = OoxmlArchive.resolveTargetPath(slidePath, rel.target)
        val asset = archive.mediaByPath[targetPath] ?: return null
        return PptxElement.Picture(bounds = transform.apply(rawBounds), mediaKey = asset.key)
    }

    private fun parseGraphicFrame(
        frame: Element,
        transform: GroupTransform
    ): PptxElement.Table? {
        val rawBounds = extractXfrm(frame) ?: return null
        val tbl = OoxmlXml.findDescendants(frame, "tbl").firstOrNull() ?: return null
        val rows = ArrayList<List<PptxTableCell>>()
        for (tr in OoxmlXml.childElements(tbl, "tr")) {
            val rowCells = ArrayList<PptxTableCell>()
            for (tc in OoxmlXml.childElements(tr, "tc")) {
                if (OoxmlXml.attr(tc, "hMerge") == "1" || OoxmlXml.attr(tc, "vMerge") == "1") {
                    continue
                }
                val colSpan = OoxmlXml.attr(tc, "gridSpan")?.toIntOrNull()?.coerceIn(1, 20) ?: 1
                val tcPr = OoxmlXml.firstChild(tc, "tcPr")
                val fillHex = OoxmlXml.sanitizeHexColor(
                    OoxmlXml.attr(
                        OoxmlXml.firstChild(OoxmlXml.firstChild(tcPr, "solidFill"), "srgbClr"),
                        "val"
                    )
                )
                val txBody = OoxmlXml.firstChild(tc, "txBody")
                val paragraphs = if (txBody != null) {
                    parseTextBody(txBody, isTitle = false, isBodyPlaceholder = false)
                } else {
                    emptyList()
                }
                rowCells.add(PptxTableCell(colSpan = colSpan, fillHex = fillHex, paragraphs = paragraphs))
            }
            if (rowCells.isNotEmpty()) {
                rows.add(rowCells)
            }
        }
        return if (rows.isEmpty()) null else PptxElement.Table(transform.apply(rawBounds), rows)
    }

    private fun parseTextBody(
        txBody: Element,
        isTitle: Boolean,
        isBodyPlaceholder: Boolean
    ): List<PptxParagraph> {
        val result = ArrayList<PptxParagraph>()
        for (p in OoxmlXml.childElements(txBody, "p")) {
            val pPr = OoxmlXml.firstChild(p, "pPr")
            val algn = OoxmlXml.attr(pPr, "algn")?.lowercase()
            val alignment = when (algn) {
                "ctr" -> "center"
                "r" -> "right"
                "just" -> "justify"
                "l" -> "left"
                else -> if (isTitle) "left" else null
            }
            val level = OoxmlXml.attr(pPr, "lvl")?.toIntOrNull()?.coerceIn(0, 5) ?: 0
            val hasBuNone = OoxmlXml.firstChild(pPr, "buNone") != null
            val buChar = OoxmlXml.attr(OoxmlXml.firstChild(pPr, "buChar"), "char")
            val isNumbered = OoxmlXml.firstChild(pPr, "buAutoNum") != null
            val effectiveBullet = when {
                hasBuNone -> null
                isNumbered -> null
                buChar != null -> buChar
                isBodyPlaceholder && level > 0 -> "•"
                else -> null
            }

            val runs = ArrayList<PptxRun>()
            for (child in OoxmlXml.childElements(p)) {
                when (OoxmlXml.localName(child)) {
                    "r" -> {
                        val rPr = OoxmlXml.firstChild(child, "rPr")
                        val txt = OoxmlXml.firstChild(child, "t")?.textContent ?: ""
                        if (txt.isEmpty()) continue
                        val szHundredths = OoxmlXml.attr(rPr, "sz")?.toFloatOrNull()
                        val fontSizePt = szHundredths?.let { (it / 100f).coerceIn(8f, 96f) }
                            ?: if (isTitle) 32f else null
                        val bold = OoxmlXml.attr(rPr, "b") == "1" || isTitle && szHundredths == null
                        val italic = OoxmlXml.attr(rPr, "i") == "1"
                        val uAttr = OoxmlXml.attr(rPr, "u")?.lowercase()
                        val underline = uAttr != null && uAttr != "none"
                        val strikeAttr = OoxmlXml.attr(rPr, "strike")?.lowercase()
                        val strike = strikeAttr != null && strikeAttr != "nostrike"
                        val colorHex = OoxmlXml.sanitizeHexColor(
                            OoxmlXml.attr(
                                OoxmlXml.firstChild(OoxmlXml.firstChild(rPr, "solidFill"), "srgbClr"),
                                "val"
                            )
                        )
                        runs.add(
                            PptxRun(
                                text = txt,
                                bold = bold,
                                italic = italic,
                                underline = underline,
                                strike = strike,
                                colorHex = colorHex,
                                fontSizePt = fontSizePt
                            )
                        )
                    }
                    "br" -> runs.add(PptxRun(text = "", isLineBreak = true))
                    "fld" -> {
                        val txt = OoxmlXml.firstChild(child, "t")?.textContent ?: ""
                        if (txt.isNotEmpty()) runs.add(PptxRun(text = txt))
                    }
                }
            }

            if (runs.isNotEmpty()) {
                result.add(
                    PptxParagraph(
                        alignment = alignment,
                        bulletChar = effectiveBullet,
                        isNumbered = isNumbered && !hasBuNone,
                        level = level,
                        runs = runs
                    )
                )
            }
        }
        return result
    }

    private fun extractBackgroundColor(cSld: Element?): String? {
        val bg = OoxmlXml.firstChild(cSld, "bg") ?: return null
        val bgPr = OoxmlXml.firstChild(bg, "bgPr") ?: return null
        val solid = OoxmlXml.firstChild(bgPr, "solidFill") ?: return null
        return OoxmlXml.sanitizeHexColor(OoxmlXml.attr(OoxmlXml.firstChild(solid, "srgbClr"), "val"))
    }

    private fun extractXfrm(container: Element?): EmuBounds? {
        val xfrm = OoxmlXml.firstChild(container, "xfrm") ?: return null
        val off = OoxmlXml.firstChild(xfrm, "off") ?: return null
        val ext = OoxmlXml.firstChild(xfrm, "ext") ?: return null
        val x = OoxmlXml.attr(off, "x")?.toLongOrNull() ?: return null
        val y = OoxmlXml.attr(off, "y")?.toLongOrNull() ?: return null
        val cx = OoxmlXml.attr(ext, "cx")?.toLongOrNull() ?: return null
        val cy = OoxmlXml.attr(ext, "cy")?.toLongOrNull() ?: return null
        return if (cx > 0L && cy > 0L) EmuBounds(x, y, cx, cy) else null
    }

    private fun parseGroupTransform(grpSp: Element, parent: GroupTransform): GroupTransform {
        val xfrm = OoxmlXml.firstChild(OoxmlXml.firstChild(grpSp, "grpSpPr"), "xfrm")
            ?: return parent
        val off = OoxmlXml.firstChild(xfrm, "off")
        val ext = OoxmlXml.firstChild(xfrm, "ext")
        val chOff = OoxmlXml.firstChild(xfrm, "chOff")
        val chExt = OoxmlXml.firstChild(xfrm, "chExt")

        val gx = OoxmlXml.attr(off, "x")?.toDoubleOrNull() ?: 0.0
        val gy = OoxmlXml.attr(off, "y")?.toDoubleOrNull() ?: 0.0
        val gcx = OoxmlXml.attr(ext, "cx")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 1.0
        val gcy = OoxmlXml.attr(ext, "cy")?.toDoubleOrNull()?.takeIf { it > 0 } ?: 1.0

        val cxOff = OoxmlXml.attr(chOff, "x")?.toDoubleOrNull() ?: gx
        val cyOff = OoxmlXml.attr(chOff, "y")?.toDoubleOrNull() ?: gy
        val ccx = OoxmlXml.attr(chExt, "cx")?.toDoubleOrNull()?.takeIf { it > 0 } ?: gcx
        val ccy = OoxmlXml.attr(chExt, "cy")?.toDoubleOrNull()?.takeIf { it > 0 } ?: gcy

        val localScaleX = gcx / ccx
        val localScaleY = gcy / ccy

        return GroupTransform(
            offsetX = parent.offsetX + (gx - cxOff * localScaleX) * parent.scaleX,
            offsetY = parent.offsetY + (gy - cyOff * localScaleY) * parent.scaleY,
            scaleX = parent.scaleX * localScaleX,
            scaleY = parent.scaleY * localScaleY
        )
    }

    private fun loadLayoutPlaceholders(
        archive: OoxmlArchive,
        slidePath: String,
        slideRels: Map<String, RelEntry>
    ): Map<String, EmuBounds> {
        val layoutRel = slideRels.values.firstOrNull {
            !it.isExternal && it.type.endsWith("/slideLayout", ignoreCase = true)
        } ?: return emptyMap()

        val layoutPath = OoxmlArchive.resolveTargetPath(slidePath, layoutRel.target)
        val layoutDoc = archive.getXml(layoutPath) ?: return emptyMap()
        val spTree = OoxmlXml.firstChild(
            OoxmlXml.firstChild(layoutDoc.documentElement, "cSld"),
            "spTree"
        ) ?: return emptyMap()

        val map = HashMap<String, EmuBounds>()
        for (sp in OoxmlXml.childElements(spTree, "sp")) {
            val bounds = extractXfrm(OoxmlXml.firstChild(sp, "spPr")) ?: continue
            val ph = OoxmlXml.firstChild(
                OoxmlXml.firstChild(OoxmlXml.firstChild(sp, "nvSpPr"), "nvPr"),
                "ph"
            ) ?: continue
            val type = OoxmlXml.attr(ph, "type")
            val idx = OoxmlXml.attr(ph, "idx")
            if (type != null && idx != null) map["$type#$idx"] = bounds
            if (type != null) map.putIfAbsent("type:$type", bounds)
            if (idx != null) map.putIfAbsent("idx:$idx", bounds)
        }
        return map
    }

    private fun lookupPlaceholderBounds(
        layoutPlaceholders: Map<String, EmuBounds>,
        phType: String?,
        phIdx: String?
    ): EmuBounds? {
        if (phType != null && phIdx != null) {
            layoutPlaceholders["$phType#$phIdx"]?.let { return it }
        }
        if (phType != null) {
            layoutPlaceholders["type:$phType"]?.let { return it }
        }
        if (phIdx != null) {
            layoutPlaceholders["idx:$phIdx"]?.let { return it }
        }
        return null
    }

    private fun defaultPlaceholderBounds(
        phType: String?,
        slideW: Long,
        slideH: Long
    ): EmuBounds? {
        return when (phType) {
            "title", "ctrTitle" -> EmuBounds(
                x = (slideW * 0.07).toLong(),
                y = (slideH * 0.08).toLong(),
                cx = (slideW * 0.86).toLong(),
                cy = (slideH * 0.18).toLong()
            )
            "subTitle" -> EmuBounds(
                x = (slideW * 0.10).toLong(),
                y = (slideH * 0.42).toLong(),
                cx = (slideW * 0.80).toLong(),
                cy = (slideH * 0.25).toLong()
            )
            "body" -> EmuBounds(
                x = (slideW * 0.07).toLong(),
                y = (slideH * 0.28).toLong(),
                cx = (slideW * 0.86).toLong(),
                cy = (slideH * 0.60).toLong()
            )
            else -> null
        }
    }

    private fun loadSpeakerNotes(
        archive: OoxmlArchive,
        slidePath: String,
        slideRels: Map<String, RelEntry>
    ): String? {
        val notesRel = slideRels.values.firstOrNull {
            !it.isExternal && it.type.endsWith("/notesSlide", ignoreCase = true)
        } ?: return null

        val notesPath = OoxmlArchive.resolveTargetPath(slidePath, notesRel.target)
        val notesDoc = archive.getXml(notesPath) ?: return null
        val spTree = OoxmlXml.firstChild(
            OoxmlXml.firstChild(notesDoc.documentElement, "cSld"),
            "spTree"
        ) ?: return null

        val lines = ArrayList<String>()
        for (sp in OoxmlXml.childElements(spTree, "sp")) {
            val phType = OoxmlXml.attr(
                OoxmlXml.firstChild(
                    OoxmlXml.firstChild(OoxmlXml.firstChild(sp, "nvSpPr"), "nvPr"),
                    "ph"
                ),
                "type"
            )
            if (phType != "body") continue
            val txBody = OoxmlXml.firstChild(sp, "txBody") ?: continue
            for (p in OoxmlXml.childElements(txBody, "p")) {
                val text = OoxmlXml.findDescendants(p, "t").joinToString("") { it.textContent ?: "" }.trim()
                if (text.isNotEmpty()) lines.add(text)
            }
        }
        return if (lines.isEmpty()) null else lines.joinToString("\n")
    }

    private data class GroupTransform(
        val offsetX: Double,
        val offsetY: Double,
        val scaleX: Double,
        val scaleY: Double
    ) {
        fun apply(b: EmuBounds): EmuBounds {
            return EmuBounds(
                x = (offsetX + b.x * scaleX).toLong(),
                y = (offsetY + b.y * scaleY).toLong(),
                cx = max(1L, (b.cx * scaleX).toLong()),
                cy = max(1L, (b.cy * scaleY).toLong())
            )
        }

        companion object {
            val IDENTITY = GroupTransform(0.0, 0.0, 1.0, 1.0)
        }
    }
}

object PptxHtmlRenderer {
    const val VIRTUAL_WIDTH_PX = 960.0

    fun render(deck: ParsedPptx, nightMode: Boolean): String {
        val scale = VIRTUAL_WIDTH_PX / deck.slideWidthEmu.toDouble()
        val slideHeightPx = max(240, (deck.slideHeightEmu.toDouble() * scale).roundToInt())

        val bgCanvas = if (nightMode) "#0B0C0E" else "#E9E8E3"
        val bgSlideDefault = if (nightMode) "#1B1D21" else "#FFFFFF"
        val fgTextDefault = if (nightMode) "#ECEEF2" else "#1E2024"
        val fgMuted = if (nightMode) "#9CA1AA" else "#64686F"
        val notesBg = if (nightMode) "#15171A" else "#F7F6F2"
        val border = if (nightMode) "#2D3138" else "#DEDCD6"

        val sb = StringBuilder(8192)
        sb.append(
            """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8">
              <meta name="viewport" content="width=960, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes">
              <style>
                * { box-sizing: border-box; }
                html, body {
                  margin: 0;
                  padding: 0;
                  background: $bgCanvas;
                  color: $fgTextDefault;
                  font-family: -apple-system, Roboto, "Noto Sans", sans-serif;
                  -webkit-text-size-adjust: 100%;
                }
                .deck {
                  width: 960px;
                  margin: 0 auto;
                  padding: 18px 0 40px 0;
                }
                .slide-wrap {
                  margin-bottom: 24px;
                }
                .slide {
                  position: relative;
                  width: 960px;
                  height: ${slideHeightPx}px;
                  background: $bgSlideDefault;
                  overflow: hidden;
                  box-shadow: 0 2px 10px rgba(0, 0, 0, 0.16);
                  border-radius: 3px;
                }
                .shape {
                  position: absolute;
                  display: flex;
                  flex-direction: column;
                  padding: 6px 10px;
                  overflow: hidden;
                  word-wrap: break-word;
                  overflow-wrap: break-word;
                }
                .shape p {
                  margin: 0 0 0.25em 0;
                  font-size: 20px;
                  line-height: 1.25;
                }
                .shape p:last-child { margin-bottom: 0; }
                .pic {
                  position: absolute;
                  object-fit: contain;
                }
                .tbl-box {
                  position: absolute;
                  overflow: hidden;
                }
                .tbl-box table {
                  width: 100%;
                  height: 100%;
                  border-collapse: collapse;
                  font-size: 16px;
                }
                .tbl-box td {
                  border: 1px solid $border;
                  padding: 6px 8px;
                  vertical-align: middle;
                }
                .tbl-box td p { margin: 0; }
                .slide-meta {
                  color: $fgMuted;
                  font-size: 14px;
                  padding: 6px 4px 0 4px;
                }
                .notes {
                  background: $notesBg;
                  color: $fgMuted;
                  border: 1px solid $border;
                  border-radius: 3px;
                  font-size: 15px;
                  line-height: 1.45;
                  margin-top: 8px;
                  padding: 12px 16px;
                  white-space: pre-wrap;
                }
                .empty {
                  color: $fgMuted;
                  text-align: center;
                  padding: 80px 24px;
                  font-size: 22px;
                }
              </style>
            </head>
            <body>
              <div class="deck">
            """.trimIndent()
        )

        if (deck.slides.isEmpty()) {
            sb.append("""<div class="empty">No slides found</div>""")
        } else {
            val total = deck.slides.size
            for (slide in deck.slides) {
                val bgStyle = if (slide.backgroundHex != null && !nightMode) {
                    """ style="background:${slide.backgroundHex}""""
                } else {
                    ""
                }
                sb.append("""<section id="slide-${slide.index}" class="slide-wrap">""")
                sb.append("""<div class="slide"$bgStyle>""")
                for (el in slide.elements) {
                    renderElement(el, scale, sb, nightMode)
                }
                sb.append("</div>")
                sb.append("""<div class="slide-meta">Slide ${slide.index + 1} of $total</div>""")
                if (!slide.speakerNotes.isNullOrBlank()) {
                    sb.append("""<div class="notes">${OoxmlXml.escapeHtml(slide.speakerNotes)}</div>""")
                }
                sb.append("</section>")
            }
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

    private fun renderElement(
        el: PptxElement,
        scale: Double,
        sb: StringBuilder,
        nightMode: Boolean
    ) {
        val left = formatPx(el.bounds.x * scale)
        val top = formatPx(el.bounds.y * scale)
        val width = formatPx(el.bounds.cx * scale)
        val height = formatPx(el.bounds.cy * scale)

        when (el) {
            is PptxElement.Picture -> {
                val src = OoxmlArchive.MEDIA_URL_PREFIX + OoxmlXml.escapeHtml(el.mediaKey)
                sb.append(
                    """<img class="pic" src="$src" alt="" style="left:${left}px;top:${top}px;width:${width}px;height:${height}px;">"""
                )
            }
            is PptxElement.TextBox -> {
                val style = StringBuilder()
                    .append("left:").append(left).append("px;")
                    .append("top:").append(top).append("px;")
                    .append("width:").append(width).append("px;")
                    .append("height:").append(height).append("px;")
                    .append("justify-content:").append(el.verticalAlign ?: "flex-start").append(";")
                if (!nightMode && el.fillHex != null) {
                    style.append("background:").append(el.fillHex).append(";")
                }
                sb.append("""<div class="shape" style="$style">""")
                renderParagraphs(el.paragraphs, sb, nightMode)
                sb.append("</div>")
            }
            is PptxElement.Table -> {
                sb.append(
                    """<div class="tbl-box" style="left:${left}px;top:${top}px;width:${width}px;height:${height}px;"><table>"""
                )
                for (row in el.rows) {
                    sb.append("<tr>")
                    for (cell in row) {
                        sb.append("<td")
                        if (cell.colSpan > 1) sb.append(""" colspan="${cell.colSpan}"""")
                        if (!nightMode && cell.fillHex != null) {
                            sb.append(""" style="background:${cell.fillHex}"""")
                        }
                        sb.append(">")
                        renderParagraphs(cell.paragraphs, sb, nightMode)
                        sb.append("</td>")
                    }
                    sb.append("</tr>")
                }
                sb.append("</table></div>")
            }
        }
    }

    private fun renderParagraphs(
        paragraphs: List<PptxParagraph>,
        sb: StringBuilder,
        nightMode: Boolean
    ) {
        var numberCounter = 0
        for (p in paragraphs) {
            val styles = ArrayList<String>(2)
            if (p.alignment != null) styles.add("text-align:${p.alignment}")
            if (p.level > 0) styles.add("padding-left:${p.level * 18}px")
            val styleAttr = if (styles.isEmpty()) "" else """ style="${styles.joinToString(";")}""""

            sb.append("<p").append(styleAttr).append(">")
            if (p.isNumbered) {
                numberCounter++
                sb.append("$numberCounter. ")
            } else {
                numberCounter = 0
                if (p.bulletChar != null) {
                    sb.append(OoxmlXml.escapeHtml(p.bulletChar)).append(" ")
                }
            }

            for (run in p.runs) {
                if (run.isLineBreak) {
                    sb.append("<br>")
                    continue
                }
                val rStyles = ArrayList<String>(3)
                if (run.colorHex != null && !(nightMode && DocxHtmlRenderer.isVeryDarkHex(run.colorHex))) {
                    rStyles.add("color:${run.colorHex}")
                }
                if (run.fontSizePt != null) {
                    // Convert pt relative to 720pt (10in) slide height into our 960px virtual width.
                    val px = run.fontSizePt * 1.333f
                    rStyles.add("font-size:${formatPx(px.toDouble())}px")
                }
                if (run.underline && run.strike) {
                    rStyles.add("text-decoration:underline line-through")
                } else if (run.underline) {
                    rStyles.add("text-decoration:underline")
                } else if (run.strike) {
                    rStyles.add("text-decoration:line-through")
                }
                if (rStyles.isNotEmpty()) sb.append("""<span style="${rStyles.joinToString(";")}">""")
                if (run.bold) sb.append("<strong>")
                if (run.italic) sb.append("<em>")
                sb.append(OoxmlXml.escapeHtml(run.text))
                if (run.italic) sb.append("</em>")
                if (run.bold) sb.append("</strong>")
                if (rStyles.isNotEmpty()) sb.append("</span>")
            }
            sb.append("</p>")
        }
    }

    private fun formatPx(value: Double): String {
        return String.format(Locale.US, "%.1f", value)
    }
}
