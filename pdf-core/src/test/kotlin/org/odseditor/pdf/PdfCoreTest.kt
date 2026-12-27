package org.odseditor.pdf

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PdfCoreTest {
    /** Every character 0.5 pt wide per 1 pt of size; no "~". */
    private object Fixed : FontFace {
        override val key = "fixed"
        override val ascent = 0.8f
        override val descent = 0.2f
        override val lineHeight = 1.15f
        override fun has(cp: Int) = cp != '~'.code
        override fun width(cp: Int) = 0.5f
    }
    private val fonts = FontSource { _, _, _ -> Fixed }

    @Test
    fun wrapKeepsLinesInsideTheWidth() {
        val lines = TextLayout.wrap("The quick brown fox jumps over the lazy dog again and again", Fixed, 12f, 100f)
        assertTrue(lines.size > 2)
        lines.forEach { assertTrue(Fixed.width(it, 12f) <= 100.01f, it) }
        assertEquals("The quick brown fox jumps over the lazy dog again and again", lines.joinToString(" "))
        val long = TextLayout.wrap("Supercalifragilisticexpialidocious", Fixed, 12f, 50f)
        assertTrue(long.size > 1)
        assertEquals("Supercalifragilisticexpialidocious", long.joinToString(""))
        assertEquals(listOf("a", "", "b"), TextLayout.wrap("a\n\nb", Fixed, 12f, 100f))
    }

    @Test
    fun shrinkMakesTheTextFit() {
        val text = "This sentence is too long for a small box at this size."
        val wrap = TextLayout.layout(TextBox(0, Box(0f, 0f, 120f, 30f), text, TextStyle(size = 14f)), fonts)
        assertTrue(wrap.overflow)
        assertEquals(14f, wrap.size)
        val shrink = TextLayout.layout(TextBox(0, Box(0f, 0f, 120f, 30f), text, TextStyle(size = 14f, fit = Fit.SHRINK)), fonts)
        assertFalse(shrink.overflow)
        assertTrue(shrink.size < 14f)
        assertEquals(text, shrink.lines.joinToString(" ") { it.text })
    }

    @Test
    fun alignmentAndMissingCharacters() {
        val box = Box(0f, 0f, 104f, 40f)
        val right = TextLayout.layout(TextBox(0, box, "abcd", TextStyle(size = 10f, align = HAlign.RIGHT)), fonts)
        assertEquals(104f - TextLayout.PAD - 20f, right.lines[0].x, 0.01f)
        val centre = TextLayout.layout(TextBox(0, box, "abcd", TextStyle(size = 10f, align = HAlign.CENTER)), fonts)
        assertEquals(TextLayout.PAD + 40f, centre.lines[0].x, 0.01f)
        assertEquals("a?b", Fixed.clean("a~b"))
    }

    @Test
    fun pageSpaceTurnsAndCrops() {
        // Letter page, crop box moved by (10, 20)
        for (rot in listOf(0, 90, 180, 270, -90, 450)) {
            val s = PageSpace(rot, 10f, 20f, 612f, 792f)
            val turned = s.rotation == 90 || s.rotation == 270
            assertEquals(if (turned) 792f else 612f, s.width)
            for ((x, y) in listOf(0f to 0f, 100f to 50f, s.width to s.height)) {
                val p = s.toPdf(x, y)
                val back = s.toShown(p[0], p[1])
                assertEquals(x, back[0], 0.01f); assertEquals(y, back[1], 0.01f)
                // every shown point lands inside the crop box
                assertTrue(p[0] in 9.99f..622.01f && p[1] in 19.99f..812.01f, "rot $rot: ${p.toList()}")
            }
        }
        // not turned: the top-left shown corner is the crop box's top-left
        assertEquals(listOf(10f, 812f), PageSpace(0, 10f, 20f, 612f, 792f).toPdf(0f, 0f).toList())
        // turned 90 (clockwise): the shown top-left is the PDF lower-left
        assertEquals(listOf(10f, 20f), PageSpace(90, 10f, 20f, 612f, 792f).toPdf(0f, 0f).toList())
        val b = PageSpace(0, 0f, 0f, 612f, 792f).boxToShown(100f, 700f, 200f, 720f)
        assertEquals(Box(100f, 72f, 100f, 20f), b)
    }

    @Test
    fun undoAndRedo() {
        val h = History()
        val a = Snapshot(emptyList(), emptyMap())
        val b = Snapshot(listOf(TextBox(0, Box(1f, 2f, 3f, 4f), "x")), emptyMap())
        val c = Snapshot(b.overlays, mapOf("name" to "Pat"))
        h.checkpoint(a); h.checkpoint(b)
        assertEquals(b, h.undo(c))
        assertEquals(a, h.undo(b))
        assertNull(h.undo(a))
        assertEquals(b, h.redo(a))
        h.checkpoint(b) // a new change drops the redo steps
        assertFalse(h.canRedo)
    }

    @Test
    fun snapshotSurvivesAsText() {
        val s = Snapshot(
            listOf(
                TextBox(2, Box(10f, 20.5f, 100f, 40f), "Two | lines\nwith ünïcode", TextStyle(FontNames.SERIF, 14.5f, bold = true, italic = true,
                    color = 0x1976D2, align = HAlign.CENTER, fit = Fit.SHRINK, background = 0xFFFFFF)),
                Shape(0, ShapeKind.PEN, listOf(1f, 2f, 3.5f, 4f), 0xD32F2F, 2f),
                Shape.highlight(1, listOf(5f, 5f, 50f, 5f)),
            ),
            mapOf("form.name" to "Pat | Lee", "agree" to "Yes"),
        )
        assertEquals(s, SnapshotText.read(SnapshotText.write(s)))
    }

    @Test
    fun fontFiles() {
        assertEquals("LiberationSerif-BoldItalic.ttf", FontNames.file(FontNames.SERIF, true, true))
        assertEquals("LiberationSans-Regular.ttf", FontNames.file("Unknown", false, false))
    }
}
