package org.odseditor.core.formula

import org.odseditor.core.CellRef

/**
 * Formulas as the user types them ("=SUM(A1:B3)", "=Sheet2!A1*2", "='My sheet'!B2")
 * and as OpenDocument stores them ("of:=SUM([.A1:.B3])", "of:=[$Sheet2.A1]*2").
 */
class FormulaException(message: String) : Exception(message)

/** One cell reference end. Rows and columns are 0-based. */
data class CellPos(val row: Int, val col: Int, val absRow: Boolean, val absCol: Boolean)

/** A cell (b == null) or a range. A whole-column range has row = 0 and b.row = MAX_ROW. */
data class RefData(val sheet: String?, val a: CellPos, val b: CellPos?, val wholeColumns: Boolean = false) {
    companion object { const val MAX_ROW = 1_048_575 }
}

sealed class Token {
    data class Num(val v: Double, val text: String) : Token()
    data class Str(val s: String) : Token()
    data class Err(val code: String) : Token()
    data class Ref(val ref: RefData) : Token()
    data class Func(val name: String) : Token()   // the "(" is part of it
    data class Name(val name: String) : Token()
    data class Op(val op: String) : Token()
    object LParen : Token()
    object RParen : Token()
    object Sep : Token()
}

object Syntax {

    private val errorLiterals = listOf("#DIV/0!", "#VALUE!", "#REF!", "#NAME?", "#N/A", "#NUM!", "#NULL!")

    /** Function names that OpenDocument stores with a vendor prefix. */
    private val msFunctions = setOf("CONCAT", "TEXTJOIN", "IFS", "SWITCH", "MAXIFS", "MINIFS", "XLOOKUP", "IFNA", "XOR", "DAYS")
    private val vendorPrefixes = listOf("COM.MICROSOFT.", "ORG.OPENOFFICE.", "ORG.LIBREOFFICE.", "_XLFN.")

    fun plainFunctionName(name: String): String {
        val u = name.uppercase()
        for (p in vendorPrefixes) if (u.startsWith(p)) return u.removePrefix(p)
        return u
    }

    // ------------------------------------------------------------------ tokenizer

