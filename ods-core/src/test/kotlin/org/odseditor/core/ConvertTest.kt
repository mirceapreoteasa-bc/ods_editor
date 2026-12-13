package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.odseditor.core.convert.Block
import org.odseditor.core.convert.CellData
import org.odseditor.core.convert.Doc
import org.odseditor.core.convert.DocFormat
import org.odseditor.core.convert.Docx
import org.odseditor.core.convert.Extract
import org.odseditor.core.convert.Formats
import org.odseditor.core.convert.OdfBuild
import org.odseditor.core.convert.ParaData
import org.odseditor.core.convert.PictureData
import org.odseditor.core.convert.PlainText
import org.odseditor.core.convert.RunData
import org.odseditor.core.convert.SheetData
import org.odseditor.core.convert.TableCellData
import org.odseditor.core.convert.TableData
import org.odseditor.core.convert.TextDocData
import org.odseditor.core.convert.TextEncoding
import org.odseditor.core.convert.WorkbookData
import org.odseditor.core.convert.Xls
import org.odseditor.core.convert.Xlsx

class ConvertTest {

    // ------------------------------------------------------------------ spreadsheets

    private fun workbook(): WorkbookData {
        val a = SheetData("Data")
        a.put(0, 0, CellData(Value.Text("Name"), look = CellLook(bold = true, background = 0xFFFF00, borderBottom = true)))
        a.put(0, 1, CellData(Value.Text("Height")))
        a.put(1, 0, CellData(Value.Text("Fir")))
        a.put(1, 1, CellData(Value.Num(31.25), decimals = 2))
        a.put(2, 0, CellData(Value.Text("Cedar")))
        a.put(2, 1, CellData(Value.Num(28.0), look = CellLook(italic = true, color = 0xC00000, fontSizePt = 14f)))
        a.put(3, 1, CellData(Value.Num(59.25), formula = "=SUM(B2:B3)"))
        a.put(4, 1, CellData(Value.Num(Dates.toSerial(java.time.LocalDate.of(2026, 12, 12)), NumKind.DATE)))
        a.put(5, 1, CellData(Value.Num(0.25, NumKind.PERCENT), decimals = 0))
        a.put(6, 0, CellData(Value.Bool(true)))
        a.put(6, 1, CellData(Value.Text("Fir"), formula = "=IF(B2>B3,A2,A3)"))
        a.put(7, 1, CellData(Value.Num(62.5), formula = "=Other!A1*2"))
        a.put(8, 0, CellData(Value.Text("merged"), look = CellLook(align = Align.CENTER)))
        a.merges.add(intArrayOf(8, 0, 8, 1))
        a.colWidthsCm[0] = 4.0
        a.rowHeightsCm[0] = 1.0
        val b = SheetData("Other")
        b.put(0, 0, CellData(Value.Num(31.25)))
        b.put(1, 0, CellData(Value.Text("line one\nline two"), look = CellLook(wrap = true)))
        return WorkbookData(mutableListOf(a, b))
    }

