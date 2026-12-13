package org.odseditor.core.convert

import org.odseditor.core.ListKind
import org.odseditor.core.OdsFormatException
import org.odseditor.core.ParaAlign
import org.odseditor.core.ParaKind
import org.odseditor.core.TextLook

/**
 * Word 97–2003 documents (.doc). Reading gives the text with its paragraphs, headings,
 * alignment, bold / italic / underline / strikethrough, colours, sizes, fonts, lists, tables
 * and pictures. Writing makes a plain Word 97 file with the same, except pictures (written as
 * "[picture]") and links (kept as their text).
 */
object Doc {
    const val MIME = "application/msword"
    private const val TWIPS_PER_CM = 566.929

    /** Word's 16 colour numbers ("ico"). */
    private val ico = intArrayOf(
        -1, 0x000000, 0x0000FF, 0x00FFFF, 0x00FF00, 0xFF00FF, 0xFF0000, 0xFFFF00, 0xFFFFFF,
        0x000080, 0x008080, 0x008000, 0x800080, 0x800000, 0x808000, 0x808080, 0xC0C0C0,
    )

    // ================================================================== sprms

    private class Sprm(val op: Int, val at: Int, val len: Int)

    /** The property changes in b[start, end). */
    private fun sprms(b: ByteArray, start: Int, end: Int): List<Sprm> {
        val r = LE(b)
        val out = ArrayList<Sprm>()
        var i = start
        while (i + 2 <= end && i + 2 <= b.size) {
            val op = r.u16(i); i += 2
            val len = when ((op shr 13) and 7) {
                0, 1 -> 1
                2, 4, 5 -> 2
                3 -> 4
                7 -> 3
                else -> when (op) {
                    0xD608, 0xD606 -> { if (i + 2 > b.size) return out; val cb = r.u16(i); i += 2; cb - 1 }
                    0xC615 -> { if (i >= b.size) return out; val cb = r.u8(i); i += 1; if (cb == 255) return out else cb }
                    else -> { if (i >= b.size) return out; val cb = r.u8(i); i += 1; cb }
                }
            }
            if (len < 0 || i + len > b.size) return out
            out.add(Sprm(op, i, len))
            i += len
        }
        return out
    }

    // ================================================================== reading

    private class CharProps(
        var bold: Boolean = false, var italic: Boolean = false, var underline: Boolean = false, var strike: Boolean = false,
        var color: Int? = null, var highlight: Int? = null, var hps: Int = 20, var ftc: Int = 0,
        var hidden: Boolean = false, var deleted: Boolean = false, var special: Boolean = false, var picAt: Int = -1,
    ) {
        fun copy() = CharProps(bold, italic, underline, strike, color, highlight, hps, ftc, hidden, deleted, special, picAt)
    }

    private class Style(val name: String, val sgc: Int, val base: Int, val papx: ByteArray, val chpx: ByteArray)

    private class Para(val istd: Int, val sprms: ByteArray)

    private class Reader(val wd: ByteArray, val table: ByteArray, val data: ByteArray?) {
        val w = LE(wd)
        val t = LE(table)
        val fcLcbAt: Int
        val cbFcLcb: Int
        val ccpText: Int
        val styles = ArrayList<Style?>()
        val fonts = ArrayList<String>()
        var defaultFtc = 0
        val lists = HashMap<Int, Map<Int, ListKind>>() // ilfo -> level -> kind

        // text and the file position (FC) of each of its characters
        val text = StringBuilder()
        var fcs = IntArray(0)

        init {
            val csw = w.u16(0x20)
            val lwAt = 0x22 + csw * 2 + 2
            val cslw = w.u16(0x22 + csw * 2)
            ccpText = w.i32(lwAt + 12)
            cbFcLcb = w.u16(lwAt + cslw * 4)
            fcLcbAt = lwAt + cslw * 4 + 2
            readText()
            readStyles()
            readFonts()
            readLists()
        }

        fun fc(i: Int) = if (i < cbFcLcb) w.i32(fcLcbAt + i * 8) else 0
        fun lcb(i: Int) = if (i < cbFcLcb) w.i32(fcLcbAt + i * 8 + 4) else 0

        fun readText() {
            val clxAt = fc(33); val clxLen = lcb(33)
            if (clxLen <= 0 || !t.has(clxAt, clxLen)) throw OdsFormatException("Damaged Word document (no text table)")
            var i = clxAt
            val end = clxAt + clxLen
            while (i < end && t.u8(i) == 1) i += 3 + t.u16(i + 1)
            if (i >= end || t.u8(i) != 2) throw OdsFormatException("Damaged Word document (no piece table)")
            val lcbPcd = t.i32(i + 1)
            val plc = i + 5
            val n = (lcbPcd - 4) / 12
            val fcList = ArrayList<Int>(ccpText)
            for (k in 0 until n) {
                val cp0 = t.i32(plc + k * 4); val cp1 = t.i32(plc + (k + 1) * 4)
                if (cp0 >= ccpText) break
                val raw = t.i32(plc + (n + 1) * 4 + k * 8 + 2)
                val compressed = raw and 0x40000000 != 0
                val fc = if (compressed) (raw and 0x3FFFFFFF) / 2 else raw
                val count = minOf(cp1, ccpText) - cp0
                for (j in 0 until count) {
                    val at = if (compressed) fc + j else fc + j * 2
                    if (!w.has(at, if (compressed) 1 else 2)) break
                    val ch = if (compressed) cp1252(w.u8(at)) else w.u16(at).toChar()
                    text.append(ch); fcList.add(at)
                }
            }
            fcs = fcList.toIntArray()
        }

        private fun cp1252(b: Int): Char = if (b in 0x80..0x9F) String(byteArrayOf(b.toByte()), charset("windows-1252"))[0] else b.toChar()

