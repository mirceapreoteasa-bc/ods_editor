package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class SheetLayoutTest {
    private fun reload(d: OdsDocument) = OdsDocument.load(d.save())

    @Test
    fun columnWidthAndRowHeight() {
        val d = OdsDocument.newSpreadsheet()
        d.setInput(0, 0, 0, "a", true); d.setInput(0, 0, 5, "f", true)
        d.setColumnWidth(0, 1, 2, 4.5)
        d.setRowHeight(0, 3, 3, 1.2)
        val b = reload(d)
        val s = b.sheets[0]
        fun w(c: Int) = b.styles.columnWidthCm(s.columnStyleName(c))
        assertEquals(4.5, w(1)!!, 0.001); assertEquals(4.5, w(2)!!, 0.001)
        assertTrue(w(0) == null || kotlin.math.abs(w(0)!! - 4.5) > 0.01)
        assertTrue(w(3) == null || kotlin.math.abs(w(3)!! - 4.5) > 0.01)
        assertEquals(1.2, b.styles.rowHeightCm(s.rowStyleName(3))!!, 0.001)
        assertEquals("f", s.info(0, 5).display)
        // the same width again reuses the style
        d.setColumnWidth(0, 7, 7, 4.5)
        assertEquals(s.columnStyleName(1), reload(d).sheets[0].columnStyleName(7))
        d.undo()
        assertTrue(reload(d).sheets[0].columnStyleName(7) != s.columnStyleName(1))
    }

    @Test
    fun wrapText() {
        val d = OdsDocument.newSpreadsheet()
        d.setInput(0, 0, 0, "a long text", true)
        d.format(0, CellRange(0, 0, 0, 0), StyleChange.Wrap(true))
        val b = reload(d)
        assertTrue(b.styles.look(b.sheets[0].cellStyleName(0, 0)).wrap)
        d.format(0, CellRange(0, 0, 0, 0), StyleChange.Wrap(false))
        assertTrue(!reload(d).let { it.styles.look(it.sheets[0].cellStyleName(0, 0)).wrap })
    }

    @Test
    fun renameAndDeleteSheets() {
        val d = OdsDocument.newSpreadsheet()
        val s2 = d.addSheet("Data")
        d.setInput(s2, 0, 0, "5", true)
        d.setInput(0, 0, 0, "=Data!A1*2", true)
        d.setInput(0, 1, 0, "=SUM(Data!A1:A3)", true)
        assertEquals("There is already a sheet called Data", d.sheetNameProblem("data"))
        assertNotNull(d.sheetNameProblem("a/b"))
        d.renameSheet(s2, "My plots")
        val b = reload(d)
        assertEquals("My plots", b.sheets[1].name)
        assertEquals("='My plots'!A1*2", b.sheets[0].info(0, 0).input)
        assertEquals("10", b.sheets[0].info(0, 0).display)
        assertThrows<IllegalArgumentException> { d.renameSheet(1, d.sheets[0].name) }
        d.deleteSheet(1)
        assertEquals(1, d.sheets.size)
        assertEquals("=#REF!*2", d.sheets[0].info(0, 0).input)
        assertThrows<IllegalArgumentException> { d.deleteSheet(0) }
        d.undo()
        assertEquals(2, d.sheets.size)
        assertEquals("='My plots'!A1*2", d.sheets[0].info(0, 0).input)
    }

    @Test
    fun mergedCellsAreFound() {
        val d = OdsDocument.newSpreadsheet()
        d.setInput(0, 1, 1, "big", true)
        val el = d.sheets[0].ensureCell(1, 1)
        Xml.setAttr(el, Ns.TABLE, "number-columns-spanned", "3")
        Xml.setAttr(el, Ns.TABLE, "number-rows-spanned", "2")
        val b = reload(d)
        assertEquals(listOf(CellRange(1, 1, 2, 3)), b.sheets[0].merges)
        assertEquals(CellRange(1, 1, 2, 3), b.sheets[0].mergeAt(2, 3))
        assertNull(b.sheets[0].mergeAt(0, 0))
    }
}
