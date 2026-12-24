package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.odseditor.core.convert.DocFormat
import org.odseditor.core.convert.Formats
import org.odseditor.core.convert.Opened
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/** .dbf saved by changing only the edited cells, .rst saved from its source text. */
class SaveInPlaceTest {

    private class F(val name: String, val type: Char, val len: Int, val dec: Int = 0)

    private fun dbf(fields: List<F>, records: List<List<ByteArray>>, version: Int = 3, codePage: Int = 0x57, deleted: Set<Int> = emptySet()): ByteArray {
        val seven = version and 7 == 4
        val headerLen = (if (seven) 68 + 48 * fields.size else 32 + 32 * fields.size) + 1
        val recLen = 1 + fields.sumOf { it.len }
        val out = ByteArrayOutputStream()
        val h = ByteBuffer.allocate(if (seven) 68 else 32).order(ByteOrder.LITTLE_ENDIAN)
        h.put(0, version.toByte()); h.put(1, 100); h.put(2, 1); h.put(3, 2)
        h.putInt(4, records.size); h.putShort(8, headerLen.toShort()); h.putShort(10, recLen.toShort()); h.put(29, codePage.toByte())
        out.write(h.array())
        for (f in fields) {
            val d = ByteArray(if (seven) 48 else 32)
            f.name.toByteArray().copyInto(d)
            val at = if (seven) 32 else 11
            d[at] = f.type.code.toByte(); d[if (seven) 33 else 16] = f.len.toByte(); d[if (seven) 34 else 17] = f.dec.toByte()
            out.write(d)
        }
        out.write(0x0D)
        for ((k, r) in records.withIndex()) {
            out.write(if (k in deleted) '*'.code else ' '.code)
            for ((i, f) in fields.withIndex()) out.write(r[i].copyOf(f.len).also { b -> if (f.type in "CNFLD") for (j in r[i].size until f.len) b[j] = ' '.code.toByte() })
        }
        out.write(0x1A)
        return out.toByteArray()
    }

    private val fields = listOf(F("NAME", 'C', 10), F("HEIGHT", 'N', 6, 2), F("OK", 'L', 1), F("SEEN", 'D', 8), F("LONG", 'N', 24, 15), F("AREA", 'F', 19, 11))
    private fun rec(vararg s: String) = s.map { it.toByteArray(Charset.forName("windows-1252")) }
    private val trees = dbf(fields, listOf(
        rec("Fir", " 31.25", "T", "20261212", "       1.500000000000000", "  1.23400000000e+003"),
        rec("Gone", "  1.00", "?", "", "", ""),
        rec("Cèdre", "******", "F", "", "", ""),
        rec("", "", "?", "", "", ""),
    ), deleted = setOf(1))

    private fun open(b: ByteArray) = Formats.open(b, "trees.dbf")
    private fun save(o: Opened) = Formats.save(o.sheet, null, DocFormat.DBF, null, dbf = o.dbf).first
    private fun Opened.put(r: Int, c: Int, s: String) = sheet!!.setInput(0, r, c, dbf!!.input(r, c, s), false)
    /** The bytes of record [r], field [c] in the file. */
    private fun raw(b: ByteArray, r: Int, c: Int): String {
        val at = 32 + 32 * fields.size + 1 + r * (1 + fields.sumOf { it.len }) + 1 + fields.take(c).sumOf { it.len }
        return String(b, at, fields[c].len, Charset.forName("windows-1252"))
    }

    @Test
    fun unchangedTableIsTheSameFile() = assertArrayEquals(trees, save(open(trees)))

    @Test
    fun onlyEditedCellsChange() {
        val o = open(trees)
        o.put(2, 0, "Cèdre 007")      // row 2 is the third record: the deleted one is not shown
        o.put(1, 1, "7.128")
        o.put(3, 2, "true")
        o.put(3, 3, "2026-12-23")
        o.put(3, 4, "123456789.5")    // 15 decimals do not fit any more
        o.put(1, 5, "-2.5")
        val b = save(o)
        assertEquals("Cèdre 007 ", raw(b, 2, 0))
        assertEquals("  7.13", raw(b, 0, 1))
        assertEquals("T", raw(b, 3, 2))
        assertEquals("20261223", raw(b, 3, 3))
        assertEquals("123456789.50000000000000", raw(b, 3, 4))
        assertEquals("     -2.50000000000", raw(b, 0, 5))
        assertEquals(trees.size, b.size)
        // all else as it was: the overflow stars, the deleted record, the other cells
        assertEquals("******", raw(b, 2, 1))
        val sizes = listOf(2 to 0, 0 to 1, 3 to 2, 3 to 3, 3 to 4, 0 to 5).sumOf { (_, c) -> fields[c].len }
        assertTrue(trees.indices.count { it > 3 && trees[it] != b[it] } <= sizes)
        val today = java.time.LocalDate.now()
        assertEquals(listOf(today.year - 1900, today.monthValue, today.dayOfMonth), b.slice(1..3).map { it.toInt() and 0xFF })
        // opened again: the new values, and saving that changes nothing
        val again = open(b)
        assertEquals("Cèdre 007", again.sheet!!.sheets[0].info(2, 0).input)
        assertArrayEquals(b, save(again))
        // saved a second time from the same document
        o.put(1, 0, "")
        val c = Formats.save(o.sheet, null, DocFormat.DBF, null, dbf = open(b).dbf).first
        assertEquals("          ", raw(c, 0, 0))
        assertEquals("  7.13", raw(c, 0, 1))
    }

