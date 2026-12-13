package org.odseditor.core.convert

import org.odseditor.core.OdfPackage
import org.odseditor.core.OdsFormatException
import org.odseditor.core.Xml
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Office Open XML packages (.xlsx, .docx): a zip of XML parts tied together by
 * relationship files. Elements are looked up by local name only, so both the usual
 * ("transitional") and the "strict" namespaces work.
 */
internal object Ooxml {
    const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    fun read(bytes: ByteArray, what: String): Map<String, ByteArray> = try {
        OdfPackage.read(bytes)
    } catch (e: OdsFormatException) {
        throw OdsFormatException("Not a readable $what file (${e.message})")
    }

    fun parse(parts: Map<String, ByteArray>, name: String): Document? = parts[name]?.let { Xml.parse(it, name) }

    fun kids(el: Element, local: String): List<Element> = Xml.children(el).filter { it.localName == local }
    fun kid(el: Element?, local: String): Element? = el?.let { Xml.children(it).firstOrNull { c -> c.localName == local } }
    fun all(root: Element, local: String): List<Element> {
        val l = root.getElementsByTagNameNS("*", local)
        return (0 until l.length).mapNotNull { l.item(it) as? Element }
    }

    /** An attribute by its local name, whatever its namespace. */
    fun attr(el: Element?, local: String): String? {
        if (el == null) return null
        val a = el.attributes
        for (i in 0 until a.length) {
            val n = a.item(i)
            if ((n.localName ?: n.nodeName.substringAfter(':')) == local) return n.nodeValue
        }
        return null
    }

    fun on(el: Element?, local: String = "val"): Boolean? {
        if (el == null) return null
        val v = attr(el, local) ?: return true
        return v != "0" && v != "false" && v != "off" && v != "none"
    }

    /** Relationship id -> target part path, for the relationships of [part]. */
    fun rels(parts: Map<String, ByteArray>, part: String): Map<String, String> {
        val dir = part.substringBeforeLast('/', "")
        val relPath = (if (dir.isEmpty()) "" else "$dir/") + "_rels/" + part.substringAfterLast('/') + ".rels"
        val doc = parse(parts, relPath) ?: return emptyMap()
        val out = HashMap<String, String>()
        for (r in kids(doc.documentElement, "Relationship")) {
            if (attr(r, "TargetMode") == "External") { out[attr(r, "Id") ?: continue] = "external:" + (attr(r, "Target") ?: ""); continue }
            val target = attr(r, "Target") ?: continue
            out[attr(r, "Id") ?: continue] = resolve(dir, target)
        }
        return out
    }

    private fun resolve(dir: String, target: String): String {
        if (target.startsWith("/")) return target.removePrefix("/")
        val parts = (if (dir.isEmpty()) emptyList() else dir.split('/')).toMutableList()
        for (p in target.split('/')) when (p) {
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            ".", "" -> {}
            else -> parts.add(p)
        }
        return parts.joinToString("/")
    }

    /** The main part named in _rels/.rels (officeDocument), or [fallback]. */
    fun mainPart(parts: Map<String, ByteArray>, fallback: String): String {
        val doc = parse(parts, "_rels/.rels") ?: return fallback
        for (r in kids(doc.documentElement, "Relationship")) {
            if (attr(r, "Type")?.endsWith("/officeDocument") == true) return attr(r, "Target")?.removePrefix("/") ?: fallback
        }
        return fallback
    }

    fun zip(parts: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in parts) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun text(s: String) = OdfBuild.esc(s)

    /** docProps/core.xml with the time of writing. */
    fun coreProps(): String {
        val now = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><dcterms:created xsi:type="dcterms:W3CDTF">$now</dcterms:created><dcterms:modified xsi:type="dcterms:W3CDTF">$now</dcterms:modified></cp:coreProperties>"""
    }
}
