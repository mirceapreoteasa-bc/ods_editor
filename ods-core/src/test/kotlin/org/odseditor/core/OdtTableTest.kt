package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OdtTableTest {
    private val ns = "xmlns:office=\"${Ns.OFFICE}\" xmlns:style=\"${Ns.STYLE}\" xmlns:text=\"${Ns.TEXT}\" xmlns:table=\"${Ns.TABLE}\" xmlns:fo=\"${Ns.FO}\""

    private fun doc(table: String, autoStyles: String = ""): OdtDocument {
        val content = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content $ns>$autoStyles<office:body><office:text><text:p>before</text:p>$table<text:p>after</text:p></office:text></office:body></office:document-content>"""
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("mimetype")); z.write(OdfPackage.MIME_ODT.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("content.xml")); z.write(content.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("styles.xml")); z.write("<office:document-styles $ns><office:styles/></office:document-styles>".toByteArray()); z.closeEntry()
        }
        return OdtDocument.load(out.toByteArray())
    }

    private fun cell(t: String, style: String = "c") = "<table:table-cell table:style-name=\"$style\" office:value-type=\"string\"><text:p text:style-name=\"TC\">$t</text:p></table:table-cell>"
    private val simple = "<table:table table:name=\"T\"><table:table-column table:style-name=\"T.A\"/><table:table-column table:style-name=\"T.B\"/>" +
        "<table:table-row>${cell("a1")}${cell("b1")}</table:table-row><table:table-row>${cell("a2")}${cell("b2")}</table:table-row></table:table>"

    /** "place=text" of every paragraph in the table, in reading order. */
    private fun cells(d: OdtDocument) = d.paragraphs.filter { it.place != null }.joinToString(" ") { "${it.place!!.substringAfter(' ')}=${d.text(it)}" }

    private fun reload(d: OdtDocument) = OdtDocument.load(d.save())
    private fun xml(d: OdtDocument) = String(d.save().let { b ->
        java.util.zip.ZipInputStream(b.inputStream()).use { z -> while (true) { val e = z.nextEntry!!; if (e.name == "content.xml") return@let z.readBytes() } ; ByteArray(0) }
    })

    private fun at(d: OdtDocument, text: String) = d.paragraphs.first { d.text(it) == text }

    @Test
    fun insertRowsAndColumns() {
        val d = doc(simple)
        val n = d.insertTableRow(at(d, "a1"), below = true)!!
        assertEquals("A2", n.place!!.substringAfter(' '))
        assertEquals("A1=a1 B1=b1 A2= B2= A3=a2 B3=b2", cells(d))
        val c = d.insertTableColumn(at(d, "b2"), right = false)!!
        assertEquals("B3", c.place!!.substringAfter(' '))
        assertEquals("A1=a1 B1= C1=b1 A2= B2= C2= A3=a2 B3= C3=b2", cells(d))
        val x = xml(d)
        assertEquals(3, Regex("<table:table-column ").findAll(x).count())
        // new cells copy the neighbour's cell style and paragraph style
        assertTrue(Regex("<table:table-cell [^>]*table:style-name=\"c\"[^>]*><text:p text:style-name=\"TC\"/></table:table-cell>").containsMatchIn(x), x)
        val back = reload(d)
        assertEquals(cells(d), cells(back))
        assertEquals("row 3 of 3, column 3 of 3", back.tableInfo(at(back, "b2")))
    }

    @Test
    fun deleteAndUndo() {
        val d = doc(simple)
        assertTrue(d.deleteTableRow(at(d, "a1")))
        assertEquals("A1=a2 B1=b2", cells(d))
        assertTrue(d.deleteTableColumn(at(d, "a2")))
        assertEquals("A1=b2", cells(d))
        assertFalse(d.deleteTableColumn(at(d, "b2")))  // the last column stays
        assertFalse(d.deleteTableRow(at(d, "b2")))     // the last row stays
        assertEquals("Delete column", d.undo())
        assertEquals("Delete row", d.undo())
        assertEquals("A1=a1 B1=b1 A2=a2 B2=b2", cells(d))
        assertEquals(listOf("before", "a1", "b1", "a2", "b2", "after"), d.paragraphs.map { d.text(it) })
    }

    // A1 spans two columns; A2 spans two rows (rows 2-3)
    private val merged = "<table:table table:name=\"M\"><table:table-column table:number-columns-repeated=\"3\"/>" +
        "<table:table-row><table:table-cell table:number-columns-spanned=\"2\"><text:p>wide</text:p></table:table-cell><table:covered-table-cell/>${cell("c1")}</table:table-row>" +
        "<table:table-row><table:table-cell table:number-rows-spanned=\"2\"><text:p>tall</text:p></table:table-cell>${cell("b2")}${cell("c2")}</table:table-row>" +
        "<table:table-row><table:covered-table-cell/>${cell("b3")}${cell("c3")}</table:table-row></table:table>"

    @Test
    fun mergedCellsGrowWhenSomethingGoesInside() {
        val d = doc(merged)
        d.insertTableRow(at(d, "b2"), below = true)      // lands inside "tall"
        var x = xml(d)
        assertTrue(x.contains("number-rows-spanned=\"3\""), x)
        d.insertTableColumn(at(d, "wide"), right = false) // left of A: not inside anything
        d.insertTableColumn(at(d, "b2"), right = true)    // between C and D... after b2's column (C)
        x = xml(d)
        assertTrue(x.contains("number-columns-spanned=\"2\""), x)
        val back = reload(d)
        // every row is 5 positions wide
        val rows = Regex("<table:table-row>(.*?)</table:table-row>").findAll(xml(back)).map { r ->
            Regex("<table:(covered-)?table-cell").findAll(r.groupValues[1]).count()
        }.toList()
        assertEquals(listOf(5, 5, 5, 5), rows)
    }

    @Test
    fun insertColumnInsideAMergedCell() {
        val d = doc(merged)
        d.insertTableColumn(at(d, "c1"), right = false) // between B and C: not inside "wide" (A-B)
        assertTrue(xml(d).contains("number-columns-spanned=\"2\""))
        val d2 = doc(merged)
        d2.insertTableColumn(at(d2, "b2"), right = false) // between A and B: inside "wide"
        assertTrue(xml(d2).contains("number-columns-spanned=\"3\""), xml(d2))
    }

    @Test
    fun deletingTheRowWhereAMergedCellStartsMovesItDown() {
        val d = doc(merged)
        assertTrue(d.deleteTableRow(at(d, "b2")))
        assertEquals("A1=wide C1=c1 A2=tall B2=b3 C2=c3", cells(d))
        val x = xml(d)
        assertFalse(x.contains("number-rows-spanned"), x)
        assertTrue(d.deleteTableColumn(at(d, "b3")))
        assertEquals("A1=wide B1=c1 A2=tall B2=c3", cells(d))
        assertFalse(xml(d).contains("number-columns-spanned"))
    }

    @Test
    fun repeatedCellsAreSplitOnlyWhenChanged() {
        val t = "<table:table table:name=\"R\"><table:table-column table:number-columns-repeated=\"3\"/>" +
            "<table:table-row>${cell("x")}<table:table-cell table:number-columns-repeated=\"2\"><text:p/></table:table-cell></table:table-row></table:table>"
        val d = doc(t)
        val before = xml(d)
        assertEquals("row 1 of 1, column 1 of 3", d.tableInfo(at(d, "x")))
        assertEquals(before, xml(d))   // asking changed nothing
        d.insertTableColumn(at(d, "x"), right = true)
        val after = xml(d)
        assertEquals(4, Regex("<table:table-column").findAll(after).count())
        assertEquals(4, Regex("<table:table-cell").findAll(after).count())
    }

    @Test
    fun shapeForDrawing() {
        val t = "<table:table table:name=\"M\"><table:table-column table:style-name=\"M.A\"/><table:table-column table:number-columns-repeated=\"2\"/>" +
            merged.substringAfter("<table:table-column table:number-columns-repeated=\"3\"/>")
        val styles = "<office:automatic-styles><style:style style:name=\"M.A\" style:family=\"table-column\"><style:table-column-properties style:rel-column-width=\"2000*\"/></style:style>" +
            "<style:style style:name=\"c\" style:family=\"table-cell\"><style:table-cell-properties fo:background-color=\"#ffff00\"/></style:style></office:automatic-styles>"
        val d = doc(t, styles)
        val tall = at(d, "tall")
        assertEquals(1, tall.cells.size)
        assertEquals(1, tall.cells[0].row); assertEquals(0, tall.cells[0].col)
        assertEquals(2, at(d, "c3").cells[0].row); assertEquals(2, at(d, "c3").cells[0].col)
        val shape = d.tableShape(tall.cells[0].table)
        assertEquals(3, shape.rows); assertEquals(3, shape.cols)
        assertEquals(listOf("0,0 1x2", "0,2 1x1", "1,0 2x1", "1,1 1x1", "1,2 1x1", "2,1 1x1", "2,2 1x1"),
            shape.cells.map { "${it.row},${it.col} ${it.rowSpan}x${it.colSpan}" })
        assertEquals(0xFFFF00, shape.cells.first { it.row == 0 && it.col == 2 }.background)
        assertEquals(null, shape.cells.first { it.row == 0 && it.col == 0 }.background)
        assertEquals(2000f, shape.widths[0])          // from the column style
        assertEquals(listOf(2000f, 2000f), shape.widths.drop(1)) // unknown widths take the average
    }

    @Test
    fun newTableAfterAParagraph() {
        val d = doc(simple)
        val first = d.insertTable(at(d, "before"), rows = 2, cols = 3)
        assertEquals("Table1 A1", first.place)
        val shape = d.tableShape(first.cells[0].table)
        assertEquals(2, shape.rows); assertEquals(3, shape.cols)
        // order: before, the new table's 6 cells, an empty paragraph between the two tables, the old table
        assertEquals(listOf("before", "", "", "", "", "", "", "", "a1"), d.paragraphs.take(9).map { d.text(it) })
        assertTrue(d.paragraphs[7].cells.isEmpty())
        d.setRuns(first, listOf(TextRun("x", d.paragraphLook(first))))
        val back = OdtDocument.load(d.save())
        assertEquals("Table1 A1", back.paragraphs[1].place)
        assertEquals("x", back.text(back.paragraphs[1]))
        assertEquals("Insert table", run { d.undo(); d.undo() })
        assertEquals(listOf("before", "a1"), d.paragraphs.take(2).map { d.text(it) })
    }

    @Test
    fun newTableFromInsideATableGoesAfterItWithAParagraphToTypeIn() {
        val d = doc(simple)
        val t = d.insertTable(at(d, "b2"), rows = 1, cols = 1)
        val texts = d.paragraphs.map { (it.place?.substringBefore(' ') ?: "-") + ":" + d.text(it) }
        // old table, new table, then the existing "after" paragraph (no extra one needed)
        assertEquals(listOf("-:before", "T:a1", "T:b1", "T:a2", "T:b2", "Table1:", "-:after"), texts)
        assertEquals(1, t.cells.size)
        // at the very end of the document an empty paragraph is added after the table
        val e = d.insertTable(at(d, "after"), rows = 1, cols = 2)
        assertEquals(listOf("Table2:", "Table2:", "-:"), d.paragraphs.takeLast(3).map { (it.place?.substringBefore(' ') ?: "-") + ":" + d.text(it) })
        assertEquals("Table2 A1", e.place)
    }
}
