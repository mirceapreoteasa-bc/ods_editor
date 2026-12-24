package org.odseditor.core.convert

import org.odseditor.core.CellLook
import org.odseditor.core.Dates
import org.odseditor.core.NumKind
import org.odseditor.core.OdsFormatException
import org.odseditor.core.OdsSheet
import org.odseditor.core.Value
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.time.LocalDate

/**
 * dBase tables (.dbf): dBase III / IV / 7, FoxPro and Visual FoxPro, and the
 * attribute tables of Shapefiles. One sheet: the field names in bold in the first row, one row
 * per record. Deleted records are left out. Memo fields (kept in a separate .dbt / .fpt file the
 * app cannot see) are left empty.
 *
 * Saving ([Table.write]) changes only the cells that were edited, in a copy of the original bytes:
 * the fields, the number and order of the records, and everything else stay as they were. In a
 * Shapefile record 7 belongs to shape 7, so records are never added, removed or moved.
 */
object Dbf {
    const val MIME = "application/x-dbf"

    /** At most this many cells are read, so a huge table still opens on a phone. */
    const val MAX_CELLS = 400_000

    /** At most this many cells can be edited: every step of Undo keeps the whole sheet (200 000 ran out of a phone's 256 MB). */
    const val MAX_EDIT_CELLS = 100_000

    private val VERSIONS = setOf(0x02, 0x03, 0x04, 0x05, 0x30, 0x31, 0x32, 0x43, 0x63, 0x83, 0x8B, 0x8E, 0xCB, 0xE5, 0xF5, 0xFB)

    private class Field(val name: String, val type: Char, val offset: Int, val length: Int, val decimals: Int, val rawDecimals: Int)

