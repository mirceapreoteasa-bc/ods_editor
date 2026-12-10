package org.odseditor.core.formula

import org.odseditor.core.Dates
import org.odseditor.core.Errors
import org.odseditor.core.NumKind
import org.odseditor.core.NumberText
import org.odseditor.core.Value
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sqrt

/** What the evaluator needs from the workbook. */
interface CellSource {
    /** -1 when there is no such sheet. */
    fun sheetIndex(name: String): Int
    /** The cell's value, recalculating it first when it is a formula and recalculation is on. */
    fun value(sheet: Int, row: Int, col: Int): Value
    /** Rows / columns that hold anything; ranges are cut to this so A:A stays cheap. */
    fun usedRows(sheet: Int): Int
    fun usedCols(sheet: Int): Int
    fun now(): LocalDateTime = LocalDateTime.now()
}

/** The formula uses something this editor cannot compute (a named range, an unknown function). */
class UnsupportedFormula(message: String) : Exception(message)

private class ErrEx(val code: String) : Exception(code, null, false, false)

/** A rectangle of cells on one sheet; rows and columns inclusive and 0-based. */
data class Area(val sheet: Int, val r1: Int, val c1: Int, val r2: Int, val c2: Int) {
    val rows get() = r2 - r1 + 1
    val cols get() = c2 - c1 + 1
}

