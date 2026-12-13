package org.odseditor.core.convert

import org.odseditor.core.CellLook
import org.odseditor.core.ListKind
import org.odseditor.core.OdsDocument
import org.odseditor.core.OdtDocument
import org.odseditor.core.OdtParagraph
import org.odseditor.core.ParaKind
import org.odseditor.core.Value
import org.w3c.dom.Element

/** Reads the plain model out of an open document, for saving it in another format. */
object Extract {

    fun workbook(doc: OdsDocument): WorkbookData {
        val wb = WorkbookData()
        for (sh in doc.sheets) {
            val out = SheetData(sh.name)
            for (r in 0 until sh.usedRows) for (c in 0 until sh.usedCols) {
                if (sh.cellElement(r, c) == null) continue
                val info = sh.info(r, c)
                val look = doc.styles.look(info.styleName)
                if (info.value == Value.Empty && info.formula == null && look == CellLook()) continue
                val nf = doc.styles.numberFormat(info.styleName)
                val formula = if (info.formula != null && info.input.startsWith("=")) info.input else null
                out.put(r, c, CellData(info.value, formula, look, nf?.first, nf?.second ?: false))
            }
            for (c in 0 until maxOf(sh.usedCols, 1)) doc.styles.columnWidthCm(sh.columnStyleName(c))?.let { out.colWidthsCm[c] = it }
            for (r in 0 until sh.usedRows) {
                val name = sh.rowStyleName(r) ?: continue
                // the usual one-line height is left to the reader
                doc.styles.rowHeightCm(name)?.takeIf { Math.abs(it - 0.452) > 0.03 }?.let { out.rowHeightsCm[r] = it }
            }
            for (m in sh.merges) out.merges.add(intArrayOf(m.r1, m.c1, m.r2, m.c2))
            wb.sheets.add(out)
        }
        return wb
    }

    fun text(doc: OdtDocument): TextDocData {
        val sizes = HashMap<Float, Int>()
        val blocks = blocksOf(doc, doc.paragraphs, 0, sizes)
        val common = sizes.maxByOrNull { it.value }?.key ?: OdtDocument.DEFAULT_PT
        return TextDocData(blocks, common)
    }

    /** Blocks of [ps]; paragraphs whose table at [depth] is the same make one table. */
    private fun blocksOf(doc: OdtDocument, ps: List<OdtParagraph>, depth: Int, sizes: HashMap<Float, Int>): List<Block> {
        val out = ArrayList<Block>()
        var i = 0
        while (i < ps.size) {
            val p = ps[i]
            if (p.cells.size <= depth) {
                out.add(para(doc, p, sizes))
                i++
                continue
            }
            val table = p.cells[depth].table
            var j = i
            while (j < ps.size && ps[j].cells.size > depth && ps[j].cells[depth].table === table) j++
            out.add(table(doc, table, ps.subList(i, j), depth, sizes))
            i = j
        }
        return out
    }

    private fun table(doc: OdtDocument, table: Element, ps: List<OdtParagraph>, depth: Int, sizes: HashMap<Float, Int>): TableData {
        val shape = doc.tableShape(table)
        val byCell = LinkedHashMap<Long, MutableList<OdtParagraph>>()
        for (p in ps) byCell.getOrPut(SheetData.key(p.cells[depth].row, p.cells[depth].col)) { ArrayList() }.add(p)
        val rows = (0 until shape.rows).map { ArrayList<Pair<Int, TableCellData>>() }
        for (box in shape.cells) {
            if (box.row >= rows.size) continue
            val inCell = byCell[SheetData.key(box.row, box.col)] ?: emptyList()
            rows[box.row].add(box.col to TableCellData(blocksOf(doc, inCell, depth + 1, sizes), box.rowSpan, box.colSpan, box.background))
        }
        return TableData(rows, shape.cols, shape.widths)
    }

    private fun para(doc: OdtDocument, p: OdtParagraph, sizes: HashMap<Float, Int>): ParaData {
        val runs = ArrayList<RunData>()
        for (r in doc.runs(p)) {
            val link = if (r.linkId >= 0) doc.linkAddress(r.linkId) else null
            if (r.isObject) {
                val pic = doc.picture(r.objectId) ?: continue
                val mime = mimeOfImage(pic.bytes)
                val (w, h) = pictureSize(pic.bytes, pic.widthCm, pic.heightCm)
                runs.add(RunData("", r.look, link, PictureData(pic.bytes, mime, w, h)))
            } else {
                runs.add(RunData(r.text, r.look, link))
                sizes[r.look.sizePt] = (sizes[r.look.sizePt] ?: 0) + r.text.length
            }
        }
        val kind = doc.paragraphKind(p) ?: if (p.headingLevel > 3) ParaKind.H3 else ParaKind.NORMAL
        val list = if (p.listMark != null) doc.listKind(p).let { if (it == ListKind.NONE) ListKind.BULLET else it } else ListKind.NONE
        return ParaData(runs, kind, doc.paragraphAlign(p), list, p.listLevel.coerceAtLeast(1))
    }

    /** Size on the page in cm: the stored one, else from the pixels at 96 dpi, at most 17 cm wide. */
    fun pictureSize(bytes: ByteArray, w: Double?, h: Double?): Pair<Double, Double> {
        if (w != null && h != null && w > 0 && h > 0) return w to h
        val px = imagePixels(bytes) ?: return 10.0 to 7.5
        var cw = px.first / 96.0 * 2.54
        var ch = px.second / 96.0 * 2.54
        if (cw > 17) { ch *= 17 / cw; cw = 17.0 }
        return cw to ch
    }
}