    private class Header(val version: Int, val records: Int, val headerLen: Int, val recordLen: Int, val codePage: Int, val fields: List<Field>)

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, i: Int) = u16(b, i).toLong() or (u16(b, i + 2).toLong() shl 16)

    private fun header(b: ByteArray): Header? {
        if (b.size < 33) return null
        val version = b[0].toInt() and 0xFF
        if (version !in VERSIONS) return null
        val month = b[2].toInt(); val day = b[3].toInt()
        if (month !in 0..12 || day !in 0..31) return null
        val records = u32(b, 4)
        val headerLen = u16(b, 8)
        val recordLen = u16(b, 10)
        if (headerLen < 33 || recordLen < 1 || headerLen > b.size || records > Int.MAX_VALUE) return null
        // dBase 7 has 48-byte field descriptors starting at 68; the others 32-byte ones at 32
        val seven = version and 0x07 == 4
        val (start, size) = if (seven) 68 to 48 else 32 to 32
        val fields = ArrayList<Field>()
        var p = start
        var offset = 1
        while (p + size <= headerLen && b[p] != 0x0D.toByte()) {
            val nameLen = if (seven) 32 else 11
            var n = 0
            while (n < nameLen && b[p + n] != 0.toByte()) n++
            val name = String(b, p, n, Charsets.ISO_8859_1).trim()
            val type = (if (seven) b[p + 32] else b[p + 11]).toInt().toChar().uppercaseChar()
            val length = if (seven) b[p + 33].toInt() and 0xFF else b[p + 16].toInt() and 0xFF
            val decimals = if (seven) b[p + 34].toInt() and 0xFF else b[p + 17].toInt() and 0xFF
            // character fields longer than 255 keep the high byte of the length in the decimals byte
            val len = if (type == 'C' && !seven && version != 0x30 && version != 0x31 && version != 0x32) length + decimals * 256 else length
            if (type !in "CNFLDIBYTM@+OGPVQW0") return null
            // shown with the field's decimals; very many (QGIS writes 15) as a plain number instead
            fields.add(Field(name, type, offset, len, if (type == 'C' || decimals > 6) 0 else decimals, decimals))
            offset += len
            p += size
        }
        if (fields.isEmpty() || offset > recordLen) return null
        // the file holds the records (an EOF mark or a slightly short last record is fine)
        if (headerLen.toLong() + records * recordLen > b.size.toLong() + recordLen) return null
        return Header(version, records.toInt(), headerLen, recordLen, b[29].toInt() and 0xFF, fields)
    }

    fun looksLikeDbf(b: ByteArray, byName: Boolean): Boolean {
        val h = header(b) ?: return false
        // without the name: the header must also match the file size closely
        if (byName) return true
        val expected = h.headerLen.toLong() + h.records.toLong() * h.recordLen
        return b.size.toLong() in expected..expected + 1 && h.fields.all { f -> f.name.isNotEmpty() && f.name.all { it.code in 0x20..0x7E } }
    }

    /** The table as a workbook, and a note when not everything was read (or null). */
    fun read(b: ByteArray, fileName: String?): Pair<WorkbookData, String?> {
        val h = header(b) ?: throw OdsFormatException("This .dbf file is damaged or of an unknown kind")
        val charset = charset(b, h).first
        val sheetName = fileName?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.isNotBlank() }?.take(31) ?: "Table"
        val sh = SheetData(sheetName)
        val bold = CellLook(bold = true)
        for ((c, f) in h.fields.withIndex()) {
            sh.put(0, c, CellData(Value.Text(f.name), look = bold))
        }
        val maxRows = maxOf(1, MAX_CELLS / h.fields.size)
        var row = 1
        var deleted = 0
        var memo = false
        var cut = false
        val available = ((b.size - h.headerLen) / h.recordLen).coerceAtMost(h.records)
        for (r in 0 until available) {
            val at = h.headerLen + r * h.recordLen
            if (b[at] == 0x1A.toByte()) break
            if (b[at] == '*'.code.toByte()) { deleted++; continue }
            if (row > maxRows) { cut = true; break }
            for ((c, f) in h.fields.withIndex()) {
                if (f.type == 'M' || f.type == 'G' || f.type == 'P' || (f.type == 'B' && h.version != 0x30 && h.version != 0x31 && h.version != 0x32)) {
                    if (!blank(b, at + f.offset, f.length)) memo = true
                    continue
                }
                val d = cell(b, at + f.offset, f, charset, h) ?: continue
                sh.put(row, c, d)
            }
            row++
        }
        // column widths from what is in them (the declared field sizes are often far too big)
        val longest = IntArray(h.fields.size) { h.fields[it].name.length }
        for ((k, d) in sh.cells) {
            val c = SheetData.col(k)
            val n = when (val v = d.value) {
                is Value.Text -> v.s.length
                is Value.Bool -> 5
                is Value.Num -> when {
                    v.kind == NumKind.DATE -> if (v.v % 1.0 == 0.0) 10 else 19
                    d.decimals != null -> String.format(java.util.Locale.ROOT, "%.${d.decimals}f", v.v).length
                    else -> Value.Num(v.v).let { n -> if (n.v % 1.0 == 0.0 && Math.abs(n.v) < 1e15) n.v.toLong().toString().length else n.v.toString().length.coerceAtMost(12) }
                }
                else -> 0
            }
            if (c < longest.size && n > longest[c]) longest[c] = n
        }
        for (c in longest.indices) sh.colWidthsCm[c] = (longest[c] * 0.22 + 0.4).coerceIn(1.2, 8.0)
        val notes = ArrayList<String>()
        if (cut) notes.add("The table has ${h.records - deleted} records; only the first ${row - 1} were read so the phone does not run out of memory.")
        if (memo) notes.add("Memo fields are kept in a separate .dbt / .fpt file and are left empty here.")
        if (deleted > 0) notes.add("$deleted deleted record(s) are not shown.")
        return WorkbookData(mutableListOf(sh)) to notes.joinToString(" ").ifEmpty { null }
    }

    private fun blank(b: ByteArray, at: Int, len: Int): Boolean {
        for (i in at until minOf(at + len, b.size)) if (b[i] != ' '.code.toByte() && b[i] != 0.toByte()) return false
        return true
    }

    private fun cell(b: ByteArray, at: Int, f: Field, cs: Charset, h: Header): CellData? {
        if (at + f.length > b.size) return null
        fun text() = String(b, at, f.length, cs).trimEnd(' ', '\u0000')
        val bb = ByteBuffer.wrap(b, at, f.length).order(ByteOrder.LITTLE_ENDIAN)
        return when (f.type) {
            'C', 'V', 'W', 'Q' -> text().takeIf { it.isNotEmpty() }?.let { CellData(Value.Text(it)) }
            'N', 'F' -> {
                val t = String(b, at, f.length, Charsets.ISO_8859_1).trim(' ', '\u0000')
                if (t.isEmpty() || t.all { it == '*' }) null
                else t.replace(',', '.').toDoubleOrNull()?.let { CellData(Value.Num(it), decimals = f.decimals.takeIf { d -> d > 0 }) }
                    ?: CellData(Value.Text(t))
            }
            'L' -> when (b[at].toInt().toChar().uppercaseChar()) {
                'T', 'Y' -> CellData(Value.Bool(true))
                'F', 'N' -> CellData(Value.Bool(false))
                else -> null
            }
            'D' -> {
                val t = String(b, at, f.length, Charsets.ISO_8859_1).trim(' ', '\u0000')
                if (t.length != 8 || !t.all { it.isDigit() } || t == "00000000") null
                else runCatching { LocalDate.of(t.substring(0, 4).toInt(), t.substring(4, 6).toInt(), t.substring(6, 8).toInt()) }.getOrNull()
                    ?.let { CellData(Value.Num(Dates.toSerial(it), NumKind.DATE)) } ?: CellData(Value.Text(t))
            }
            'I', '+' -> if (f.length >= 4) {
                // dBase 7 stores them big-endian with the sign bit flipped; FoxPro plain little-endian
                val v = if (h.version and 0x07 == 4) ByteBuffer.wrap(b, at, 4).order(ByteOrder.BIG_ENDIAN).getInt(at) xor Int.MIN_VALUE else bb.getInt(at)
                CellData(Value.Num(v.toDouble()))
            } else null
            'B', 'O' -> if (f.length >= 8) {
                val v = if (f.type == 'O') {
                    // dBase 7: big-endian, the sign bit flipped for positives, all bits flipped for negatives
                    val raw = ByteBuffer.wrap(b, at, 8).order(ByteOrder.BIG_ENDIAN).getLong(at)
                    java.lang.Double.longBitsToDouble(if (raw < 0) raw xor Long.MIN_VALUE else raw.inv())
                } else bb.getDouble(at)
                if (v.isNaN() || v.isInfinite()) null else CellData(Value.Num(v), decimals = f.decimals.takeIf { it > 0 })
            } else null
            'Y' -> if (f.length >= 8) CellData(Value.Num(bb.getLong(at) / 10000.0), decimals = 2) else null
            'T', '@' -> if (f.length >= 8) {
                val (day, ms) = if (f.type == '@') {
                    // dBase 7: big-endian, days and milliseconds since 4713 BC, the sign bit flipped
                    val be = ByteBuffer.wrap(b, at, 8).order(ByteOrder.BIG_ENDIAN)
                    (be.getInt(at) xor Int.MIN_VALUE).toLong() to (be.getInt(at + 4) xor Int.MIN_VALUE).toLong()
                } else bb.getInt(at).toLong() to bb.getInt(at + 4).toLong()
                if (day <= 0) null else {
                    val date = LocalDate.ofEpochDay(day - 2440588)
                    CellData(Value.Num(Dates.toSerial(date) + ms / 86_400_000.0, NumKind.DATE))
                }
            } else null
            else -> text().takeIf { it.isNotEmpty() }?.let { CellData(Value.Text(it)) }
        }
    }

    /** The code page from the language driver byte; else UTF-8 when every text field is valid UTF-8, else Windows-1252. */
    /** The second value is false when the table names no code page and has only plain letters, so it could be any. */
    private fun charset(b: ByteArray, h: Header): Pair<Charset, Boolean> {
        val byDriver = when (h.codePage) {
            0x01 -> "IBM437"; 0x02 -> "IBM850"; 0x03, 0x57, 0x58, 0x59 -> "windows-1252"
            0x08, 0x09, 0x0A, 0x0B, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x12, 0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x1B, 0x1C, 0x1D, 0x25, 0x37, 0x40 -> "IBM850"
            0x26, 0x65 -> "IBM866"; 0x64 -> "IBM852"; 0x6A -> "IBM737"; 0x6B -> "IBM857"; 0x66 -> "IBM865"; 0x67 -> "IBM861"
            0x78 -> "Big5"; 0x79 -> "x-windows-949"; 0x7A -> "GBK"; 0x7B -> "Shift_JIS"; 0x7C -> "x-windows-874"; 0x4D -> "GBK"; 0x4E -> "x-windows-949"; 0x4F -> "Big5"
            0xC8 -> "windows-1250"; 0xC9 -> "windows-1251"; 0xCA -> "windows-1254"; 0xCB -> "windows-1253"; 0xCC -> "windows-1257"
            0x7D -> "windows-1255"; 0x7E -> "windows-1256"
            else -> null
        }
        byDriver?.let { name -> runCatching { return Charset.forName(name) to true } }
        // no code page given: try UTF-8 on the text fields (Shapefiles from QGIS are usually UTF-8)
        val strict = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = h.fields.filter { it.type == 'C' }
        val n = minOf(h.records, (b.size - h.headerLen) / h.recordLen, 5000)
        var sure = false
        try {
            for (r in 0 until n) for (f in text) {
                val at = h.headerLen + r * h.recordLen + f.offset
                if (at + f.length <= b.size) {
                    strict.decode(ByteBuffer.wrap(b, at, f.length))
                    for (i in at until at + f.length) if (b[i] < 0) sure = true
                }
            }
        } catch (e: CharacterCodingException) {
            return Charset.forName("windows-1252") to true
        }
        return Charsets.UTF_8 to sure
    }

    // ------------------------------------------------------------------ writing

    /** The table as it was read, kept while it is edited, so saving can change just the edited cells. */
    class Table(val bytes: ByteArray) {
        private val h = header(bytes) ?: throw OdsFormatException("This .dbf file is damaged or of an unknown kind")
        private val cs: Charset
        private val csSure: Boolean
        /** The record shown in each sheet row (row 1 is records[0]): deleted ones are not shown. */
        private val records: IntArray

        init {
            charset(bytes, h).let { cs = it.first; csSure = it.second }
            val maxRows = maxOf(1, MAX_CELLS / h.fields.size)
            val list = ArrayList<Int>()
            for (r in 0 until ((bytes.size - h.headerLen) / h.recordLen).coerceAtMost(h.records)) {
                val flag = bytes[h.headerLen + r * h.recordLen]
                if (flag == 0x1A.toByte() || list.size >= maxRows) break
                if (flag != '*'.code.toByte()) list.add(r)
            }
            records = list.toIntArray()
        }

        private val seven get() = h.version and 0x07 == 4
        private val fox get() = h.version == 0x30 || h.version == 0x31 || h.version == 0x32

        /** Why this table cannot be edited at all, or null. */
        val readOnlyReason: String? = when {
            h.fields.any { it.type == '0' } -> "This Visual FoxPro table marks empty cells in a hidden field the app does not write."
            bytes[15] != 0.toByte() -> "This table is encrypted."
            records.isEmpty() -> "This table has no records, and the app does not add any."
            records.size.toLong() * h.fields.size > MAX_EDIT_CELLS -> "This table has ${records.size} records of ${h.fields.size} fields, too many to edit on a phone."
            else -> null
        }

        /** What was typed, as the cell should hold it: in a text field 007 and 2026-01-02 stay text. */
        fun input(row: Int, col: Int, typed: String): String {
            val f = h.fields.getOrNull(col)
            return if (row == 0 || f == null || f.type != 'C' || typed.isEmpty() || typed.startsWith("'")) typed else "'$typed"
        }

        /** Why [value] cannot go into the cell, or null when it can. */
        fun problem(row: Int, col: Int, value: Value): String? {
            if (row == 0) return "The first row holds the field names. They are not changed."
            if (col >= h.fields.size) return if (blankValue(value)) null else "The table has ${h.fields.size} fields. The app does not add fields to a .dbf."
            if (row > records.size) return if (blankValue(value)) null else "The table ends at row ${records.size + 1}. The app does not add records to a .dbf: in a Shapefile each record belongs to one shape."
            return try { encode(h.fields[col], value); null } catch (e: OdsFormatException) { e.message }
        }

        /** The file with the cells of [sheet] that differ from it; the very same bytes when none does. */
        fun write(sheet: OdsSheet, today: LocalDate = LocalDate.now()): ByteArray {
            readOnlyReason?.let { throw OdsFormatException(it) }
            val out = bytes.copyOf()
            var changed = false
            fun where(row: Int, col: Int) = org.odseditor.core.CellRef.colName(col) + (row + 1)
            for (row in 0 until maxOf(sheet.usedRows, records.size + 1)) for (col in 0 until maxOf(sheet.usedCols, h.fields.size)) {
                val now = sheet.storedValue(row, col).let { v ->
                    // a formula's error is only in the shown text: it must not pass for an empty cell
                    if (blankValue(v) && sheet.formula(row, col) != null) sheet.shown(row, col).first.let { t -> if (t.isBlank()) v else Value.Err(t) } else v
                }
                val f = h.fields.getOrNull(col)
                if (row == 0 && f != null) {
                    if (now != Value.Text(f.name) && !same(Value.Text(f.name), now)) throw OdsFormatException("${where(row, col)}: the field names in the first row cannot be changed. Put back ${f.name}.")
                    continue
                }
                if (f == null || row > records.size) {
                    if (!blankValue(now)) throw OdsFormatException("${where(row, col)}: ${problem(row, col, now)}")
                    continue
                }
                val at = h.headerLen + records[row - 1] * h.recordLen + f.offset
                if (at + f.length > bytes.size) continue
                val old = if (memo(f)) Value.Empty else cell(bytes, at, f, cs, h)?.value ?: Value.Empty
                if (same(old, now)) continue
                val b = try { encode(f, now) } catch (e: OdsFormatException) { throw OdsFormatException("${where(row, col)}: ${e.message}") }
                b.copyInto(out, at)
                changed = true
            }
            if (!changed) return out
            // the date of the last change, in the header
            out[1] = (today.year - 1900).toByte(); out[2] = today.monthValue.toByte(); out[3] = today.dayOfMonth.toByte()
            return out
        }

        private fun memo(f: Field) = f.type == 'M' || f.type == 'G' || f.type == 'P' || (f.type == 'B' && !fox)

        private fun blankValue(v: Value) = v == Value.Empty || (v is Value.Text && v.s.isBlank())

        /** Unchanged: the same after its way through the sheet (spaces at the end, control characters, parts of a second). */
        private fun same(old: Value, now: Value): Boolean {
            if (blankValue(old) && blankValue(now)) return true
            if (old is Value.Num && now is Value.Num) {
                if (old.kind == NumKind.DATE || now.kind == NumKind.DATE) return old.kind == now.kind && Math.abs(old.v - now.v) < 0.6 / 86400
                return old.v == now.v || Math.abs(old.v - now.v) <= Math.abs(old.v) * 1e-14
            }
            if (old is Value.Text && now is Value.Text) return plain(old.s) == plain(now.s)
            return old == now
        }

        private fun plain(s: String) = s.filter { it >= ' ' && it != '\uFFFE' && it != '\uFFFF' }.trimEnd(' ')

        private fun fail(s: String): Nothing = throw OdsFormatException(s)

        /** [v] as the bytes of field [f]; fails with the reason when the field cannot hold it. */
        private fun encode(f: Field, v: Value): ByteArray {
            if (v is Value.Err) fail("the formula gives ${v.code}")
            val empty = blankValue(v)
            fun pad(s: String, right: Boolean): ByteArray = (if (right) s.padStart(f.length) else s.padEnd(f.length)).toByteArray(Charsets.ISO_8859_1)
            fun num(): Double = (v as? Value.Num)?.takeIf { it.kind != NumKind.DATE && it.kind != NumKind.TIME }?.v ?: fail("${f.name} holds numbers only")
            fun le(n: Int, put: (ByteBuffer) -> Unit) = ByteArray(f.length).also { put(ByteBuffer.wrap(it, 0, n).order(ByteOrder.LITTLE_ENDIAN)) }
            fun be(n: Int, put: (ByteBuffer) -> Unit) = ByteArray(f.length).also { put(ByteBuffer.wrap(it, 0, n).order(ByteOrder.BIG_ENDIAN)) }
            if (memo(f)) fail("${f.name} is a memo field, kept in another file the app cannot write")
            return when (f.type) {
                'C' -> {
                    val s = org.odseditor.core.NumberText.show(v)
                    if (s.any { it < ' ' }) fail("${f.name} holds one line of text, without tabs")
                    if (!csSure && s.any { it.code > 126 }) fail("this table does not say which character set it uses, so only plain letters can be saved in ${f.name}")
                    if (!cs.newEncoder().canEncode(s)) fail("${f.name} is stored as ${cs.name()}, which does not have all these characters")
                    val b = s.toByteArray(cs)
                    if (b.size > f.length) fail("${f.name} holds at most ${f.length} characters; this has ${b.size}")
                    ByteArray(f.length) { if (it < b.size) b[it] else ' '.code.toByte() }
                }
                'N', 'F' -> if (empty) pad("", true) else pad(number(f, num()), true)
                'L' -> pad(when {
                    empty -> "?"
                    v is Value.Bool -> if (v.b) "T" else "F"
                    v is Value.Text && v.s.trim().uppercase() in setOf("T", "Y", "YES") -> "T"
                    v is Value.Text && v.s.trim().uppercase() in setOf("F", "N", "NO") -> "F"
                    v is Value.Num && v.kind == NumKind.FLOAT && (v.v == 1.0 || v.v == 0.0) -> if (v.v == 1.0) "T" else "F"
                    else -> fail("${f.name} holds TRUE or FALSE")
                }, false)
                'D' -> if (empty) pad("", false) else {
                    val d = when {
                        v is Value.Num && v.kind == NumKind.DATE -> Dates.toDate(v.v)
                        v is Value.Num && v.kind == NumKind.FLOAT && v.v in 10000101.0..99991231.0 && v.v % 1.0 == 0.0 ->
                            v.v.toInt().let { n -> runCatching { LocalDate.of(n / 10000, n / 100 % 100, n % 100) }.getOrNull() }
                        else -> null
                    } ?: fail("${f.name} holds dates, such as 2026-12-31")
                    if (d.year !in 1..9999) fail("${f.name}: the year must have 4 digits")
                    pad(String.format(java.util.Locale.ROOT, "%04d%02d%02d", d.year, d.monthValue, d.dayOfMonth), false)
                }
                'I' -> {
                    if (empty) fail("${f.name} always holds a whole number; type 0")
                    val d = num()
                    if (d != Math.rint(d) || d < Int.MIN_VALUE || d > Int.MAX_VALUE) fail("${f.name} holds whole numbers up to ${Int.MAX_VALUE}")
                    if (seven) be(4) { it.putInt(d.toInt() xor Int.MIN_VALUE) } else le(4) { it.putInt(d.toInt()) }
                }
                'B' -> { if (empty) fail("${f.name} always holds a number; type 0"); val d = num(); le(8) { it.putDouble(d) } }
                'O' -> {
                    if (empty) fail("${f.name} always holds a number; type 0")
                    val raw = java.lang.Double.doubleToLongBits(num())
                    be(8) { it.putLong(if (raw >= 0) raw xor Long.MIN_VALUE else raw.inv()) }
                }
                'Y' -> {
                    if (empty) fail("${f.name} always holds an amount; type 0")
                    val d = num()
                    if (Math.abs(d) > 9e14) fail("${f.name} cannot hold a number this large")
                    le(8) { it.putLong(Math.round(d * 10000)) }
                }
                '+' -> fail("${f.name} is numbered by the database itself")
                else -> fail("the app does not write fields of the kind \"${f.type}\" (${f.name})")
            }
        }

        /** [d] with the field's decimals, right-sized for it. Very many decimals (QGIS writes 15) may give way to a long whole part. */
        private fun number(f: Field, d: Double): String {
            if (d.isNaN() || d.isInfinite()) fail("${f.name} holds numbers only")
            val exact = java.math.BigDecimal(d.toString())
            fun fixed(n: Int) = exact.setScale(n, java.math.RoundingMode.HALF_UP).let { if (it.signum() == 0) it.abs() else it }.toPlainString()
            for (n in f.rawDecimals downTo minOf(f.rawDecimals, 6)) fixed(n).let { if (it.length <= f.length) return it }
            if (f.type == 'F') {
                val s = String.format(java.util.Locale.ROOT, "%.${minOf(f.rawDecimals, 11)}e", d)
                if (s.length <= f.length) return s
            }
            fail("${f.name} has room for ${f.length} characters" + (if (f.rawDecimals > 0) " with ${f.rawDecimals} decimals" else "") + "; ${fixed(f.rawDecimals)} does not fit")
        }
    }
}
