package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.odseditor.core.convert.DocFormat
import org.odseditor.core.convert.Extract
import org.odseditor.core.convert.Formats
import org.odseditor.core.convert.Markdown
import org.odseditor.core.convert.ParaData
import org.odseditor.core.convert.Rst
import org.odseditor.core.convert.TableData
import java.io.ByteArrayOutputStream
import java.io.File

/** Markdown (read + write), reStructuredText and dBase (read only). */
class MoreFormatsTest {

    private val sample = """
        # Field notes

        Some **bold**, _italic_, ~~gone~~ and `code` text with a [link](https://example.com/a_b).
        A second line of the same paragraph.

        ## Plots

        - first plot
        - second plot
          - nested one
        - [ ] still to do
        - [x] done

        1. Measure
        2. Write down

        | Species | Height |
        |:--------|-------:|
        | Fir     | 31.2   |
        | Cedar   | 28     |

        > Quoted text.

        ```kotlin
        val x = 1
            indented
        ```

        ---

        Setext title
        ============

        <!-- a comment -->

        Line with hard break\
        next line, and snake_case_word, 2 * 3 = 6.
    """.trimIndent()

    private fun paras(d: org.odseditor.core.convert.TextDocData) = d.blocks.filterIsInstance<ParaData>()

    @Test
    fun markdownReadsStructure() {
        val d = Markdown.read(sample)
        val ps = paras(d)
        assertEquals(ParaKind.H1, ps[0].kind)
        assertEquals("Field notes", ps[0].text)
        val p = ps[1]
        assertTrue(p.runs.any { it.text == "bold" && it.look.bold })
        assertTrue(p.runs.any { it.text == "italic" && it.look.italic })
        assertTrue(p.runs.any { it.text == "gone" && it.look.strike })
        assertTrue(p.runs.any { it.text == "code" && it.look.font == Markdown.MONO })
        assertTrue(p.runs.any { it.text == "link" && it.link == "https://example.com/a_b" })
        assertTrue(p.text.endsWith("A second line of the same paragraph."))
        val bullets = ps.filter { it.list == ListKind.BULLET }
        assertEquals(listOf("first plot", "second plot", "nested one", "☐ still to do", "☑ done"), bullets.map { it.text })
        assertEquals(2, bullets[2].listLevel)
        assertEquals(listOf("Measure", "Write down"), ps.filter { it.list == ListKind.NUMBER }.map { it.text })
        val t = d.blocks.filterIsInstance<TableData>().single()
        assertEquals(2, t.cols)
        assertEquals(3, t.rows.size)
        assertTrue((t.rows[0][0].second.blocks[0] as ParaData).runs.all { it.look.bold })
        assertTrue(ps.any { it.text == "Quoted text." && it.runs.all { r -> r.look.italic } })
        assertTrue(ps.any { it.text == "val x = 1\n    indented" && it.runs.all { r -> r.look.highlight == Markdown.CODE_BG } })
        assertTrue(ps.any { it.text == Markdown.RULE && it.align == ParaAlign.CENTER })
        assertTrue(ps.any { it.text == "Setext title" && it.kind == ParaKind.H1 })
        assertTrue(ps.any { it.text == "Line with hard break\nnext line, and snake_case_word, 2 * 3 = 6." })
    }

    /** What the app does: open, (maybe edit), save as Markdown with the original text. */
    private fun roundTrip(text: String, edit: ((OdtDocument) -> Unit)? = null): String {
        val o = Formats.open(text.toByteArray(), "x.md")
        assertEquals(DocFormat.MD, o.format)
        edit?.invoke(o.text!!)
        val (bytes, _) = Formats.save(null, o.text, DocFormat.MD, o.encoding, markSaved = false, original = o.original)
        return String(bytes, Charsets.UTF_8)
    }

    @Test
    fun markdownUnchangedSavesTheSameText() {
        assertEquals(sample + "\n", roundTrip(sample + "\n"))
    }

    @Test
    fun markdownEditChangesOnlyThatParagraph() {
        val out = roundTrip(sample + "\n") { doc ->
            val p = doc.paragraphs.first { doc.text(it).startsWith("Quoted") }
            doc.setRuns(p, listOf(TextRun("Changed *quote*", TextLook())))
        }
        val expected = sample.replace("> Quoted text.", "Changed \\*quote\\*") + "\n"
        assertEquals(expected, out)
    }

    @Test
    fun markdownWrittenFreshReadsBackTheSame() {
        val first = Markdown.write(Markdown.read(sample))
        val second = Markdown.write(Markdown.read(first))
        assertEquals(first, second)
        // and the model is the same
        val a = Markdown.read(first).blocks
        val b = Markdown.read(second).blocks
        assertEquals(a.size, b.size)
    }

