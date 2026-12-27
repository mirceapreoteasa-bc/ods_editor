package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.odseditor.core.convert.Csv
import org.odseditor.core.convert.DocFormat
import org.odseditor.core.convert.Formats
import org.odseditor.core.convert.Opened
import java.io.File
import java.nio.charset.Charset

/** .csv / .tsv: read into a sheet, saved with only the changed cells written anew. */
class CsvTest {

    private fun open(b: ByteArray, name: String = "t.csv") = Formats.open(b, name)
    private fun open(s: String, name: String = "t.csv") = open(s.toByteArray(), name)
    private fun save(o: Opened, format: DocFormat = o.format) =
        Formats.save(o.sheet, null, format, o.encoding, csv = o.csv.takeIf { format == o.format }).first
    private fun Opened.put(r: Int, c: Int, s: String) = sheet!!.setInput(0, r, c, s, true)
    private fun Opened.v(r: Int, c: Int) = sheet!!.sheets[0].storedValue(r, c)
    private fun text(b: ByteArray, cs: String = "UTF-8") = String(b, Charset.forName(cs))

    private val samples = listOf(
        "name,dbh,date\nfir,32.5,2026-12-01\ncedar,41,2026-12-02\n",
        "a;b;c\r\n1,5;\"x;y\";\r\n2,25;\"he said \"\"hi\"\"\";z\r\n",
        "id\tcode\tnote\n1\t007\t\"two\nlines\"\n2\t0123\t\n",
        "no,final,newline\n1,2,3",
        "ragged,row\n1\n1,2,3,4\n\n\nlast\n",
        " spaced , fields ,\"quoted\" \n\"\",,\n",
        "mixed\r\nline\nends\rhere\r\n",
        "\"quote at end\nof file",
        "",
        "single\n",
    )

    @Test
    fun unchangedFilesAreTheSameBytes() {
        for (s in samples) {
            val b = s.toByteArray()
            assertArrayEquals(b, save(open(b)), "sample: $s")
            assertArrayEquals(b, save(open(b, "t.tsv")), "as tsv: $s")
        }
        // a byte-order mark, UTF-16, Windows-1252
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "ä,ö\n1,2\n".toByteArray()
        assertArrayEquals(bom, save(open(bom)))
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "x\ty\n1\t2\n".toByteArray(Charsets.UTF_16LE)
        assertArrayEquals(utf16, save(open(utf16, "t.tsv")))
        val latin = "Straße;Größe\r\n1;2\r\n".toByteArray(Charset.forName("windows-1252"))
        assertArrayEquals(latin, save(open(latin)))
    }

    @Test
    fun separatorsAreFound() {
        assertEquals(',', open("a,b,c;d\n1,2,3;4\n").csv!!.style.separator)
        assertEquals(';', open("a;b,c\n1;2,5\n3;4,5\n").csv!!.style.separator)
        assertEquals('\t', open("a\tb,c\n1\t2\n").csv!!.style.separator)
        assertEquals('\t', open("one column\n", "t.tsv").csv!!.style.separator)
        assertEquals(',', open("one column\n").csv!!.style.separator)
        // a separator inside quotes does not count
        assertEquals(';', open("\"a,b,c\";d\n\"1,2,3\";4\n").csv!!.style.separator)
    }

    @Test
    fun valuesAndText() {
        val o = open("n,code,date,time,pct,flag,long,neg,sp\n32.5,007,2026-12-31,08:30,5%,TRUE,12345678901234567,-4,  x\n")
        assertEquals(Value.Num(32.5), o.v(1, 0))
        assertEquals(Value.Text("007"), o.v(1, 1))
        assertEquals(NumKind.DATE, (o.v(1, 2) as Value.Num).kind)
        assertEquals(NumKind.TIME, (o.v(1, 3) as Value.Num).kind)
        assertEquals(Value.Num(0.05, NumKind.PERCENT), o.v(1, 4))
        assertEquals(Value.Bool(true), o.v(1, 5))
        assertEquals(Value.Text("12345678901234567"), o.v(1, 6))
        assertEquals(Value.Num(-4.0), o.v(1, 7))
        assertEquals(Value.Text("  x"), o.v(1, 8))
        // decimal commas in a semicolon file
        val e = open("a;b\n3,5;1.234,5\n")
        assertEquals(Value.Num(3.5), e.v(1, 0))
        assertEquals(Value.Text("1.234,5"), e.v(1, 1))
    }

