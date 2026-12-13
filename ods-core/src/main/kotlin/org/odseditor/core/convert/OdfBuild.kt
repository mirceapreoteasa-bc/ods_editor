package org.odseditor.core.convert

import org.odseditor.core.Align
import org.odseditor.core.CellLook
import org.odseditor.core.Dates
import org.odseditor.core.ListKind
import org.odseditor.core.NewDocDefaults
import org.odseditor.core.NumKind
import org.odseditor.core.NumberText
import org.odseditor.core.Ns
import org.odseditor.core.OdfPackage
import org.odseditor.core.OdsDocument
import org.odseditor.core.ParaAlign
import org.odseditor.core.ParaKind
import org.odseditor.core.StyleBook
import org.odseditor.core.Templates
import org.odseditor.core.TextLook
import org.odseditor.core.Value
import org.odseditor.core.formula.Syntax
import java.util.Locale

/** Turns the plain model into .ods / .odt packages the editor opens like any other. */
object OdfBuild {
    private const val DRAW = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
    private const val XLINK = "http://www.w3.org/1999/xlink"
    private const val NS = "xmlns:office=\"${Ns.OFFICE}\" xmlns:style=\"${Ns.STYLE}\" xmlns:text=\"${Ns.TEXT}\" " +
        "xmlns:table=\"${Ns.TABLE}\" xmlns:fo=\"${Ns.FO}\" xmlns:number=\"${Ns.NUMBER}\" xmlns:svg=\"${Ns.SVG}\" " +
        "xmlns:draw=\"$DRAW\" xmlns:xlink=\"$XLINK\" xmlns:of=\"${Ns.OF}\""

    fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) when {
            ch == '&' -> sb.append("&amp;")
            ch == '<' -> sb.append("&lt;")
            ch == '>' -> sb.append("&gt;")
            ch == '"' -> sb.append("&quot;")
            ch == '\t' || ch == '\n' || ch == '\r' -> sb.append(ch)
            ch < ' ' || ch == '￾' || ch == '￿' -> {} // not allowed in XML
            else -> sb.append(ch)
        }
        return sb.toString()
    }

    private fun cm(v: Double) = String.format(Locale.ROOT, "%.3fcm", v)
    private fun pt(v: Float) = StyleBook.ptText(v)

    /** Text with spaces, tabs and line breaks the OpenDocument way (inside a text:p or text:span). */
    fun textXml(text: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when (ch) {
                '\t' -> { sb.append("<text:tab/>"); i++ }
                '\n' -> { sb.append("<text:line-break/>"); i++ }
                '\r' -> i++
                ' ' -> {
                    var n = 1
                    while (i + n < text.length && text[i + n] == ' ') n++
                    val between = i > 0 && text[i - 1] != '\t' && text[i - 1] != '\n' && i + n < text.length
                    var extra = n
                    if (between) { sb.append(' '); extra-- }
                    if (extra > 0) sb.append(if (extra > 1) "<text:s text:c=\"$extra\"/>" else "<text:s/>")
                    i += n
                }
                else -> { sb.append(esc(ch.toString())); i++ }
            }
        }
        return sb.toString()
    }

    private fun fontDecls(names: Collection<String>) = names.joinToString("") { name ->
        "<style:font-face style:name=\"${esc(name)}\" svg:font-family=\"${esc(if (name.contains(' ')) "'$name'" else name)}\" " +
            "style:font-family-generic=\"${OdsDocument.genericFamily(name)}\"/>"
    }

    private fun manifest(mime: String, extra: List<Pair<String, String>>): String =
        """<?xml version="1.0" encoding="UTF-8"?>
<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3"><manifest:file-entry manifest:full-path="/" manifest:version="1.3" manifest:media-type="$mime"/><manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/><manifest:file-entry manifest:full-path="styles.xml" manifest:media-type="text/xml"/><manifest:file-entry manifest:full-path="meta.xml" manifest:media-type="text/xml"/>""" +
            extra.joinToString("") { "<manifest:file-entry manifest:full-path=\"${esc(it.first)}\" manifest:media-type=\"${esc(it.second)}\"/>" } +
            "</manifest:manifest>\n"

    private fun pack(mime: String, content: String, styles: String, files: Map<String, ByteArray>, fileMimes: List<Pair<String, String>>): ByteArray {
        val e = LinkedHashMap<String, ByteArray>()
        e["mimetype"] = mime.toByteArray(Charsets.US_ASCII)
        e["content.xml"] = content.toByteArray(Charsets.UTF_8)
        e["styles.xml"] = styles.toByteArray(Charsets.UTF_8)
        e["meta.xml"] = Templates.meta().toByteArray(Charsets.UTF_8)
        e.putAll(files)
        e["META-INF/manifest.xml"] = manifest(mime, fileMimes).toByteArray(Charsets.UTF_8)
        return OdfPackage.write(e, mime) { null }
    }

    // ================================================================== spreadsheets

    fun ods(wb: WorkbookData): ByteArray {
        val defaults = NewDocDefaults()
        val fonts = LinkedHashSet<String>().apply { add(defaults.fontName) }
        val auto = StringBuilder()
        val colStyles = LinkedHashMap<String, String>()   // width text -> style name
        val rowStyles = LinkedHashMap<String, String>()
        val cellStyles = LinkedHashMap<String, String>()  // signature -> style name
        val dataStyles = LinkedHashMap<String, String>()
        val defaultRow = "ro1"
        rowStyles["default"] = defaultRow
        auto.append("<style:style style:name=\"ta1\" style:family=\"table\" style:master-page-name=\"Default\"><style:table-properties table:display=\"true\" style:writing-mode=\"lr-tb\"/></style:style>")
        auto.append("<style:style style:name=\"$defaultRow\" style:family=\"table-row\"><style:table-row-properties style:row-height=\"0.452cm\" fo:break-before=\"auto\" style:use-optimal-row-height=\"true\"/></style:style>")

        fun colStyle(w: Double): String {
            val key = cm(w)
            return colStyles.getOrPut(key) {
                val n = "co${colStyles.size + 1}"
                auto.append("<style:style style:name=\"$n\" style:family=\"table-column\"><style:table-column-properties fo:break-before=\"auto\" style:column-width=\"$key\"/></style:style>")
                n
            }
        }
        fun rowStyle(h: Double): String {
            val key = cm(h)
            return rowStyles.getOrPut(key) {
                val n = "ro${rowStyles.size + 1}"
                auto.append("<style:style style:name=\"$n\" style:family=\"table-row\"><style:table-row-properties style:row-height=\"$key\" fo:break-before=\"auto\" style:use-optimal-row-height=\"false\"/></style:style>")
                n
            }
        }
        fun dataStyle(decimals: Int, grouping: Boolean, percent: Boolean): String {
            val key = "$decimals|$grouping|$percent"
            return dataStyles.getOrPut(key) {
                val n = "NW${dataStyles.size + 1}"
                val num = "<number:number number:decimal-places=\"$decimals\" number:min-decimal-places=\"$decimals\" number:min-integer-digits=\"1\"${if (grouping) " number:grouping=\"true\"" else ""}/>"
                auto.append(
                    if (percent) "<number:percentage-style style:name=\"$n\">$num<number:text>%</number:text></number:percentage-style>"
                    else "<number:number-style style:name=\"$n\">$num</number:number-style>"
                )
                n
            }
        }
        /** ISO-like date / date-time / time looks, the same text the editor shows. */
        fun dateStyle(v: Value.Num): String? {
            val key = when (v.kind) {
                NumKind.DATE -> if (v.v == Math.floor(v.v)) "D" else "DT"
                NumKind.TIME -> "T"
                else -> return null
            }
            return dataStyles.getOrPut(key) {
                val n = "NW${dataStyles.size + 1}"
                val date = "<number:year number:style=\"long\"/><number:text>-</number:text><number:month number:style=\"long\"/><number:text>-</number:text><number:day number:style=\"long\"/>"
                val time = "<number:hours number:style=\"long\"/><number:text>:</number:text><number:minutes number:style=\"long\"/><number:text>:</number:text><number:seconds number:style=\"long\"/>"
                auto.append(when (key) {
                    "D" -> "<number:date-style style:name=\"$n\">$date</number:date-style>"
                    "DT" -> "<number:date-style style:name=\"$n\">$date<number:text> </number:text>$time</number:date-style>"
                    else -> "<number:time-style style:name=\"$n\">$time</number:time-style>"
                })
                n
            }
        }
        fun cellStyle(d: CellData): String? {
            val l = d.look
            val percent = (d.value as? Value.Num)?.kind == NumKind.PERCENT
            val ds = (d.value as? Value.Num)?.let { dateStyle(it) } ?: d.decimals?.let { dataStyle(it, d.grouping, percent) }
            if (l == CellLook() && ds == null) return null
            val sig = "$l|$ds"
            return cellStyles.getOrPut(sig) {
                val n = "ce${cellStyles.size + 1}"
                val text = StringBuilder()
                if (l.bold) text.append(" fo:font-weight=\"bold\" style:font-weight-asian=\"bold\" style:font-weight-complex=\"bold\"")
                if (l.italic) text.append(" fo:font-style=\"italic\" style:font-style-asian=\"italic\" style:font-style-complex=\"italic\"")
                if (l.underline) text.append(" style:text-underline-style=\"solid\" style:text-underline-width=\"auto\" style:text-underline-color=\"font-color\"")
                l.color?.let { text.append(" fo:color=\"${StyleBook.hex(it)}\"") }
                l.fontSizePt?.let { text.append(" fo:font-size=\"${pt(it)}\" style:font-size-asian=\"${pt(it)}\" style:font-size-complex=\"${pt(it)}\"") }
                l.fontName?.let { fonts.add(it); text.append(" style:font-name=\"${esc(it)}\"") }
                val cell = StringBuilder()
                l.background?.let { cell.append(" fo:background-color=\"${StyleBook.hex(it)}\"") }
                val b = "0.06pt solid #000000"
                if (l.borderTop && l.borderBottom && l.borderLeft && l.borderRight) cell.append(" fo:border=\"$b\"") else {
                    if (l.borderTop) cell.append(" fo:border-top=\"$b\"")
                    if (l.borderBottom) cell.append(" fo:border-bottom=\"$b\"")
                    if (l.borderLeft) cell.append(" fo:border-left=\"$b\"")
                    if (l.borderRight) cell.append(" fo:border-right=\"$b\"")
                }
                if (l.wrap) cell.append(" fo:wrap-option=\"wrap\"")
                val para = when (l.align) {
                    Align.CENTER -> " fo:text-align=\"center\""
                    Align.END -> " fo:text-align=\"end\""
                    Align.START -> " fo:text-align=\"start\""
                    null -> ""
                }
                if (para.isNotEmpty()) cell.append(" style:text-align-source=\"fix\"")
                auto.append("<style:style style:name=\"$n\" style:family=\"table-cell\" style:parent-style-name=\"Default\"${ds?.let { " style:data-style-name=\"$it\"" } ?: ""}>")
                if (cell.isNotEmpty()) auto.append("<style:table-cell-properties$cell/>")
                if (para.isNotEmpty()) auto.append("<style:paragraph-properties$para/>")
                if (text.isNotEmpty()) auto.append("<style:text-properties$text/>")
                auto.append("</style:style>")
                n
            }
        }

        val body = StringBuilder()
        val sheets = wb.sheets.ifEmpty { mutableListOf(SheetData("Sheet1")) }
        val usedNames = HashSet<String>()
        for (sh in sheets) {
            var name = sh.name.ifBlank { "Sheet" }.replace(Regex("[\\[\\]*?:/\\\\']"), "_").take(100)
            if (!usedNames.add(name.lowercase())) { var i = 2; while (!usedNames.add("${name}_$i".lowercase())) i++; name = "${name}_$i" }
            body.append("<table:table table:name=\"${esc(name)}\" table:style-name=\"ta1\">")
            val rows = maxOf(sh.rowCount, sh.merges.maxOfOrNull { it[2] + 1 } ?: 0)
            val cols = maxOf(sh.colCount, sh.merges.maxOfOrNull { it[3] + 1 } ?: 0, sh.colWidthsCm.keys.maxOfOrNull { it + 1 } ?: 0, 1)
            // columns: runs of one width
            val defaultCol = colStyle(2.258)
            var c = 0
            while (c < cols) {
                val st = sh.colWidthsCm[c]?.let { colStyle(it) } ?: defaultCol
                var n = 1
                while (c + n < cols && (sh.colWidthsCm[c + n]?.let { colStyle(it) } ?: defaultCol) == st) n++
                body.append("<table:table-column table:style-name=\"$st\"${if (n > 1) " table:number-columns-repeated=\"$n\"" else ""} table:default-cell-style-name=\"Default\"/>")
                c += n
            }
            // merged areas: origin -> spans, covered places
            val spans = HashMap<Long, IntArray>()
            val covered = HashSet<Long>()
            for (m in sh.merges) {
                if (m[2] < m[0] || m[3] < m[1] || (m[2] == m[0] && m[3] == m[1])) continue
                spans[SheetData.key(m[0], m[1])] = intArrayOf(m[2] - m[0] + 1, m[3] - m[1] + 1)
                for (r in m[0]..m[2]) for (cc in m[1]..m[3]) if (r != m[0] || cc != m[1]) covered.add(SheetData.key(r, cc))
            }
            val byRow = HashMap<Int, MutableList<Int>>()
            for (k in sh.cells.keys) byRow.getOrPut(SheetData.row(k)) { ArrayList() }.add(SheetData.col(k))
            for (k in covered) byRow.getOrPut(SheetData.row(k)) { ArrayList() }.add(SheetData.col(k))
            for (k in spans.keys) byRow.getOrPut(SheetData.row(k)) { ArrayList() }.add(SheetData.col(k))
            var r = 0
            while (r < rows) {
                val rs = sh.rowHeightsCm[r]?.let { rowStyle(it) } ?: defaultRow
                val inRow = byRow[r]
                if (inRow == null) {
                    var n = 1
                    while (r + n < rows && byRow[r + n] == null && (sh.rowHeightsCm[r + n]?.let { rowStyle(it) } ?: defaultRow) == rs) n++
                    body.append("<table:table-row table:style-name=\"$rs\"${if (n > 1) " table:number-rows-repeated=\"$n\"" else ""}><table:table-cell table:number-columns-repeated=\"$cols\"/></table:table-row>")
                    r += n
                    continue
                }
                body.append("<table:table-row table:style-name=\"$rs\">")
                val present = inRow.toSortedSet()
                var col = 0
                for (cc in present) {
                    if (cc > col) body.append("<table:table-cell${if (cc - col > 1) " table:number-columns-repeated=\"${cc - col}\"" else ""}/>")
                    val k = SheetData.key(r, cc)
                    if (k in covered) body.append("<table:covered-table-cell/>")
                    else body.append(cellXml(sh.get(r, cc), spans[k], ::cellStyle))
                    col = cc + 1
                }
                if (col < cols) body.append("<table:table-cell${if (cols - col > 1) " table:number-columns-repeated=\"${cols - col}\"" else ""}/>")
                body.append("</table:table-row>")
                r++
            }
            if (rows == 0) body.append("<table:table-row table:style-name=\"$defaultRow\"><table:table-cell table:number-columns-repeated=\"$cols\"/></table:table-row>")
            body.append("</table:table>")
        }
        val content = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content $NS office:version="1.3"><office:font-face-decls>${fontDecls(fonts)}</office:font-face-decls><office:automatic-styles>$auto</office:automatic-styles><office:body><office:spreadsheet>$body</office:spreadsheet></office:body></office:document-content>
