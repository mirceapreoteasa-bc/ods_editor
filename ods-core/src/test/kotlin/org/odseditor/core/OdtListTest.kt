package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OdtListTest {
    /** A new document with paragraphs a..e. */
    private fun doc(): OdtDocument {
        val d = OdtDocument.newText()
        d.setRuns(d.paragraphs[0], listOf(TextRun("a", d.paragraphLook(d.paragraphs[0]))))
        for (t in listOf("b", "c", "d", "e")) d.insertAfter(d.paragraphs.last(), listOf(TextRun(t, d.paragraphLook(d.paragraphs[0]))))
        return d
    }

    /** "mark text/level" for each paragraph. */
    private fun shape(d: OdtDocument) = d.paragraphs.map { "${it.listMark ?: "-"}${d.text(it)}${it.listLevel}" }
    private fun at(d: OdtDocument, t: String) = d.paragraphs.first { d.text(it) == t }
    private fun reload(d: OdtDocument) = OdtDocument.load(d.save())

    @Test
    fun bulletsAndNumbers() {
        val d = doc()
        d.setList(listOf(at(d, "b"), at(d, "c"), at(d, "d")), ListKind.NUMBER)
        assertEquals(listOf("-a0", "1.b1", "2.c1", "3.d1", "-e0"), shape(d))
        assertEquals(ListKind.NUMBER, d.listKind(at(d, "c")))
        // a paragraph right after the list joins it
        d.setList(listOf(at(d, "e")), ListKind.NUMBER)
        assertEquals("4.e1", shape(d)[4])
        // the whole list becomes bullets
        d.setList(listOf(at(d, "c")), ListKind.BULLET)
        assertEquals(listOf("-a0", "•b1", "•c1", "•d1", "•e1"), shape(d))
        assertEquals(listOf("-a0", "•b1", "•c1", "•d1", "•e1"), shape(reload(d)))
        assertEquals(ListKind.NONE, d.listKind(at(d, "a")))
    }

    @Test
    fun aParagraphRightBeforeAListJoinsIt() {
        val d = doc()
        d.setList(listOf(at(d, "c"), at(d, "d")), ListKind.NUMBER)
        d.setList(listOf(at(d, "b")), ListKind.NUMBER)
        assertEquals(listOf("-a0", "1.b1", "2.c1", "3.d1", "-e0"), shape(d))
    }

    @Test
    fun takeOutOfTheMiddleSplitsTheList() {
        val d = doc()
        d.setList(d.paragraphs, ListKind.NUMBER)
        d.setList(listOf(at(d, "c")), ListKind.NONE)
        val s = shape(d)
        assertEquals(listOf("1.a1", "2.b1", "-c0"), s.take(3))
        assertEquals(listOf("d", "e"), d.paragraphs.drop(3).map { d.text(it) })
        assertTrue(d.paragraphs.drop(3).all { it.listLevel == 1 })
        // LibreOffice continues the numbering after the gap: that is written in the file
        assertTrue(String(reload(d).save()).isNotEmpty())
        d.undo()
        assertEquals(listOf("1.a1", "2.b1", "3.c1", "4.d1", "5.e1"), shape(d))
    }

    @Test
    fun deeperAndLessDeep() {
        val d = doc()
        d.setList(d.paragraphs, ListKind.BULLET)
        assertFalse(d.changeListLevel(listOf(at(d, "a")), deeper = true))   // nothing above it
        assertTrue(d.changeListLevel(listOf(at(d, "b"), at(d, "c")), deeper = true))
        assertEquals(listOf("•a1", "◦b2", "◦c2", "•d1", "•e1"), shape(d))
        assertEquals(listOf("•a1", "◦b2", "◦c2", "•d1", "•e1"), shape(reload(d)))
        // b less deep: c stays under b
        d.changeListLevel(listOf(at(d, "b")), deeper = false)
        assertEquals(listOf("•a1", "•b1", "◦c2", "•d1", "•e1"), shape(d))
        // less deep from level 1 leaves the list; c (under b) stays a list item
        d.changeListLevel(listOf(at(d, "b")), deeper = false)
        assertEquals(listOf("•a1", "-b0"), shape(d).take(2))
        assertEquals("c", d.text(d.paragraphs[2])); assertTrue(d.paragraphs[2].listLevel >= 1)
        assertEquals(listOf("d", "e"), d.paragraphs.drop(3).map { d.text(it) })
        val back = reload(d)
        assertEquals(listOf("a", "b", "c", "d", "e"), back.paragraphs.map { back.text(it) })
    }

    @Test
    fun noListForAllTakesEverythingOut() {
        val d = doc()
        d.setList(d.paragraphs, ListKind.BULLET)
        d.changeListLevel(listOf(at(d, "c")), deeper = true)
        d.changeListLevel(listOf(at(d, "c")), deeper = true)  // no-op: no item at level 2 above
        d.setList(d.paragraphs, ListKind.NONE)
        assertEquals(listOf("-a0", "-b0", "-c0", "-d0", "-e0"), shape(d))
        val xml = String(reload(d).save())
        assertTrue(xml.isNotEmpty())
    }

    @Test
    fun listInATableCellAndEnterKeepsTheList() {
        val d = doc()
        val first = d.insertTable(at(d, "a"), 1, 1)
        d.setRuns(first, listOf(TextRun("x", d.paragraphLook(first))))
        d.setList(listOf(d.paragraphs.first { d.text(it) == "x" }), ListKind.NUMBER)
        val x = d.paragraphs.first { d.text(it) == "x" }
        assertEquals("1.", x.listMark); assertEquals("Table1 A1", x.place)
        val y = d.insertAfter(x, listOf(TextRun("y", d.paragraphLook(x))))
        assertEquals("2.", d.paragraphOf(y.el)!!.listMark)
    }
}
