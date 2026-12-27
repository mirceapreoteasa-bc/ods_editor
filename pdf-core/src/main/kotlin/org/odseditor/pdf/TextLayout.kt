package org.odseditor.pdf

// Copied from the desktop pdf_editor (pdf-core/TextLayout.kt); fonts come through a FontSource.

/**
 * Where each line of a text box goes. Worked out once here and used both for the screen and
 * for the saved PDF, so the two agree.
 */
class LaidOut(
    /** Font size used (smaller than asked for when the box is set to shrink). */
    val size: Float,
    val face: FontFace,
    val lines: List<Line>,
    /** True when the text does not fit the box (lines below the box are left out). */
    val overflow: Boolean,
) {
    /** [x] from the box's left side; [baseline] from the box's top; [width] of the text. */
    class Line(val text: String, val x: Float, val baseline: Float, val width: Float)
}

object TextLayout {
    /** Space between the box edge and the text, in points. */
    const val PAD = 2f
    /** Smallest size Shrink goes down to. */
    const val MIN_SIZE = 3f

    fun layout(t: TextBox, fonts: FontSource): LaidOut {
        val st = t.style
        val face = fonts.face(st.font, st.bold, st.italic)
        val text = face.clean(t.text)
        var size = st.size
        var result = place(text, t.box, st, face, size)
        if (st.fit == Fit.SHRINK) {
            // biggest size (in 0.25 pt steps) at which everything fits
            while (result.overflow && size > MIN_SIZE) {
                size = maxOf(MIN_SIZE, size - if (size > 12f) 0.5f else 0.25f)
                result = place(text, t.box, st, face, size)
            }
        }
        return result
    }

    /** Lines of [text] wrapped to [width] points at [size]. Breaks at spaces; a word longer than a line is cut. */
    fun wrap(text: String, face: FontFace, size: Float, width: Float): List<String> {
        val out = ArrayList<String>()
        for (para in text.split('\n')) {
            if (para.isEmpty()) { out.add(""); continue }
            var line = StringBuilder()
            var lineW = 0f
            var broke = false
            val words = splitKeepingSpaces(para)
            for (w in words) {
                val ww = face.width(w, size)
                if (line.isNotEmpty() && lineW + ww > width && w.isNotBlank()) {
                    out.add(line.toString().trimEnd())
                    line = StringBuilder(); lineW = 0f; broke = true
                }
                if (line.isEmpty() && w.isBlank() && broke) continue // no leading space after a break
                if (line.isEmpty() && ww > width && w.isNotBlank()) {
                    // a word wider than the box: cut it into pieces that fit
                    var rest = w
                    while (rest.isNotEmpty()) {
                        var n = 1
                        while (n < rest.length && face.width(rest.substring(0, n + 1), size) <= width) n++
                        val piece = rest.substring(0, n)
                        rest = rest.substring(n)
                        if (rest.isEmpty()) { line.append(piece); lineW = face.width(piece, size) }
                        else { out.add(piece); broke = true }
                    }
                    continue
                }
                line.append(w); lineW += ww
            }
            out.add(line.toString().trimEnd())
        }
        return out
    }

    private fun splitKeepingSpaces(s: String): List<String> {
        val out = ArrayList<String>()
        val b = StringBuilder()
        for (c in s) {
            if (c == ' ') {
                if (b.isNotEmpty() && b.last() != ' ') { out.add(b.toString()); b.clear() }
                b.append(c)
            } else {
                if (b.isNotEmpty() && b.last() == ' ') { out.add(b.toString()); b.clear() }
                b.append(c)
            }
        }
        if (b.isNotEmpty()) out.add(b.toString())
        return out
    }

    private fun place(text: String, box: Box, st: TextStyle, face: FontFace, size: Float): LaidOut {
        val innerW = maxOf(1f, box.w - 2 * PAD)
        val innerH = maxOf(1f, box.h - 2 * PAD)
        val wrapped = wrap(text, face, size, innerW)
        val lineH = face.lineHeight * size * st.spacing
        val totalH = if (wrapped.isEmpty()) 0f else lineH * (wrapped.size - 1) + (face.ascent + face.descent) * size
        val fitCount = if (totalH <= innerH + 0.01f) wrapped.size
        else maxOf(0, ((innerH - (face.ascent + face.descent) * size) / lineH).toInt() + 1).coerceAtMost(wrapped.size)
        val widest = wrapped.maxOfOrNull { face.width(it, size) } ?: 0f
        val overflow = fitCount < wrapped.size || widest > innerW + 0.01f
        val shown = wrapped.take(fitCount)
        val shownH = if (shown.isEmpty()) 0f else lineH * (shown.size - 1) + (face.ascent + face.descent) * size
        val top = PAD + when (st.valign) {
            VAlign.TOP -> 0f
            VAlign.MIDDLE -> (innerH - shownH) / 2
            VAlign.BOTTOM -> innerH - shownH
        }
        val lines = shown.mapIndexed { i, s ->
            val w = face.width(s, size)
            val x = PAD + when (st.align) {
                HAlign.LEFT -> 0f
                HAlign.CENTER -> (innerW - w) / 2
                HAlign.RIGHT -> innerW - w
            }
            LaidOut.Line(s, x, top + face.ascent * size + i * lineH, w)
        }
        return LaidOut(size, face, lines, overflow)
    }
}
