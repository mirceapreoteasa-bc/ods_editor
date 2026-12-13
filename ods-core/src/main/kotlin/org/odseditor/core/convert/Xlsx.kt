package org.odseditor.core.convert

import org.odseditor.core.Align
import org.odseditor.core.CellLook
import org.odseditor.core.CellRef
import org.odseditor.core.NumKind
import org.odseditor.core.NumberText
import org.odseditor.core.OdsFormatException
import org.odseditor.core.Value
import org.odseditor.core.formula.Syntax
import org.w3c.dom.Element
import java.util.Locale
import org.odseditor.core.convert.Ooxml.all
import org.odseditor.core.convert.Ooxml.attr
import org.odseditor.core.convert.Ooxml.kid
import org.odseditor.core.convert.Ooxml.kids

/** Excel workbooks (.xlsx): values, formulas, cell looks, column widths, row heights, merged cells. */
object Xlsx {
    const val MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    // ================================================================== reading

    private class Xf(val look: CellLook, val fmt: ExcelCommon.NumFormat)

    fun read(bytes: ByteArray): WorkbookData {
        val parts = Ooxml.read(bytes, "Excel (.xlsx)")
        val main = Ooxml.mainPart(parts, "xl/workbook.xml")
        val wbDoc = Ooxml.parse(parts, main) ?: throw OdsFormatException("Not an Excel workbook: $main is missing")
        val wbEl = wbDoc.documentElement
        val date1904 = Ooxml.on(kid(wbEl, "workbookPr"), "date1904") == true && attr(kid(wbEl, "workbookPr"), "date1904") != null
        val rels = Ooxml.rels(parts, main)
        val relTypes = relTypes(parts, main)
        val dir = main.substringBeforeLast('/', "")
        fun byType(suffix: String, fallback: String) = relTypes.entries.firstOrNull { it.value.endsWith(suffix) }?.key?.let { rels[it] } ?: fallback

        val theme = readTheme(parts, byType("/theme", "$dir/theme/theme1.xml"))
        val strings = readStrings(parts, byType("/sharedStrings", "$dir/sharedStrings.xml"))
        val xfs = readStyles(parts, byType("/styles", "$dir/styles.xml"), theme)

        val wb = WorkbookData()
        val sheetsEl = kid(wbEl, "sheets") ?: throw OdsFormatException("The workbook lists no sheets")
        for (s in kids(sheetsEl, "sheet")) {
            val name = attr(s, "name") ?: "Sheet${wb.sheets.size + 1}"
            val path = rels[s.getAttributeNS(Ooxml.REL_NS, "id").ifEmpty { attr(s, "id") ?: "" }] ?: continue
            val doc = Ooxml.parse(parts, path) ?: continue // a chart sheet or a missing part
            if (doc.documentElement.localName != "worksheet") continue
            wb.sheets.add(readSheet(name, doc.documentElement, strings, xfs, date1904))
        }
        if (wb.sheets.isEmpty()) throw OdsFormatException("The workbook has no worksheets this app can show")
        return wb
    }

    private fun relTypes(parts: Map<String, ByteArray>, part: String): Map<String, String> {
        val dir = part.substringBeforeLast('/', "")
        val doc = Ooxml.parse(parts, (if (dir.isEmpty()) "" else "$dir/") + "_rels/" + part.substringAfterLast('/') + ".rels") ?: return emptyMap()
        return kids(doc.documentElement, "Relationship").associate { (attr(it, "Id") ?: "") to (attr(it, "Type") ?: "") }
    }

    private fun readStrings(parts: Map<String, ByteArray>, path: String): List<String> {
        val doc = Ooxml.parse(parts, path) ?: return emptyList()
        return kids(doc.documentElement, "si").map { si -> stringOf(si) }
    }

    /** Text of an si / is element: its t, or its runs' t, without phonetic guides. */
    private fun stringOf(el: Element): String {
        kid(el, "t")?.let { return unescape(it.textContent) }
        return kids(el, "r").joinToString("") { r -> kid(r, "t")?.textContent?.let(::unescape) ?: "" }
    }

