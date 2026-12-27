package org.odseditor.core.convert

import org.odseditor.core.ListKind
import org.odseditor.core.OdsFormatException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * How a plain text file was stored, so saving writes it back the same way: the character set,
 * whether it began with a byte-order mark, the line ending ("\r\n", "\n" or "\r"), and whether
 * the last line had one.
 */
data class TextEncoding(val charset: String = "UTF-8", val bom: Boolean = false, val newline: String = System.lineSeparator().let { if (it == "\r\n") it else "\n" },
                        val finalNewline: Boolean = true) {
    companion object { val DEFAULT = TextEncoding("UTF-8", false, "\n") }
}

/** Plain text files (.txt, and BAF_cap's .dat files, which are text with another extension). */
object PlainText {
    const val MAX_BYTES = 20 * 1024 * 1024

    /** The text and how it was stored. UTF-8 / UTF-16 by their marks, else UTF-8 when valid, else Windows-1252. */
    fun decode(bytes: ByteArray): Pair<String, TextEncoding> {
        if (bytes.size > MAX_BYTES) throw OdsFormatException("The text file is too large to open on a phone (over 20 MB)")
        val (text, cs, bom) = when {
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
                Triple(String(bytes, 3, bytes.size - 3, Charsets.UTF_8), "UTF-8", true)
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                Triple(String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE), "UTF-16LE", true)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                Triple(String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE), "UTF-16BE", true)
            else -> {
                val strict = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                try {
                    Triple(strict.decode(ByteBuffer.wrap(bytes)).toString(), "UTF-8", false)
                } catch (e: CharacterCodingException) {
                    Triple(String(bytes, Charset.forName("windows-1252")), "windows-1252", false)
                }
            }
        }
        val crlf = text.indexOf("\r\n")
        val lf = text.indexOf('\n')
        val cr = text.indexOf('\r')
        val newline = when {
            crlf >= 0 && crlf <= lf -> "\r\n"
            lf >= 0 -> "\n"
            cr >= 0 -> "\r"
            else -> TextEncoding.DEFAULT.newline
        }
        return text to TextEncoding(cs, bom, newline, text.endsWith('\n') || text.endsWith('\r'))
    }

    /** True when the bytes look like text (no NUL bytes outside UTF-16, few control characters). */
    fun looksLikeText(bytes: ByteArray): Boolean {
        if (bytes.size >= 2 && ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) || (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))) return true
        val n = minOf(bytes.size, 8192)
        var bad = 0
        for (i in 0 until n) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return false
            if (b < 0x20 && b != 9 && b != 10 && b != 13 && b != 12 && b != 26) bad++
        }
        return bad <= n / 100
    }

    /** One paragraph per line. */
    fun toDoc(text: String): TextDocData {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').toMutableList()
        if (lines.size > 1 && lines.last().isEmpty()) lines.removeAt(lines.size - 1) // the file's last line ending
        return TextDocData(lines.map { ParaData(listOf(RunData(it))) })
    }

    /** The document as lines of text: tables as tab-separated rows, list items with their bullet or number. */
    fun fromDoc(doc: TextDocData): String {
        val lines = ArrayList<String>()
        blocks(doc.blocks, lines)
        return lines.joinToString("\n")
    }

    private fun blocks(bs: List<Block>, out: MutableList<String>) {
        val numbers = IntArray(11)
        for (b in bs) when (b) {
            is ParaData -> {
                val prefix = when (b.list) {
                    ListKind.NONE -> { numbers.fill(0); "" }
                    ListKind.BULLET -> "  ".repeat(b.listLevel - 1) + "• "
                    ListKind.NUMBER -> {
                        val lv = b.listLevel.coerceIn(1, 10)
                        numbers[lv]++
                        for (k in lv + 1..10) numbers[k] = 0
                        "  ".repeat(lv - 1) + "${numbers[lv]}. "
                    }
                }
                out.add(prefix + b.text)
            }
            is TableData -> for (row in b.rows) {
                out.add(row.sortedBy { it.first }.joinToString("\t") { (_, cell) ->
                    val inner = ArrayList<String>()
                    blocks(cell.blocks, inner)
                    inner.joinToString(" ")
                })
            }
        }
    }

    fun encode(text: String, enc: TextEncoding): ByteArray {
        val body = text.replace("\r\n", "\n").replace('\r', '\n').let { t ->
            if (enc.newline == "\n") t else t.replace("\n", enc.newline)
        } + if (enc.finalNewline) enc.newline else ""
        return raw(body, enc)
    }

    /** [text] as it is (line endings untouched) in [enc]'s character set, with its byte-order mark when it had one. */
    fun raw(text: String, enc: TextEncoding): ByteArray {
        val body = text
        val cs = runCatching { Charset.forName(enc.charset) }.getOrDefault(Charsets.UTF_8)
        val bytes = body.toByteArray(cs)
        if (!enc.bom) return bytes
        val mark = when (cs) {
            Charsets.UTF_8 -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
            Charsets.UTF_16LE -> byteArrayOf(0xFF.toByte(), 0xFE.toByte())
            Charsets.UTF_16BE -> byteArrayOf(0xFE.toByte(), 0xFF.toByte())
            else -> byteArrayOf()
        }
        return mark + bytes
    }

    /** True when every character of [text] can be written in [enc]'s character set. */
    fun fits(text: String, enc: TextEncoding): Boolean =
        runCatching { Charset.forName(enc.charset).newEncoder().canEncode(text) }.getOrDefault(true)
}