    @Test
    fun textFieldsKeepWhatWasTyped() {
        for (s in listOf("007", "2026-01-02", "TRUE", "50%", "=A1", "1e5")) {
            val o = open(trees)
            o.put(1, 0, s)
            assertEquals(s, raw(save(o), 0, 0).trim())
        }
    }

    @Test
    fun whatDoesNotFitIsRefused() {
        fun refused(r: Int, c: Int, s: String, part: String) {
            val o = open(trees)
            val why = o.dbf!!.problem(r, c, OdsSheet.parseInput(o.dbf!!.input(r, c, s)))
            assertNotNull(why, s); assertTrue(why!!.contains(part), why)
            o.put(r, c, s)
            val e = assertThrows(OdsFormatException::class.java) { save(o) }
            assertTrue(e.message!!.startsWith(CellRef.colName(c) + (r + 1) + ":"), e.message)
            assertTrue(o.sheet!!.modified)
        }
        refused(1, 0, "Western red cedar", "at most 10")
        refused(1, 0, "Δ", "windows-1252")
        refused(1, 1, "tall", "numbers only")
        refused(1, 1, "2026-01-02", "numbers only")
        refused(1, 1, "12345.5", "does not fit")
        refused(1, 2, "maybe", "TRUE or FALSE")
        refused(1, 3, "yesterday", "dates")
        refused(0, 0, "SPECIES", "field names")
        refused(4, 0, "New tree", "does not add records")
        refused(1, 6, "x", "does not add fields")
        assertNull(open(trees).dbf!!.problem(1, 1, Value.Num(3.0)))
        // a table that names no character set and has plain letters only
        val o = open(dbf(listOf(F("A", 'C', 5)), listOf(rec("x")), codePage = 0))
        assertTrue(o.dbf!!.problem(1, 0, Value.Text("é"))!!.contains("character set"))
    }

    @Test
    fun formulaIsSavedAsItsValue() {
        val o = open(trees)
        o.put(3, 1, "=B2*2")
        o.sheet!!.recalculate()
        assertEquals(" 62.50", raw(save(o), 3, 1))
        o.put(3, 1, "=1/0")
        o.sheet!!.recalculate()
        assertThrows(OdsFormatException::class.java) { save(o) }
    }

    /** The binary fields of FoxPro and dBase 7: written, then read back. */
    @Test
    fun binaryFields() {
        val fox = open(dbf(listOf(F("I", 'I', 4), F("B", 'B', 8, 3), F("Y", 'Y', 8, 4)), listOf(List(3) { ByteArray(0) }), version = 0x30))
        fox.put(1, 0, "-7"); fox.put(1, 1, "2.125"); fox.put(1, 2, "19.99")
        val a = open(save(fox)).sheet!!.sheets[0]
        assertEquals(listOf(-7.0, 2.125, 19.99), (0..2).map { (a.info(1, it).value as Value.Num).v })
        val seven = open(dbf(listOf(F("I", 'I', 4), F("O", 'O', 8), F("O2", 'O', 8)), listOf(List(3) { ByteArray(0) }), version = 4))
        seven.put(1, 0, "-7"); seven.put(1, 1, "2.125"); seven.put(1, 2, "-0.5")
        val b = open(save(seven)).sheet!!.sheets[0]
        assertEquals(listOf(-7.0, 2.125, -0.5), (0..2).map { (b.info(1, it).value as Value.Num).v })
        assertNotNull(open(dbf(listOf(F("A", 'C', 5), F("_NullFlags", '0', 1)), listOf(List(2) { ByteArray(0) }), version = 0x30)).dbf!!.readOnlyReason)
    }

    @Test
    fun hugeTableIsNotEdited() {
        val many = List(5_001) { List(20) { ByteArray(0) } }
        assertTrue(open(dbf(List(20) { F("F$it", 'C', 1) }, many)).dbf!!.readOnlyReason!!.contains("too many"))
        assertNull(open(dbf(List(20) { F("F$it", 'C', 1) }, many.drop(1))).dbf!!.readOnlyReason)
    }