    @Test
    fun quotedFields() {
        val o = open("a,b\n\"x, y\",\"say \"\"hi\"\"\"\n\"two\r\nlines\",end\n")
        assertEquals(Value.Text("x, y"), o.v(1, 0))
        assertEquals(Value.Text("say \"hi\""), o.v(1, 1))
        assertEquals(Value.Text("two\nlines"), o.v(2, 0))
        assertEquals(Value.Text("end"), o.v(2, 1))
        o.put(2, 1, "new, \"text\"")
        assertEquals("a,b\n\"x, y\",\"say \"\"hi\"\"\"\n\"two\r\nlines\",\"new, \"\"text\"\"\"\n", text(save(o)))
    }

    @Test
    fun onlyChangedCellsGetNewText() {
        val s = "id;dbh;note\r\n001;32,50;\"ok\"\r\n002;41,00;\r\n"
        val o = open(s)
        o.put(2, 1, "43.25")
        o.put(2, 2, "checked")
        // 001 and 32,50 keep their text; the new number gets a decimal comma like the rest
        assertEquals("id;dbh;note\r\n001;32,50;\"ok\"\r\n002;43,25;checked\r\n", text(save(o)))
        // a new row and a longer row
        o.put(3, 0, "'003"); o.put(1, 4, "far")
        assertEquals("id;dbh;note\r\n001;32,50;\"ok\";;far\r\n002;43,25;checked\r\n003\r\n", text(save(o)))
    }

    @Test
    fun deletedRowsAreLeftOut() {
        val o = open("a\nb\nc\n")
        o.sheet!!.deleteRows(0, 1, 1)
        assertEquals("a\nc\n", text(save(o)))
    }

    @Test
    fun noFinalNewlineStaysSo() {
        val o = open("a,b\n1,2")
        o.put(1, 1, "3")
        assertEquals("a,b\n1,3", text(save(o)))
        o.put(2, 0, "x")
        assertEquals("a,b\n1,3\nx", text(save(o)))
    }

    @Test
    fun formulasAreSavedAsValues() {
        val o = open("1,2\n")
        o.put(0, 2, "=A1+B1")
        o.put(0, 3, "=1/0")
        assertEquals("1,2,3,#DIV/0!\n", text(save(o)))
    }

    @Test
    fun charactersTheOldSetCannotHoldGiveUtf8() {
        val latin = "a;b\r\n1;2\r\n".toByteArray(Charset.forName("windows-1252"))
        val o = open(latin)
        o.put(1, 1, "Ω")
        val (bytes, enc) = Formats.save(o.sheet, null, DocFormat.CSV, o.encoding, csv = o.csv)
        assertEquals("UTF-8", enc!!.charset)
        assertEquals("a;b\r\n1;Ω\r\n", text(bytes))
    }

    @Test
    fun saveAsFromAnotherSheet() {
        val o = open("x,y\n1,\"a,b\"\n")
        // as .tsv: tabs, no quotes needed for the comma
        assertEquals("x\ty\n1\ta,b\n", text(save(o, DocFormat.TSV)))
        // a new spreadsheet as .csv: the sheet on screen
        val doc = OdsDocument.newSpreadsheet()
        doc.setInput(0, 0, 0, "Hello", true); doc.setInput(0, 0, 1, "2.5", true); doc.setInput(0, 1, 0, "=B1*2", true)
        assertEquals("Hello,2.5\n5\n", text(Formats.save(doc, null, DocFormat.CSV, null).first))
        assertTrue(DocFormat.CSV in DocFormat.saveChoices(sheet = true))
        assertNotNull(Formats.lossNote(DocFormat.CSV))
    }

    @Test
    fun detectedByName() {
        assertEquals(DocFormat.CSV, Formats.detect("a,b\n".toByteArray(), "x.CSV"))
        assertEquals(DocFormat.TSV, Formats.detect("a\tb\n".toByteArray(), "x.tsv"))
        assertEquals(DocFormat.TXT, Formats.detect("a,b\n".toByteArray(), "x.txt"))
        assertNull(open("a,b\n").note)
    }

