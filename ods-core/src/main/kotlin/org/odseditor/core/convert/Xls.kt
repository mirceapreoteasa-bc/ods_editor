package org.odseditor.core.convert

import org.odseditor.core.Align
import org.odseditor.core.CellLook
import org.odseditor.core.NumKind
import org.odseditor.core.OdsFormatException
import org.odseditor.core.Value

/** Excel 97–2003 workbooks (.xls, "BIFF8"), stored in a compound file's "Workbook" stream. */
object Xls {
    const val MIME = "application/vnd.ms-excel"
    const val MAX_ROWS = 65536
    const val MAX_COLS = 256

    private const val BOF = 0x0809
    private const val EOF = 0x000A
    private const val CONTINUE = 0x003C

    // ================================================================== reading

    private class Rec(val type: Int, val data: ByteArray, val continues: List<ByteArray>)

    /** Records from [start] to the matching EOF, CONTINUE records attached to the one before. */
    private fun records(s: ByteArray, start: Int): List<Rec> {
        val out = ArrayList<Rec>()
        val r = LE(s)
        var i = start
        var cur: Pair<Int, ByteArray>? = null
        val conts = ArrayList<ByteArray>()
        fun flush() { cur?.let { out.add(Rec(it.first, it.second, ArrayList(conts))) }; cur = null; conts.clear() }
        while (r.has(i, 4)) {
            val type = r.u16(i); val len = r.u16(i + 2)
            if (!r.has(i + 4, len)) break
            val data = s.copyOfRange(i + 4, i + 4 + len)
            i += 4 + len
            if (type == CONTINUE && cur != null) { conts.add(data); continue }
            flush()
            cur = type to data
            if (type == EOF) break
        }
        flush()
        return out
    }

    /** Reads characters across CONTINUE records: at each record start inside character data comes a fresh flags byte. */
    private class Chars(rec: Rec) {
        val parts = listOf(rec.data) + rec.continues
        var part = 0
        var pos = 0
        fun atEnd() = part >= parts.size || (part == parts.size - 1 && pos >= parts[part].size)
        private fun ensure() { while (part < parts.size && pos >= parts[part].size) { part++; pos = 0 } }
        fun u8(): Int { ensure(); return parts[part][pos++].toInt() and 0xFF }
        fun u16() = u8() or (u8() shl 8)
        fun i32() = u16() or (u16() shl 16)
        fun skip(n: Int) { var k = n; while (k > 0) { ensure(); if (part >= parts.size) return; val step = minOf(k, parts[part].size - pos); pos += step; k -= step } }
        fun string(): String {
            val cch = u16()
            return chars(cch)
        }
        fun chars(cch: Int): String {
            val flags = u8()
            var wide = flags and 1 == 1
            val rich = if (flags and 8 != 0) u16() else 0
            val ext = if (flags and 4 != 0) i32() else 0
            val sb = StringBuilder(cch)
            while (sb.length < cch) {
                if (part < parts.size && pos >= parts[part].size) { part++; pos = 0; if (part < parts.size) wide = u8() and 1 == 1 }
                if (part >= parts.size) break
                sb.append(if (wide) u16().toChar() else u8().toChar())
            }
            skip(rich * 4)
            skip(ext)
            return sb.toString()
        }
    }

    private fun shortString(r: LE, o: Int): String {
        val n = r.u8(o); val wide = r.u8(o + 1) and 1 == 1
        return if (wide) String(r.b, o + 2, n * 2, Charsets.UTF_16LE) else String(r.b, o + 2, n, Charsets.ISO_8859_1)
    }

    private fun longString(r: LE, o: Int): Pair<String, Int> {
        val n = r.u16(o); val wide = r.u8(o + 2) and 1 == 1
        return if (wide) String(r.b, o + 3, n * 2, Charsets.UTF_16LE) to (3 + n * 2) else String(r.b, o + 3, n, Charsets.ISO_8859_1) to (3 + n)
    }

