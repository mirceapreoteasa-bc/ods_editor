package org.odseditor.core.convert

import org.odseditor.core.ListKind
import org.odseditor.core.OdsFormatException
import org.odseditor.core.ParaAlign
import org.odseditor.core.ParaKind
import org.odseditor.core.TextLook
import org.odseditor.core.convert.Ooxml.attr
import org.odseditor.core.convert.Ooxml.kid
import org.odseditor.core.convert.Ooxml.kids
import org.w3c.dom.Element
import java.util.Locale

/** Word documents (.docx): paragraphs, headings, text looks, lists, tables, pictures, links. */
object Docx {
    const val MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    private const val EMU_PER_CM = 360000.0
    private const val TWIPS_PER_CM = 566.929

    /** Word's highlight colour names. */
    private val highlights = mapOf(
        "yellow" to 0xFFFF00, "green" to 0x00FF00, "cyan" to 0x00FFFF, "magenta" to 0xFF00FF, "blue" to 0x0000FF,
        "red" to 0xFF0000, "darkBlue" to 0x000080, "darkCyan" to 0x008080, "darkGreen" to 0x008000,
        "darkMagenta" to 0x800080, "darkRed" to 0x800000, "darkYellow" to 0x808000, "darkGray" to 0x808080,
        "lightGray" to 0xC0C0C0, "black" to 0x000000, "white" to 0xFFFFFF,
    )

    // ================================================================== reading

    /** What a paragraph or character style gives. Null fields: not set by this style. */
    private class RStyle(
        var bold: Boolean? = null, var italic: Boolean? = null, var underline: Boolean? = null, var strike: Boolean? = null,
        var color: Int? = null, var colorSet: Boolean = false, var highlight: Int? = null, var size: Float? = null, var font: String? = null,
    ) {
        fun over(o: RStyle?): RStyle {
            if (o == null) return this
            return RStyle(
                o.bold ?: bold, o.italic ?: italic, o.underline ?: underline, o.strike ?: strike,
                if (o.colorSet) o.color else color, colorSet || o.colorSet, o.highlight ?: highlight, o.size ?: size, o.font ?: font,
            )
        }
        fun look(defaultSize: Float) = TextLook(
            bold = bold == true, italic = italic == true, underline = underline == true, strike = strike == true,
            color = color, highlight = highlight, sizePt = size ?: defaultSize, font = font,
        )
    }

    private class PStyle(val name: String, val basedOn: String?, val outline: Int?, val align: ParaAlign?, val run: RStyle, val numId: String?, val ilvl: Int?)

    private class Reader(val parts: Map<String, ByteArray>, val main: String) {
        val rels = Ooxml.rels(parts, main)
        val styles = HashMap<String, PStyle>()
        var defaults = RStyle()
        var defaultPara: String? = null
        val numFormats = HashMap<String, HashMap<Int, ListKind>>() // numId -> level -> kind

        fun rStyle(rPr: Element?): RStyle {
            val s = RStyle()
            if (rPr == null) return s
            kid(rPr, "b")?.let { s.bold = Ooxml.on(it) }
            kid(rPr, "i")?.let { s.italic = Ooxml.on(it) }
            kid(rPr, "u")?.let { s.underline = attr(it, "val") != "none" }
            (kid(rPr, "strike") ?: kid(rPr, "dstrike"))?.let { s.strike = Ooxml.on(it) }
            kid(rPr, "color")?.let { c -> s.colorSet = true; s.color = attr(c, "val")?.takeIf { it != "auto" }?.toIntOrNull(16)?.takeIf { it != 0 } }
            kid(rPr, "highlight")?.let { h -> s.highlight = highlights[attr(h, "val")] }
            if (s.highlight == null) kid(rPr, "shd")?.let { sh -> attr(sh, "fill")?.takeIf { it != "auto" }?.toIntOrNull(16)?.let { s.highlight = it } }
            kid(rPr, "sz")?.let { attr(it, "val")?.toFloatOrNull()?.let { v -> s.size = v / 2f } }
            kid(rPr, "rFonts")?.let { f -> (attr(f, "ascii") ?: attr(f, "hAnsi"))?.let { s.font = it } }
            return s
        }