    @Test
    fun saveAsOffersThemOnlyAsCopies() {
        assertFalse(DocFormat.DBF in DocFormat.saveChoices(true, DocFormat.ODS))
        assertTrue(DocFormat.DBF in DocFormat.saveChoices(true, DocFormat.DBF))
        assertFalse(DocFormat.RST in DocFormat.saveChoices(false, DocFormat.ODT))
        assertTrue(DocFormat.RST in DocFormat.saveChoices(false, DocFormat.RST))
    }

    /** DBF_LIST=file with one path a line: each must save the same unchanged; with DBF_OUT=dir, some are saved edited too. */
    @Test
    fun realTables() {
        val list = System.getenv("DBF_LIST")?.let { File(it).readLines() } ?: return
        val outDir = System.getenv("DBF_OUT")?.let { File(it) }
        var same = 0; var closed = 0; var edited = 0
        val bad = ArrayList<String>()
        for (p in list) {
            val bytes = File(p).readBytes()
            val o = try { Formats.open(bytes, p) } catch (e: Throwable) { closed++; if (closed <= 15) println("not opened: $p: ${e.message}"); continue }
            if (o.dbf == null || o.dbf!!.readOnlyReason != null) { closed++; if (closed <= 15) println("read only: $p: ${o.dbf?.readOnlyReason}"); continue }
            val b = try { save(o) } catch (e: Throwable) { bad.add("$p: ${e.message}"); continue }
            if (b.contentEquals(bytes)) same++ else bad.add("$p: changed")
            if (outDir == null || bytes.size > 3_000_000) continue
            // every field of the last record gets a new value
            val sh = o.sheet!!.sheets[0]; val r = sh.usedRows - 1
            if (r < 1) continue
            val log = StringBuilder()
            for (c in 0 until sh.usedCols) {
                val old = sh.info(r, c).value
                val v = when (old) { is Value.Num -> if (old.kind == NumKind.DATE) "2026-12-23" else if (old.v == 1.0) "2" else "1"; is Value.Text -> "Zz"; else -> continue }
                if (o.dbf!!.problem(r, c, OdsSheet.parseInput(o.dbf!!.input(r, c, v))) != null) continue
                o.put(r, c, v)
                log.append(sh.info(0, c).display).append('\t').append(v).append('\n')
            }
            if (log.isEmpty()) continue
            val n = edited++
            File(outDir, "$n.dbf").writeBytes(save(o)); File(outDir, "$n.txt").writeText("$p\n${r - 1}\n$log")
        }
        println("tables: ${list.size}, same: $same, not editable: $closed, edited copies: $edited, bad: ${bad.size}")
        bad.take(30).forEach { println("BAD $it") }
        assertTrue(bad.isEmpty())
    }

    // ------------------------------------------------------------------ reStructuredText

    private val rst = "Title\n=====\n\n.. _anchor: https://example.com\n\nSee :ref:`x` and |sub| [1]_.\n\n.. a comment\n\n  quoted\ttab  \n\n* one"

    private fun saveRst(o: Opened, text: OdtDocument, source: Boolean) =
        String(Formats.save(null, text, DocFormat.RST, o.encoding, original = o.original, source = source).first)

    @Test
    fun rstIsEditedAsItsSource() {
        for (t in listOf(rst, rst + "\n", rst.replace("\n", "\r\n"), rst + "\n\n")) {
            val o = Formats.open(t.toByteArray(), "a.rst")
            assertEquals(t, saveRst(o, o.text!!, source = false))          // shown formatted, not edited
            val src = Formats.rstSource(o.original!!)
            assertEquals(t, saveRst(o, src, source = true))
            val p = src.paragraphs.first { src.text(it).startsWith("See") }
            src.setRuns(p, listOf(TextRun("See :ref:`y` and |sub| [1]_.", TextLook())))
            assertEquals(t.replace(":ref:`x`", ":ref:`y`"), saveRst(o, src, source = true))
            assertEquals(t.replace(":ref:`x`", ":ref:`y`").replace("\r\n", "\n").trimEnd('\n'), Formats.sourceText(src).trimEnd('\n'))
        }
    }

    /** TEXT_LIST=file with one path a line: each .rst must keep its bytes when saved from its source text. */
    @Test
    fun realRstFiles() {
        val list = System.getenv("TEXT_LIST")?.let { File(it).readLines() } ?: return
        var n = 0
        for (p in list) {
            val bytes = File(p).readBytes()
            val o = Formats.open(bytes, p)
            if (o.format != DocFormat.RST) { println("${o.format}: $p"); continue }
            val b = Formats.save(null, Formats.rstSource(o.original!!), DocFormat.RST, o.encoding, original = o.original, source = true).first
            assertArrayEquals(bytes, b, p); n++
        }
        println("rst files the same: $n of ${list.size}")
    }

    @Test
    fun textWithoutLastLineEndKeepsItSo() {
        for (t in listOf("a\nb", "a\nb\n", "a", "")) {
            val o = Formats.open(t.toByteArray(), "a.txt")
            assertEquals(t, String(Formats.save(null, o.text, DocFormat.TXT, o.encoding).first))
        }
    }
}
