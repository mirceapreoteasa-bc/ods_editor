package org.odseditor.pdf

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.Closeable
import java.io.File

/**
 * A PDF opened for editing. At most [MEMORY] bytes of it are held in memory, the rest in a
 * temporary file in [scratch], so big files do not use up a phone's memory.
 */
class PdfDoc private constructor(val doc: PDDocument, val wasLocked: Boolean) : Closeable {
    companion object {
        const val MEMORY = 32L shl 20

        /** Opens [file]; fails with [PdfLockedException] when it needs a password to open. */
        fun open(file: File, scratch: File): PdfDoc {
            val doc = try {
                PDDocument.load(file, MemoryUsageSetting.setupMixed(MEMORY).setTempDir(scratch))
            } catch (e: InvalidPasswordException) {
                throw PdfLockedException()
            }
            val locked = doc.isEncrypted
            // locked only against changes: the saved copy is written without the lock
            if (locked) doc.isAllSecurityToBeRemoved = true
            return PdfDoc(doc, locked)
        }
    }

    val pageCount: Int get() = doc.numberOfPages

    fun space(page: Int): PageSpace = pageSpace(doc.getPage(page))

    fun form(): PdfForms.Read = PdfForms.read(doc)

    /**
     * Writes the form [values] and the [overlays] into the document and saves it to [out].
     * The document is changed by this: open the saved file again to go on editing.
     * Returns the labels of fields that could not be filled.
     */
    fun save(out: File, overlays: List<Overlay>, values: Map<String, String>, fonts: TtfFonts): List<String> {
        val failed = PdfForms.fill(doc, values)
        Flatten.apply(doc, overlays, fonts)
        doc.save(out)
        return failed
    }

    override fun close() = doc.close()
}

class PdfLockedException : Exception("This PDF needs a password to open. The app cannot edit it.")
