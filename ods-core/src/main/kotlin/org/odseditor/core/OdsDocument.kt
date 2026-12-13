package org.odseditor.core

import org.odseditor.core.Xml.attr
import org.odseditor.core.Xml.isA
import org.odseditor.core.formula.CellSource
import org.odseditor.core.formula.Evaluator
import org.odseditor.core.formula.FormulaException
import org.odseditor.core.formula.Node as FNode
import org.odseditor.core.formula.Parser
import org.odseditor.core.formula.Syntax
import org.odseditor.core.formula.UnsupportedFormula
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime

/** Look of a new spreadsheet, from the Settings page. */
data class NewDocDefaults(
    val fontName: String = "Liberation Sans",
    val fontSizePt: Float = 10f,
    val textColor: Int = 0x000000,
    val background: Int? = null,
    val borders: Boolean = false,
    val borderColor: Int = 0x000000,
)

/** A rectangle of cells, inclusive, 0-based. */
data class CellRange(val r1: Int, val c1: Int, val r2: Int, val c2: Int) {
    val rows get() = r2 - r1 + 1
    val cols get() = c2 - c1 + 1
    companion object {
        fun of(r: Int, c: Int, r2: Int, c2: Int) = CellRange(minOf(r, r2), minOf(c, c2), maxOf(r, r2), maxOf(c, c2))
    }
}

/**
 * An opened .ods package. Only content.xml (and styles.xml when needed) is parsed; every other
 * part of the zip is written back byte for byte, so pictures, settings, macros and anything else
 * the editor does not understand survive a save.
 */
