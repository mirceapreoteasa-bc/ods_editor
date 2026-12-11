package org.odseditor.core

import org.odseditor.core.Xml.attr
import org.odseditor.core.Xml.isA
import org.odseditor.core.formula.Syntax
import org.w3c.dom.Element
import org.w3c.dom.Node

/** What the grid shows for one cell and what the input bar edits. */
data class CellInfo(
    val display: String,
    /** Text for the input bar: the formula ("=SUM(A1:A3)"), a plain number, or the text. */
    val input: String,
    val value: Value,
    val styleName: String?,
    val formula: String?,
)

/**
 * One table:table. Rows and cells are found through an index of the XML elements with their
 * repeat counts; nothing is expanded until a cell is written, and then only that cell is split
 * out of its repeated run, so the rest of the file stays exactly as it was.
 */
class OdsSheet internal constructor(val doc: OdsDocument, val table: Element) {

    var name: String
        get() = table.getAttributeNS(Ns.TABLE, "name")
        internal set(v) = Xml.setAttr(table, Ns.TABLE, "name", v)

    internal class Span(val start: Int, val count: Int, val el: Element)

    internal class RowSpan(val start: Int, val count: Int, val el: Element) {
        var cellSpans: List<Span>? = null
        var cellTotal = 0
    }

    private var rows: List<RowSpan> = emptyList()
    private var cols: List<Span> = emptyList()
    var rowTotal = 0; private set
    var colTotal = 0; private set

    /** Last row / column holding any content, plus one (0 when the sheet is empty). */
    var usedRows = 0; private set
    var usedCols = 0; private set

    init { reindex() }

    // ------------------------------------------------------------------ index

    internal fun reindex() {
        val rl = ArrayList<RowSpan>()
        val cl = ArrayList<Span>()
        var r = 0
        var c = 0
        fun walk(parent: Element) {
            var n: Node? = parent.firstChild
            while (n != null) {
                if (n is Element && n.namespaceURI == Ns.TABLE) {
                    when (n.localName) {
                        "table-row" -> {
                            val rep = repeat(n, "number-rows-repeated")
                            rl.add(RowSpan(r, rep, n)); r = sat(r, rep)
                        }
                        "table-column" -> {
                            val rep = repeat(n, "number-columns-repeated")
                            cl.add(Span(c, rep, n)); c = sat(c, rep)
                        }
                        "table-row-group", "table-header-rows", "table-rows",
                        "table-column-group", "table-header-columns", "table-columns" -> walk(n)
                    }
                }
                n = n.nextSibling
            }
        }
        walk(table)
        rows = rl; cols = cl; rowTotal = r; colTotal = c
        mergeList = null
        computeUsed()
    }

    private var mergeList: List<CellRange>? = null

    /** Merged cell areas (a cell spanning several columns / rows), top-left first. */
    val merges: List<CellRange>
        get() = mergeList ?: buildList {
            for (row in rows) for (cs in cellSpans(row)) {
                if (cs.el.localName != "table-cell") continue
                val cSpan = repeat(cs.el, "number-columns-spanned")
                val rSpan = repeat(cs.el, "number-rows-spanned")
                if (cSpan > 1 || rSpan > 1) add(CellRange(row.start, cs.start, row.start + rSpan - 1, cs.start + cSpan - 1))
            }
        }.also { mergeList = it }

    /** The merged area that [r], [c] is part of, or null. */
    fun mergeAt(r: Int, c: Int): CellRange? = merges.firstOrNull { r in it.r1..it.r2 && c in it.c1..it.c2 }

    private fun sat(a: Int, b: Int): Int = (a.toLong() + b).coerceAtMost(MAX_LOGICAL.toLong()).toInt()

    private fun repeat(el: Element, attr: String): Int =
        (el.getAttributeNS(Ns.TABLE, attr).toIntOrNull() ?: 1).coerceIn(1, MAX_LOGICAL)

    private fun cellSpans(row: RowSpan): List<Span> {
        row.cellSpans?.let { return it }
        val out = ArrayList<Span>()
        var c = 0
        var n: Node? = row.el.firstChild
        while (n != null) {
            if (n is Element && n.namespaceURI == Ns.TABLE && (n.localName == "table-cell" || n.localName == "covered-table-cell")) {
                val rep = repeat(n, "number-columns-repeated")
                out.add(Span(c, rep, n)); c = sat(c, rep)
            }
            n = n.nextSibling
        }
        row.cellSpans = out
        row.cellTotal = c
        return out
    }