    private fun checkWorkbook(wb: WorkbookData, formulas: Boolean = true) {
        assertEquals(listOf("Data", "Other"), wb.sheets.map { it.name })
        val a = wb.sheets[0]
        assertEquals(Value.Text("Name"), a.get(0, 0)!!.value)
        assertTrue(a.get(0, 0)!!.look.bold)
        assertEquals(0xFFFF00, a.get(0, 0)!!.look.background)
        assertTrue(a.get(0, 0)!!.look.borderBottom)
        assertEquals(31.25, (a.get(1, 1)!!.value as Value.Num).v, 1e-9)
        assertEquals(2, a.get(1, 1)!!.decimals)
        val cedar = a.get(2, 1)!!.look
        assertTrue(cedar.italic)
        assertEquals(0xC00000, cedar.color)
        assertEquals(14f, cedar.fontSizePt)
        if (formulas) {
            assertEquals("=SUM(B2:B3)", a.get(3, 1)!!.formula)
            assertEquals("=IF(B2>B3,A2,A3)", a.get(6, 1)!!.formula)
            assertEquals("=Other!A1*2", a.get(7, 1)!!.formula)
        }
        assertEquals(59.25, (a.get(3, 1)!!.value as Value.Num).v, 1e-9)
        assertEquals(Value.Text("Fir"), a.get(6, 1)!!.value)
        assertEquals(NumKind.DATE, (a.get(4, 1)!!.value as Value.Num).kind)
        assertEquals(NumKind.PERCENT, (a.get(5, 1)!!.value as Value.Num).kind)
        assertEquals(Value.Bool(true), a.get(6, 0)!!.value)
        assertEquals(Align.CENTER, a.get(8, 0)!!.look.align)
        assertEquals(listOf(8, 0, 8, 1), a.merges.single().toList())
        assertEquals(4.0, a.colWidthsCm[0]!!, 0.05)
        assertEquals(1.0, a.rowHeightsCm[0]!!, 0.02)
        assertEquals(Value.Text("line one\nline two"), wb.sheets[1].get(1, 0)!!.value)
        assertTrue(wb.sheets[1].get(1, 0)!!.look.wrap)
    }

    @Test
    fun xlsxRoundTrip() = checkWorkbook(Xlsx.read(Xlsx.write(workbook())))

    @Test
    fun xlsRoundTrip() = checkWorkbook(Xls.read(Xls.write(workbook())))

    @Test
    fun odsRoundTripThroughTheEditor() {
        val doc = OdsDocument.load(OdfBuild.ods(workbook()))
        assertEquals("=SUM(B2:B3)", doc.sheets[0].info(3, 1).input)
        checkWorkbook(Extract.workbook(doc))
        // the editor recalculates a formula that came from another format
        doc.setInput(0, 1, 1, "40", recalcAll = true)
        assertEquals(Value.Num(68.0), doc.sheets[0].storedValue(3, 1))
    }

    /** Dates, date-times and times in a built .ods carry a data style, so LibreOffice shows 2026-12-12. */
    @Test
    fun builtOdsHasDateStyles() {
        val wb = WorkbookData()
        val sh = SheetData("S")
        val day = Dates.toSerial(java.time.LocalDate.of(2026, 12, 12))
        sh.put(0, 0, CellData(Value.Num(day, NumKind.DATE)))
        sh.put(1, 0, CellData(Value.Num(day + 0.5, NumKind.DATE)))
        sh.put(2, 0, CellData(Value.Num(1.25, NumKind.TIME)))
        wb.sheets.add(sh)
        val bytes = OdfBuild.ods(wb)
        val content = OdfPackage.read(bytes)["content.xml"]!!.toString(Charsets.UTF_8)
        assertEquals(2, Regex("<number:date-style ").findAll(content).count())
        assertEquals(1, Regex("<number:time-style ").findAll(content).count())
        System.getenv("CONVERT_OUT")?.let { java.io.File(it, "dates.ods").writeBytes(bytes) }
        val doc = OdsDocument.load(bytes)
        assertEquals("2026-12-12", doc.sheets[0].shown(0, 0).first)
        assertEquals("2026-12-12 12:00:00", doc.sheets[0].shown(1, 0).first)
        assertEquals("06:00:00", doc.sheets[0].shown(2, 0).first)
    }

    /** LibreOffice's .xls: text results stored as 0, IFERROR stored as a NAME + user-function call. */
    @Test
    fun xlsFromLibreOfficeShowsTextResults() {
        val f = java.io.File("../docs/test-files/formulas.xls")
        val o = Formats.open(f.readBytes(), f.name)
        val sh = o.sheet!!.sheets[0]
        assertEquals("of:=IFERROR(1/0;\"div0\")", sh.formula(9, 2))
        assertEquals("neg", sh.shown(3, 2).first)
        assertEquals("a-b", sh.shown(5, 2).first)
        assertEquals("430.25!", sh.shown(8, 2).first)
        assertEquals("div0", sh.shown(9, 2).first)
        assertEquals("20", sh.shown(1, 2).first)
        assertTrue(!o.sheet.modified)
    }

