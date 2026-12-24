package org.odseditor.app

import android.content.Context
import android.net.Uri
import org.odseditor.core.convert.DocFormat
import org.odseditor.core.convert.TextEncoding
import java.io.File
import java.util.Properties

/**
 * A copy of the open document with its unsaved changes, kept in the app's own storage, so that
 * nothing is lost when Android closes the app in the background (or it crashes). Written every
 * minute while there are unsaved changes and when the app goes to the background; removed after
 * Save and when the document is closed. Offered back when the app starts again.
 */
class Recovery(ctx: Context) {
    /** [kind]: what the kept bytes are (ods / odt); [format]: the kind of file to save them as. */
    class Info(val uri: Uri?, val name: String, val kind: String, val time: Long, val sheet: Int,
               val format: DocFormat? = null, val encoding: TextEncoding? = null)

    private val dir = File(ctx.filesDir, "recovery").apply { mkdirs() }
    private val data = File(dir, "document.bin")
    private val meta = File(dir, "info.properties")
    /** The .dbf the changes belong to, as it was opened: saving needs it, and the app may not be let read the file again. */
    private val table = File(dir, "table.dbf")

    /** Writes [bytes] and the facts about them; a half-written copy never replaces a whole one. */
    @Synchronized
    fun write(bytes: ByteArray, uri: Uri?, name: String, kind: String, sheet: Int, format: DocFormat, encoding: TextEncoding?, original: ByteArray? = null) {
        val tmp = File(dir, "document.tmp")
        tmp.writeBytes(bytes)
        val props = Properties().apply {
            setProperty("uri", uri?.toString() ?: "")
            setProperty("name", name)
            setProperty("kind", kind)
            setProperty("time", System.currentTimeMillis().toString())
            setProperty("sheet", sheet.toString())
            setProperty("format", format.name)
            if (encoding != null) {
                setProperty("charset", encoding.charset)
                setProperty("bom", encoding.bom.toString())
                setProperty("newline", if (encoding.newline == "\r\n") "crlf" else "lf")
                setProperty("lastline", encoding.finalNewline.toString())
            }
        }
        val tmpMeta = File(dir, "info.tmp")
        tmpMeta.outputStream().use { props.store(it, "ods_editor recovery") }
        val tmpTable = File(dir, "table.tmp")
        if (original != null) tmpTable.writeBytes(original)
        meta.delete()                // no info = no copy, while the two are swapped
        if (!tmp.renameTo(data)) { data.delete(); tmp.renameTo(data) }
        table.delete()
        if (original != null) tmpTable.renameTo(table)
        tmpMeta.renameTo(meta)
    }

    @Synchronized
    fun info(): Info? {
        if (!meta.exists() || !data.exists()) return null
        return runCatching {
            val p = Properties().apply { meta.inputStream().use { load(it) } }
            Info(p.getProperty("uri").takeIf { !it.isNullOrBlank() }?.let(Uri::parse),
                p.getProperty("name") ?: "Document", p.getProperty("kind") ?: "ods",
                p.getProperty("time")?.toLongOrNull() ?: data.lastModified(),
                p.getProperty("sheet")?.toIntOrNull() ?: 0,
                p.getProperty("format")?.let { f -> DocFormat.entries.firstOrNull { it.name == f } },
                p.getProperty("charset")?.let { TextEncoding(it, p.getProperty("bom") == "true", if (p.getProperty("newline") == "crlf") "\r\n" else "\n", p.getProperty("lastline") != "false") })
        }.getOrNull()
    }

    @Synchronized
    fun bytes(): ByteArray = data.readBytes()

    @Synchronized
    fun table(): ByteArray? = table.takeIf { it.exists() }?.readBytes()

    @Synchronized
    fun clear() {
        meta.delete(); data.delete(); table.delete()
    }
}
