package org.odseditor.core.convert

import org.odseditor.core.CellLook
import org.odseditor.core.ListKind
import org.odseditor.core.ParaAlign
import org.odseditor.core.ParaKind
import org.odseditor.core.TextLook
import org.odseditor.core.Value

/*
 * A plain model of a spreadsheet and of a text document, between the OpenDocument files the
 * editor works on and the other formats (xlsx, xls, docx, doc, txt). A foreign file is read into
 * this model and turned into an .ods / .odt package; saving goes the other way. Only what the
 * editor can show and change is carried over: values, formulas, the basic look of cells and text,
 * lists, tables and pictures.
 */

/** One cell. [formula] is in the user's form ("=SUM(A1:B2)"); [value] is its last result. */
data class CellData(
    val value: Value,
    val formula: String? = null,
    val look: CellLook = CellLook(),
    /** Fixed decimals of the number format (null = general), and thousands grouping. */
    val decimals: Int? = null,
    val grouping: Boolean = false,
)

class SheetData(val name: String) {
    /** (row, col) -> cell, both 0-based. */
    val cells = HashMap<Long, CellData>()
    /** Column widths in cm by column, when not the default. */
    val colWidthsCm = HashMap<Int, Double>()
    /** Row heights in cm by row, when not the default. */
    val rowHeightsCm = HashMap<Int, Double>()
    val merges = ArrayList<IntArray>() // r1, c1, r2, c2

    fun put(r: Int, c: Int, d: CellData) { cells[key(r, c)] = d }
    fun get(r: Int, c: Int): CellData? = cells[key(r, c)]
    val rowCount: Int get() = cells.keys.maxOfOrNull { (it ushr 20).toInt() + 1 } ?: 0
    val colCount: Int get() = cells.keys.maxOfOrNull { (it and 0xFFFFF).toInt() + 1 } ?: 0

    companion object {
        fun key(r: Int, c: Int): Long = (r.toLong() shl 20) or c.toLong()
        fun row(k: Long) = (k ushr 20).toInt()
        fun col(k: Long) = (k and 0xFFFFF).toInt()
    }
}

class WorkbookData(val sheets: MutableList<SheetData> = ArrayList())

/** A piece of a paragraph with one look; a picture is a run of its own. */
data class RunData(
    val text: String,
    val look: TextLook = TextLook(),
    val link: String? = null,
    val picture: PictureData? = null,
)

class PictureData(val bytes: ByteArray, val mime: String, val widthCm: Double, val heightCm: Double)

sealed class Block

data class ParaData(
    val runs: List<RunData>,
    val kind: ParaKind = ParaKind.NORMAL,
    val align: ParaAlign = ParaAlign.START,
    val list: ListKind = ListKind.NONE,
    /** 1 = first list level; ignored outside lists. */
    val listLevel: Int = 1,
) : Block() {
    val text: String get() = runs.joinToString("") { if (it.picture != null) "" else it.text }
}

class TableCellData(val blocks: List<Block>, val rowSpan: Int = 1, val colSpan: Int = 1, val background: Int? = null)

/** [rows] hold the cells that start in each row; covered places are left out. [widths] are relative. */
class TableData(val rows: List<List<Pair<Int, TableCellData>>>, val cols: Int, val widths: List<Float>) : Block()

class TextDocData(val blocks: List<Block>, val defaultSizePt: Float = 12f, val defaultFont: String? = null)

fun mimeOfImage(bytes: ByteArray): String = when {
    bytes.size > 3 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "image/png"
    bytes.size > 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
    bytes.size > 3 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "image/gif"
    bytes.size > 12 && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
    bytes.size > 2 && bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte() -> "image/bmp"
    else -> "application/octet-stream"
}

/** Pixel size of a PNG / JPEG / GIF picture, or null. */
fun imagePixels(b: ByteArray): Pair<Int, Int>? {
    fun u16(i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
    fun u32(i: Int) = (u16(i) shl 16) or u16(i + 2)
    return runCatching {
        when (mimeOfImage(b)) {
            "image/png" -> u32(16) to u32(20)
            "image/gif" -> ((b[6].toInt() and 0xFF) or ((b[7].toInt() and 0xFF) shl 8)) to ((b[8].toInt() and 0xFF) or ((b[9].toInt() and 0xFF) shl 8))
            "image/jpeg" -> {
                var i = 2
                var found: Pair<Int, Int>? = null
                while (i + 9 < b.size && found == null) {
                    if (b[i] != 0xFF.toByte()) { i++; continue }
                    val m = b[i + 1].toInt() and 0xFF
                    if (m in 0xC0..0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) found = u16(i + 7) to u16(i + 5)
                    else i += 2 + u16(i + 2)
                }
                found
            }
            else -> null
        }
    }.getOrNull()
}
