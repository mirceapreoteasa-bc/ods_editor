package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.random.Random

class PartialRecalcTest {
    private fun shown(d: OdsDocument) = d.sheets.flatMap { s -> (0 until 30).flatMap { r -> (0 until 8).map { c -> s.info(r, c).display } } }

    @Test
    fun onlyTheFormulasThatUseTheCellChangeAndResultsMatchAFullRecalc() {
        val d = OdsDocument.newSpreadsheet()
        val s2 = d.addSheet("Two")
        for (r in 0 until 20) d.setInput(0, r, 0, "${r + 1}", true)
        for (r in 0 until 20) d.setInput(0, r, 1, "=A${r + 1}*2", true)                 // B = 2A
        d.setInput(0, 0, 2, "=B1", true)                                               // running total in C
        for (r in 1 until 20) d.setInput(0, r, 2, "=C$r+B${r + 1}", true)
        d.setInput(0, 0, 3, "=SUM(A1:A20)", true)
        d.setInput(0, 1, 3, "=COUNTA(A:A)", true)
        d.setInput(0, 2, 3, "=IF(D1>100,\"big\",\"small\")", true)
        d.setInput(s2, 0, 0, "=Sheet1!D1+1", true)
        d.setInput(0, 3, 3, "=Two!A1*10", true)
        d.setInput(0, 4, 3, "=INDIRECT(\"A\"&2)", true)
        d.setInput(0, 5, 3, "=SUMIF(A1:A20,\">5\",B1:B20)", true)
        val rnd = Random(7)
        repeat(60) {
            val r = rnd.nextInt(0, 25)
            val v = if (rnd.nextInt(5) == 0) "" else "${rnd.nextInt(-50, 50)}"
            d.setInput(0, r, 0, v, true)
            val quick = shown(d)
            d.recalculate()
            assertEquals(shown(d), quick, "after A${r + 1} = '$v'")
        }
        // a formula changed into a value: the cells using it follow
        d.setInput(0, 0, 1, "1000", true)
        val quick = shown(d); d.recalculate(); assertEquals(shown(d), quick)
        // undo goes back cleanly too
        d.undo(); val q2 = shown(d); d.recalculate(); assertEquals(shown(d), q2)
    }
}
