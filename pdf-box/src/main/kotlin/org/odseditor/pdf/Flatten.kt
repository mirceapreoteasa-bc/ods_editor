package org.odseditor.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayInputStream

/** The shown size and turn of a page (see [PageSpace]). */
fun pageSpace(page: PDPage): PageSpace {
    val crop = page.cropBox
    return PageSpace(page.rotation, crop.lowerLeftX, crop.lowerLeftY, crop.width, crop.height)
}

/**
 * Writes overlays into the pages for good (copied from the desktop pdf_editor's Flatten.kt,
 * without pictures): one content stream added at the end of each page, in shown coordinates.
 */
object Flatten {

    fun apply(doc: PDDocument, overlays: List<Overlay>, fonts: TtfFonts) {
        val embedded = HashMap<String, PDType0Font>()
        for ((pageNo, list) in overlays.groupBy { it.page }) {
            if (pageNo < 0 || pageNo >= doc.numberOfPages) continue
            val page = doc.getPage(pageNo)
            val space = pageSpace(page)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                val m = space.matrix
                cs.transform(Matrix(m[0], m[1], m[2], m[3], m[4], m[5]))
                for (o in list) {
                    cs.saveGraphicsState()
                    when (o) {
                        is TextBox -> text(doc, cs, o, space.height, fonts, embedded)
                        is Shape -> shape(cs, o, space.height)
                    }
                    cs.restoreGraphicsState()
                }
            }
        }
    }

    private fun color(c: Rgb) = floatArrayOf(((c shr 16) and 255) / 255f, ((c shr 8) and 255) / 255f, (c and 255) / 255f)

    private fun PDPageContentStream.fillColor(c: Rgb) { val f = color(c); setNonStrokingColor(f[0], f[1], f[2]) }
    private fun PDPageContentStream.strokeColor(c: Rgb) { val f = color(c); setStrokingColor(f[0], f[1], f[2]) }

    private fun PDPageContentStream.alpha(a: Float) {
        if (a >= 0.999f) return
        val gs = PDExtendedGraphicsState()
        gs.strokingAlphaConstant = a
        gs.nonStrokingAlphaConstant = a
        setGraphicsStateParameters(gs)
    }

    private fun text(doc: PDDocument, cs: PDPageContentStream, t: TextBox, h: Float, fonts: TtfFonts, embedded: HashMap<String, PDType0Font>) {
        val b = t.box
        val st = t.style
        val top = h - b.y
        st.background?.let { bg ->
            cs.fillColor(bg)
            cs.addRect(b.x, top - b.h, b.w, b.h)
            cs.fill()
        }
        st.border?.let { line ->
            cs.strokeColor(line)
            cs.setLineWidth(0.75f)
            cs.addRect(b.x, top - b.h, b.w, b.h)
            cs.stroke()
        }
        val lay = TextLayout.layout(t, fonts)
        if (lay.lines.none { it.text.isNotEmpty() }) return
        // keep the text inside its box
        cs.addRect(b.x, top - b.h, b.w, b.h)
        cs.clip()
        val face = lay.face as TtfFace
        val font = embedded.getOrPut(face.key) { PDType0Font.load(doc, ByteArrayInputStream(face.bytes), true) }
        cs.fillColor(st.color)
        for (line in lay.lines) {
            if (line.text.isEmpty()) continue
            cs.beginText()
            cs.setFont(font, lay.size)
            cs.newLineAtOffset(b.x + line.x, top - line.baseline)
            cs.showText(line.text)
            cs.endText()
        }
        if (st.underline) {
            cs.strokeColor(st.color)
            cs.setLineWidth(maxOf(0.5f, lay.size / 16f))
            for (line in lay.lines) {
                if (line.text.isBlank()) continue
                val y = top - line.baseline - lay.size * 0.12f
                cs.moveTo(b.x + line.x, y)
                cs.lineTo(b.x + line.x + line.width, y)
                cs.stroke()
            }
        }
    }

    private fun shape(cs: PDPageContentStream, s: Shape, h: Float) {
        val p = s.points
        if (p.size < 2) return
        cs.alpha(s.opacity)
        cs.setLineWidth(s.width)
        cs.setLineCapStyle(1) // round
        cs.setLineJoinStyle(1)
        cs.strokeColor(s.color)
        cs.moveTo(p[0], h - p[1])
        if (p.size == 2) cs.lineTo(p[0] + 0.01f, h - p[1])
        for (i in 1 until p.size / 2) cs.lineTo(p[2 * i], h - p[2 * i + 1])
        cs.stroke()
    }
}