class Evaluator(
    private val src: CellSource,
    private val hostSheet: Int,
    private val hostRow: Int,
    private val hostCol: Int,
) {
    companion object {
        /** Every function the editor computes, for the Formula button's list. */
        val FUNCTIONS: List<Pair<String, String>> = FunctionList.entries
    }

    /** The formula's result; errors come back as [Value.Err]. */
    fun evaluate(n: Node): Value = try {
        when (val v = scalar(ev(n))) {
            Value.Empty -> Value.Num(0.0)
            is Value.Num -> if (v.v.isNaN() || v.v.isInfinite()) Value.Err(Errors.NUM) else v
            else -> v
        }
    } catch (e: ErrEx) {
        Value.Err(e.code)
    }

    // ------------------------------------------------------------------ core

    private fun ev(n: Node): Any = when (n) {
        is Node.Num -> Value.Num(n.v)
        is Node.Str -> Value.Text(n.s)
        is Node.Err -> Value.Err(n.code)
        Node.Missing -> Value.Empty
        is Node.Name -> throw UnsupportedFormula("Named range '${n.name}'")
        is Node.Ref -> area(n.ref)
        is Node.Unary -> {
            val v = num(scalar(ev(n.e)))
            if (n.op == "-") Value.Num(-v) else Value.Num(v)
        }
        is Node.Percent -> Value.Num(num(scalar(ev(n.e))) / 100.0)
        is Node.Binary -> binary(n)
        is Node.Call -> call(n.name, n.args)
    }

    private fun area(r: RefData): Area {
        val sheet = if (r.sheet == null) hostSheet else src.sheetIndex(r.sheet).also { if (it < 0) throw ErrEx(Errors.REF) }
        val b = r.b ?: r.a
        return Area(sheet, minOf(r.a.row, b.row), minOf(r.a.col, b.col), maxOf(r.a.row, b.row), maxOf(r.a.col, b.col))
    }

    private fun cell(sheet: Int, row: Int, col: Int): Value = src.value(sheet, row, col)

    /** One value from a single cell, or the cell on the formula's own row / column. */
    private fun scalar(x: Any): Value {
        val v = when (x) {
            is Value -> x
            is Area -> when {
                x.rows == 1 && x.cols == 1 -> cell(x.sheet, x.r1, x.c1)
                x.cols == 1 && x.sheet == hostSheet && hostRow in x.r1..x.r2 -> cell(x.sheet, hostRow, x.c1)
                x.rows == 1 && x.sheet == hostSheet && hostCol in x.c1..x.c2 -> cell(x.sheet, x.r1, hostCol)
                else -> throw ErrEx(Errors.VALUE)
            }
            else -> throw ErrEx(Errors.VALUE)
        }
        if (v is Value.Err) throw ErrEx(v.code)
        return v
    }

    private fun num(v: Value): Double = when (v) {
        is Value.Num -> v.v
        is Value.Bool -> if (v.b) 1.0 else 0.0
        Value.Empty -> 0.0
        is Value.Text -> parseNumber(v.s) ?: throw ErrEx(Errors.VALUE)
        is Value.Err -> throw ErrEx(v.code)
    }

    private fun parseNumber(s: String): Double? {
        val t = s.trim()
        if (t.isEmpty()) return null
        if (t.endsWith("%")) return t.dropLast(1).trim().toDoubleOrNull()?.div(100)
        t.toDoubleOrNull()?.let { return it }
        runCatching { return Dates.toSerial(LocalDate.parse(t)) }
        return null
    }

    private fun str(v: Value): String = when (v) {
        is Value.Err -> throw ErrEx(v.code)
        is Value.Num -> if (v.kind == NumKind.FLOAT) NumberText.general(v.v) else NumberText.show(v)
        else -> NumberText.show(v)
    }

    private fun bool(v: Value): Boolean = when (v) {
        is Value.Bool -> v.b
        is Value.Num -> v.v != 0.0
        Value.Empty -> false
        is Value.Text -> when (v.s.trim().uppercase()) {
            "TRUE" -> true
            "FALSE" -> false
            else -> throw ErrEx(Errors.VALUE)
        }
        is Value.Err -> throw ErrEx(v.code)
    }

    private fun binary(n: Node.Binary): Value {
        val a = scalar(ev(n.l))
        val b = scalar(ev(n.r))
        return when (n.op) {
            "+", "-" -> {
                val x = num(a); val y = num(b)
                val ka = (a as? Value.Num)?.kind ?: NumKind.FLOAT
                val kb = (b as? Value.Num)?.kind ?: NumKind.FLOAT
                val kind = when {
                    n.op == "-" && ka == NumKind.DATE && kb == NumKind.DATE -> NumKind.FLOAT
                    ka == NumKind.DATE || (n.op == "+" && kb == NumKind.DATE) -> NumKind.DATE
                    ka == NumKind.TIME && kb == NumKind.TIME -> NumKind.TIME
                    ka == NumKind.CURRENCY || kb == NumKind.CURRENCY -> NumKind.CURRENCY
                    else -> NumKind.FLOAT
                }
                Value.Num(if (n.op == "+") x + y else x - y, kind)
            }
            "*" -> Value.Num(num(a) * num(b))
            "/" -> {
                val d = num(b)
                if (d == 0.0) throw ErrEx(Errors.DIV0)
                Value.Num(num(a) / d)
            }
            "^" -> {
                val r = num(a).pow(num(b))
                if (r.isNaN()) throw ErrEx(Errors.NUM)
                Value.Num(r)
            }
            "&" -> Value.Text(str(a) + str(b))
            else -> {
                val c = compare(a, b)
                Value.Bool(
                    when (n.op) {
                        "=" -> c == 0; "<>" -> c != 0; "<" -> c < 0
                        ">" -> c > 0; "<=" -> c <= 0; else -> c >= 0
                    }
                )
            }
        }
    }

    /** Numbers before text before TRUE/FALSE; text compared ignoring case; empty is 0 or "". */
    private fun compare(a0: Value, b0: Value): Int {
        var a = a0
        var b = b0
        if (a == Value.Empty) a = when (b) { is Value.Text -> Value.Text(""); is Value.Bool -> Value.Bool(false); else -> Value.Num(0.0) }
        if (b == Value.Empty) b = when (a) { is Value.Text -> Value.Text(""); is Value.Bool -> Value.Bool(false); else -> Value.Num(0.0) }
        fun rank(v: Value) = when (v) { is Value.Num -> 0; is Value.Text -> 1; is Value.Bool -> 2; else -> 3 }
        val ra = rank(a); val rb = rank(b)
        if (ra != rb) return ra.compareTo(rb)
        return when (a) {
            is Value.Num -> a.v.compareTo((b as Value.Num).v)
            is Value.Text -> a.s.compareTo((b as Value.Text).s, ignoreCase = true).coerceIn(-1, 1)
            is Value.Bool -> a.b.compareTo((b as Value.Bool).b)
            else -> 0
        }
    }

    // ------------------------------------------------------------------ helpers for functions

    private inner class Args(val name: String, val nodes: List<Node>) {
        val size get() = nodes.size
        fun count(min: Int, max: Int = min) {
            if (nodes.size < min || nodes.size > max) throw ErrEx(Errors.VALUE)
        }
        fun has(i: Int) = i < nodes.size && nodes[i] != Node.Missing
        fun raw(i: Int): Any = ev(nodes[i])
        fun v(i: Int): Value = scalar(raw(i))
        fun n(i: Int): Double = num(v(i))
        fun n(i: Int, def: Double): Double = if (has(i)) n(i) else def
        fun s(i: Int): String = str(v(i))
        fun b(i: Int): Boolean = bool(v(i))
        fun b(i: Int, def: Boolean) = if (has(i)) b(i) else def
        fun int(i: Int): Int = n(i).let { if (it.isNaN()) throw ErrEx(Errors.NUM) else floor(it).toInt() }
        fun area(i: Int): Area = raw(i) as? Area ?: throw ErrEx(Errors.VALUE)
    }

    /** Area cells, cut to the used part of the sheet (rows beyond it are empty anyway). */
    private fun cells(a: Area): Sequence<Value> = sequence {
        val r2 = minOf(a.r2, src.usedRows(a.sheet) - 1)
        val c2 = minOf(a.c2, src.usedCols(a.sheet) - 1)
        for (r in a.r1..r2) for (c in a.c1..c2) yield(cell(a.sheet, r, c))
    }

    private fun at(a: Area, dr: Int, dc: Int): Value =
        if (a.r1 + dr >= src.usedRows(a.sheet) || a.c1 + dc >= src.usedCols(a.sheet)) Value.Empty
        else cell(a.sheet, a.r1 + dr, a.c1 + dc)

    /** All values of the arguments, areas flattened. */
    private fun values(args: Args): List<Pair<Value, Boolean>> {
        val out = ArrayList<Pair<Value, Boolean>>()
        for (i in 0 until args.size) {
            if (args.nodes[i] == Node.Missing) continue
            when (val x = args.raw(i)) {
                is Area -> cells(x).forEach { out.add(it to true) }
                is Value -> out.add(x to false)
            }
        }
        return out
    }

    /** Numbers for SUM/AVERAGE/...: in areas only number cells count; typed values are converted. */
    private fun numbers(args: Args): List<Double> {
        val out = ArrayList<Double>()
        for ((v, fromArea) in values(args)) {
            when {
                v is Value.Err -> throw ErrEx(v.code)
                v is Value.Num -> out.add(v.v)
                fromArea -> {}
                v is Value.Bool -> out.add(if (v.b) 1.0 else 0.0)
                v is Value.Text -> out.add(num(v))
            }
        }
        return out
    }

    private fun numbersOf(a: Area): List<Double> = cells(a).mapNotNull {
        if (it is Value.Err) throw ErrEx(it.code)
        (it as? Value.Num)?.v
    }.toList()

    private fun wildcardRegex(p: String): Regex {
        val sb = StringBuilder()
        var i = 0
        while (i < p.length) {
            val c = p[i]
            when {
                c == '~' && i + 1 < p.length -> { sb.append(Regex.escape(p[i + 1].toString())); i++ }
                c == '*' -> sb.append(".*")
                c == '?' -> sb.append('.')
                else -> sb.append(Regex.escape(c.toString()))
            }
            i++
        }
        return Regex(sb.toString(), setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }

    /** COUNTIF-style test: 5, ">5", "<>x", "app*", "" (empty cells). */
    private fun criterion(c: Value): (Value) -> Boolean {
        if (c is Value.Num) return { v -> (v is Value.Num && v.v == c.v) || (v is Value.Text && parseNumber(v.s) == c.v) }
        if (c is Value.Bool) return { v -> v is Value.Bool && v.b == c.b }
        if (c is Value.Err) throw ErrEx(c.code)
        val s = (c as? Value.Text)?.s ?: ""
        val op = listOf("<=", ">=", "<>", "<", ">", "=").firstOrNull { s.startsWith(it) } ?: ""
        val rest = s.substring(op.length)
        val n = parseNumber(rest)
        if (n != null) {
            return { v ->
                val x = when (v) { is Value.Num -> v.v; is Value.Text -> parseNumber(v.s); else -> null }
                when (op) {
                    "", "=" -> x == n
                    "<>" -> x != n
                    else -> x != null && when (op) { "<" -> x < n; ">" -> x > n; "<=" -> x <= n; else -> x >= n }
                }
            }
        }
        if (op == "<" || op == ">" || op == "<=" || op == ">=") {
            return { v ->
                v is Value.Text && v.s.compareTo(rest, true).let {
                    when (op) { "<" -> it < 0; ">" -> it > 0; "<=" -> it <= 0; else -> it >= 0 }
                }
            }
        }
        val eq: (Value) -> Boolean = if (rest.isEmpty()) {
            { v -> v == Value.Empty || (v is Value.Text && v.s.isEmpty()) }
        } else {
            val rx = wildcardRegex(rest)
            val bool = rest.uppercase().let { if (it == "TRUE") true else if (it == "FALSE") false else null };
            { v ->
                when (v) {
                    is Value.Text -> rx.matches(v.s)
                    is Value.Bool -> bool == v.b
                    else -> false
                }
            }
        }
        return if (op == "<>") { v -> !eq(v) } else eq
    }

    /** Positions in [range] whose cell passes every (range, criterion) pair. */
    private fun matchingCells(pairs: List<Pair<Area, Value>>): List<Pair<Int, Int>> {
        val first = pairs.first().first
        val tests = pairs.map { it.first to criterion(it.second) }
        val out = ArrayList<Pair<Int, Int>>()
        val rows = minOf(first.rows, src.usedRows(first.sheet) - first.r1).coerceAtLeast(0)
        val cols = minOf(first.cols, src.usedCols(first.sheet) - first.c1).coerceAtLeast(0)
        for (dr in 0 until rows) for (dc in 0 until cols) {
            if (tests.all { (a, t) -> t(at(a, dr, dc)) }) out.add(dr to dc)
        }
        return out
    }

    private fun lookupEquals(a: Value, b: Value): Boolean = when {
        a is Value.Text && b is Value.Text -> wildcardRegex(a.s).matches(b.s)
        else -> a !is Value.Empty && a::class == b::class && compare(a, b) == 0
    }

    /** Index in [vals] by MATCH rules: 0 exact, 1 largest <= key (sorted up), -1 smallest >= key (sorted down). */
    private fun matchIndex(key: Value, vals: List<Value>, type: Int): Int {
        if (type == 0) return vals.indexOfFirst { lookupEquals(key, it) }
        var best = -1
        for ((i, v) in vals.withIndex()) {
            if (v == Value.Empty || v is Value.Err) continue
            val sameKind = (v is Value.Num) == (key is Value.Num)
            if (!sameKind) continue
            val c = compare(v, key)
            if (type > 0) { if (c <= 0) best = i else break } else { if (c >= 0) best = i else break }
        }
        return best
    }

    private fun column(a: Area, dc: Int): List<Value> = (0 until minOf(a.rows, src.usedRows(a.sheet) - a.r1).coerceAtLeast(0)).map { at(a, it, dc) }
    private fun row(a: Area, dr: Int): List<Value> = (0 until minOf(a.cols, src.usedCols(a.sheet) - a.c1).coerceAtLeast(0)).map { at(a, dr, it) }
    private fun vector(a: Area): List<Value> = if (a.cols == 1) column(a, 0) else row(a, 0)

    private fun date(v: Value): LocalDate = Dates.toDate(num(v))
    private fun dateNum(d: LocalDate) = Value.Num(Dates.toSerial(d), NumKind.DATE)

    private fun roundTo(x: Double, digits: Int, mode: java.math.RoundingMode): Double {
        if (x.isNaN() || x.isInfinite()) throw ErrEx(Errors.NUM)
        return java.math.BigDecimal(x.toString()).setScale(digits, mode).toDouble()
    }

    private fun variance(xs: List<Double>, sample: Boolean): Double {
        val n = xs.size
        if (n < (if (sample) 2 else 1)) throw ErrEx(Errors.DIV0)
        val m = xs.average()
        return xs.sumOf { (it - m) * (it - m) } / (if (sample) n - 1 else n)
    }

    // ------------------------------------------------------------------ functions

    private fun call(name: String, nodes: List<Node>): Any {
        val a = Args(name, nodes)
        return when (name) {
            // ---- math
            "SUM" -> Value.Num(numbers(a).sum())
            "PRODUCT" -> Value.Num(numbers(a).fold(1.0) { x, y -> x * y })
            "AVERAGE" -> numbers(a).let { if (it.isEmpty()) throw ErrEx(Errors.DIV0) else Value.Num(it.average()) }
            "AVERAGEA" -> values(a).map { (v, _) -> if (v is Value.Text) 0.0 else num(v) }.let { if (it.isEmpty()) throw ErrEx(Errors.DIV0) else Value.Num(it.average()) }
            "MIN" -> Value.Num(numbers(a).minOrNull() ?: 0.0)
            "MAX" -> Value.Num(numbers(a).maxOrNull() ?: 0.0)
            "COUNT" -> Value.Num(values(a).count { (v, area) -> v is Value.Num || (!area && v is Value.Text && parseNumber(v.s) != null) }.toDouble())
            "COUNTA" -> Value.Num(values(a).count { (v, _) -> v != Value.Empty }.toDouble())
            "COUNTBLANK" -> {
                val ar = a.area(0)
                val nonEmpty = cells(ar).count { it != Value.Empty && !(it is Value.Text && it.s.isEmpty()) }
                Value.Num((ar.rows.toLong() * ar.cols - nonEmpty).toDouble())
            }
            "COUNTIF" -> { a.count(2); Value.Num(matchingCells(listOf(a.area(0) to a.v(1))).size.toDouble()) }
            "COUNTIFS" -> Value.Num(matchingCells((0 until a.size step 2).map { a.area(it) to a.v(it + 1) }).size.toDouble())
            "SUMIF", "AVERAGEIF" -> {
                a.count(2, 3)
                val crit = a.area(0)
                val target = if (a.has(2)) a.area(2) else crit
                val hits = matchingCells(listOf(crit to a.v(1))).mapNotNull { (r, c) -> (at(target, r, c) as? Value.Num)?.v }
                if (name == "SUMIF") Value.Num(hits.sum())
                else if (hits.isEmpty()) throw ErrEx(Errors.DIV0) else Value.Num(hits.average())
            }
            "SUMIFS", "AVERAGEIFS", "MAXIFS", "MINIFS" -> {
                val target = a.area(0)
                val hits = matchingCells((1 until a.size step 2).map { a.area(it) to a.v(it + 1) })
                    .mapNotNull { (r, c) -> (at(target, r, c) as? Value.Num)?.v }
                when (name) {
                    "SUMIFS" -> Value.Num(hits.sum())
                    "AVERAGEIFS" -> if (hits.isEmpty()) throw ErrEx(Errors.DIV0) else Value.Num(hits.average())
                    "MAXIFS" -> Value.Num(hits.maxOrNull() ?: 0.0)
                    else -> Value.Num(hits.minOrNull() ?: 0.0)
                }
            }
            "ROUND" -> Value.Num(roundTo(a.n(0), a.n(1, 0.0).toInt(), java.math.RoundingMode.HALF_UP))
            "ROUNDUP" -> Value.Num(roundTo(a.n(0), a.n(1, 0.0).toInt(), java.math.RoundingMode.UP))
            "ROUNDDOWN", "TRUNC" -> Value.Num(roundTo(a.n(0), a.n(1, 0.0).toInt(), java.math.RoundingMode.DOWN))
            "INT" -> Value.Num(floor(a.n(0)))
            "ABS" -> Value.Num(abs(a.n(0)))
            "SIGN" -> Value.Num(Math.signum(a.n(0)))
            "SQRT" -> a.n(0).let { if (it < 0) throw ErrEx(Errors.NUM) else Value.Num(sqrt(it)) }
            "POWER" -> Value.Num(a.n(0).pow(a.n(1)))
            "MOD" -> {
                val d = a.n(1)
                if (d == 0.0) throw ErrEx(Errors.DIV0)
                val x = a.n(0)
                Value.Num(x - d * floor(x / d))
            }
            "QUOTIENT" -> { val d = a.n(1); if (d == 0.0) throw ErrEx(Errors.DIV0); Value.Num((a.n(0) / d).toLong().toDouble()) }
            "PI" -> Value.Num(Math.PI)
            "EXP" -> Value.Num(Math.exp(a.n(0)))
            "LN" -> a.n(0).let { if (it <= 0) throw ErrEx(Errors.NUM) else Value.Num(Math.log(it)) }
            "LOG10" -> a.n(0).let { if (it <= 0) throw ErrEx(Errors.NUM) else Value.Num(Math.log10(it)) }
            "LOG" -> {
                val x = a.n(0); val base = a.n(1, 10.0)
                if (x <= 0 || base <= 0 || base == 1.0) throw ErrEx(Errors.NUM)
                Value.Num(Math.log(x) / Math.log(base))
            }
            "SIN" -> Value.Num(Math.sin(a.n(0)))
            "COS" -> Value.Num(Math.cos(a.n(0)))
            "TAN" -> Value.Num(Math.tan(a.n(0)))
            "ASIN" -> Value.Num(Math.asin(a.n(0)))
            "ACOS" -> Value.Num(Math.acos(a.n(0)))
            "ATAN" -> Value.Num(Math.atan(a.n(0)))
            "ATAN2" -> Value.Num(Math.atan2(a.n(1), a.n(0))) // spreadsheet order is (x; y)
            "DEGREES" -> Value.Num(Math.toDegrees(a.n(0)))
            "RADIANS" -> Value.Num(Math.toRadians(a.n(0)))
            "CEILING", "CEILING.MATH" -> {
                val x = a.n(0); val step = abs(a.n(1, 1.0))
                Value.Num(if (step == 0.0) 0.0 else Math.ceil(x / step) * step)
            }
            "FLOOR", "FLOOR.MATH" -> {
                val x = a.n(0); val step = abs(a.n(1, 1.0))
                Value.Num(if (step == 0.0) 0.0 else floor(x / step) * step)
            }
            "MROUND" -> { val step = a.n(1); Value.Num(if (step == 0.0) 0.0 else Math.round(a.n(0) / step) * step) }
            "EVEN" -> { val x = a.n(0); val r = Math.ceil(abs(x) / 2) * 2; Value.Num(if (x < 0) -r else r) }
            "ODD" -> { val x = a.n(0); var r = Math.ceil(abs(x)); if (r % 2 == 0.0) r += 1; Value.Num(if (x < 0) -r else r) }
            "FACT" -> {
                val n = a.int(0)
                if (n < 0 || n > 170) throw ErrEx(Errors.NUM)
                Value.Num((1..n).fold(1.0) { x, y -> x * y })
            }
            "RAND" -> Value.Num(Math.random())
            "RANDBETWEEN" -> { val lo = Math.ceil(a.n(0)); val hi = floor(a.n(1)); Value.Num(lo + floor(Math.random() * (hi - lo + 1))) }
            "SUMSQ" -> Value.Num(numbers(a).sumOf { it * it })
            "SUMPRODUCT" -> {
                val areas = (0 until a.size).map { a.area(it) }
                val f = areas.first()
                if (areas.any { it.rows != f.rows || it.cols != f.cols }) throw ErrEx(Errors.VALUE)
                var sum = 0.0
                val rows = minOf(f.rows, areas.minOf { src.usedRows(it.sheet) - it.r1 }).coerceAtLeast(0)
                for (dr in 0 until rows) for (dc in 0 until f.cols) {
                    sum += areas.fold(1.0) { p, ar -> p * ((at(ar, dr, dc) as? Value.Num)?.v ?: 0.0) }
                }
                Value.Num(sum)
            }
            // ---- statistics
            "MEDIAN" -> numbers(a).sorted().let {
                if (it.isEmpty()) throw ErrEx(Errors.NUM)
                Value.Num(if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2)
            }
            "MODE", "MODE.SNGL" -> {
                val groups = numbers(a).groupingBy { it }.eachCount()
                val best = groups.maxByOrNull { it.value } ?: throw ErrEx(Errors.NA)
                if (best.value < 2) throw ErrEx(Errors.NA)
                Value.Num(best.key)
            }
            "STDEV", "STDEV.S" -> Value.Num(sqrt(variance(numbers(a), true)))
            "STDEVP", "STDEV.P" -> Value.Num(sqrt(variance(numbers(a), false)))
            "VAR", "VAR.S" -> Value.Num(variance(numbers(a), true))
            "VARP", "VAR.P" -> Value.Num(variance(numbers(a), false))
            "LARGE", "SMALL" -> {
                val xs = numbersOf(a.area(0)).let { if (name == "LARGE") it.sortedDescending() else it.sorted() }
                val k = a.int(1)
                if (k < 1 || k > xs.size) throw ErrEx(Errors.NUM)
                Value.Num(xs[k - 1])
            }
            "RANK", "RANK.EQ" -> {
                val x = a.n(0)
                val xs = numbersOf(a.area(1))
                if (x !in xs) throw ErrEx(Errors.NA)
                val asc = a.n(2, 0.0) != 0.0
                Value.Num((xs.count { if (asc) it < x else it > x } + 1).toDouble())
            }
            // ---- logic
            "TRUE" -> Value.Bool(true)
            "FALSE" -> Value.Bool(false)
            "IF" -> {
                a.count(1, 3)
                if (a.b(0)) (if (a.has(1)) a.raw(1) else Value.Num(0.0))
                else (if (a.has(2)) a.raw(2) else if (a.size >= 3) Value.Num(0.0) else Value.Bool(false))
            }
            "IFS" -> {
                var i = 0
                while (i + 1 < a.size) { if (a.b(i)) return a.raw(i + 1); i += 2 }
                throw ErrEx(Errors.NA)
            }
            "IFERROR", "IFNA" -> {
                a.count(2)
                val v = try { scalar(a.raw(0)) } catch (e: ErrEx) { if (name == "IFERROR" || e.code == Errors.NA) return a.raw(1) else throw e }
                v
            }
            "AND" -> Value.Bool(values(a).filter { (v, area) -> !(area && (v is Value.Text || v == Value.Empty)) }.also { if (it.isEmpty()) throw ErrEx(Errors.VALUE) }.all { bool(it.first) })
            "OR" -> Value.Bool(values(a).filter { (v, area) -> !(area && (v is Value.Text || v == Value.Empty)) }.also { if (it.isEmpty()) throw ErrEx(Errors.VALUE) }.any { bool(it.first) })
            "XOR" -> Value.Bool(values(a).filter { (v, area) -> !(area && (v is Value.Text || v == Value.Empty)) }.count { bool(it.first) } % 2 == 1)
            "NOT" -> Value.Bool(!a.b(0))
            "SWITCH" -> {
                val key = a.v(0)
                var i = 1
                while (i + 1 < a.size) { if (compare(key, a.v(i)) == 0) return a.raw(i + 1); i += 2 }
                if (i < a.size) a.raw(i) else throw ErrEx(Errors.NA)
            }
            "CHOOSE" -> {
                val k = a.int(0)
                if (k < 1 || k >= a.size) throw ErrEx(Errors.VALUE)
                a.raw(k)
            }
            // ---- information
            "ISBLANK" -> Value.Bool(scalarOrErr(a, 0) == Value.Empty)
            "ISNUMBER" -> Value.Bool(scalarOrErr(a, 0) is Value.Num)
            "ISTEXT" -> Value.Bool(scalarOrErr(a, 0) is Value.Text)
            "ISNONTEXT" -> Value.Bool(scalarOrErr(a, 0) !is Value.Text)
            "ISLOGICAL" -> Value.Bool(scalarOrErr(a, 0) is Value.Bool)
            "ISERROR" -> Value.Bool(scalarOrErr(a, 0) is Value.Err)
            "ISERR" -> Value.Bool(scalarOrErr(a, 0).let { it is Value.Err && it.code != Errors.NA })
            "ISNA" -> Value.Bool(scalarOrErr(a, 0).let { it is Value.Err && it.code == Errors.NA })
            "ISEVEN" -> Value.Bool(floor(abs(a.n(0))) % 2 == 0.0)
            "ISODD" -> Value.Bool(floor(abs(a.n(0))) % 2 == 1.0)
            "NA" -> throw ErrEx(Errors.NA)
            "N" -> a.v(0).let { if (it is Value.Num) it else if (it is Value.Bool) Value.Num(if (it.b) 1.0 else 0.0) else Value.Num(0.0) }
            "T" -> a.v(0).let { if (it is Value.Text) it else Value.Text("") }
            // ---- text
            "CONCAT", "CONCATENATE" -> Value.Text(values(a).joinToString("") { str(it.first) })
            "TEXTJOIN" -> {
                val sep = a.s(0); val skip = a.b(1)
                val parts = ArrayList<String>()
                for (i in 2 until a.size) {
                    when (val x = a.raw(i)) {
                        is Area -> cells(x).forEach { parts.add(str(it)) }
                        is Value -> parts.add(str(x))
                    }
                }
                Value.Text(parts.filter { !skip || it.isNotEmpty() }.joinToString(sep))
            }
            "LEN" -> Value.Num(a.s(0).length.toDouble())
            "LEFT" -> { val s = a.s(0); val n = a.n(1, 1.0).toInt(); if (n < 0) throw ErrEx(Errors.VALUE); Value.Text(s.take(n)) }
            "RIGHT" -> { val s = a.s(0); val n = a.n(1, 1.0).toInt(); if (n < 0) throw ErrEx(Errors.VALUE); Value.Text(s.takeLast(n)) }
            "MID" -> {
                val s = a.s(0); val st = a.int(1); val n = a.int(2)
                if (st < 1 || n < 0) throw ErrEx(Errors.VALUE)
                Value.Text(if (st > s.length) "" else s.substring(st - 1, minOf(s.length, st - 1 + n)))
            }
            "UPPER" -> Value.Text(a.s(0).uppercase())
            "LOWER" -> Value.Text(a.s(0).lowercase())
            "PROPER" -> Value.Text(a.s(0).lowercase().replace(Regex("(^|[^\\p{L}])(\\p{L})")) { it.groupValues[1] + it.groupValues[2].uppercase() })
            "TRIM" -> Value.Text(a.s(0).trim().replace(Regex(" {2,}"), " "))
            "FIND", "SEARCH" -> {
                val needle = a.s(0); val hay = a.s(1); val start = a.n(2, 1.0).toInt()
                if (start < 1 || start > hay.length + 1) throw ErrEx(Errors.VALUE)
                val idx = if (name == "FIND") hay.indexOf(needle, start - 1)
                else wildcardRegex(needle).find(hay, start - 1)?.range?.first ?: -1
                if (idx < 0) throw ErrEx(Errors.VALUE)
                Value.Num((idx + 1).toDouble())
            }
            "SUBSTITUTE" -> {
                val s = a.s(0); val old = a.s(1); val new = a.s(2)
                if (old.isEmpty()) return Value.Text(s)
                if (!a.has(3)) return Value.Text(s.replace(old, new))
                val nth = a.int(3)
                var idx = -1
                repeat(nth) { idx = s.indexOf(old, idx + 1); if (idx < 0) return Value.Text(s) }
                Value.Text(s.substring(0, idx) + new + s.substring(idx + old.length))
            }
            "REPLACE" -> {
                val s = a.s(0); val st = a.int(1); val n = a.int(2)
                if (st < 1 || n < 0) throw ErrEx(Errors.VALUE)
                val from = minOf(st - 1, s.length)
                Value.Text(s.substring(0, from) + a.s(3) + s.substring(minOf(s.length, from + n)))
            }
            "REPT" -> { val n = a.int(1); if (n < 0 || n * a.s(0).length > 32767) throw ErrEx(Errors.VALUE); Value.Text(a.s(0).repeat(n)) }
            "EXACT" -> Value.Bool(a.s(0) == a.s(1))
            "VALUE" -> a.v(0).let { if (it is Value.Num) Value.Num(it.v) else Value.Num(parseNumber(str(it)) ?: throw ErrEx(Errors.VALUE)) }
            "TEXT" -> Value.Text(TextFormat.format(a.v(0).let { if (it is Value.Text) return it else num(it) }, a.s(1)))
            "CHAR" -> Value.Text(a.int(0).let { if (it < 1 || it > 0xFFFF) throw ErrEx(Errors.VALUE) else it.toChar().toString() })
            "CODE" -> a.s(0).let { if (it.isEmpty()) throw ErrEx(Errors.VALUE) else Value.Num(it[0].code.toDouble()) }
            "FIXED" -> Value.Text(NumberText.fixed(a.n(0), a.n(1, 2.0).toInt(), !a.b(2, false)))
            // ---- dates
            "TODAY" -> dateNum(src.now().toLocalDate())
            "NOW" -> Value.Num(Dates.toSerial(src.now()), NumKind.DATE)
            "DATE" -> {
                val y = a.int(0); val m = a.int(1); val d = a.int(2)
                val year = if (y in 0..1899) y + 1900 else y
                dateNum(LocalDate.of(year, 1, 1).plusMonths((m - 1).toLong()).plusDays((d - 1).toLong()))
            }
            "TIME" -> Value.Num(((a.n(0) * 3600 + a.n(1) * 60 + a.n(2)) / 86400.0).let { it - floor(it) }, NumKind.TIME)
            "YEAR" -> Value.Num(date(a.v(0)).year.toDouble())
            "MONTH" -> Value.Num(date(a.v(0)).monthValue.toDouble())
            "DAY" -> Value.Num(date(a.v(0)).dayOfMonth.toDouble())
            "HOUR" -> Value.Num(Dates.toDateTime(a.n(0)).hour.toDouble())
            "MINUTE" -> Value.Num(Dates.toDateTime(a.n(0)).minute.toDouble())
            "SECOND" -> Value.Num(Dates.toDateTime(a.n(0)).second.toDouble())
            "WEEKDAY" -> {
                val dow = date(a.v(0)).dayOfWeek.value // Monday 1 .. Sunday 7
                Value.Num(
                    when (a.n(1, 1.0).toInt()) {
                        2 -> dow
                        3 -> dow - 1
                        else -> dow % 7 + 1
                    }.toDouble()
                )
            }
            "DAYS" -> Value.Num(floor(a.n(0)) - floor(a.n(1)))
            "DATEDIF" -> {
                val d1 = date(a.v(0)); val d2 = date(a.v(1))
                if (d2.isBefore(d1)) throw ErrEx(Errors.NUM)
                Value.Num(
                    when (a.s(2).uppercase()) {
                        "Y" -> ChronoUnit.YEARS.between(d1, d2)
                        "M" -> ChronoUnit.MONTHS.between(d1, d2)
                        "D" -> ChronoUnit.DAYS.between(d1, d2)
                        "YM" -> ChronoUnit.MONTHS.between(d1, d2) % 12
                        "MD" -> ChronoUnit.DAYS.between(d1.plusMonths(ChronoUnit.MONTHS.between(d1, d2)), d2)
                        "YD" -> ChronoUnit.DAYS.between(d1.plusYears(ChronoUnit.YEARS.between(d1, d2)), d2)
                        else -> throw ErrEx(Errors.NUM)
                    }.toDouble()
                )
            }
            "EDATE" -> dateNum(date(a.v(0)).plusMonths(a.int(1).toLong()))
            "EOMONTH" -> dateNum(date(a.v(0)).plusMonths(a.int(1).toLong()).let { it.withDayOfMonth(it.lengthOfMonth()) })
            "DATEVALUE" -> dateNum(runCatching { LocalDate.parse(a.s(0).trim()) }.getOrElse { throw ErrEx(Errors.VALUE) })
            // ---- lookup
            "ROW" -> Value.Num(((if (a.has(0)) a.area(0).r1 else hostRow) + 1).toDouble())
            "COLUMN" -> Value.Num(((if (a.has(0)) a.area(0).c1 else hostCol) + 1).toDouble())
            "ROWS" -> Value.Num(a.area(0).rows.toDouble())
            "COLUMNS" -> Value.Num(a.area(0).cols.toDouble())
            "VLOOKUP", "HLOOKUP" -> {
                a.count(3, 4)
                val key = a.v(0)
                val table = a.area(1)
                val k = a.int(2)
                val approx = a.b(3, true)
                val vertical = name == "VLOOKUP"
                if (k < 1 || k > (if (vertical) table.cols else table.rows)) throw ErrEx(Errors.REF)
                val keys = if (vertical) column(table, 0) else row(table, 0)
                val i = matchIndex(key, keys, if (approx) 1 else 0)
                if (i < 0) throw ErrEx(Errors.NA)
                if (vertical) at(table, i, k - 1) else at(table, k - 1, i)
            }
            "MATCH" -> {
                val i = matchIndex(a.v(0), vector(a.area(1)), a.n(2, 1.0).toInt().coerceIn(-1, 1))
                if (i < 0) throw ErrEx(Errors.NA)
                Value.Num((i + 1).toDouble())
            }
            "INDEX" -> {
                val ar = a.area(0)
                var r = a.n(1, 0.0).toInt()
                var c = a.n(2, 0.0).toInt()
                if (ar.rows == 1 && a.size == 2) { c = r; r = 1 }
                if (r == 0 && ar.rows == 1) r = 1
                if (c == 0 && ar.cols == 1) c = 1
                if (r < 1 || c < 1 || r > ar.rows || c > ar.cols) throw ErrEx(Errors.REF)
                Area(ar.sheet, ar.r1 + r - 1, ar.c1 + c - 1, ar.r1 + r - 1, ar.c1 + c - 1)
            }
            "LOOKUP" -> {
                val keys = vector(a.area(1))
                val i = matchIndex(a.v(0), keys, 1)
                if (i < 0) throw ErrEx(Errors.NA)
                if (a.has(2)) vector(a.area(2)).getOrElse(i) { Value.Empty } else keys[i]
            }
            "XLOOKUP" -> {
                val i = vector(a.area(1)).indexOfFirst { lookupEquals(a.v(0), it) }
                if (i < 0) { if (a.has(3)) a.raw(3) else throw ErrEx(Errors.NA) }
                else {
                    val ret = a.area(2)
                    if (ret.cols == 1 || ret.rows > 1) at(ret, i, 0) else at(ret, 0, i)
                }
            }
            else -> throw UnsupportedFormula("Function $name")
        }
    }

    private fun scalarOrErr(a: Args, i: Int): Value = try { scalar(a.raw(i)) } catch (e: ErrEx) { Value.Err(e.code) }
}

/** TEXT(value; format) for the common formats: 0.00, #,##0, 0%, yyyy-mm-dd, dd/mm/yyyy, hh:mm. */
object TextFormat {
    fun format(v: Double, fmt: String): String {
        val f = fmt.trim()
        val lower = f.lowercase()
        if (lower.contains('y') || lower.contains('d') || lower.contains('h') || (lower.contains('m') && !lower.contains('0') && !lower.contains('#'))) {
            return dateFormat(v, f)
        }
        val pct = f.contains('%')
        val x = if (pct) v * 100 else v
        val numPart = f.replace("%", "")
        val decimals = if (numPart.contains('.')) numPart.substringAfter('.').count { it == '0' || it == '#' } else 0
        val grouping = numPart.substringBefore('.').contains(',')
        return NumberText.fixed(x, decimals, grouping) + if (pct) "%" else ""
    }

    private fun dateFormat(v: Double, f: String): String {
        val dt = Dates.toDateTime(v)
        val sb = StringBuilder()
        var i = 0
        val lower = f.lowercase()
        var lastWasHour = false
        while (i < f.length) {
            val c = lower[i]
            var n = 1
            while (i + n < f.length && lower[i + n] == c) n++
            when (c) {
                'y' -> { sb.append(if (n <= 2) String.format("%02d", dt.year % 100) else dt.year.toString()); lastWasHour = false }
                'm' -> {
                    val nextIsSec = lower.substring(i + n).trimStart(':', ' ').startsWith("s")
                    if (lastWasHour || nextIsSec) sb.append(String.format("%02d", dt.minute))
                    else sb.append(
                        when (n) {
                            1 -> dt.monthValue.toString()
                            2 -> String.format("%02d", dt.monthValue)
                            3 -> dt.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
                            else -> dt.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
                        }
                    )
                    lastWasHour = false
                }
                'd' -> {
                    sb.append(
                        when (n) {
                            1 -> dt.dayOfMonth.toString()
                            2 -> String.format("%02d", dt.dayOfMonth)
                            3 -> dt.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
                            else -> dt.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
                        }
                    ); lastWasHour = false
                }
                'h' -> { sb.append(if (n == 1) dt.hour.toString() else String.format("%02d", dt.hour)); lastWasHour = true }
                's' -> { sb.append(String.format("%02d", dt.second)); lastWasHour = false }
                else -> { sb.append(f, i, i + n); if (c != ':') lastWasHour = false }
            }
            i += n
        }
        return sb.toString()
    }
}
