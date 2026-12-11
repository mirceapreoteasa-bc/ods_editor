package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class OdtDocumentTest {

    private fun reload(d: OdtDocument) = OdtDocument.load(d.save())

    private val ns = "xmlns:office=\"${Ns.OFFICE}\" xmlns:style=\"${Ns.STYLE}\" xmlns:text=\"${Ns.TEXT}\" xmlns:table=\"${Ns.TABLE}\" " +
        "xmlns:fo=\"${Ns.FO}\" xmlns:svg=\"${Ns.SVG}\" xmlns:draw=\"${OdtDocument.DRAW}\" xmlns:xlink=\"${OdtDocument.XLINK}\""

    /** A small file shaped like LibreOffice writes them. */
    private fun sample(): ByteArray {
        val styles = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-styles $ns><office:styles><style:default-style style:family="paragraph"><style:text-properties fo:font-size="12pt"/></style:default-style><style:style style:name="Standard" style:family="paragraph"/><style:style style:name="Heading_20_1" style:display-name="Heading 1" style:family="paragraph" style:parent-style-name="Standard" style:next-style-name="Text_20_body"><style:text-properties fo:font-size="130%" fo:font-weight="bold"/></style:style><style:style style:name="Text_20_body" style:display-name="Text body" style:family="paragraph" style:parent-style-name="Standard"/><text:list-style style:name="Numbering_20_123"><text:list-level-style-number text:level="1" style:num-suffix="." style:num-format="1"/></text:list-style></office:styles></office:document-styles>"""
        val content = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content $ns><office:automatic-styles><style:style style:name="T1" style:family="text"><style:text-properties fo:font-weight="bold"/></style:style><style:style style:name="T2" style:family="text"><style:text-properties style:text-position="super 58%"/></style:style><style:style style:name="L1" style:family="paragraph"/></office:automatic-styles><office:body><office:text><text:sequence-decls/><text:h text:style-name="Heading_20_1" text:outline-level="1">Report</text:h><text:p text:style-name="Text_20_body">Hello <text:span text:style-name="T1">bold</text:span> world<text:s text:c="2"/>x<text:span text:style-name="T2">2</text:span> <text:a xlink:type="simple" xlink:href="https://example.org/">link</text:a><draw:frame draw:name="Image1"><draw:image xlink:href="Pictures/a.png"/></draw:frame>.</text:p><text:list text:style-name="Numbering_20_123"><text:list-item><text:p>first</text:p></text:list-item><text:list-item><text:p>second</text:p></text:list-item></text:list><table:table table:name="Table1"><table:table-column table:number-columns-repeated="2"/><table:table-row><table:table-cell><text:p>a1</text:p></table:table-cell><table:table-cell><text:p>b1</text:p></table:table-cell></table:table-row></table:table><text:p text:style-name="Text_20_body">  untouched   spacing  </text:p></office:text></office:body></office:document-content>"""
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("mimetype")); z.write(OdfPackage.MIME_ODT.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("content.xml")); z.write(content.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("styles.xml")); z.write(styles.toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("Pictures/a.png")); z.write(byteArrayOf(1, 2, 3, 4)); z.closeEntry()
        }
        return out.toByteArray()
    }

    private fun part(bytes: ByteArray, name: String): ByteArray? {
        ZipInputStream(bytes.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: return null
                if (e.name == name) return z.readBytes()
            }
        }
    }

    @Test
    fun readsParagraphsListsAndTables() {
        val d = OdtDocument.load(sample())
        val texts = d.paragraphs.map { d.text(it) }
        assertEquals("Report", texts[0])
        assertEquals("Hello bold world  x2 link￼.", texts[1])
        assertEquals(listOf("first", "second", "a1", "b1"), texts.subList(2, 6))
        assertEquals(1, d.paragraphs[0].headingLevel)
        assertEquals(ParaKind.H1, d.paragraphKind(d.paragraphs[0]))
        assertEquals(15.6f, d.paragraphLook(d.paragraphs[0]).sizePt, 0.01f)
        assertTrue(d.paragraphLook(d.paragraphs[0]).bold)
        assertEquals("1.", d.paragraphs[2].listMark)
        assertEquals("2.", d.paragraphs[3].listMark)
        assertEquals("Table1 B1", d.paragraphs[5].place)
        val runs = d.runs(d.paragraphs[1])
        assertTrue(runs.first { it.text == "bold" }.look.bold)
        assertEquals("[picture]", runs.first { it.isObject }.label)
        assertEquals("https://example.org/", d.linkAddress(runs.first { it.text == "link" }.linkId))
    }

    @Test
    fun leadingSpacesInPlainTextAreDropped() {
        // the last paragraph has literal spaces: ODF collapses them and drops the leading one
        val d = OdtDocument.load(sample())
        assertEquals("untouched spacing ", d.text(d.paragraphs[6]))
    }

    @Test
    fun editingOneParagraphKeepsPictureLinkAndSuperscript() {
        val d = OdtDocument.load(sample())
        val p = d.paragraphs[1]
        val runs = d.runs(p)
        // make "world" italic: split the plain run " world  x" -> " ", "world"(italic), "  x"
        val edited = runs.flatMap { r ->
            if (r.text == " world  x") listOf(r.copy(text = " "), r.copy(text = "world", look = r.look.copy(italic = true)), r.copy(text = "  x"))
            else listOf(r)
        }
        d.setRuns(p, edited)
        val back = reload(d)
        val p2 = back.paragraphs[1]
        assertEquals("Hello bold world  x2 link￼.", back.text(p2))
        val r2 = back.runs(p2)
        assertTrue(r2.first { it.text == "world" }.look.italic)
        assertTrue(r2.first { it.text == "bold" }.look.bold)
        assertEquals("[picture]", r2.first { it.isObject }.label)
        assertEquals("https://example.org/", back.linkAddress(r2.first { it.text == "link" }.linkId))
        val xml = String(part(back.save(), "content.xml")!!)
        assertTrue(xml.contains("text:style-name=\"T2\">2</text:span>"), xml) // superscript span reused
        assertTrue(xml.contains("<draw:image xlink:href=\"Pictures/a.png\"/>"))
        // untouched paragraphs are written exactly as they were
        assertTrue(xml.contains("<text:p text:style-name=\"Text_20_body\">  untouched   spacing  </text:p>"))
        assertTrue(xml.contains("<text:list-item><text:p>first</text:p></text:list-item>"))
        assertEquals(listOf<Byte>(1, 2, 3, 4), part(back.save(), "Pictures/a.png")!!.toList())
        assertFalse(String(part(d.save(), "styles.xml")!!).contains("TW")) // styles.xml untouched
    }

    @Test
    fun spacesTabsAndLineBreaksRoundTrip() {
        val d = OdtDocument.newText()
        val p = d.paragraphs[0]
        val look = d.paragraphLook(p)
        val text = "  two lead, a  b\tc\nnext line end "
        d.setRuns(p, listOf(TextRun(text, look)))
        val back = reload(d)
        assertEquals(text, back.text(back.paragraphs[0]))
    }

    @Test
    fun formattingMakesAndReusesAutomaticStyles() {
        val d = OdtDocument.newText()
        val p = d.paragraphs[0]
        val look = d.paragraphLook(p)
        val red = look.copy(color = 0xFF0000, sizePt = 18f, font = "Liberation Serif")
        d.setRuns(p, listOf(TextRun("plain ", look), TextRun("red", red), TextRun(" and ", look), TextRun("again", red)))
        val back = reload(d)
        val runs = back.runs(back.paragraphs[0])
        assertEquals(listOf("plain ", "red", " and ", "again"), runs.map { it.text })
        assertEquals(0xFF0000, runs[1].look.color)
        assertEquals(18f, runs[3].look.sizePt)
        assertEquals("Liberation Serif", runs[3].look.font)
        assertEquals(runs[1].styles, runs[3].styles) // one style for both
    }

    @Test
    fun enterInAListMakesANewItemAndJoinTakesItBack() {
        val d = OdtDocument.load(sample())
        val first = d.paragraphs[2]
        val look = d.paragraphLook(first)
        d.setRuns(first, listOf(TextRun("fir", look)))
        val fresh = d.insertAfter(first, listOf(TextRun("st", look)))
        assertEquals("2.", fresh.listMark)
        assertEquals(listOf("fir", "st", "second"), d.paragraphs.subList(2, 5).map { d.text(it) })
        assertEquals("3.", d.paragraphs[4].listMark)
        val at = d.join(d.paragraphs[2], d.paragraphs[3])
        assertEquals(3, at)
        assertEquals(listOf("first", "second"), d.paragraphs.subList(2, 4).map { d.text(it) })
        val back = reload(d)
        assertEquals(listOf("first", "second"), back.paragraphs.subList(2, 4).map { back.text(it) })
    }

    @Test
    fun noJoinAcrossTableCells() {
        val d = OdtDocument.load(sample())
        assertFalse(d.canJoin(d.paragraphs[4], d.paragraphs[5]))
        assertFalse(d.canJoin(d.paragraphs[3], d.paragraphs[4]))
        assertTrue(d.canJoin(d.paragraphs[0], d.paragraphs[1]))
    }

    @Test
    fun enterAfterHeadingGivesBodyText() {
        val d = OdtDocument.load(sample())
        val n = d.insertAfter(d.paragraphs[0], emptyList())
        assertEquals(0, n.headingLevel)
        assertEquals("Text_20_body", n.styleName)
    }

    @Test
    fun headingKindsAlignmentAndUndo() {
        val d = OdtDocument.newText()
        val p = d.paragraphs[0]
        d.setRuns(p, listOf(TextRun("Title here", d.paragraphLook(p))))
        val h = d.setKind(p, ParaKind.H2)
        assertEquals(2, h.headingLevel)
        assertEquals(ParaKind.H2, d.paragraphKind(h))
        assertTrue(d.paragraphLook(h).bold)
        d.setAlign(h, ParaAlign.CENTER)
        assertEquals(ParaAlign.CENTER, d.paragraphAlign(d.paragraphs[0]))
        val back = reload(d)
        assertEquals(ParaAlign.CENTER, back.paragraphAlign(back.paragraphs[0]))
        assertEquals(2, back.paragraphs[0].headingLevel)
        assertEquals("Title here", back.text(back.paragraphs[0]))
        assertTrue(back.paragraphLook(back.paragraphs[0]).bold) // still a Heading 2 underneath

        assertEquals("Alignment", d.undo())
        assertEquals(ParaAlign.START, d.paragraphAlign(d.paragraphs[0]))
        assertNotNull(d.undo())
        assertEquals(0, d.paragraphs[0].headingLevel)
        assertEquals("Typing", d.undo())
        assertEquals("", d.text(d.paragraphs[0]))
        assertNull(d.undo())
    }

    @Test
    fun deleteKeepsTheLastParagraph() {
        val d = OdtDocument.newText()
        val p = d.paragraphs[0]
        d.setRuns(p, listOf(TextRun("only", d.paragraphLook(p))))
        d.delete(p)
        assertEquals(1, d.paragraphs.size)
        assertEquals("", d.text(d.paragraphs[0]))
    }

    @Test
    fun deletingTheOnlyListItemRemovesTheList() {
        val d = OdtDocument.load(sample())
        d.delete(d.paragraphs[2]); d.delete(d.paragraphs[2])
        val xml = String(part(d.save(), "content.xml")!!)
        assertFalse(xml.contains("text:list "), xml)
        assertEquals("a1", d.text(d.paragraphs[2]))
    }

    @Test
    fun spreadsheetLoaderPointsToTextDocuments() {
        assertEquals("odt", OdfPackage.kind(sample()))
        assertEquals("ods", OdfPackage.kind(OdsDocument.newSpreadsheet().save()))
    }
}