class OdsDocument private constructor(
    private val entries: LinkedHashMap<String, ByteArray>,
    val content: Document,
    val stylesXml: Document?,
) {
    val styles = StyleBook(this)
    val sheets: MutableList<OdsSheet> = ArrayList()

    /** Changed since opened or last saved. */
    var modified = false
        private set

    /** Sets [modified] again, e.g. when writing the saved bytes to the phone failed. */
    fun markModified() { modified = true }

    /** After the document was written in another format (xlsx, docx, ...): nothing unsaved now. */
    fun markSaved() { modified = false }

    /** Goes up with every change (also Undo / Redo); the app uses it to see whether anything changed. */
    var version = 0L
        private set

    private fun touch() {
        modified = true; version++
        if (!restoring) redoStack.clear()
        if (!valueOnly) deps = null   // formulas or the sheet layout may have changed
    }

    /** True while only cell values change (typing a number, storing results): [deps] stays right. */
    private var valueOnly = false
    private inline fun <T> valuesOnly(block: () -> T): T { val was = valueOnly; valueOnly = true; try { return block() } finally { valueOnly = was } }

    // ------------------------------------------------------------------ undo

    private class Snapshot(val label: String, val version: Long, val packed: ByteArray)

    private val undoStack = ArrayDeque<Snapshot>()
    private var batchDepth = 0

    /** What Undo would take back, or null. */
    val undoLabel: String? get() = undoStack.lastOrNull { it.version != version }?.label

    /** Steps taken back by Undo, newest last; any new change forgets them. */
    private val redoStack = ArrayDeque<Snapshot>()
    private var restoring = false

    /** What Redo would bring back, or null. */
    val redoLabel: String? get() = redoStack.lastOrNull()?.label

    /**
     * Remembers the sheet data before a change. Only content.xml is kept: the editor never
     * changes the other parts of the file. Compressed; at most [MAX_UNDO] steps / 40 MB.
     */
    private fun checkpoint(label: String) {
        if (batchDepth > 0) return
        val top = undoStack.lastOrNull()
        if (top != null && top.version == version) undoStack.removeLast() // nothing changed since: replace
        undoStack.addLast(Snapshot(label, version, pack(Xml.serialize(content))))
        while (undoStack.size > MAX_UNDO || (undoStack.size > 1 && undoStack.sumOf { it.packed.size.toLong() } > 40L * 1024 * 1024)) undoStack.removeFirst()
    }

    /** Runs [block] as one undo step (Paste fills many cells but is undone at once). */
    fun <T> batch(label: String, block: () -> T): T {
        checkpoint(label)
        batchDepth++
        try { return block() } finally { batchDepth-- }
    }

    /** Takes back the last change. Returns its name, or null when there is nothing to undo. */
    fun undo(): String? {
        while (true) {
            val top = undoStack.removeLastOrNull() ?: return null
            if (top.version == version) continue // taken before a change that never happened
            redoStack.addLast(Snapshot(top.label, version, pack(Xml.serialize(content))))
            restore(top.packed)
            return top.label
        }
    }

    /** Brings back the last change Undo took back; its name, or null. */
    fun redo(): String? {
        val top = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(Snapshot(top.label, version, pack(Xml.serialize(content))))
        restore(top.packed)
        return top.label
    }

    private fun restore(packed: ByteArray) {
        val fresh = Xml.parse(unpack(packed), "undo copy")
        content.replaceChild(content.importNode(fresh.documentElement, true), content.documentElement)
        loadSheets()
        styles.reset()
        parsedFormulas.clear()
        restoring = true
        try { touch() } finally { restoring = false }
    }

    private fun pack(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(out, java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED)).use { it.write(b) }
        return out.toByteArray()
    }

    private fun unpack(b: ByteArray): ByteArray = java.util.zip.InflaterInputStream(ByteArrayInputStream(b)).use { it.readBytes() }

    var now: () -> LocalDateTime = { LocalDateTime.now() }

    private val parsedFormulas = HashMap<String, FNode?>()

    init { loadSheets() }

    private fun loadSheets() {
        sheets.clear()
        val spreadsheet = spreadsheetElement()
        for (t in Xml.children(spreadsheet)) if (t.isA(Ns.TABLE, "table")) sheets.add(OdsSheet(this, t))
        if (sheets.isEmpty()) throw OdsFormatException("The spreadsheet has no sheets")
    }

    private fun spreadsheetElement(): Element {
        val body = Xml.child(content.documentElement, Ns.OFFICE, "body") ?: throw OdsFormatException("content.xml has no office:body")
        return Xml.child(body, Ns.OFFICE, "spreadsheet") ?: throw OdsFormatException("Not a spreadsheet")
    }

    fun sheetIndex(name: String): Int = sheets.indexOfFirst { it.name.equals(name, ignoreCase = true) }

    // ------------------------------------------------------------------ editing

    /**
     * Puts what the user typed into a cell: a formula ("=..."), a number, a percent, a date,
     * TRUE/FALSE or text. The cell keeps its formatting. Throws [FormulaException] for a
     * formula that cannot be understood, leaving the cell unchanged.
     */
    fun setInput(sheet: Int, r: Int, c: Int, input: String, recalcAll: Boolean) {
        checkpoint("Typing in ${CellRef.name(r, c)}")
        val sh = sheets[sheet]
        if (input.startsWith("=") && input.trim().length > 1) {
            val odf = Syntax.userToOdf(input.trim())
            val el = sh.ensureCell(r, c)
            sh.writeValue(el, Value.Empty, odf, "")
            sh.reindex()
            touch()
            if (recalcAll) recalcAll() else recalculateCell(sheet, r, c)
            return
        }
        val v = OdsSheet.parseInput(input)
        if (v == Value.Empty && sh.cellElement(r, c) == null) return
        // a value where there was no formula: the formulas stay the same, only the ones using this cell need work
        if (sh.formula(r, c) == null) { valuesOnly { setValue(sheet, r, c, v) }; if (recalcAll) recalcFrom(sheet, r, c); return }
        setValue(sheet, r, c, v)
        if (recalcAll) recalcAll()
    }

    private fun setValue(sheet: Int, r: Int, c: Int, v: Value) {
        val sh = sheets[sheet]
        val el = sh.ensureCell(r, c)
        // a typed plain number in a date / percent / currency cell keeps that kind
        val stored = if (v is Value.Num && v.kind == NumKind.FLOAT) {
            when (sh.storedValue(r, c).let { (it as? Value.Num)?.kind }) {
                NumKind.PERCENT -> v.copy(kind = NumKind.PERCENT)
                NumKind.CURRENCY -> v.copy(kind = NumKind.CURRENCY)
                else -> v
            }
        } else v
        sh.writeValue(el, stored, null, showText(stored, sh.cellStyleName(r, c)))
        sh.reindex()
        touch()
    }

    private fun showText(v: Value, styleName: String?): String = when (v) {
        is Value.Text -> v.s
        else -> styles.formatValue(v, styleName)
    }

    /** Applies a toolbar format change to every cell of [range] (at most 20 000 cells). */
    fun format(sheet: Int, range: CellRange, change: StyleChange) {
        require(range.rows.toLong() * range.cols <= 20_000) { "Select fewer cells (at most 20 000)" }
        checkpoint("Formatting")
        val sh = sheets[sheet]
        val memo = HashMap<String?, String>()
        for (r in range.r1..range.r2) for (c in range.c1..range.c2) {
            val base = sh.cellStyleName(r, c)
            val name = memo.getOrPut(base) { styles.derive(base, change) }
            val el = sh.ensureCell(r, c)
            Xml.setAttr(el, Ns.TABLE, "style-name", name)
        }
        sh.reindex()
        touch()
    }

    /** Copies style name of one cell to another of the same document (used by Paste). */
    fun setStyleName(sheet: Int, r: Int, c: Int, name: String?) {
        checkpoint("Formatting")
        val sh = sheets[sheet]
        val el = sh.ensureCell(r, c)
        if (name == null) el.removeAttributeNS(Ns.TABLE, "style-name") else Xml.setAttr(el, Ns.TABLE, "style-name", name)
        touch()
    }

    internal fun ensureFontFace(name: String) {
        val root = content.documentElement
        var decls = Xml.child(root, Ns.OFFICE, "font-face-decls")
        if (decls == null) {
            decls = Xml.create(content, Ns.OFFICE, "font-face-decls")
            val before = Xml.child(root, Ns.OFFICE, "automatic-styles") ?: Xml.child(root, Ns.OFFICE, "body")
            root.insertBefore(decls, before)
        }
        if (Xml.children(decls).any { it.isA(Ns.STYLE, "font-face") && it.getAttributeNS(Ns.STYLE, "name") == name }) return
        val ff = Xml.create(content, Ns.STYLE, "font-face")
        Xml.setAttr(ff, Ns.STYLE, "name", name)
        Xml.setAttr(ff, Ns.SVG, "font-family", if (name.contains(' ')) "'$name'" else name)
        Xml.setAttr(ff, Ns.STYLE, "font-family-generic", genericFamily(name))
        decls.appendChild(ff)
    }

    // ------------------------------------------------------------------ formulas

    private fun parsed(odf: String): FNode? = parsedFormulas.getOrPut(odf) {
        runCatching { Parser(Syntax.tokenize(Syntax.odfToUser(odf))).parseAll() }.getOrNull()
    }

    private inner class Recalc(private val all: Boolean, private val only: Triple<Int, Int, Int>?, private val dirty: Set<Long>? = null) : CellSource {
        val memo = HashMap<Long, Value>()
        val visiting = HashSet<Long>()
        val results = HashMap<Long, Value>()   // formula cells we computed (to write back)

        private fun key(s: Int, r: Int, c: Int) = (s.toLong() shl 52) or (r.toLong() shl 20) or c.toLong()

        override fun sheetIndex(name: String) = this@OdsDocument.sheetIndex(name)
        override fun usedRows(sheet: Int) = sheets[sheet].usedRows
        override fun usedCols(sheet: Int) = sheets[sheet].usedCols
        override fun now(): LocalDateTime = this@OdsDocument.now()

        override fun value(sheet: Int, row: Int, col: Int): Value {
            val k = key(sheet, row, col)
            memo[k]?.let { return it }
            val sh = sheets[sheet]
            val f = sh.formula(row, col)
            val compute = f != null && (all || (only != null && only == Triple(sheet, row, col)) || dirty?.contains(k) == true)
            if (!compute) return sh.storedValue(row, col).also { memo[k] = it }
            if (!visiting.add(k)) return Value.Err(Errors.CIRC)
            try {
                val node = parsed(f!!)
                val v = if (node == null) sh.storedValue(row, col)
                else try {
                    Evaluator(this, sheet, row, col).evaluate(node).also { results[k] = it }
                } catch (e: UnsupportedFormula) {
                    sh.storedValue(row, col)
                }
                memo[k] = v
                return v
            } finally {
                visiting.remove(k)
            }
        }
    }

    /** Recomputes every formula in the workbook and stores the new results. Returns how many changed. */
    fun recalculate(): Int {
        checkpoint("Recalculate")
        return recalcAll()
    }

    /**
     * Recomputes every formula right after opening a file made elsewhere (e.g. .xls files whose
     * text results were saved as 0): no undo step, the document stays unchanged.
     */
    fun recalculateOnOpen(): Int {
        val n = recalcAll()
        modified = false
        return n
    }

    private fun recalcAll(): Int {
        val rc = Recalc(true, null)
        val cells = ArrayList<Triple<Int, Int, Int>>()
        for ((si, sh) in sheets.withIndex()) {
            splitRepeatedFormulas(sh)
            for (r in 0 until sh.usedRows) for (c in 0 until sh.usedCols) if (sh.formula(r, c) != null) cells.add(Triple(si, r, c))
        }
        var changed = 0
        for ((s, r, c) in cells) rc.value(s, r, c)
        for ((s, r, c) in cells) {
            val k = (s.toLong() shl 52) or (r.toLong() shl 20) or c.toLong()
            val v = rc.results[k] ?: continue
            if (store(s, r, c, v)) changed++
        }
        return changed
    }

    // ------------------------------------------------------------------ which formulas use which cells

    /** A block of cells a formula reads. */
    private class Box(val sheet: Int, val r1: Int, val c1: Int, val r2: Int, val c2: Int)

    /** For every formula cell: what it reads. Built when needed, dropped when formulas change. */
    private class Deps(
        val formulas: Int,
        val byCell: HashMap<Long, MutableList<Long>>,       // a single cell -> formulas reading it
        val ranges: List<Pair<Box, Long>>,                   // a range -> a formula reading it
        val always: List<Long>,                              // formulas to work out every time
    )

    private var deps: Deps? = null

    private fun cellKey(s: Int, r: Int, c: Int) = (s.toLong() shl 52) or (r.toLong() shl 20) or c.toLong()

    private fun deps(): Deps {
        deps?.let { return it }
        val byCell = HashMap<Long, MutableList<Long>>()
        val ranges = ArrayList<Pair<Box, Long>>()
        val always = ArrayList<Long>()
        var count = 0
        for ((si, sh) in sheets.withIndex()) {
            splitRepeatedFormulas(sh)
            for (r in 0 until sh.usedRows) for (c in 0 until sh.usedCols) {
                val f = sh.formula(r, c) ?: continue
                count++
                val k = cellKey(si, r, c)
                val node = parsed(f) ?: continue
                val boxes = ArrayList<Box>()
                if (!readsOf(node, si, boxes)) { always.add(k); continue }
                for (b in boxes) {
                    if (b.r1 == b.r2 && b.c1 == b.c2) byCell.getOrPut(cellKey(b.sheet, b.r1, b.c1)) { ArrayList(2) }.add(k)
                    else ranges.add(b to k)
                }
            }
        }
        return Deps(count, byCell, ranges, always).also { deps = it }
    }

    /** Adds the cells [n] reads; false when that cannot be known ahead (NOW, INDIRECT, a named range...). */
    private fun readsOf(n: FNode, sheet: Int, out: MutableList<Box>): Boolean = when (n) {
        is FNode.Ref -> {
            val s = n.ref.sheet?.let { sheetIndex(it) } ?: sheet
            if (s < 0) false else {
                val a = n.ref.a; val b = n.ref.b ?: a
                out.add(Box(s, minOf(a.row, b.row), minOf(a.col, b.col), maxOf(a.row, b.row), maxOf(a.col, b.col)))
                true
            }
        }
        is FNode.Name -> false
        is FNode.Call -> n.name.uppercase() !in VOLATILE && n.args.all { readsOf(it, sheet, out) }
        is FNode.Unary -> readsOf(n.e, sheet, out)
        is FNode.Percent -> readsOf(n.e, sheet, out)
        is FNode.Binary -> readsOf(n.l, sheet, out) && readsOf(n.r, sheet, out)
        else -> true
    }

    /**
     * After a value was typed into ([s], [r], [c]): works out again only the formulas that use
     * it, directly or through other formulas (plus those that can change any time).
     */
    private fun recalcFrom(s: Int, r: Int, c: Int) {
        val d = deps()
        if (d.formulas == 0) return
        val dirty = LinkedHashSet<Long>()
        val work = ArrayDeque<Long>()
        work.add(cellKey(s, r, c))
        for (k in d.always) if (dirty.add(k)) work.add(k)
        while (work.isNotEmpty()) {
            val k = work.removeFirst()
            val ks = (k ushr 52).toInt(); val kr = ((k ushr 20) and 0xFFFFFFFFL).toInt(); val kc = (k and 0xFFFFF).toInt()
            d.byCell[k]?.forEach { if (dirty.add(it)) work.add(it) }
            for ((b, f) in d.ranges) if (b.sheet == ks && kr in b.r1..b.r2 && kc in b.c1..b.c2 && dirty.add(f)) work.add(f)
            if (dirty.size > d.formulas / 2) { recalcAll(); return }   // most of them: the plain way is as quick
        }
        if (dirty.isEmpty()) return
        val rc = Recalc(false, null, dirty)
        for (k in dirty) {
            val ks = (k ushr 52).toInt(); val kr = ((k ushr 20) and 0xFFFFFFFFL).toInt(); val kc = (k and 0xFFFFF).toInt()
            rc.value(ks, kr, kc)
        }
        for (k in dirty) {
            val v = rc.results[k] ?: continue
            store((k ushr 52).toInt(), ((k ushr 20) and 0xFFFFFFFFL).toInt(), (k and 0xFFFFF).toInt(), v)
        }
    }

    private fun recalculateCell(s: Int, r: Int, c: Int) {
        val rc = Recalc(false, Triple(s, r, c))
        val v = rc.value(s, r, c)
        store(s, r, c, v)
    }

    /** Writes a formula result into the cell; false when it was already there. */
    private fun store(s: Int, r: Int, c: Int, v0: Value): Boolean {
        val sh = sheets[s]
        val old = sh.storedValue(r, c)
        // a plain number result in a cell formatted as date / percent / currency keeps that kind
        val v = if (v0 is Value.Num && v0.kind == NumKind.FLOAT && old is Value.Num && old.kind != NumKind.FLOAT) v0.copy(kind = old.kind) else v0
        val shown = showText(v, sh.cellStyleName(r, c))
        if (old == v && sh.info(r, c).display == shown) return false
        val el = sh.cellElement(r, c) ?: return false
        val f = sh.formula(r, c) ?: return false
        sh.writeValue(el, v, f, shown)
        valuesOnly { touch() }
        return true
    }

    /** A formula repeated over several cells is split so each one can hold its own result. */
    private fun splitRepeatedFormulas(sh: OdsSheet) {
        val todo = ArrayList<Pair<Int, Int>>()
        for (r in 0 until sh.usedRows) for (c in 0 until sh.usedCols) {
            val el = sh.cellElement(r, c) ?: continue
            if (el.hasAttributeNS(Ns.TABLE, "formula") &&
                (el.hasAttributeNS(Ns.TABLE, "number-columns-repeated") || (el.parentNode as Element).hasAttributeNS(Ns.TABLE, "number-rows-repeated"))
            ) todo.add(r to c)
            if (todo.size > 10_000) break
        }
        for ((r, c) in todo) sh.ensureCell(r, c)
    }

    /** The result a formula would give in (r, c), without storing it; for checking input. */
    fun tryFormula(sheet: Int, r: Int, c: Int, user: String): Value {
        val node = Parser(Syntax.tokenize(user)).parseAll()
        return try { Evaluator(Recalc(false, null), sheet, r, c).evaluate(node) } catch (e: UnsupportedFormula) { Value.Err(Errors.NAME) }
    }

    // ------------------------------------------------------------------ rows and columns

    /** Inserts [count] empty rows before row [at] of [sheet]; formulas everywhere follow. */
    fun insertRows(sheet: Int, at: Int, count: Int, recalc: Boolean = true) = insert(sheet, at, count, rows = true, recalc = recalc)

    /** Inserts [count] empty columns before column [at] of [sheet]; formulas everywhere follow. */
    fun insertColumns(sheet: Int, at: Int, count: Int, recalc: Boolean = true) = insert(sheet, at, count, rows = false, recalc = recalc)

    /** Deletes [count] rows from row [at] of [sheet]; formulas pointing there become #REF!. */
    fun deleteRows(sheet: Int, at: Int, count: Int, recalc: Boolean = true) = insert(sheet, at, count, rows = true, delete = true, recalc = recalc)

    /** Deletes [count] columns from column [at] of [sheet]. */
    fun deleteColumns(sheet: Int, at: Int, count: Int, recalc: Boolean = true) = insert(sheet, at, count, rows = false, delete = true, recalc = recalc)

    private fun insert(sheet: Int, at: Int, count: Int, rows: Boolean, delete: Boolean = false, recalc: Boolean) {
        require(count in 1..100_000) { "Too many at a time" }
        checkpoint((if (delete) "Delete " else "Insert ") + (if (rows) "row" else "column"))
        val target = sheets[sheet]
        val targetName = target.name
        // fix formulas first, while their cells are still easy to find
        for ((si, sh) in sheets.withIndex()) {
            for (el in sh.formulaCells()) {
                val odf = el.getAttributeNS(Ns.TABLE, "formula")
                val user = runCatching { Syntax.odfToUser(odf) }.getOrNull() ?: continue
                val moved = runCatching {
                    val onSheet = { ref: String? -> if (ref == null) si == sheet else ref.equals(targetName, ignoreCase = true) }
                    if (delete) Syntax.shiftForDelete(user, onSheet, at, count, rows) else Syntax.shiftForInsert(user, onSheet, at, count, rows)
                }.getOrNull() ?: continue
                runCatching { Syntax.userToOdf(moved) }.onSuccess { Xml.setAttr(el, Ns.TABLE, "formula", it) }
            }
        }
        when {
            delete && rows -> target.deleteRows(at, count)
            delete -> target.deleteColumns(at, count)
            rows -> target.insertRows(at, count)
            else -> target.insertColumns(at, count)
        }
        parsedFormulas.clear()
        styles.invalidate()
        touch()
        if (recalc) recalcAll()
    }

    // ------------------------------------------------------------------ sheets

    fun addSheet(name: String): Int {
        checkpoint("Add sheet")
        val spreadsheet = spreadsheetElement()
        val t = Xml.create(content, Ns.TABLE, "table")
        Xml.setAttr(t, Ns.TABLE, "name", name)
        val col = Xml.create(content, Ns.TABLE, "table-column")
        t.appendChild(col)
        val row = Xml.create(content, Ns.TABLE, "table-row")
        row.appendChild(Xml.create(content, Ns.TABLE, "table-cell"))
        t.appendChild(row)
        val lastTable = sheets.last().table
        spreadsheet.insertBefore(t, lastTable.nextSibling)
        sheets.add(OdsSheet(this, t))
        touch()
        return sheets.size - 1
    }

    /** Columns [c1]..[c2] get the width [cm]. */
    fun setColumnWidth(sheet: Int, c1: Int, c2: Int, cm: Double) = batch("Column width") {
        require(cm in 0.1..50.0) { "Width between 0.1 and 50 cm" }
        val s = sheets[sheet]
        val name = styles.columnStyle(cm)
        for (c in c1..c2) Xml.setAttr(s.columnElement(c), Ns.TABLE, "style-name", name)
        styles.invalidate()
        touch()
    }

    /** Rows [r1]..[r2] get the height [cm]. */
    fun setRowHeight(sheet: Int, r1: Int, r2: Int, cm: Double) = batch("Row height") {
        require(cm in 0.1..50.0) { "Height between 0.1 and 50 cm" }
        val s = sheets[sheet]
        val name = styles.rowStyle(cm)
        for (r in r1..r2) Xml.setAttr(s.rowElement(r), Ns.TABLE, "style-name", name)
        styles.invalidate()
        touch()
    }

    /** Why [name] cannot be a sheet name (for sheet [except]), or null when it can. */
    fun sheetNameProblem(name: String, except: Int = -1): String? = when {
        name.isBlank() -> "A sheet needs a name"
        name.length > 100 -> "That name is too long"
        name.any { it in "[]*?:/\\" } || name.startsWith("'") -> "A sheet name cannot have [ ] * ? : / \\ or start with '"
        else -> sheets.withIndex().firstOrNull { (i, s) -> i != except && s.name.equals(name, ignoreCase = true) }
            ?.let { "There is already a sheet called ${it.value.name}" }
    }

    /** Gives sheet [index] the name [name]; formulas pointing at it follow. */
    fun renameSheet(index: Int, name: String) = batch("Rename sheet") {
        sheetNameProblem(name, index)?.let { throw IllegalArgumentException(it) }
        val old = sheets[index].name
        if (old == name) return@batch
        rewriteSheetRefs(old, name)
        sheets[index].name = name
        parsedFormulas.clear()
        touch()
    }

    /** Removes sheet [index] (never the last one); formulas pointing at it become #REF!. */
    fun deleteSheet(index: Int) = batch("Delete sheet") {
        require(sheets.size > 1) { "A spreadsheet keeps at least one sheet" }
        val old = sheets[index].name
        val t = sheets[index].table
        t.parentNode.removeChild(t)
        sheets.removeAt(index)
        rewriteSheetRefs(old, null)
        parsedFormulas.clear()
        touch()
        recalcAll()
    }

    private fun rewriteSheetRefs(old: String, new: String?) {
        for (sh in sheets) for (el in sh.formulaCells()) {
            val user = runCatching { Syntax.odfToUser(el.getAttributeNS(Ns.TABLE, "formula")) }.getOrNull() ?: continue
            val moved = Syntax.renameSheet(user, old, new) ?: continue
            runCatching { Syntax.userToOdf(moved) }.onSuccess { Xml.setAttr(el, Ns.TABLE, "formula", it) }
        }
    }

    // ------------------------------------------------------------------ saving

    /** The package as .ods bytes. Clears [modified], unless [markSaved] is false (a recovery copy). */
    fun save(markSaved: Boolean = true): ByteArray {
        // formulas say "of:=..."; a file that does not declare "of" shows them as Err:510 in LibreOffice
        val root = content.documentElement
        if (root.lookupNamespaceURI("of") == null && sheets.any { it.formulaCells().isNotEmpty() }) {
            root.setAttributeNS(Ns.XMLNS, "xmlns:of", Ns.OF)
        }
        val bytes = OdfPackage.write(entries, MIME_ODS) { name ->
            when (name) {
                "content.xml" -> Xml.serialize(content)
                "styles.xml" -> stylesXml?.let { Xml.serialize(it) }
                else -> null
            }
        }
        if (markSaved) modified = false
        return bytes
    }

    companion object {
        const val MIME_ODS = OdfPackage.MIME_ODS
        const val MIME_ODT = OdfPackage.MIME_ODT
        const val MAX_UNDO = 30
        /** Functions whose result can change without any cell changing, or that read cells chosen while running. */
        private val VOLATILE = setOf("NOW", "TODAY", "RAND", "RANDBETWEEN", "INDIRECT", "OFFSET", "INFO", "CELL")

        fun load(bytes: ByteArray): OdsDocument {
            val entries = OdfPackage.read(bytes)
            val mime = entries["mimetype"]?.toString(Charsets.US_ASCII)?.trim()
            if (mime == MIME_ODT || mime == "application/vnd.oasis.opendocument.text-template")
                throw OdsFormatException("This is a text document (.odt). Open it as a text document.")
            if (mime != null && !mime.startsWith(MIME_ODS))
                throw OdsFormatException("Not a spreadsheet ($mime)")
            val contentBytes = entries["content.xml"] ?: throw OdsFormatException("No content.xml: not an OpenDocument file")
            val content = Xml.parse(contentBytes, "content.xml")
            val styles = entries["styles.xml"]?.let { Xml.parse(it, "styles.xml") }
            return OdsDocument(entries, content, styles)
        }

        /** A blank spreadsheet with one sheet, styled from the Settings defaults. */
        fun newSpreadsheet(d: NewDocDefaults = NewDocDefaults()): OdsDocument {
            val e = LinkedHashMap<String, ByteArray>()
            e["mimetype"] = MIME_ODS.toByteArray(Charsets.US_ASCII)
            e["content.xml"] = Templates.content(d).toByteArray(Charsets.UTF_8)
            e["styles.xml"] = Templates.styles(d).toByteArray(Charsets.UTF_8)
            e["meta.xml"] = Templates.meta().toByteArray(Charsets.UTF_8)
            e["META-INF/manifest.xml"] = Templates.manifest().toByteArray(Charsets.UTF_8)
            val doc = OdsDocument(e, Xml.parse(e["content.xml"]!!, "content.xml"), Xml.parse(e["styles.xml"]!!, "styles.xml"))
            return doc
        }

        internal fun genericFamily(name: String): String {
            val n = name.lowercase()
            return when {
                n.contains("mono") || n.contains("courier") || n.contains("consol") -> "modern"
                n.contains("serif") && !n.contains("sans") || n.contains("times") || n.contains("georgia") -> "roman"
                else -> "swiss"
            }
        }
    }
}

