package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class InsertTest {
    private fun reload(d: OdsDocument) = OdsDocument.load(d.save())

    @Test
    fun insertRowsMovesCellsAndFormulas() {
        val d = OdsDocument.newSpreadsheet()
        val other = d.addSheet("Other")
        for (r in 0..3) d.setInput(0, r, 0, "${r + 1}", true)       // A1..A4 = 1..4
        d.setInput(0, 0, 1, "=SUM(A1:A4)", true)                    // B1
        d.setInput(0, 1, 1, "=A4*\$A\$3", true)                     // B2
        d.setInput(other, 0, 0, "=Sheet1!A3+1", true)
        d.setInput(other, 1, 0, "=A3", true)                         // own sheet: must not move
        d.insertRows(0, 2, 2)                                        // two rows above row 3
        val b = reload(d)
        val s = b.sheets[0]
        assertEquals("2", s.info(1, 0).display)
        assertEquals("", s.info(2, 0).display)
        assertEquals("", s.info(3, 0).display)
        assertEquals("3", s.info(4, 0).display)
        assertEquals("4", s.info(5, 0).display)
        assertEquals("=SUM(A1:A6)", s.info(0, 1).input)
        assertEquals("=A6*\$A\$5", s.info(1, 1).input)
        assertEquals("=Sheet1!A5+1", b.sheets[1].info(0, 0).input)
        assertEquals("=A3", b.sheets[1].info(1, 0).input)
        b.recalculate()
        assertEquals("10", s.info(0, 1).display)
        assertEquals("4", b.sheets[1].info(0, 0).display)
        assertEquals(s.rowTotal, OdsDocument.newSpreadsheet().sheets[0].rowTotal) // padding shortened, size unchanged
    }

    @Test
    fun insertColumnsMovesCellsAndFormulas() {
        val d = OdsDocument.newSpreadsheet()
        d.setInput(0, 0, 0, "a", true); d.setInput(0, 0, 1, "5", true); d.setInput(0, 0, 2, "=B1*2", true)
        d.setInput(0, 5, 3, "far", true)
        d.format(0, CellRange(0, 1, 0, 1), StyleChange.Bold(true))
        d.insertColumns(0, 1, 1)                                     // new column B
        val s = reload(d).sheets[0]
        assertEquals("a", s.info(0, 0).display)
        assertEquals("", s.info(0, 1).display)
        assertEquals("5", s.info(0, 2).display)
        assertEquals("=C1*2", s.info(0, 3).input)
        assertEquals("far", s.info(5, 4).display)
        assertEquals(true, s.doc.styles.look(s.cellStyleName(0, 2)).bold)
        assertEquals(26, s.colTotal)
    }
}
