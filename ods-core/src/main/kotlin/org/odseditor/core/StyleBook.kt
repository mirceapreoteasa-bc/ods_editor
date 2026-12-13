package org.odseditor.core

import org.odseditor.core.Xml.attr
import org.odseditor.core.Xml.isA
import org.w3c.dom.Element
import org.w3c.dom.Node

enum class Align { START, CENTER, END }

/** Everything the grid needs to draw a cell. Null means "not set": the grid uses its default. */
data class CellLook(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val color: Int? = null,          // 0xRRGGBB
    val background: Int? = null,     // 0xRRGGBB, null = none
    val fontSizePt: Float? = null,
    val fontName: String? = null,
    val borderTop: Boolean = false,
    val borderBottom: Boolean = false,
    val borderLeft: Boolean = false,
    val borderRight: Boolean = false,
    val align: Align? = null,
    val wrap: Boolean = false,
)

/** A change made by the toolbar's Bold, Italic, Color, Font and Size buttons. */
sealed class StyleChange {
    data class Bold(val on: Boolean) : StyleChange()
    data class Italic(val on: Boolean) : StyleChange()
    data class TextColor(val rgb: Int?) : StyleChange()
    data class Background(val rgb: Int?) : StyleChange()
    data class FontSize(val pt: Float) : StyleChange()
    data class FontName(val name: String) : StyleChange()
    data class Borders(val on: Boolean, val rgb: Int = 0x000000) : StyleChange()
    /** Long text goes on several lines inside the cell. */
    data class Wrap(val on: Boolean) : StyleChange()
}

/**
 * Cell styles: automatic ones in content.xml, named ones in styles.xml, and the default
 * cell style. Reads them for drawing and creates new automatic styles for changes.
 */
class StyleBook internal constructor(private val doc: OdsDocument) {

    private val propCache = HashMap<String, Map<String, String>>()
    private val lookCache = HashMap<String, CellLook>()
    private val signatureToName = HashMap<String, String>()
    private var signaturesBuilt = false
    private var nameCounter = 0

    internal fun invalidate() { propCache.clear(); lookCache.clear() }

    /** After Undo replaced content.xml. */
    internal fun reset() { invalidate(); signatureToName.clear(); signaturesBuilt = false }

    private fun automaticStyles(): Element? = Xml.child(doc.content.documentElement, Ns.OFFICE, "automatic-styles")

    private fun styleElements(container: Element?, family: String): List<Element> =
        container?.let { Xml.children(it).filter { e -> e.isA(Ns.STYLE, "style") && e.getAttributeNS(Ns.STYLE, "family") == family } } ?: emptyList()

    private fun commonStyles(): Element? = doc.stylesXml?.documentElement?.let { Xml.child(it, Ns.OFFICE, "styles") }

    private fun findStyle(name: String, family: String): Element? {
        styleElements(automaticStyles(), family).firstOrNull { it.getAttributeNS(Ns.STYLE, "name") == name }?.let { return it }
        styleElements(commonStyles(), family).firstOrNull { it.getAttributeNS(Ns.STYLE, "name") == name }?.let { return it }
        // styles.xml may also keep automatic styles
        val stAuto = doc.stylesXml?.documentElement?.let { Xml.child(it, Ns.OFFICE, "automatic-styles") }
        return styleElements(stAuto, family).firstOrNull { it.getAttributeNS(Ns.STYLE, "name") == name }
    }

    private fun defaultCellStyle(): Element? =
        commonStyles()?.let { Xml.children(it).firstOrNull { e -> e.isA(Ns.STYLE, "default-style") && e.getAttributeNS(Ns.STYLE, "family") == "table-cell" } }