    @Test
    fun odtSavedAsMarkdown() {
        val o = Formats.open(sample.toByteArray(), "x.md")
        val md = Markdown.write(Extract.text(o.text!!))
        assertTrue(md.contains("# Field notes"))
        assertTrue(md.contains("**bold**"))
        assertTrue(md.contains("[link](https://example.com/a_b)"))
        assertTrue(md.contains("  - nested one"))
        assertTrue(md.contains("- [ ] still to do"))
        assertTrue(md.contains("| Species | Height |"))
        assertTrue(md.contains("```\nval x = 1\n    indented\n```"))
        assertTrue(md.contains("2 \\* 3 = 6"))
        assertTrue(md.contains("snake_case_word"))
    }

    /** The project's own Markdown files: unchanged, they must save byte for byte the same. */
    @Test
    fun realMarkdownFilesRoundTrip() {
        val files = listOf("../README.md", "../AGENTS.md", "../docs/USER_GUIDE.md", "../docs/NOTES-2026-12-10.md", "../docs/WIP-2026-12-12-formats.md")
            .map { File(it) }.filter { it.isFile } +
            (System.getenv("MD_SAMPLES")?.let { d -> File(d).listFiles { f -> f.name.endsWith(".md") }?.toList() } ?: emptyList())
        assertTrue(files.isNotEmpty())
        for (f in files) {
            val text = f.readText()
            assertEquals(text.trimEnd('\n') + "\n", roundTrip(text), f.name)
            // and a fresh write reads back to the same text
            val fresh = Markdown.write(Markdown.read(text))
            assertEquals(fresh, Markdown.write(Markdown.read(fresh)), f.name + " (fresh)")
        }
    }

    // ------------------------------------------------------------------ reStructuredText

    private val rst = """
        =========
        Main title
        =========

        Intro with **bold**, *italic*, ``code`` and a `link <https://example.com>`_.

        Section
        -------

        * one
        * two

          * nested

        #. first
        #. second

        Example::

            print("hi")

        .. note:: Mind the gap.

        .. code-block:: python

            x = 1

        ====  =====
        Tree  Age
        ====  =====
        Fir   120
        Ash   40
        ====  =====

        +------+-----+
        | A    | B   |
        +======+=====+
        | 1    | 2   |
        +------+-----+

        .. list-table:: Plots
           :header-rows: 1

           * - Name
             - Size
           * - P1
             - 0.04

        :Author: Me

        Term
            Its definition.

        .. this is a comment

        Sub section
        ~~~~~~~~~~~

        | line one
        | line two
    """.trimIndent()

    @Test
    fun rstReads() {
        val d = Rst.read(rst)
        val ps = paras(d)
        assertEquals(ParaKind.H1, ps[0].kind)
        assertEquals("Main title", ps[0].text)
        val intro = ps[1]
        assertTrue(intro.runs.any { it.text == "bold" && it.look.bold })
        assertTrue(intro.runs.any { it.text == "italic" && it.look.italic })
        assertTrue(intro.runs.any { it.text == "code" && it.look.font == Markdown.MONO })
        assertTrue(intro.runs.any { it.text == "link" && it.link == "https://example.com" })
        assertTrue(ps.any { it.text == "Section" && it.kind == ParaKind.H2 })
        assertTrue(ps.any { it.text == "Sub section" && it.kind == ParaKind.H3 })
        assertEquals(listOf("one", "two", "nested"), ps.filter { it.list == ListKind.BULLET }.map { it.text })
        assertEquals(2, ps.first { it.text == "nested" }.listLevel)
        assertEquals(listOf("first", "second"), ps.filter { it.list == ListKind.NUMBER }.map { it.text })
        assertTrue(ps.any { it.text == "Example:" })
        assertTrue(ps.any { it.text == "print(\"hi\")" && it.runs.all { r -> r.look.highlight == Markdown.CODE_BG } })
        assertTrue(ps.any { it.text == "Note: Mind the gap." })
        assertTrue(ps.any { it.text == "x = 1" })
        val tables = d.blocks.filterIsInstance<TableData>()
        assertEquals(3, tables.size)
        fun cell(t: TableData, r: Int, c: Int) = (t.rows[r][c].second.blocks[0] as ParaData).text
        assertEquals("Ash", cell(tables[0], 2, 0))
        assertEquals("Age", cell(tables[0], 0, 1))
        assertEquals("2", cell(tables[1], 1, 1))
        assertEquals("0.04", cell(tables[2], 1, 1))
        assertTrue(ps.any { it.text == "Plots" })
        assertTrue(ps.any { it.text == "Author: Me" })
        assertTrue(ps.any { it.text == "Term" && it.runs.all { r -> r.look.bold } })
        assertTrue(ps.any { it.text == "Its definition." })
        assertFalse(ps.any { it.text.contains("comment") })
        assertTrue(ps.any { it.text == "line one\nline two" })
        // opens through Formats too, read only
        val o = Formats.open(rst.toByteArray(), "a.rst")
        assertEquals(DocFormat.RST, o.format)
        assertFalse(o.format.writable)
    }

