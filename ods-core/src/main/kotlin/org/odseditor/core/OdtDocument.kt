package org.odseditor.core

import org.odseditor.core.Xml.attr
import org.odseditor.core.Xml.isA
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** How a piece of text looks, fully worked out (paragraph style, then spans on top). */
data class TextLook(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val color: Int? = null,       // 0xRRGGBB, null = automatic (black)
    val highlight: Int? = null,   // 0xRRGGBB, null = none
    val sizePt: Float = 12f,
    val font: String? = null,
)

enum class ParaAlign { START, CENTER, END, JUSTIFY }

/** The paragraph kinds offered by the Paragraph button. */
enum class ParaKind(val label: String, val styleName: String, val level: Int) {
    NORMAL("Normal", "Standard", 0),
    TITLE("Title", "Title", 0),
    H1("Heading 1", "Heading_20_1", 1),
    H2("Heading 2", "Heading_20_2", 2),
    H3("Heading 3", "Heading_20_3", 3),
}

/**
 * A piece of a paragraph with one look. A run with [objectId] >= 0 is one OBJ character
 * ('￼') standing for something the editor keeps but does not edit: a picture, a field,
 * a footnote, a comment, a bookmark. [label] is what to show for it ("" = nothing).
 * [styles] are the span style names the run came from (outer first); [linkId] its hyperlink.
 */
data class TextRun(
    val text: String,
    val look: TextLook,
    val styles: List<String> = emptyList(),
    val linkId: Int = -1,
    val objectId: Int = -1,
    val label: String = "",
) {
    val isObject get() = objectId >= 0
    companion object { const val OBJ = '￼' }
}

/** Where a paragraph sits in a table: grid row and column of its cell (0-based). */
class TableCellInfo(val table: org.w3c.dom.Element, val row: Int, val col: Int)

/** One cell of a table's grid, for drawing it. */
data class TableCellBox(val row: Int, val col: Int, val rowSpan: Int, val colSpan: Int, val background: Int?)

/** A table's grid: size, relative column widths, and its cells (covered positions left out). */
class TableShape(val rows: Int, val cols: Int, val widths: List<Float>, val cells: List<TableCellBox>)

/** One paragraph or heading of the document, wherever it sits (body, list, table cell). */
class OdtParagraph internal constructor(
    val el: Element,
    /** 0 outside lists. */
    val listLevel: Int,
    /** "•", "1.", "a)" for the first paragraph of a list item, "" for the following ones, null outside lists. */
    val listMark: String?,
    /** "Table1 B2" for text in a table cell, else null. */
    val place: String?,
    /** The table cells it is in, outermost first (more than one for a table inside a table). */
    val cells: List<TableCellInfo> = emptyList(),
) {
    val headingLevel: Int
        get() = if (el.isA(Ns.TEXT, "h")) (el.getAttributeNS(Ns.TEXT, "outline-level").toIntOrNull() ?: 1).coerceIn(1, 10) else 0
    val styleName: String? get() = el.getAttributeNS(Ns.TEXT, "style-name").ifEmpty { null }
}

/**
 * An opened .odt package. Like [OdsDocument], only content.xml and styles.xml are parsed and
 * every other part (pictures, settings, macros) is written back byte for byte. A paragraph
 * is rewritten only when it is edited; everything else in content.xml stays as it was.
 */