    @Test
    fun xlsRefusesTooManyColumns() {
        val s = SheetData("Wide")
        s.put(0, 300, CellData(Value.Num(1.0)))
        assertThrows(OdsFormatException::class.java) { Xls.write(WorkbookData(mutableListOf(s))) }
    }

    @Test
    fun xlsLongStringsSplitOverContinueRecords() {
        val s = SheetData("S")
        val long = (1..6000).joinToString("") { ('a' + it % 26).toString() }
        for (r in 0 until 40) s.put(r, 0, CellData(Value.Text("$r-$long")))
        s.put(40, 0, CellData(Value.Text("ăîșțâ €")))
        val back = Xls.read(Xls.write(WorkbookData(mutableListOf(s)))).sheets[0]
        for (r in 0 until 40) assertEquals(Value.Text("$r-$long"), back.get(r, 0)!!.value)
        assertEquals(Value.Text("ăîșțâ €"), back.get(40, 0)!!.value)
    }

    // ------------------------------------------------------------------ text documents

    private val png = ByteArray(0).let {
        // a 1 x 1 PNG
        java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")
    }

    private fun textDoc(): TextDocData {
        val base = TextLook(sizePt = 12f)
        val blocks = listOf<Block>(
            ParaData(listOf(RunData("Report", base)), ParaKind.TITLE, ParaAlign.CENTER),
            ParaData(listOf(RunData("Plot 053", base)), ParaKind.H1),
            ParaData(listOf(RunData("Bold ", base.copy(bold = true)), RunData("italic ", base.copy(italic = true)), RunData("red", base.copy(color = 0xFF0000, underline = true)),
                RunData(" big", base.copy(sizePt = 18f)), RunData(" link", base, "https://example.org/a"))),
            ParaData(listOf(RunData("Right side", base)), align = ParaAlign.END),
            ParaData(listOf(RunData("first", base)), list = ListKind.BULLET),
            ParaData(listOf(RunData("deeper", base)), list = ListKind.BULLET, listLevel = 2),
            ParaData(listOf(RunData("one", base)), list = ListKind.NUMBER),
            ParaData(listOf(RunData("two", base)), list = ListKind.NUMBER),
            TableData(
                listOf(
                    listOf(0 to TableCellData(listOf(ParaData(listOf(RunData("A1", base)))), colSpan = 2), 2 to TableCellData(listOf(ParaData(listOf(RunData("C1", base)))), rowSpan = 2, background = 0xCCFFCC)),
                    listOf(0 to TableCellData(listOf(ParaData(listOf(RunData("A2", base))))), 1 to TableCellData(listOf(ParaData(listOf(RunData("B2", base)))))),
                ),
                3, listOf(1f, 1f, 2f),
            ),
            ParaData(listOf(RunData("Tab\there, line\nbreak", base))),
            ParaData(listOf(RunData("", base, picture = PictureData(png, "image/png", 3.0, 3.0)))),
            ParaData(listOf(RunData("Diacritics: ăîșțâ", base))),
        )
        return TextDocData(blocks, 12f, "Liberation Serif")
    }

    private fun paras(bs: List<Block>): List<ParaData> = bs.flatMap { b ->
        when (b) {
            is ParaData -> listOf(b)
            is TableData -> b.rows.flatMap { r -> r.flatMap { paras(it.second.blocks) } }
        }
    }

