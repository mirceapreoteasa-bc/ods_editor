package org.odseditor.app

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.Properties

/**
 * A copy of the open document with its unsaved changes, kept in the app's own storage, so that
 * nothing is lost when Android closes the app in the background (or it crashes). Written every
 * minute while there are unsaved changes and when the app goes to the background; removed after
 * Save and when the document is closed. Offered back when the app starts again.
 */
class Recovery(ctx: Context) {
    class Info(val uri: Uri?, val name: String, val kind: String, val time: Long, val sheet: Int)

    private val dir = File(ctx.filesDir, "recovery").apply { mkdirs() }
    private val data = File(dir, "document.bin")
    private val meta = File(dir, "info.properties")

    /** Writes [bytes] and the facts about them; a half-written copy never replaces a whole one. */
    @Synchronized
    fun write(bytes: ByteArray, uri: Uri?, name: String, kind: String, sheet: Int) {
        val tmp = File(dir, "document.tmp")
        tmp.writeBytes(bytes)
        val props = Properties().apply {
            setProperty("uri", uri?.toString() ?: "")
            setProperty("name", name)
            setProperty("kind", kind)
            setProperty("time", System.currentTimeMillis().toString())
            setProperty("sheet", sheet.toString())
        }
        val tmpMeta = File(dir, "info.tmp")
        tmpMeta.outputStream().use { props.store(it, "ods_editor recovery") }
        meta.delete()                // no info = no copy, while the two are swapped
        if (!tmp.renameTo(data)) { data.delete(); tmp.renameTo(data) }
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
                p.getProperty("sheet")?.toIntOrNull() ?: 0)
        }.getOrNull()
    }

    @Synchronized
    fun bytes(): ByteArray = data.readBytes()

    @Synchronized
    fun clear() {
        meta.delete(); data.delete()
    }
}