        fun readStyles() {
            val at = fc(1); val len = lcb(1)
            if (len <= 0 || !t.has(at, len)) return
            val cbStshi = t.u16(at)
            val cstd = t.u16(at + 2)
            val baseSize = t.u16(at + 4)
            if (cbStshi >= 18) defaultFtc = t.u16(at + 2 + 12)
            var p = at + 2 + cbStshi
            val end = at + len
            for (k in 0 until cstd) {
                if (p + 2 > end) break
                val cb = t.u16(p); p += 2
                if (cb == 0) { styles.add(null); continue }
                val s = p
                p += cb
                if (s + baseSize + 2 > end) { styles.add(null); continue }
                val sgc = t.u16(s + 2) and 0xF
                val base = t.u16(s + 2) shr 4
                val cupx = t.u16(s + 4) and 0xF
                val cch = t.u16(s + baseSize)
                val name = String(table, s + baseSize + 2, (cch * 2).coerceAtMost(end - s - baseSize - 2), Charsets.UTF_16LE)
                var u = s + baseSize + 2 + cch * 2 + 2
                fun even() { if ((u - s) % 2 == 1) u++ }
                var papx = ByteArray(0); var chpx = ByteArray(0)
                for (x in 0 until cupx) {
                    even()
                    if (u + 2 > s + cb) break
                    val ul = t.u16(u); u += 2
                    val bytes = table.copyOfRange(u, minOf(u + ul, s + cb))
                    if (sgc == 1 && x == 0) papx = if (bytes.size >= 2) bytes.copyOfRange(2, bytes.size) else ByteArray(0)
                    else if ((sgc == 1 && x == 1) || (sgc == 2 && x == 0)) chpx = bytes
                    u += ul
                }
                styles.add(Style(name, sgc, base, papx, chpx))
            }
        }

        fun readFonts() {
            val at = fc(15); val len = lcb(15)
            if (len <= 0 || !t.has(at, len)) return
            var n = t.u16(at); var p = at + 4
            if (n == 0xFFFF) { n = t.u16(at + 2); p = at + 6 }
            for (k in 0 until n) {
                if (!t.has(p, 1)) break
                val cb = t.u8(p)
                val s = p + 1 + 39
                val sb = StringBuilder()
                var q = s
                while (q + 1 < p + 1 + cb && t.u16(q) != 0) { sb.append(t.u16(q).toChar()); q += 2 }
                fonts.add(sb.toString())
                p += 1 + cb
            }
        }

        fun readLists() {
            if (cbFcLcb <= 74) return
            val lstAt = fc(73); val lstLen = lcb(73)
            val lfoAt = fc(74); val lfoLen = lcb(74)
            if (lstLen <= 0 || lfoLen <= 0 || !t.has(lstAt, lstLen) || !t.has(lfoAt, lfoLen)) return
            val count = t.u16(lstAt)
            val ids = IntArray(count); val simple = BooleanArray(count)
            for (k in 0 until count) {
                val o = lstAt + 2 + k * 28
                ids[k] = t.i32(o); simple[k] = t.u8(o + 26) and 1 != 0
            }
            var p = lstAt + 2 + count * 28
            val byId = HashMap<Int, Map<Int, ListKind>>()
            val end = lstAt + lstLen
            for (k in 0 until count) {
                val levels = HashMap<Int, ListKind>()
                for (lv in 0 until if (simple[k]) 1 else 9) {
                    if (p + 28 > end) break
                    val nfc = t.u8(p + 4)
                    val cbChpx = t.u8(p + 24); val cbPapx = t.u8(p + 25)
                    levels[lv] = if (nfc == 0x17 || nfc == 0xFF) ListKind.BULLET else ListKind.NUMBER
                    p += 28 + cbPapx + cbChpx
                    if (p + 2 > end) break
                    p += 2 + t.u16(p) * 2
                }
                byId[ids[k]] = levels
            }
            val lfoCount = t.i32(lfoAt)
            for (k in 0 until lfoCount.coerceAtMost(2000)) {
                val o = lfoAt + 4 + k * 16
                if (o + 4 > lfoAt + lfoLen) break
                byId[t.i32(o)]?.let { lists[k + 1] = it }
            }
        }

        // ---------------------------------------------------------------- FKPs

        /** (fcStart, fcEnd, page) entries of a bin table. */
        fun bins(index: Int): List<IntArray> {
            val at = fc(index); val len = lcb(index)
            if (len < 8 || !t.has(at, len)) return emptyList()
            val n = (len - 4) / 8
            return (0 until n).map { k -> intArrayOf(t.i32(at + k * 4), t.i32(at + (k + 1) * 4), t.i32(at + (n + 1) * 4 + k * 4) and 0x3FFFFF) }
        }

        /** (fcStart, fcEnd, grpprl) runs of the character properties. */
        val chpxRuns: List<Triple<Int, Int, ByteArray>> by lazy {
            val out = ArrayList<Triple<Int, Int, ByteArray>>()
            for (bin in bins(12)) {
                val page = bin[2] * 512
                if (!w.has(page, 512)) continue
                val crun = w.u8(page + 511)
                for (k in 0 until crun) {
                    val b = w.u8(page + 4 * (crun + 1) + k) * 2
                    val grp = if (b == 0) ByteArray(0) else wd.copyOfRange(page + b + 1, minOf(page + b + 1 + w.u8(page + b), page + 511))
                    out.add(Triple(w.i32(page + k * 4), w.i32(page + (k + 1) * 4), grp))
                }
            }
            out.sortedBy { it.first }
        }

        val papxRuns: List<Triple<Int, Int, Para>> by lazy {
            val out = ArrayList<Triple<Int, Int, Para>>()
            for (bin in bins(13)) {
                val page = bin[2] * 512
                if (!w.has(page, 512)) continue
                val crun = w.u8(page + 511)
                for (k in 0 until crun) {
                    val b = w.u8(page + 4 * (crun + 1) + k * 13) * 2
                    if (b == 0) { out.add(Triple(w.i32(page + k * 4), w.i32(page + (k + 1) * 4), Para(0, ByteArray(0)))); continue }
                    var cb = w.u8(page + b)
                    val start: Int
                    val len: Int
                    if (cb == 0) { cb = w.u8(page + b + 1); start = page + b + 2; len = cb * 2 } else { start = page + b + 1; len = cb * 2 - 1 }
                    if (len < 2 || start + len > page + 512) continue
                    out.add(Triple(w.i32(page + k * 4), w.i32(page + (k + 1) * 4), Para(w.u16(start), wd.copyOfRange(start + 2, start + len))))
                }
            }
            out.sortedBy { it.first }
        }

