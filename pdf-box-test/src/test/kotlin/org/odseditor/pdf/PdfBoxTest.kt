package org.odseditor.pdf

import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceEntry
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox
import org.apache.pdfbox.pdmodel.interactive.form.PDComboBox
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The app's PDF code (pdf-box/), run on the PC against the desktop PDFBox. */
class PdfBoxTest {
    @TempDir lateinit var tmp: File

    private val fonts = TtfFonts { File(System.getProperty("fonts"), it).readBytes() }

    private fun blank(name: String, rotation: Int = 0, crop: PDRectangle? = null): File {
        val f = File(tmp, name)
        PDDocument().use { d ->
            val p = PDPage(PDRectangle.LETTER)
            p.rotation = rotation
            if (crop != null) p.cropBox = crop
            d.addPage(p); d.addPage(PDPage(PDRectangle.LETTER))
            d.save(f)
        }
        return f
    }

    private fun run(vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return out
    }

    /** Words with their boxes from `pdftotext -bbox` (shown page coordinates, y down), on page [page] (1-based). */
    private fun words(pdf: File, page: Int = 1): List<Pair<String, FloatArray>> {
        val out = File(tmp, "bbox.html")
        run("pdftotext", "-cropbox", "-f", "$page", "-l", "$page", "-bbox", pdf.path, out.path)
        val re = Regex("""<word xMin="([\d.]+)" yMin="([\d.]+)" xMax="([\d.]+)" yMax="([\d.]+)">([^<]*)</word>""")
        return re.findAll(out.readText()).map { m ->
            m.groupValues[5] to floatArrayOf(m.groupValues[1].toFloat(), m.groupValues[2].toFloat(), m.groupValues[3].toFloat(), m.groupValues[4].toFloat())
        }.toList()
    }

    private fun save(src: File, overlays: List<Overlay>, values: Map<String, String> = emptyMap(), name: String = "out.pdf"): Pair<File, List<String>> {
        val out = File(tmp, name)
        val failed = PdfDoc.open(src, tmp).use { it.save(out, overlays, values, fonts) }
        return out to failed
    }

    @Test
    fun fontsMeasure() {
        val f = fonts.face(FontNames.SANS, false, false)
        assertTrue(f.width("Hello", 12f) in 25f..32f)
        assertTrue(f.ascent > 0.8f && f.descent > 0.1f)
        assertTrue(fonts.face(FontNames.MONO, true, true).width("ab", 10f) == fonts.face(FontNames.MONO, false, false).width("xy", 10f))
    }

    @Test
    fun textLandsWhereItWasPut() {
        // plain, turned 90 and 270, and a page whose crop box is moved
        val cases = listOf(
            blank("plain.pdf"), blank("r90.pdf", 90), blank("r270.pdf", 270), blank("r180.pdf", 180),
            blank("crop.pdf", crop = PDRectangle(50f, 60f, 400f, 500f)),
        )
        for (src in cases) {
            val box = Box(100f, 150f, 200f, 60f)
            val (out, _) = save(src, listOf(TextBox(0, box, "Marker here", TextStyle(size = 14f)), TextBox(1, Box(72f, 72f, 300f, 40f), "Second page")))
            val w = words(out).first { it.first == "Marker" }.second
            assertEquals(box.x + TextLayout.PAD, w[0], 1.5f, src.name)
            assertTrue(w[1] in box.y..box.y + 16f, "${src.name}: top ${w[1]}")
            assertTrue(words(out, 2).any { it.first == "Second" })
        }
    }

