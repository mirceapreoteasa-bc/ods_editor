package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.odseditor.core.formula.FormulaException
import org.odseditor.core.formula.Syntax
import java.io.ByteArrayInputStream
import java.time.LocalDateTime
import java.util.zip.ZipInputStream

class OdsDocumentTest {

    private fun reload(doc: OdsDocument) = OdsDocument.load(doc.save())

    private fun entryNames(bytes: ByteArray): List<String> {
        val out = ArrayList<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z -> while (true) out.add((z.nextEntry ?: break).name) }
        return out
    }

    @Test
    fun newDocumentRoundTrip() {
        val doc = OdsDocument.newSpreadsheet()
        doc.setInput(0, 0, 0, "Tree", true)
        doc.setInput(0, 1, 0, "12.5", true)
        doc.setInput(0, 2, 0, "7", true)
        doc.setInput(0, 3, 0, "=SUM(A2:A3)", true)
        doc.setInput(0, 4, 2, "  two  spaces", true)
        val bytes = doc.save()
        assertEquals("mimetype", entryNames(bytes).first())
        val back = OdsDocument.load(bytes)
        val s = back.sheets[0]
        assertEquals("Tree", s.info(0, 0).display)
        assertEquals(Value.Num(12.5), s.storedValue(1, 0))
        assertEquals("19.5", s.info(3, 0).display)
        assertEquals("=SUM(A2:A3)", s.info(3, 0).input)
        assertEquals("of:=SUM([.A2:.A3])", s.formula(3, 0))
        assertEquals("  two  spaces", s.info(4, 2).display)
    }

    @Test
    fun recalcFollowsEdits() {
        val doc = OdsDocument.newSpreadsheet()
        doc.setInput(0, 0, 0, "2", true)
        doc.setInput(0, 0, 1, "=A1*10", true)
        doc.setInput(0, 0, 2, "=B1+1", true)
        assertEquals("21", doc.sheets[0].info(0, 2).display)
        doc.setInput(0, 0, 0, "3", true)
        assertEquals("31", doc.sheets[0].info(0, 2).display)
        // recalculation off: dependants keep their old result
        doc.setInput(0, 0, 0, "4", false)
        assertEquals("31", doc.sheets[0].info(0, 2).display)
        doc.recalculate()
        assertEquals("41", doc.sheets[0].info(0, 2).display)
    }

    @Test
    fun circularReferenceIsAnError() {
        val doc = OdsDocument.newSpreadsheet()
        doc.setInput(0, 0, 0, "=B1", true)
        doc.setInput(0, 0, 1, "=A1", true)
        assertEquals(Errors.CIRC, doc.sheets[0].info(0, 0).display)
    }

    @Test
    fun badFormulaIsRefusedAndCellKept() {
        val doc = OdsDocument.newSpreadsheet()
        doc.setInput(0, 0, 0, "5", true)
        assertThrows(FormulaException::class.java) { doc.setInput(0, 0, 0, "=SUM(A1", true) }
        assertEquals("5", doc.sheets[0].info(0, 0).display)
    }

    @Test
    fun editingInsideRepeatedRowsSplitsThem() {
        val doc = OdsDocument.newSpreadsheet()
        // template: one row element repeated 100 times, one cell repeated 26 times
        doc.setInput(0, 50, 10, "x", true)
        doc.setInput(0, 150, 30, "far", true)
        val back = reload(doc)
        val s = back.sheets[0]
        assertEquals("x", s.info(50, 10).display)
        assertEquals("far", s.info(150, 30).display)
        assertEquals("", s.info(49, 10).display)
        assertEquals("", s.info(50, 9).display)
        assertEquals(151, s.usedRows)
        assertEquals(31, s.usedCols)
        assertTrue(s.colTotal >= 31)
    }

    @Test
    fun formattingCreatesSharedStyles() {
        val doc = OdsDocument.newSpreadsheet()
        doc.setInput(0, 0, 0, "a", true)
        doc.format(0, CellRange(0, 0, 2, 2), StyleChange.Bold(true))
        doc.format(0, CellRange(0, 0, 0, 0), StyleChange.TextColor(0xFF0000))
        doc.format(0, CellRange(1, 1, 1, 1), StyleChange.Background(0xFFFF00))
        doc.format(0, CellRange(2, 2, 2, 2), StyleChange.FontName("Liberation Serif"))
        doc.format(0, CellRange(2, 2, 2, 2), StyleChange.FontSize(14f))
        val back = reload(doc)
        val s = back.sheets[0]
        val a1 = back.styles.look(s.cellStyleName(0, 0))
        assertTrue(a1.bold)
        assertEquals(0xFF0000, a1.color)
        assertEquals(0xFFFF00, back.styles.look(s.cellStyleName(1, 1)).background)
        assertTrue(back.styles.look(s.cellStyleName(1, 1)).bold)
        val c3 = back.styles.look(s.cellStyleName(2, 2))
        assertEquals("Liberation Serif", c3.fontName)
        assertEquals(14f, c3.fontSizePt!!, 0.01f)
        // the 9 bold cells share one style
        assertEquals(s.cellStyleName(0, 1), s.cellStyleName(2, 0))
    }

    @Test
    fun crossSheetAndLookup() {
        val doc = OdsDocument.newSpreadsheet()
        val s2 = doc.addSheet("Species list")
        doc.setInput(s2, 0, 0, "Fd", true); doc.setInput(s2, 0, 1, "Douglas-fir", true)
        doc.setInput(s2, 1, 0, "Cw", true); doc.setInput(s2, 1, 1, "Western redcedar", true)
        doc.setInput(0, 0, 0, "Cw", true)
        doc.setInput(0, 0, 1, "=VLOOKUP(A1,'Species list'!A1:B2,2,FALSE)", true)
        assertEquals("Western redcedar", doc.sheets[0].info(0, 1).display)
        assertEquals("of:=VLOOKUP([.A1];[$'Species list'.A1:.B2];2;FALSE())".replace("FALSE()", "FALSE"), doc.sheets[0].formula(0, 1))
        val back = reload(doc)
        assertEquals("=VLOOKUP(A1,'Species list'!A1:B2,2,FALSE)", back.sheets[0].info(0, 1).input)
    }

    @Test
    fun typedValues() {
        assertEquals(Value.Num(0.25, NumKind.PERCENT), OdsSheet.parseInput("25%"))
        assertEquals(NumKind.DATE, (OdsSheet.parseInput("2026-12-10") as Value.Num).kind)
        assertEquals(Value.Bool(true), OdsSheet.parseInput("true"))
        assertEquals(Value.Text("007"), OdsSheet.parseInput("'007"))
        assertEquals(Value.Text("Fd 12"), OdsSheet.parseInput("Fd 12"))
        val doc = OdsDocument.newSpreadsheet()
        doc.now = { LocalDateTime.of(2026, 12, 10, 9, 0) }
        doc.setInput(0, 0, 0, "2026-12-01", true)
        doc.setInput(0, 0, 1, "=A1+9", true)
        doc.setInput(0, 0, 2, "=TODAY()-A1", true)
        val back = reload(doc)
        assertEquals("2026-12-10", back.sheets[0].info(0, 1).display)
        assertEquals("9", back.sheets[0].info(0, 2).display)
    }

    @Test
    fun odfConversion() {
        assertEquals("=SUM(A1:B3,Sheet2!C1)", Syntax.odfToUser("of:=SUM([.A1:.B3];[\$Sheet2.C1])"))
        assertEquals("='My sheet'!\$A\$1*2", Syntax.odfToUser("of:=[\$'My sheet'.\$A\$1]*2"))
        assertEquals("=CONCAT(A1,\"a;b\")", Syntax.odfToUser("of:=COM.MICROSOFT.CONCAT([.A1];\"a;b\")"))
        assertEquals("of:=COM.MICROSOFT.CONCAT([.A1];\"a;b\")", Syntax.userToOdf("=CONCAT(A1,\"a;b\")"))
        assertEquals("of:=SUM([.A:.A])", Syntax.userToOdf("=SUM(A:A)"))
        assertEquals("=B2+\$A\$1+C\$1", Syntax.shift("=A1+\$A\$1+B\$1", 1, 1))
        assertEquals("=#REF!", Syntax.shift("=A1", -1, 0))
    }

    @Test
    fun functions() {
        val doc = OdsDocument.newSpreadsheet()
        val vals = listOf("3", "1", "4", "1", "5", "9", "2", "6")
        vals.forEachIndexed { i, v -> doc.setInput(0, i, 0, v, false) }
        doc.setInput(0, 0, 1, "Douglas fir", false)
        fun f(x: String): String { doc.setInput(0, 20, 5, x, true); return doc.sheets[0].info(20, 5).display }
        assertEquals("31", f("=SUM(A1:A8)"))
        assertEquals("3.875", f("=AVERAGE(A:A)"))
        assertEquals("5", f("=COUNTIF(A1:A8,\">2\")"))
        assertEquals("3.5", f("=MEDIAN(A1:A8)"))
        assertEquals("9", f("=LARGE(A1:A8,1)"))
        assertEquals("DOUGLAS", f("=UPPER(LEFT(B1,7))"))
        assertEquals("Douglas-fir", f("=SUBSTITUTE(B1,\" \",\"-\")"))
        assertEquals("big", f("=IF(SUM(A1:A8)>30,\"big\",\"small\")"))
        assertEquals("0", f("=IFERROR(1/0,0)"))
        assertEquals("#DIV/0!", f("=1/0"))
        assertEquals("3", f("=MATCH(4,A1:A8,0)"))
        assertEquals("5", f("=INDEX(A1:A8,5)"))
        assertEquals("3.14", f("=ROUND(PI(),2)"))
        assertEquals("4", f("=-2^2"))
        assertEquals("12.50", f("=TEXT(12.5,\"0.00\")"))
        assertEquals("2026-12-10", f("=TEXT(DATE(2026,12,10),\"yyyy-mm-dd\")"))
        assertEquals("TRUE", f("=AND(A1>1,A3=4)"))
        assertEquals("1,234.50", f("=FIXED(1234.5,2)"))
    }

    @Test
    fun unknownFunctionKeepsStoredResult() {
        // a LibreOffice file with a function we do not compute keeps its saved value
        val doc = OdsDocument.newSpreadsheet()
        doc.setInput(0, 0, 0, "=SUM(1,2)", true)
        val el = doc.sheets[0].cellElement(0, 0)!!
        el.setAttributeNS(Ns.TABLE, "table:formula", "of:=BESSELJ(1;2)")
        doc.recalculate()
        assertEquals("3", doc.sheets[0].info(0, 0).display)
    }

    @Test
    fun odtIsRefusedWithPlainMessage() {
        val zip = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(zip).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("mimetype")); z.write(OdsDocument.MIME_ODT.toByteArray()); z.closeEntry()
        }
        val e = assertThrows(OdsFormatException::class.java) { OdsDocument.load(zip.toByteArray()) }
        assertNotNull(e.message)
        assertTrue(e.message!!.contains(".odt"))
    }
}
