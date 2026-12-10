package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.odseditor.core.formula.FormulaException
import org.junit.jupiter.api.assertThrows

class UndoDeleteTest {
    private fun reload(d: OdsDocument) = OdsDocument.load(d.save())

    @Test
    fun deleteRowsFixesFormulas() {
        val d = OdsDocument.newSpreadsheet()
        for (r in 0..5) d.setInput(0, r, 0, "${r + 1}", true)       // A1..A6 = 1..6
        d.setInput(0, 0, 2, "=SUM(A1:A6)", true)                    // C1
        d.setInput(0, 1, 2, "=A3", true)                            // C2 -> deleted cell
        d.setInput(0, 4, 2, "=A6*2", true)                          // C5
        d.setInput(0, 5, 2, "=SUM(A3:A4)", true)                    // C6: range fully deleted
        d.deleteRows(0, 2, 2)                                       // rows 3-4 go
        val s = reload(d).sheets[0]
        assertEquals(listOf("1", "2", "5", "6"), (0..3).map { s.info(it, 0).display })
        assertEquals("=SUM(A1:A4)", s.info(0, 2).input)
        assertEquals("=#REF!", s.info(1, 2).input)
        assertEquals("=A4*2", s.info(2, 2).input)
        assertEquals("12", s.info(2, 2).display)
        assertEquals("=SUM(#REF!)", s.info(3, 2).input)
        assertEquals(OdsDocument.newSpreadsheet().sheets[0].rowTotal, s.rowTotal)
    }

    @Test
    fun deleteColumns() {
        val d = OdsDocument.newSpreadsheet()
        d.setInput(0, 0, 0, "a", true); d.setInput(0, 0, 1, "b", true); d.setInput(0, 0, 2, "3", true)
        d.setInput(0, 0, 3, "=C1+1", true); d.setInput(0, 1, 3, "=SUM(A1:C1)", true)
        d.deleteColumns(0, 1, 1)                                    // column B goes
        val s = reload(d).sheets[0]
        assertEquals("a", s.info(0, 0).display)
        assertEquals("3", s.info(0, 1).display)
        assertEquals("=B1+1", s.info(0, 2).input)
        assertEquals("=SUM(A1:B1)", s.info(1, 2).input)
        assertEquals("4", s.info(0, 2).display)
        assertEquals(26, s.colTotal)
    }

    @Test
    fun undoTakesBackEachStep() {
        val d = OdsDocument.newSpreadsheet()
        d.setInput(0, 0, 0, "1", true)
        d.setInput(0, 1, 0, "=A1*10", true)
        d.format(0, CellRange(0, 0, 0, 0), StyleChange.Bold(true))
        d.insertRows(0, 0, 1)
        assertEquals("=A2*10", d.sheets[0].info(2, 0).input)
        assertEquals("Insert row", d.undo())
        assertEquals("=A1*10", d.sheets[0].info(1, 0).input)
        assertEquals(true, d.styles.look(d.sheets[0].cellStyleName(0, 0)).bold)
        assertEquals("Formatting", d.undo())
        assertEquals(false, d.styles.look(d.sheets[0].cellStyleName(0, 0)).bold)
        // a refused formula is not an undo step
        assertThrows<FormulaException> { d.setInput(0, 5, 5, "=SUM(", true) }
        d.batch("Paste") { d.setInput(0, 3, 0, "x", true); d.setInput(0, 4, 0, "y", true) }
        assertEquals("Paste", d.undo())
        assertEquals("", d.sheets[0].info(3, 0).display)
        assertEquals("10", d.sheets[0].info(1, 0).display)
        assertEquals("Typing in A2", d.undo())
        assertEquals("", d.sheets[0].info(1, 0).display)
        assertEquals("Typing in A1", d.undo())
        assertNull(d.undo())
        // still a good file after undo
        assertEquals("", reload(d).sheets[0].info(0, 0).display)
    }
}