    @Test
    fun wrapAlignShrinkAndStyles() {
        val src = blank("styles.pdf")
        val box = Box(72f, 72f, 150f, 200f)
        val (out, _) = save(src, listOf(
            TextBox(0, box, "alpha beta gamma delta epsilon zeta eta theta", TextStyle(FontNames.SERIF, 14f, bold = true, align = HAlign.RIGHT)),
            TextBox(0, Box(300f, 72f, 60f, 20f), "Shrunk to fit this small box", TextStyle(size = 20f, fit = Fit.SHRINK, italic = true, color = 0xD32F2F)),
            Shape(0, ShapeKind.PEN, listOf(100f, 400f, 200f, 420f, 250f, 400f), 0x1976D2, 2f),
            Shape.highlight(0, listOf(100f, 500f, 300f, 500f)),
        ))
        val ws = words(out)
        // wrapped: every word inside the box, right-aligned lines end at the right edge
        val inBox = ws.filter { it.second[0] >= box.x - 1 && it.second[2] <= box.right + 1 && it.second[1] < 300 }
        assertEquals(8, inBox.size, ws.map { it.first }.toString())
        assertTrue(inBox.any { Math.abs(it.second[2] - (box.right - TextLayout.PAD)) < 2f })
        // shrunk: all five words there and inside the small box
        val small = ws.filter { it.second[0] >= 299f && it.second[1] < 100f }
        assertEquals(listOf("Shrunk", "to", "fit", "this", "small", "box"), small.map { it.first })
        assertTrue(small.all { it.second[2] <= 361f && it.second[3] <= 93f })
        // fonts embedded as subsets
        val fontsUsed = run("pdffonts", out.path)
        assertTrue(fontsUsed.contains("LiberationSerif-Bold") && fontsUsed.contains("LiberationSans-Italic"), fontsUsed)
    }