        fun align(v: String?): ParaAlign? = when (v) {
            "center" -> ParaAlign.CENTER
            "right", "end" -> ParaAlign.END
            "both", "distribute", "lowKashida", "mediumKashida", "highKashida", "thaiDistribute" -> ParaAlign.JUSTIFY
            "left", "start" -> ParaAlign.START
            else -> null
        }

        init {
            val stylesPath = Ooxml.rels(parts, main).values.firstOrNull { it.endsWith("styles.xml") && !it.contains("Effects") } ?: "word/styles.xml"
            Ooxml.parse(parts, stylesPath)?.documentElement?.let { root ->
                kid(kid(kid(root, "docDefaults"), "rPrDefault"), "rPr")?.let { defaults = rStyle(it) }
                for (s in kids(root, "style")) {
                    val id = attr(s, "styleId") ?: continue
                    val pPr = kid(s, "pPr")
                    val numPr = kid(pPr, "numPr")
                    styles[id] = PStyle(
                        attr(kid(s, "name"), "val") ?: id, attr(kid(s, "basedOn"), "val"),
                        attr(kid(pPr, "outlineLvl"), "val")?.toIntOrNull(), align(attr(kid(pPr, "jc"), "val")), rStyle(kid(s, "rPr")),
                        attr(kid(numPr, "numId"), "val"), attr(kid(numPr, "ilvl"), "val")?.toIntOrNull(),
                    )
                    if (attr(s, "type") == "paragraph" && attr(s, "default").let { it == "1" || it == "true" }) defaultPara = id
                }
            }
            val numPath = rels.values.firstOrNull { it.endsWith("numbering.xml") } ?: "word/numbering.xml"
            Ooxml.parse(parts, numPath)?.documentElement?.let { root ->
                val abstract = HashMap<String, HashMap<Int, ListKind>>()
                for (a in kids(root, "abstractNum")) {
                    val m = HashMap<Int, ListKind>()
                    for (l in kids(a, "lvl")) {
                        val fmt = attr(kid(l, "numFmt"), "val") ?: "decimal"
                        m[attr(l, "ilvl")?.toIntOrNull() ?: 0] = if (fmt == "bullet" || fmt == "none") ListKind.BULLET else ListKind.NUMBER
                    }
                    abstract[attr(a, "abstractNumId") ?: continue] = m
                }
                for (n in kids(root, "num")) {
                    val a = attr(kid(n, "abstractNumId"), "val") ?: continue
                    numFormats[attr(n, "numId") ?: continue] = abstract[a] ?: continue
                }
            }
        }

        fun chain(id: String?): List<PStyle> {
            val out = ArrayList<PStyle>()
            var n = id
            var guard = 0
            while (n != null && guard++ < 20) { val s = styles[n] ?: break; out.add(s); n = s.basedOn }
            return out
        }

        fun runBase(styleId: String?): RStyle {
            var s = defaults
            for (st in chain(styleId).asReversed()) s = s.over(st.run)
            return s
        }

        fun blocks(container: Element, out: MutableList<Block>) {
            for (c in Xml2.children(container)) when (c.localName) {
                "p" -> out.add(paragraph(c))
                "tbl" -> out.add(table(c))
                "sdt" -> kid(c, "sdtContent")?.let { blocks(it, out) }
                "customXml", "ins", "smartTag" -> blocks(c, out)
            }
        }