    private fun checkText(td: TextDocData, pictures: Boolean, lists: Boolean = true, links: Boolean = true) {
        val ps = paras(td.blocks).filter { it.text.isNotEmpty() || it.runs.any { r -> r.picture != null } }
        val texts = ps.map { it.text.removePrefix("•\t").replace(Regex("^\\d+\\.\\t"), "") }
        assertEquals("Report", texts[0])
        assertEquals(ParaKind.TITLE, ps[0].kind)
        assertEquals(ParaKind.H1, ps[1].kind)
        val runs = ps[2].runs
        assertEquals("Bold italic red big link", ps[2].text)
        assertTrue(runs.first { it.text.startsWith("Bold") }.look.bold)
        assertTrue(runs.first { it.text.startsWith("italic") }.look.italic)
        val red = runs.first { it.text.contains("red") }.look
        assertEquals(0xFF0000, red.color)
        assertTrue(red.underline)
        assertEquals(18f, runs.first { it.text.contains("big") }.look.sizePt)
        if (links) assertEquals("https://example.org/a", runs.first { it.text.contains("link") }.link)
        assertEquals(ParaAlign.END, ps[3].align)
        if (lists) {
            assertEquals(ListKind.BULLET, ps[4].list)
            assertEquals(2, ps[5].listLevel)
            assertEquals(ListKind.NUMBER, ps[6].list)
        }
        val table = td.blocks.filterIsInstance<TableData>().single()
        assertEquals(3, table.cols)
        assertEquals(2, table.rows[0].first().second.colSpan)
        val c1 = table.rows[0].first { it.first == 2 }.second
        assertEquals(2, c1.rowSpan)
        assertEquals(0xCCFFCC, c1.background)
        assertEquals(listOf("A2", "B2"), table.rows[1].map { (it.second.blocks.single() as ParaData).text })
        assertTrue(texts.contains("Tab\there, line\nbreak"))
        assertTrue(texts.contains("Diacritics: ăîșțâ"))
        val pic = ps.flatMap { it.runs }.firstOrNull { it.picture != null }
        if (pictures) { assertNotNull(pic); assertArrayEquals(png, pic!!.picture!!.bytes); assertEquals(3.0, pic.picture!!.widthCm, 0.05) }
    }

    @Test
    fun docxRoundTrip() = checkText(Docx.read(Docx.write(textDoc())), pictures = true)

    @Test
    fun docRoundTrip() {
        val back = Doc.read(Doc.write(textDoc()))
        checkText(back, pictures = false, lists = false, links = false)
        assertTrue(paras(back.blocks).any { it.text == "[picture]" })
    }

    @Test
    fun odtRoundTripThroughTheEditor() {
        val doc = OdtDocument.load(OdfBuild.odt(textDoc()))
        assertEquals("Report", doc.text(doc.paragraphs[0]))
        assertEquals(ParaKind.H1, doc.paragraphKind(doc.paragraphs[1]))
        assertEquals(ListKind.NUMBER, doc.listKind(doc.paragraphs.first { doc.text(it) == "one" }))
        checkText(Extract.text(doc), pictures = true)
    }

    // ------------------------------------------------------------------ plain text

    @Test
    fun plainTextKeepsEncodingAndLineEndings() {
        val crlf = "v5.1.1 6/8/26\r\n3\r\n053\r\n\r\nH\r\n".toByteArray()
        val opened = Formats.open(crlf, "053.dat")
        assertEquals(DocFormat.DAT, opened.format)
        assertEquals("\r\n", opened.encoding!!.newline)
        assertEquals(listOf("v5.1.1 6/8/26", "3", "053", "", "H"), opened.text!!.paragraphs.map { opened.text!!.text(it) })
        assertThrows(OdsFormatException::class.java) { Formats.save(null, opened.text, DocFormat.DAT, opened.encoding) }
        val (asTxt, _) = Formats.save(null, opened.text, DocFormat.TXT, opened.encoding)
        assertArrayEquals(crlf, asTxt)

        val latin = "café\nnaïve\n".toByteArray(charset("windows-1252"))
        val (text, enc) = PlainText.decode(latin)
        assertEquals("café\nnaïve\n", text)
        assertEquals("windows-1252", enc.charset)
        assertArrayEquals(latin, PlainText.encode(PlainText.fromDoc(PlainText.toDoc(text)), enc))
        // a character the old set cannot hold switches the file to UTF-8
        val d = OdtDocument.load(OdfBuild.odt(PlainText.toDoc("ș")))
        val (bytes, used) = Formats.save(null, d, DocFormat.TXT, enc)
        assertEquals("UTF-8", used!!.charset)
        assertEquals("ș\n", String(bytes, Charsets.UTF_8))

        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "x\n".toByteArray()
        val (_, e2) = PlainText.decode(bom)
        assertTrue(e2.bom)
        assertArrayEquals(bom, PlainText.encode("x", e2))
    }

