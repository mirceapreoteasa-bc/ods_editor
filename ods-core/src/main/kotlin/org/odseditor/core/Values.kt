package org.odseditor.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** What kind of number a cell holds; decides how it is written to the file and shown. */
enum class NumKind { FLOAT, PERCENT, CURRENCY, DATE, TIME }

/** A cell value, also the result of a formula. */
sealed class Value {
    object Empty : Value() { override fun toString() = "Empty" }
    data class Num(val v: Double, val kind: NumKind = NumKind.FLOAT) : Value()
    data class Text(val s: String) : Value()
    data class Bool(val b: Boolean) : Value()
    data class Err(val code: String) : Value()
}

object Errors {
    const val DIV0 = "#DIV/0!"
    const val VALUE = "#VALUE!"
    const val REF = "#REF!"
    const val NAME = "#NAME?"
    const val NA = "#N/A"
    const val NUM = "#NUM!"
    const val NULL = "#NULL!"
    const val CIRC = "Err:522"
    val all = setOf(DIV0, VALUE, REF, NAME, NA, NUM, NULL)
}

/** Spreadsheet dates are day numbers counted from 1899-12-30 (LibreOffice and Excel agree after 1900-03-01). */
object Dates {
    val EPOCH: LocalDate = LocalDate.of(1899, 12, 30)

    fun toSerial(d: LocalDate): Double = ChronoUnit.DAYS.between(EPOCH, d).toDouble()

    fun toSerial(dt: LocalDateTime): Double =
        toSerial(dt.toLocalDate()) + dt.toLocalTime().toSecondOfDay() / 86400.0 +
            dt.toLocalTime().nano / 86400e9

    fun toDate(serial: Double): LocalDate = EPOCH.plusDays(Math.floor(serial).toLong())

    fun toDateTime(serial: Double): LocalDateTime {
        val day = Math.floor(serial)
        var secs = Math.round((serial - day) * 86400.0)
        var d = EPOCH.plusDays(day.toLong())
        if (secs >= 86400) { secs -= 86400; d = d.plusDays(1) }
        return d.atStartOfDay().plusSeconds(secs)
    }

    /** office:date-value: "2026-12-10" or "2026-12-10T13:45:00(.123)". */
    fun parseOdfDate(s: String): Double? = runCatching {
        if (s.contains('T')) toSerial(LocalDateTime.parse(s.substringBefore('Z').take(26)))
        else toSerial(LocalDate.parse(s.take(10)))
    }.getOrNull()

    fun formatOdfDate(serial: Double): String {
        val dt = toDateTime(serial)
        return if (dt.toLocalTime().toSecondOfDay() == 0) dt.toLocalDate().toString()
        else String.format(java.util.Locale.ROOT, "%sT%02d:%02d:%02d", dt.toLocalDate(), dt.hour, dt.minute, dt.second)
    }

    /** office:time-value "PT13H45M00S" (hours may exceed 24) as a fraction of a day. */
    fun parseOdfDuration(s: String): Double? {
        val m = Regex("^-?P(?:(\\d+)D)?T(?:(\\d+)H)?(?:(\\d+)M)?(?:([\\d.]+)S)?$").matchEntire(s.trim()) ?: return null
        val d = m.groupValues[1].toDoubleOrNull() ?: 0.0
        val h = m.groupValues[2].toDoubleOrNull() ?: 0.0
        val mi = m.groupValues[3].toDoubleOrNull() ?: 0.0
        val se = m.groupValues[4].toDoubleOrNull() ?: 0.0
        val v = d + (h * 3600 + mi * 60 + se) / 86400.0
        return if (s.startsWith("-")) -v else v
    }

    fun formatOdfDuration(dayFraction: Double): String {
        val total = Math.round(Math.abs(dayFraction) * 86400.0)
        val sign = if (dayFraction < 0) "-" else ""
        return String.format(java.util.Locale.ROOT, "%sPT%02dH%02dM%02dS", sign, total / 3600, (total % 3600) / 60, total % 60)
    }

    fun formatTime(dayFraction: Double): String {
        val total = Math.round((dayFraction - Math.floor(dayFraction)) * 86400.0) % 86400
        return String.format(java.util.Locale.ROOT, "%02d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
    }
}

/** How numbers are shown when the cell has no number format of its own. */
object NumberText {

    /** Up to 10 decimals, no trailing zeros, no exponent for ordinary sizes. */
    fun general(d: Double): String {
        if (d.isNaN()) return Errors.NUM
        if (d.isInfinite()) return Errors.DIV0
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return BigDecimal(d).toPlainString()
        val a = Math.abs(d)
        if (a >= 1e15 || a < 1e-9) return String.format(java.util.Locale.ROOT, "%.9E", d)
            .replace(Regex("\\.?0+E"), "E")
        val bd = BigDecimal(d).round(java.math.MathContext(15)).setScale(10, RoundingMode.HALF_UP).stripTrailingZeros()
        return bd.toPlainString()
    }

    /** Fixed decimals with optional thousands grouping. */
    fun fixed(d: Double, decimals: Int, grouping: Boolean): String {
        if (d.isNaN() || d.isInfinite()) return general(d)
        val bd = BigDecimal(d).round(java.math.MathContext(17)).setScale(decimals.coerceIn(0, 20), RoundingMode.HALF_UP)
        val plain = bd.toPlainString()
        if (!grouping) return plain
        val neg = plain.startsWith("-")
        val body = plain.removePrefix("-")
        val intPart = body.substringBefore('.')
        val frac = if (body.contains('.')) "." + body.substringAfter('.') else ""
        val grouped = intPart.reversed().chunked(3).joinToString(",").reversed()
        return (if (neg) "-" else "") + grouped + frac
    }

    /** Shown text for a value without any number format. */
    fun show(v: Value): String = when (v) {
        Value.Empty -> ""
        is Value.Text -> v.s
        is Value.Bool -> if (v.b) "TRUE" else "FALSE"
        is Value.Err -> v.code
        is Value.Num -> when (v.kind) {
            NumKind.PERCENT -> general(v.v * 100) + "%"
            NumKind.DATE -> {
                val dt = Dates.toDateTime(v.v)
                if (dt.toLocalTime().toSecondOfDay() == 0) dt.toLocalDate().toString()
                else dt.toLocalDate().toString() + " " + Dates.formatTime(v.v)
            }
            NumKind.TIME -> Dates.formatTime(v.v)
            else -> general(v.v)
        }
    }
}
