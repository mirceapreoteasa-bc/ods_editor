package org.odseditor.app

import android.content.Context
import android.net.Uri
import org.odseditor.pdf.Snapshot
import org.odseditor.pdf.SnapshotText
import java.io.File
import java.util.Properties

/**
 * The unsaved changes to a PDF (text boxes, drawings, form values) and the PDF they belong to,
 * kept in the app's own storage while editing, so nothing is lost when Android closes the app.
 * Offered back at the next start; removed after Save and when the changes are dropped.
 */
class PdfRecovery(ctx: Context) {
    class Info(val uri: Uri?, val name: String, val time: Long)

    private val dir = File(ctx.filesDir, "pdf-recovery").apply { mkdirs() }
    val source = File(dir, "source.pdf")
    private val state = File(dir, "state.txt")
    private val meta = File(dir, "info.properties")
    /** Which file [source] is a copy of (its path and size), so it is copied once per file. */
    private var copied: String? = null

    @Synchronized
    fun write(from: File, uri: Uri?, name: String, s: Snapshot) {
        val key = from.path + ":" + from.length() + ":" + from.lastModified()
        if (copied != key || !source.exists()) {
            val tmp = File(dir, "source.tmp")
            from.copyTo(tmp, true)
            tmp.renameTo(source)
            copied = key
        }
        val tmp = File(dir, "state.tmp")
        tmp.writeText(SnapshotText.write(s))
        tmp.renameTo(state)
        Properties().apply {
            setProperty("uri", uri?.toString() ?: "")
            setProperty("name", name)
            setProperty("time", System.currentTimeMillis().toString())
            File(dir, "info.tmp").outputStream().use { store(it, null) }
        }
        File(dir, "info.tmp").renameTo(meta)
    }

    fun info(): Info? {
        if (!state.exists() || !source.exists() || !meta.exists()) return null
        val p = runCatching { Properties().apply { meta.inputStream().use { load(it) } } }.getOrNull() ?: return null
        val uri = p.getProperty("uri").takeIf { !it.isNullOrBlank() }?.let { Uri.parse(it) }
        return Info(uri, p.getProperty("name") ?: "Document.pdf", p.getProperty("time")?.toLongOrNull() ?: 0L)
    }

    fun snapshot(): Snapshot = SnapshotText.read(state.readText())

    @Synchronized
    fun clear() {
        state.delete(); meta.delete(); source.delete(); copied = null
    }
}