        fun <T> find(list: List<Triple<Int, Int, T>>, fc: Int): T? {
            var lo = 0; var hi = list.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val e = list[mid]
                when { fc < e.first -> hi = mid - 1; fc >= e.second -> lo = mid + 1; else -> return e.third }
            }
            return null
        }

        // ---------------------------------------------------------------- properties

        fun styleChain(istd: Int): List<Style> {
            val out = ArrayList<Style>()
            var n = istd; var guard = 0
            while (n in 0 until styles.size && guard++ < 20) { val s = styles[n] ?: break; out.add(s); if (s.base == 0xFFF) break; n = s.base }
            return out
        }

        fun applyChar(c: CharProps, grp: ByteArray, style: CharProps?) {
            val r = LE(grp)
            fun toggle(cur: Boolean, styleVal: Boolean, v: Int) = when (v) { 0 -> false; 1 -> true; 0x80 -> styleVal; 0x81 -> !styleVal; else -> cur }
            for (s in sprms(grp, 0, grp.size)) when (s.op) {
                0x0835 -> c.bold = toggle(c.bold, style?.bold ?: false, r.u8(s.at))
                0x0836 -> c.italic = toggle(c.italic, style?.italic ?: false, r.u8(s.at))
                0x0837, 0x2A53 -> c.strike = r.u8(s.at) == 1 || (s.op == 0x2A53 && r.u8(s.at) != 0)
                0x2A3E -> c.underline = r.u8(s.at) != 0
                0x4A43 -> c.hps = r.u16(s.at)
                0x2A42 -> c.color = ico.getOrNull(r.u8(s.at))?.takeIf { it > 0 }
                0x6870 -> c.color = if (r.u8(s.at + 3) == 0xFF) null else ((r.u8(s.at) shl 16) or (r.u8(s.at + 1) shl 8) or r.u8(s.at + 2)).takeIf { it != 0 }
                0x2A0C -> c.highlight = ico.getOrNull(r.u8(s.at))?.takeIf { it >= 0 && r.u8(s.at) != 0 }
                0x4A4F -> c.ftc = r.u16(s.at)
                0x083C -> c.hidden = r.u8(s.at) == 1
                0x0800 -> c.deleted = r.u8(s.at) == 1
                0x0855 -> c.special = r.u8(s.at) == 1
                0x6A03 -> c.picAt = r.i32(s.at)
            }
        }

        fun styleChar(istd: Int): CharProps {
            val c = CharProps(ftc = defaultFtc)
            for (s in styleChain(istd).asReversed()) applyChar(c, s.chpx, null)
            return c
        }

        fun look(c: CharProps) = TextLook(
            bold = c.bold, italic = c.italic, underline = c.underline, strike = c.strike, color = c.color,
            highlight = c.highlight, sizePt = c.hps / 2f, font = fonts.getOrNull(c.ftc),
        )

        // ---------------------------------------------------------------- pictures

        fun picture(at: Int): PictureData? {
            val d = data ?: return null
            val r = LE(d)
            if (!r.has(at, 0x44)) return null
            val lcb = r.i32(at); val cbHeader = r.u16(at + 4)
            if (lcb <= cbHeader || !r.has(at, lcb)) return null
            val mm = r.u16(at + 6)
            val dxa = r.i16(at + 28); val dya = r.i16(at + 30)
            val mx = r.u16(at + 32).takeIf { it > 0 } ?: 1000; val my = r.u16(at + 34).takeIf { it > 0 } ?: 1000
            var p = at + cbHeader
            if (mm == 0x66) p += 1 + r.u8(p)
            val end = at + lcb
            var bytes: ByteArray? = null
            // walk the drawing records for the picture's own record
            fun walk(from: Int, to: Int, depth: Int) {
                var q = from
                while (q + 8 <= to && bytes == null) {
                    val verInst = r.u16(q); val type = r.u16(q + 2); val len = r.i32(q + 4)
                    if (len < 0 || q + 8 + len > to + 8) return
                    val inst = verInst shr 4
                    val body = q + 8
                    when (type) {
                        0xF004, 0xF000, 0xF001 -> if (depth < 5) walk(body, minOf(body + len, to), depth + 1)
                        0xF007 -> if (len > 36) walk(body + 36, minOf(body + len, to), depth + 1)
                        0xF01D, 0xF02A, 0xF01E, 0xF01F -> {
                            val two = inst == 0x46B || inst == 0x6E3 || inst == 0x6E1 || inst == 0x7A9
                            val skip = 16 + (if (two) 16 else 0) + 1
                            val n = len - skip
                            if (n > 0 && r.has(body + skip, n)) {
                                val raw = d.copyOfRange(body + skip, body + skip + n)
                                bytes = if (type == 0xF01F) bmpFromDib(raw) else raw
                            }
                        }
                    }
                    q = body + len
                }
            }
            walk(p, end, 0)
            if (bytes == null) {
                // older files: look for a PNG or JPEG start
                for (q in p until end - 4) {
                    if ((d[q] == 0x89.toByte() && d[q + 1] == 'P'.code.toByte() && d[q + 2] == 'N'.code.toByte()) ||
                        (d[q] == 0xFF.toByte() && d[q + 1] == 0xD8.toByte() && d[q + 2] == 0xFF.toByte())) { bytes = d.copyOfRange(q, end); break }
                }
            }
            val img = bytes ?: return null
            val mime = mimeOfImage(img)
            if (!mime.startsWith("image/")) return null
            val wcm = if (dxa > 0) dxa * mx / 1000.0 / TWIPS_PER_CM else null
            val hcm = if (dya > 0) dya * my / 1000.0 / TWIPS_PER_CM else null
            val (cw, ch) = Extract.pictureSize(img, wcm, hcm)
            return PictureData(img, mime, cw, ch)
        }

