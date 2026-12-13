package org.odseditor.core.convert

import org.odseditor.core.CellRef
import org.odseditor.core.formula.CellPos
import org.odseditor.core.formula.Node
import org.odseditor.core.formula.Parser
import org.odseditor.core.formula.RefData
import org.odseditor.core.formula.Syntax

/**
 * Formulas inside .xls files: a list of tokens in reverse Polish order ("ptgs").
 * [decode] turns them into the user's form ("=SUM(A1:B2)"), [encode] the other way.
 * Anything not understood gives null: the cell then keeps only its value.
 */
internal object XlsFormula {
    /** Excel's function numbers. Args: fixed count, or -1 when the count is stored in the formula. */
    private val table: List<Triple<Int, String, Int>> = listOf(
        Triple(0, "COUNT", -1), Triple(1, "IF", -1), Triple(2, "ISNA", 1), Triple(3, "ISERROR", 1), Triple(4, "SUM", -1),
        Triple(5, "AVERAGE", -1), Triple(6, "MIN", -1), Triple(7, "MAX", -1), Triple(8, "ROW", -1), Triple(9, "COLUMN", -1),
        Triple(10, "NA", 0), Triple(11, "NPV", -1), Triple(12, "STDEV", -1), Triple(13, "DOLLAR", -1), Triple(14, "FIXED", -1),
        Triple(15, "SIN", 1), Triple(16, "COS", 1), Triple(17, "TAN", 1), Triple(18, "ATAN", 1), Triple(19, "PI", 0),
        Triple(20, "SQRT", 1), Triple(21, "EXP", 1), Triple(22, "LN", 1), Triple(23, "LOG10", 1), Triple(24, "ABS", 1),
        Triple(25, "INT", 1), Triple(26, "SIGN", 1), Triple(27, "ROUND", 2), Triple(28, "LOOKUP", -1), Triple(29, "INDEX", -1),
        Triple(30, "REPT", 2), Triple(31, "MID", 3), Triple(32, "LEN", 1), Triple(33, "VALUE", 1), Triple(34, "TRUE", 0),
        Triple(35, "FALSE", 0), Triple(36, "AND", -1), Triple(37, "OR", -1), Triple(38, "NOT", 1), Triple(39, "MOD", 2),
        Triple(40, "DCOUNT", 3), Triple(41, "DSUM", 3), Triple(42, "DAVERAGE", 3), Triple(43, "DMIN", 3), Triple(44, "DMAX", 3),
        Triple(45, "DSTDEV", 3), Triple(46, "VAR", -1), Triple(47, "DVAR", 3), Triple(48, "TEXT", 2), Triple(49, "LINEST", -1),
        Triple(50, "TREND", -1), Triple(51, "LOGEST", -1), Triple(52, "GROWTH", -1), Triple(56, "PV", -1), Triple(57, "FV", -1),
        Triple(58, "NPER", -1), Triple(59, "PMT", -1), Triple(60, "RATE", -1), Triple(61, "MIRR", 3), Triple(62, "IRR", -1),
        Triple(63, "RAND", 0), Triple(64, "MATCH", -1), Triple(65, "DATE", 3), Triple(66, "TIME", 3), Triple(67, "DAY", 1),
        Triple(68, "MONTH", 1), Triple(69, "YEAR", 1), Triple(70, "WEEKDAY", -1), Triple(71, "HOUR", 1), Triple(72, "MINUTE", 1),
        Triple(73, "SECOND", 1), Triple(74, "NOW", 0), Triple(75, "AREAS", 1), Triple(76, "ROWS", 1), Triple(77, "COLUMNS", 1),
        Triple(78, "OFFSET", -1), Triple(82, "SEARCH", -1), Triple(83, "TRANSPOSE", 1), Triple(86, "TYPE", 1),
        Triple(97, "ATAN2", 2), Triple(98, "ASIN", 1), Triple(99, "ACOS", 1), Triple(100, "CHOOSE", -1), Triple(101, "HLOOKUP", -1),
        Triple(102, "VLOOKUP", -1), Triple(105, "ISREF", 1), Triple(109, "LOG", -1), Triple(111, "CHAR", 1), Triple(112, "LOWER", 1),
        Triple(113, "UPPER", 1), Triple(114, "PROPER", 1), Triple(115, "LEFT", -1), Triple(116, "RIGHT", -1), Triple(117, "EXACT", 2),
        Triple(118, "TRIM", 1), Triple(119, "REPLACE", 4), Triple(120, "SUBSTITUTE", -1), Triple(121, "CODE", 1), Triple(124, "FIND", -1),
        Triple(125, "CELL", -1), Triple(126, "ISERR", 1), Triple(127, "ISTEXT", 1), Triple(128, "ISNUMBER", 1), Triple(129, "ISBLANK", 1),
        Triple(130, "T", 1), Triple(131, "N", 1), Triple(140, "DATEVALUE", 1), Triple(141, "TIMEVALUE", 1), Triple(142, "SLN", 3),
        Triple(143, "SYD", 4), Triple(144, "DDB", -1), Triple(148, "INDIRECT", -1), Triple(162, "CLEAN", 1), Triple(163, "MDETERM", 1),
        Triple(164, "MINVERSE", 1), Triple(165, "MMULT", 2), Triple(167, "IPMT", -1), Triple(168, "PPMT", -1), Triple(169, "COUNTA", -1),
        Triple(183, "PRODUCT", -1), Triple(184, "FACT", 1), Triple(189, "DPRODUCT", 3), Triple(190, "ISNONTEXT", 1), Triple(193, "STDEVP", -1),
        Triple(194, "VARP", -1), Triple(195, "DSTDEVP", 3), Triple(196, "DVARP", 3), Triple(197, "TRUNC", -1), Triple(198, "ISLOGICAL", 1),
        Triple(199, "DCOUNTA", 3), Triple(212, "ROUNDUP", 2), Triple(213, "ROUNDDOWN", 2), Triple(216, "RANK", -1), Triple(219, "ADDRESS", -1),
        Triple(220, "DAYS360", -1), Triple(221, "TODAY", 0), Triple(222, "VDB", -1), Triple(227, "MEDIAN", -1), Triple(228, "SUMPRODUCT", -1),
        Triple(229, "SINH", 1), Triple(230, "COSH", 1), Triple(231, "TANH", 1), Triple(232, "ASINH", 1), Triple(233, "ACOSH", 1),
        Triple(234, "ATANH", 1), Triple(235, "DGET", 3), Triple(247, "DB", -1), Triple(252, "FREQUENCY", 2), Triple(261, "ERROR.TYPE", 1),
        Triple(269, "AVEDEV", -1), Triple(276, "COMBIN", 2), Triple(279, "EVEN", 1), Triple(285, "FLOOR", 2), Triple(288, "CEILING", 2),
        Triple(298, "ODD", 1), Triple(299, "PERMUT", 2), Triple(300, "POISSON", 3), Triple(303, "SUMXMY2", 2), Triple(304, "SUMX2MY2", 2),
        Triple(305, "SUMX2PY2", 2), Triple(307, "CORREL", 2), Triple(308, "COVAR", 2), Triple(309, "FORECAST", 3), Triple(311, "INTERCEPT", 2),
        Triple(312, "PEARSON", 2), Triple(313, "RSQ", 2), Triple(314, "STEYX", 2), Triple(315, "SLOPE", 2), Triple(318, "DEVSQ", -1),
        Triple(319, "GEOMEAN", -1), Triple(320, "HARMEAN", -1), Triple(321, "SUMSQ", -1), Triple(322, "KURT", -1), Triple(323, "SKEW", -1),
        Triple(325, "LARGE", 2), Triple(326, "SMALL", 2), Triple(327, "QUARTILE", 2), Triple(328, "PERCENTILE", 2), Triple(330, "MODE", -1),
        Triple(331, "TRIMMEAN", 2), Triple(336, "CONCATENATE", -1), Triple(337, "POWER", 2), Triple(342, "RADIANS", 1), Triple(343, "DEGREES", 1),
        Triple(344, "SUBTOTAL", -1), Triple(345, "SUMIF", -1), Triple(346, "COUNTIF", 2), Triple(347, "COUNTBLANK", 1), Triple(351, "DATEDIF", 3),
        Triple(354, "ROMAN", -1), Triple(359, "HYPERLINK", -1), Triple(361, "AVERAGEA", -1), Triple(362, "MAXA", -1), Triple(363, "MINA", -1),
        Triple(364, "STDEVPA", -1), Triple(365, "VARPA", -1), Triple(366, "STDEVA", -1), Triple(367, "VARA", -1),
    )
    private val byIndex = table.associateBy { it.first }
    private val byName = table.associateBy { it.second }