    /** A form with a text field, a check box and a list to choose from (built as PDFBox's examples do). */
    private fun form(): File {
        val f = File(tmp, "form.pdf")
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.LETTER); d.addPage(page)
            val acro = PDAcroForm(d); d.documentCatalog.acroForm = acro
            val res = PDResources(); res.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA); acro.defaultResources = res
            acro.defaultAppearance = "/Helv 0 Tf 0 g"
            fun widget(field: org.apache.pdfbox.pdmodel.interactive.form.PDTerminalField, r: PDRectangle) {
                val w = field.widgets[0]; w.rectangle = r; w.page = page; w.isPrinted = true
                page.annotations.add(w)
                acro.fields.add(field)
            }
            val name = PDTextField(acro).apply { partialName = "name"; alternateFieldName = "Your name"; defaultAppearance = "/Helv 12 Tf 0 g" }
            widget(name, PDRectangle(100f, 680f, 250f, 24f))
            val notes = PDTextField(acro).apply { partialName = "notes"; isMultiline = true; defaultAppearance = "/Helv 10 Tf 0 g" }
            widget(notes, PDRectangle(100f, 560f, 250f, 80f))
            val species = PDComboBox(acro).apply { partialName = "species"; defaultAppearance = "/Helv 12 Tf 0 g"; setOptions(listOf("fir", "cedar", "hemlock")) }
            widget(species, PDRectangle(100f, 500f, 150f, 24f))
            val agree = PDCheckBox(acro).apply { partialName = "agree" }
            val w = agree.widgets[0]
            // the check box's two looks: "Yes" (a cross) and "Off" (empty)
            fun look(draw: Boolean): PDAppearanceStream {
                val x = PDAppearanceStream(d); x.bBox = PDRectangle(20f, 20f); x.resources = PDResources()
                PDPageContentStream(d, x).use { cs -> cs.addRect(1f, 1f, 18f, 18f); cs.stroke(); if (draw) { cs.moveTo(3f, 3f); cs.lineTo(17f, 17f); cs.moveTo(3f, 17f); cs.lineTo(17f, 3f); cs.stroke() } }
                return x
            }
            val on = org.apache.pdfbox.cos.COSDictionary().apply { setItem(COSName.getPDFName("Yes"), look(true)); setItem(COSName.Off, look(false)) }
            w.appearance = PDAppearanceDictionary().apply { setNormalAppearance(PDAppearanceEntry(on)) }
            w.setAppearanceState("Off")
            widget(agree, PDRectangle(100f, 450f, 20f, 20f))
            d.save(f)
        }
        return f
    }

    @Test
    fun formFieldsAreReadAndFilled() {
        val src = form()
        val read = PdfDoc.open(src, tmp).use { it.form() }
        assertFalse(read.xfa); assertFalse(read.signed)
        val byName = read.fields.associateBy { it.name }
        assertEquals(FieldKind.TEXT, byName["name"]!!.kind)
        assertEquals("Your name", byName["name"]!!.label)
        assertTrue(byName["notes"]!!.multiline)
        assertEquals(listOf("fir", "cedar", "hemlock"), byName["species"]!!.options)
        assertEquals(FieldKind.CHECK, byName["agree"]!!.kind)
        assertEquals("Yes", byName["agree"]!!.onValue)
        assertFalse(byName["agree"]!!.checked)
        // shown box: the PDF rectangle turned into top-left coordinates
        assertEquals(Box(100f, 792f - 704f, 250f, 24f), byName["name"]!!.boxes[0].second)
        assertEquals(listOf("name", "notes", "species", "agree"), read.fields.map { it.name })

        val (out, failed) = save(src, listOf(TextBox(0, Box(400f, 100f, 150f, 30f), "Extra note")),
            mapOf("name" to "Pat Lee", "notes" to "two\nlines", "species" to "cedar", "agree" to "Yes"))
        assertEquals(emptyList<String>(), failed)
        PDDocument.load(out).use { d ->
            val acro = d.documentCatalog.acroForm
            assertEquals("Pat Lee", acro.getField("name").valueAsString)
            assertEquals(listOf("cedar"), (acro.getField("species") as PDComboBox).value)
            assertTrue((acro.getField("agree") as PDCheckBox).isChecked)
        }
        // the values are drawn (poppler reads the fields' looks), and the form stays fillable
        val text = words(out).map { it.first }
        assertTrue(text.containsAll(listOf("Pat", "Lee", "cedar", "two", "lines", "Extra", "note")), text.toString())
        assertEquals(4, PdfDoc.open(out, tmp).use { it.form() }.fields.size)
    }

    @Test
    fun lockedFiles() {
        // locked against changes only (no password to open): edited, saved without the lock
        val src = blank("owner.pdf")
        val locked = File(tmp, "locked.pdf")
        PDDocument.load(src).use { d ->
            val ap = AccessPermission(); ap.setCanModify(false)
            d.protect(StandardProtectionPolicy("owner-secret", "", ap).apply { encryptionKeyLength = 128 })
            d.save(locked)
        }
        PdfDoc.open(locked, tmp).use { assertTrue(it.wasLocked) }
        val (out, _) = save(locked, listOf(TextBox(0, Box(72f, 72f, 200f, 30f), "Unlocked")))
        PDDocument.load(out).use { assertFalse(it.isEncrypted) }
        assertTrue(words(out).any { it.first == "Unlocked" })
        // a password to open: refused
        val closed = File(tmp, "closed.pdf")
        PDDocument.load(src).use { d -> d.protect(StandardProtectionPolicy("o", "user-secret", AccessPermission())); d.save(closed) }
        assertThrows(PdfLockedException::class.java) { PdfDoc.open(closed, tmp) }
    }

    /**
     * REAL_PDFS=list.txt (one path a line) [REAL_OUT=dir]: fills every field it can, adds a text box
     * on the first and last page, saves, and reads the result back. The files are never changed.
     */
    @Test
    fun realPdfs() {
        val list = System.getenv("REAL_PDFS")?.takeIf { it.isNotBlank() } ?: return
        val outDir = System.getenv("REAL_OUT")?.let { File(it).also { d -> d.mkdirs() } } ?: tmp
        val report = StringBuilder("file\tpages\tfields\tfilled\tfailed\tresult\n")
        var bad = 0
        for (path in File(list).readLines().filter { it.isNotBlank() }) {
            val src = File(path)
            val out = File(outDir, "out.pdf")
            val line = runCatching {
                PdfDoc.open(src, tmp).use { d ->
                    val pages = d.pageCount
                    val form = d.form()
                    val values = LinkedHashMap<String, String>()
                    for (f in form.fields.filter { it.fillable }) values[f.name] = when (f.kind) {
                        FieldKind.TEXT -> if (f.maxLen in 1..3) "X" else "Test"
                        FieldKind.CHECK -> if (f.checked) FormField.OFF else f.onValue
                        FieldKind.RADIO -> f.options.firstOrNull() ?: continue
                        FieldKind.CHOICE, FieldKind.LIST -> f.options.lastOrNull() ?: continue
                        else -> continue
                    }
                    val marks = listOf(TextBox(0, Box(36f, 36f, 200f, 30f), "MARKERFIRST"), TextBox(pages - 1, Box(36f, 60f, 200f, 30f), "MARKERLAST"))
                    val failed = d.save(out, marks, values, fonts)
                    val back = PDDocument.load(out).use { it.numberOfPages }
                    val firstOk = words(out, 1).any { it.first == "MARKERFIRST" }
                    val lastOk = words(out, pages).any { it.first == "MARKERLAST" }
                    val ok = back == pages && firstOk && lastOk
                    if (!ok) { bad++; src.copyTo(File(outDir, "bad-" + src.name), true); out.copyTo(File(outDir, "bad-out-" + src.name), true) }
                    "${src.name}\t$pages\t${form.fields.size}\t${values.size}\t${failed.size}\t${if (ok) "ok" else "PAGES $back FIRST $firstOk LAST $lastOk"}${if (form.xfa) " xfa" else ""}${if (form.signed) " signed" else ""}${if (d.wasLocked) " locked" else ""}"
                }
            }.getOrElse { e -> if (e !is PdfLockedException) bad++; "${src.name}\t\t\t\t\t${e.javaClass.simpleName}: ${e.message}" }
            report.append(line).append('\n')
        }
        File(outDir, "report.tsv").writeText(report.toString())
        println(report)
        assertEquals(0, bad, "see report.tsv")
    }

    /** FORM_OUT=file.pdf: writes the test form (for trying the app on a phone). */
    @Test
    fun writeTestForm() {
        val dest = System.getenv("FORM_OUT")?.takeIf { it.isNotBlank() } ?: return
        val f = form()
        // a second page, turned, for text boxes
        PDDocument.load(f).use { d -> val p = PDPage(PDRectangle.LETTER); p.rotation = 90; d.addPage(p); d.save(File(dest)) }
    }

    /** FORM_OUT=file.pdf also writes file-big.pdf (400 pages of text) and file-locked.pdf (no changes allowed). */
    @Test
    fun writeTestFiles() {
        val dest = System.getenv("FORM_OUT")?.takeIf { it.isNotBlank() } ?: return
        val base = dest.removeSuffix(".pdf")
        fun textPage(d: PDDocument, n: Int) {
            val p = PDPage(PDRectangle.A4); d.addPage(p)
            PDPageContentStream(d, p).use { cs ->
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA_BOLD, 18f); cs.newLineAtOffset(60f, 780f)
                cs.showText("Page $n"); cs.setFont(PDType1Font.HELVETICA, 11f); cs.setLeading(15f)
                for (i in 1..45) { cs.newLine(); cs.showText("Line $i of page $n: the quick brown fox jumps over the lazy dog.") }
                cs.endText()
            }
        }
        PDDocument().use { d -> for (n in 1..400) textPage(d, n); d.save(File("$base-big.pdf")) }
        PDDocument().use { d ->
            for (n in 1..2) textPage(d, n)
            val perm = AccessPermission().apply { setCanModify(false); setCanModifyAnnotations(false); setCanFillInForm(false) }
            d.protect(StandardProtectionPolicy("owner-secret", "", perm).apply { encryptionKeyLength = 128 })
            d.save(File("$base-locked.pdf"))
        }
    }
}