    // ------------------------------------------------------------------ dBase

    private fun dbf(deleted: Boolean = false): ByteArray {
        // fields: NAME C(10), HEIGHT N(6,2), OK L, DATE D
        val fields = listOf(Triple("NAME", 'C', 10 to 0), Triple("HEIGHT", 'N', 6 to 2), Triple("OK", 'L', 1 to 0), Triple("DATE", 'D', 8 to 0))
        val records = listOf(listOf("Fir", "31.25", "T", "20261212"), listOf("Cèdre", "", "F", ""), listOf("Gone", "1", "?", ""))
        val recLen = 1 + fields.sumOf { it.third.first }
        val headerLen = 32 + 32 * fields.size + 1
        val out = ByteArrayOutputStream()
        val h = ByteArray(32)
        h[0] = 0x03; h[1] = 126; h[2] = 12; h[3] = 18
        h[4] = records.size.toByte()
        h[8] = (headerLen and 0xFF).toByte(); h[9] = (headerLen shr 8).toByte()
        h[10] = recLen.toByte()
        h[29] = 0x57 // ANSI (Windows-1252)
        out.write(h)
        for ((name, type, size) in fields) {
            val f = ByteArray(32)
            name.toByteArray().copyInto(f)
            f[11] = type.code.toByte(); f[16] = size.first.toByte(); f[17] = size.second.toByte()
            out.write(f)
        }
        out.write(0x0D)
        for ((k, r) in records.withIndex()) {
            out.write(if (deleted && k == 2) '*'.code else ' '.code)
            for ((i, f) in fields.withIndex()) {
                val w = f.third.first
                val v = if (f.second == 'N') r[i].padStart(w) else r[i].padEnd(w)
                out.write(v.toByteArray(charset("windows-1252")))
            }
        }
        out.write(0x1A)
        return out.toByteArray()
    }

    @Test
    fun dbfOpensAsSheet() {
        val o = Formats.open(dbf(deleted = true), "trees.dbf")
        assertEquals(DocFormat.DBF, o.format)
        assertFalse(o.format.writable)
        val sh = o.sheet!!.sheets[0]
        assertEquals("trees", sh.name)
        assertEquals("NAME", sh.info(0, 0).input)
        assertEquals("Fir", sh.info(1, 0).input)
        assertEquals(31.25, (sh.info(1, 1).value as Value.Num).v, 1e-9)
        assertEquals(Value.Bool(true), sh.info(1, 2).value)
        assertEquals("Cèdre", sh.info(2, 0).input)
        assertEquals(Value.Empty, sh.info(2, 1).value)
        assertEquals(Value.Bool(false), sh.info(2, 2).value)
        assertEquals(3, sh.usedRows) // the deleted record is left out
        assertNotNull(o.note)
        // found by its contents too
        assertEquals(DocFormat.DBF, Formats.detect(dbf(), null))
        assertEquals(DocFormat.DBF, Formats.detect(dbf(), "trees.bin"))
    }

    @Test
    fun dbfIsReadOnly() {
        val o = Formats.open(dbf(), "trees.dbf")
        assertThrows(OdsFormatException::class.java) { Formats.save(o.sheet, null, DocFormat.DBF, null) }
        // Save As .ods works
        val (bytes, _) = Formats.save(o.sheet, null, DocFormat.ODS, null, markSaved = false)
        assertEquals("Fir", OdsDocument.load(bytes).sheets[0].info(1, 0).input)
    }

    /** FORMAT_SAMPLES=dir: opens every .rst / .dbf / .md in it and prints what came out (for checks by hand). */
    @Test
    fun sampleFiles() {
        val dir = System.getenv("FORMAT_SAMPLES")?.let { File(it) } ?: return
        for (f in dir.listFiles()!!.filter { it.isFile }.sortedBy { it.name }) {
            val o = Formats.open(f.readBytes(), f.name)
            if (o.sheet != null) {
                val sh = o.sheet!!.sheets[0]
                println("${f.name}: ${o.format} ${sh.usedRows} rows x ${sh.usedCols} cols; row 2: " +
                    (0 until minOf(sh.usedCols, 8)).joinToString(" | ") { sh.info(1, it).display } + (o.note?.let { "  NOTE: $it" } ?: ""))
            } else {
                val d = Extract.text(o.text!!)
                println("${f.name}: ${o.format} ${d.blocks.size} blocks, ${d.blocks.count { it is TableData }} tables; headings: " +
                    d.blocks.filterIsInstance<ParaData>().filter { it.kind != ParaKind.NORMAL }.take(6).joinToString(" / ") { it.text })
            }
        }
    }

    @Test
    fun pdfIsNotOpenedByTheEditor() {
        assertThrows(OdsFormatException::class.java) { Formats.open("%PDF-1.7\n".toByteArray(), "a.pdf") }
    }
}