        fun paragraph(p: Element): ParaData {
            val pPr = kid(p, "pPr")
            val styleId = attr(kid(pPr, "pStyle"), "val") ?: defaultPara
            val chain = chain(styleId)
            val names = chain.map { it.name.lowercase(Locale.ROOT) }
            val outline = attr(kid(pPr, "outlineLvl"), "val")?.toIntOrNull() ?: chain.firstNotNullOfOrNull { it.outline }
            val kind = when {
                names.any { it == "title" } -> ParaKind.TITLE
                names.any { it == "heading 1" } -> ParaKind.H1
                names.any { it == "heading 2" } -> ParaKind.H2
                names.any { it.startsWith("heading ") } -> ParaKind.H3
                outline != null && outline in 0..8 -> when (outline) { 0 -> ParaKind.H1; 1 -> ParaKind.H2; else -> ParaKind.H3 }
                else -> ParaKind.NORMAL
            }
            val align = align(attr(kid(pPr, "jc"), "val")) ?: chain.firstNotNullOfOrNull { it.align }
                ?: if (kind == ParaKind.TITLE) ParaAlign.CENTER else ParaAlign.START
            val numPr = kid(pPr, "numPr")
            val numId = attr(kid(numPr, "numId"), "val") ?: chain.firstNotNullOfOrNull { it.numId }
            val ilvl = attr(kid(numPr, "ilvl"), "val")?.toIntOrNull() ?: chain.firstNotNullOfOrNull { it.ilvl } ?: 0
            val list = if (numId == null || numId == "0") ListKind.NONE else numFormats[numId]?.get(ilvl) ?: ListKind.BULLET
            val base = runBase(styleId)
            val runs = ArrayList<RunData>()
            Runs(base).walk(p, runs, null)
            // merge neighbours with one look
            val merged = ArrayList<RunData>()
            for (r in runs) {
                val last = merged.lastOrNull()
                if (last != null && last.picture == null && r.picture == null && last.look == r.look && last.link == r.link) merged[merged.size - 1] = last.copy(text = last.text + r.text)
                else merged.add(r)
            }
            return ParaData(merged, kind, align, list, ilvl + 1)
        }

        /** Walks the runs of a paragraph; a field shows only its result. */
        inner class Runs(val base: RStyle) {
            var fieldDepth = 0
            var inResult = BooleanArray(16)

            fun showing() = fieldDepth == 0 || inResult[fieldDepth.coerceAtMost(15)]

            fun walk(el: Element, out: MutableList<RunData>, link: String?) {
                for (c in Xml2.children(el)) when (c.localName) {
                    "r" -> run(c, out, link)
                    "hyperlink" -> {
                        val id = c.getAttributeNS(Ooxml.REL_NS, "id").ifEmpty { attr(c, "id") ?: "" }
                        val target = rels[id]?.removePrefix("external:") ?: attr(c, "anchor")?.let { "#$it" }
                        walk(c, out, target ?: link)
                    }
                    "ins", "smartTag", "customXml", "fldSimple", "bdo", "dir" -> walk(c, out, link)
                    "sdt" -> kid(c, "sdtContent")?.let { walk(it, out, link) }
                    "del", "moveFrom", "pPr", "bookmarkStart", "bookmarkEnd", "proofErr", "commentRangeStart", "commentRangeEnd" -> {}
                }
            }

            fun run(r: Element, out: MutableList<RunData>, link: String?) {
                val rPr = kid(r, "rPr")
                var st = base
                attr(kid(rPr, "rStyle"), "val")?.let { cs -> for (s in chain(cs).asReversed()) st = st.over(s.run) }
                st = st.over(rStyle(rPr))
                val look = st.look(defaults.size ?: 11f)
                val sb = StringBuilder()
                fun flush() { if (sb.isNotEmpty()) { out.add(RunData(sb.toString(), look, link)); sb.setLength(0) } }
                for (c in Xml2.children(r)) when (c.localName) {
                    "fldChar" -> when (attr(c, "fldCharType")) {
                        "begin" -> { fieldDepth++; if (fieldDepth < 16) inResult[fieldDepth] = false }
                        "separate" -> if (fieldDepth in 1..15) inResult[fieldDepth] = true
                        "end" -> if (fieldDepth > 0) fieldDepth--
                    }
                    "t" -> if (showing()) sb.append(c.textContent)
                    "tab", "ptab" -> if (showing()) sb.append('\t')
                    "br", "cr" -> if (showing() && attr(c, "type") != "page" && attr(c, "type") != "column") sb.append('\n')
                    "noBreakHyphen" -> if (showing()) sb.append('-')
                    "softHyphen" -> {}
                    "sym" -> if (showing()) attr(c, "char")?.toIntOrNull(16)?.let { sb.append(if (it in 0xF000..0xF0FF) '•' else it.toChar()) }
                    "drawing", "pict", "object" -> if (showing()) {
                        picture(c)?.let { flush(); out.add(RunData("", look, link, it)) }
                    }
                    "AlternateContent" -> {
                        val choice = kid(c, "Choice") ?: kid(c, "Fallback")
                        choice?.let { ch -> for (d in Xml2.children(ch)) if (d.localName == "drawing" || d.localName == "pict") picture(d)?.let { flush(); out.add(RunData("", look, link, it)) } }
                    }
                }
                flush()
            }
        }