    @Test
    fun hugeFileKeepsTheUnreadLines() {
        val sb = StringBuilder()
        for (i in 0 until Csv.MAX_CELLS / 4 + 10) sb.append("$i,a,b,c\n")
        val o = open(sb.toString())
        assertNotNull(o.note)
        o.put(0, 1, "changed")
        val out = text(save(o))
        assertEquals(sb.toString().replaceFirst("0,a,", "0,changed,"), out)
    }

    /** CSV_SAMPLES=dir: every .csv / .tsv under it must save byte for byte the same unchanged. */
    @Test
    fun realFiles() {
        val dir = System.getenv("CSV_SAMPLES") ?: return
        var n = 0
        File(dir).walkTopDown().filter { it.isFile && (it.extension.lowercase() in setOf("csv", "tsv")) && it.length() < 20_000_000 }.forEach { f ->
            val b = f.readBytes()
            val o = runCatching { open(b, f.name) }.getOrElse { println("NOT OPENED ${f}: ${it.message}"); return@forEach }
            assertArrayEquals(b, save(o), f.path)
            n++
        }
        println("CSV files saved unchanged: $n")
    }

    /**
     * CSV_LO=dir: writes edited files of every kind there, reads them with LibreOffice (soffice must
     * be on the PATH) and prints every cell LibreOffice reads differently from the app.
     */
    @Test
    fun libreOfficeReadsWhatIsWritten() {
        val dir = File(System.getenv("CSV_LO") ?: return).also { it.mkdirs() }
        class Case(val name: String, val bytes: ByteArray, val filter: String, val edit: (Opened) -> Unit)
        val cases = listOf(
            Case("comma.csv", "name,dbh,date,note\nfir,32.5,2026-12-01,ok\ncedar,41,2026-12-02,\n".toByteArray(), "44,34,76,1,,1033") {
                it.put(1, 3, "has, comma and \"quotes\""); it.put(2, 3, "two\nlines"); it.put(3, 0, "hemlock"); it.put(3, 1, "=B2+B3")
            },
            Case("semicolon.csv", "id;dbh\r\n001;32,5\r\n002;41,25\r\n".toByteArray(Charset.forName("windows-1252")), "59,34,76,1,,1031") {
                it.put(1, 1, "12.75"); it.put(2, 0, "'0007"); it.put(3, 0, "Größe ä")
            },
            Case("latin.csv", "Straße;Höhe\r\nä;1,5\r\n".toByteArray(Charset.forName("windows-1252")), "59,34,1,1,,1031") {
                it.put(1, 0, "Größe ö"); it.put(2, 1, "2,75")
            },
            Case("tabs.tsv", byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "a\tb\n1\t2\n".toByteArray(Charsets.UTF_16LE), "9,34,65535,1,,1033") {
                it.put(1, 1, "Ω tab\there"); it.put(2, 0, "2026-12-31")
            },
        )
        for (c in cases) {
            val o = open(c.bytes, c.name)
            c.edit(o)
            val f = File(dir, c.name)
            f.writeBytes(save(o))
            val p = ProcessBuilder("soffice", "--headless", "--infilter=CSV:${c.filter}", "--convert-to", "ods", "--outdir", dir.path, f.path)
                .redirectErrorStream(true).start()
            p.inputStream.readBytes(); p.waitFor()
            val lo = OdsDocument.load(File(dir, c.name.substringBeforeLast('.') + ".ods").readBytes()).sheets[0]
            val mine = open(f.readBytes(), c.name).sheet!!.sheets[0]
            var bad = 0
            for (r in 0 until maxOf(lo.usedRows, mine.usedRows)) for (col in 0 until maxOf(lo.usedCols, mine.usedCols)) {
                val a = mine.storedValue(r, col); val b = lo.storedValue(r, col)
                if (a != b) { bad++; println("${c.name} ${CellRef.colName(col)}${r + 1}: app $a, LibreOffice $b") }
            }
            println("${c.name}: ${mine.usedRows} rows, $bad cells differ")
        }
    }
}