    private val binOps = mapOf(3 to "+", 4 to "-", 5 to "*", 6 to "/", 7 to "^", 8 to "&", 9 to "<", 10 to "<=", 11 to "=", 12 to ">=", 13 to ">", 14 to "<>")
    private val errCodes = mapOf(0x00 to "#NULL!", 0x07 to "#DIV/0!", 0x0F to "#VALUE!", 0x17 to "#REF!", 0x1D to "#NAME?", 0x24 to "#NUM!", 0x2A to "#N/A")
    val errByCode get() = errCodes
    val codeOfErr: Map<String, Int> = errCodes.entries.associate { it.value to it.key }

    // ------------------------------------------------------------------ reading

    /**
     * [sheetOf] gives the sheet name for an EXTERNSHEET index (null = not this workbook);
     * [nameOf] the text of a NAME record (1-based). Names are only understood as the function
     * name of a newer function (IFERROR, ...), which BIFF8 writers store as "_xlfn.IFERROR".
     */
    fun decode(rgce: ByteArray, sheetOf: (Int) -> String?, nameOf: (Int) -> String? = { null }): String? = runCatching {
        val r = LE(rgce)
        val stack = ArrayList<String>()
        var i = 0
        fun pop(): String = stack.removeAt(stack.size - 1)
        val funcNames = HashSet<Int>() // stack positions holding a function name from a NAME token
        fun col(v: Int) = (if (v and 0x4000 == 0) "$" else "") + CellRef.colName(v and 0xFF)
        fun row(v: Int, colWord: Int) = (if (colWord and 0x8000 == 0) "$" else "") + (v + 1)
        fun sheet(ixti: Int): String { val n = sheetOf(ixti) ?: throw IllegalStateException(); return Syntax.quoteSheet(n) + "!" }
        while (i < rgce.size) {
            val t = r.u8(i); i++
            val base = if (t >= 0x20) (t and 0x1F) or 0x20 else t
            when {
                t in binOps -> { val b = pop(); val a = pop(); stack.add(a + binOps[t] + b) }
                t == 0x12 -> stack.add("+" + pop())
                t == 0x13 -> stack.add("-" + pop())
                t == 0x14 -> stack.add(pop() + "%")
                t == 0x15 -> stack.add("(" + pop() + ")")
                t == 0x16 -> stack.add("")
                t == 0x11 -> { val b = pop(); val a = pop(); stack.add("$a:$b") }
                t == 0x10 -> { val b = pop(); val a = pop(); stack.add("$a,$b") }
                t == 0x17 -> {
                    val n = r.u8(i); val flags = r.u8(i + 1); i += 2
                    val s = if (flags and 1 == 1) String(rgce, i, n * 2, Charsets.UTF_16LE).also { i += n * 2 } else String(rgce, i, n, Charsets.ISO_8859_1).also { i += n }
                    stack.add("\"" + s.replace("\"", "\"\"") + "\"")
                }
                t == 0x19 -> {
                    val kind = r.u8(i); val data = r.u16(i + 1); i += 3
                    when {
                        kind and 0x04 != 0 -> i += (data + 1) * 2 // choose jump table
                        kind and 0x10 != 0 -> stack.add("SUM(" + pop() + ")")
                    }
                }
                t == 0x1C -> { stack.add(errCodes[r.u8(i)] ?: "#N/A"); i++ }
                t == 0x1D -> { stack.add(if (r.u8(i) != 0) "TRUE" else "FALSE"); i++ }
                t == 0x1E -> { stack.add(r.u16(i).toString()); i += 2 }
                t == 0x1F -> { stack.add(org.odseditor.core.NumberText.general(r.f64(i))); i += 8 }
                base == 0x24 -> { val rw = r.u16(i); val c = r.u16(i + 2); i += 4; stack.add(col(c) + row(rw, c)) }
                base == 0x25 -> {
                    val r1 = r.u16(i); val r2 = r.u16(i + 2); val c1 = r.u16(i + 4); val c2 = r.u16(i + 6); i += 8
                    stack.add(if (r1 == 0 && r2 == 0xFFFF) col(c1) + ":" + col(c2) else col(c1) + row(r1, c1) + ":" + col(c2) + row(r2, c2))
                }
                base == 0x3A -> { val x = r.u16(i); val rw = r.u16(i + 2); val c = r.u16(i + 4); i += 6; stack.add(sheet(x) + col(c) + row(rw, c)) }
                base == 0x3B -> {
                    val x = r.u16(i); val r1 = r.u16(i + 2); val r2 = r.u16(i + 4); val c1 = r.u16(i + 6); val c2 = r.u16(i + 8); i += 10
                    stack.add(sheet(x) + col(c1) + row(r1, c1) + ":" + col(c2) + row(r2, c2))
                }
                base == 0x2A -> { i += 4; stack.add("#REF!") }
                base == 0x2B -> { i += 8; stack.add("#REF!") }
                base == 0x3C -> { i += 6; stack.add("#REF!") }
                base == 0x3D -> { i += 10; stack.add("#REF!") }
                base == 0x21 -> {
                    val f = byIndex[r.u16(i)] ?: return null; i += 2
                    if (f.third < 0) return null
                    val args = (0 until f.third).map { pop() }.reversed()
                    stack.add(fn(f.second, args))
                }
                base == 0x23 -> {
                    val name = nameOf(r.u16(i))?.removePrefix("_xlfn.")?.uppercase() ?: return null; i += 4
                    if (!name.matches(Regex("[A-Z][A-Z0-9.]*"))) return null
                    funcNames.add(stack.size); stack.add(name)
                }
                base == 0x22 && (r.u16(i + 1) and 0x7FFF) == 0xFF -> { // user / newer function: first argument is its name
                    val n = r.u8(i); i += 3
                    if (n < 1) return null
                    val args = (0 until n - 1).map { pop() }.reversed()
                    if (!funcNames.remove(stack.size - 1)) return null
                    stack.add(fn(pop(), args))
                }
                base == 0x22 -> {
                    val n = r.u8(i); val idx = r.u16(i + 1) and 0x7FFF; i += 3
                    val f = byIndex[idx] ?: return null
                    val args = (0 until n).map { pop() }.reversed()
                    stack.add(fn(f.second, args))
                }
                else -> return null // names, shared formulas, arrays and the like
            }
        }
        if (stack.size != 1) null else "=" + stack[0]
    }.getOrNull()