"""
        return pack(OdfPackage.MIME_ODS, content, Templates.styles(defaults), emptyMap(), emptyList())
    }

    private fun cellXml(d: CellData?, span: IntArray?, style: (CellData) -> String?): String {
        val sb = StringBuilder("<table:table-cell")
        if (d != null) style(d)?.let { sb.append(" table:style-name=\"$it\"") }
        span?.let { sb.append(" table:number-rows-spanned=\"${it[0]}\" table:number-columns-spanned=\"${it[1]}\"") }
        if (d == null) return sb.append("/>").toString()
        val odfFormula = d.formula?.let { f -> runCatching { Syntax.userToOdf(if (f.startsWith("=")) f else "=$f") }.getOrNull() }
        odfFormula?.let { sb.append(" table:formula=\"${esc(it)}\"") }
        val v = d.value
        when (v) {
            Value.Empty -> if (odfFormula != null) sb.append(" office:value-type=\"string\" office:string-value=\"\"")
            is Value.Num -> when (v.kind) {
                NumKind.DATE -> sb.append(" office:value-type=\"date\" office:date-value=\"${Dates.formatOdfDate(v.v)}\"")
                NumKind.TIME -> sb.append(" office:value-type=\"time\" office:time-value=\"${Dates.formatOdfDuration(v.v)}\"")
                NumKind.PERCENT -> sb.append(" office:value-type=\"percentage\" office:value=\"${num(v.v)}\"")
                NumKind.CURRENCY -> sb.append(" office:value-type=\"currency\" office:value=\"${num(v.v)}\"")
                NumKind.FLOAT -> sb.append(" office:value-type=\"float\" office:value=\"${num(v.v)}\"")
            }
            is Value.Bool -> sb.append(" office:value-type=\"boolean\" office:boolean-value=\"${v.b}\"")
            is Value.Text -> { sb.append(" office:value-type=\"string\""); if (odfFormula != null) sb.append(" office:string-value=\"${esc(v.s)}\"") }
            is Value.Err -> sb.append(" office:value-type=\"string\" office:string-value=\"\"")
        }
        val shown = when {
            v is Value.Num && d.decimals != null && v.kind != NumKind.DATE && v.kind != NumKind.TIME ->
                NumberText.fixed(if (v.kind == NumKind.PERCENT) v.v * 100 else v.v, d.decimals, d.grouping) + if (v.kind == NumKind.PERCENT) "%" else ""
            else -> NumberText.show(v)
        }
        if (shown.isEmpty()) return sb.append("/>").toString()
        sb.append(">")
        for (line in shown.split('\n')) sb.append("<text:p>").append(textXml(line)).append("</text:p>")
        return sb.append("</table:table-cell>").toString()
    }

    private fun num(d: Double): String =
        if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString().let {
            if (it.contains('E')) java.math.BigDecimal(d).round(java.math.MathContext(17)).stripTrailingZeros().toPlainString() else it
        }

    // ================================================================== text documents

    fun odt(td: TextDocData): ByteArray = OdtWriter(td).build()

    private class OdtWriter(val td: TextDocData) {
        val defaults = NewDocDefaults(fontName = td.defaultFont ?: "Liberation Serif", fontSizePt = td.defaultSizePt)
        val fonts = LinkedHashSet<String>().apply { add(defaults.fontName) }
        val auto = StringBuilder()
        val textStyles = LinkedHashMap<TextLook, String>()
        val paraStyles = LinkedHashMap<String, String>()
        val files = LinkedHashMap<String, ByteArray>()
        val fileMimes = ArrayList<Pair<String, String>>()
        val listStyles = HashSet<ListKind>()
        var tableCount = 0
        var frameCount = 0
        val base = TextLook(sizePt = td.defaultSizePt)

        fun textStyle(l: TextLook): String? {
            val look = if (l.font == td.defaultFont) l.copy(font = null) else l
            if (look == base.copy(font = null) || look == base) return null
            return textStyles.getOrPut(look) {
                val n = "T${textStyles.size + 1}"
                val a = StringBuilder()
                if (look.bold) a.append(" fo:font-weight=\"bold\" style:font-weight-asian=\"bold\" style:font-weight-complex=\"bold\"")
                if (look.italic) a.append(" fo:font-style=\"italic\" style:font-style-asian=\"italic\" style:font-style-complex=\"italic\"")
                if (look.underline) a.append(" style:text-underline-style=\"solid\" style:text-underline-width=\"auto\" style:text-underline-color=\"font-color\"")
                if (look.strike) a.append(" style:text-line-through-style=\"solid\" style:text-line-through-type=\"single\"")
                look.color?.let { a.append(" fo:color=\"${StyleBook.hex(it)}\"") }
                look.highlight?.let { a.append(" fo:background-color=\"${StyleBook.hex(it)}\"") }
                if (look.sizePt != td.defaultSizePt) a.append(" fo:font-size=\"${pt(look.sizePt)}\" style:font-size-asian=\"${pt(look.sizePt)}\" style:font-size-complex=\"${pt(look.sizePt)}\"")
                look.font?.let { fonts.add(it); a.append(" style:font-name=\"${esc(it)}\"") }
                auto.append("<style:style style:name=\"$n\" style:family=\"text\"><style:text-properties$a/></style:style>")
                n
            }
        }

        fun paraStyle(kind: ParaKind, align: ParaAlign): String {
            val parent = kind.styleName
            val natural = if (kind == ParaKind.TITLE) ParaAlign.CENTER else ParaAlign.START
            if (align == natural) return parent
            return paraStyles.getOrPut("$parent|$align") {
                val n = "P${paraStyles.size + 1}"
                val a = when (align) { ParaAlign.START -> "start"; ParaAlign.CENTER -> "center"; ParaAlign.END -> "end"; ParaAlign.JUSTIFY -> "justify" }
                auto.append("<style:style style:name=\"$n\" style:family=\"paragraph\" style:parent-style-name=\"$parent\"><style:paragraph-properties fo:text-align=\"$a\"/></style:style>")
                n
            }
        }

        fun listStyle(kind: ListKind): String {
            val name = if (kind == ListKind.NUMBER) "LW_Number" else "LW_Bullet"
            if (listStyles.add(kind)) {
                val bullets = listOf("•", "◦", "▪")
                auto.append("<text:list-style style:name=\"$name\">")
                for (level in 1..10) {
                    val left = String.format(Locale.ROOT, "%.3fcm", 0.635 * level)
                    val props = "<style:list-level-properties text:list-level-position-and-space-mode=\"label-alignment\"><style:list-level-label-alignment text:label-followed-by=\"listtab\" text:list-tab-stop-position=\"$left\" fo:text-indent=\"-0.635cm\" fo:margin-left=\"$left\"/></style:list-level-properties>"
                    if (kind == ListKind.NUMBER) auto.append("<text:list-level-style-number text:level=\"$level\" style:num-suffix=\".\" style:num-format=\"1\">$props</text:list-level-style-number>")
                    else auto.append("<text:list-level-style-bullet text:level=\"$level\" text:bullet-char=\"${bullets[(level - 1) % 3]}\">$props</text:list-level-style-bullet>")
                }
                auto.append("</text:list-style>")
            }
            return name
        }

        fun runsXml(runs: List<RunData>): String {
            val sb = StringBuilder()
            for (r in runs) {
                val inner = if (r.picture != null) pictureXml(r.picture) else textXml(r.text)
                if (inner.isEmpty()) continue
                val st = if (r.picture != null) null else textStyle(r.look)
                var piece = if (st != null) "<text:span text:style-name=\"$st\">$inner</text:span>" else inner
                if (r.link != null) piece = "<text:a xlink:type=\"simple\" xlink:href=\"${esc(r.link)}\">$piece</text:a>"
                sb.append(piece)
            }
            return sb.toString()
        }

        fun pictureXml(p: PictureData): String {
            frameCount++
            val ext = when (p.mime) { "image/png" -> "png"; "image/gif" -> "gif"; "image/webp" -> "webp"; "image/bmp" -> "bmp"; else -> "jpg" }
            val path = "Pictures/image$frameCount.$ext"
            files[path] = p.bytes
            fileMimes.add(path to p.mime)
            return "<draw:frame draw:name=\"Image$frameCount\" text:anchor-type=\"as-char\" svg:width=\"${cm(p.widthCm)}\" svg:height=\"${cm(p.heightCm)}\" draw:z-index=\"0\">" +
                "<draw:image xlink:href=\"$path\" xlink:type=\"simple\" xlink:show=\"embed\" xlink:actuate=\"onLoad\"/></draw:frame>"
        }

        fun paraXml(p: ParaData): String {
            val st = paraStyle(p.kind, p.align)
            val inner = runsXml(p.runs)
            return if (p.kind.level > 0) "<text:h text:style-name=\"$st\" text:outline-level=\"${p.kind.level}\">$inner</text:h>"
            else "<text:p text:style-name=\"$st\">$inner</text:p>"
        }

        fun blocksXml(blocks: List<Block>): String {
            val sb = StringBuilder()
            var i = 0
            while (i < blocks.size) {
                val b = blocks[i]
                when {
                    b is ParaData && b.list != ListKind.NONE -> {
                        var j = i
                        while (j < blocks.size && (blocks[j] as? ParaData)?.list == b.list) j++
                        @Suppress("UNCHECKED_CAST")
                        val items = blocks.subList(i, j) as List<ParaData>
                        sb.append("<text:list text:style-name=\"${listStyle(b.list)}\">")
                        listItems(items, 0, 1, sb)
                        sb.append("</text:list>")
                        i = j
                    }
                    b is ParaData -> { sb.append(paraXml(b)); i++ }
                    b is TableData -> { sb.append(tableXml(b)); i++ }
                    else -> i++
                }
            }
            return sb.toString()
        }

        /** Items from [start] at list [level]; deeper items go into nested lists. Returns where it stopped. */
        fun listItems(items: List<ParaData>, start: Int, level: Int, sb: StringBuilder): Int {
            var i = start
            while (i < items.size) {
                val lv = items[i].listLevel.coerceIn(1, 10)
                if (lv < level) return i
                sb.append("<text:list-item>")
                if (lv == level) { sb.append(paraXml(items[i])); i++ }
                if (i < items.size && items[i].listLevel.coerceIn(1, 10) > level) {
                    sb.append("<text:list>")
                    i = listItems(items, i, level + 1, sb)
                    sb.append("</text:list>")
                }
                sb.append("</text:list-item>")
            }
            return i
        }

        fun tableXml(t: TableData): String {
            tableCount++
            val name = "Table$tableCount"
            val cols = maxOf(1, t.cols)
            auto.append("<style:style style:name=\"$name\" style:family=\"table\"><style:table-properties style:width=\"17cm\" table:align=\"margins\"/></style:style>")
            val total = t.widths.take(cols).sum().takeIf { it > 0f } ?: cols.toFloat()
            val sb = StringBuilder("<table:table table:name=\"$name\" table:style-name=\"$name\">")
            for (c in 0 until cols) {
                val w = t.widths.getOrNull(c)?.takeIf { it > 0f } ?: (total / cols)
                val rel = maxOf(1, Math.round(w / total * 65535f))
                auto.append("<style:style style:name=\"$name.C$c\" style:family=\"table-column\"><style:table-column-properties style:rel-column-width=\"$rel*\"/></style:style>")
                sb.append("<table:table-column table:style-name=\"$name.C$c\"/>")
            }
            auto.append("<style:style style:name=\"$name.Cell\" style:family=\"table-cell\"><style:table-cell-properties fo:padding=\"0.097cm\" fo:border=\"0.5pt solid #000000\"/></style:style>")
            val bgStyles = HashMap<Int, String>()
            // covered places from spans
            val covered = HashSet<Long>()
            for ((r, row) in t.rows.withIndex()) for ((c, cell) in row) {
                for (dr in 0 until cell.rowSpan) for (dc in 0 until cell.colSpan) if (dr != 0 || dc != 0) covered.add(SheetData.key(r + dr, c + dc))
            }
            for ((r, row) in t.rows.withIndex()) {
                sb.append("<table:table-row>")
                val byCol = row.toMap()
                for (c in 0 until cols) {
                    val cell = byCol[c]
                    if (cell == null) {
                        if (SheetData.key(r, c) in covered) sb.append("<table:covered-table-cell/>")
                        else sb.append("<table:table-cell table:style-name=\"$name.Cell\" office:value-type=\"string\"><text:p text:style-name=\"Standard\"/></table:table-cell>")
                        continue
                    }
                    val st = cell.background?.let { bg ->
                        bgStyles.getOrPut(bg) {
                            val n = "$name.Bg${bgStyles.size + 1}"
                            auto.append("<style:style style:name=\"$n\" style:family=\"table-cell\"><style:table-cell-properties fo:padding=\"0.097cm\" fo:border=\"0.5pt solid #000000\" fo:background-color=\"${StyleBook.hex(bg)}\"/></style:style>")
                            n
                        }
                    } ?: "$name.Cell"
                    sb.append("<table:table-cell table:style-name=\"$st\" office:value-type=\"string\"")
                    if (cell.rowSpan > 1) sb.append(" table:number-rows-spanned=\"${cell.rowSpan}\"")
                    if (cell.colSpan > 1) sb.append(" table:number-columns-spanned=\"${minOf(cell.colSpan, cols - c)}\"")
                    sb.append(">")
                    val inner = blocksXml(cell.blocks)
                    sb.append(inner.ifEmpty { "<text:p text:style-name=\"Standard\"/>" })
                    sb.append("</table:table-cell>")
                }
                sb.append("</table:table-row>")
            }
            if (t.rows.isEmpty()) sb.append("<table:table-row>" + "<table:table-cell><text:p/></table:table-cell>".repeat(cols) + "</table:table-row>")
            return sb.append("</table:table>").toString()
        }

        fun build(): ByteArray {
            val body = blocksXml(td.blocks).ifEmpty { "<text:p text:style-name=\"Standard\"/>" }
            val content = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content $NS office:version="1.3"><office:font-face-decls>${fontDecls(fonts)}</office:font-face-decls><office:automatic-styles>$auto</office:automatic-styles><office:body><office:text><text:sequence-decls><text:sequence-decl text:display-outline-level="0" text:name="Illustration"/><text:sequence-decl text:display-outline-level="0" text:name="Table"/><text:sequence-decl text:display-outline-level="0" text:name="Text"/><text:sequence-decl text:display-outline-level="0" text:name="Drawing"/><text:sequence-decl text:display-outline-level="0" text:name="Figure"/></text:sequence-decls>$body</office:text></office:body></office:document-content>
"""
            return pack(OdfPackage.MIME_ODT, content, Templates.textStyles(defaults), files, fileMimes)
        }
    }
}
