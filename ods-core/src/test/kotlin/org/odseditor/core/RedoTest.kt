package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RedoTest {
    @Test
    fun sheetUndoRedo() {
        val d = OdsDocument.newSpreadsheet()
        d.setInput(0, 0, 0, "1", true)
        d.setInput(0, 0, 0, "2", true)
        d.setInput(0, 1, 0, "=A1*10", true)
        assertNull(d.redoLabel)
        d.undo(); d.undo()
        assertEquals("1", d.sheets[0].info(0, 0).display)
        assertEquals("", d.sheets[0].info(1, 0).display)
        d.redo()
        assertEquals("2", d.sheets[0].info(0, 0).display)
        d.redo()
        assertEquals("20", d.sheets[0].info(1, 0).display)
        assertNull(d.redo())
        // undo, then a new change: redo is forgotten
        d.undo()
        d.setInput(0, 2, 0, "x", true)
        assertNull(d.redoLabel)
        assertNull(d.redo())
        // undo still walks all the way back
        d.undo(); d.undo(); d.undo()
        assertEquals("", d.sheets[0].info(0, 0).display)
        assertEquals("", d.sheets[0].info(2, 0).display)
    }

    @Test
    fun textUndoRedo() {
        val d = OdtDocument.newText()
        val p = d.paragraphs[0]
        d.setRuns(p, listOf(TextRun("one", d.paragraphLook(p))))
        d.insertAfter(d.paragraphs[0], listOf(TextRun("two", d.paragraphLook(p))))
        d.undo()
        assertEquals(listOf("one"), d.paragraphs.map { d.text(it) })
        assertEquals(d.redoLabel != null, true)
        d.redo()
        assertEquals(listOf("one", "two"), d.paragraphs.map { d.text(it) })
        d.undo(); d.undo()
        assertEquals(listOf(""), d.paragraphs.map { d.text(it) })
        d.redo(); d.redo()
        assertEquals(listOf("one", "two"), d.paragraphs.map { d.text(it) })
        val back = OdtDocument.load(d.save())
        assertEquals(listOf("one", "two"), back.paragraphs.map { back.text(it) })
    }
}
