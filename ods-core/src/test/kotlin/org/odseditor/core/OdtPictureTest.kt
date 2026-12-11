package org.odseditor.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.zip.ZipInputStream

class OdtPictureTest {
    private fun part(bytes: ByteArray, name: String): ByteArray? {
        ZipInputStream(bytes.inputStream()).use { z ->
            while (true) { val e = z.nextEntry ?: return null; if (e.name == name) return z.readBytes() }
        }
    }

    @Test
    fun insertAPictureAndReadItBack() {
        val d = OdtDocument.newText()
        d.setRuns(d.paragraphs[0], listOf(TextRun("Photo:", d.paragraphLook(d.paragraphs[0]))))
        val img = byteArrayOf(-1, -40, -1, 1, 2, 3)   // starts like a JPEG
        val p = d.insertPicture(d.paragraphs[0], img, "image/jpeg", 12.0, 9.0)
        assertEquals(2, d.paragraphs.size)
        val run = d.runs(p).single()
        assertTrue(run.isObject)
        val pic = d.picture(run.objectId)!!
        assertArrayEquals(img, pic.bytes)
        assertEquals(12.0, pic.widthCm!!, 0.001)
        assertEquals(ParaAlign.CENTER, d.paragraphAlign(p))

        val saved = d.save()
        assertArrayEquals(img, part(saved, "Pictures/picW1.jpg"))
        assertTrue(String(part(saved, "META-INF/manifest.xml")!!).contains("Pictures/picW1.jpg"))
        val back = OdtDocument.load(saved)
        val r2 = back.runs(back.paragraphs[1]).single()
        assertArrayEquals(img, back.picture(r2.objectId)!!.bytes)
        // a second picture gets its own file
        back.insertPicture(back.paragraphs[1], byteArrayOf(9), "image/png", 2.0, 2.0)
        assertTrue(part(back.save(), "Pictures/picW1.png") != null)
        // undo takes the paragraph away
        d.undo()
        assertEquals(1, d.paragraphs.size)
    }

    @Test
    fun pictureAfterAListItemGoesAfterTheList() {
        val d = OdtDocument.newText()
        d.setRuns(d.paragraphs[0], listOf(TextRun("a", d.paragraphLook(d.paragraphs[0]))))
        d.setList(d.paragraphs, ListKind.BULLET)
        val p = d.insertPicture(d.paragraphs[0], byteArrayOf(1), "image/png", 1.0, 1.0)
        assertEquals(null, p.listMark)
        assertEquals(0, p.listLevel)
    }
}
