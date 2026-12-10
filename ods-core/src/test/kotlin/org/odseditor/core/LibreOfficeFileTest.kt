package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Edits a real LibreOffice file. Runs only when ODS_SAMPLE names one (a copy made from a CSV
 * with Species,DBH,Height rows and SUM/AVERAGE in row 5); writes ODS_SAMPLE_OUT for
 * LibreOffice to read back (see docs/TESTING.md).
 */
class LibreOfficeFileTest {
    @Test
    fun editRealFile() {
        val path = System.getenv("ODS_SAMPLE")
        assumeTrue(path != null && File(path).exists())
        val doc = OdsDocument.load(File(path!!).readBytes())
        val s = doc.sheets[0]
        assertEquals("Fd", s.info(1, 0).display)
        assertEquals("=SUM(B2:B4)", s.info(4, 1).input)
        doc.setInput(0, 1, 1, "50", true)              // B2 32.5 -> 50
        doc.format(0, CellRange(0, 0, 0, 2), StyleChange.Bold(true))
        doc.format(0, CellRange(4, 0, 4, 2), StyleChange.Background(0xFFFF00))
        doc.setInput(0, 9, 4, "note far away", true)  // E10
        doc.setInput(0, 5, 1, "=MAX(B2:B4)-MIN(B2:B4)", true)
        assertEquals("109.2", s.info(4, 1).display)
        File(System.getenv("ODS_SAMPLE_OUT") ?: "$path.out.ods").writeBytes(doc.save())
    }

    @Test
    fun insertInRealFile() {
        val path = System.getenv("ODS_SAMPLE")
        assumeTrue(path != null && File(path).exists())
        val doc = OdsDocument.load(File(path!!).readBytes())
        val rowsBefore = doc.sheets[0].rowTotal
        val colsBefore = doc.sheets[0].colTotal
        doc.insertRows(0, 2, 1)       // above Cw
        doc.insertColumns(0, 1, 1)    // before DBH
        doc.setInput(0, 2, 0, "Pl", true)
        doc.setInput(0, 2, 2, "25", true)
        assertEquals("=SUM(C2:C5)", doc.sheets[0].info(5, 2).input)
        assertEquals("116.7", doc.sheets[0].info(5, 2).display)
        assertEquals(true, doc.sheets[0].rowTotal <= rowsBefore + 1)
        assertEquals(true, doc.sheets[0].colTotal <= colsBefore + 1)
        File(System.getenv("ODS_SAMPLE_OUT2") ?: "$path.ins.ods").writeBytes(doc.save())
    }

    @Test
    fun deleteAndUndoInRealFile() {
        val path = System.getenv("ODS_SAMPLE")
        assumeTrue(path != null && File(path).exists())
        val doc = OdsDocument.load(File(path!!).readBytes())
        doc.deleteRows(0, 2, 1)       // Cw goes
        doc.deleteColumns(0, 2, 1)    // Height goes
        assertEquals("=SUM(B2:B3)", doc.sheets[0].info(3, 1).input)
        assertEquals("50.7", doc.sheets[0].info(3, 1).display)
        doc.setInput(0, 0, 0, "Tree", true)
        doc.undo()
        assertEquals("Species", doc.sheets[0].info(0, 0).display)
        File(System.getenv("ODS_SAMPLE_OUT3") ?: "$path.del.ods").writeBytes(doc.save())
    }
}