        fun picture(el: Element): PictureData? {
            val blip = Ooxml.all(el, "blip").firstOrNull()
            val id = blip?.let { it.getAttributeNS(Ooxml.REL_NS, "embed").ifEmpty { attr(it, "embed") } }
                ?: Ooxml.all(el, "imagedata").firstOrNull()?.let { it.getAttributeNS(Ooxml.REL_NS, "id").ifEmpty { attr(it, "id") } }
                ?: return null
            val path = rels[id]?.takeUnless { it.startsWith("external:") } ?: return null
            val bytes = parts[path] ?: return null
            val mime = mimeOfImage(bytes)
            if (!mime.startsWith("image/")) return null // EMF / WMF cannot be shown on the phone
            val ext = Ooxml.all(el, "extent").firstOrNull()
            val w = attr(ext, "cx")?.toLongOrNull()?.let { it / EMU_PER_CM }
            val h = attr(ext, "cy")?.toLongOrNull()?.let { it / EMU_PER_CM }
            val (cw, ch) = Extract.pictureSize(bytes, w, h)
            return PictureData(bytes, mime, cw, ch)
        }

        fun table(t: Element): TableData {
            val widths = kid(t, "tblGrid")?.let { g -> kids(g, "gridCol").map { attr(it, "w")?.toFloatOrNull() ?: 0f } } ?: emptyList()
            class Cell(val blocks: List<Block>, var rowSpan: Int, val colSpan: Int, val bg: Int?)
            val grid = ArrayList<MutableList<Pair<Int, Cell>>>()
            val origin = HashMap<Int, Cell>() // column -> cell a vertical merge continues
            var cols = widths.size
            for (tr in kids(t, "tr").ifEmpty { Ooxml.all(t, "tr").filter { (it.parentNode as? Element) === t } }) {
                val row = ArrayList<Pair<Int, Cell>>()
                var col = attr(kid(kid(tr, "trPr"), "gridBefore"), "val")?.toIntOrNull() ?: 0
                val tcs = ArrayList<Element>()
                for (c in Xml2.children(tr)) when (c.localName) {
                    "tc" -> tcs.add(c)
                    "sdt" -> kid(c, "sdtContent")?.let { tcs.addAll(kids(it, "tc")) }
                }
                for (tc in tcs) {
                    val tcPr = kid(tc, "tcPr")
                    val span = attr(kid(tcPr, "gridSpan"), "val")?.toIntOrNull()?.coerceIn(1, 64) ?: 1
                    val vm = kid(tcPr, "vMerge")
                    val vmVal = attr(vm, "val")
                    if (vm != null && vmVal != "restart" && origin[col] != null) {
                        origin[col]!!.rowSpan++
                    } else {
                        val bs = ArrayList<Block>()
                        blocks(tc, bs)
                        val bg = attr(kid(tcPr, "shd"), "fill")?.takeIf { it != "auto" }?.toIntOrNull(16)
                        val cell = Cell(bs, 1, span, bg)
                        row.add(col to cell)
                        if (vm != null) origin[col] = cell else origin.remove(col)
                    }
                    if (vm == null) for (k in col until col + span) if (k != col) origin.remove(k)
                    col += span
                }
                cols = maxOf(cols, col)
                grid.add(row)
            }
            val rows = grid.map { r -> r.map { (c, cell) -> c to TableCellData(cell.blocks, cell.rowSpan, cell.colSpan, cell.bg) } }
            return TableData(rows, cols, if (widths.size >= cols) widths else widths + List(cols - widths.size) { 0f })
        }
    }

