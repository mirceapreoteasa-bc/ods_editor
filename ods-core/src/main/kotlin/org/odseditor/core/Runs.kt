package org.odseditor.core

/** Small operations on a paragraph's runs, used by the editor screen. */
object Runs {

    /** Neighbouring runs written the same way become one. */
    fun merged(runs: List<TextRun>): List<TextRun> {
        val out = ArrayList<TextRun>()
        for (r in runs) {
            if (r.text.isEmpty()) continue
            val last = out.lastOrNull()
            if (last != null && !last.isObject && !r.isObject && last.look == r.look && last.styles == r.styles && last.linkId == r.linkId)
                out[out.size - 1] = last.copy(text = last.text + r.text)
            else out.add(r)
        }
        return out
    }

    fun length(runs: List<TextRun>) = runs.sumOf { it.text.length }

    /** The runs before and from character [at]. */
    fun split(runs: List<TextRun>, at: Int): Pair<List<TextRun>, List<TextRun>> {
        val left = ArrayList<TextRun>(); val right = ArrayList<TextRun>()
        var pos = 0
        for (r in runs) {
            val end = pos + r.text.length
            when {
                end <= at -> left.add(r)
                pos >= at -> right.add(r)
                else -> {
                    left.add(r.copy(text = r.text.substring(0, at - pos)))
                    right.add(r.copy(text = r.text.substring(at - pos)))
                }
            }
            pos = end
        }
        return left to right
    }

    /** Characters [from] until [to] get [change] applied to their look. */
    fun restyle(runs: List<TextRun>, from: Int, to: Int, change: (TextLook) -> TextLook): List<TextRun> {
        val (a, rest) = split(runs, from)
        val (mid, c) = split(rest, to - from)
        return merged(a + mid.map { it.copy(look = change(it.look)) } + c)
    }

    /**
     * Replaces every [find] with [replacement]; the new text takes the look of the first character
     * it replaces. Matches that would swallow a picture or field are left alone.
     * Returns the runs and how many were replaced.
     */
    fun replaceAll(runs: List<TextRun>, find: String, replacement: String, ignoreCase: Boolean = true): Pair<List<TextRun>, Int> {
        if (find.isEmpty()) return runs to 0
        val text = runs.joinToString("") { it.text }
        val owner = IntArray(text.length)
        var pos = 0
        runs.forEachIndexed { i, r -> repeat(r.text.length) { owner[pos++] = i } }
        val out = ArrayList<TextRun>()
        fun copyChars(from: Int, to: Int) {
            var k = from
            while (k < to) {
                val o = owner[k]
                var e = k
                while (e < to && owner[e] == o) e++
                val r = runs[o]
                out.add(if (r.isObject) r else r.copy(text = text.substring(k, e)))
                k = e
            }
        }
        var i = 0; var count = 0
        while (i < text.length) {
            val idx = text.indexOf(find, i, ignoreCase)
            if (idx < 0) break
            if (text.substring(idx, idx + find.length).contains(TextRun.OBJ)) { copyChars(i, idx + 1); i = idx + 1; continue }
            copyChars(i, idx)
            val r = runs[owner[idx]]
            if (replacement.isNotEmpty()) out.add(TextRun(replacement, r.look, r.styles, r.linkId))
            i = idx + find.length
            count++
        }
        copyChars(i, text.length)
        return merged(out) to count
    }
}