    private fun ownProps(el: Element): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        el.attr(Ns.STYLE, "data-style-name")?.let { m["data-style"] = it }
        for (child in Xml.children(el)) {
            val prefix = when {
                child.isA(Ns.STYLE, "text-properties") -> "t."
                child.isA(Ns.STYLE, "table-cell-properties") -> "c."
                child.isA(Ns.STYLE, "paragraph-properties") -> "p."
                else -> continue
            }
            val attrs = child.attributes
            for (i in 0 until attrs.length) {
                val a = attrs.item(i)
                m[prefix + (a.localName ?: a.nodeName)] = a.nodeValue
            }
        }
        return m
    }

    /** All properties of a cell style, its parents' filled in underneath. */
    private fun props(name: String?): Map<String, String> {
        val key = name ?: ""
        propCache[key]?.let { return it }
        val chain = ArrayList<Element>()
        var n = name
        var guard = 0
        while (n != null && guard++ < 20) {
            val el = findStyle(n, "table-cell") ?: break
            chain.add(el)
            n = el.attr(Ns.STYLE, "parent-style-name")
        }
        val m = HashMap<String, String>()
        defaultCellStyle()?.let { m.putAll(ownProps(it)) }
        for (el in chain.asReversed()) m.putAll(ownProps(el))
        propCache[key] = m
        return m
    }

    fun look(styleName: String?): CellLook {
        val key = styleName ?: ""
        lookCache[key]?.let { return it }
        val p = props(styleName)
        fun border(side: String): Boolean {
            val v = p["c.border-$side"] ?: p["c.border"] ?: return false
            return v != "none" && !v.startsWith("0pt") && !v.startsWith("0cm") && v.isNotBlank()
        }
        val weight = p["t.font-weight"]
        val look = CellLook(
            bold = weight == "bold" || (weight?.toIntOrNull() ?: 400) >= 600,
            italic = p["t.font-style"].let { it == "italic" || it == "oblique" },
            underline = p["t.text-underline-style"].let { it != null && it != "none" },
            color = parseColor(p["t.color"]),
            background = parseColor(p["c.background-color"]),
            fontSizePt = p["t.font-size"]?.let { lengthPt(it) },
            fontName = p["t.font-name"]?.let { fontFamily(it) } ?: p["t.font-family"]?.trim('\'', '"'),
            borderTop = border("top"), borderBottom = border("bottom"),
            borderLeft = border("left"), borderRight = border("right"),
            align = when (p["p.text-align"]) {
                "center" -> Align.CENTER
                "end", "right" -> Align.END
                "start", "left", "justify" -> Align.START
                else -> null
            },
            wrap = p["c.wrap-option"] == "wrap",
        )
        lookCache[key] = look
        return look
    }

    private fun fontFamily(faceName: String): String {
        for (d in listOfNotNull(doc.content, doc.stylesXml)) {
            for (ff in Xml.descendants(d, Ns.STYLE, "font-face")) {
                if (ff.getAttributeNS(Ns.STYLE, "name") == faceName) {
                    return ff.attr(Ns.SVG, "font-family")?.trim('\'', '"') ?: faceName
                }
            }
        }
        return faceName
    }

    // ------------------------------------------------------------------ number formats

    /** Shown text for a value, using the cell style's number format where we understand it. */
    fun formatValue(v: Value, styleName: String?): String {
        if (v !is Value.Num) return NumberText.show(v)
        val ds = props(styleName)["data-style"] ?: return NumberText.show(v)
        val fmt = findDataStyle(ds) ?: return NumberText.show(v)
        return when {
            fmt.isA(Ns.NUMBER, "number-style") || fmt.isA(Ns.NUMBER, "percentage-style") || fmt.isA(Ns.NUMBER, "currency-style") -> {
                val num = Xml.child(fmt, Ns.NUMBER, "number") ?: return NumberText.show(v)
                val decimals = num.attr(Ns.NUMBER, "decimal-places")?.toIntOrNull() ?: return NumberText.show(v)
                val grouping = num.attr(Ns.NUMBER, "grouping") == "true"
                val pct = fmt.isA(Ns.NUMBER, "percentage-style")
                val body = NumberText.fixed(if (pct) v.v * 100 else v.v, decimals, grouping)
                val sb = StringBuilder()
                var placed = false
                for (c in Xml.children(fmt)) {
                    when {
                        c.isA(Ns.NUMBER, "number") -> { sb.append(body); placed = true }
                        c.isA(Ns.NUMBER, "text") || c.isA(Ns.NUMBER, "currency-symbol") -> sb.append(c.textContent)
                    }
                }
                if (!placed) sb.append(body)
                sb.toString()
            }
            else -> NumberText.show(v)
        }
    }

    /** Decimals and thousands grouping of the cell style's number format, or null (none / not a plain number format). */
    fun numberFormat(styleName: String?): Pair<Int, Boolean>? {
        val ds = props(styleName)["data-style"] ?: return null
        val fmt = findDataStyle(ds) ?: return null
        if (!(fmt.isA(Ns.NUMBER, "number-style") || fmt.isA(Ns.NUMBER, "percentage-style") || fmt.isA(Ns.NUMBER, "currency-style"))) return null
        val num = Xml.child(fmt, Ns.NUMBER, "number") ?: return null
        val decimals = num.attr(Ns.NUMBER, "decimal-places")?.toIntOrNull() ?: return null
        return decimals to (num.attr(Ns.NUMBER, "grouping") == "true")
    }

    private fun findDataStyle(name: String): Element? {
        val kinds = setOf("number-style", "percentage-style", "currency-style", "date-style", "time-style", "boolean-style", "text-style")
        for (d in listOfNotNull(doc.content, doc.stylesXml)) {
            for (container in Xml.children(d.documentElement)) {
                if (!(container.isA(Ns.OFFICE, "automatic-styles") || container.isA(Ns.OFFICE, "styles"))) continue
                for (e in Xml.children(container)) {
                    if (e.namespaceURI == Ns.NUMBER && e.localName in kinds && e.getAttributeNS(Ns.STYLE, "name") == name) return e
                }
            }
        }
        return null
    }

    // ------------------------------------------------------------------ sizes

    /** Column width in cm, or null for the default. */
    fun columnWidthCm(styleName: String?): Double? =
        styleName?.let { findStyle(it, "table-column") }
            ?.let { Xml.child(it, Ns.STYLE, "table-column-properties") }
            ?.attr(Ns.STYLE, "column-width")?.let { lengthCm(it) }

    fun rowHeightCm(styleName: String?): Double? {
        val props = styleName?.let { findStyle(it, "table-row") }?.let { Xml.child(it, Ns.STYLE, "table-row-properties") } ?: return null
        return (props.attr(Ns.STYLE, "row-height") ?: props.attr(Ns.STYLE, "min-row-height"))?.let { lengthCm(it) }
    }

    /** An automatic column style [cm] wide (an existing one when there is one). */
    internal fun columnStyle(cm: Double): String =
        sizeStyle("table-column", "table-column-properties", "coW", listOf(Ns.STYLE to "column-width" to cm(cm)))

    /** An automatic row style [cm] high, not resized by LibreOffice. */
    internal fun rowStyle(cm: Double): String =
        sizeStyle("table-row", "table-row-properties", "roW",
            listOf(Ns.STYLE to "row-height" to cm(cm), Ns.STYLE to "use-optimal-row-height" to "false"))

    private fun cm(v: Double) = "%.3fcm".format(java.util.Locale.ROOT, v)

    private fun sizeStyle(family: String, propsLocal: String, prefix: String, props: List<Pair<Pair<String, String>, String>>): String {
        for (s in styleElements(automaticStyles(), family)) {
            val p = Xml.child(s, Ns.STYLE, propsLocal) ?: continue
            if (p.attributes.length == props.size && props.all { (k, v) -> p.getAttributeNS(k.first, k.second) == v }) return s.getAttributeNS(Ns.STYLE, "name")
        }
        val used = HashSet<String>()
        for (d in listOfNotNull(doc.content, doc.stylesXml)) for (s in Xml.descendants(d, Ns.STYLE, "style")) used.add(s.getAttributeNS(Ns.STYLE, "name"))
        var i = 1
        while ("$prefix$i" in used) i++
        val st = Xml.create(doc.content, Ns.STYLE, "style")
        Xml.setAttr(st, Ns.STYLE, "name", "$prefix$i")
        Xml.setAttr(st, Ns.STYLE, "family", family)
        val p = Xml.create(doc.content, Ns.STYLE, propsLocal)
        for ((k, v) in props) Xml.setAttr(p, k.first, k.second, v)
        st.appendChild(p)
        val auto = automaticStyles() ?: Xml.create(doc.content, Ns.OFFICE, "automatic-styles").also {
            doc.content.documentElement.insertBefore(it, Xml.child(doc.content.documentElement, Ns.OFFICE, "body"))
        }
        // column and row styles first, like LibreOffice writes them
        auto.insertBefore(st, Xml.children(auto).firstOrNull { it.getAttributeNS(Ns.STYLE, "family") == "table-cell" })
        invalidate()
        return "$prefix$i"
    }

    // ------------------------------------------------------------------ changes

    /**
     * The name of a cell style that looks like [base] with [change] applied: an existing
     * automatic style when one matches, else a new one in content.xml.
     */
    fun derive(base: String?, change: StyleChange): String {
        val baseAuto = base?.let { b -> styleElements(automaticStyles(), "table-cell").firstOrNull { it.getAttributeNS(Ns.STYLE, "name") == b } }
        val el: Element = if (baseAuto != null) baseAuto.cloneNode(true) as Element else {
            Xml.create(doc.content, Ns.STYLE, "style").also {
                Xml.setAttr(it, Ns.STYLE, "family", "table-cell")
                val parent = base ?: if (findStyle("Default", "table-cell") != null) "Default" else null
                if (parent != null) Xml.setAttr(it, Ns.STYLE, "parent-style-name", parent)
            }
        }
        apply(el, change)
        el.removeAttributeNS(Ns.STYLE, "name")
        val sig = signature(el)
        buildSignatures()
        signatureToName[sig]?.let { return it }
        val name = freshName()
        Xml.setAttr(el, Ns.STYLE, "name", name)
        val auto = automaticStyles() ?: Xml.create(doc.content, Ns.OFFICE, "automatic-styles").also {
            val body = Xml.child(doc.content.documentElement, Ns.OFFICE, "body")
            doc.content.documentElement.insertBefore(it, body)
        }
        auto.appendChild(el)
        signatureToName[sig] = name
        invalidate()
        return name
    }

    private fun buildSignatures() {
        if (signaturesBuilt) return
        signaturesBuilt = true
        for (s in styleElements(automaticStyles(), "table-cell")) {
            val copy = s.cloneNode(true) as Element
            val name = copy.getAttributeNS(Ns.STYLE, "name")
            copy.removeAttributeNS(Ns.STYLE, "name")
            signatureToName.putIfAbsent(signature(copy), name)
        }
    }

    private fun freshName(): String {
        val used = HashSet<String>()
        for (d in listOfNotNull(doc.content, doc.stylesXml)) for (s in Xml.descendants(d, Ns.STYLE, "style")) used.add(s.getAttributeNS(Ns.STYLE, "name"))
        while (true) {
            val n = "ceW${++nameCounter}"
            if (n !in used) return n
        }
    }

    private fun signature(el: Node): String {
        val sb = StringBuilder()
        fun walk(n: Node) {
            if (n is Element) {
                sb.append('<').append(n.namespaceURI).append('|').append(n.localName)
                val attrs = n.attributes
                (0 until attrs.length).map { attrs.item(it) }.map { "${it.namespaceURI}|${it.localName ?: it.nodeName}=${it.nodeValue}" }.sorted().forEach { sb.append(' ').append(it) }
                sb.append('>')
                var c = n.firstChild
                while (c != null) { walk(c); c = c.nextSibling }
                sb.append("</>")
            } else if (n.nodeType == Node.TEXT_NODE) sb.append(n.nodeValue)
        }
        walk(el)
        return sb.toString()
    }

    /** style:style children must stay in this order. */
    private val childOrder = listOf("table-cell-properties", "paragraph-properties", "text-properties")

    private fun propsElement(style: Element, local: String): Element {
        Xml.child(style, Ns.STYLE, local)?.let { return it }
        val el = Xml.create(doc.content, Ns.STYLE, local)
        val myRank = childOrder.indexOf(local)
        var before: Node? = null
        for (c in Xml.children(style)) {
            val rank = if (c.namespaceURI == Ns.STYLE) childOrder.indexOf(c.localName) else -1
            if (rank > myRank || (rank == -1 && c.isA(Ns.STYLE, "map"))) { before = c; break }
        }
        style.insertBefore(el, before)
        return el
    }

    private fun apply(style: Element, change: StyleChange) {
        fun text(vararg kv: Pair<Pair<String, String>, String>) {
            val t = propsElement(style, "text-properties")
            for ((k, v) in kv) Xml.setAttr(t, k.first, k.second, v)
        }
        when (change) {
            is StyleChange.Bold -> {
                val w = if (change.on) "bold" else "normal"
                text((Ns.FO to "font-weight") to w, (Ns.STYLE to "font-weight-asian") to w, (Ns.STYLE to "font-weight-complex") to w)
            }
            is StyleChange.Italic -> {
                val s = if (change.on) "italic" else "normal"
                text((Ns.FO to "font-style") to s, (Ns.STYLE to "font-style-asian") to s, (Ns.STYLE to "font-style-complex") to s)
            }
            is StyleChange.TextColor -> text((Ns.FO to "color") to (change.rgb?.let { hex(it) } ?: "#000000"))
            is StyleChange.FontSize -> {
                val s = ptText(change.pt)
                text((Ns.FO to "font-size") to s, (Ns.STYLE to "font-size-asian") to s, (Ns.STYLE to "font-size-complex") to s)
            }
            is StyleChange.FontName -> {
                doc.ensureFontFace(change.name)
                text((Ns.STYLE to "font-name") to change.name)
            }
            is StyleChange.Background -> {
                val c = propsElement(style, "table-cell-properties")
                Xml.setAttr(c, Ns.FO, "background-color", change.rgb?.let { hex(it) } ?: "transparent")
            }
            is StyleChange.Borders -> {
                val c = propsElement(style, "table-cell-properties")
                for (side in listOf("border-top", "border-bottom", "border-left", "border-right")) c.removeAttributeNS(Ns.FO, side)
                Xml.setAttr(c, Ns.FO, "border", if (change.on) "0.06pt solid ${hex(change.rgb)}" else "none")
            }
            is StyleChange.Wrap -> {
                val c = propsElement(style, "table-cell-properties")
                Xml.setAttr(c, Ns.FO, "wrap-option", if (change.on) "wrap" else "no-wrap")
            }
        }
    }

    companion object {
        fun hex(rgb: Int) = String.format("#%06x", rgb and 0xFFFFFF)

        fun ptText(pt: Float): String = if (pt == Math.rint(pt.toDouble()).toFloat()) "${pt.toInt()}pt" else "${pt}pt"

        fun parseColor(s: String?): Int? {
            if (s == null || !s.startsWith("#") || s.length != 7) return null
            return s.substring(1).toIntOrNull(16)
        }

        /** "10pt", "0.353cm", "4mm", "0.14in" in points. Percentages give null. */
        fun lengthPt(s: String): Float? = lengthCm(s)?.let { (it / 2.54 * 72).toFloat() }

        fun lengthCm(s: String): Double? {
            val m = Regex("^([0-9.]+)\\s*(cm|mm|in|pt|pc|px)$").matchEntire(s.trim()) ?: return null
            val v = m.groupValues[1].toDoubleOrNull() ?: return null
            return when (m.groupValues[2]) {
                "cm" -> v
                "mm" -> v / 10
                "in" -> v * 2.54
                "pt" -> v / 72 * 2.54
                "pc" -> v / 6 * 2.54
                else -> v / 96 * 2.54
            }
        }
    }
}