class OdtDocument private constructor(
    private val entries: LinkedHashMap<String, ByteArray>,
    val content: Document,
    val stylesXml: Document,
) {
    var modified = false
        private set

    fun markModified() { modified = true }

    private var version = 0L
    private var stylesTouched = false

    private fun touch() { modified = true; version++ }

    // ------------------------------------------------------------------ undo

    private class Snapshot(val label: String, val version: Long, val content: ByteArray, val styles: ByteArray?)

    private val undoStack = ArrayDeque<Snapshot>()
    private var batchDepth = 0

    val undoLabel: String? get() = undoStack.lastOrNull { it.version != version }?.label

    private fun checkpoint(label: String) {
        if (batchDepth > 0) return
        val top = undoStack.lastOrNull()
        if (top != null && top.version == version) undoStack.removeLast()
        undoStack.addLast(Snapshot(label, version, pack(Xml.serialize(content)), if (stylesTouched) pack(Xml.serialize(stylesXml)) else null))
        while (undoStack.size > MAX_UNDO || (undoStack.size > 1 && undoStack.sumOf { it.content.size.toLong() + (it.styles?.size ?: 0) } > 40L * 1024 * 1024)) undoStack.removeFirst()
    }

    /** Runs [block] as one undo step. */
    fun <T> batch(label: String, block: () -> T): T {
        checkpoint(label)
        batchDepth++
        try { return block() } finally { batchDepth-- }
    }

    /** Takes back the last change; its name, or null when there is nothing to undo. */
    fun undo(): String? {
        while (true) {
            val top = undoStack.removeLastOrNull() ?: return null
            if (top.version == version) continue
            val fresh = Xml.parse(unpack(top.content), "undo copy")
            content.replaceChild(content.importNode(fresh.documentElement, true), content.documentElement)
            // styles.xml only ever gains styles; older steps may still use them, so it is kept as is
            parts.clear()
            spanSignatures.clear(); spanSignaturesBuilt = false
            paraSignatures.clear(); paraSignaturesBuilt = false
            stylesChanged()
            touch()
            refresh()
            return top.label
        }
    }

    private fun pack(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(out, java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED)).use { it.write(b) }
        return out.toByteArray()
    }

    private fun unpack(b: ByteArray): ByteArray = java.util.zip.InflaterInputStream(ByteArrayInputStream(b)).use { it.readBytes() }

    // ------------------------------------------------------------------ paragraphs

    private val textBody: Element
        get() {
            val body = Xml.child(content.documentElement, Ns.OFFICE, "body") ?: throw OdsFormatException("content.xml has no office:body")
            return Xml.child(body, Ns.OFFICE, "text") ?: throw OdsFormatException("Not a text document")
        }

    /** Every paragraph and heading in reading order. Rebuilt after changes that add or remove some. */
    var paragraphs: List<OdtParagraph> = emptyList()
        private set

    private fun refresh() {
        val out = ArrayList<OdtParagraph>()
        collect(textBody, out, 0, null, null, emptyList())
        paragraphs = out
    }

    fun paragraphOf(el: Element): OdtParagraph? = paragraphs.firstOrNull { it.el === el }

    private val containers = setOf(
        "section", "table-of-content", "index-body", "index-title", "illustration-index", "alphabetical-index",
        "bibliography", "object-index", "table-index", "user-index",
    )

    private fun collect(container: Element, out: MutableList<OdtParagraph>, listLevel: Int, listStyle: String?, place: String?, cells: List<TableCellInfo>) {
        for (c in Xml.children(container)) {
            when {
                c.isA(Ns.TEXT, "p") || c.isA(Ns.TEXT, "h") -> out.add(OdtParagraph(c, 0, null, place, cells))
                c.isA(Ns.TEXT, "list") -> collectList(c, out, listLevel + 1, listStyle, place, cells)
                c.isA(Ns.TABLE, "table") -> collectTable(c, out, c.getAttributeNS(Ns.TABLE, "name").ifEmpty { "Table" }, intArrayOf(0), cells)
                c.namespaceURI == Ns.TEXT && c.localName in containers -> collect(c, out, listLevel, listStyle, place, cells)
            }
        }
    }

    private fun collectList(list: Element, out: MutableList<OdtParagraph>, level: Int, outerStyle: String?, place: String?, cells: List<TableCellInfo>) {
        val styleName = list.attr(Ns.TEXT, "style-name") ?: outerStyle
        var number = 0
        for (item in Xml.children(list)) {
            if (!(item.isA(Ns.TEXT, "list-item") || item.isA(Ns.TEXT, "list-header"))) continue
            item.attr(Ns.TEXT, "start-value")?.toIntOrNull()?.let { number = it - 1 }
            val header = item.isA(Ns.TEXT, "list-header")
            if (!header) number++
            var first = true
            for (c in Xml.children(item)) {
                when {
                    c.isA(Ns.TEXT, "p") || c.isA(Ns.TEXT, "h") -> {
                        val mark = if (first && !header) listMark(styleName ?: paraListStyle(c), level, number) else ""
                        out.add(OdtParagraph(c, level, mark, place, cells))
                        first = false
                    }
                    c.isA(Ns.TEXT, "list") -> collectList(c, out, level + 1, styleName, place, cells)
                }
            }
        }
    }

    private fun collectTable(table: Element, out: MutableList<OdtParagraph>, name: String, row: IntArray, outer: List<TableCellInfo>) {
        for (c in Xml.children(table)) {
            when {
                c.isA(Ns.TABLE, "table-row") -> {
                    var col = 0
                    for (cell in Xml.children(c)) {
                        val repeat = (cell.attr(Ns.TABLE, "number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 1024)
                        if (cell.isA(Ns.TABLE, "table-cell"))
                            collect(cell, out, 0, null, "$name ${CellRef.name(row[0], col)}", outer + TableCellInfo(table, row[0], col))
                        if (cell.isA(Ns.TABLE, "table-cell") || cell.isA(Ns.TABLE, "covered-table-cell")) col += repeat
                    }
                    row[0] += (c.attr(Ns.TABLE, "number-rows-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 1000)
                }
                c.isA(Ns.TABLE, "table-header-rows") || c.isA(Ns.TABLE, "table-rows") || c.isA(Ns.TABLE, "table-row-group") ->
                    collectTable(c, out, name, row, outer)
            }
        }
    }

    // ------------------------------------------------------------------ lists

    private fun paraListStyle(p: Element): String? {
        var n = p.attr(Ns.TEXT, "style-name")
        var guard = 0
        while (n != null && guard++ < 20) {
            val st = findStyle(n, "paragraph") ?: return null
            st.attr(Ns.STYLE, "list-style-name")?.let { if (it.isNotEmpty()) return it }
            n = st.attr(Ns.STYLE, "parent-style-name")
        }
        return null
    }

    private fun listMark(styleName: String?, level: Int, number: Int): String {
        val ls = styleName?.let { findListStyle(it) }
        val lvl = ls?.let { s -> Xml.children(s).firstOrNull { it.getAttributeNS(Ns.TEXT, "level") == level.toString() } }
        if (lvl != null && lvl.localName == "list-level-style-number") {
            val fmt = lvl.attr(Ns.STYLE, "num-format") ?: "1"
            if (fmt.isEmpty()) return ""
            return (lvl.attr(Ns.STYLE, "num-prefix") ?: "") + numberText(number, fmt) + (lvl.attr(Ns.STYLE, "num-suffix") ?: "")
        }
        val ch = lvl?.attr(Ns.TEXT, "bullet-char")?.firstOrNull()
        // OpenSymbol private-use bullets do not exist in phone fonts
        return if (ch == null || ch in ''..'') "•" else ch.toString()
    }

    private fun numberText(n: Int, fmt: String): String = when (fmt) {
        "a" -> alpha(n).lowercase()
        "A" -> alpha(n)
        "i" -> roman(n).lowercase()
        "I" -> roman(n)
        else -> n.toString()
    }

    private fun alpha(n: Int): String {
        if (n <= 0) return n.toString()
        var x = n; val sb = StringBuilder()
        while (x > 0) { x--; sb.insert(0, ('A' + x % 26)); x /= 26 }
        return sb.toString()
    }

    private fun roman(n: Int): String {
        if (n !in 1..3999) return n.toString()
        val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var x = n; val sb = StringBuilder()
        for (i in v.indices) while (x >= v[i]) { sb.append(s[i]); x -= v[i] }
        return sb.toString()
    }

    private fun findListStyle(name: String): Element? {
        for (container in styleContainers()) {
            for (e in Xml.children(container)) if (e.isA(Ns.TEXT, "list-style") && e.getAttributeNS(Ns.STYLE, "name") == name) return e
        }
        return null
    }

    // ------------------------------------------------------------------ styles

    private fun contentAuto(): Element? = Xml.child(content.documentElement, Ns.OFFICE, "automatic-styles")
    private fun commonStyles(): Element? = Xml.child(stylesXml.documentElement, Ns.OFFICE, "styles")
    private fun stylesAuto(): Element? = Xml.child(stylesXml.documentElement, Ns.OFFICE, "automatic-styles")
    private fun styleContainers() = listOfNotNull(contentAuto(), commonStyles(), stylesAuto())

    private val styleCache = HashMap<String, Element?>()
    private val lookCache = HashMap<String, TextLook>()

    /** Forget worked-out styles (a style was added, or Undo replaced content.xml). */
    private fun stylesChanged() { styleCache.clear(); lookCache.clear(); propCache.clear() }

    private fun findStyle(name: String, family: String): Element? = styleCache.getOrPut("$family|$name") { findStyleSlow(name, family) }

    private fun findStyleSlow(name: String, family: String): Element? {
        for (container in styleContainers()) {
            for (e in Xml.children(container)) {
                if (e.isA(Ns.STYLE, "style") && e.getAttributeNS(Ns.STYLE, "family") == family && e.getAttributeNS(Ns.STYLE, "name") == name) return e
            }
        }
        return null
    }

    private fun isCommon(name: String, family: String): Boolean =
        commonStyles()?.let { c -> Xml.children(c).any { it.isA(Ns.STYLE, "style") && it.getAttributeNS(Ns.STYLE, "family") == family && it.getAttributeNS(Ns.STYLE, "name") == name } } ?: false

    private fun isContentAuto(name: String, family: String): Boolean =
        contentAuto()?.let { c -> Xml.children(c).any { it.isA(Ns.STYLE, "style") && it.getAttributeNS(Ns.STYLE, "family") == family && it.getAttributeNS(Ns.STYLE, "name") == name } } ?: false

    private fun defaultStyle(family: String): Element? =
        commonStyles()?.let { c -> Xml.children(c).firstOrNull { it.isA(Ns.STYLE, "default-style") && it.getAttributeNS(Ns.STYLE, "family") == family } }

    private fun key(a: Node) = "${a.namespaceURI}|${a.localName ?: a.nodeName}"

    /** Lays the text-properties of [style] over [m]; percent font sizes are worked out against what is below. */
    private fun mergeText(m: MutableMap<String, String>, style: Element) {
        val tp = Xml.child(style, Ns.STYLE, "text-properties") ?: return
        val attrs = tp.attributes
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            val k = key(a)
            var v = a.nodeValue
            if (k == FONT_SIZE && v.endsWith("%")) {
                val pct = v.dropLast(1).toFloatOrNull() ?: continue
                val below = m[FONT_SIZE]?.let { StyleBook.lengthPt(it) } ?: DEFAULT_PT
                v = "${below * pct / 100}pt"
            }
            m[k] = v
        }
    }

    private val propCache = HashMap<String, Map<String, String>>()

    /** Text properties of a paragraph style, its parents and the default paragraph style underneath. */
    private fun paraTextProps(name: String?): Map<String, String> = propCache.getOrPut("p|" + (name ?: "")) {
        val m = HashMap<String, String>()
        defaultStyle("paragraph")?.let { mergeText(m, it) }
        for (el in chain(name, "paragraph").asReversed()) mergeText(m, el)
        m
    }

    private fun chain(name: String?, family: String): List<Element> {
        val out = ArrayList<Element>()
        var n = name
        var guard = 0
        while (n != null && n.isNotEmpty() && guard++ < 20) {
            val el = findStyle(n, family) ?: break
            out.add(el)
            n = el.attr(Ns.STYLE, "parent-style-name")
        }
        return out
    }

    private fun spanProps(base: Map<String, String>, spans: List<String>): Map<String, String> {
        if (spans.isEmpty()) return base
        val m = HashMap(base)
        for (s in spans) for (el in chain(s, "text").asReversed()) mergeText(m, el)
        return m
    }

    private fun runLook(paraStyle: String?, base: Map<String, String>, spans: List<String>): TextLook =
        lookCache.getOrPut("${paraStyle ?: ""}|${spans.joinToString(",")}") { lookOf(spanProps(base, spans)) }

    private fun lookOf(m: Map<String, String>): TextLook {
        val weight = m["${Ns.FO}|font-weight"]
        val face = m["${Ns.STYLE}|font-name"]
        return TextLook(
            bold = weight == "bold" || (weight?.toIntOrNull() ?: 400) >= 600,
            italic = m["${Ns.FO}|font-style"].let { it == "italic" || it == "oblique" },
            underline = m["${Ns.STYLE}|text-underline-style"].let { it != null && it != "none" },
            strike = m["${Ns.STYLE}|text-line-through-style"].let { it != null && it != "none" },
            color = if (m["${Ns.STYLE}|use-window-font-color"] == "true") null else StyleBook.parseColor(m["${Ns.FO}|color"]),
            highlight = StyleBook.parseColor(m["${Ns.FO}|background-color"]),
            sizePt = m[FONT_SIZE]?.let { StyleBook.lengthPt(it) } ?: DEFAULT_PT,
            font = face?.let { fontFamily(it) } ?: m["${Ns.FO}|font-family"]?.trim('\'', '"'),
        )
    }

    private fun fontFamily(faceName: String): String {
        for (d in listOf(content, stylesXml)) {
            for (ff in Xml.descendants(d, Ns.STYLE, "font-face")) {
                if (ff.getAttributeNS(Ns.STYLE, "name") == faceName) return ff.attr(Ns.SVG, "font-family")?.trim('\'', '"') ?: faceName
            }
        }
        return faceName
    }

    /** How the paragraph's own text looks, before any spans. */
    fun paragraphLook(p: OdtParagraph): TextLook = lookOf(paraTextProps(p.styleName))

    fun paragraphAlign(p: OdtParagraph): ParaAlign {
        for (el in chain(p.styleName, "paragraph")) {
            val v = Xml.child(el, Ns.STYLE, "paragraph-properties")?.attr(Ns.FO, "text-align") ?: continue
            return when (v) {
                "center" -> ParaAlign.CENTER
                "end", "right" -> ParaAlign.END
                "justify" -> ParaAlign.JUSTIFY
                else -> ParaAlign.START
            }
        }
        return ParaAlign.START
    }

    /** What the Paragraph button shows as the current kind. */
    fun paragraphKind(p: OdtParagraph): ParaKind? {
        if (p.headingLevel in 1..3) return ParaKind.entries.first { it.level == p.headingLevel }
        val names = chain(p.styleName, "paragraph").map { it.getAttributeNS(Ns.STYLE, "name") }
        return when {
            "Title" in names -> ParaKind.TITLE
            p.headingLevel == 0 -> ParaKind.NORMAL
            else -> null
        }
    }

    /** The paragraph style's display name ("Text Body", "Heading 2"). */
    fun paragraphStyleLabel(p: OdtParagraph): String {
        for (el in chain(p.styleName, "paragraph")) {
            if (isCommon(el.getAttributeNS(Ns.STYLE, "name"), "paragraph"))
                return el.attr(Ns.STYLE, "display-name") ?: el.getAttributeNS(Ns.STYLE, "name").replace("_20_", " ")
        }
        return if (p.headingLevel > 0) "Heading ${p.headingLevel}" else "Default"
    }

    // ------------------------------------------------------------------ reading text

    /** Elements behind [TextRun.objectId] and [TextRun.linkId]. */
    private val parts = HashMap<Int, Element>()
    private var partCounter = 0

    private fun register(el: Element): Int {
        parts.entries.firstOrNull { it.value === el }?.let { return it.key }
        val id = ++partCounter
        parts[id] = el
        return id
    }

    /** The hyperlink address of a run, or null. */
    fun linkAddress(linkId: Int): String? = parts[linkId]?.attr(XLINK, "href")

    fun text(p: OdtParagraph): String = runs(p).joinToString("") { it.text }

    /** The paragraph as runs of one look each. */
    fun runs(p: OdtParagraph): List<TextRun> {
        val base = paraTextProps(p.styleName)
        val out = ArrayList<TextRun>()
        val sb = StringBuilder()
        var curStyles: List<String> = emptyList()
        var curLink = -1
        var lastSpace = true // leading white space of a paragraph is dropped (ODF rule)

        fun flush() {
            if (sb.isEmpty()) return
            out.add(TextRun(sb.toString(), runLook(p.styleName, base, curStyles), curStyles, curLink))
            sb.setLength(0)
        }
        fun add(s: String, styles: List<String>, link: Int) {
            if (styles != curStyles || link != curLink) { flush(); curStyles = styles; curLink = link }
            sb.append(s)
        }
        fun obj(el: Element, label: String, styles: List<String>, link: Int) {
            flush()
            out.add(TextRun(TextRun.OBJ.toString(), runLook(p.styleName, base, styles), styles, link, register(el), label))
            lastSpace = false
        }

        fun walk(n: Node, styles: List<String>, link: Int) {
            var c = n.firstChild
            while (c != null) {
                if (c.nodeType == Node.TEXT_NODE || c.nodeType == Node.CDATA_SECTION_NODE) {
                    val t = StringBuilder()
                    for (ch in c.nodeValue) {
                        if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') {
                            if (!lastSpace) { t.append(' '); lastSpace = true }
                        } else { t.append(ch); lastSpace = false }
                    }
                    if (t.isNotEmpty()) add(t.toString(), styles, link)
                } else if (c is Element) {
                    val local = c.localName
                    when {
                        c.namespaceURI == Ns.TEXT && local == "span" -> {
                            val name = c.getAttributeNS(Ns.TEXT, "style-name")
                            walk(c, if (name.isEmpty()) styles else styles + name, link)
                        }
                        c.namespaceURI == Ns.TEXT && local == "a" -> walk(c, styles, register(c))
                        c.namespaceURI == Ns.TEXT && local == "s" -> {
                            add(" ".repeat((c.getAttributeNS(Ns.TEXT, "c").toIntOrNull() ?: 1).coerceIn(1, 1000)), styles, link)
                            lastSpace = false
                        }
                        c.namespaceURI == Ns.TEXT && local == "tab" -> { add("\t", styles, link); lastSpace = false }
                        c.namespaceURI == Ns.TEXT && local == "line-break" -> { add("\n", styles, link); lastSpace = false }
                        else -> obj(c, objectLabel(c), styles, link)
                    }
                }
                c = c.nextSibling
            }
        }
        walk(p.el, emptyList(), -1)
        flush()
        return out
    }

    private val invisible = setOf(
        "soft-page-break", "bookmark", "bookmark-start", "bookmark-end", "reference-mark", "reference-mark-start",
        "reference-mark-end", "toc-mark", "toc-mark-start", "toc-mark-end", "alphabetical-index-mark",
        "alphabetical-index-mark-start", "alphabetical-index-mark-end", "user-index-mark", "user-index-mark-start",
        "user-index-mark-end", "change", "change-start", "change-end",
    )

    private fun objectLabel(el: Element): String {
        val local = el.localName
        return when {
            el.namespaceURI == Ns.TEXT && local in invisible -> ""
            el.namespaceURI == Ns.OFFICE && local == "annotation-end" -> ""
            el.namespaceURI == Ns.OFFICE && local == "annotation" -> "[comment]"
            el.namespaceURI == Ns.TEXT && local == "note" -> {
                val cite = Xml.child(el, Ns.TEXT, "note-citation")?.textContent?.trim().orEmpty()
                if (el.getAttributeNS(Ns.TEXT, "note-class") == "endnote") "[endnote $cite]" else "[footnote $cite]"
            }
            el.namespaceURI == DRAW -> if (Xml.descendants(el, DRAW, "image").isNotEmpty()) "[picture]" else "[drawing]"
            else -> Xml.paragraphText(el).replace('\n', ' ').ifEmpty { "[…]" }
        }
    }

    // ------------------------------------------------------------------ writing text

    /** Replaces the paragraph's content. One undo step. */
    fun setRuns(p: OdtParagraph, runs: List<TextRun>) {
        checkpoint("Typing")
        writeRuns(p, runs)
        touch()
    }

    private fun writeRuns(p: OdtParagraph, runsIn: List<TextRun>) {
        val base = paraTextProps(p.styleName)
        val baseLook = lookOf(base)
        // join neighbours that will be written the same way
        val runs = ArrayList<TextRun>()
        for (r in runsIn) {
            if (r.text.isEmpty()) continue
            val last = runs.lastOrNull()
            if (last != null && !last.isObject && !r.isObject && last.look == r.look && last.styles == r.styles && last.linkId == r.linkId)
                runs[runs.size - 1] = last.copy(text = last.text + r.text)
            else runs.add(r)
        }
        // the span style names each run gets
        val spanNames: List<List<String>> = runs.map { r ->
            if (r.styles.isNotEmpty() && runLook(p.styleName, base, r.styles) == r.look) r.styles
            else listOfNotNull(spanStyleFor(base, baseLook, r))
        }
        // take the old content out; objects that were inside are moved, others copied
        val inside = HashSet<Element>()
        fun mark(n: Node) { var c = n.firstChild; while (c != null) { if (c is Element) { inside.add(c); mark(c) }; c = c.nextSibling } }
        mark(p.el)
        while (p.el.firstChild != null) p.el.removeChild(p.el.firstChild)
        val used = HashSet<Element>()

        val writer = TextWriter(runs.joinToString("") { it.text })
        var i = 0
        while (i < runs.size) {
            val link = runs[i].linkId
            var j = i
            while (j < runs.size && runs[j].linkId == link) j++
            val linkEl = parts[link]
            val holder: Element = if (linkEl != null) {
                (linkEl.cloneNode(false) as Element).also { p.el.appendChild(it) }
            } else p.el
            var k = i
            while (k < j) {
                val names = spanNames[k]
                var m = k
                while (m < j && spanNames[m] == names) m++
                var target = holder
                for (nm in names) {
                    val span = Xml.create(content, Ns.TEXT, "span")
                    Xml.setAttr(span, Ns.TEXT, "style-name", nm)
                    target.appendChild(span)
                    target = span
                }
                for (r in runs.subList(k, m)) {
                    if (r.isObject) {
                        val src = parts[r.objectId] ?: run { writer.skip(); null } ?: continue
                        val node = if (src in inside && src !in used) src else src.cloneNode(true) as Element
                        val imported = if (node.ownerDocument === content) node else content.importNode(node, true) as Element
                        used.add(src)
                        writer.objectTo(target, imported)
                    } else writer.textTo(target, r.text)
                }
                k = m
            }
            i = j
        }
    }

    /**
     * Writes text with ODF's white-space rules: a space is written as itself only when it is
     * the single space between two other characters; all others become text:s.
     * [full] is the whole paragraph's text, so a space can see what follows it.
     */
    private inner class TextWriter(private val full: String) {
        private var prevSpace = true
        private var pos = 0

        fun skip() { pos++ }

        fun objectTo(target: Element, el: Element) {
            target.appendChild(el); prevSpace = false; pos++
        }

        fun textTo(target: Element, text: String) {
            val sb = StringBuilder()
            fun flushText() { if (sb.isNotEmpty()) { target.appendChild(content.createTextNode(sb.toString())); sb.setLength(0) } }
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                if (ch == ' ') {
                    var n = 1
                    while (i + n < text.length && text[i + n] == ' ') n++
                    val after = pos + i + n
                    val nextIsText = after < full.length && full[after] != ' '
                    if (!prevSpace && n == 1 && nextIsText) sb.append(' ')
                    else if (!prevSpace && nextIsText) { sb.append(' '); flushText(); spaces(target, n - 1) }
                    else { flushText(); spaces(target, n) } // leading, trailing or after another space: kept with text:s
                    prevSpace = true
                    i += n
                    continue
                }
                when (ch) {
                    '\t' -> { flushText(); target.appendChild(Xml.create(content, Ns.TEXT, "tab")); prevSpace = false }
                    '\n' -> { flushText(); target.appendChild(Xml.create(content, Ns.TEXT, "line-break")); prevSpace = true }
                    TextRun.OBJ, '\r' -> {} // a stray object mark (from pasted text) is dropped
                    else -> { if (ch >= ' ' || ch.isSurrogate()) sb.append(ch); prevSpace = false }
                }
                i++
            }
            flushText()
            pos += text.length
        }

        private fun spaces(target: Element, n: Int) {
            val s = Xml.create(content, Ns.TEXT, "s")
            if (n > 1) Xml.setAttr(s, Ns.TEXT, "c", n.toString())
            target.appendChild(s)
        }
    }

    private val spanSignatures = HashMap<String, String>()
    private var spanSignaturesBuilt = false
    private var nameCounter = 0

    /** The name of an automatic text style giving [r] its look over the paragraph's, or null when none is needed. */
    private fun spanStyleFor(base: Map<String, String>, baseLook: TextLook, r: TextRun): String? {
        // start from what the run's old spans set, so things the editor does not know (superscript...) stay
        val attrs = LinkedHashMap<String, String>()
        for (s in r.styles) for (el in chain(s, "text").asReversed()) {
            val tp = Xml.child(el, Ns.STYLE, "text-properties") ?: continue
            val a = tp.attributes
            for (i in 0 until a.length) attrs[key(a.item(i))] = a.item(i).nodeValue
        }
        val now = lookOf(spanProps(base, r.styles))
        val want = r.look
        fun set(vararg kv: Pair<String, String>) { for ((k, v) in kv) attrs[k] = v }
        if (want.bold != now.bold) { val w = if (want.bold) "bold" else "normal"; set(FO_W to w, "${Ns.STYLE}|font-weight-asian" to w, "${Ns.STYLE}|font-weight-complex" to w) }
        if (want.italic != now.italic) { val s = if (want.italic) "italic" else "normal"; set("${Ns.FO}|font-style" to s, "${Ns.STYLE}|font-style-asian" to s, "${Ns.STYLE}|font-style-complex" to s) }
        if (want.underline != now.underline) {
            if (want.underline) set("${Ns.STYLE}|text-underline-style" to "solid", "${Ns.STYLE}|text-underline-width" to "auto", "${Ns.STYLE}|text-underline-color" to "font-color")
            else set("${Ns.STYLE}|text-underline-style" to "none")
        }
        if (want.strike != now.strike) set("${Ns.STYLE}|text-line-through-style" to if (want.strike) "solid" else "none")
        if (want.color != now.color) {
            attrs.remove("${Ns.STYLE}|use-window-font-color")
            set("${Ns.FO}|color" to StyleBook.hex(want.color ?: 0))
        }
        if (want.highlight != now.highlight) set("${Ns.FO}|background-color" to (want.highlight?.let { StyleBook.hex(it) } ?: "transparent"))
        if (want.sizePt != now.sizePt) { val s = StyleBook.ptText(want.sizePt); set(FONT_SIZE to s, "${Ns.STYLE}|font-size-asian" to s, "${Ns.STYLE}|font-size-complex" to s) }
        if (want.font != now.font) {
            attrs.remove("${Ns.FO}|font-family"); attrs.remove("${Ns.STYLE}|font-family-generic"); attrs.remove("${Ns.STYLE}|font-pitch")
            if (want.font == null) attrs.remove("${Ns.STYLE}|font-name") else { ensureFontFace(want.font); set("${Ns.STYLE}|font-name" to want.font) }
        }
        // nothing left that differs from the paragraph: no span
        if (attrs.isEmpty()) return null
        if (want == baseLook && attrs.keys.all { it in MODELED }) return null
        val sig = attrs.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${it.value}" }
        buildSpanSignatures()
        spanSignatures[sig]?.let { return it }
        val st = Xml.create(content, Ns.STYLE, "style")
        val name = freshName("TW")
        Xml.setAttr(st, Ns.STYLE, "name", name)
        Xml.setAttr(st, Ns.STYLE, "family", "text")
        val tp = Xml.create(content, Ns.STYLE, "text-properties")
        for ((k, v) in attrs) {
            val ns = k.substringBefore('|'); val local = k.substringAfter('|')
            Xml.setAttr(tp, ns, local, v)
        }
        st.appendChild(tp)
        ensureContentAuto().appendChild(st)
        spanSignatures[sig] = name
        stylesChanged()
        return name
    }

    private fun buildSpanSignatures() {
        if (spanSignaturesBuilt) return
        spanSignaturesBuilt = true
        val auto = contentAuto() ?: return
        for (s in Xml.children(auto)) {
            if (!s.isA(Ns.STYLE, "style") || s.getAttributeNS(Ns.STYLE, "family") != "text") continue
            if (s.hasAttributeNS(Ns.STYLE, "parent-style-name")) continue
            val kids = Xml.children(s)
            if (kids.size != 1 || !kids[0].isA(Ns.STYLE, "text-properties")) continue
            val a = kids[0].attributes
            val sig = (0 until a.length).map { a.item(it) }.map { key(it) to it.nodeValue }.sortedBy { it.first }.joinToString(";") { "${it.first}=${it.second}" }
            spanSignatures.putIfAbsent(sig, s.getAttributeNS(Ns.STYLE, "name"))
        }
    }

    private fun freshName(prefix: String): String {
        val used = HashSet<String>()
        for (d in listOf(content, stylesXml)) for (s in Xml.descendants(d, Ns.STYLE, "style")) used.add(s.getAttributeNS(Ns.STYLE, "name"))
        while (true) {
            val n = "$prefix${++nameCounter}"
            if (n !in used) return n
        }
    }

    private fun ensureContentAuto(): Element = contentAuto() ?: Xml.create(content, Ns.OFFICE, "automatic-styles").also {
        content.documentElement.insertBefore(it, Xml.child(content.documentElement, Ns.OFFICE, "body"))
    }

    private fun ensureFontFace(name: String) {
        if (listOf(content, stylesXml).any { d -> Xml.descendants(d, Ns.STYLE, "font-face").any { it.getAttributeNS(Ns.STYLE, "name") == name } }) return
        val root = content.documentElement
        var decls = Xml.child(root, Ns.OFFICE, "font-face-decls")
        if (decls == null) {
            decls = Xml.create(content, Ns.OFFICE, "font-face-decls")
            root.insertBefore(decls, Xml.child(root, Ns.OFFICE, "automatic-styles") ?: Xml.child(root, Ns.OFFICE, "body"))
        }
        val ff = Xml.create(content, Ns.STYLE, "font-face")
        Xml.setAttr(ff, Ns.STYLE, "name", name)
        Xml.setAttr(ff, Ns.SVG, "font-family", if (name.contains(' ')) "'$name'" else name)
        Xml.setAttr(ff, Ns.STYLE, "font-family-generic", OdsDocument.genericFamily(name))
        decls.appendChild(ff)
    }

    // ------------------------------------------------------------------ paragraph changes

    /** A new paragraph after [p] holding [runs] (Enter). Inside a list it becomes a new list item. */
    fun insertAfter(p: OdtParagraph, runs: List<TextRun>, label: String = "New paragraph"): OdtParagraph = batch(label) {
        val el = Xml.create(content, Ns.TEXT, "p")
        nextStyleFor(p)?.let { Xml.setAttr(el, Ns.TEXT, "style-name", it) }
        val parent = p.el.parentNode as Element
        if (parent.isA(Ns.TEXT, "list-item") && Xml.children(parent).last() === p.el) {
            val item = Xml.create(content, Ns.TEXT, "list-item")
            item.appendChild(el)
            parent.parentNode.insertBefore(item, parent.nextSibling)
        } else parent.insertBefore(el, p.el.nextSibling)
        val fresh = OdtParagraph(el, p.listLevel, p.listMark?.let { "" }, p.place, p.cells)
        writeRuns(fresh, runs)
        touch()
        refresh()
        paragraphOf(el) ?: fresh
    }

    private fun nextStyleFor(p: OdtParagraph): String? {
        val name = p.styleName ?: return null
        val kind = paragraphKind(p)
        if (p.headingLevel > 0 || kind == ParaKind.TITLE) {
            for (el in chain(name, "paragraph")) el.attr(Ns.STYLE, "next-style-name")?.takeIf { it.isNotEmpty() && findStyle(it, "paragraph") != null }?.let { return it }
            return listOf("Text_20_body", "Standard").firstOrNull { findStyle(it, "paragraph") != null }
        }
        // an automatic style that starts a new page would put a page break before every new paragraph
        val st = findStyle(name, "paragraph")
        if (st != null && isContentAuto(name, "paragraph")) {
            val pp = Xml.child(st, Ns.STYLE, "paragraph-properties")
            val breaks = pp?.attr(Ns.FO, "break-before")?.let { it != "auto" } == true || st.hasAttributeNS(Ns.STYLE, "master-page-name")
            if (breaks) return st.attr(Ns.STYLE, "parent-style-name")
        }
        return name
    }

    /** Whether [cur] may be joined onto [prev] (Backspace at its start): not across table cells. */
    fun canJoin(prev: OdtParagraph, cur: OdtParagraph): Boolean = cellOf(prev.el) === cellOf(cur.el)

    private fun cellOf(el: Element): Element? {
        var n = el.parentNode
        while (n is Element) {
            if (n.isA(Ns.TABLE, "table-cell")) return n
            n = n.parentNode
        }
        return null
    }

    /** Puts [cur]'s text at the end of [prev] and removes [cur]. Returns where the join is (in prev's text). */
    fun join(prev: OdtParagraph, cur: OdtParagraph, curRuns: List<TextRun> = runs(cur)): Int = batch("Join paragraphs") {
        val prevRuns = runs(prev)
        val at = prevRuns.sumOf { it.text.length }
        writeRuns(prev, prevRuns + curRuns)
        removeParagraph(cur)
        touch()
        refresh()
        at
    }

    /** Deletes a paragraph. The last one of the document or of a table cell is emptied instead. */
    fun delete(p: OdtParagraph) = batch("Delete paragraph") {
        removeParagraph(p)
        touch()
        refresh()
    }

    private fun removeParagraph(p: OdtParagraph) {
        val cell = cellOf(p.el)
        val siblingsInCell = cell?.let { c -> paragraphs.count { cellOf(it.el) === c } } ?: 0
        if (paragraphs.size <= 1 || (cell != null && siblingsInCell <= 1)) {
            writeRuns(p, emptyList())
            return
        }
        var node: Node = p.el
        var parent = node.parentNode
        parent.removeChild(node)
        // empty list items and lists go too
        while (parent is Element && (parent.isA(Ns.TEXT, "list-item") || parent.isA(Ns.TEXT, "list-header") || parent.isA(Ns.TEXT, "list")) && Xml.children(parent).isEmpty()) {
            node = parent
            parent = node.parentNode
            parent.removeChild(node)
        }
    }

    /** Normal, Title or Heading 1–3. Returns the paragraph (a heading is a different element). */
    fun setKind(p: OdtParagraph, kind: ParaKind): OdtParagraph = batch("Paragraph: ${kind.label}") {
        ensureCommonStyle(kind)
        val wantH = kind.level > 0
        val el = if (wantH == p.el.isA(Ns.TEXT, "h")) p.el else {
            val n = Xml.create(content, Ns.TEXT, if (wantH) "h" else "p")
            val a = p.el.attributes
            for (i in 0 until a.length) {
                val at = a.item(i)
                if (at.localName == "outline-level" && at.namespaceURI == Ns.TEXT) continue
                if (at.namespaceURI == null) n.setAttribute(at.nodeName, at.nodeValue) else n.setAttributeNS(at.namespaceURI, at.nodeName, at.nodeValue)
            }
            while (p.el.firstChild != null) n.appendChild(p.el.firstChild)
            p.el.parentNode.replaceChild(n, p.el)
            n
        }
        Xml.setAttr(el, Ns.TEXT, "style-name", kind.styleName)
        if (wantH) Xml.setAttr(el, Ns.TEXT, "outline-level", kind.level.toString())
        stylesChanged()
        touch()
        refresh()
        paragraphOf(el)!!
    }

    private fun ensureCommonStyle(kind: ParaKind) {
        if (findStyle(kind.styleName, "paragraph") != null) return
        if (kind != ParaKind.NORMAL) ensureCommonStyle(ParaKind.NORMAL)
        val styles = commonStyles() ?: Xml.create(stylesXml, Ns.OFFICE, "styles").also {
            stylesXml.documentElement.insertBefore(it, Xml.child(stylesXml.documentElement, Ns.OFFICE, "automatic-styles") ?: Xml.child(stylesXml.documentElement, Ns.OFFICE, "master-styles"))
        }
        val frag = Xml.parse(Templates.paragraphStyleXml(kind).toByteArray(), "style")
        styles.appendChild(stylesXml.importNode(frag.documentElement.firstChild, true))
        stylesTouched = true
        stylesChanged()
    }

    private val paraSignatures = HashMap<String, String>()
    private var paraSignaturesBuilt = false

    /** Left, centre, right or justified. */
    fun setAlign(p: OdtParagraph, align: ParaAlign) = batch("Alignment") {
        val name = p.styleName
        val st: Element = if (name != null && isContentAuto(name, "paragraph")) findStyle(name, "paragraph")!!.cloneNode(true) as Element
        else Xml.create(content, Ns.STYLE, "style").also {
            Xml.setAttr(it, Ns.STYLE, "family", "paragraph")
            if (name != null) Xml.setAttr(it, Ns.STYLE, "parent-style-name", name)
        }
        st.removeAttributeNS(Ns.STYLE, "name")
        var pp = Xml.child(st, Ns.STYLE, "paragraph-properties")
        if (pp == null) {
            pp = Xml.create(content, Ns.STYLE, "paragraph-properties")
            st.insertBefore(pp, Xml.children(st).firstOrNull())
        }
        Xml.setAttr(pp, Ns.FO, "text-align", when (align) {
            ParaAlign.START -> "start"; ParaAlign.CENTER -> "center"; ParaAlign.END -> "end"; ParaAlign.JUSTIFY -> "justify"
        })
        if (align == ParaAlign.START) pp.removeAttributeNS(Ns.STYLE, "justify-single-word")
        val sig = Xml.serialize(content.implementation.createDocument(null, null, null).let { d -> d.appendChild(d.importNode(st, true)); d }).toString(Charsets.UTF_8)
        buildParaSignatures()
        val newName = paraSignatures[sig] ?: freshName("PW").also { n ->
            Xml.setAttr(st, Ns.STYLE, "name", n)
            ensureContentAuto().appendChild(st)
            paraSignatures[sig] = n
        }
        Xml.setAttr(p.el, Ns.TEXT, "style-name", newName)
        stylesChanged()
        touch()
    }

    private fun buildParaSignatures() {
        if (paraSignaturesBuilt) return
        paraSignaturesBuilt = true
        val auto = contentAuto() ?: return
        for (s in Xml.children(auto)) {
            if (!s.isA(Ns.STYLE, "style") || s.getAttributeNS(Ns.STYLE, "family") != "paragraph") continue
            val copy = s.cloneNode(true) as Element
            val name = copy.getAttributeNS(Ns.STYLE, "name")
            copy.removeAttributeNS(Ns.STYLE, "name")
            val sig = Xml.serialize(content.implementation.createDocument(null, null, null).let { d -> d.appendChild(d.importNode(copy, true)); d }).toString(Charsets.UTF_8)
            paraSignatures.putIfAbsent(sig, name)
        }
    }

    // ------------------------------------------------------------------ tables

    /** One position of a table: the element there (a cell or a covered cell) and the cell it belongs to. */
    private class Slot(val el: Element, val origin: Element, val originRow: Int, val originCol: Int)

    /** A table laid out as rows x columns, repeats split so every position has its own element. */
    private inner class Grid(val table: Element, expand: Boolean = true) {
        val rows = ArrayList<Element>()
        val slots = ArrayList<ArrayList<Slot>>()

        init {
            if (expand) expandRepeats()
            collectRows(table)
            // only reading: a repeated row or cell stands for several positions
            if (!expand) {
                val spread = ArrayList<Element>()
                for (r in rows) repeat((r.attr(Ns.TABLE, "number-rows-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 1000)) { spread.add(r) }
                rows.clear(); rows.addAll(spread)
            }
            val owner = HashMap<Long, Slot>() // positions covered by a span -> the span's cell
            for ((i, row) in rows.withIndex()) {
                val line = ArrayList<Slot>()
                var col = 0
                for (c in Xml.children(row).flatMap { e -> List(if (expand) 1 else (e.attr(Ns.TABLE, "number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 1000)) { e } }) {
                    if (c.isA(Ns.TABLE, "table-cell")) {
                        val slot = Slot(c, c, i, col)
                        val rs = span(c, "number-rows-spanned"); val cs = span(c, "number-columns-spanned")
                        for (r in i until i + rs) for (k in col until col + cs) if (r != i || k != col) owner[key(r, k)] = slot
                        line.add(slot)
                        col++
                    } else if (c.isA(Ns.TABLE, "covered-table-cell")) {
                        val o = owner[key(i, col)]
                        line.add(if (o != null) Slot(c, o.origin, o.originRow, o.originCol) else Slot(c, c, i, col))
                        col++
                    }
                }
                slots.add(line)
            }
        }

        private fun key(r: Int, c: Int) = r.toLong() shl 32 or c.toLong()

        private fun collectRows(e: Element) {
            for (c in Xml.children(e)) when {
                c.isA(Ns.TABLE, "table-row") -> rows.add(c)
                c.isA(Ns.TABLE, "table-header-rows") || c.isA(Ns.TABLE, "table-rows") || c.isA(Ns.TABLE, "table-row-group") -> collectRows(c)
            }
        }

        private fun expandRepeats() {
            fun split(el: Element, attr: String) {
                val n = el.attr(Ns.TABLE, attr)?.toIntOrNull() ?: return
                if (n > 1000) throw IllegalArgumentException("This table is too big to change on a phone")
                el.removeAttributeNS(Ns.TABLE, attr)
                repeat(n - 1) { el.parentNode.insertBefore(el.cloneNode(true), el.nextSibling) }
            }
            for (r in Xml.descendants(table, Ns.TABLE, "table-row").filter { tableOf(it) === table }) split(r, "number-rows-repeated")
            for (name in listOf("table-cell", "covered-table-cell", "table-column"))
                for (c in Xml.descendants(table, Ns.TABLE, name).filter { tableOf(it) === table }) split(c, "number-columns-repeated")
        }

        fun columns(): List<Element> = Xml.descendants(table, Ns.TABLE, "table-column").filter { tableOf(it) === table }

        val width get() = slots.maxOfOrNull { it.size } ?: 0
    }

    private fun span(el: Element, attr: String) = (el.attr(Ns.TABLE, attr)?.toIntOrNull() ?: 1).coerceAtLeast(1)

    private fun setSpan(el: Element, attr: String, n: Int) {
        if (n <= 1) el.removeAttributeNS(Ns.TABLE, attr) else Xml.setAttr(el, Ns.TABLE, attr, n.toString())
    }

    private fun tableOf(el: Element): Element? {
        var n = el.parentNode
        while (n is Element) { if (n.isA(Ns.TABLE, "table")) return n; n = n.parentNode }
        return null
    }

    /** Row and column (0-based) of the cell holding [p], or null outside tables. */
    fun tablePosition(p: OdtParagraph): Pair<Int, Int>? {
        val cell = cellOf(p.el) ?: return null
        val g = Grid(tableOf(cell) ?: return null, expand = false)
        for ((i, line) in g.slots.withIndex()) for ((j, s) in line.withIndex()) if (s.el === cell) return i to j
        return null
    }

    /** Rows, columns, relative column widths and cells of [table], for drawing it as a grid. */
    fun tableShape(table: Element): TableShape {
        val g = Grid(table, expand = false)
        val cells = ArrayList<TableCellBox>()
        for ((i, line) in g.slots.withIndex()) for ((j, s) in line.withIndex()) {
            if (!s.el.isA(Ns.TABLE, "table-cell") || s.originRow != i || s.originCol != j) continue
            val bg = s.el.attr(Ns.TABLE, "style-name")?.let { findStyle(it, "table-cell") }
                ?.let { Xml.child(it, Ns.STYLE, "table-cell-properties") }?.attr(Ns.FO, "background-color")?.let { StyleBook.parseColor(it) }
            cells.add(TableCellBox(i, j, span(s.el, "number-rows-spanned"), span(s.el, "number-columns-spanned"), bg))
        }
        val widths = ArrayList<Float>()
        for (col in g.columns()) {
            val props = col.attr(Ns.TABLE, "style-name")?.let { findStyle(it, "table-column") }?.let { Xml.child(it, Ns.STYLE, "table-column-properties") }
            val w = props?.attr(Ns.STYLE, "rel-column-width")?.trimEnd('*')?.toFloatOrNull()
                ?: props?.attr(Ns.STYLE, "column-width")?.let { StyleBook.lengthCm(it)?.toFloat()?.times(1000) }
                ?: 0f
            repeat((col.attr(Ns.TABLE, "number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 1000)) { widths.add(w) }
        }
        val n = g.width
        val known = widths.take(n).filter { it > 0f }
        val avg = if (known.isEmpty()) 1f else known.average().toFloat()
        val out = (0 until n).map { widths.getOrNull(it)?.takeIf { w -> w > 0f } ?: avg }
        return TableShape(g.rows.size, n, out, cells)
    }

    /** "row 2 of 3, column 1 of 2" for the Insert menu, or null outside tables. */
    fun tableInfo(p: OdtParagraph): String? {
        val cell = cellOf(p.el) ?: return null
        val g = Grid(tableOf(cell) ?: return null, expand = false)
        val (r, c) = tablePosition(p) ?: return null
        return "row ${r + 1} of ${g.rows.size}, column ${c + 1} of ${g.width}"
    }

    /** An empty cell looking like [template]: same cell style, a paragraph in its first paragraph's style. */
    private fun freshCell(template: Element?): Element {
        val cell = Xml.create(content, Ns.TABLE, "table-cell")
        template?.attr(Ns.TABLE, "style-name")?.let { Xml.setAttr(cell, Ns.TABLE, "style-name", it) }
        template?.attr(Ns.OFFICE, "value-type")?.let { if (it == "string") Xml.setAttr(cell, Ns.OFFICE, "value-type", it) }
        val para = Xml.create(content, Ns.TEXT, "p")
        val firstP = template?.let { t -> Xml.children(t).firstOrNull { it.isA(Ns.TEXT, "p") || it.isA(Ns.TEXT, "h") } }
        firstP?.attr(Ns.TEXT, "style-name")?.let { Xml.setAttr(para, Ns.TEXT, "style-name", it) }
        cell.appendChild(para)
        return cell
    }

    private fun covered() = Xml.create(content, Ns.TABLE, "covered-table-cell")

    private fun firstParagraph(cell: Element): Element? = Xml.descendants(cell, Ns.TEXT, "p").firstOrNull() ?: Xml.descendants(cell, Ns.TEXT, "h").firstOrNull()

    /**
     * A new empty table of [rows] x [cols] after [p]. When [p] is in a list or a table, the new
     * table goes after that list or table, not inside it. Every cell gets a thin black border.
     * An empty paragraph follows the table when nothing would, so there is a place to type after
     * it. Returns the first cell's paragraph.
     */
    fun insertTable(p: OdtParagraph, rows: Int, cols: Int): OdtParagraph = batch("Insert table") {
        require(rows in 1..200 && cols in 1..30) { "Choose 1–200 rows and 1–30 columns" }
        // climb out of lists and tables to the paragraph's place in the body (or a section)
        var anchor: Element = p.el
        while (true) {
            val parent = anchor.parentNode as? Element ?: break
            if (parent.isA(Ns.OFFICE, "text") || (parent.namespaceURI == Ns.TEXT && parent.localName in containers)) break
            anchor = parent
        }
        val used = Xml.descendants(content, Ns.TABLE, "table").map { it.getAttributeNS(Ns.TABLE, "name") }.toSet()
        var n = 1
        while ("Table$n" in used) n++
        val name = "Table$n"
        val styleBase = freshName("TblW")
        val auto = ensureContentAuto()
        fun style(styleName: String, family: String, propsLocal: String, vararg props: Pair<Pair<String, String>, String>) {
            val st = Xml.create(content, Ns.STYLE, "style")
            Xml.setAttr(st, Ns.STYLE, "name", styleName)
            Xml.setAttr(st, Ns.STYLE, "family", family)
            val pr = Xml.create(content, Ns.STYLE, propsLocal)
            for ((k, v) in props) Xml.setAttr(pr, k.first, k.second, v)
            st.appendChild(pr)
            auto.appendChild(st)
        }
        style(styleBase, "table", "table-properties", (Ns.STYLE to "width") to "17cm", (Ns.TABLE to "align") to "margins")
        style("$styleBase.A", "table-column", "table-column-properties", (Ns.STYLE to "rel-column-width") to "1000*")
        style("$styleBase.A1", "table-cell", "table-cell-properties", (Ns.FO to "padding") to "0.097cm", (Ns.FO to "border") to "0.5pt solid #000000")
        stylesChanged()
        val cellPara = listOf("Table_20_Contents").firstOrNull { findStyle(it, "paragraph") != null }

        val table = Xml.create(content, Ns.TABLE, "table")
        Xml.setAttr(table, Ns.TABLE, "name", name)
        Xml.setAttr(table, Ns.TABLE, "style-name", styleBase)
        val col = Xml.create(content, Ns.TABLE, "table-column")
        Xml.setAttr(col, Ns.TABLE, "style-name", "$styleBase.A")
        if (cols > 1) Xml.setAttr(col, Ns.TABLE, "number-columns-repeated", cols.toString())
        table.appendChild(col)
        var first: Element? = null
        repeat(rows) {
            val row = Xml.create(content, Ns.TABLE, "table-row")
            repeat(cols) {
                val cell = Xml.create(content, Ns.TABLE, "table-cell")
                Xml.setAttr(cell, Ns.TABLE, "style-name", "$styleBase.A1")
                Xml.setAttr(cell, Ns.OFFICE, "value-type", "string")
                val para = Xml.create(content, Ns.TEXT, "p")
                cellPara?.let { Xml.setAttr(para, Ns.TEXT, "style-name", it) }
                cell.appendChild(para)
                row.appendChild(cell)
                if (first == null) first = para
            }
            table.appendChild(row)
        }
        val parent = anchor.parentNode
        parent.insertBefore(table, anchor.nextSibling)
        val after = table.nextSibling.let { n2 -> var x = n2; while (x != null && x !is Element) x = x.nextSibling; x as Element? }
        if (after == null || !(after.isA(Ns.TEXT, "p") || after.isA(Ns.TEXT, "h"))) {
            val para = Xml.create(content, Ns.TEXT, "p")
            (if (p.headingLevel == 0 && p.cells.isEmpty() && p.listMark == null) nextStyleFor(p) else listOf("Text_20_body", "Standard").firstOrNull { findStyle(it, "paragraph") != null })
                ?.let { Xml.setAttr(para, Ns.TEXT, "style-name", it) }
            parent.insertBefore(para, table.nextSibling)
        }
        touch(); refresh()
        paragraphOf(first!!)!!
    }

    /**
     * A new row above or below the row of [p]. Cells merged across the new row's place grow by
     * one row. Returns the new row's paragraph in [p]'s column, to put the cursor in.
     */
    fun insertTableRow(p: OdtParagraph, below: Boolean): OdtParagraph? = batch(if (below) "Insert row below" else "Insert row above") {
        val cell = cellOf(p.el) ?: return@batch null
        val g = Grid(tableOf(cell)!!)
        val (r, c) = positionIn(g, cell)
        val b = if (below) r + 1 else r            // the new row goes before grid row b
        val refRow = g.rows[r]
        val newRow = refRow.cloneNode(false) as Element
        newRow.removeAttributeNS(Ns.TABLE, "number-rows-repeated")
        val grown = HashSet<Element>()
        var target: Element? = null
        for (j in 0 until g.width) {
            val above = if (b > 0) g.slots[b - 1].getOrNull(j) else null
            val crossing = above != null && above.originRow + span(above.origin, "number-rows-spanned") - 1 >= b
            if (crossing) {
                if (grown.add(above!!.origin)) setSpan(above.origin, "number-rows-spanned", span(above.origin, "number-rows-spanned") + 1)
                newRow.appendChild(covered())
            } else {
                val tpl = g.slots[r].getOrNull(j)?.origin
                val fresh = freshCell(tpl)
                newRow.appendChild(fresh)
                if (j == c) target = fresh
            }
        }
        if (below) refRow.parentNode.insertBefore(newRow, refRow.nextSibling) else refRow.parentNode.insertBefore(newRow, refRow)
        touch(); refresh()
        (target ?: Xml.children(newRow).firstOrNull { it.isA(Ns.TABLE, "table-cell") })?.let { firstParagraph(it) }?.let { paragraphOf(it) }
    }

    /**
     * A new column left or right of [p]'s column. Cells merged across the new column's place grow
     * by one column. Returns the new column's paragraph in [p]'s row.
     */
    fun insertTableColumn(p: OdtParagraph, right: Boolean): OdtParagraph? = batch(if (right) "Insert column right" else "Insert column left") {
        val cell = cellOf(p.el) ?: return@batch null
        val g = Grid(tableOf(cell)!!)
        val (r, c) = positionIn(g, cell)
        val x = if (right) c + 1 else c            // the new column goes before grid column x
        val grown = HashSet<Element>()
        var target: Element? = null
        for ((i, line) in g.slots.withIndex()) {
            val row = g.rows[i]
            val left = if (x > 0) line.getOrNull(x - 1) else null
            val crossing = left != null && left.originCol + span(left.origin, "number-columns-spanned") - 1 >= x
            val newEl = if (crossing) {
                if (grown.add(left!!.origin)) setSpan(left.origin, "number-columns-spanned", span(left.origin, "number-columns-spanned") + 1)
                covered()
            } else freshCell((line.getOrNull(if (right) x - 1 else x) ?: line.lastOrNull())?.origin).also { if (i == r) target = it }
            row.insertBefore(newEl, line.getOrNull(x)?.el)
        }
        // the column's width and look, copied from its neighbour
        val cols = g.columns()
        cols.getOrNull(c)?.let { ref ->
            val copy = ref.cloneNode(false) as Element
            ref.parentNode.insertBefore(copy, if (right) ref.nextSibling else ref)
        }
        touch(); refresh()
        target?.let { firstParagraph(it) }?.let { paragraphOf(it) }
    }

    /** Deletes the row of [p]. Merged cells reaching into it get one row shorter. False for the last row. */
    fun deleteTableRow(p: OdtParagraph): Boolean {
        val cell = cellOf(p.el) ?: return false
        if (Grid(tableOf(cell)!!, expand = false).rows.size <= 1) return false
        batch("Delete row") {
            val g = Grid(tableOf(cell)!!)
            val (r, _) = positionIn(g, cell)
            val shrunk = HashSet<Element>()
            for ((j, s) in g.slots[r].withIndex()) {
                val rs = span(s.origin, "number-rows-spanned")
                if (rs <= 1 || !shrunk.add(s.origin)) continue
                setSpan(s.origin, "number-rows-spanned", rs - 1)
                if (s.originRow == r && s.originCol == j) {
                    // the merged cell starts here: it moves down into the next row
                    val below = g.slots.getOrNull(r + 1)?.getOrNull(j)
                    if (below != null) below.el.parentNode.replaceChild(s.origin, below.el)
                }
            }
            g.rows[r].parentNode.removeChild(g.rows[r])
            touch(); refresh()
        }
        return true
    }

    /** Deletes the column of [p]. Merged cells reaching into it get one column narrower. False for the last column. */
    fun deleteTableColumn(p: OdtParagraph): Boolean {
        val cell = cellOf(p.el) ?: return false
        if (Grid(tableOf(cell)!!, expand = false).width <= 1) return false
        batch("Delete column") {
            val g = Grid(tableOf(cell)!!)
            val (_, c) = positionIn(g, cell)
            val shrunk = HashSet<Element>()
            for (line in g.slots) {
                val s = line.getOrNull(c) ?: continue
                val cs = span(s.origin, "number-columns-spanned")
                if (cs <= 1) { s.el.parentNode.removeChild(s.el); continue }
                // a merged cell: drop its last covered position in this row, it gets narrower
                line.getOrNull(s.originCol + cs - 1)?.let { it.el.parentNode.removeChild(it.el) }
                if (shrunk.add(s.origin)) setSpan(s.origin, "number-columns-spanned", cs - 1)
            }
            g.columns().getOrNull(c)?.let { it.parentNode.removeChild(it) }
            touch(); refresh()
        }
        return true
    }

    private fun positionIn(g: Grid, cell: Element): Pair<Int, Int> {
        for ((i, line) in g.slots.withIndex()) for ((j, s) in line.withIndex()) if (s.el === cell) return i to j
        throw IllegalStateException("cell not found in its table")
    }

    init {
        textBody
        refresh()
    }

    // ------------------------------------------------------------------ saving

    /** The package as .odt bytes. Clears [modified]. */
    fun save(): ByteArray {
        val bytes = OdfPackage.write(entries, MIME_ODT) { name ->
            when (name) {
                "content.xml" -> Xml.serialize(content)
                "styles.xml" -> if (stylesTouched) Xml.serialize(stylesXml) else null
                else -> null
            }
        }
        modified = false
        return bytes
    }

    companion object {
        const val MIME_ODT = OdfPackage.MIME_ODT
        const val MAX_UNDO = 30
        const val DEFAULT_PT = 12f
        private const val FONT_SIZE = "${Ns.FO}|font-size"
        private const val FO_W = "${Ns.FO}|font-weight"
        /** Text properties the Font menu sets; any others in a span are worth keeping. */
        private val MODELED = setOf(
            "font-weight", "font-weight-asian", "font-weight-complex", "font-style", "font-style-asian", "font-style-complex",
            "text-underline-style", "text-underline-width", "text-underline-color", "text-line-through-style", "color",
            "use-window-font-color", "background-color", "font-size", "font-size-asian", "font-size-complex", "font-name",
            "font-family", "font-family-generic", "font-pitch",
        ).flatMap { listOf("${Ns.FO}|$it", "${Ns.STYLE}|$it") }.toSet()
        const val DRAW = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
        const val XLINK = "http://www.w3.org/1999/xlink"

        fun load(bytes: ByteArray): OdtDocument {
            val entries = OdfPackage.read(bytes)
            val mime = OdfPackage.mimeOf(entries)
            if (mime != null && !mime.startsWith(MIME_ODT)) throw OdsFormatException("Not a text document ($mime)")
            val content = Xml.parse(entries["content.xml"] ?: throw OdsFormatException("No content.xml: not an OpenDocument file"), "content.xml")
            val styles = entries["styles.xml"]?.let { Xml.parse(it, "styles.xml") }
            val doc = if (styles != null) OdtDocument(entries, content, styles) else {
                // a package without styles.xml gets a plain one, so new styles have a home
                entries["styles.xml"] = Templates.textStyles(NewDocDefaults(fontSizePt = DEFAULT_PT)).toByteArray(Charsets.UTF_8)
                OdtDocument(entries, content, Xml.parse(entries["styles.xml"]!!, "styles.xml")).also { it.stylesTouched = true }
            }
            return doc
        }

        /** A blank text document with one empty paragraph, in the Settings font. */
        fun newText(d: NewDocDefaults = NewDocDefaults(fontSizePt = DEFAULT_PT)): OdtDocument {
            val e = LinkedHashMap<String, ByteArray>()
            e["mimetype"] = MIME_ODT.toByteArray(Charsets.US_ASCII)
            e["content.xml"] = Templates.textContent(d).toByteArray(Charsets.UTF_8)
            e["styles.xml"] = Templates.textStyles(d).toByteArray(Charsets.UTF_8)
            e["meta.xml"] = Templates.meta().toByteArray(Charsets.UTF_8)
            e["META-INF/manifest.xml"] = Templates.manifest(MIME_ODT).toByteArray(Charsets.UTF_8)
            return OdtDocument(e, Xml.parse(e["content.xml"]!!, "content.xml"), Xml.parse(e["styles.xml"]!!, "styles.xml"))
        }
    }
}
