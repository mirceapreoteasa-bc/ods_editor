package org.odseditor.core

/** Column letters and A1-style names. Rows and columns are 0-based inside the code. */
object CellRef {
    /** 0 -> "A", 25 -> "Z", 26 -> "AA". */
    fun colName(col: Int): String {
        var n = col + 1
        val sb = StringBuilder()
        while (n > 0) {
            val r = (n - 1) % 26
            sb.append('A' + r)
            n = (n - 1) / 26
        }
        return sb.reverse().toString()
    }

    /** "A" -> 0, "AB" -> 27, or -1 when not letters. */
    fun colIndex(letters: String): Int {
        if (letters.isEmpty() || letters.length > 4) return -1
        var n = 0
        for (ch in letters) {
            val u = ch.uppercaseChar()
            if (u !in 'A'..'Z') return -1
            n = n * 26 + (u - 'A' + 1)
        }
        return n - 1
    }

    fun name(row: Int, col: Int) = colName(col) + (row + 1)

    /** "B3" -> (2, 1); `$` signs allowed. Null when not a cell name. */
    fun parse(text: String): Pair<Int, Int>? {
        val m = Regex("^\\$?([A-Za-z]{1,4})\\$?([0-9]{1,7})$").matchEntire(text.trim()) ?: return null
        val c = colIndex(m.groupValues[1])
        val r = m.groupValues[2].toInt() - 1
        if (c < 0 || r < 0) return null
        return r to c
    }
}