internal object Templates {
    private const val NS = "xmlns:office=\"${Ns.OFFICE}\" xmlns:style=\"${Ns.STYLE}\" xmlns:text=\"${Ns.TEXT}\" xmlns:of=\"${Ns.OF}\" " +
        "xmlns:table=\"${Ns.TABLE}\" xmlns:fo=\"${Ns.FO}\" xmlns:number=\"${Ns.NUMBER}\" xmlns:svg=\"${Ns.SVG}\""

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")

    private fun fontDecl(name: String) =
        "<style:font-face style:name=\"${esc(name)}\" svg:font-family=\"${esc(if (name.contains(' ')) "'$name'" else name)}\" " +
            "style:font-family-generic=\"${OdsDocument.genericFamily(name)}\"/>"

    fun content(d: NewDocDefaults) = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content $NS office:version="1.3"><office:font-face-decls>${fontDecl(d.fontName)}</office:font-face-decls><office:automatic-styles><style:style style:name="co1" style:family="table-column"><style:table-column-properties fo:break-before="auto" style:column-width="2.258cm"/></style:style><style:style style:name="ro1" style:family="table-row"><style:table-row-properties style:row-height="${rowHeight(d)}" fo:break-before="auto" style:use-optimal-row-height="true"/></style:style><style:style style:name="ta1" style:family="table" style:master-page-name="Default"><style:table-properties table:display="true" style:writing-mode="lr-tb"/></style:style></office:automatic-styles><office:body><office:spreadsheet><table:table table:name="Sheet1" table:style-name="ta1"><table:table-column table:style-name="co1" table:number-columns-repeated="26" table:default-cell-style-name="Default"/><table:table-row table:style-name="ro1" table:number-rows-repeated="100"><table:table-cell table:number-columns-repeated="26"/></table:table-row></table:table></office:spreadsheet></office:body></office:document-content>
"""

    private fun rowHeight(d: NewDocDefaults): String {
        val cm = maxOf(0.452, d.fontSizePt * 1.6 / 72 * 2.54)
        return String.format(java.util.Locale.ROOT, "%.3fcm", cm)
    }

    fun styles(d: NewDocDefaults): String {
        val color = StyleBook.hex(d.textColor)
        val size = StyleBook.ptText(d.fontSizePt)
        val bg = d.background?.let { " fo:background-color=\"${StyleBook.hex(it)}\"" } ?: ""
        val border = if (d.borders) " fo:border=\"0.06pt solid ${StyleBook.hex(d.borderColor)}\"" else ""
        val cellProps = if (bg.isNotEmpty() || border.isNotEmpty()) "<style:table-cell-properties$bg$border/>" else ""
        return """<?xml version="1.0" encoding="UTF-8"?>
<office:document-styles $NS office:version="1.3"><office:font-face-decls>${fontDecl(d.fontName)}</office:font-face-decls><office:styles><style:default-style style:family="table-cell"><style:paragraph-properties style:tab-stop-distance="1.25cm"/><style:text-properties style:font-name="${esc(d.fontName)}" fo:font-size="$size" fo:color="$color" fo:language="en" fo:country="CA"/></style:default-style><number:number-style style:name="N0"><number:number number:min-integer-digits="1"/></number:number-style><style:style style:name="Default" style:family="table-cell">$cellProps</style:style></office:styles><office:automatic-styles><style:page-layout style:name="pm1"><style:page-layout-properties style:writing-mode="lr-tb"/></style:page-layout></office:automatic-styles><office:master-styles><style:master-page style:name="Default" style:page-layout-name="pm1"/></office:master-styles></office:document-styles>
"""
    }

    fun meta() = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-meta xmlns:office="${Ns.OFFICE}" xmlns:meta="urn:oasis:names:tc:opendocument:xmlns:meta:1.0" office:version="1.3"><office:meta><meta:generator>ods_editor for Android</meta:generator></office:meta></office:document-meta>
"""