    fun read(bytes: ByteArray): TextDocData {
        val parts = Ooxml.read(bytes, "Word (.docx)")
        val main = Ooxml.mainPart(parts, "word/document.xml")
        val doc = Ooxml.parse(parts, main) ?: throw OdsFormatException("Not a Word document: $main is missing")
        val body = Ooxml.kid(doc.documentElement, "body") ?: throw OdsFormatException("The Word document has no body")
        val r = Reader(parts, main)
        val blocks = ArrayList<Block>()
        r.blocks(body, blocks)
        return TextDocData(blocks, r.defaults.size ?: 11f, r.defaults.font)
    }

    // ================================================================== writing

    fun write(td: TextDocData): ByteArray = Writer(td).build()

    private class Writer(val td: TextDocData) {
        val rels = ArrayList<String>()   // relationship xml, rId = index + 10
        val media = LinkedHashMap<String, ByteArray>()
        val nums = ArrayList<ListKind>() // numId = index + 1, each its own numbering (restarts)
        var pictureCount = 0

        fun rel(type: String, target: String, external: Boolean = false): String {
            val id = "rId${rels.size + 10}"
            rels.add("<Relationship Id=\"$id\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/$type\" Target=\"${Ooxml.text(target)}\"${if (external) " TargetMode=\"External\"" else ""}/>")
            return id
        }

        fun runProps(l: TextLook): String {
            val sb = StringBuilder()
            l.font?.let { val f = Ooxml.text(it); sb.append("<w:rFonts w:ascii=\"$f\" w:hAnsi=\"$f\" w:cs=\"$f\"/>") }
            if (l.bold) sb.append("<w:b/>")
            if (l.italic) sb.append("<w:i/>")
            if (l.strike) sb.append("<w:strike/>")
            l.color?.let { sb.append("<w:color w:val=\"${String.format("%06X", it)}\"/>") }
            if (l.sizePt != td.defaultSizePt) sb.append("<w:sz w:val=\"${Math.round(l.sizePt * 2)}\"/><w:szCs w:val=\"${Math.round(l.sizePt * 2)}\"/>")
            l.highlight?.let { h ->
                val named = highlights.entries.firstOrNull { it.value == h }?.key
                if (named != null) sb.append("<w:highlight w:val=\"$named\"/>") else sb.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"${String.format("%06X", h)}\"/>")
            }
            if (l.underline) sb.append("<w:u w:val=\"single\"/>")
            return if (sb.isEmpty()) "" else "<w:rPr>$sb</w:rPr>"
        }

        fun textRuns(text: String, props: String): String {
            val sb = StringBuilder("<w:r>$props")
            val buf = StringBuilder()
            fun flush() { if (buf.isNotEmpty()) { sb.append("<w:t xml:space=\"preserve\">").append(Ooxml.text(buf.toString())).append("</w:t>"); buf.setLength(0) } }
            for (ch in text) when (ch) {
                '\t' -> { flush(); sb.append("<w:tab/>") }
                '\n' -> { flush(); sb.append("<w:br/>") }
                '\r' -> {}
                else -> buf.append(ch)
            }
            flush()
            return sb.append("</w:r>").toString()
        }

        fun pictureRun(p: PictureData): String {
            pictureCount++
            val ext = when (p.mime) { "image/png" -> "png"; "image/gif" -> "gif"; "image/bmp" -> "bmp"; "image/webp" -> "webp"; else -> "jpeg" }
            val name = "media/image$pictureCount.$ext"
            media["word/$name"] = p.bytes
            val id = rel("image", name)
            val cx = Math.round(p.widthCm * EMU_PER_CM)
            val cy = Math.round(p.heightCm * EMU_PER_CM)
            return "<w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"$cx\" cy=\"$cy\"/><wp:docPr id=\"$pictureCount\" name=\"Picture $pictureCount\"/>" +
                "<wp:cNvGraphicFramePr><a:graphicFrameLocks noChangeAspect=\"1\"/></wp:cNvGraphicFramePr>" +
                "<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic><pic:nvPicPr><pic:cNvPr id=\"$pictureCount\" name=\"image$pictureCount.$ext\"/><pic:cNvPicPr/></pic:nvPicPr>" +
                "<pic:blipFill><a:blip r:embed=\"$id\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>" +
                "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>"
        }

