package com.clearpdf.app.domain

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

data class MediaAsset(
    val key: String,
    val mimeType: String,
    val bytes: ByteArray
)

data class RelEntry(
    val id: String,
    val type: String,
    val target: String,
    val isExternal: Boolean
)

class OoxmlArchive(
    val xmlEntries: Map<String, ByteArray>,
    val mediaByPath: Map<String, MediaAsset>,
    val mediaByKey: Map<String, MediaAsset>
) {
    fun getXml(path: String): Document? {
        val bytes = xmlEntries[normalizeEntryPath(path)] ?: return null
        return OoxmlXml.parse(bytes)
    }

    fun getRelationships(relsPath: String): Map<String, RelEntry> {
        val doc = getXml(relsPath) ?: return emptyMap()
        val result = HashMap<String, RelEntry>()
        val children = OoxmlXml.childElements(doc.documentElement)
        for (el in children) {
            if (OoxmlXml.localName(el) != "Relationship") continue
            val id = el.getAttribute("Id")
            val target = el.getAttribute("Target")
            val type = el.getAttribute("Type")
            val mode = el.getAttribute("TargetMode")
            if (id.isNotBlank() && target.isNotBlank()) {
                result[id] = RelEntry(
                    id = id,
                    type = type,
                    target = target,
                    isExternal = mode.equals("External", ignoreCase = true)
                )
            }
        }
        return result
    }

    fun detectDocumentType(): DocumentType? {
        return when {
            xmlEntries.containsKey("word/document.xml") -> DocumentType.DOCX
            xmlEntries.containsKey("ppt/presentation.xml") -> DocumentType.PPTX
            else -> null
        }
    }

    companion object {
        const val APP_ASSETS_HOST = "appassets.clearpdf.local"
        const val MEDIA_URL_PREFIX = "https://$APP_ASSETS_HOST/media/"

        const val MAX_TOTAL_BYTES = 40L * 1024L * 1024L
        const val MAX_XML_BYTES = 10L * 1024L * 1024L
        const val MAX_MEDIA_BYTES = 10L * 1024L * 1024L
        const val MAX_TOTAL_MEDIA_BYTES = 25L * 1024L * 1024L
        const val MAX_ENTRIES = 2_000

        private val OLE2_MAGIC = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
        )

        private val SUPPORTED_MEDIA_MIMES = mapOf(
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "gif" to "image/gif",
            "webp" to "image/webp",
            "svg" to "image/svg+xml"
        )

        fun read(inputStream: InputStream): ArchiveReadResult {
            val pushback = PushbackInputStream(inputStream, OLE2_MAGIC.size)
            val header = ByteArray(OLE2_MAGIC.size)
            val readHeader = readFully(pushback, header)
            if (readHeader == OLE2_MAGIC.size && header.contentEquals(OLE2_MAGIC)) {
                return ArchiveReadResult.EncryptedOrLegacy
            }
            if (readHeader > 0) {
                pushback.unread(header, 0, readHeader)
            }

            // Must look like a ZIP local file header ("PK").
            if (readHeader < 2 || header[0] != 0x50.toByte() || header[1] != 0x4B.toByte()) {
                return ArchiveReadResult.Corrupted
            }

            val xmlEntries = HashMap<String, ByteArray>()
            val mediaByPath = HashMap<String, MediaAsset>()
            val mediaByKey = HashMap<String, MediaAsset>()
            var totalBytes = 0L
            var totalMediaBytes = 0L
            var entryCount = 0

            return try {
                ZipInputStream(pushback).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        entryCount++
                        if (entryCount > MAX_ENTRIES) {
                            return ArchiveReadResult.TooLarge
                        }
                        if (entry.isDirectory) {
                            zip.closeEntry()
                            continue
                        }

                        val path = normalizeEntryPath(entry.name)
                        if (path.isEmpty()) {
                            zip.closeEntry()
                            continue
                        }

                        val isXml = path.endsWith(".xml", ignoreCase = true) ||
                            path.endsWith(".rels", ignoreCase = true)
                        val isRelevantXml = isXml && (
                            path.startsWith("word/", ignoreCase = true) ||
                                path.startsWith("ppt/", ignoreCase = true) ||
                                path.equals("[Content_Types].xml", ignoreCase = true)
                            )
                        val ext = path.substringAfterLast('.', missingDelimiterValue = "").lowercase()
                        val mediaMime = SUPPORTED_MEDIA_MIMES[ext]
                        val isRelevantMedia = mediaMime != null && (
                            path.startsWith("word/media/", ignoreCase = true) ||
                                path.startsWith("ppt/media/", ignoreCase = true)
                            )

                        if (!isRelevantXml && !isRelevantMedia) {
                            // Drain entry safely while still bounding total uncompressed size.
                            val skipped = drainWithLimit(zip, MAX_TOTAL_BYTES - totalBytes)
                            if (skipped < 0L) return ArchiveReadResult.TooLarge
                            totalBytes += skipped
                            zip.closeEntry()
                            continue
                        }

                        val limit = if (isRelevantXml) MAX_XML_BYTES else MAX_MEDIA_BYTES
                        val remainingTotal = MAX_TOTAL_BYTES - totalBytes
                        val effectiveLimit = minOf(limit, remainingTotal)
                        if (effectiveLimit <= 0L) {
                            return ArchiveReadResult.TooLarge
                        }

                        val bytes = readEntryWithLimit(zip, effectiveLimit)
                            ?: return ArchiveReadResult.TooLarge
                        totalBytes += bytes.size

                        if (isRelevantXml) {
                            xmlEntries[path] = bytes
                        } else if (mediaMime != null) {
                            if (totalMediaBytes + bytes.size <= MAX_TOTAL_MEDIA_BYTES) {
                                val key = buildMediaKey(path)
                                val asset = MediaAsset(key = key, mimeType = mediaMime, bytes = bytes)
                                mediaByPath[path] = asset
                                mediaByKey[key] = asset
                                totalMediaBytes += bytes.size
                            }
                        }

                        zip.closeEntry()
                    }
                }

                if (xmlEntries.isEmpty()) {
                    ArchiveReadResult.Corrupted
                } else {
                    ArchiveReadResult.Success(OoxmlArchive(xmlEntries, mediaByPath, mediaByKey))
                }
            } catch (_: Exception) {
                ArchiveReadResult.Corrupted
            }
        }

        fun normalizeEntryPath(raw: String): String {
            val cleaned = raw.replace('\\', '/').trimStart('/')
            val segments = ArrayDeque<String>()
            for (part in cleaned.split('/')) {
                when {
                    part.isEmpty() || part == "." -> continue
                    part == ".." -> if (segments.isNotEmpty()) segments.removeLast()
                    else -> segments.addLast(part)
                }
            }
            return segments.joinToString("/")
        }

        fun resolveTargetPath(baseXmlPath: String, target: String): String {
            val cleanTarget = target.replace('\\', '/')
            if (cleanTarget.startsWith('/')) {
                return normalizeEntryPath(cleanTarget)
            }
            val baseDir = baseXmlPath.substringBeforeLast('/', missingDelimiterValue = "")
            val combined = if (baseDir.isEmpty()) cleanTarget else "$baseDir/$cleanTarget"
            return normalizeEntryPath(combined)
        }

        fun buildMediaKey(entryPath: String): String {
            return normalizeEntryPath(entryPath)
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
        }

        private fun readFully(stream: InputStream, buffer: ByteArray): Int {
            var offset = 0
            while (offset < buffer.size) {
                val read = stream.read(buffer, offset, buffer.size - offset)
                if (read < 0) break
                offset += read
            }
            return offset
        }

        private fun readEntryWithLimit(stream: InputStream, maxBytes: Long): ByteArray? {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val read = stream.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buf, 0, read)
            }
            return out.toByteArray()
        }

        private fun drainWithLimit(stream: InputStream, maxBytes: Long): Long {
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val read = stream.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) return -1L
            }
            return total
        }
    }
}