    fun manifest(mime: String = OdsDocument.MIME_ODS) = """<?xml version="1.0" encoding="UTF-8"?>
<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3"><manifest:file-entry manifest:full-path="/" manifest:version="1.3" manifest:media-type="$mime"/><manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/><manifest:file-entry manifest:full-path="styles.xml" manifest:media-type="text/xml"/><manifest:file-entry manifest:full-path="meta.xml" manifest:media-type="text/xml"/></manifest:manifest>
"""

    // ------------------------------------------------------------------ text documents

    fun textContent(d: NewDocDefaults) = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content $NS office:version="1.3"><office:font-face-decls>${fontDecl(d.fontName)}</office:font-face-decls><office:automatic-styles/><office:body><office:text><text:sequence-decls><text:sequence-decl text:display-outline-level="0" text:name="Illustration"/><text:sequence-decl text:display-outline-level="0" text:name="Table"/><text:sequence-decl text:display-outline-level="0" text:name="Text"/><text:sequence-decl text:display-outline-level="0" text:name="Drawing"/><text:sequence-decl text:display-outline-level="0" text:name="Figure"/></text:sequence-decls><text:p text:style-name="Standard"/></office:text></office:body></office:document-content>
"""

    fun textStyles(d: NewDocDefaults): String {
        val color = StyleBook.hex(d.textColor)
        val size = StyleBook.ptText(d.fontSizePt)
        return """<?xml version="1.0" encoding="UTF-8"?>
<office:document-styles $NS office:version="1.3"><office:font-face-decls>${fontDecl(d.fontName)}</office:font-face-decls><office:styles><style:default-style style:family="paragraph"><style:paragraph-properties style:tab-stop-distance="1.251cm" style:writing-mode="page"/><style:text-properties style:font-name="${esc(d.fontName)}" fo:font-size="$size" style:font-size-asian="$size" style:font-size-complex="$size" fo:color="$color" fo:language="en" fo:country="CA"/></style:default-style>${paragraphStyles()}</office:styles><office:automatic-styles><style:page-layout style:name="pm1"><style:page-layout-properties fo:page-width="21.001cm" fo:page-height="29.7cm" style:print-orientation="portrait" fo:margin-top="2cm" fo:margin-bottom="2cm" fo:margin-left="2cm" fo:margin-right="2cm" style:writing-mode="lr-tb"/></style:page-layout></office:automatic-styles><office:master-styles><style:master-page style:name="Standard" style:page-layout-name="pm1"/></office:master-styles></office:document-styles>
"""
    }

    private fun paragraphStyles() = ParaKind.entries.joinToString("") { styleXml(it) }

    private fun styleXml(k: ParaKind): String = when (k) {
        ParaKind.NORMAL -> """<style:style style:name="Standard" style:family="paragraph" style:class="text"><style:paragraph-properties fo:margin-top="0cm" fo:margin-bottom="0.212cm"/></style:style>"""
        ParaKind.TITLE -> """<style:style style:name="Title" style:family="paragraph" style:parent-style-name="Standard" style:next-style-name="Standard" style:class="chapter"><style:paragraph-properties fo:text-align="center" fo:margin-top="0.423cm" fo:margin-bottom="0.212cm" fo:keep-with-next="always"/><style:text-properties fo:font-size="28pt" fo:font-weight="bold" style:font-size-asian="28pt" style:font-weight-asian="bold" style:font-size-complex="28pt" style:font-weight-complex="bold"/></style:style>"""
        else -> {
            val pct = when (k.level) { 1 -> "130%"; 2 -> "115%"; else -> "101%" }
            """<style:style style:name="${k.styleName}" style:display-name="${k.label}" style:family="paragraph" style:parent-style-name="Standard" style:next-style-name="Standard" style:default-outline-level="${k.level}" style:class="text"><style:paragraph-properties fo:margin-top="0.423cm" fo:margin-bottom="0.212cm" fo:keep-with-next="always"/><style:text-properties fo:font-size="$pct" fo:font-weight="bold" style:font-size-asian="$pct" style:font-weight-asian="bold" style:font-size-complex="$pct" style:font-weight-complex="bold"/></style:style>"""
        }
    }

    /** One paragraph style, wrapped in an element that declares the namespaces. */
    fun paragraphStyleXml(k: ParaKind) = "<r $NS>${styleXml(k)}</r>"
}
