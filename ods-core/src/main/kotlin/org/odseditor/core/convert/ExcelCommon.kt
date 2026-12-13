package org.odseditor.core.convert

import org.odseditor.core.NumKind
import org.odseditor.core.Value
import org.odseditor.core.formula.Syntax

/** What xlsx and xls have in common: number format codes, colours, sizes, formula text. */
internal object ExcelCommon {
    /** Excel's built-in number formats that the files refer to by number only. */
    val builtinFormats = mapOf(
        0 to "General", 1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%", 11 to "0.00E+00",
        12 to "# ?/?", 13 to "# ??/??", 14 to "m/d/yyyy", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy", 18 to "h:mm AM/PM",
        19 to "h:mm:ss AM/PM", 20 to "h:mm", 21 to "h:mm:ss", 22 to "m/d/yyyy h:mm", 37 to "#,##0 ;(#,##0)",
        38 to "#,##0 ;[Red](#,##0)", 39 to "#,##0.00;(#,##0.00)", 40 to "#,##0.00;[Red](#,##0.00)", 45 to "mm:ss",
        46 to "[h]:mm:ss", 47 to "mmss.0", 48 to "##0.0E+0", 49 to "@",
    )

    class NumFormat(val kind: NumKind, val decimals: Int?, val grouping: Boolean)

    /** What a number format code means for the editor: date, time, percent, fixed decimals or general. */
    fun understand(code: String?): NumFormat {
        if (code == null || code.equals("General", true) || code == "@") return NumFormat(NumKind.FLOAT, null, false)
        // the part for positive numbers, without quoted text, [colours] and escaped characters
        val first = code.split(';').first()
        val plain = first.replace(Regex("\"[^\"]*\""), "").replace(Regex("\\\\."), "").replace(Regex("\\[[^\\]]*]"), "")
            .replace(Regex("_."), "").replace(Regex("\\*."), "")
        val lower = plain.lowercase()
        val hasDate = lower.any { it == 'y' || it == 'd' } || (lower.contains('m') && !lower.contains("h") && !lower.contains('s') && !lower.contains('0') && !lower.contains('#'))
        val hasTime = lower.contains('h') || lower.contains('s') || Regex("\\[h+]").containsMatchIn(first.lowercase())
        if (hasDate) return NumFormat(NumKind.DATE, null, false)
        if (hasTime) return NumFormat(NumKind.TIME, null, false)
        val pct = plain.contains('%')
        val dot = plain.indexOf('.')
        val decimals = if (dot < 0) 0 else plain.substring(dot + 1).takeWhile { it == '0' || it == '#' || it == '?' }.length
        val grouping = plain.contains(',') && plain.substringBefore('.').let { it.contains("#,#") || it.contains("0,0") || it.contains(",0") }
        if (!plain.any { it == '0' || it == '#' }) return NumFormat(if (pct) NumKind.PERCENT else NumKind.FLOAT, null, false)
        if (plain.contains('E') || plain.contains('e') || plain.contains('/')) return NumFormat(NumKind.FLOAT, null, false)
        return NumFormat(if (pct) NumKind.PERCENT else NumKind.FLOAT, decimals, grouping)
    }

    /** A number format code for a cell, or null for General. */
    fun codeFor(d: CellData): String? {
        val v = d.value as? Value.Num ?: return null
        return when (v.kind) {
            NumKind.DATE -> if (v.v != Math.floor(v.v)) "yyyy-mm-dd hh:mm:ss" else "yyyy-mm-dd"
            NumKind.TIME -> "hh:mm:ss"
            NumKind.PERCENT -> d.decimals?.let { if (it == 0) "0%" else "0." + "0".repeat(it) + "%" } ?: "0%"
            NumKind.CURRENCY -> numberCode(d.decimals ?: 2, true)
            NumKind.FLOAT -> d.decimals?.let { numberCode(it, d.grouping) }
        }
    }

    private fun numberCode(decimals: Int, grouping: Boolean) = (if (grouping) "#,##0" else "0") + if (decimals > 0) "." + "0".repeat(decimals) else ""

    /** Excel's 64 colour palette (xls refers to colours by these numbers; old xlsx files too). */
    val palette = intArrayOf(
        0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
        0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
        0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080, 0xC0C0C0, 0x808080,
        0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF,
        0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF, 0x800080, 0x800000, 0x008080, 0x0000FF,
        0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99,
        0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696,
        0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333,
    )

    fun indexedColor(i: Int): Int? = palette.getOrNull(i)

    /** The nearest palette entry (8..63) for a colour. */
    fun nearestIndex(rgb: Int): Int {
        var best = 8
        var bestD = Long.MAX_VALUE
        for (i in 8 until 64) {
            val p = palette[i]
            val dr = ((p shr 16) and 0xFF) - ((rgb shr 16) and 0xFF)
            val dg = ((p shr 8) and 0xFF) - ((rgb shr 8) and 0xFF)
            val db = (p and 0xFF) - (rgb and 0xFF)
            val d = dr.toLong() * dr + dg.toLong() * dg + db.toLong() * db
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    /** Column width: Excel counts characters of the default font (about 0.19 cm each at 11 pt Calibri / 10 pt Arial). */
    const val CM_PER_CHAR = 0.1905
    fun cmToPt(cm: Double) = cm / 2.54 * 72
    fun ptToCm(pt: Double) = pt / 72 * 2.54

    private val newFunctions = setOf(
        "CONCAT", "TEXTJOIN", "IFS", "SWITCH", "MAXIFS", "MINIFS", "XLOOKUP", "IFNA", "XOR", "DAYS", "STDEV.S", "STDEV.P",
        "VAR.S", "VAR.P", "CEILING.MATH", "FLOOR.MATH", "ISOWEEKNUM", "SEQUENCE", "FILTER", "SORT", "UNIQUE", "XMATCH",
    )

    /** "=SUM(A1:B2)" -> "SUM(A1:B2)" with the "_xlfn." prefix Excel wants on newer functions. */
    fun formulaToFile(user: String): String {
        val f = user.removePrefix("=")
        if (newFunctions.none { f.contains(it, ignoreCase = true) }) return f
        return runCatching {
            val sb = StringBuilder()
            for (t in Syntax.tokenize("=$f")) {
                if (t is org.odseditor.core.formula.Token.Func && t.name.uppercase() in newFunctions) sb.append("_xlfn.").append(t.name).append("(")
                else sb.append(Syntax.userText(listOf(t)).removePrefix("="))
            }
            sb.toString()
        }.getOrDefault(f)
    }

    /** "_xlfn.CONCAT(A1,B1)" -> "=CONCAT(A1,B1)". */
    fun formulaFromFile(f: String): String = "=" + f.replace(Regex("_xl(fn|ws)\\.", RegexOption.IGNORE_CASE), "")

    fun errorValue(code: String): Value = Value.Err(code)
}