        fun paragraph(p: ParaData, numId: Int?): String {
            val sb = StringBuilder("<w:p>")
            val pPr = StringBuilder()
            when (p.kind) {
                ParaKind.TITLE -> pPr.append("<w:pStyle w:val=\"Title\"/>")
                ParaKind.H1 -> pPr.append("<w:pStyle w:val=\"Heading1\"/>")
                ParaKind.H2 -> pPr.append("<w:pStyle w:val=\"Heading2\"/>")
                ParaKind.H3 -> pPr.append("<w:pStyle w:val=\"Heading3\"/>")
                ParaKind.NORMAL -> if (numId != null) pPr.append("<w:pStyle w:val=\"ListParagraph\"/>")
            }
            if (numId != null) pPr.append("<w:numPr><w:ilvl w:val=\"${(p.listLevel - 1).coerceIn(0, 8)}\"/><w:numId w:val=\"$numId\"/></w:numPr>")
            val natural = if (p.kind == ParaKind.TITLE) ParaAlign.CENTER else ParaAlign.START
            if (p.align != natural) pPr.append("<w:jc w:val=\"${when (p.align) { ParaAlign.START -> "left"; ParaAlign.CENTER -> "center"; ParaAlign.END -> "right"; ParaAlign.JUSTIFY -> "both" }}\"/>")
            if (pPr.isNotEmpty()) sb.append("<w:pPr>$pPr</w:pPr>")
            var i = 0
            while (i < p.runs.size) {
                val link = p.runs[i].link
                var j = i
                val inner = StringBuilder()
                while (j < p.runs.size && p.runs[j].link == link) {
                    val r = p.runs[j]
                    inner.append(if (r.picture != null) pictureRun(r.picture) else if (r.text.isEmpty()) "" else textRuns(r.text, runProps(r.look)))
                    j++
                }
                if (link != null && inner.isNotEmpty()) {
                    if (link.startsWith("#")) sb.append("<w:hyperlink w:anchor=\"${Ooxml.text(link.removePrefix("#"))}\">$inner</w:hyperlink>")
                    else sb.append("<w:hyperlink r:id=\"${rel("hyperlink", link, true)}\">$inner</w:hyperlink>")
                } else sb.append(inner)
                i = j
            }
            return sb.append("</w:p>").toString()
        }

        fun blocks(bs: List<Block>, totalTwips: Int): String {
            val sb = StringBuilder()
            var lastList: ListKind? = null
            var numId = 0
            for (b in bs) when (b) {
                is ParaData -> {
                    if (b.list == ListKind.NONE) { lastList = null; sb.append(paragraph(b, null)) }
                    else {
                        if (b.list != lastList) { nums.add(b.list); numId = nums.size; lastList = b.list }
                        sb.append(paragraph(b, numId))
                    }
                }
                is TableData -> { lastList = null; sb.append(table(b, totalTwips)) }
            }
            return sb.toString()
        }

        fun table(t: TableData, totalTwips: Int): String {
            val cols = maxOf(1, t.cols)
            val total = t.widths.take(cols).sum().takeIf { it > 0f } ?: cols.toFloat()
            val tw = (0 until cols).map { c -> Math.round((t.widths.getOrNull(c)?.takeIf { it > 0f } ?: (total / cols)) / total * totalTwips) }
            val sb = StringBuilder("<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/><w:tblW w:w=\"$totalTwips\" w:type=\"dxa\"/>")
            sb.append("<w:tblBorders>")
            for (side in listOf("top", "left", "bottom", "right", "insideH", "insideV")) sb.append("<w:$side w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"000000\"/>")
            sb.append("</w:tblBorders><w:tblLayout w:type=\"fixed\"/></w:tblPr><w:tblGrid>")
            for (w in tw) sb.append("<w:gridCol w:w=\"$w\"/>")
            sb.append("</w:tblGrid>")
            // where a cell from a row above still covers a place: column -> (col span, rows left)
            val down = HashMap<Int, IntArray>()
            for (row in t.rows) {
                sb.append("<w:tr>")
                val starts = row.toMap()
                var c = 0
                while (c < cols) {
                    val cont = down[c]
                    val cell = starts[c]
                    when {
                        cont != null && cell == null -> {
                            val span = cont[0].coerceAtMost(cols - c)
                            sb.append("<w:tc><w:tcPr><w:tcW w:w=\"${tw.subList(c, c + span).sum()}\" w:type=\"dxa\"/>")
                            if (span > 1) sb.append("<w:gridSpan w:val=\"$span\"/>")
                            sb.append("<w:vMerge/></w:tcPr><w:p/></w:tc>")
                            if (--cont[1] <= 0) down.remove(c)
                            c += span
                        }
                        cell != null -> {
                            val span = cell.colSpan.coerceIn(1, cols - c)
                            sb.append("<w:tc><w:tcPr><w:tcW w:w=\"${tw.subList(c, c + span).sum()}\" w:type=\"dxa\"/>")
                            if (span > 1) sb.append("<w:gridSpan w:val=\"$span\"/>")
                            if (cell.rowSpan > 1) { sb.append("<w:vMerge w:val=\"restart\"/>"); down[c] = intArrayOf(span, cell.rowSpan - 1) }
                            cell.background?.let { sb.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"${String.format("%06X", it)}\"/>") }
                            sb.append("</w:tcPr>")
                            val inner = blocks(cell.blocks, tw.subList(c, c + span).sum())
                            // a cell must end with a paragraph
                            sb.append(if (inner.isEmpty()) "<w:p/>" else if (cell.blocks.last() is TableData) "$inner<w:p/>" else inner)
                            sb.append("</w:tc>")
                            c += span
                        }
                        else -> { sb.append("<w:tc><w:tcPr><w:tcW w:w=\"${tw[c]}\" w:type=\"dxa\"/></w:tcPr><w:p/></w:tc>"); c++ }
                    }
                }
                sb.append("</w:tr>")
            }
            if (t.rows.isEmpty()) sb.append("<w:tr>" + tw.joinToString("") { "<w:tc><w:tcPr><w:tcW w:w=\"$it\" w:type=\"dxa\"/></w:tcPr><w:p/></w:tc>" } + "</w:tr>")
            return sb.append("</w:tbl>").toString()
        }