sealed class ArchiveReadResult {
    data class Success(val archive: OoxmlArchive) : ArchiveReadResult()
    data object EncryptedOrLegacy : ArchiveReadResult()
    data object TooLarge : ArchiveReadResult()
    data object Corrupted : ArchiveReadResult()
}

object OoxmlXml {
    fun parse(bytes: ByteArray): Document? {
        return try {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                isValidating = false
                isExpandEntityReferences = false
                setFeatureSafe("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeatureSafe("http://xml.org/sax/features/external-general-entities", false)
                setFeatureSafe("http://xml.org/sax/features/external-parameter-entities", false)
                setFeatureSafe("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            }
            factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        } catch (_: Exception) {
            null
        }
    }

    private fun DocumentBuilderFactory.setFeatureSafe(feature: String, value: Boolean) {
        try {
            setFeature(feature, value)
        } catch (_: Exception) {
        }
    }

    fun localName(node: Node): String {
        val raw = node.nodeName ?: return ""
        val idx = raw.indexOf(':')
        return if (idx >= 0) raw.substring(idx + 1) else raw
    }

    fun childElements(parent: Node?, targetLocalName: String? = null): List<Element> {
        if (parent == null) return emptyList()
        val result = ArrayList<Element>()
        var node = parent.firstChild
        while (node != null) {
            if (node.nodeType == Node.ELEMENT_NODE) {
                if (targetLocalName == null || localName(node) == targetLocalName) {
                    result.add(node as Element)
                }
            }
            node = node.nextSibling
        }
        return result
    }

    fun firstChild(parent: Node?, targetLocalName: String): Element? {
        if (parent == null) return null
        var node = parent.firstChild
        while (node != null) {
            if (node.nodeType == Node.ELEMENT_NODE && localName(node) == targetLocalName) {
                return node as Element
            }
            node = node.nextSibling
        }
        return null
    }

    fun findDescendants(parent: Node?, targetLocalName: String): List<Element> {
        if (parent == null) return emptyList()
        val result = ArrayList<Element>()
        collectDescendants(parent, targetLocalName, result)
        return result
    }

    private fun collectDescendants(parent: Node, targetLocalName: String, out: MutableList<Element>) {
        var node = parent.firstChild
        while (node != null) {
            if (node.nodeType == Node.ELEMENT_NODE) {
                val el = node as Element
                if (localName(el) == targetLocalName) {
                    out.add(el)
                }
                collectDescendants(el, targetLocalName, out)
            }
            node = node.nextSibling
        }
    }

    fun attr(el: Element?, targetLocalName: String): String? {
        if (el == null) return null
        val attrs = el.attributes ?: return null
        for (i in 0 until attrs.length) {
            val item = attrs.item(i) ?: continue
            val name = item.nodeName ?: continue
            val local = name.substringAfter(':')
            if (local == targetLocalName) {
                return item.nodeValue
            }
        }
        return null
    }

    fun relIdAttr(el: Element?, relLocalName: String = "id"): String? {
        if (el == null) return null
        val attrs = el.attributes ?: return null
        var fallback: String? = null
        for (i in 0 until attrs.length) {
            val item = attrs.item(i) ?: continue
            val name = item.nodeName ?: continue
            if (name == "r:$relLocalName") {
                return item.nodeValue
            }
            if (name.contains(':') && name.substringAfter(':') == relLocalName) {
                fallback = item.nodeValue
            }
        }
        return fallback
    }

    fun escapeHtml(text: String): String {
        if (text.isEmpty()) return ""
        val sb = StringBuilder(text.length + 16)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun sanitizeHexColor(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().removePrefix("#")
        if (cleaned.length != 6) return null
        if (!cleaned.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return "#${cleaned.uppercase()}"
    }

    fun sanitizeExternalHref(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        val lower = trimmed.lowercase()
        return if (
            lower.startsWith("https://") ||
            lower.startsWith("http://") ||
            lower.startsWith("mailto:")
        ) {
            trimmed
        } else {
            null
        }
    }

    fun isToggleEnabled(el: Element?): Boolean {
        if (el == null) return false
        val value = attr(el, "val")?.lowercase() ?: return true
        return value != "0" && value != "false" && value != "off" && value != "none"
    }
}