    /** Excel writes characters XML cannot hold as _xHHHH_. */
    private fun unescape(s: String): String =
        if (!s.contains("_x")) s else Regex("_x([0-9A-Fa-f]{4})_").replace(s) { it.groupValues[1].toInt(16).toChar().toString() }

    private fun readTheme(parts: Map<String, ByteArray>, path: String): List<Int> {
        val doc = Ooxml.parse(parts, path) ?: return emptyList()
        val scheme = all(doc.documentElement, "clrScheme").firstOrNull() ?: return emptyList()
        val byName = HashMap<String, Int>()
        for (c in Ooxml.kids(scheme, "dk1") + kids(scheme, "lt1") + kids(scheme, "dk2") + kids(scheme, "lt2") +
            (1..6).flatMap { kids(scheme, "accent$it") } + kids(scheme, "hlink") + kids(scheme, "folHlink")) {
            val v = kid(c, "srgbClr")?.let { attr(it, "val") } ?: kid(c, "sysClr")?.let { attr(it, "lastClr") } ?: continue
            v.toIntOrNull(16)?.let { byName[c.localName] = it }
        }
        // Excel's theme numbers: 0 lt1, 1 dk1, 2 lt2, 3 dk2, then the accents
        return listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")
            .map { byName[it] ?: 0 }
    }

    private fun color(el: Element?, theme: List<Int>): Int? {
        if (el == null || attr(el, "auto") == "1") return null
        val base = attr(el, "rgb")?.let { it.takeLast(6).toIntOrNull(16) }
            ?: attr(el, "theme")?.toIntOrNull()?.let { theme.getOrNull(it) ?: if (it == 1) 0 else if (it == 0) 0xFFFFFF else null }
            ?: attr(el, "indexed")?.toIntOrNull()?.let { if (it == 64) null else ExcelCommon.indexedColor(it) }
            ?: return null
        val tint = attr(el, "tint")?.toDoubleOrNull() ?: return base
        fun ch(v: Int) = (if (tint < 0) v * (1 + tint) else v + (255 - v) * tint).toInt().coerceIn(0, 255)
        return (ch((base shr 16) and 0xFF) shl 16) or (ch((base shr 8) and 0xFF) shl 8) or ch(base and 0xFF)
    }

    private fun readStyles(parts: Map<String, ByteArray>, path: String, theme: List<Int>): List<Xf> {
        val doc = Ooxml.parse(parts, path) ?: return emptyList()
        val root = doc.documentElement
        val formats = HashMap<Int, String>(ExcelCommon.builtinFormats)
        kid(root, "numFmts")?.let { for (f in kids(it, "numFmt")) { val id = attr(f, "numFmtId")?.toIntOrNull() ?: continue; formats[id] = attr(f, "formatCode") ?: continue } }
        class Font(val bold: Boolean, val italic: Boolean, val underline: Boolean, val color: Int?, val size: Float?, val name: String?)
        val fonts = kid(root, "fonts")?.let { kids(it, "font") }?.map { f ->
            Font(
                Ooxml.on(kid(f, "b")) == true, Ooxml.on(kid(f, "i")) == true,
                kid(f, "u")?.let { attr(it, "val") != "none" } == true,
                color(kid(f, "color"), theme), attr(kid(f, "sz"), "val")?.toFloatOrNull(), attr(kid(f, "name"), "val"),
            )
        } ?: emptyList()
        val fills = kid(root, "fills")?.let { kids(it, "fill") }?.map { f ->
            val p = kid(f, "patternFill")
            if (p == null || attr(p, "patternType") == null || attr(p, "patternType") == "none") null
            else color(kid(p, "fgColor"), theme) ?: color(kid(p, "bgColor"), theme)
        } ?: emptyList()
        val borders = kid(root, "borders")?.let { kids(it, "border") }?.map { b ->
            fun side(n: String) = kid(b, n)?.let { attr(it, "style") != null && attr(it, "style") != "none" } == true
            booleanArrayOf(side("top"), side("bottom"), side("left") || side("start"), side("right") || side("end"))
        } ?: emptyList()
        val defaultFont = fonts.firstOrNull()
        val xfs = kid(root, "cellXfs")?.let { kids(it, "xf") } ?: return emptyList()
        return xfs.map { xf ->
            val font = attr(xf, "fontId")?.toIntOrNull()?.let { fonts.getOrNull(it) }
            val fill = attr(xf, "fillId")?.toIntOrNull()?.let { fills.getOrNull(it) }
            val border = attr(xf, "borderId")?.toIntOrNull()?.let { borders.getOrNull(it) } ?: BooleanArray(4)
            val al = kid(xf, "alignment")
            val look = CellLook(
                bold = font?.bold == true, italic = font?.italic == true, underline = font?.underline == true,
                color = font?.color?.takeIf { it != 0 }, background = fill,
                fontSizePt = font?.size?.takeIf { it != defaultFont?.size },
                fontName = font?.name?.takeIf { it != defaultFont?.name },
                borderTop = border[0], borderBottom = border[1], borderLeft = border[2], borderRight = border[3],
                align = when (attr(al, "horizontal")) { "center", "centerContinuous" -> Align.CENTER; "right" -> Align.END; "left" -> Align.START; else -> null },
                wrap = attr(al, "wrapText").let { it == "1" || it == "true" },
            )
            Xf(look, ExcelCommon.understand(formats[attr(xf, "numFmtId")?.toIntOrNull() ?: 0]))
        }
    }