    private fun rk(v: Int): Double {
        val d = if (v and 2 != 0) (v shr 2).toDouble() else java.lang.Double.longBitsToDouble((v.toLong() and 0xFFFFFFFCL) shl 32)
        return if (v and 1 != 0) d / 100 else d
    }

    private class Font(val bold: Boolean, val italic: Boolean, val underline: Boolean, val colorIdx: Int, val size: Float, val name: String)
    private class Xf(val font: Int, val format: Int, val align: Align?, val wrap: Boolean, val borders: BooleanArray, val fillIdx: Int?)

    fun read(bytes: ByteArray): WorkbookData {
        val cfb = Cfb.Reader(bytes)
        if (cfb.stream("EncryptedPackage") != null) throw OdsFormatException("This workbook is password-protected")
        val s = cfb.stream("Workbook") ?: if (cfb.stream("Book") != null)
            throw OdsFormatException("This .xls is from Excel 95 or older. Open it in LibreOffice or Excel and save it as .xlsx")
        else throw OdsFormatException("Not an Excel workbook (no Workbook stream)")
        val globals = records(s, 0)
        val bof = globals.firstOrNull() ?: throw OdsFormatException("Empty Excel workbook")
        if (bof.type != BOF || LE(bof.data).u16(0) != 0x0600) throw OdsFormatException("This .xls is from Excel 95 or older. Open it in LibreOffice or Excel and save it as .xlsx")

        val fonts = ArrayList<Font>()
        val formats = HashMap<Int, String>(ExcelCommon.builtinFormats)
        val xfs = ArrayList<Xf>()
        val sst = ArrayList<String>()
        val sheets = ArrayList<Pair<String, Int>>()
        val palette = ExcelCommon.palette.copyOf()
        val externSheets = ArrayList<Int>() // ixti -> first sheet index (internal book only, else -1)
        val definedNames = ArrayList<String?>() // NAME records in order; formulas refer to them 1-based
        var date1904 = false
        for (rec in globals) {
            val r = LE(rec.data)
            when (rec.type) {
                0x002F -> throw OdsFormatException("This workbook is password-protected")
                0x0022 -> date1904 = r.u16(0) == 1
                0x0031 -> {
                    fonts.add(Font(r.u16(6) >= 600, r.u16(2) and 2 != 0, r.u8(10) != 0, r.u16(4), r.u16(0) / 20f, shortString(r, 14)))
                    if (fonts.size == 4) fonts.add(fonts[0]) // font number 4 does not exist
                }
                0x041E -> formats[r.u16(0)] = longString(r, 2).first
                0x00E0 -> {
                    val alignByte = r.u8(6)
                    val border = r.i32(10)
                    val b2 = r.i32(14)
                    val pattern = (b2 ushr 26) and 0x3F
                    val fillColor = r.u16(18) and 0x7F
                    xfs.add(Xf(
                        r.u16(0), r.u16(2),
                        when (alignByte and 7) { 1 -> Align.START; 2 -> Align.CENTER; 3 -> Align.END; else -> null },
                        alignByte and 8 != 0,
                        booleanArrayOf((border shr 8) and 0xF != 0, (border shr 12) and 0xF != 0, border and 0xF != 0, (border shr 4) and 0xF != 0),
                        if (pattern != 0) fillColor else null,
                    ))
                }
                0x0092 -> { val n = r.u16(0); for (k in 0 until minOf(n, 56)) palette[8 + k] = (r.u8(2 + k * 4) shl 16) or (r.u8(3 + k * 4) shl 8) or r.u8(4 + k * 4) }
                0x0085 -> if (r.u8(5) == 0) sheets.add(shortString(r, 6) to r.i32(0)) else sheets.add("" to -1)
                0x00FC -> {
                    val c = Chars(rec)
                    c.skip(4)
                    val unique = c.i32()
                    for (k in 0 until unique) { if (c.atEnd()) break; sst.add(c.string()) }
                }
                0x0018 -> definedNames.add(
                    if (r.u16(0) and 0x20 != 0 || !r.has(14, 1)) null // built-in names (print area and such)
                    else runCatching { Chars(Rec(0, rec.data.copyOfRange(14, rec.data.size), emptyList())).chars(r.u8(3)) }.getOrNull()
                )
                0x0017 -> {
                    val n = r.u16(0)
                    for (k in 0 until n) externSheets.add(r.u16(2 + k * 6 + 2))
                }
            }
        }
        // the sheet numbers EXTERNSHEET refers to count every sheet, charts too
        val allNames = sheets.map { it.first }
        fun sheetName(ixti: Int): String? = externSheets.getOrNull(ixti)?.let { allNames.getOrNull(it)?.takeIf { n -> n.isNotEmpty() } }

        fun color(idx: Int): Int? = if (idx in 0 until 64) palette[idx] else null
        val defaultFont = fonts.firstOrNull()
        fun cellData(xfIndex: Int, value: Value, formula: String?): CellData {
            val xf = xfs.getOrNull(xfIndex) ?: return CellData(value, formula)
            val f = fonts.getOrNull(xf.font)
            val fmt = ExcelCommon.understand(formats[xf.format])
            val v = if (value is Value.Num && fmt.kind != NumKind.FLOAT) Value.Num(value.v + if (date1904 && fmt.kind == NumKind.DATE) 1462 else 0, fmt.kind) else value
            val look = CellLook(
                bold = f?.bold == true, italic = f?.italic == true, underline = f?.underline == true,
                color = f?.colorIdx?.let { color(it) }?.takeIf { it != 0 && f.colorIdx != 0x7FFF },
                background = xf.fillIdx?.let { color(it) },
                fontSizePt = f?.size?.takeIf { it != defaultFont?.size }, fontName = f?.name?.takeIf { it != defaultFont?.name },
                borderTop = xf.borders[0], borderBottom = xf.borders[1], borderLeft = xf.borders[2], borderRight = xf.borders[3],
                align = xf.align, wrap = xf.wrap,
            )
            return CellData(v, formula, look, fmt.decimals, fmt.grouping)
        }

        val wb = WorkbookData()
        for ((name, offset) in sheets) {
            if (offset < 0 || offset >= s.size) continue
            val sh = SheetData(name)
            val recs = records(s, offset)
            if (recs.firstOrNull()?.type != BOF || LE(recs.first().data).u16(2) != 0x0010) continue // charts, macro sheets
            var pendingString: Triple<Int, Int, Pair<Int, String?>>? = null
            fun put(row: Int, col: Int, xf: Int, v: Value, f: String? = null) {
                val d = cellData(xf, v, f)
                if (v == Value.Empty && f == null && d.look == CellLook()) return
                sh.put(row, col, d)
            }
            for (rec in recs) {
                val r = LE(rec.data)
                when (rec.type) {
                    0x00FD -> put(r.u16(0), r.u16(2), r.u16(4), sst.getOrNull(r.i32(6))?.let { Value.Text(it) } ?: Value.Empty)
                    0x0204 -> put(r.u16(0), r.u16(2), r.u16(4), Value.Text(Chars(Rec(0, rec.data.copyOfRange(6, rec.data.size), rec.continues)).string()))
                    0x0203 -> put(r.u16(0), r.u16(2), r.u16(4), Value.Num(r.f64(6)))
                    0x027E -> put(r.u16(0), r.u16(2), r.u16(4), Value.Num(rk(r.i32(6))))
                    0x00BD -> {
                        val row = r.u16(0); val first = r.u16(2)
                        val n = (rec.data.size - 6) / 6
                        for (k in 0 until n) put(row, first + k, r.u16(4 + k * 6), Value.Num(rk(r.i32(6 + k * 6))))
                    }
                    0x0201 -> put(r.u16(0), r.u16(2), r.u16(4), Value.Empty)
                    0x00BE -> {
                        val row = r.u16(0); val first = r.u16(2)
                        val n = (rec.data.size - 6) / 2
                        for (k in 0 until n) put(row, first + k, r.u16(4 + k * 2), Value.Empty)
                    }
                    0x0205 -> put(r.u16(0), r.u16(2), r.u16(4), if (r.u8(7) == 0) Value.Bool(r.u8(6) != 0) else Value.Err(XlsFormula.errByCode[r.u8(6)] ?: "#N/A"))
                    0x0006 -> {
                        val row = r.u16(0); val col = r.u16(2); val xf = r.u16(4)
                        val len = r.u16(20)
                        val formula = if (r.has(22, len)) XlsFormula.decode(rec.data.copyOfRange(22, 22 + len), ::sheetName) { definedNames.getOrNull(it - 1) } else null
                        if (r.u16(12) == 0xFFFF) {
                            when (r.u8(6)) {
                                0 -> pendingString = Triple(row, col, xf to formula)
                                1 -> put(row, col, xf, Value.Bool(r.u8(8) != 0), formula)
                                2 -> put(row, col, xf, Value.Err(XlsFormula.errByCode[r.u8(8)] ?: "#N/A"), formula)
                                else -> put(row, col, xf, Value.Text(""), formula)
                            }
                        } else put(row, col, xf, Value.Num(r.f64(6)), formula)
                    }
                    0x0207 -> pendingString?.let { (row, col, p) ->
                        put(row, col, p.first, Value.Text(Chars(rec).string()), p.second)
                        pendingString = null
                    }
                    0x007D -> {
                        val first = r.u16(0); val last = minOf(r.u16(2), first + 255, MAX_COLS - 1)
                        for (c in first..last) sh.colWidthsCm[c] = r.u16(4) / 256.0 * ExcelCommon.CM_PER_CHAR
                    }
                    0x0208 -> if (r.u16(12) and 0x40 != 0) sh.rowHeightsCm[r.u16(0)] = ExcelCommon.ptToCm((r.u16(6) and 0x7FFF) / 20.0)
                    0x00E5 -> {
                        val n = r.u16(0)
                        for (k in 0 until n) { val o = 2 + k * 8; if (r.has(o, 8)) sh.merges.add(intArrayOf(r.u16(o), r.u16(o + 4), r.u16(o + 2), r.u16(o + 6))) }
                    }
                }
            }
            pendingString?.let { (row, col, p) -> put(row, col, p.first, Value.Text(""), p.second) }
            wb.sheets.add(sh)
        }
        if (wb.sheets.isEmpty()) throw OdsFormatException("The workbook has no worksheets this app can show")
        return wb
    }

