package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Edits a real LibreOffice text document. Runs only when ODT_SAMPLE names one (made by
 * LibreOffice from a small HTML page: heading, bold/italic, link, picture, two lists, a table);
 * writes ODT_SAMPLE_OUT for LibreOffice to read back.
 */
class LibreOfficeOdtTest {
    @Test
    fun editRealTextFile() {
        val path = System.getenv("ODT_SAMPLE")
        assumeTrue(path != null && File(path).exists())
        val d = OdtDocument.load(File(path!!).readBytes())
        for (p in d.paragraphs) println("[${p.listMark ?: ""}|${p.place ?: ""}|h${p.headingLevel}] " + d.runs(p).joinToString(" | ") {
            (if (it.isObject) it.label else it.text) + (if (it.look.bold) "{b}" else "") + (if (it.look.italic) "{i}" else "") + (if (it.linkId >= 0) "{a}" else "")
        })
        val plot = d.paragraphs.first { d.text(it).startsWith("Plot") }
        // "measured" turns bold and red; the rest stays as it was
        val runs = d.runs(plot).flatMap { r ->
            val i = r.text.indexOf("measured")
            if (i < 0 || r.isObject) listOf(r) else listOf(
                r.copy(text = r.text.substring(0, i)),
                r.copy(text = "measured", look = r.look.copy(bold = true, color = 0xCC0000)),
                r.copy(text = r.text.substring(i + 8)),
            )
        }
        d.setRuns(plot, runs)
        // Enter in the middle of the first bullet
        val fir = d.paragraphs.first { d.text(it) == "Douglas fir" }
        val look = d.paragraphLook(fir)
        d.setRuns(fir, listOf(TextRun("Douglas", look)))
        d.insertAfter(fir, listOf(TextRun("fir (split)", look)))
        // a new heading after the table, centred
        val last = d.paragraphs.first { d.text(it) == "Last line." }
        val h = d.setKind(last, ParaKind.H2)
        d.setAlign(h, ParaAlign.CENTER)
        // table cell edited
        val cell = d.paragraphs.first { d.text(it) == "12" }
        d.setRuns(cell, listOf(TextRun("13", d.paragraphLook(cell))))
        val pic = d.paragraphs.first { d.text(it).startsWith("Picture") }
        assertTrue(d.runs(pic).any { it.label == "[picture]" })
        d.setRuns(pic, d.runs(pic).map { if (it.text.startsWith(" end")) it.copy(text = " end, edited.") else it })
        File(System.getenv("ODT_SAMPLE_OUT") ?: "$path.out.odt").writeBytes(d.save())
        assertEquals(false, d.modified)
    }
}

class LibreOfficeOdtTableTest {
    /** ODT_SAMPLE: the sample with a 2 x 2 table; ODT_MERGED: a LibreOffice file with merged cells. */
    @Test
    fun tablesInRealFiles() {
        val path = System.getenv("ODT_SAMPLE")
        assumeTrue(path != null && File(path).exists())
        val d = OdtDocument.load(File(path!!).readBytes())
        val r = d.insertTableRow(d.paragraphs.first { d.text(it) == "Species" }, below = true)!!
        d.setRuns(r, listOf(TextRun("Cw", d.paragraphLook(r))))
        val c = d.insertTableColumn(d.paragraphs.first { d.text(it) == "Count" }, right = true)!!
        d.setRuns(c, listOf(TextRun("Height", d.paragraphLook(c))))
        File("$path.table.odt").writeBytes(d.save())

        // a new 3 x 4 table after "Last line.", filled in
        val n = OdtDocument.load(File(path).readBytes())
        val first = n.insertTable(n.paragraphs.first { n.text(it) == "Last line." }, rows = 3, cols = 4)
        val cells = n.paragraphs.filter { it.cells.firstOrNull()?.table === first.cells[0].table }
        cells.forEachIndexed { i, p -> n.setRuns(p, listOf(TextRun("r${i / 4 + 1}c${i % 4 + 1}", n.paragraphLook(p)))) }
        File("$path.newtable.odt").writeBytes(n.save())

        // lists: three new paragraphs numbered, the middle one deeper; the sample's bullets become numbers
        val l = OdtDocument.load(File(path).readBytes())
        var last = l.paragraphs.first { l.text(it) == "Last line." }
        val added = listOf("one", "two", "three").map { t -> l.insertAfter(last, listOf(TextRun(t, l.paragraphLook(last)))).also { last = it } }
        l.setList(added.map { l.paragraphOf(it.el)!! }, ListKind.NUMBER)
        l.changeListLevel(listOf(l.paragraphs.first { l.text(it) == "two" }), deeper = true)
        l.paragraphs.firstOrNull { it.listMark == "•" }?.let { l.setList(listOf(it), ListKind.NUMBER) }
        File("$path.lists.odt").writeBytes(l.save())

        // a picture (a drawn PNG) after "Last line."
        val img = java.awt.image.BufferedImage(400, 300, java.awt.image.BufferedImage.TYPE_INT_RGB)
        img.createGraphics().apply { color = java.awt.Color(0x2E7D32); fillRect(0, 0, 400, 300); color = java.awt.Color.YELLOW; fillOval(100, 50, 200, 200) }
        val png = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(img, "png", it) }.toByteArray()
        val pd = OdtDocument.load(File(path).readBytes())
        pd.insertPicture(pd.paragraphs.first { pd.text(it) == "Last line." }, png, "image/png", 8.0, 6.0)
        File("$path.picture.odt").writeBytes(pd.save())

        val merged = System.getenv("ODT_MERGED") ?: return
        val m = OdtDocument.load(File(merged).readBytes())
        val row = m.insertTableRow(m.paragraphs.first { m.text(it) == "b2" }, below = true)!!   // inside "tall"
        m.setRuns(row, listOf(TextRun("new", m.paragraphLook(row))))
        val col = m.insertTableColumn(m.paragraphs.first { m.text(it) == "b2" }, right = false)!! // inside "wide"
        m.setRuns(col, listOf(TextRun("ins", m.paragraphLook(col))))
        assertTrue(m.deleteTableColumn(m.paragraphs.first { m.text(it) == "c1" }))
        File("$merged.table.odt").writeBytes(m.save())
    }
}