        fun build(): ByteArray {
            val pageTwips = Math.round(17 * TWIPS_PER_CM).toInt()
            var body = blocks(td.blocks, pageTwips)
            if (td.blocks.lastOrNull() is TableData || body.isEmpty()) body += "<w:p/>"
            val doc = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134" w:header="709" w:footer="709" w:gutter="0"/></w:sectPr></w:body></w:document>"""
            val parts = LinkedHashMap<String, ByteArray>()
            fun put(n: String, s: String) { parts[n] = s.toByteArray(Charsets.UTF_8) }
            val exts = media.keys.map { it.substringAfterLast('.') }.toSortedSet()
            put("[Content_Types].xml", buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/>""")
                for (e in exts) append("<Default Extension=\"$e\" ContentType=\"image/${if (e == "jpg") "jpeg" else e}\"/>")
                append("""<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/><Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/><Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/><Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/></Types>""")
            })
            put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/><Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/></Relationships>""")
            put("docProps/core.xml", Ooxml.coreProps())
            put("docProps/app.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties"><Application>ods_editor for Android</Application></Properties>""")
            put("word/document.xml", doc)
            put("word/_rels/document.xml.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/>${rels.joinToString("")}</Relationships>""")
            put("word/styles.xml", styles())
            put("word/numbering.xml", numbering())
            parts.putAll(media)
            return Ooxml.zip(parts)
        }

