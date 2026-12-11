package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RunsTest {
    private val plain = TextLook()
    private val bold = TextLook(bold = true)
    private val runs = listOf(TextRun("Hello ", plain), TextRun("big", bold), TextRun(" world", plain))

    @Test
    fun splitInsideARun() {
        val (a, b) = Runs.split(runs, 7)
        assertEquals("Hello b", a.joinToString("") { it.text })
        assertEquals(listOf("ig", " world"), b.map { it.text })
        assertTrue(b[0].look.bold)
    }

    @Test
    fun restyleAcrossRuns() {
        val r = Runs.restyle(runs, 4, 10) { it.copy(italic = true) }
        assertEquals(listOf("Hell", "o ", "big", " ", "world"), r.map { it.text })
        assertEquals(listOf(false, true, true, true, false), r.map { it.look.italic })
    }

    @Test
    fun replaceKeepsLookAndSkipsObjects() {
        val withObj = runs + TextRun(TextRun.OBJ.toString(), plain, objectId = 3, label = "[picture]") + TextRun("o", plain)
        val (r, n) = Runs.replaceAll(withObj, "O", "0")
        assertEquals(3, n)
        assertEquals("Hell0 big w0rld￼0", r.joinToString("") { it.text })
        assertEquals(3, r.first { it.isObject }.objectId)
        val (r2, n2) = Runs.replaceAll(runs, "big", "small")
        assertEquals(1, n2)
        assertTrue(r2.first { it.text == "small" }.look.bold)
    }
}
