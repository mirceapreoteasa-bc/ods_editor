package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.zip.ZipInputStream

/** LibreOffice shows formulas as Err:510 when the file does not declare the "of" prefix they use. */
class FormulaNamespaceTest {
    private fun content(b: ByteArray): String {
        ZipInputStream(b.inputStream()).use { z -> while (true) { val e = z.nextEntry ?: break; if (e.name == "content.xml") return String(z.readBytes()) } }
        return ""
    }

    @Test
    fun newSpreadsheetDeclaresTheFormulaPrefix() {
        val d = OdsDocument.newSpreadsheet()
        d.setInput(0, 0, 0, "10", recalcAll = true)
        d.setInput(0, 0, 1, "=A1*2", recalcAll = true)
        val c = content(d.save())
        assertTrue(c.contains("table:formula=\"of:=[.A1]*2\""))
        assertTrue(c.contains("xmlns:of=\"urn:oasis:names:tc:opendocument:xmlns:of:1.2\""))
    }

    @Test
    fun anOldFileWithoutThePrefixGetsItWhenItHasFormulas() {
        val d = OdsDocument.newSpreadsheet()
        val bare = String(d.save()).length // no formulas: nothing to add
        assertTrue(bare > 0)
        val doc = OdsDocument.load(d.save())
        doc.content.documentElement.removeAttributeNS(Ns.XMLNS, "of")
        doc.setInput(0, 2, 2, "=1+1", recalcAll = true)
        assertTrue(content(doc.save()).contains("xmlns:of="))
    }
}