    private fun readSheet(name: String, ws: Element, strings: List<String>, xfs: List<Xf>, date1904: Boolean): SheetData {
        val sh = SheetData(name)
        kid(ws, "cols")?.let { cols ->
            for (col in kids(cols, "col")) {
                val min = attr(col, "min")?.toIntOrNull() ?: continue
                val max = (attr(col, "max")?.toIntOrNull() ?: min).coerceAtMost(min + 1024)
                val w = attr(col, "width")?.toDoubleOrNull() ?: continue
                if (max >= 16000) continue // "all remaining columns"
                for (c in min..max) sh.colWidthsCm[c - 1] = w * ExcelCommon.CM_PER_CHAR
            }
        }
        val shared = HashMap<String, Triple<String, Int, Int>>() // si -> (formula, row, col)
        val data = kid(ws, "sheetData") ?: return sh
        var rowIndex = -1
        for (row in kids(data, "row")) {
            rowIndex = attr(row, "r")?.toIntOrNull()?.minus(1) ?: (rowIndex + 1)
            if (attr(row, "customHeight").let { it == "1" || it == "true" }) attr(row, "ht")?.toDoubleOrNull()?.let { sh.rowHeightsCm[rowIndex] = ExcelCommon.ptToCm(it) }
            var colIndex = -1
            for (c in kids(row, "c")) {
                val pos = attr(c, "r")?.let { CellRef.parse(it) }
                val r = pos?.first ?: rowIndex
                val col = pos?.second ?: (colIndex + 1)
                colIndex = col
                val xf = attr(c, "s")?.toIntOrNull()?.let { xfs.getOrNull(it) }
                val t = attr(c, "t") ?: "n"
                val v = kid(c, "v")?.textContent
                val value: Value = when (t) {
                    "s" -> v?.trim()?.toIntOrNull()?.let { strings.getOrNull(it) }?.let { Value.Text(it) } ?: Value.Empty
                    "inlineStr" -> kid(c, "is")?.let { Value.Text(stringOf(it)) } ?: Value.Empty
                    "str" -> Value.Text(unescape(v ?: ""))
                    "b" -> if (v == null) Value.Empty else Value.Bool(v.trim() == "1" || v.trim() == "true")
                    "e" -> if (v == null) Value.Empty else Value.Err(v.trim())
                    "d" -> v?.let { org.odseditor.core.Dates.parseOdfDate(it.trim()) }?.let { Value.Num(it, NumKind.DATE) } ?: Value.Empty
                    else -> v?.trim()?.toDoubleOrNull()?.let { num ->
                        val kind = xf?.fmt?.kind ?: NumKind.FLOAT
                        val n = if (date1904 && (kind == NumKind.DATE)) num + 1462 else num
                        Value.Num(n, kind)
                    } ?: Value.Empty
                }
                var formula: String? = null
                kid(c, "f")?.let { f ->
                    val text = f.textContent.trim()
                    if (attr(f, "t") == "shared") {
                        val si = attr(f, "si") ?: ""
                        if (text.isNotEmpty()) { shared[si] = Triple(text, r, col); formula = ExcelCommon.formulaFromFile(text) }
                        else shared[si]?.let { (base, br, bc) ->
                            formula = runCatching { Syntax.shift(ExcelCommon.formulaFromFile(base), r - br, col - bc) }.getOrNull()
                        }
                    } else if (text.isNotEmpty()) formula = ExcelCommon.formulaFromFile(text)
                }
                val look = xf?.look ?: CellLook()
                if (value == Value.Empty && formula == null && look == CellLook()) continue
                sh.put(r, col, CellData(value, formula, look, xf?.fmt?.decimals, xf?.fmt?.grouping ?: false))
            }
        }
        kid(ws, "mergeCells")?.let { m ->
            for (mc in kids(m, "mergeCell")) {
                val ref = attr(mc, "ref") ?: continue
                val a = CellRef.parse(ref.substringBefore(':')) ?: continue
                val b = CellRef.parse(ref.substringAfter(':', ref)) ?: continue
                sh.merges.add(intArrayOf(a.first, a.second, b.first, b.second))
            }
        }
        return sh
    }