    private fun <T> find(list: List<T>, index: Int, start: (T) -> Int, count: (T) -> Int): T? {
        var lo = 0
        var hi = list.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = list[mid]
            when {
                index < start(s) -> hi = mid - 1
                index >= start(s) + count(s) -> lo = mid + 1
                else -> return s
            }
        }
        return null
    }

    private fun rowSpan(r: Int) = find(rows, r, { it.start }, { it.count })

    fun cellElement(r: Int, c: Int): Element? {
        val row = rowSpan(r) ?: return null
        return find(cellSpans(row), c, { it.start }, { it.count })?.el
    }

    private fun hasContent(cell: Element): Boolean {
        if (cell.hasAttributeNS(Ns.OFFICE, "value-type") || cell.hasAttributeNS(Ns.TABLE, "formula")) return true
        var n: Node? = cell.firstChild
        while (n != null) {
            if (n is Element) {
                if (n.isA(Ns.TEXT, "p")) { if (n.hasChildNodes()) return true } else if (!n.isA(Ns.OFFICE, "annotation")) return true
            }
            n = n.nextSibling
        }
        return false
    }

    private fun computeUsed() {
        var ur = 0
        var uc = 0
        for (row in rows) {
            var rowHas = false
            for (cs in cellSpans(row)) {
                if (hasContent(cs.el)) {
                    rowHas = true
                    uc = maxOf(uc, (cs.start + cs.count).coerceAtMost(cs.start + MAX_CONTENT_REPEAT))
                }
            }
            if (rowHas) ur = maxOf(ur, (row.start + row.count).coerceAtMost(row.start + MAX_CONTENT_REPEAT))
        }
        usedRows = ur
        usedCols = uc
    }

    // ------------------------------------------------------------------ reading

    fun cellStyleName(r: Int, c: Int): String? {
        cellElement(r, c)?.attr(Ns.TABLE, "style-name")?.let { return it }
        return find(cols, c, { it.start }, { it.count })?.el?.attr(Ns.TABLE, "default-cell-style-name")
    }

    fun columnStyleName(c: Int): String? = find(cols, c, { it.start }, { it.count })?.el?.attr(Ns.TABLE, "style-name")
    fun rowStyleName(r: Int): String? = rowSpan(r)?.el?.attr(Ns.TABLE, "style-name")

    /** Hidden by the file (table:visibility="collapse" or "filter"). */
    fun columnHidden(c: Int) = find(cols, c, { it.start }, { it.count })?.el?.attr(Ns.TABLE, "visibility").let { it == "collapse" || it == "filter" }
    fun rowHidden(r: Int) = rowSpan(r)?.el?.attr(Ns.TABLE, "visibility").let { it == "collapse" || it == "filter" }

    fun formula(r: Int, c: Int): String? = cellElement(r, c)?.attr(Ns.TABLE, "formula")

    /** The value stored in the file (for a formula, its last saved result). */
    fun storedValue(r: Int, c: Int): Value {
        val el = cellElement(r, c) ?: return Value.Empty
        return storedValue(el)
    }

    private fun storedValue(el: Element): Value {
        val type = el.attr(Ns.OFFICE, "value-type")
        val v = el.attr(Ns.OFFICE, "value")?.toDoubleOrNull()
        return when (type) {
            "float" -> Value.Num(v ?: 0.0)
            "percentage" -> Value.Num(v ?: 0.0, NumKind.PERCENT)
            "currency" -> Value.Num(v ?: 0.0, NumKind.CURRENCY)
            "date" -> Dates.parseOdfDate(el.attr(Ns.OFFICE, "date-value") ?: "")?.let { Value.Num(it, NumKind.DATE) } ?: Value.Text(text(el))
            "time" -> Dates.parseOdfDuration(el.attr(Ns.OFFICE, "time-value") ?: "")?.let { Value.Num(it, NumKind.TIME) } ?: Value.Text(text(el))
            "boolean" -> Value.Bool(el.attr(Ns.OFFICE, "boolean-value") == "true")
            "string" -> {
                val t = el.attr(Ns.OFFICE, "string-value") ?: text(el)
                if (el.hasAttributeNS(Ns.TABLE, "formula") && t in Errors.all) Value.Err(t) else Value.Text(t)
            }
            null -> {
                val t = text(el)
                if (t.isEmpty()) Value.Empty else Value.Text(t)
            }
            else -> Value.Text(text(el))
        }
    }

    /** Shown text: the paragraphs the file stores. */
    private fun text(el: Element): String {
        val sb = StringBuilder()
        var first = true
        var n: Node? = el.firstChild
        while (n != null) {
            if (n is Element && n.isA(Ns.TEXT, "p")) {
                if (!first) sb.append('\n')
                sb.append(Xml.paragraphText(n)); first = false
            }
            n = n.nextSibling
        }
        return sb.toString()
    }

    /** Shown text and whether it is a number (drawn right-aligned); cheap enough for every frame. */
    fun shown(r: Int, c: Int): Pair<String, Boolean> {
        val el = cellElement(r, c) ?: return EMPTY_SHOWN
        val value = storedValue(el)
        val t = text(el).ifEmpty { if (value == Value.Empty) "" else doc.styles.formatValue(value, cellStyleName(r, c)) }
        return t to (value is Value.Num)
    }

    fun info(r: Int, c: Int): CellInfo {
        val el = cellElement(r, c)
        val styleName = cellStyleName(r, c)
        if (el == null) return CellInfo("", "", Value.Empty, styleName, null)
        val value = storedValue(el)
        val f = el.attr(Ns.TABLE, "formula")
        val shown = text(el).ifEmpty { doc.styles.formatValue(value, styleName) }
        val userFormula = f?.let { runCatching { Syntax.odfToUser(it) }.getOrDefault("=" + it.substringAfter('=')) }
        val input = userFormula ?: when (value) {
            is Value.Num -> when (value.kind) {
                NumKind.PERCENT -> NumberText.general(value.v * 100) + "%"
                NumKind.DATE -> Dates.formatOdfDate(value.v).replace('T', ' ')
                NumKind.TIME -> Dates.formatTime(value.v)
                else -> NumberText.general(value.v)
            }
            is Value.Bool -> if (value.b) "TRUE" else "FALSE"
            is Value.Text -> if (needsApostrophe(value.s)) "'" + value.s else value.s
            else -> shown
        }
        return CellInfo(shown, input, value, styleName, userFormula)
    }

    private fun needsApostrophe(s: String) =
        s.startsWith("=") || s.startsWith("'") || parseInput(s) !is Value.Text

    // ------------------------------------------------------------------ writing

    /** Splits repeated rows / cells so (r, c) is its own element, creating it if needed. */
    fun ensureCell(r: Int, c: Int): Element {
        require(r in 0 until MAX_ROWS && c in 0 until MAX_COLS) { "Cell outside the sheet" }
        ensureColumns(c + 1)
        val rowEl = ensureRow(r)
        val el = ensureCellInRow(rowEl, c)
        reindex()
        return el
    }

    /** The column element of column [c] alone (a repeated one is split around it). */
    internal fun columnElement(c: Int): Element {
        ensureColumns(c + 1)
        val sp = find(cols, c, { it.start }, { it.count })!!
        val el = split(sp.el, sp.start, sp.count, c, "number-columns-repeated")
        reindex()
        return el
    }

    /** The row element of row [r] alone. */
    internal fun rowElement(r: Int): Element {
        require(r in 0 until MAX_ROWS) { "Row outside the sheet" }
        ensureColumns(1)
        val el = ensureRow(r)
        reindex()
        return el
    }

    private fun ensureColumns(n: Int) {
        if (colTotal >= n) return
        val add = n - colTotal
        val col = Xml.create(doc.content, Ns.TABLE, "table-column")
        if (add > 1) Xml.setAttr(col, Ns.TABLE, "number-columns-repeated", add.toString())
        val last = cols.lastOrNull()?.el
        if (last != null) last.parentNode.insertBefore(col, last.nextSibling)
        else table.insertBefore(col, firstRowLike())
        cols = cols + Span(colTotal, add, col)
        colTotal += add
    }

    private fun firstRowLike(): Node? {
        var n: Node? = table.firstChild
        while (n != null) {
            if (n is Element && n.namespaceURI == Ns.TABLE &&
                n.localName in setOf("table-row", "table-row-group", "table-header-rows", "table-rows")
            ) return n
            n = n.nextSibling
        }
        return null
    }

    private fun newRow(repeat: Int): Element {
        val row = Xml.create(doc.content, Ns.TABLE, "table-row")
        if (repeat > 1) Xml.setAttr(row, Ns.TABLE, "number-rows-repeated", repeat.toString())
        row.appendChild(Xml.create(doc.content, Ns.TABLE, "table-cell"))
        return row
    }

    private fun ensureRow(r: Int): Element {
        if (r >= rowTotal) {
            val last = rows.lastOrNull()?.el
            fun insert(el: Element, after: Element?): Element {
                if (after != null) after.parentNode.insertBefore(el, after.nextSibling)
                else {
                    // after the columns, or at the end of the table
                    val lastCol = cols.lastOrNull()?.el
                    if (lastCol != null) {
                        var top: Node = lastCol
                        while (top.parentNode != table) top = top.parentNode
                        table.insertBefore(el, top.nextSibling)
                    } else table.appendChild(el)
                }
                return el
            }
            var after = last
            if (r > rowTotal) after = insert(newRow(r - rowTotal), after)
            val target = insert(newRow(1), after)
            reindex()
            return target
        }
        val span = rowSpan(r)!!
        return split(span.el, span.start, span.count, r, "number-rows-repeated")
    }

    /**
     * [el] covers [start, start+count). Makes [index] its own element and returns it; the copies
     * before and after keep the same content with smaller repeat counts.
     */
    private fun split(el: Element, start: Int, count: Int, index: Int, attr: String): Element {
        if (count == 1) return el
        val before = index - start
        val after = start + count - 1 - index
        val parent = el.parentNode
        val target = el.cloneNode(true) as Element
        target.removeAttributeNS(Ns.TABLE, attr)
        val next = el.nextSibling
        if (before > 0) {
            setRepeat(el, attr, before)
            parent.insertBefore(target, next)
        } else {
            parent.replaceChild(target, el)
        }
        if (after > 0) {
            val tail = target.cloneNode(true) as Element
            setRepeat(tail, attr, after)
            parent.insertBefore(tail, target.nextSibling)
        }
        return target
    }

    private fun setRepeat(el: Element, attr: String, n: Int) {
        if (n <= 1) el.removeAttributeNS(Ns.TABLE, attr) else Xml.setAttr(el, Ns.TABLE, attr, n.toString())
    }

    private fun ensureCellInRow(rowEl: Element, c: Int): Element {
        val spans = ArrayList<Span>()
        var total = 0
        var n: Node? = rowEl.firstChild
        var lastCell: Element? = null
        while (n != null) {
            if (n is Element && n.namespaceURI == Ns.TABLE && (n.localName == "table-cell" || n.localName == "covered-table-cell")) {
                val rep = repeat(n, "number-columns-repeated")
                spans.add(Span(total, rep, n)); total = sat(total, rep); lastCell = n
            }
            n = n.nextSibling
        }
        if (c >= total) {
            var after: Node? = lastCell
            fun add(rep: Int): Element {
                val cell = Xml.create(doc.content, Ns.TABLE, "table-cell")
                if (rep > 1) Xml.setAttr(cell, Ns.TABLE, "number-columns-repeated", rep.toString())
                rowEl.insertBefore(cell, after?.nextSibling ?: if (after == null) rowEl.firstChild else null)
                after = cell
                return cell
            }
            if (c > total) add(c - total)
            return add(1)
        }
        val s = spans.first { c >= it.start && c < it.start + it.count }
        return split(s.el, s.start, s.count, c, "number-columns-repeated")
    }

    // ------------------------------------------------------------------ insert rows / columns

    /** All cells holding a formula, straight from the XML. */
    internal fun formulaCells(): List<Element> =
        Xml.descendants(table, Ns.TABLE, "table-cell").filter { it.hasAttributeNS(Ns.TABLE, "formula") }

    /**
     * Inserts [count] empty rows before row [at] (the new rows keep the height of row [at]).
     * The empty padding LibreOffice keeps at the end of the sheet is shortened by the same
     * amount, so the sheet does not grow past its size. Formulas are fixed by [OdsDocument].
     */
    internal fun insertRows(at: Int, count: Int) {
        if (at >= rowTotal || count <= 0) return
        val target = ensureRow(at)
        val row = Xml.create(doc.content, Ns.TABLE, "table-row")
        target.attr(Ns.TABLE, "style-name")?.let { Xml.setAttr(row, Ns.TABLE, "style-name", it) }
        setRepeat(row, "number-rows-repeated", count)
        val cell = Xml.create(doc.content, Ns.TABLE, "table-cell")
        setRepeat(cell, "number-columns-repeated", maxOf(1, colTotal))
        row.appendChild(cell)
        target.parentNode.insertBefore(row, target)
        reindex()
        rows.lastOrNull()?.let { trimTail(it.el, "number-rows-repeated", count) }
        reindex()
    }

    /** Inserts [count] empty columns before column [at], in the column list and in every row. */
    internal fun insertColumns(at: Int, count: Int) {
        if (count <= 0) return
        if (at < colTotal) {
            val span = find(cols, at, { it.start }, { it.count })!!
            val target = split(span.el, span.start, span.count, at, "number-columns-repeated")
            val col = Xml.create(doc.content, Ns.TABLE, "table-column")
            target.attr(Ns.TABLE, "style-name")?.let { Xml.setAttr(col, Ns.TABLE, "style-name", it) }
            target.attr(Ns.TABLE, "default-cell-style-name")?.let { Xml.setAttr(col, Ns.TABLE, "default-cell-style-name", it) }
            setRepeat(col, "number-columns-repeated", count)
            target.parentNode.insertBefore(col, target)
            reindex()
            cols.lastOrNull()?.let { trimTail(it.el, "number-columns-repeated", count) }
        }
        for (row in rows.map { it.el }) {
            val cells = Xml.children(row).filter { it.namespaceURI == Ns.TABLE && (it.localName == "table-cell" || it.localName == "covered-table-cell") }
            val total = cells.sumOf { repeat(it, "number-columns-repeated").toLong() }
            if (at >= total) continue
            val target = ensureCellInRow(row, at)
            val cell = Xml.create(doc.content, Ns.TABLE, "table-cell")
            setRepeat(cell, "number-columns-repeated", count)
            row.insertBefore(cell, target)
            val last = Xml.children(row).lastOrNull { it.namespaceURI == Ns.TABLE && it.localName == "table-cell" }
            if (last != null && last !== cell) trimTail(last, "number-columns-repeated", count)
        }
        reindex()
    }

    /**
     * Removes rows [at, at+count). The empty padding at the end of the sheet grows by the
     * same amount so the sheet keeps its size. Formulas are fixed by [OdsDocument].
     */
    internal fun deleteRows(at: Int, count: Int) {
        if (at >= rowTotal || count <= 0) return
        val end = minOf(rowTotal, at + count)
        ensureRow(at); reindex()
        if (end < rowTotal) { ensureRow(end); reindex() }
        val gone = rows.filter { it.start >= at && it.start < end }
        gone.forEach { it.el.parentNode.removeChild(it.el) }
        reindex()
        rows.lastOrNull()?.let { growTail(it.el, "number-rows-repeated", end - at) }
        reindex()
    }

    /** Removes columns [at, at+count) from the column list and from every row. */
    internal fun deleteColumns(at: Int, count: Int) {
        if (count <= 0) return
        val end = at + count
        if (at < colTotal) {
            fun cut(i: Int) { find(cols, i, { it.start }, { it.count })?.let { split(it.el, it.start, it.count, i, "number-columns-repeated") }; reindex() }
            cut(at)
            if (end < colTotal) cut(end)
            val gone = cols.filter { it.start >= at && it.start < end }
            gone.forEach { it.el.parentNode.removeChild(it.el) }
            reindex()
            cols.lastOrNull()?.let { growTail(it.el, "number-columns-repeated", minOf(end, colTotal + gone.sumOf { g -> g.count }) - at) }
        }
        for (row in rows.map { it.el }) {
            fun spans(): List<Span> {
                val out = ArrayList<Span>()
                var c = 0
                for (el in Xml.children(row)) {
                    if (el.namespaceURI == Ns.TABLE && (el.localName == "table-cell" || el.localName == "covered-table-cell")) {
                        val rep = repeat(el, "number-columns-repeated")
                        out.add(Span(c, rep, el)); c = sat(c, rep)
                    }
                }
                return out
            }
            val total = spans().lastOrNull()?.let { it.start + it.count } ?: 0
            if (at >= total) continue
            ensureCellInRow(row, at)
            if (end < total) ensureCellInRow(row, end)
            val gone = spans().filter { it.start >= at && it.start < end }
            gone.forEach { row.removeChild(it.el) }
            val last = Xml.children(row).lastOrNull { it.namespaceURI == Ns.TABLE && it.localName == "table-cell" }
            if (last != null && !hasContent(last) && last.hasAttributeNS(Ns.TABLE, "number-columns-repeated")) growTail(last, "number-columns-repeated", gone.sumOf { it.count })
            if (Xml.children(row).none { it.namespaceURI == Ns.TABLE && (it.localName == "table-cell" || it.localName == "covered-table-cell") })
                row.appendChild(Xml.create(doc.content, Ns.TABLE, "table-cell"))
        }
        reindex()
    }

    /** Lengthens an empty repeated element at the end by [n]. */
    private fun growTail(el: Element, attr: String, n: Int) {
        val rep = repeat(el, attr)
        if (rep <= 1 || n <= 0) return
        val empty = if (el.localName == "table-row") Xml.children(el).none { hasContent(it) } else el.localName == "table-column" || !hasContent(el)
        if (empty) setRepeat(el, attr, rep + n)
    }

    /** Shortens an empty repeated element at the end by [n] (not below 1). */
    private fun trimTail(el: Element, attr: String, n: Int) {
        val rep = repeat(el, attr)
        if (rep <= 1) return
        val empty = if (el.localName == "table-row") Xml.children(el).none { hasContent(it) } else el.localName == "table-column" || !hasContent(el)
        if (empty) setRepeat(el, attr, maxOf(1, rep - n))
    }

    /** Removes the value, formula and paragraphs, keeping the style and any comment. */
    private fun clearContent(el: Element) {
        val attrs = el.attributes
        val drop = ArrayList<org.w3c.dom.Attr>()
        for (i in 0 until attrs.length) {
            val a = attrs.item(i) as org.w3c.dom.Attr
            val ln = a.localName ?: a.name
            if ((a.namespaceURI == Ns.OFFICE && ln in VALUE_ATTRS) || (a.namespaceURI == Ns.TABLE && ln == "formula") ||
                ln == "value-type"
            ) drop.add(a)
        }
        drop.forEach { el.removeAttributeNode(it) }
        var n: Node? = el.firstChild
        while (n != null) {
            val next = n.nextSibling
            if (!(n is Element && n.isA(Ns.OFFICE, "annotation"))) el.removeChild(n)
            n = next
        }
    }

    /** Writes [value] (and its shown text) into the cell; [formulaOdf] stays or goes as given. */
    internal fun writeValue(el: Element, value: Value, formulaOdf: String?, shown: String) {
        clearContent(el)
        if (formulaOdf != null) Xml.setAttr(el, Ns.TABLE, "formula", formulaOdf)
        fun type(t: String) = Xml.setAttr(el, Ns.OFFICE, "value-type", t)
        when (value) {
            Value.Empty -> if (formulaOdf != null) { type("string"); Xml.setAttr(el, Ns.OFFICE, "string-value", "") }
            is Value.Num -> when (value.kind) {
                NumKind.DATE -> { type("date"); Xml.setAttr(el, Ns.OFFICE, "date-value", Dates.formatOdfDate(value.v)) }
                NumKind.TIME -> { type("time"); Xml.setAttr(el, Ns.OFFICE, "time-value", Dates.formatOdfDuration(value.v)) }
                NumKind.PERCENT -> { type("percentage"); Xml.setAttr(el, Ns.OFFICE, "value", odfNumber(value.v)) }
                NumKind.CURRENCY -> { type("currency"); Xml.setAttr(el, Ns.OFFICE, "value", odfNumber(value.v)) }
                NumKind.FLOAT -> { type("float"); Xml.setAttr(el, Ns.OFFICE, "value", odfNumber(value.v)) }
            }
            is Value.Bool -> { type("boolean"); Xml.setAttr(el, Ns.OFFICE, "boolean-value", value.b.toString()) }
            is Value.Text -> { type("string"); if (formulaOdf != null) Xml.setAttr(el, Ns.OFFICE, "string-value", value.s) }
            is Value.Err -> { type("string"); Xml.setAttr(el, Ns.OFFICE, "string-value", "") }
        }
        if (value != Value.Empty || shown.isNotEmpty()) appendParagraphs(el, shown)
    }

    private fun odfNumber(d: Double): String =
        if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString().let {
            if (it.contains('E')) java.math.BigDecimal(d).round(java.math.MathContext(17)).stripTrailingZeros().toPlainString() else it
        }

    /** Paragraphs for [text], with runs of spaces and tabs stored the OpenDocument way. */
    private fun appendParagraphs(el: Element, text: String) {
        val annotation = Xml.child(el, Ns.OFFICE, "annotation")
        for (line in text.split('\n')) {
            val p = Xml.create(doc.content, Ns.TEXT, "p")
            var i = 0
            val buf = StringBuilder()
            fun flush() { if (buf.isNotEmpty()) { p.appendChild(doc.content.createTextNode(buf.toString())); buf.setLength(0) } }
            while (i < line.length) {
                val ch = line[i]
                when {
                    ch == '\t' -> { flush(); p.appendChild(Xml.create(doc.content, Ns.TEXT, "tab")); i++ }
                    ch == ' ' -> {
                        // OpenDocument collapses spaces: keep one plain space between words,
                        // store leading, trailing and extra spaces as text:s.
                        var n = 1
                        while (i + n < line.length && line[i + n] == ' ') n++
                        val between = i > 0 && line[i - 1] != '\t' && i + n < line.length
                        var extra = n
                        if (between) { buf.append(' '); extra-- }
                        if (extra > 0) {
                            flush()
                            val s = Xml.create(doc.content, Ns.TEXT, "s")
                            if (extra > 1) Xml.setAttr(s, Ns.TEXT, "c", extra.toString())
                            p.appendChild(s)
                        }
                        i += n
                    }
                    else -> { buf.append(ch); i++ }
                }
            }
            flush()
            // a comment (office:annotation) stays first, before the paragraphs
            el.appendChild(p)
        }
        if (annotation != null) el.insertBefore(annotation, el.firstChild)
    }

    companion object {
        const val MAX_ROWS = 1_048_576
        const val MAX_COLS = 16_384
        private const val MAX_LOGICAL = 10_000_000
        private val EMPTY_SHOWN = "" to false
        /** A repeated run with content counts this far toward the used area at most. */
        private const val MAX_CONTENT_REPEAT = 5_000
        private val VALUE_ATTRS = setOf("value", "date-value", "time-value", "boolean-value", "string-value", "currency", "value-type")

        /** What a typed entry means: number, percent, date, TRUE/FALSE or text ('text forces text). */
        fun parseInput(input: String): Value {
            val s = input.trim()
            if (input.startsWith("'")) return Value.Text(input.substring(1))
            if (s.isEmpty()) return Value.Empty
            Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?$").matchEntire(s)?.let { return Value.Num(s.toDouble()) }
            Regex("^([+-]?(\\d+\\.?\\d*|\\.\\d+))\\s*%$").matchEntire(s)?.let { return Value.Num(it.groupValues[1].toDouble() / 100, NumKind.PERCENT) }
            Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})(?:[ T](\\d{1,2}):(\\d{2})(?::(\\d{2}))?)?$").matchEntire(s)?.let { m ->
                runCatching {
                    val d = java.time.LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                    var serial = Dates.toSerial(d)
                    if (m.groupValues[4].isNotEmpty()) serial += (m.groupValues[4].toInt() * 3600 + m.groupValues[5].toInt() * 60 +
                        (m.groupValues[6].toIntOrNull() ?: 0)) / 86400.0
                    return Value.Num(serial, NumKind.DATE)
                }
            }
            Regex("^(\\d{1,2}):(\\d{2})(?::(\\d{2}))?$").matchEntire(s)?.let { m ->
                val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt(); val se = m.groupValues[3].toIntOrNull() ?: 0
                if (h < 24 && mi < 60 && se < 60) return Value.Num((h * 3600 + mi * 60 + se) / 86400.0, NumKind.TIME)
            }
            when (s.uppercase()) {
                "TRUE" -> return Value.Bool(true)
                "FALSE" -> return Value.Bool(false)
            }
            return Value.Text(input)
        }
    }
}
