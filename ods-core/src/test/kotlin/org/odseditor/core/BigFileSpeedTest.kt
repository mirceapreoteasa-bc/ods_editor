package org.odseditor.core

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/** Timings with big real files: BIG_ODS=/path/x.ods BIG_ODT=/path/y.odt ./gradlew :ods-core:test */
class BigFileSpeedTest {
    private fun ms(start: Long) = (System.nanoTime() - start) / 1_000_000

    @Test
    fun bigSpreadsheet() {
        val path = System.getenv("BIG_ODS"); assumeTrue(path != null)
        val bytes = File(path!!).readBytes()
        repeat(2) { round ->
            var t = System.nanoTime()
            val d = OdsDocument.load(bytes)
            val load = ms(t)
            t = System.nanoTime()
            for (r in 0 until 100) d.setInput(0, r * 40, 3, "${r + 1}.5", true)
            val edits = ms(t)
            t = System.nanoTime()
            for (r in 0 until 100) d.setInput(0, r * 40 + 1, 3, "${r + 1}.5", false)
            val noRecalc = ms(t)
            t = System.nanoTime(); val n = d.recalculate(); val recalc = ms(t)
            t = System.nanoTime(); d.undo(); val undo = ms(t)
            println("   100 edits without recalc $noRecalc ms; one full recalculation $recalc ms ($n changed); formulas: ${d.sheets[0].let { s -> (0 until s.usedRows).count { s.formula(it, 6) != null } }}")
            t = System.nanoTime(); val out = d.save(); val save = ms(t)
            t = System.nanoTime(); var xml = ByteArray(0); repeat(20) { xml = Xml.serialize(d.content) }; val ser = ms(t) / 20.0
            t = System.nanoTime(); repeat(20) { val o = java.io.ByteArrayOutputStream(); java.util.zip.DeflaterOutputStream(o, java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED)).use { it.write(xml) } }; val pk = ms(t) / 20.0
            println("   content.xml ${xml.size / 1024} KB: serialize $ser ms, deflate $pk ms")
            println("ODS round $round: ${d.sheets[0].usedRows} rows; load $load ms, 100 edits with recalc $edits ms, undo $undo ms, save $save ms (${out.size / 1024} KB)")
        }
    }

    @Test
    fun bigText() {
        val path = System.getenv("BIG_ODT"); assumeTrue(path != null)
        val bytes = File(path!!).readBytes()
        repeat(2) { round ->
            var t = System.nanoTime()
            val d = OdtDocument.load(bytes)
            val load = ms(t)
            t = System.nanoTime()
            var chars = 0
            for (p in d.paragraphs) chars += d.text(p).length
            val read = ms(t)
            t = System.nanoTime()
            for (i in 0 until 50) { val p = d.paragraphs[i * 30]; d.setRuns(p, d.runs(p) + TextRun(" x", d.paragraphLook(p))) }
            val edits = ms(t)
            t = System.nanoTime(); val out = d.save(); val save = ms(t)
            println("ODT round $round: ${d.paragraphs.size} paragraphs, $chars characters; load $load ms, read all $read ms, 50 edits $edits ms, save $save ms (${out.size / 1024} KB)")
        }
    }
}