    @Test
    fun detectsFormatsByContent() {
        assertEquals(DocFormat.XLSX, Formats.detect(Xlsx.write(workbook()), "renamed.bin"))
        assertEquals(DocFormat.XLS, Formats.detect(Xls.write(workbook()), "x"))
        assertEquals(DocFormat.DOCX, Formats.detect(Docx.write(textDoc()), null))
        assertEquals(DocFormat.DOC, Formats.detect(Doc.write(textDoc()), "a.doc"))
        assertEquals(DocFormat.ODS, Formats.detect(OdfBuild.ods(workbook()), "a.ods"))
        assertEquals(DocFormat.TXT, Formats.detect("hello".toByteArray(), "notes"))
        assertThrows(OdsFormatException::class.java) { Formats.detect(byteArrayOf(0, 1, 2, 3, 0, 0, 7), "x.bin") }
        assertNull(Formats.lossNote(DocFormat.ODS))
    }

    @Test
    fun saveInEveryFormatFromTheEditor() {
        val sheet = OdsDocument.load(OdfBuild.ods(workbook()))
        for (f in DocFormat.saveChoices(sheet = true)) {
            val (bytes, _) = Formats.save(sheet, null, f, null, markSaved = false)
            val back = Formats.open(bytes, "x.${f.ext}")
            assertEquals(f, back.format)
            assertEquals(59.25, (back.sheet!!.sheets[0].storedValue(3, 1) as Value.Num).v, 1e-9, f.name)
        }
        val text = OdtDocument.load(OdfBuild.odt(textDoc()))
        for (f in DocFormat.saveChoices(sheet = false)) {
            val (bytes, _) = Formats.save(null, text, f, null, markSaved = false)
            val back = Formats.open(bytes, "x.${f.ext}")
            assertTrue(back.text!!.paragraphs.any { back.text!!.text(it).contains("Diacritics: ăîșțâ") }, f.name)
        }
    }

    /** Converts every file in CONVERT_SAMPLES into every format, into CONVERT_OUT, for checking with LibreOffice. */
    @Test
    fun realFiles() {
        val dir = System.getenv("CONVERT_SAMPLES")?.let { java.io.File(it) } ?: return
        val out = java.io.File(System.getenv("CONVERT_OUT") ?: return).apply { mkdirs() }
        for (f in dir.listFiles()!!.filter { it.isFile }.sortedBy { it.name }) {
            val opened = try { Formats.open(f.readBytes(), f.name) } catch (e: OdsFormatException) { println("${f.name}: ${e.message}"); continue }
            val n = opened.sheet?.sheets?.sumOf { it.usedRows } ?: opened.text!!.paragraphs.size
            println("${f.name}: ${opened.format} ${if (opened.sheet != null) "$n rows" else "$n paragraphs"}")
            for (fmt in DocFormat.saveChoices(opened.sheet != null)) {
                val (bytes, _) = Formats.save(opened.sheet, opened.text, fmt, opened.encoding, markSaved = false)
                java.io.File(out, f.name.substringBeforeLast('.') + "_" + f.extension + "." + fmt.ext).writeBytes(bytes)
            }
        }
    }
}
