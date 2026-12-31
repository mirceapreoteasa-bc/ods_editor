package org.odseditor.core

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** OpenDocument namespaces used by the editor. */
object Ns {
    const val OFFICE = "urn:oasis:names:tc:opendocument:xmlns:office:1.0"
    const val STYLE = "urn:oasis:names:tc:opendocument:xmlns:style:1.0"
    const val TEXT = "urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    const val TABLE = "urn:oasis:names:tc:opendocument:xmlns:table:1.0"
    const val FO = "urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
    const val NUMBER = "urn:oasis:names:tc:opendocument:xmlns:datastyle:1.0"
    const val SVG = "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
    /** Formulas are stored as "of:=..."; LibreOffice reads them only when this prefix is declared. */
    const val OF = "urn:oasis:names:tc:opendocument:xmlns:of:1.2"
    const val XMLNS = "http://www.w3.org/2000/xmlns/"

    /** Prefixes used when a file does not declare a namespace we need. */
    val preferredPrefix = mapOf(
        OFFICE to "office", STYLE to "style", TEXT to "text", TABLE to "table",
        FO to "fo", NUMBER to "number", SVG to "svg",
    )
}

class OdsFormatException(message: String) : Exception(message)

internal object Xml {

    fun parse(bytes: ByteArray, what: String): Document {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        // Office files never need a DOCTYPE; refusing one rules out entity tricks.
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { f.isExpandEntityReferences = false }
        return try {
            val b = f.newDocumentBuilder()
            // problems come back as the exception below; the parser's own "[Fatal Error]" lines on the terminal are not wanted
            b.setErrorHandler(object : org.xml.sax.ErrorHandler {
                override fun warning(e: org.xml.sax.SAXParseException) {}
                override fun error(e: org.xml.sax.SAXParseException) { throw e }
                override fun fatalError(e: org.xml.sax.SAXParseException) { throw e }
            })
            b.parse(ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            throw OdsFormatException("Damaged $what (${e.message ?: e.javaClass.simpleName})")
        }
    }

    /**
     * Writes the DOM back out by hand, so the result is the same on Android and on the PC
     * (their built-in XML writers differ) and nothing is re-indented or reordered.
     */
    fun serialize(doc: Document): ByteArray {
        val sb = StringBuilder(64 * 1024)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        var n = doc.firstChild
        while (n != null) {
            write(n, sb)
            n = n.nextSibling
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun write(node: Node, sb: StringBuilder) {
        when (node.nodeType) {
            Node.ELEMENT_NODE -> {
                val el = node as Element
                sb.append('<').append(el.nodeName)
                val attrs = el.attributes
                for (i in 0 until attrs.length) {
                    val a = attrs.item(i)
                    sb.append(' ').append(a.nodeName).append("=\"")
                    escape(a.nodeValue, sb, attr = true)
                    sb.append('"')
                }
                if (!el.hasChildNodes()) {
                    sb.append("/>")
                } else {
                    sb.append('>')
                    var c = el.firstChild
                    while (c != null) {
                        write(c, sb)
                        c = c.nextSibling
                    }
                    sb.append("</").append(el.nodeName).append('>')
                }
            }
            Node.TEXT_NODE -> escape(node.nodeValue, sb, attr = false)
            Node.CDATA_SECTION_NODE -> escape(node.nodeValue, sb, attr = false)
            Node.COMMENT_NODE -> sb.append("<!--").append(node.nodeValue).append("-->")
            Node.PROCESSING_INSTRUCTION_NODE -> sb.append("<?").append(node.nodeName).append(' ')
                .append(node.nodeValue).append("?>")
            else -> {}
        }
    }

    private fun escape(s: String?, sb: StringBuilder, attr: Boolean) {
        if (s == null) return
        for (ch in s) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> if (attr) sb.append("&quot;") else sb.append(ch)
                '\n' -> if (attr) sb.append("&#10;") else sb.append(ch)
                '\r' -> sb.append("&#13;")
                '\t' -> if (attr) sb.append("&#9;") else sb.append(ch)
                else -> if (ch < ' ') { /* not allowed in XML 1.0: drop */ } else sb.append(ch)
            }
        }
    }

    // ------------------------------------------------------------- DOM helpers

    fun Element.attr(ns: String, local: String): String? =
        if (hasAttributeNS(ns, local)) getAttributeNS(ns, local) else null

    fun children(el: Element): List<Element> {
        val out = ArrayList<Element>()
        var c = el.firstChild
        while (c != null) {
            if (c is Element) out.add(c)
            c = c.nextSibling
        }
        return out
    }

    fun child(el: Element, ns: String, local: String): Element? {
        var c = el.firstChild
        while (c != null) {
            if (c is Element && c.namespaceURI == ns && c.localName == local) return c
            c = c.nextSibling
        }
        return null
    }

    fun descendants(root: Node, ns: String, local: String): List<Element> {
        val list = when (root) {
            is Element -> root.getElementsByTagNameNS(ns, local)
            is Document -> root.getElementsByTagNameNS(ns, local)
            else -> return emptyList()
        }
        return (0 until list.length).mapNotNull { list.item(it) as? Element }
    }

    fun Element.isA(ns: String, local: String) = namespaceURI == ns && localName == local

    /** Qualified name for [local] in [ns], declaring the namespace on the root if the file lacks it. */
    fun qname(doc: Document, ns: String, local: String): String {
        val root = doc.documentElement
        var prefix = root.lookupPrefix(ns)
        if (prefix == null) {
            prefix = Ns.preferredPrefix[ns] ?: "ns${ns.hashCode().toUInt()}"
            // pick a free prefix
            var p = prefix
            var i = 1
            while (root.lookupNamespaceURI(p) != null) { p = prefix + i++ }
            prefix = p
            root.setAttributeNS(Ns.XMLNS, "xmlns:$prefix", ns)
        }
        return "$prefix:$local"
    }

    fun create(doc: Document, ns: String, local: String): Element =
        doc.createElementNS(ns, qname(doc, ns, local))

    fun setAttr(el: Element, ns: String, local: String, value: String) {
        el.setAttributeNS(ns, qname(el.ownerDocument, ns, local), value)
    }

    /** Plain text of a text:p / text:span, with text:s, text:tab and text:line-break expanded. */
    fun paragraphText(node: Node): String {
        val sb = StringBuilder()
        fun walk(n: Node) {
            var c = n.firstChild
            while (c != null) {
                when {
                    c.nodeType == Node.TEXT_NODE || c.nodeType == Node.CDATA_SECTION_NODE -> sb.append(c.nodeValue)
                    c is Element && c.namespaceURI == Ns.TEXT && c.localName == "s" ->
                        repeat((c.getAttributeNS(Ns.TEXT, "c").toIntOrNull() ?: 1).coerceIn(1, 1000)) { sb.append(' ') }
                    c is Element && c.namespaceURI == Ns.TEXT && c.localName == "tab" -> sb.append('\t')
                    c is Element && c.namespaceURI == Ns.TEXT && c.localName == "line-break" -> sb.append('\n')
                    c is Element && c.namespaceURI == Ns.OFFICE && c.localName == "annotation" -> {}
                    c is Element -> walk(c)
                }
                c = c.nextSibling
            }
        }
        walk(node)
        return sb.toString()
    }
}