    // ================================================================== writing

    fun write(wb: WorkbookData): ByteArray {
        val strings = LinkedHashMap<String, Int>()
        fun si(s: String) = strings.getOrPut(s) { strings.size }
        val styles = StyleTable()
        val sheetXml = wb.sheets.map { sheetXml(it, ::si, styles) }

        val parts = LinkedHashMap<String, ByteArray>()
        fun put(name: String, s: String) { parts[name] = s.toByteArray(Charsets.UTF_8) }
        put("[Content_Types].xml", buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
            for (i in sheetXml.indices) append("""<Override PartName="/xl/worksheets/sheet${i + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
            append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/><Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/><Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/><Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/></Types>""")
        })
        put("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/><Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/></Relationships>""")
        put("docProps/core.xml", Ooxml.coreProps())
        put("docProps/app.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties"><Application>ods_editor for Android</Application></Properties>""")
        put("xl/workbook.xml", buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><bookViews><workbookView/></bookViews><sheets>""")
            val used = HashSet<String>()
            for ((i, s) in wb.sheets.withIndex()) {
                var n = s.name.replace(Regex("[\\[\\]*?:/\\\\]"), "_").take(31).ifBlank { "Sheet${i + 1}" }
                while (!used.add(n.lowercase())) n = n.take(28) + "_" + (i + 1)
                append("<sheet name=\"${Ooxml.text(n)}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>")
            }
            append("</sheets><calcPr calcId=\"191029\" fullCalcOnLoad=\"1\"/></workbook>")
        })
        put("xl/_rels/workbook.xml.rels", buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
            val n = sheetXml.size
            for (i in 0 until n) append("""<Relationship Id="rId${i + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${i + 1}.xml"/>""")
            append("""<Relationship Id="rId${n + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/><Relationship Id="rId${n + 2}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/></Relationships>""")
        })
        for ((i, x) in sheetXml.withIndex()) put("xl/worksheets/sheet${i + 1}.xml", x)
        put("xl/styles.xml", styles.xml())
        put("xl/sharedStrings.xml", buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="${strings.size}" uniqueCount="${strings.size}">""")
            for (s in strings.keys) append("<si><t xml:space=\"preserve\">").append(Ooxml.text(s)).append("</t></si>")
            append("</sst>")
        })
        return Ooxml.zip(parts)
    }

    private fun num(d: Double): String = if (d == Math.rint(d) && Math.abs(d) < 1e15) d.toLong().toString() else d.toString()

    private fun sheetXml(sh: SheetData, si: (String) -> Int, styles: StyleTable): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""")
        val rows = sh.rowCount
        val cols = sh.colCount
        if (rows > 0 && cols > 0) sb.append("<dimension ref=\"A1:${CellRef.name(rows - 1, cols - 1)}\"/>")
        sb.append("<sheetFormatPr defaultRowHeight=\"12.8\"/>")
        if (sh.colWidthsCm.isNotEmpty()) {
            sb.append("<cols>")
            for (c in sh.colWidthsCm.keys.sorted()) {
                val w = String.format(Locale.ROOT, "%.2f", sh.colWidthsCm[c]!! / ExcelCommon.CM_PER_CHAR)
                sb.append("<col min=\"${c + 1}\" max=\"${c + 1}\" width=\"$w\" customWidth=\"1\"/>")
            }
            sb.append("</cols>")
        }
        sb.append("<sheetData>")
        val byRow = sh.cells.keys.groupBy { SheetData.row(it) }
        for (r in (byRow.keys + sh.rowHeightsCm.keys).toSortedSet()) {
            sb.append("<row r=\"${r + 1}\"")
            sh.rowHeightsCm[r]?.let { sb.append(" ht=\"${String.format(Locale.ROOT, "%.2f", ExcelCommon.cmToPt(it))}\" customHeight=\"1\"") }
            sb.append(">")
            for (k in (byRow[r] ?: emptyList()).sortedBy { SheetData.col(it) }) {
                val d = sh.cells[k]!!
                val ref = CellRef.name(r, SheetData.col(k))
                val s = styles.index(d)
                val sAttr = if (s > 0) " s=\"$s\"" else ""
                val f = d.formula?.let { "<f>${Ooxml.text(ExcelCommon.formulaToFile(it))}</f>" } ?: ""
                when (val v = d.value) {
                    Value.Empty -> sb.append("<c r=\"$ref\"$sAttr${if (f.isNotEmpty()) " t=\"str\"" else ""}>$f${if (f.isNotEmpty()) "<v></v>" else ""}</c>")
                    is Value.Num -> sb.append("<c r=\"$ref\"$sAttr>$f<v>${num(v.v)}</v></c>")
                    is Value.Bool -> sb.append("<c r=\"$ref\"$sAttr t=\"b\">$f<v>${if (v.b) 1 else 0}</v></c>")
                    is Value.Err -> sb.append("<c r=\"$ref\"$sAttr t=\"e\">$f<v>${Ooxml.text(v.code)}</v></c>")
                    is Value.Text ->
                        if (f.isNotEmpty()) sb.append("<c r=\"$ref\"$sAttr t=\"str\">$f<v>${Ooxml.text(v.s)}</v></c>")
                        else sb.append("<c r=\"$ref\"$sAttr t=\"s\"><v>${si(v.s)}</v></c>")
                }
            }
            sb.append("</row>")
        }
        sb.append("</sheetData>")
        if (sh.merges.isNotEmpty()) {
            sb.append("<mergeCells count=\"${sh.merges.size}\">")
            for (m in sh.merges) sb.append("<mergeCell ref=\"${CellRef.name(m[0], m[1])}:${CellRef.name(m[2], m[3])}\"/>")
            sb.append("</mergeCells>")
        }
        sb.append("<pageMargins left=\"0.7\" right=\"0.7\" top=\"0.75\" bottom=\"0.75\" header=\"0.3\" footer=\"0.3\"/></worksheet>")
        return sb.toString()
    }

    /** Fonts, fills, borders, number formats and the cell formats made of them. */
    private class StyleTable {
        val fonts = LinkedHashMap<String, Int>()
        val fills = LinkedHashMap<String, Int>()
        val borders = LinkedHashMap<String, Int>()
        val numFmts = LinkedHashMap<String, Int>()
        val xfs = LinkedHashMap<String, Int>()
        val fontXml = ArrayList<String>()
        val fillXml = ArrayList<String>()
        val borderXml = ArrayList<String>()
        val xfXml = ArrayList<String>()

        init {
            font(CellLook())
            fillXml.add("<fill><patternFill patternType=\"none\"/></fill>"); fills["none"] = 0
            fillXml.add("<fill><patternFill patternType=\"gray125\"/></fill>"); fills["gray125"] = 1
            border(CellLook())
            xfXml.add("<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>"); xfs[""] = 0
        }

        fun font(l: CellLook): Int {
            val key = "${l.bold}|${l.italic}|${l.underline}|${l.color}|${l.fontSizePt}|${l.fontName}"
            return fonts.getOrPut(key) {
                val sb = StringBuilder("<font>")
                if (l.bold) sb.append("<b/>")
                if (l.italic) sb.append("<i/>")
                if (l.underline) sb.append("<u/>")
                sb.append("<sz val=\"${l.fontSizePt?.let { NumberText.general(it.toDouble()) } ?: "10"}\"/>")
                sb.append(l.color?.let { "<color rgb=\"FF${String.format("%06X", it)}\"/>" } ?: "<color theme=\"1\"/>")
                sb.append("<name val=\"${Ooxml.text(l.fontName ?: "Arial")}\"/><family val=\"2\"/></font>")
                fontXml.add(sb.toString())
                fontXml.size - 1
            }
        }

        fun fill(rgb: Int?): Int {
            if (rgb == null) return 0
            return fills.getOrPut(rgb.toString()) {
                fillXml.add("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF${String.format("%06X", rgb)}\"/><bgColor indexed=\"64\"/></patternFill></fill>")
                fillXml.size - 1
            }
        }

        fun border(l: CellLook): Int {
            val key = "${l.borderLeft}|${l.borderRight}|${l.borderTop}|${l.borderBottom}"
            return borders.getOrPut(key) {
                fun side(n: String, on: Boolean) = if (on) "<$n style=\"thin\"><color auto=\"1\"/></$n>" else "<$n/>"
                borderXml.add("<border>${side("left", l.borderLeft)}${side("right", l.borderRight)}${side("top", l.borderTop)}${side("bottom", l.borderBottom)}<diagonal/></border>")
                borderXml.size - 1
            }
        }

        fun numFmt(code: String?): Int {
            if (code == null) return 0
            ExcelCommon.builtinFormats.entries.firstOrNull { it.value == code }?.let { return it.key }
            return numFmts.getOrPut(code) { 164 + numFmts.size }
        }

        fun index(d: CellData): Int {
            val l = d.look
            val code = ExcelCommon.codeFor(d)
            if (l == CellLook() && code == null) return 0
            val key = "$l|$code"
            return xfs.getOrPut(key) {
                val sb = StringBuilder("<xf numFmtId=\"${numFmt(code)}\" fontId=\"${font(l)}\" fillId=\"${fill(l.background)}\" borderId=\"${border(l)}\" xfId=\"0\"")
                sb.append(" applyNumberFormat=\"1\" applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\"")
                val h = when (l.align) { Align.CENTER -> "center"; Align.END -> "right"; Align.START -> "left"; null -> null }
                if (h != null || l.wrap) {
                    sb.append(" applyAlignment=\"1\"><alignment")
                    h?.let { sb.append(" horizontal=\"$it\"") }
                    if (l.wrap) sb.append(" wrapText=\"1\"")
                    sb.append("/></xf>")
                } else sb.append("/>")
                xfXml.add(sb.toString())
                xfXml.size - 1
            }
        }

        fun xml(): String = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            if (numFmts.isNotEmpty()) {
                append("<numFmts count=\"${numFmts.size}\">")
                for ((code, id) in numFmts) append("<numFmt numFmtId=\"$id\" formatCode=\"${Ooxml.text(code)}\"/>")
                append("</numFmts>")
            }
            append("<fonts count=\"${fontXml.size}\">").append(fontXml.joinToString("")).append("</fonts>")
            append("<fills count=\"${fillXml.size}\">").append(fillXml.joinToString("")).append("</fills>")
            append("<borders count=\"${borderXml.size}\">").append(borderXml.joinToString("")).append("</borders>")
            append("<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>")
            append("<cellXfs count=\"${xfXml.size}\">").append(xfXml.joinToString("")).append("</cellXfs>")
            append("<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>")
        }
    }
}
