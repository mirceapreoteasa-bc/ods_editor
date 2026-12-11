package org.odseditor.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Reading and writing the zip of an OpenDocument file (.ods and .odt alike). */
object OdfPackage {
    const val MIME_ODS = "application/vnd.oasis.opendocument.spreadsheet"
    const val MIME_ODT = "application/vnd.oasis.opendocument.text"
    const val MAX_ENTRY_BYTES = 48L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 160L * 1024 * 1024
    const val MAX_ENTRIES = 5_000

    /** All parts of the zip, in their order, with size limits fit for a phone. */
    internal fun read(bytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
                while (true) {
                    val e = zin.nextEntry ?: break
                    if (entries.size >= MAX_ENTRIES) throw OdsFormatException("Too many parts in the file")
                    if (e.name.contains("..") || e.name.startsWith("/")) throw OdsFormatException("Bad part name ${e.name}")
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(32 * 1024)
                    var size = 0L
                    while (true) {
                        val n = zin.read(chunk)
                        if (n < 0) break
                        size += n; total += n
                        if (size > MAX_ENTRY_BYTES) throw OdsFormatException("${e.name} is too large to open on a phone")
                        if (total > MAX_TOTAL_BYTES) throw OdsFormatException("The file is too large to open on a phone")
                        buf.write(chunk, 0, n)
                    }
                    entries[e.name] = buf.toByteArray()
                }
            }
        } catch (e: OdsFormatException) {
            throw e
        } catch (e: Exception) {
            throw OdsFormatException("Not a readable OpenDocument file (${e.message ?: e.javaClass.simpleName})")
        }
        if (entries.isEmpty()) throw OdsFormatException("Not an OpenDocument file: it is not a zip package")
        return entries
    }

    fun mimeOf(entries: Map<String, ByteArray>): String? = entries["mimetype"]?.toString(Charsets.US_ASCII)?.trim()

    /** "ods", "odt" or null, from the mimetype part (or the body of content.xml when that part is missing). */
    fun kind(bytes: ByteArray): String? {
        val entries = read(bytes)
        val mime = mimeOf(entries)
        if (mime != null) return when {
            mime.startsWith(MIME_ODS) -> "ods"
            mime.startsWith(MIME_ODT) -> "odt"
            else -> null
        }
        val content = entries["content.xml"]?.toString(Charsets.UTF_8) ?: return null
        return when {
            content.contains("office:spreadsheet") -> "ods"
            content.contains("office:text") -> "odt"
            else -> null
        }
    }

    /** Writes the parts back: mimetype first and uncompressed, as the format wants. */
    internal fun write(entries: Map<String, ByteArray>, defaultMime: String, replace: (String) -> ByteArray?): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            val mimetype = entries["mimetype"] ?: defaultMime.toByteArray(Charsets.US_ASCII)
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimetype.size.toLong()
                compressedSize = mimetype.size.toLong()
                crc = CRC32().also { it.update(mimetype) }.value
            })
            zip.write(mimetype)
            zip.closeEntry()
            for ((name, bytes) in entries) {
                if (name == "mimetype") continue
                zip.putNextEntry(ZipEntry(name))
                zip.write(replace(name) ?: bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