    fun tokenize(formula: String): List<Token> {
        val s = formula.trim().removePrefix("=")
        val out = ArrayList<Token>()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            when {
                ch.isWhitespace() -> i++
                ch == '"' -> {
                    val sb = StringBuilder()
                    i++
                    while (true) {
                        if (i >= s.length) throw FormulaException("A text in quotes is not closed")
                        if (s[i] == '"') {
                            if (i + 1 < s.length && s[i + 1] == '"') { sb.append('"'); i += 2; continue }
                            i++; break
                        }
                        sb.append(s[i]); i++
                    }
                    out.add(Token.Str(sb.toString()))
                }
                ch.isDigit() || (ch == '.' && i + 1 < s.length && s[i + 1].isDigit()) -> {
                    val m = Regex("^(\\d*\\.?\\d+(?:[eE][+-]?\\d+)?|\\d+\\.)").find(s.substring(i))!!
                    // "1:3" whole rows are not supported; a number is a number
                    out.add(Token.Num(m.value.toDouble(), m.value))
                    i += m.value.length
                }
                ch == '#' -> {
                    val lit = errorLiterals.firstOrNull { s.startsWith(it, i, ignoreCase = true) }
                        ?: throw FormulaException("Unknown error value at ${s.substring(i).take(8)}")
                    out.add(Token.Err(lit)); i += lit.length
                }
                ch == '(' -> { out.add(Token.LParen); i++ }
                ch == ')' -> { out.add(Token.RParen); i++ }
                ch == ',' || ch == ';' -> { out.add(Token.Sep); i++ }
                ch == '<' || ch == '>' -> {
                    val two = if (i + 1 < s.length) s.substring(i, i + 2) else ""
                    if (two == "<=" || two == ">=" || two == "<>") { out.add(Token.Op(two)); i += 2 }
                    else { out.add(Token.Op(ch.toString())); i++ }
                }
                ch in "+-*/^&=%" -> { out.add(Token.Op(ch.toString())); i++ }
                ch == '\'' || ch == '$' || ch.isLetter() || ch == '_' -> i = word(s, i, out)
                else -> throw FormulaException("Unexpected character '$ch'")
            }
        }
        return out
    }

    private val cellRx = Regex("^(\\$?)([A-Za-z]{1,3})(\\$?)([0-9]{1,7})")
    private val colRx = Regex("^(\\$?)([A-Za-z]{1,3})")

    /** A name, function, sheet-qualified or plain reference starting at [start]. */
    private fun word(s: String, start: Int, out: MutableList<Token>): Int {
        var i = start
        var sheet: String? = null
        // sheet prefix: 'quoted name'! or Name!
        if (s[i] == '\'') {
            val sb = StringBuilder()
            i++
            while (true) {
                if (i >= s.length) throw FormulaException("A sheet name in quotes is not closed")
                if (s[i] == '\'') {
                    if (i + 1 < s.length && s[i + 1] == '\'') { sb.append('\''); i += 2; continue }
                    i++; break
                }
                sb.append(s[i]); i++
            }
            if (i >= s.length || s[i] != '!') throw FormulaException("Expected ! after the sheet name '$sb'")
            sheet = sb.toString(); i++
        } else if (s[i] != '$' && cellRx.find(s.substring(i))?.let { m ->
                val next = s.getOrNull(i + m.value.length)
                next == null || !(next.isLetterOrDigit() || next == '_' || next == '.' || next == '(' || next == '!')
            } != true
        ) {
            val m = Regex("^[A-Za-z_][A-Za-z0-9_.]*").find(s.substring(i))!!
            val w = m.value
            val after = i + w.length
            var j = after
            while (j < s.length && s[j] == ' ') j++
            if (j < s.length && s[j] == '(') {
                out.add(Token.Func(w.uppercase())); return j + 1
            }
            if (after < s.length && s[after] == '!') {
                sheet = w; i = after + 1
            } else if (cellRx.matchEntire(w) == null && !(after < s.length && s[after] == ':' && colRx.matchEntire(w) != null)) {
                out.add(Token.Name(w)); return after
            }
        }
        // reference: A1, $A$1, A1:B2, A:B
        val rest = s.substring(i)
        val c1 = cellRx.find(rest)
        if (c1 != null && !(c1.range.last + 1 < rest.length && (rest[c1.range.last + 1].isLetterOrDigit() || rest[c1.range.last + 1] == '_'))) {
            val a = pos(c1)
            var len = c1.value.length
            var b: CellPos? = null
            if (len < rest.length && rest[len] == ':') {
                val c2 = cellRx.find(rest.substring(len + 1))
                if (c2 != null) { b = pos(c2); len += 1 + c2.value.length }
            }
            out.add(Token.Ref(RefData(sheet, a, b)))
            return i + len
        }
        val col1 = colRx.find(rest)
        if (col1 != null && col1.value.length < rest.length && rest[col1.value.length] == ':') {
            val col2 = colRx.find(rest.substring(col1.value.length + 1))
            if (col2 != null) {
                val a = CellPos(0, CellRef.colIndex(col1.groupValues[2]), true, col1.groupValues[1] == "$")
                val b = CellPos(RefData.MAX_ROW, CellRef.colIndex(col2.groupValues[2]), true, col2.groupValues[1] == "$")
                out.add(Token.Ref(RefData(sheet, a, b, wholeColumns = true)))
                return i + col1.value.length + 1 + col2.value.length
            }
        }
        throw FormulaException("Not a cell reference: ${rest.take(12)}")
    }

    private fun pos(m: MatchResult) = CellPos(
        row = m.groupValues[4].toInt() - 1,
        col = CellRef.colIndex(m.groupValues[2]),
        absRow = m.groupValues[3] == "$",
        absCol = m.groupValues[1] == "$",
    )

    // ------------------------------------------------------------------ text back out

    fun quoteSheet(name: String): String =
        if (Regex("^[A-Za-z_][A-Za-z0-9_]*$").matches(name) && CellRef.parse(name) == null) name
        else "'" + name.replace("'", "''") + "'"

    fun posText(p: CellPos) = (if (p.absCol) "$" else "") + CellRef.colName(p.col) + (if (p.absRow) "$" else "") + (p.row + 1)

    private fun colText(p: CellPos) = (if (p.absCol) "$" else "") + CellRef.colName(p.col)

    fun refText(r: RefData): String {
        val sh = r.sheet?.let { quoteSheet(it) + "!" } ?: ""
        return when {
            r.wholeColumns -> sh + colText(r.a) + ":" + colText(r.b!!)
            r.b == null -> sh + posText(r.a)
            else -> sh + posText(r.a) + ":" + posText(r.b)
        }
    }

    /** User form of the tokens, starting with "=". */
    fun userText(tokens: List<Token>): String {
        val sb = StringBuilder("=")
        for (t in tokens) sb.append(
            when (t) {
                is Token.Num -> t.text
                is Token.Str -> "\"" + t.s.replace("\"", "\"\"") + "\""
                is Token.Err -> t.code
                is Token.Ref -> refText(t.ref)
                is Token.Func -> t.name + "("
                is Token.Name -> t.name
                is Token.Op -> t.op
                Token.LParen -> "("
                Token.RParen -> ")"
                Token.Sep -> ","
            }
        )
        return sb.toString()
    }

    // ------------------------------------------------------------------ OpenDocument form

    /** "=SUM(A1:A3)" -> "of:=SUM([.A1:.A3])". Throws [FormulaException] when not understood. */
    fun userToOdf(user: String): String {
        val tokens = tokenize(user)
        Parser(tokens).parseAll() // refuse what we could not evaluate or write back
        val sb = StringBuilder("of:=")
        for (t in tokens) sb.append(
            when (t) {
                is Token.Num -> t.text
                is Token.Str -> "\"" + t.s.replace("\"", "\"\"") + "\""
                is Token.Err -> t.code
                is Token.Ref -> odfRef(t.ref)
                is Token.Func -> (if (t.name in msFunctions) "COM.MICROSOFT." else "") + t.name + "("
                is Token.Name -> t.name
                is Token.Op -> t.op
                Token.LParen -> "("
                Token.RParen -> ")"
                Token.Sep -> ";"
            }
        )
        return sb.toString()
    }

    private fun odfSheet(name: String): String {
        val plain = Regex("^[A-Za-z_][A-Za-z0-9_]*$").matches(name)
        return "$" + if (plain) name else "'" + name.replace("'", "''") + "'"
    }

    private fun odfRef(r: RefData): String {
        val sh = r.sheet?.let { odfSheet(it) } ?: ""
        return when {
            r.wholeColumns -> "[$sh.${colText(r.a)}:.${colText(r.b!!)}]"
            r.b == null -> "[$sh.${posText(r.a)}]"
            else -> "[$sh.${posText(r.a)}:.${posText(r.b)}]"
        }
    }

    /**
     * "of:=SUM([.A1:.A3];[$Sheet2.B1])" -> "=SUM(A1:A3,Sheet2!B1)". Old "oooc:" formulas use
     * the same reference form. "msoxl:" formulas are already in the user form.
     */
    fun odfToUser(odf: String): String {
        var f = odf
        val colon = f.indexOf(':')
        val eq = f.indexOf('=')
        val ns = if (colon in 0 until (if (eq < 0) Int.MAX_VALUE else eq)) f.substring(0, colon) else ""
        if (ns.isNotEmpty()) f = f.substring(colon + 1)
        if (ns == "msoxl") return if (f.startsWith("=")) f else "=$f"
        f = f.removePrefix("=")
        val sb = StringBuilder("=")
        var i = 0
        while (i < f.length) {
            val ch = f[i]
            when (ch) {
                '"' -> {
                    val start = i
                    i++
                    while (i < f.length) {
                        if (f[i] == '"') {
                            if (i + 1 < f.length && f[i + 1] == '"') { i += 2; continue }
                            break
                        }
                        i++
                    }
                    sb.append(f, start, minOf(i + 1, f.length)); i++
                }
                '[' -> {
                    val end = closingBracket(f, i)
                    sb.append(odfRefToUser(f.substring(i + 1, end)))
                    i = end + 1
                }
                ';' -> { sb.append(','); i++ }
                else -> {
                    // strip vendor prefixes from function names
                    val m = Regex("^(?:COM\\.MICROSOFT\\.|ORG\\.OPENOFFICE\\.|ORG\\.LIBREOFFICE\\.|_xlfn\\.)", RegexOption.IGNORE_CASE)
                        .find(f.substring(i))
                    if (m != null && (i == 0 || !f[i - 1].isLetterOrDigit())) { i += m.value.length }
                    else { sb.append(ch); i++ }
                }
            }
        }
        return sb.toString()
    }

    private fun closingBracket(f: String, open: Int): Int {
        var i = open + 1
        var inQuote = false
        while (i < f.length) {
            val c = f[i]
            if (c == '\'') inQuote = !inQuote
            else if (c == ']' && !inQuote) return i
            i++
        }
        throw FormulaException("Unclosed [ in stored formula")
    }

    private fun odfRefToUser(inner: String): String {
        if (inner.contains("#REF!")) return "#REF!"
        val parts = splitOutsideQuotes(inner, ':')
        var firstSheet: String? = null
        return parts.mapIndexed { idx, p ->
            val dot = lastDotOutsideQuotes(p)
            val sheetRaw = if (dot >= 0) p.substring(0, dot) else ""
            val cell = if (dot >= 0) p.substring(dot + 1) else p
            var sheet = sheetRaw.removePrefix("$")
            if (sheet.startsWith("'") && sheet.endsWith("'") && sheet.length >= 2) sheet = sheet.substring(1, sheet.length - 1).replace("''", "'")
            if (idx == 0) firstSheet = sheet
            val showSheet = sheet.isNotEmpty() && !(idx > 0 && sheet == firstSheet)
            (if (showSheet) quoteSheet(sheet) + "!" else "") + cell
        }.joinToString(":")
    }

    private fun splitOutsideQuotes(s: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        var inQ = false
        var start = 0
        for (i in s.indices) {
            if (s[i] == '\'') inQ = !inQ
            else if (s[i] == sep && !inQ) { out.add(s.substring(start, i)); start = i + 1 }
        }
        out.add(s.substring(start))
        return out
    }

    private fun lastDotOutsideQuotes(s: String): Int {
        var inQ = false
        var last = -1
        for (i in s.indices) {
            if (s[i] == '\'') inQ = !inQ
            else if (s[i] == '.' && !inQ) last = i
        }
        return last
    }

    /**
     * References after inserting [count] rows (or columns) at [at] on one sheet: everything at
     * or past [at] moves on, absolute or not; a range that spans [at] grows.
     * [onSheet] says whether a reference (its sheet name, or null for the formula's own
     * sheet) points at the sheet that changed. Null when nothing changed.
     */
    fun shiftForInsert(user: String, onSheet: (String?) -> Boolean, at: Int, count: Int, rows: Boolean): String? {
        var changed = false
        val tokens = tokenize(user).map { t ->
            if (t !is Token.Ref || !onSheet(t.ref.sheet) || (rows && t.ref.wholeColumns)) return@map t
            fun mv(p: CellPos): CellPos =
                if (rows && p.row >= at) { changed = true; p.copy(row = p.row + count) }
                else if (!rows && p.col >= at) { changed = true; p.copy(col = p.col + count) }
                else p
            Token.Ref(t.ref.copy(a = mv(t.ref.a), b = t.ref.b?.let { mv(it) }))
        }
        return if (changed) userText(tokens) else null
    }

    /**
     * References after deleting [count] rows (or columns) at [at]: a cell that was deleted
     * becomes #REF!, a range loses the deleted part (or becomes #REF! when all of it went),
     * anything past the deleted part moves back. Null when nothing changed.
     */
    fun shiftForDelete(user: String, onSheet: (String?) -> Boolean, at: Int, count: Int, rows: Boolean): String? {
        var changed = false
        val end = at + count
        val tokens = tokenize(user).map { t ->
            if (t !is Token.Ref || !onSheet(t.ref.sheet) || (rows && t.ref.wholeColumns)) return@map t
            fun get(p: CellPos) = if (rows) p.row else p.col
            fun set(p: CellPos, v: Int) = if (rows) p.copy(row = v) else p.copy(col = v)
            val a = t.ref.a
            val b = t.ref.b
            if (b == null) {
                val v = get(a)
                return@map when {
                    v < at -> t
                    v < end -> { changed = true; Token.Err("#REF!") }
                    else -> { changed = true; Token.Ref(t.ref.copy(a = set(a, v - count))) }
                }
            }
            val (lo, hi) = if (get(a) <= get(b)) a to b else b to a
            val l = get(lo); val h = get(hi)
            if (l >= at && h < end) { changed = true; return@map Token.Err("#REF!") }
            val nl = if (l < at) l else if (l < end) at else l - count
            val nh = if (h < at) h else if (h < end) at - 1 else h - count
            if (nl == l && nh == h) return@map t
            changed = true
            Token.Ref(t.ref.copy(a = set(lo, nl), b = set(hi, nh)))
        }
        return if (changed) userText(tokens) else null
    }

    /**
     * References to sheet [old] after it got the name [new] (or after it was deleted, [new] null:
     * they become #REF!). Null when the formula does not point at that sheet.
     */
    fun renameSheet(user: String, old: String, new: String?): String? {
        var changed = false
        val tokens = tokenize(user).map { t ->
            if (t !is Token.Ref || t.ref.sheet == null || !t.ref.sheet.equals(old, ignoreCase = true)) return@map t
            changed = true
            if (new == null) Token.Err("#REF!") else Token.Ref(t.ref.copy(sheet = new))
        }
        return if (changed) userText(tokens) else null
    }

    /**
     * Moves relative references by (dRows, dCols), for pasting a copied formula elsewhere.
     * A reference pushed off the sheet becomes #REF!.
     */
    fun shift(user: String, dRows: Int, dCols: Int): String {
        val tokens = tokenize(user).map { t ->
            if (t !is Token.Ref) return@map t
            fun mv(p: CellPos, whole: Boolean): CellPos? {
                val r = if (p.absRow || whole) p.row else p.row + dRows
                val c = if (p.absCol) p.col else p.col + dCols
                return if (r < 0 || c < 0) null else p.copy(row = r, col = c)
            }
            val a = mv(t.ref.a, t.ref.wholeColumns)
            val b = t.ref.b?.let { mv(it, t.ref.wholeColumns) }
            if (a == null || (t.ref.b != null && b == null)) Token.Err("#REF!") else Token.Ref(t.ref.copy(a = a, b = b))
        }
        return userText(tokens)
    }
}