    private fun fn(name: String, args: List<String>) = when (name) {
        "TRUE", "FALSE" -> if (args.isEmpty()) name else "$name(${args.joinToString(",")})"
        else -> "$name(${args.joinToString(",")})"
    }

    // ------------------------------------------------------------------ writing

    /** Tokens for a user-form formula, or null when it uses something .xls cannot hold. */
    fun encode(user: String, sheetIndex: (String) -> Int): ByteArray? = runCatching {
        val node = Parser(Syntax.tokenize(user)).parseAll()
        val out = LEOut(64)
        emit(node, out, sheetIndex)
        out.toByteArray()
    }.getOrNull()

    private fun pos(p: CellPos): Pair<Int, Int> {
        require(p.row in 0..65535 && p.col in 0..255)
        var c = p.col
        if (!p.absCol) c = c or 0x4000
        if (!p.absRow) c = c or 0x8000
        return p.row to c
    }

    private fun emit(n: Node, o: LEOut, sheetIndex: (String) -> Int) {
        when (n) {
            is Node.Num -> if (n.v == Math.rint(n.v) && n.v in 0.0..65535.0) o.u8(0x1E).u16(n.v.toInt()) else o.u8(0x1F).f64(n.v)
            is Node.Str -> { require(n.s.length <= 255); o.u8(0x17).u8(n.s.length).u8(1).utf16(n.s) }
            is Node.Err -> o.u8(0x1C).u8(codeOfErr[n.code] ?: 0x2A)
            is Node.Ref -> ref(n.ref, o, sheetIndex)
            is Node.Name -> throw IllegalArgumentException("named ranges")
            Node.Missing -> o.u8(0x16)
            is Node.Unary -> { emit(n.e, o, sheetIndex); o.u8(if (n.op == "-") 0x13 else 0x12) }
            is Node.Percent -> { emit(n.e, o, sheetIndex); o.u8(0x14) }
            is Node.Binary -> {
                emit(n.l, o, sheetIndex); emit(n.r, o, sheetIndex)
                o.u8(binOps.entries.first { it.value == n.op }.key)
            }
            is Node.Call -> {
                if ((n.name == "TRUE" || n.name == "FALSE") && n.args.isEmpty()) { o.u8(0x1D).u8(if (n.name == "TRUE") 1 else 0); return }
                val f = byName[n.name] ?: throw IllegalArgumentException(n.name)
                for (a in n.args) emit(a, o, sheetIndex)
                if (f.third >= 0 && f.third == n.args.size) o.u8(0x41).u16(f.first)
                else o.u8(0x42).u8(n.args.size).u16(f.first)
            }
        }
    }

    private fun ref(r: RefData, o: LEOut, sheetIndex: (String) -> Int) {
        val x = r.sheet?.let { sheetIndex(it).also { i -> require(i >= 0) } }
        if (r.wholeColumns) {
            val (_, c1) = pos(r.a.copy(row = 0)); val (_, c2) = pos(r.b!!.copy(row = 0))
            if (x == null) o.u8(0x25).u16(0).u16(0xFFFF).u16(c1 and 0x40FF).u16(c2 and 0x40FF)
            else o.u8(0x3B).u16(x).u16(0).u16(0xFFFF).u16(c1 and 0x40FF).u16(c2 and 0x40FF)
            return
        }
        val (r1, c1) = pos(r.a)
        if (r.b == null) {
            if (x == null) o.u8(0x24).u16(r1).u16(c1) else o.u8(0x3A).u16(x).u16(r1).u16(c1)
        } else {
            val (r2, c2) = pos(r.b)
            if (x == null) o.u8(0x25).u16(r1).u16(r2).u16(c1).u16(c2) else o.u8(0x3B).u16(x).u16(r1).u16(r2).u16(c1).u16(c2)
        }
    }
}