        fun styles(): String {
            val font = Ooxml.text(td.defaultFont ?: "Liberation Serif")
            val sz = Math.round(td.defaultSizePt * 2)
            fun heading(id: String, name: String, level: Int, size: Int) =
                "<w:style w:type=\"paragraph\" w:styleId=\"$id\"><w:name w:val=\"$name\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"120\"/><w:outlineLvl w:val=\"$level\"/></w:pPr><w:rPr><w:b/><w:bCs/><w:sz w:val=\"$size\"/><w:szCs w:val=\"$size\"/></w:rPr></w:style>"
            return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="$font" w:hAnsi="$font" w:cs="$font" w:eastAsia="$font"/><w:sz w:val="$sz"/><w:szCs w:val="$sz"/><w:lang w:val="en-CA"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="120"/></w:pPr></w:pPrDefault></w:docDefaults>""" +
                "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
                "<w:style w:type=\"paragraph\" w:styleId=\"Title\"><w:name w:val=\"Title\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/><w:pPr><w:jc w:val=\"center\"/><w:spacing w:before=\"240\" w:after=\"120\"/></w:pPr><w:rPr><w:b/><w:bCs/><w:sz w:val=\"56\"/><w:szCs w:val=\"56\"/></w:rPr></w:style>" +
                heading("Heading1", "heading 1", 0, Math.round(td.defaultSizePt * 2 * 1.3f)) +
                heading("Heading2", "heading 2", 1, Math.round(td.defaultSizePt * 2 * 1.15f)) +
                heading("Heading3", "heading 3", 2, Math.round(td.defaultSizePt * 2 * 1.01f)) +
                "<w:style w:type=\"paragraph\" w:styleId=\"ListParagraph\"><w:name w:val=\"List Paragraph\"/><w:basedOn w:val=\"Normal\"/><w:qFormat/><w:pPr><w:spacing w:after=\"0\"/></w:pPr></w:style>" +
                "<w:style w:type=\"character\" w:styleId=\"Hyperlink\"><w:name w:val=\"Hyperlink\"/><w:rPr><w:color w:val=\"0563C1\"/><w:u w:val=\"single\"/></w:rPr></w:style>" +
                "<w:style w:type=\"table\" w:styleId=\"TableGrid\"><w:name w:val=\"Table Grid\"/><w:tblPr><w:tblBorders><w:top w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/><w:left w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/><w:bottom w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/><w:right w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/><w:insideH w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/><w:insideV w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/></w:tblBorders><w:tblCellMar><w:left w:w=\"55\" w:type=\"dxa\"/><w:right w:w=\"55\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr></w:style>" +
                "</w:styles>"
        }

        fun numbering(): String {
            val bullets = listOf("•", "◦", "▪")
            fun abstract(id: Int, kind: ListKind) = buildString {
                append("<w:abstractNum w:abstractNumId=\"$id\"><w:multiLevelType w:val=\"hybridMultilevel\"/>")
                for (l in 0..8) {
                    val left = 720 + 360 * l
                    if (kind == ListKind.NUMBER) append("<w:lvl w:ilvl=\"$l\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/><w:lvlText w:val=\"%${l + 1}.\"/><w:lvlJc w:val=\"left\"/><w:pPr><w:ind w:left=\"$left\" w:hanging=\"360\"/></w:pPr></w:lvl>")
                    else append("<w:lvl w:ilvl=\"$l\"><w:start w:val=\"1\"/><w:numFmt w:val=\"bullet\"/><w:lvlText w:val=\"${bullets[l % 3]}\"/><w:lvlJc w:val=\"left\"/><w:pPr><w:ind w:left=\"$left\" w:hanging=\"360\"/></w:pPr></w:lvl>")
                }
                append("</w:abstractNum>")
            }
            return buildString {
                append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">""")
                append(abstract(0, ListKind.BULLET)).append(abstract(1, ListKind.NUMBER))
                for ((i, k) in nums.withIndex()) {
                    append("<w:num w:numId=\"${i + 1}\"><w:abstractNumId w:val=\"${if (k == ListKind.NUMBER) 1 else 0}\"/>")
                    if (k == ListKind.NUMBER) append("<w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"1\"/></w:lvlOverride>")
                    append("</w:num>")
                }
                append("</w:numbering>")
            }
        }
    }
}

/** Child elements, for the converters. */
internal object Xml2 {
    fun children(el: Element): List<Element> = org.odseditor.core.Xml.children(el)
}
