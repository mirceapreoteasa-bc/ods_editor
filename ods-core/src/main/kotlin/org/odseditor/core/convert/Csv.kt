package org.odseditor.core.convert

import org.odseditor.core.Dates
import org.odseditor.core.NumKind
import org.odseditor.core.NumberText
import org.odseditor.core.OdsFormatException
import org.odseditor.core.OdsSheet
import org.odseditor.core.Value

/**
 * Comma- and tab-separated tables (.csv, .tsv): one sheet, one row per line.
 *
 * Reading finds the separator (comma, semicolon or tab), the character set and line endings
 * ([PlainText.decode]), and fields in double quotes (which may hold separators, quotes written
 * twice, and line breaks). Numbers, dates, times, percentages and TRUE / FALSE become values;
 * codes with a leading zero (007, 0123) and very long digit strings stay text. In a file
 * separated by semicolons, 3,5 is read as a number when the file writes its decimals that way.
 *
 * Saving ([Table.write]) keeps the separator, character set, line endings and quotes of the
 * opened file: every cell whose value did not change is written back with its original text,
 * so an unchanged file comes out byte for byte the same. Formulas are saved as their values.
 */
object Csv {
    const val MIME = "text/csv"
    const val MIME_TSV = "text/tab-separated-values"

    /**
     * At most this many cells are read, so the table can still be edited on a phone (every Undo step
     * keeps the whole sheet; the same limit as editing a .dbf). The lines after them stay in the file at Save.
     */
    const val MAX_CELLS = 100_000

    private val SEPARATORS = charArrayOf(',', ';', '\t') // later ones win a tie

    /** One line (record) of the file: its fields exactly as written, and the line ending after it ("" for the last one without). */
    class Record(val fields: List<String>, val end: String)

    /** How the file is written, so saving keeps it. */
    data class Style(val separator: Char, val encoding: TextEncoding, val decimalComma: Boolean = false)

    /** The default way to write a new .csv / .tsv (Save As from another kind of file). */
    fun defaultStyle(tsv: Boolean) = Style(if (tsv) '\t' else ',', TextEncoding.DEFAULT)

    /** The opened file: its bytes, how it is written and its records, into which [write] puts the changed cells. */
    class Table(val bytes: ByteArray, tsv: Boolean = false) {
        val style: Style
        /** The records shown in the sheet. */
        val records: List<Record>
        /** The rest of a file too large to show, written back as it was. */
        private val tail: String
        private val values: List<List<Value>>

        init {
            val (text, enc) = PlainText.decode(bytes)
            val sep = separator(text, tsv)
            records = split(text, sep, maxCells = MAX_CELLS)
            val used = records.sumOf { r -> r.fields.sumOf { it.length } + r.fields.size - 1 + r.end.length }
            tail = text.substring(used)
            val decimalComma = sep == ';' && usesDecimalComma(records)
            style = Style(sep, enc, decimalComma)
            values = records.map { r -> r.fields.map { valueOf(unquote(it), decimalComma) } }
        }

        /** The table as a workbook (one sheet called [name]), and a note when not all of it was read, or null. */
        fun workbook(name: String): Pair<WorkbookData, String?> {
            val sh = SheetData(name)
            val longest = HashMap<Int, Int>()
            for ((r, row) in values.withIndex()) for ((c, v) in row.withIndex()) {
                if (v == Value.Empty) continue
                sh.put(r, c, CellData(v))
                val len = NumberText.show(v).lineSequence().maxOf { it.length }
                if (len > (longest[c] ?: 0)) longest[c] = len
            }
            for ((c, len) in longest) sh.colWidthsCm[c] = (len * 0.22 + 0.4).coerceIn(1.2, 8.0)
            val note = if (tail.isNotEmpty())
                "The file is too large to edit whole on a phone; only its first ${records.size} lines were read. " +
                    "Save keeps the other lines in the file as they are; Save As in another kind of file leaves them out." else null
            return WorkbookData(mutableListOf(sh)) to note
        }

        /** The file with the cells of [sheet] that differ from what was read (the very same bytes when none does), and its character set. */
        fun write(sheet: OdsSheet): Pair<ByteArray, TextEncoding> {
            val text = build(sheet, style, records, values, tail)
            return encode(text, style.encoding)
        }
    }