    // ================================================================== writing

    private class Out {
        val o = LEOut(64 * 1024)
        fun rec(type: Int, body: LEOut.() -> Unit): Int {
            val start = o.size
            o.u16(type).u16(0)
            o.body()
            o.putU16At(start + 2, o.size - start - 4)
            return start
        }
    }

    /** The workbook as an .xls file. Fails when a sheet is bigger than .xls allows (65 536 rows, 256 columns). */
    fun write(wb: WorkbookData): ByteArray {
        for (sh in wb.sheets) {
            if (sh.rowCount > MAX_ROWS || sh.colCount > MAX_COLS)
                throw OdsFormatException("Sheet \"${sh.name}\" is too big for .xls (at most 65 536 rows and 256 columns). Save it as .xlsx or .ods")
        }
        val sheets = wb.sheets.ifEmpty { mutableListOf(SheetData("Sheet1")) }
        val names = ArrayList<String>()
        for ((i, sh) in sheets.withIndex()) {
            var n = sh.name.replace(Regex("[\\[\\]*?:/\\\\]"), "_").take(31).ifBlank { "Sheet${i + 1}" }
            while (names.any { it.equals(n, true) }) n = n.take(28) + "_" + (i + 1)
            names.add(n)
        }
        fun sheetIndex(name: String) = names.indexOfFirst { it.equals(name, ignoreCase = true) }

        // colours: exact colours go into the palette (slots 8..63)
        val palette = ExcelCommon.palette.copyOf()
        val custom = HashSet<Int>()
        val usedSlots = HashSet<Int>()
        fun colorIndex(rgb: Int): Int {
            for (i in 8 until 64) if (palette[i] == rgb) { usedSlots.add(i); return i }
            for (slot in 63 downTo 16) if (slot !in usedSlots) {
                palette[slot] = rgb; usedSlots.add(slot); custom.add(slot)
                return slot
            }
            return ExcelCommon.nearestIndex(rgb)
        }

        // fonts, number formats and cell formats in use
        data class FontKey(val bold: Boolean, val italic: Boolean, val underline: Boolean, val color: Int?, val size: Float, val name: String)
        val fonts = LinkedHashMap<FontKey, Int>()
        val defaultFont = FontKey(false, false, false, null, 10f, "Arial")
        fun fontIndex(l: CellLook): Int {
            val k = FontKey(l.bold, l.italic, l.underline, l.color, l.fontSizePt ?: 10f, l.fontName ?: "Arial")
            if (k == defaultFont) return 0
            return fonts.getOrPut(k) { 5 + fonts.size }
        }
        val formats = LinkedHashMap<String, Int>()
        fun formatIndex(code: String?): Int {
            if (code == null) return 0
            ExcelCommon.builtinFormats.entries.firstOrNull { it.value == code }?.let { return it.key }
            return formats.getOrPut(code) { 164 + formats.size }
        }
        data class XfKey(val font: Int, val format: Int, val look: CellLook)
        val xfs = LinkedHashMap<XfKey, Int>()
        fun xfIndex(d: CellData): Int {
            val code = ExcelCommon.codeFor(d)
            if (d.look == CellLook() && code == null) return 15
            val k = XfKey(fontIndex(d.look), formatIndex(code), d.look)
            return xfs.getOrPut(k) { 16 + xfs.size }
        }
        // work out every cell's format first, so the globals can list them
        val cellXf = sheets.map { sh -> sh.cells.mapValues { xfIndex(it.value) } }

        // shared strings
        val sst = LinkedHashMap<String, Int>()
        var sstTotal = 0
        for (sh in sheets) for (d in sh.cells.values) {
            val v = d.value
            if (v is Value.Text) { sstTotal++; sst.getOrPut(v.s) { sst.size } }
        }

        val w = Out()
        w.rec(BOF) { u16(0x0600).u16(0x0005).u16(0x0DBB).u16(0x07CC).i32(0x000100C9).i32(0x00000406) }
        w.rec(0x00E1) { u16(0x04B0) } // INTERFACEHDR, codepage
        w.rec(0x00C1) { u16(0) }      // MMS
        w.rec(0x00E2) {}             // INTERFACEEND
        w.rec(0x0042) { u16(1200) }  // CODEPAGE: UTF-16
        w.rec(0x003D) { u16(0x0168).u16(0x001E).u16(0x3A00).u16(0x2300).u16(0x0038).u16(0).u16(0).u16(1).u16(0x0258) } // WINDOW1
        w.rec(0x0022) { u16(0) }      // DATEMODE 1900
        w.rec(0x000E) { u16(1) }      // PRECISION
        w.rec(0x005F) { u16(1) }      // SAVERECALC
        fun font(k: FontKey) = w.rec(0x0031) {
            u16(Math.round(k.size * 20)).u16(if (k.italic) 2 else 0)
            u16(k.color?.let { colorIndex(it) } ?: 0x7FFF).u16(if (k.bold) 700 else 400).u16(0)
            u8(if (k.underline) 1 else 0).u8(0).u8(0).u8(0)
            u8(k.name.length.coerceAtMost(255)).u8(1).utf16(k.name.take(255))
        }
        repeat(4) { font(defaultFont) }
        for (k in fonts.keys) font(k)
        for ((code, idx) in formats) w.rec(0x041E) { u16(idx).u16(code.length).u8(1).utf16(code) }
        // 15 style formats, then the default cell format (15), then ours
        repeat(15) { w.rec(0x00E0) { u16(0).u16(0).u16(0xFFF5).u8(0x20).u8(0).u8(0).u8(0xF4.toByte().toInt() and 0xFF).i32(0).i32(0).u16(0x20C0) } }
        w.rec(0x00E0) { u16(0).u16(0).u16(0x0001).u8(0x20).u8(0).u8(0).u8(0).i32(0).i32(0).u16(0x20C0) }
        for (k in xfs.keys) {
            val l = k.look
            val h = when (l.align) { Align.START -> 1; Align.CENTER -> 2; Align.END -> 3; null -> 0 }
            val line = 1 // thin
            val border = (if (l.borderLeft) line else 0) or ((if (l.borderRight) line else 0) shl 4) or
                ((if (l.borderTop) line else 0) shl 8) or ((if (l.borderBottom) line else 0) shl 12) or
                ((if (l.borderLeft) 8 else 0) shl 16) or ((if (l.borderRight) 8 else 0) shl 23)
            val b2 = ((if (l.borderTop) 8 else 0)) or ((if (l.borderBottom) 8 else 0) shl 7) or ((if (l.background != null) 1 else 0) shl 26)
            val fill = (l.background?.let { colorIndex(it) } ?: 64) or (65 shl 7)
            w.rec(0x00E0) {
                u16(k.font).u16(k.format).u16(0x0001).u8(h or (if (l.wrap) 8 else 0) or 0x20).u8(0).u8(0).u8(0xFC)
                i32(border).i32(b2).u16(fill)
            }
        }
        w.rec(0x0293) { u16(0x8000).u8(0).u8(0xFF) } // STYLE: Normal
        if (custom.isNotEmpty()) w.rec(0x0092) { u16(56); for (i in 8 until 64) { u8((palette[i] shr 16) and 0xFF).u8((palette[i] shr 8) and 0xFF).u8(palette[i] and 0xFF).u8(0) } }
        val boundsheetAt = sheets.indices.map { i ->
            w.rec(0x0085) { i32(0).u8(0).u8(0).u8(names[i].length).u8(1).utf16(names[i]) }
        }
        w.rec(0x008C) { u16(1).u16(1) } // COUNTRY
        // references to other sheets: one SUPBOOK for this workbook, one EXTERNSHEET entry per sheet
        w.rec(0x01AE) { u16(sheets.size).u16(0x0401) }
        w.rec(0x0017) { u16(sheets.size); for (i in sheets.indices) u16(0).u16(i).u16(i) }
        writeSst(w, sst.keys.toList(), sstTotal)
        w.rec(EOF) {}

        for ((si, sh) in sheets.withIndex()) {
            w.o.putI32At(boundsheetAt[si] + 4, w.o.size)
            val rows = sh.rowCount
            val cols = sh.colCount
            w.rec(BOF) { u16(0x0600).u16(0x0010).u16(0x0DBB).u16(0x07CC).i32(0x000100C9).i32(0x00000406) }
            w.rec(0x0055) { u16(8) } // DEFCOLWIDTH
            for (c in sh.colWidthsCm.keys.sorted()) {
                if (c >= MAX_COLS) continue
                val wv = Math.round(sh.colWidthsCm[c]!! / ExcelCommon.CM_PER_CHAR * 256).toInt().coerceIn(0, 0xFFFF)
                w.rec(0x007D) { u16(c).u16(c).u16(wv).u16(15).u16(0).u16(0) }
            }
            w.rec(0x0200) { i32(0).i32(rows).u16(0).u16(cols).u16(0) } // DIMENSIONS
            val byRow = sh.cells.keys.groupBy { SheetData.row(it) }
            for (r in (byRow.keys + sh.rowHeightsCm.keys).toSortedSet()) {
                val inRow = byRow[r]?.map { SheetData.col(it) } ?: emptyList()
                val h = sh.rowHeightsCm[r]
                w.rec(0x0208) {
                    u16(r).u16(inRow.minOrNull() ?: 0).u16((inRow.maxOrNull() ?: -1) + 1)
                    u16(h?.let { Math.round(ExcelCommon.cmToPt(it) * 20).toInt().coerceIn(1, 0x7FFF) } ?: 255).u16(0).u16(0)
                    i32((if (h != null) 0x40 else 0) or 0x100 or (15 shl 16))
                }
            }
            for (r in byRow.keys.sorted()) for (k in byRow[r]!!.sortedBy { SheetData.col(it) }) {
                val c = SheetData.col(k)
                val d = sh.cells[k]!!
                val xf = cellXf[si][k] ?: 15
                val rgce = d.formula?.let { XlsFormula.encode(it, ::sheetIndex) }
                val v = d.value
                if (rgce != null) {
                    w.rec(0x0006) {
                        u16(r).u16(c).u16(xf)
                        when (v) {
                            is Value.Num -> f64(v.v)
                            is Value.Text -> u8(0).u8(0).u8(0).u8(0).u8(0).u8(0).u16(0xFFFF)
                            is Value.Bool -> u8(1).u8(0).u8(if (v.b) 1 else 0).u8(0).u8(0).u8(0).u16(0xFFFF)
                            is Value.Err -> u8(2).u8(0).u8(XlsFormula.codeOfErr[v.code] ?: 0x2A).u8(0).u8(0).u8(0).u16(0xFFFF)
                            Value.Empty -> u8(3).u8(0).u8(0).u8(0).u8(0).u8(0).u16(0xFFFF)
                        }
                        u16(0x0001).i32(0).u16(rgce.size).bytes(rgce)
                    }
                    if (v is Value.Text) w.rec(0x0207) { u16(v.s.length).u8(1).utf16(v.s) }
                    continue
                }
                when (v) {
                    Value.Empty -> w.rec(0x0201) { u16(r).u16(c).u16(xf) }
                    is Value.Num -> w.rec(0x0203) { u16(r).u16(c).u16(xf).f64(v.v) }
                    is Value.Bool -> w.rec(0x0205) { u16(r).u16(c).u16(xf).u8(if (v.b) 1 else 0).u8(0) }
                    is Value.Err -> w.rec(0x0205) { u16(r).u16(c).u16(xf).u8(XlsFormula.codeOfErr[v.code] ?: 0x2A).u8(1) }
                    is Value.Text -> if (d.formula != null) {
                        // a formula .xls cannot hold: keep its text result
                        w.rec(0x00FD) { u16(r).u16(c).u16(xf).i32(sst[v.s]!!) }
                    } else w.rec(0x00FD) { u16(r).u16(c).u16(xf).i32(sst[v.s]!!) }
                }
            }
            w.rec(0x023E) { u16(if (si == 0) 0x06B6 else 0x00B6).u16(0).u16(0).u16(64).u16(0).u16(0).u16(0).i32(0) } // WINDOW2
            for (chunk in sh.merges.filter { it[2] < MAX_ROWS && it[3] < MAX_COLS }.chunked(1000)) {
                w.rec(0x00E5) { u16(chunk.size); for (m in chunk) u16(m[0]).u16(m[2]).u16(m[1]).u16(m[3]) }
            }
            w.rec(EOF) {}
        }
        val stream = w.o.toByteArray()
        return Cfb.write(listOf("Workbook" to stream))
    }

    /** SST: strings split over CONTINUE records (at most 8224 bytes each); a string cut in two starts its rest with a flags byte. */
    private fun writeSst(w: Out, strings: List<String>, total: Int) {
        val max = 8224
        val o = w.o
        var recStart = o.size
        o.u16(0x00FC).u16(0)
        o.i32(total).i32(strings.size)
        fun room() = max - (o.size - recStart - 4)
        fun newContinue() {
            o.putU16At(recStart + 2, o.size - recStart - 4)
            recStart = o.size
            o.u16(CONTINUE).u16(0)
        }
        for (s in strings) {
            if (room() < 3 + 2) newContinue()
            o.u16(s.length).u8(1)
            var i = 0
            while (i < s.length) {
                if (room() < 2) { newContinue(); o.u8(1) }
                val n = minOf(s.length - i, room() / 2)
                for (k in i until i + n) o.u16(s[k].code)
                i += n
            }
        }
        o.putU16At(recStart + 2, o.size - recStart - 4)
    }
}