        private fun bmpFromDib(dib: ByteArray): ByteArray {
            val r = LE(dib)
            val headerSize = r.i32(0)
            val bits = r.u16(14)
            val colors = if (bits <= 8) (r.i32(32).takeIf { it > 0 } ?: (1 shl bits)) else 0
            val off = 14 + headerSize + colors * 4
            val o = LEOut(dib.size + 14)
            o.u8('B'.code).u8('M'.code).i32(dib.size + 14).i32(0).i32(off).bytes(dib)
            return o.toByteArray()
        }

        // ---------------------------------------------------------------- building

        fun blocks(): List<Block> {
            val out = ArrayList<Block>()
            // the table being read
            var rows = ArrayList<List<Triple<Int, List<Block>, IntArray>>>() // per row: cells (tcgrf, blocks, -)
            var widths: List<Float> = emptyList()
            var row = ArrayList<Pair<Int, List<Block>>>() // (index, blocks) of cells so far
            var cell = ArrayList<Block>()
            var inTable = false

            fun flushTable() {
                if (!inTable) return
                inTable = false
                if (row.isNotEmpty()) { rows.add(row.map { Triple(0, it.second, IntArray(0)) }); row = ArrayList() }
                if (cell.isNotEmpty()) { rows.add(listOf(Triple(0, ArrayList(cell), IntArray(0)))); cell = ArrayList() }
                out.add(buildTable(rows, widths))
                rows = ArrayList(); widths = emptyList()
            }

            var start = 0
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                if (ch == '\r' || ch == '\u0007' || ch == '\u000C') {
                    val para = find(papxRuns, fcs[i]) ?: Para(0, ByteArray(0))
                    val r = LE(para.sprms)
                    var table = false; var ttp = false; var itap = 0; var innerTtp = false
                    var jc: Int? = null; var ilfo = 0; var ilvl = 0; var outline: Int? = null
                    var tdef: Sprm? = null
                    var shd: Sprm? = null
                    for (s in sprms(para.sprms, 0, para.sprms.size)) when (s.op) {
                        0x2416 -> table = r.u8(s.at) == 1
                        0x2417 -> ttp = r.u8(s.at) == 1
                        0x6649 -> itap = r.i32(s.at)
                        0x244C -> innerTtp = r.u8(s.at) == 1
                        0x2403, 0x2461 -> jc = r.u8(s.at)
                        0x460B -> ilfo = r.u16(s.at)
                        0x260A -> ilvl = r.u8(s.at)
                        0x2640 -> outline = r.u8(s.at)
                        0xD608 -> tdef = s
                        0xD612 -> shd = s
                    }
                    if (itap > 0) table = true
                    val chain = styleChain(para.istd)
                    for (st in chain.asReversed()) {
                        val sr = LE(st.papx)
                        for (s in sprms(st.papx, 0, st.papx.size)) when (s.op) {
                            0x2403, 0x2461 -> if (jc == null) jc = sr.u8(s.at)
                            0x2640 -> if (outline == null) outline = sr.u8(s.at)
                            0x460B -> if (ilfo == 0) ilfo = sr.u16(s.at)
                        }
                    }
                    if (innerTtp) { start = i + 1; i++; continue } // the row end of a table inside a cell
                    if (ttp && table) {
                        // row end: the cells so far make a row
                        val tcs = tdef?.let { tdefCells(para.sprms, it) }
                        if (tdef != null && widths.isEmpty()) widths = tdefWidths(para.sprms, tdef)
                        val bgs = shd?.let { sh -> (0 until sh.len / 10).map { k ->
                            val o = sh.at + k * 10
                            if (r.u8(o + 7) == 0xFF) -1 else (r.u8(o + 4) shl 16) or (r.u8(o + 5) shl 8) or r.u8(o + 6)
                        } }
                        rows.add(row.mapIndexed { k, c -> Triple(tcs?.getOrNull(k) ?: 0, c.second, intArrayOf(bgs?.getOrNull(k) ?: -1)) })
                        row = ArrayList()
                        start = i + 1; i++; continue
                    }
                    if (!table) flushTable()
                    val names = chain.map { it.name.lowercase() }
                    val kind = when {
                        "title" in names -> ParaKind.TITLE
                        "heading 1" in names -> ParaKind.H1
                        "heading 2" in names -> ParaKind.H2
                        names.any { it.startsWith("heading ") } -> ParaKind.H3
                        outline != null && outline in 0..8 -> when (outline) { 0 -> ParaKind.H1; 1 -> ParaKind.H2; else -> ParaKind.H3 }
                        else -> ParaKind.NORMAL
                    }
                    val align = when (jc) { 1 -> ParaAlign.CENTER; 2 -> ParaAlign.END; 3, 4 -> ParaAlign.JUSTIFY; 0 -> ParaAlign.START; else -> if (kind == ParaKind.TITLE) ParaAlign.CENTER else ParaAlign.START }
                    val list = if (ilfo in 1..2047) lists[ilfo]?.get(ilvl) ?: ListKind.BULLET else ListKind.NONE
                    val p = ParaData(runs(start, i, para.istd), kind, align, list, ilvl + 1)
                    if (table) {
                        inTable = true
                        cell.add(p)
                        if (ch == '\u0007') { row.add(row.size to ArrayList(cell)); cell = ArrayList() }
                    } else out.add(p)
                    start = i + 1
                }
                i++
            }
            flushTable()
            if (start < text.length) out.add(ParaData(runs(start, text.length, 0)))
            return out
        }

        fun tdefWidths(grp: ByteArray, s: Sprm): List<Float> {
            val r = LE(grp)
            val n = r.u8(s.at)
            val xs = (0..n).map { r.i16(s.at + 1 + it * 2) }
            return (0 until n).map { (xs[it + 1] - xs[it]).coerceAtLeast(1).toFloat() }
        }

        fun tdefCells(grp: ByteArray, s: Sprm): List<Int> {
            val r = LE(grp)
            val n = r.u8(s.at)
            val tcAt = s.at + 1 + (n + 1) * 2
            return (0 until n).map { k -> if (tcAt + k * 20 + 2 <= s.at + s.len) r.u16(tcAt + k * 20) else 0 }
        }

        fun buildTable(rows: List<List<Triple<Int, List<Block>, IntArray>>>, widths: List<Float>): TableData {
            val cols = maxOf(rows.maxOfOrNull { it.size } ?: 1, widths.size, 1)
            class C(val blocks: List<Block>, var rs: Int, var cs: Int, val bg: Int?)
            val grid = rows.map { arrayOfNulls<C>(cols) }
            for ((ri, row) in rows.withIndex()) {
                var last: C? = null
                for ((ci, cell) in row.withIndex()) {
                    if (ci >= cols) break
                    val tc = cell.first
                    val horz = tc and 3
                    val vert = (tc shr 5) and 3
                    when {
                        horz >= 2 && last != null -> last.cs++
                        vert == 1 && ri > 0 -> {
                            // continues the cell above
                            var up = ri - 1
                            while (up >= 0 && grid[up][ci] == null) up--
                            val above = if (up >= 0) grid[up][ci] else null
                            if (above != null) above.rs++ else grid[ri][ci] = C(cell.second, 1, 1, cell.third.firstOrNull()?.takeIf { it >= 0 }).also { last = it }
                        }
                        else -> grid[ri][ci] = C(cell.second, 1, 1, cell.third.firstOrNull()?.takeIf { it >= 0 }).also { last = it }
                    }
                }
            }
            val out = grid.map { r -> r.withIndex().filter { it.value != null }.map { (c, v) -> c to TableCellData(v!!.blocks, v.rs, v.cs, v.bg) } }
            return TableData(out, cols, if (widths.size >= cols) widths else widths + List(cols - widths.size) { 1f })
        }

        fun runs(from: Int, to: Int, istd: Int): List<RunData> {
            val base = styleChar(istd)
            val out = ArrayList<RunData>()
            val sb = StringBuilder()
            var look: TextLook? = null
            var link: String? = null
            // fields: show the result, not the instructions
            val fieldResult = ArrayList<Boolean>()
            val instr = StringBuilder()
            var currentLink: String? = null
            fun flush() { if (sb.isNotEmpty() && look != null) out.add(RunData(sb.toString(), look!!, link)); sb.setLength(0) }
            for (i in from until to) {
                val ch = text[i]
                val c = base.copy()
                find(chpxRuns, fcs[i])?.let { applyChar(c, it, base) }
                when (ch) {
                    '\u0013' -> { fieldResult.add(false); instr.setLength(0); continue }
                    '\u0014' -> {
                        if (fieldResult.isNotEmpty()) fieldResult[fieldResult.size - 1] = true
                        Regex("HYPERLINK\\s+(?:\\\\l\\s+)?\"([^\"]+)\"").find(instr)?.let { currentLink = it.groupValues[1] }
                        continue
                    }
                    '\u0015' -> { if (fieldResult.isNotEmpty()) fieldResult.removeAt(fieldResult.size - 1); if (fieldResult.isEmpty()) currentLink = null; continue }
                }
                if (fieldResult.isNotEmpty() && !fieldResult.last()) { instr.append(ch); continue }
                if (c.hidden || c.deleted) continue
                val l = look(c)
                if (ch == '\u0001' && c.special) {
                    if (c.picAt >= 0) picture(c.picAt)?.let { flush(); out.add(RunData("", l, currentLink, it)) }
                    continue
                }
                val shown: Char? = when {
                    ch == '\u000B' -> '\n'
                    ch == '\t' -> '\t'
                    ch == '\u001E' -> '-'
                    ch == ' ' -> ' '
                    ch < ' ' -> null
                    else -> ch
                }
                if (shown == null) continue
                if (l != look || currentLink != link) { flush(); look = l; link = currentLink }
                sb.append(shown)
            }
            flush()
            return out
        }
    }

    fun read(bytes: ByteArray): TextDocData {
        val cfb = Cfb.Reader(bytes)
        val wd = cfb.stream("WordDocument") ?: throw OdsFormatException("Not a Word document (no WordDocument stream)")
        val r = LE(wd)
        if (wd.size < 0x200 || r.u16(0) != 0xA5EC) throw OdsFormatException("Not a Word 97–2003 document")
        if (r.u16(2) < 0x00C1) throw OdsFormatException("This .doc is from Word 95 or older. Open it in LibreOffice or Word and save it as .docx")
        val flags = r.u16(0x0A)
        if (flags and 0x0100 != 0) throw OdsFormatException("This document is password-protected")
        val table = cfb.stream(if (flags and 0x0200 != 0) "1Table" else "0Table") ?: throw OdsFormatException("Damaged Word document (no table stream)")
        val reader = Reader(wd, table, cfb.stream("Data"))
        val blocks = reader.blocks()
        val sizes = HashMap<Float, Int>()
        fun count(bs: List<Block>) {
            for (b in bs) when (b) {
                is ParaData -> for (run in b.runs) sizes[run.look.sizePt] = (sizes[run.look.sizePt] ?: 0) + run.text.length
                is TableData -> for (row in b.rows) for ((_, c) in row) count(c.blocks)
            }
        }
        count(blocks)
        return TextDocData(blocks, sizes.maxByOrNull { it.value }?.key ?: 10f, reader.fonts.getOrNull(reader.defaultFtc))
    }

    // ================================================================== writing

    fun write(td: TextDocData): ByteArray = Writer(td).build()

    private class Writer(val td: TextDocData) {
        val text = StringBuilder()
        val charRuns = ArrayList<Pair<Int, ByteArray>>() // cp start -> grpprl (each run until the next)
        val paras = ArrayList<Triple<Int, Int, ByteArray>>() // cp end (after the mark), istd, sprms
        val fonts = ArrayList<String>()
        val defaultFont = td.defaultFont ?: "Times New Roman"
        val defaultHps = Math.round(td.defaultSizePt * 2)
        var lastChp: ByteArray? = null

        init { fonts.add(defaultFont) }

        fun ftc(name: String?): Int {
            val n = name ?: defaultFont
            val i = fonts.indexOf(n)
            if (i >= 0) return i
            fonts.add(n)
            return fonts.size - 1
        }

        fun chpx(l: TextLook): ByteArray {
            val o = LEOut(32)
            if (l.bold) o.u16(0x0835).u8(1)
            if (l.italic) o.u16(0x0836).u8(1)
            if (l.strike) o.u16(0x0837).u8(1)
            if (l.underline) o.u16(0x2A3E).u8(1)
            val hps = Math.round(l.sizePt * 2)
            if (hps != defaultHps) o.u16(0x4A43).u16(hps)
            l.color?.let { o.u16(0x6870).u8((it shr 16) and 0xFF).u8((it shr 8) and 0xFF).u8(it and 0xFF).u8(0) }
            l.highlight?.let { h ->
                var best = 7; var bestD = Long.MAX_VALUE
                for (k in 1..16) {
                    val c = ico[k]
                    val d = sq(((c shr 16) and 0xFF) - ((h shr 16) and 0xFF)) + sq(((c shr 8) and 0xFF) - ((h shr 8) and 0xFF)) + sq((c and 0xFF) - (h and 0xFF))
                    if (d < bestD) { bestD = d; best = k }
                }
                o.u16(0x2A0C).u8(best)
            }
            if (l.font != null && l.font != defaultFont) { val f = ftc(l.font); o.u16(0x4A4F).u16(f).u16(0x4A50).u16(f).u16(0x4A51).u16(f) }
            return o.toByteArray()
        }

        fun sq(v: Int) = v.toLong() * v

        fun addText(s: String, chp: ByteArray) {
            if (s.isEmpty()) return
            if (charRuns.isEmpty() && text.isNotEmpty()) charRuns.add(0 to ByteArray(0))
            if (lastChp == null || !lastChp!!.contentEquals(chp)) { charRuns.add(text.length to chp); lastChp = chp }
            for (ch in s) text.append(
                when (ch) { '\n' -> '\u000B'; '\r' -> ' '; '\u0007', '\u000C', '\u0013', '\u0014', '\u0015', '\u0001', '\u0008' -> ' '; else -> ch }
            )
        }

        fun endPara(mark: Char, istd: Int, sprms: ByteArray) {
            if (charRuns.isEmpty()) { charRuns.add(0 to ByteArray(0)); lastChp = ByteArray(0) }
            text.append(mark)
            paras.add(Triple(text.length, istd, sprms))
        }

        fun istdOf(k: ParaKind) = when (k) { ParaKind.NORMAL -> 0; ParaKind.H1 -> 1; ParaKind.H2 -> 2; ParaKind.H3 -> 3; ParaKind.TITLE -> 15 }

        fun paraSprms(p: ParaData, inTable: Boolean, extra: LEOut.() -> Unit = {}): ByteArray {
            val o = LEOut(32)
            val jc = when (p.align) { ParaAlign.START -> 0; ParaAlign.CENTER -> 1; ParaAlign.END -> 2; ParaAlign.JUSTIFY -> 3 }
            o.u16(0x2403).u8(jc).u16(0x2461).u8(jc)
            if (p.list != ListKind.NONE) {
                val left = 360 * p.listLevel.coerceIn(1, 9)
                o.u16(0x840F).u16(left).u16(0x845E).u16(left).u16(0x8411).u16(-360 and 0xFFFF).u16(0x8460).u16(-360 and 0xFFFF)
            }
            if (inTable) o.u16(0x2416).u8(1).u16(0x6649).i32(1)
            o.extra()
            return o.toByteArray()
        }

        fun paragraph(p: ParaData, inTable: Boolean, mark: Char, number: Int) {
            val prefix = when (p.list) {
                ListKind.NONE -> ""
                ListKind.BULLET -> "•\t"
                ListKind.NUMBER -> "$number.\t"
            }
            if (prefix.isNotEmpty()) addText(prefix, chpx(p.runs.firstOrNull()?.look ?: TextLook(sizePt = td.defaultSizePt)))
            for (r in p.runs) {
                if (r.picture != null) addText("[picture]", chpx(r.look)) else addText(r.text, chpx(r.look))
            }
            endPara(mark, istdOf(p.kind), paraSprms(p, inTable))
        }

        fun blocks(bs: List<Block>, inTable: Boolean, lastMark: Char) {
            val numbers = IntArray(11)
            for ((idx, b) in bs.withIndex()) {
                val mark = if (idx == bs.size - 1) lastMark else '\r'
                when (b) {
                    is ParaData -> {
                        var n = 0
                        if (b.list == ListKind.NUMBER) { val lv = b.listLevel.coerceIn(1, 10); numbers[lv]++; for (k in lv + 1..10) numbers[k] = 0; n = numbers[lv] }
                        else if (b.list == ListKind.NONE) numbers.fill(0)
                        paragraph(b, inTable, mark, n)
                    }
                    is TableData -> {
                        numbers.fill(0)
                        if (inTable) {
                            // a table inside a cell: its rows as lines of tab-separated text
                            for ((ri, row) in b.rows.withIndex()) {
                                val line = row.sortedBy { it.first }.joinToString("\t") { (_, c) -> PlainText.fromDoc(TextDocData(c.blocks)).replace('\n', ' ') }
                                addText(line, chpx(TextLook(sizePt = td.defaultSizePt)))
                                endPara(if (ri == b.rows.size - 1 && idx == bs.size - 1) lastMark else '\r', 0, paraSprms(ParaData(emptyList()), true))
                            }
                        } else table(b)
                    }
                }
            }
            if (bs.isEmpty()) endPara(lastMark, 0, paraSprms(ParaData(emptyList()), inTable))
        }

        fun table(t: TableData) {
            val cols = maxOf(1, t.cols)
            val total = t.widths.take(cols).sum().takeIf { it > 0f } ?: cols.toFloat()
            val page = Math.round(17 * TWIPS_PER_CM).toInt()
            val xs = IntArray(cols + 1)
            for (c in 0 until cols) xs[c + 1] = xs[c] + Math.round((t.widths.getOrNull(c)?.takeIf { it > 0f } ?: (total / cols)) / total * page)
            // which grid place each cell covers
            val owner = HashMap<Long, Pair<Int, Int>>() // place -> origin (row, col)
            for ((r, row) in t.rows.withIndex()) for ((c, cell) in row) {
                for (dr in 0 until cell.rowSpan) for (dc in 0 until cell.colSpan) owner[SheetData.key(r + dr, c + dc)] = r to c
            }
            for ((r, row) in t.rows.withIndex()) {
                val starts = row.toMap()
                val tcs = IntArray(cols)
                val shades = arrayOfNulls<Int>(cols)
                for (c in 0 until cols) {
                    val o = owner[SheetData.key(r, c)]
                    val cell = starts[c]
                    var tc = 0
                    if (o != null) {
                        val origin = t.rows[o.first].firstOrNull { it.first == o.second }?.second
                        if (origin != null) {
                            shades[c] = origin.background
                            if (origin.colSpan > 1) tc = tc or (if (c == o.second) 1 else 2)
                            if (origin.rowSpan > 1) tc = tc or ((if (r == o.first) 3 else 1) shl 5)
                        }
                    }
                    tcs[c] = tc
                    if (cell != null) blocks(cell.blocks, true, '\u0007')
                    else endPara('\u0007', 0, paraSprms(ParaData(emptyList()), true))
                }
                // row end, with the column positions and cell borders
                val brc = byteArrayOf(4, 1, 1, 0)
                val tdef = LEOut(64)
                tdef.u8(cols)
                for (x in xs) tdef.u16(x and 0xFFFF)
                for (c in 0 until cols) { tdef.u16(tcs[c]).u16(0); repeat(4) { tdef.bytes(brc) } }
                val tdefBytes = tdef.toByteArray()
                val sp = LEOut(64)
                sp.u16(0x2416).u8(1).u16(0x2417).u8(1).u16(0x6649).i32(1)
                sp.u16(0x9602).u16(108)
                sp.u16(0xD605).u8(24); repeat(6) { sp.bytes(brc) }
                sp.u16(0xD608).u16(tdefBytes.size + 1).bytes(tdefBytes)
                if (shades.any { it != null }) {
                    // cell backgrounds: foreground auto, background colour, clear pattern
                    sp.u16(0xD612).u8(cols * 10)
                    for (c in 0 until cols) {
                        sp.i32(0xFF000000.toInt())
                        val bg = shades[c]
                        if (bg == null) sp.i32(0xFF000000.toInt()) else sp.u8((bg shr 16) and 0xFF).u8((bg shr 8) and 0xFF).u8(bg and 0xFF).u8(0)
                        sp.u16(0)
                    }
                }
                endPara('\u0007', 0, sp.toByteArray())
            }
        }

        fun build(): ByteArray {
            blocks(td.blocks, false, '\r')
            if (td.blocks.lastOrNull() is TableData || paras.isEmpty()) endPara('\r', 0, paraSprms(ParaData(emptyList()), false))
            val ccp = text.length
            val fcText = 0x400
            val wd = LEOut(fcText + ccp * 2 + 4096)
            wd.zeros(fcText)
            wd.utf16(text.toString())
            while (wd.size % 512 != 0) wd.u8(0)
            val fcEnd = fcText + ccp * 2
            fun fcOf(cp: Int) = fcText + cp * 2

            // character property pages
            val chpBins = ArrayList<IntArray>() // fcStart, fcEnd, page
            run {
                val runs = charRuns.mapIndexed { k, (cp, grp) -> Triple(fcOf(cp), if (k + 1 < charRuns.size) fcOf(charRuns[k + 1].first) else fcEnd, grp) }
                var k = 0
                while (k < runs.size) {
                    val page = ByteArray(512)
                    var crun = 0
                    var top = 511
                    val fcsList = ArrayList<Int>()
                    val offs = ArrayList<Int>()
                    while (k < runs.size) {
                        val grp = runs[k].third
                        val need = if (grp.isEmpty()) 0 else (1 + grp.size + 1) and 1.inv()
                        val used = 4 * (crun + 2) + (crun + 1)
                        if (used + (511 - top) + need > 511 || crun >= 101) break
                        var off = 0
                        if (grp.isNotEmpty()) {
                            top -= need
                            if (top % 2 == 1) top--
                            page[top] = grp.size.toByte(); System.arraycopy(grp, 0, page, top + 1, grp.size)
                            off = top / 2
                        }
                        fcsList.add(runs[k].first); offs.add(off)
                        crun++; k++
                    }
                    if (crun == 0) throw OdsFormatException("A piece of text has too many formats for .doc")
                    fcsList.add(runs[k - 1].second)
                    val o = LEOut(512)
                    for (f in fcsList) o.i32(f)
                    for (x in offs) o.u8(x)
                    val head = o.toByteArray()
                    System.arraycopy(head, 0, page, 0, head.size)
                    page[511] = crun.toByte()
                    chpBins.add(intArrayOf(fcsList.first(), fcsList.last(), wd.size / 512))
                    wd.bytes(page)
                }
            }
            // paragraph property pages
            val papBins = ArrayList<IntArray>()
            run {
                var k = 0
                var startFc = fcText
                while (k < paras.size) {
                    val page = ByteArray(512)
                    var crun = 0
                    var top = 511
                    val fcsList = arrayListOf(startFc)
                    val offs = ArrayList<Int>()
                    while (k < paras.size) {
                        val (cpEnd, istd, sp) = paras[k]
                        val grp = LEOut(sp.size + 2).u16(istd).bytes(sp).toByteArray()
                        val entry = if (grp.size % 2 == 1) byteArrayOf(((grp.size + 1) / 2).toByte()) + grp else byteArrayOf(0, (grp.size / 2).toByte()) + grp
                        val need = (entry.size + 1) and 1.inv()
                        val used = 4 * (crun + 2) + 13 * (crun + 1)
                        if (used + (511 - top) + need > 511 || crun >= 29) break
                        top -= need
                        if (top % 2 == 1) top--
                        System.arraycopy(entry, 0, page, top, entry.size)
                        offs.add(top / 2)
                        fcsList.add(fcOf(cpEnd))
                        crun++; k++
                    }
                    if (crun == 0) throw OdsFormatException("A paragraph has too many settings for .doc")
                    val o = LEOut(512)
                    for (f in fcsList) o.i32(f)
                    for (x in offs) { o.u8(x); o.zeros(12) }
                    val head = o.toByteArray()
                    System.arraycopy(head, 0, page, 0, head.size)
                    page[511] = crun.toByte()
                    papBins.add(intArrayOf(fcsList.first(), fcsList.last(), wd.size / 512))
                    wd.bytes(page)
                    startFc = fcsList.last()
                }
            }

            // table stream
            val tb = LEOut(8192)
            fun plcBte(bins: List<IntArray>): Pair<Int, Int> {
                val at = tb.size
                for (b in bins) tb.i32(b[0])
                tb.i32(bins.last()[1])
                for (b in bins) tb.i32(b[2])
                return at to (tb.size - at)
            }
            val stsh = tb.size.let { at -> styles(tb); at to (tb.size - at) }
            val sed = tb.size.let { at -> tb.i32(0).i32(ccp).u16(0).i32(-1).u16(0).i32(-1); at to (tb.size - at) }
            val chp = plcBte(chpBins)
            val pap = plcBte(papBins)
            val ffn = tb.size.let { at ->
                tb.u16(fonts.size).u16(0)
                for (f in fonts) {
                    val name = f.take(31)
                    tb.u8(39 + (name.length + 1) * 2)
                    tb.u8(0x26).u16(400).u8(0).u8(0).zeros(10).zeros(24).utf16(name).u16(0)
                }
                at to (tb.size - at)
            }
            val dop = tb.size.let { at ->
                val d = ByteArray(544)
                d[10] = (720 and 0xFF).toByte(); d[11] = (720 shr 8).toByte() // default tab every 1.27 cm
                tb.bytes(d)
                at to 544
            }
            val clx = tb.size.let { at -> tb.u8(2).i32(16).i32(0).i32(ccp).u16(0).i32(fcText).u16(0); at to (tb.size - at) }
            val table = tb.toByteArray()

            // FIB
            val fib = LEOut(1024)
            fib.u16(0xA5EC).u16(0x00C1).u16(0).u16(0x0409).u16(0)
            fib.u16(0x1200) // 1Table, extended characters
            fib.u16(0x00BF).i32(0).u8(0).u8(0).u16(0).u16(0).i32(0).i32(0)
            fib.u16(14); repeat(13) { fib.u16(0) }; fib.u16(0x0409)
            fib.u16(22)
            val lw = IntArray(22)
            lw[0] = wd.size; lw[3] = ccp
            for (v in lw) fib.i32(v)
            fib.u16(0x5D)
            val pairs = Array(0x5D) { intArrayOf(0, 0) }
            pairs[1] = intArrayOf(stsh.first, stsh.second)
            pairs[6] = intArrayOf(sed.first, sed.second)
            pairs[12] = intArrayOf(chp.first, chp.second)
            pairs[13] = intArrayOf(pap.first, pap.second)
            pairs[15] = intArrayOf(ffn.first, ffn.second)
            pairs[31] = intArrayOf(dop.first, dop.second)
            pairs[33] = intArrayOf(clx.first, clx.second)
            for (p in pairs) fib.i32(p[0]).i32(p[1])
            fib.u16(0)
            val wordDoc = wd.toByteArray()
            val f = fib.toByteArray()
            System.arraycopy(f, 0, wordDoc, 0, f.size)
            return Cfb.write(listOf("WordDocument" to wordDoc, "1Table" to table))
        }

        fun styles(o: LEOut) {
            class S(val istd: Int, val sti: Int, val name: String, val sgc: Int, val base: Int, val papx: ByteArray, val chpx: ByteArray)
            val hps = defaultHps
            fun chp(vararg parts: LEOut.() -> Unit) = LEOut(16).also { b -> parts.forEach { it(b) } }.toByteArray()
            val list = listOf(
                S(0, 0, "Normal", 1, 0xFFF, ByteArray(0),
                    chp({ u16(0x4A43).u16(hps) }, { u16(0x4A4F).u16(0) })),
                S(1, 1, "heading 1", 1, 0, LEOut(8).u16(0x2640).u8(0).u16(0x2405).u8(1).toByteArray(), chp({ u16(0x0835).u8(1) }, { u16(0x4A43).u16(Math.round(hps * 1.3f)) })),
                S(2, 2, "heading 2", 1, 0, LEOut(8).u16(0x2640).u8(1).u16(0x2405).u8(1).toByteArray(), chp({ u16(0x0835).u8(1) }, { u16(0x4A43).u16(Math.round(hps * 1.15f)) })),
                S(3, 3, "heading 3", 1, 0, LEOut(8).u16(0x2640).u8(2).u16(0x2405).u8(1).toByteArray(), chp({ u16(0x0835).u8(1) }, { u16(0x4A43).u16(hps) })),
                S(10, 65, "Default Paragraph Font", 2, 0xFFF, ByteArray(0), ByteArray(0)),
                S(15, 62, "Title", 1, 0, LEOut(8).u16(0x2403).u8(1).u16(0x2461).u8(1).toByteArray(), chp({ u16(0x0835).u8(1) }, { u16(0x4A43).u16(56) })),
            ).associateBy { it.istd }
            val cstd = 16
            o.u16(18).u16(cstd).u16(10).u16(1).u16(0x5B).u16(15).u16(0).u16(0).u16(0).u16(0)
            for (i in 0 until cstd) {
                val s = list[i]
                if (s == null) { o.u16(0); continue }
                val std = LEOut(64)
                std.u16(s.sti).u16(s.sgc or (s.base shl 4)).u16((if (s.sgc == 1) 2 else 1) or ((if (s.sgc == 1) 0 else 10) shl 4)).u16(0).u16(0)
                std.u16(s.name.length).utf16(s.name).u16(0)
                if (std.size % 2 == 1) std.u8(0)
                if (s.sgc == 1) {
                    std.u16(2 + s.papx.size).u16(s.istd).bytes(s.papx)
                    if (std.size % 2 == 1) std.u8(0)
                }
                std.u16(s.chpx.size).bytes(s.chpx)
                if (std.size % 2 == 1) std.u8(0)
                val bytes = std.toByteArray()
                // bchUpe: where the property changes start
                o.u16(bytes.size).bytes(bytes)
            }
        }
    }
}