    /** The table read from [bytes]; [name] is the file name (its sheet name, and .tsv means tab). */
    fun read(bytes: ByteArray, name: String?): Triple<WorkbookData, String?, Table> {
        val tsv = name?.endsWith(".tsv", true) == true || name?.endsWith(".tab", true) == true
        val table = Table(bytes, tsv)
        val sheetName = name?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }?.take(31) ?: "Sheet1"
        val (wb, note) = table.workbook(sheetName)
        return Triple(wb, note, table)
    }

    /** [sheet] as a new file written in [style] (Save As from another kind of file). */
    fun write(sheet: OdsSheet, style: Style): Pair<ByteArray, TextEncoding> = encode(build(sheet, style, emptyList(), emptyList(), ""), style.encoding)

    /** The bytes of [text] in [enc]'s character set, or in UTF-8 when that set cannot hold it (the second value says which). */
    private fun encode(text: String, enc: TextEncoding): Pair<ByteArray, TextEncoding> {
        val e = if (PlainText.fits(text, enc)) enc else enc.copy(charset = "UTF-8", bom = false)
        return PlainText.raw(text, e) to e
    }

    // ---------------------------------------------------------------- reading

    /** The separator: the one that splits the first lines into the same number of fields (more than one). */
    fun separator(text: String, tsv: Boolean): Char {
        val sample = split(text.take(64 * 1024), null, maxRecords = 50).let { if (it.size > 1 && it.last().end.isEmpty()) it.dropLast(1) else it }
            .filter { it.fields[0].isNotEmpty() }
        var best = if (tsv) '\t' else ','
        var bestScore = 0.0
        for (sep in SEPARATORS) {
            val counts = sample.map { r -> fieldCount(r.fields[0], sep) }
            if (counts.isEmpty()) continue
            val common = counts.groupingBy { it }.eachCount().filterKeys { it > 1 }.maxByOrNull { it.value } ?: continue
            // lines with the usual count, a little more for more fields; on a tie tab, then semicolon
            // (commas are often decimals in semicolon files, semicolons seldom text in comma files)
            val score = common.value.toDouble() / counts.size + common.key * 1e-4 + SEPARATORS.indexOf(sep) * 1e-6
            if (score > bestScore) { bestScore = score; best = sep }
        }
        return best
    }

    private fun fieldCount(line: String, sep: Char): Int = split(line, sep).firstOrNull()?.fields?.size ?: 0

    /**
     * The records of [text], with each field as written (quotes included) and each line ending, so
     * that joining them gives back [text] exactly. With [sep] null the whole line is one field.
     */
    fun split(text: String, sep: Char?, maxRecords: Int = Int.MAX_VALUE, maxCells: Int = Int.MAX_VALUE): List<Record> {
        val out = ArrayList<Record>()
        var i = 0
        var cells = 0
        val n = text.length
        while (i < n && out.size < maxRecords) {
            val recordStart = i
            val fields = ArrayList<String>()
            var start = i
            var quoted = false
            var atFieldStart = true
            var end = ""
            while (i < n) {
                val ch = text[i]
                if (quoted) {
                    if (ch == '"') {
                        if (i + 1 < n && text[i + 1] == '"') i += 2 else { quoted = false; i++ }
                    } else i++
                    continue
                }
                if (ch == '"' && atFieldStart) { quoted = true; atFieldStart = false; i++; continue }
                if (sep != null && ch == sep) { fields.add(text.substring(start, i)); i++; start = i; atFieldStart = true; continue }
                if (ch == '\r' || ch == '\n') {
                    end = if (ch == '\r' && i + 1 < n && text[i + 1] == '\n') "\r\n" else ch.toString()
                    break
                }
                atFieldStart = false
                i++
            }
            fields.add(text.substring(start, i))
            // a record that would pass [maxCells] is left for the part not read (but the first one is always read)
            if (out.isNotEmpty() && cells + fields.size > maxCells) { i = recordStart; break }
            cells += fields.size
            i += end.length
            out.add(Record(fields, end))
        }
        return out
    }

    /** The text of a field: quotes taken off, doubled quotes made single; line breaks inside become "\n". */
    fun unquote(raw: String): String {
        if (!raw.startsWith('"')) return raw
        val sb = StringBuilder()
        var i = 1
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '"') {
                if (i + 1 < raw.length && raw[i + 1] == '"') { sb.append('"'); i += 2; continue }
                sb.append(raw, i + 1, raw.length) // anything after the closing quote is kept as it is
                break
            }
            sb.append(ch); i++
        }
        return sb.toString().replace("\r\n", "\n").replace('\r', '\n')
    }

    private val DECIMAL_COMMA = Regex("^[+-]?\\d+,\\d+$")
    private val DECIMAL_POINT = Regex("^[+-]?\\d+\\.\\d+$")

    /** True when the numbers of a semicolon file are written 3,5 (and none 3.5). */
    private fun usesDecimalComma(records: List<Record>): Boolean {
        var comma = 0
        for (r in records.take(2000)) for (f in r.fields) {
            val s = unquote(f).trim()
            if (DECIMAL_POINT.matches(s)) return false
            if (DECIMAL_COMMA.matches(s)) comma++
        }
        return comma > 0
    }

    private val LEADING_ZERO = Regex("^[+-]?0\\d")
    private val DIGITS = Regex("\\d")

    /** What a field holds: a number, date, time, percentage, TRUE / FALSE or text. */
    fun valueOf(s: String, decimalComma: Boolean = false): Value {
        if (s.isEmpty()) return Value.Empty
        val t = s.trim()
        if (t.isEmpty()) return Value.Text(s)
        // 007, 0123: codes, not numbers (0.5 is a number, 01:30 a time)
        if (LEADING_ZERO.containsMatchIn(t) && !t.contains(':')) return Value.Text(s)
        // long ids would lose digits as numbers
        if (DIGITS.findAll(t).count() > 15 && t.indexOf('-', 1) < 0 && !t.contains(':')) return Value.Text(s)
        val v = when {
            decimalComma && DECIMAL_COMMA.matches(t) -> Value.Num(t.replace(',', '.').toDouble())
            // 1.234 in a file that writes 3,5: maybe a thousand, maybe not: left as text
            decimalComma && t.contains('.') && !t.contains(':') && t.indexOf('-', 1) < 0 -> Value.Text(s)
            else -> OdsSheet.parseInput(t)
        }
        return if (v is Value.Text) Value.Text(s) else v
    }

    // ---------------------------------------------------------------- writing

    /**
     * The file text: the records of [sheet], where a cell whose value is the one read from
     * [read] / [values] keeps its text as written; then [tail] (the part of the file not read) as it was.
     */
    private fun build(sheet: OdsSheet, style: Style, read: List<Record>, values: List<List<Value>>, tail: String): String {
        // each line: its text and its line ending as read (null for a new line)
        val lines = ArrayList<Pair<String, String?>>()
        val sep = style.separator.toString()
        for (r in 0 until maxOf(sheet.usedRows, read.size)) {
            val old = read.getOrNull(r)
            val oldValues = values.getOrNull(r)
            var last = -1
            if (r < sheet.usedRows) for (c in sheet.usedCols - 1 downTo 0) if (!blank(current(sheet, r, c))) { last = c; break }
            val count = maxOf(old?.fields?.size ?: 0, last + 1)
            val fields = ArrayList<String>(count)
            var changed = false
            for (c in 0 until count) {
                val now = if (r < sheet.usedRows && c < sheet.usedCols) current(sheet, r, c) else Value.Empty
                val was = oldValues?.getOrNull(c)
                if (old != null && was != null && same(was, now)) fields.add(old.fields[c])
                else { fields.add(field(now, style)); changed = true }
            }
            // a line past the sheet's last used row whose content is gone (rows were deleted): left out
            if (r >= sheet.usedRows && changed) continue
            lines.add(fields.joinToString(sep) to old?.end)
        }
        if (tail.isNotEmpty()) lines.add(tail to "") // holds its own line endings
        val sb = StringBuilder()
        for ((i, line) in lines.withIndex()) {
            sb.append(line.first)
            val end = line.second
            if (i < lines.size - 1) sb.append(end?.takeIf { it.isNotEmpty() } ?: style.encoding.newline)
            else if (end != null) sb.append(end) // the last line keeps its ending, or its lack of one
            else if (style.encoding.finalNewline) sb.append(style.encoding.newline)
        }
        return sb.toString()
    }

    /** What the cell holds for the file: a formula's value (its error as text). */
    private fun current(sheet: OdsSheet, r: Int, c: Int): Value {
        val v = sheet.storedValue(r, c)
        if (blank(v) && sheet.formula(r, c) != null) sheet.shown(r, c).first.let { t -> if (t.isNotBlank()) return Value.Err(t) }
        return v
    }

    private fun blank(v: Value) = v == Value.Empty || (v is Value.Text && v.s.isEmpty())

    /** Unchanged: the same value after its way through the sheet. */
    private fun same(old: Value, now: Value): Boolean {
        if (blank(old) && blank(now)) return true
        if (old is Value.Num && now is Value.Num) {
            if (old.kind != now.kind) return false
            if (old.kind == NumKind.DATE || old.kind == NumKind.TIME) return Math.abs(old.v - now.v) < 0.5 / 86400
            return old.v == now.v || Math.abs(old.v - now.v) <= Math.abs(old.v) * 1e-14
        }
        if (old is Value.Text && now is Value.Text) return old.s.replace("\r\n", "\n") == now.s.replace("\r\n", "\n")
        return old == now
    }

    /** [v] written as a field: in quotes when it holds the separator, a quote or a line break. */
    fun field(v: Value, style: Style): String {
        var s = NumberText.show(v)
        if (style.decimalComma && v is Value.Num && (v.kind == NumKind.FLOAT || v.kind == NumKind.PERCENT || v.kind == NumKind.CURRENCY)) s = s.replace('.', ',')
        val needs = s.any { it == style.separator || it == '"' || it == '\n' || it == '\r' } ||
            (s.isNotEmpty() && (s[0] == ' ' || s.last() == ' ') && v is Value.Text)
        if (!needs) return s
        val nl = style.encoding.newline
        return "\"" + s.replace("\"", "\"\"").replace("\r\n", "\n").replace("\n", nl) + "\""
    }
}
