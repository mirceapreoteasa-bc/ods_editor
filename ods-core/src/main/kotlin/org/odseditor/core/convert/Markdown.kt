package org.odseditor.core.convert

import org.odseditor.core.ListKind
import org.odseditor.core.ParaAlign
import org.odseditor.core.ParaKind
import org.odseditor.core.TextLook

/**
 * Markdown (.md), read and written. Headings, paragraphs, bold / italic / strike, code, links,
 * bullet and numbered lists (task boxes as ☐ / ☑), pipe tables, block quotes (in italics) and
 * rules are read into the text model; other things (HTML, link definitions, front matter) are
 * shown as code so nothing is hidden.
 *
 * Saving keeps the Markdown text of every part the user did not change: [write] reads the
 * original text again and, for each part whose model is still the same, writes the original
 * lines back instead of new ones. So a README opened, edited in one paragraph and saved changes
 * only in that paragraph.
 */
object Markdown {
    const val MIME = "text/markdown"
    const val MONO = "Liberation Mono"
    /** Background of code blocks (inline code has only the mono font). */
    const val CODE_BG = 0xEEEEEE
    /** What a rule (---) is shown as. */
    const val RULE = "――――――――"

    private val CODE_LOOK = TextLook(font = MONO, highlight = CODE_BG)

    fun isMono(font: String?) = font != null && (font.contains("mono", true) || font.contains("courier", true) || font.contains("consol", true))

    fun read(text: String): TextDocData = TextDocData(Reader(text).pieces().flatMap { it.blocks }, 12f)

    /** The document as Markdown; parts unchanged since [original] keep their original text. */
    fun write(doc: TextDocData, original: String? = null): String {
        val pieces = if (original != null) Reader(original).pieces() else emptyList()
        // each original piece by what its first block group writes; a piece may make several groups
        val pieceRenders = pieces.map { p -> groups(p.blocks).map { render(it) } }
        val pool = HashMap<String, ArrayList<Int>>()
        for ((k, r) in pieceRenders.withIndex()) if (r.isNotEmpty()) pool.getOrPut(r[0]) { ArrayList() }.add(k)
        val made = groups(doc.blocks).map { render(it) }
        val sb = StringBuilder()
        var prev = -2 // the original piece written last, or -2
        var gi = 0
        while (gi < made.size) {
            val k = pool[made[gi]]?.firstOrNull { k ->
                val r = pieceRenders[k]
                gi + r.size <= made.size && r.indices.all { made[gi + it] == r[it] }
            }
            val s: String
            if (k != null) {
                pool[made[gi]]!!.remove(k)
                s = pieces[k].source
                gi += pieceRenders[k].size
            } else { s = made[gi]; gi++ }
            if (s.isBlank()) continue
            // neighbours that were neighbours in the original keep the lines between them
            if (sb.isNotEmpty()) sb.append(if (k != null && k == prev + 1) pieces[k].before else "\n\n")
            sb.append(s)
            prev = k ?: -2
        }
        return sb.toString()
    }

    /** Relative column widths from the length of the text in them, so a long notes column gets more room. */
    fun widths(rows: List<List<String>>, cols: Int): List<Float> = (0 until cols).map { c ->
        val longest = rows.maxOfOrNull { it.getOrElse(c) { "" }.length } ?: 0
        longest.coerceIn(4, 40).toFloat()
    }

    // ------------------------------------------------------------------ writing

    /** Blocks the way they are written: a run of list paragraphs is one list, the rest one each. */
    private fun groups(bs: List<Block>): List<List<Block>> {
        val out = ArrayList<List<Block>>()
        var i = 0
        while (i < bs.size) {
            val b = bs[i]
            if (b is ParaData && b.list != ListKind.NONE) {
                var j = i
                while (j < bs.size && (bs[j] as? ParaData)?.list.let { it != null && it != ListKind.NONE }) j++
                out.add(bs.subList(i, j))
                i = j
            } else { out.add(listOf(b)); i++ }
        }
        return out
    }

    private fun render(g: List<Block>): String {
        val first = g.firstOrNull() ?: return ""
        if (first is TableData) return table(first)
        val p = first as ParaData
        if (p.list != ListKind.NONE) return list(g.map { it as ParaData })
        return para(p)
    }

    private fun isCode(r: RunData) = r.picture == null && isMono(r.look.font) && r.look.highlight == CODE_BG

    private fun textRuns(runs: List<RunData>): List<RunData> {
        val out = ArrayList<RunData>()
        for (r in runs) {
            if (r.picture != null || r.text.isEmpty()) continue
            val last = out.lastOrNull()
            if (last != null && same(last, r)) out[out.size - 1] = last.copy(text = last.text + r.text) else out.add(r)
        }
        return out
    }

    private fun same(a: RunData, b: RunData) = a.link == b.link && a.look.bold == b.look.bold && a.look.italic == b.look.italic &&
        a.look.strike == b.look.strike && isMono(a.look.font) == isMono(b.look.font) && (a.look.highlight == CODE_BG) == (b.look.highlight == CODE_BG)

    private fun fence(code: String, indent: String = ""): String {
        var f = "```"
        while (code.contains(f)) f += "`"
        return (listOf(f) + code.split('\n') + f).joinToString("\n") { if (it.isEmpty()) it else indent + it }
    }

    private fun para(p: ParaData): String {
        val runs = textRuns(p.runs)
        if (runs.isEmpty()) return ""
        val text = runs.joinToString("") { it.text }
        if (p.kind == ParaKind.NORMAL && runs.all { isCode(it) }) return fence(text)
        if (p.align == ParaAlign.CENTER && text.trim() == RULE) return "* * *"
        // headings are bold by their style: bold in them is not written
        val body = inline(if (p.kind == ParaKind.NORMAL) runs else runs.map { it.copy(look = it.look.copy(bold = false)) })
        return when (p.kind) {
            ParaKind.TITLE, ParaKind.H1 -> "# " + body.replace("\n", " ").trim()
            ParaKind.H2 -> "## " + body.replace("\n", " ").trim()
            ParaKind.H3 -> "### " + body.replace("\n", " ").trim()
            ParaKind.NORMAL -> lines(body, "")
        }
    }

    /** Lines of a paragraph body: hard breaks as "\" at the line end, starts that would read as markup escaped. */
    private fun lines(body: String, pad: String): String =
        body.split('\n').mapIndexed { k, l -> (if (k > 0) pad else "") + escapeStart(l.trim()) }.joinToString("\\\n")

    private val LINE_START = Regex("^([#>+=-]|\\d{1,9}[.)])(\\s|$)")
    private fun escapeStart(l: String): String {
        val m = LINE_START.find(l) ?: return l
        val mark = m.groupValues[1]
        return if (mark[0].isDigit()) mark.dropLast(1) + "\\" + l.substring(mark.length - 1) else "\\" + l
    }

    private fun list(items: List<ParaData>): String {
        val out = ArrayList<String>()
        val counters = IntArray(12)
        val widths = IntArray(12)
        for (it in items) {
            val lv = it.listLevel.coerceIn(1, 10)
            val indent = (1 until lv).sumOf { k -> widths[k].takeIf { w -> w > 0 } ?: 2 }
            for (k in lv + 1..11) { counters[k] = 0; widths[k] = 0 }
            val marker = if (it.list == ListKind.NUMBER) "${++counters[lv]}. " else "- "
            widths[lv] = marker.length
            val pad = " ".repeat(indent + marker.length)
            val sb = StringBuilder(" ".repeat(indent)).append(marker)
            // the item's text, with any code blocks in it written as fences under the item
            val runs = textRuns(it.runs)
            var i = 0
            var firstPart = true
            while (i < runs.size) {
                var j = i
                val code = isCode(runs[i])
                while (j < runs.size && isCode(runs[j]) == code) j++
                val part = runs.subList(i, j)
                if (code) {
                    sb.append("\n\n").append(fence(part.joinToString("") { r -> r.text }.trim('\n'), pad))
                } else {
                    var body = inline(part).trim('\n')
                    if (firstPart) {
                        if (body.startsWith("☐ ")) body = "[ ] " + body.substring(2)
                        else if (body.startsWith("☑ ")) body = "[x] " + body.substring(2)
                    } else sb.append("\n\n").append(pad)
                    sb.append(lines(body, pad))
                }
                firstPart = false
                i = j
            }
            out.add(sb.toString().trimEnd())
        }
        return out.joinToString("\n")
    }

    private fun table(t: TableData): String {
        val cols = maxOf(t.cols, 1)
        if (t.rows.isEmpty()) return ""
        val headerBold = t.rows[0].isNotEmpty() && t.rows[0].all { (_, cell) ->
            cell.blocks.all { b -> b !is ParaData || textRuns(b.runs).all { r -> r.look.bold } }
        } && t.rows[0].any { (_, cell) -> cell.blocks.any { b -> b is ParaData && b.text.isNotBlank() } }
        val grid = t.rows.mapIndexed { r, row ->
            val a = Array(cols) { "" }
            for ((c, cell) in row) if (c < cols) a[c] = cellText(cell, r == 0 && headerBold)
            a
        }
        val out = ArrayList<String>()
        out.add("| " + grid[0].joinToString(" | ") + " |")
        out.add("|" + " --- |".repeat(cols))
        for (r in 1 until grid.size) out.add("| " + grid[r].joinToString(" | ") + " |")
        return out.joinToString("\n")
    }

    private fun cellText(cell: TableCellData, unbold: Boolean): String = cell.blocks.filterIsInstance<ParaData>().joinToString(" ") { p ->
        val runs = textRuns(p.runs).map { if (unbold) it.copy(look = it.look.copy(bold = false)) else it }
        inline(runs).replace("\n", " ").replace("|", "\\|").trim()
    }.trim()

    private val URL_ONLY = Regex("^(https?|ftp)://\\S+$")

    /** Runs as inline Markdown: links, code, bold / italic / strike. */
    private fun inline(runs0: List<RunData>): String {
        val runs = textRuns(runs0)
        val sb = StringBuilder()
        var i = 0
        while (i < runs.size) {
            val link = runs[i].link
            var j = i
            while (j < runs.size && runs[j].link == link) j++
            val part = runs.subList(i, j)
            if (link == null) part.forEach { sb.append(styled(it)) }
            else {
                val txt = part.joinToString("") { it.text }
                if (txt == link && URL_ONLY.matches(link)) sb.append('<').append(link).append('>')
                else sb.append('[').append(part.joinToString("") { styled(it) }).append("](")
                    .append(link.replace(" ", "%20").replace("(", "%28").replace(")", "%29")).append(')')
            }
            i = j
        }
        return sb.toString()
    }

    private fun styled(r: RunData): String {
        if (isMono(r.look.font)) {
            val t = r.text.replace('\n', ' ')
            var longest = 0
            Regex("`+").findAll(t).forEach { longest = maxOf(longest, it.value.length) }
            val ticks = "`".repeat(longest + 1)
            val pad = if (t.startsWith('`') || t.endsWith('`') || (t.startsWith(' ') && t.endsWith(' ') && t.isNotBlank())) " " else ""
            return ticks + pad + t + pad + ticks
        }
        val t = escape(r.text)
        // italic as _x_, or *x* when the text has underscores of its own (snake_case)
        val it = if (r.text.contains('_')) "*" else "_"
        val open = (if (r.look.bold) "**" else "") + (if (r.look.italic) it else "") + (if (r.look.strike) "~~" else "")
        if (open.isEmpty()) return t
        val core = t.trim()
        if (core.isEmpty()) return t
        val lead = t.substring(0, t.indexOf(core))
        val trail = t.substring(lead.length + core.length)
        return lead + open + core + open.reversed() + trail
    }

    private val IMAGE = Regex("!\\[[^\\]\\n]*]\\([^)\\n]*\\)")
    private val HTML_TAG = Regex("</?[A-Za-z][A-Za-z0-9-]*(\\s[^<>\\n]*)?/?>|<!--.*?-->")
    private val ENTITY = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[A-Za-z][A-Za-z0-9]{1,31});")

    /** Plain text made safe: characters that would start markup get a backslash; pictures and HTML tags stay as they are. */
    private fun escape(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '!' || c == '<') {
                val m = (if (c == '!') IMAGE else HTML_TAG).matchAt(s, i)
                if (m != null) { sb.append(m.value); i += m.value.length; continue }
            }
            when (c) {
                '\\', '*', '`', '[', ']' -> sb.append('\\').append(c)
                '_' -> if (s.getOrNull(i - 1)?.isLetterOrDigit() == true && s.getOrNull(i + 1)?.isLetterOrDigit() == true) sb.append(c) else sb.append("\\_")
                '~' -> if (s.getOrNull(i + 1) == '~' || s.getOrNull(i - 1) == '~') sb.append("\\~") else sb.append(c)
                '&' -> if (ENTITY.matchAt(s, i) != null) sb.append("&amp;") else sb.append(c)
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ reading

    /** One piece of the source: the blocks it makes and its original text. */
    class Piece(val blocks: List<Block>, val source: String, val before: String)

    private class Span(val blocks: List<Block>, val start: Int, val end: Int)

    private val FENCE = Regex("^( *)(`{3,}|~{3,})(.*)$")
    private val ATX = Regex("^ {0,3}(#{1,6})(?:[ \\t]+(.*?))?(?:[ \\t]+#+)?[ \\t]*$")
    private val HR = Regex("^ {0,3}([-*_])(?:[ \\t]*\\1){2,}[ \\t]*$")
    private val QUOTE = Regex("^ {0,3}> ?(.*)$")
    private val ITEM = Regex("^( *)([-*+]|\\d{1,9}[.)])( +(.*))?$")
    private val DELIM = Regex("^ *\\|? *:?-+:? *(\\| *:?-+:? *)*\\|? *$")
    private val HTML_START = Regex("^ {0,3}<(/?[A-Za-z][A-Za-z0-9-]*[\\s/>]|/?[A-Za-z][A-Za-z0-9-]*$|!--|!\\[CDATA\\[|\\?)")
    private val DEF = Regex("^ {0,3}\\[([^\\]]+)]:\\s*(\\S+)(\\s.*)?$")
    private val SETEXT1 = Regex("^ {0,3}=+[ \\t]*$")
    private val SETEXT2 = Regex("^ {0,3}-+[ \\t]*$")
    private const val PUNCT = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

    private fun norm(label: String) = label.trim().replace(Regex("\\s+"), " ").lowercase()

    private fun indentOf(l: String) = l.length - l.trimStart(' ').length

    private class Reader(text: String) {
        val orig = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val lines = orig.map { expandTabs(it) }
        val defs = HashMap<String, String>()

        init {
            for (l in lines) DEF.matchEntire(l)?.let { m -> defs.putIfAbsent(norm(m.groupValues[1]), m.groupValues[2].removeSurrounding("<", ">")) }
        }

        fun pieces(): List<Piece> {
            val spans = parse(lines, top = true)
            val out = ArrayList<Piece>()
            var k = 0
            while (k < spans.size) {
                // neighbouring lists make one list in the model: one piece, with the lines between
                var e = k
                while (e + 1 < spans.size && isList(spans[e]) && isList(spans[e + 1])) e++
                val blocks = (k..e).flatMap { spans[it].blocks }
                val prevEnd = if (k > 0) spans[k - 1].end else spans[k].start
                val before = "\n" + orig.subList(prevEnd, spans[k].start).joinToString("") { it + "\n" }
                out.add(Piece(blocks, orig.subList(spans[k].start, spans[e].end).joinToString("\n"), before))
                k = e + 1
            }
            return out
        }

        private fun isList(s: Span) = s.blocks.isNotEmpty() && s.blocks.all { it is ParaData && it.list != ListKind.NONE }

        private fun code(text: String) = ParaData(listOf(RunData(text.ifEmpty { " " }, CODE_LOOK)))

        private fun interrupts(l: String): Boolean =
            FENCE.matches(l) && indentOf(l) < 4 || ATX.matches(l) || HR.matches(l) || QUOTE.matches(l) || HTML_START.containsMatchIn(l) ||
                ITEM.matchEntire(l)?.let { m -> indentOf(l) < 4 && m.groupValues[4].isNotBlank() && (!m.groupValues[2][0].isDigit() || m.groupValues[2].dropLast(1) == "1") } == true

        fun parse(ls: List<String>, top: Boolean): List<Span> {
            val out = ArrayList<Span>()
            var i = 0
            while (i < ls.size) {
                val l = ls[i]
                if (l.isBlank()) { i++; continue }
                val start = i
                var blocks: List<Block>

                val fence = FENCE.matchEntire(l)?.takeIf { it.groupValues[1].length < 4 && !(it.groupValues[2][0] == '`' && it.groupValues[3].contains('`')) }
                val atx = ATX.matchEntire(l)
                when {
                    top && i == 0 && l.trimEnd() == "---" && ls.drop(1).any { it.trimEnd() == "---" || it.trimEnd() == "..." } -> {
                        // YAML front matter
                        var j = 1
                        while (ls[j].trimEnd() != "---" && ls[j].trimEnd() != "...") j++
                        blocks = listOf(code(ls.subList(0, j + 1).joinToString("\n")))
                        i = j + 1
                    }
                    fence != null -> {
                        val (body, next) = fenced(ls, i, fence)
                        blocks = listOf(code(body))
                        i = next
                    }
                    atx != null -> {
                        val lv = atx.groupValues[1].length
                        val kind = when (lv) { 1 -> ParaKind.H1; 2 -> ParaKind.H2; else -> ParaKind.H3 }
                        blocks = listOf(ParaData(inline(atx.groupValues[2].trim()), kind))
                        i++
                    }
                    HR.matches(l) -> { blocks = listOf(ParaData(listOf(RunData(RULE)), align = ParaAlign.CENTER)); i++ }
                    QUOTE.matches(l) -> {
                        val inner = ArrayList<String>()
                        while (i < ls.size && ls[i].isNotBlank()) {
                            val q = QUOTE.matchEntire(ls[i])
                            if (q != null) inner.add(q.groupValues[1])
                            else if (inner.isNotEmpty() && !interrupts(ls[i])) inner.add(ls[i])
                            else break
                            i++
                        }
                        blocks = parse(inner, top = false).flatMap { it.blocks }.map { italic(it) }
                    }
                    l.contains('|') && i + 1 < ls.size && DELIM.matches(ls[i + 1]) && ls[i + 1].contains('-') &&
                        (ls[i + 1].contains('|') || cells(l).size == 1) -> {
                        val header = cells(l)
                        val rows = ArrayList<List<String>>()
                        rows.add(header)
                        i += 2
                        while (i < ls.size && ls[i].isNotBlank() && ls[i].contains('|') && !interrupts(ls[i])) { rows.add(cells(ls[i])); i++ }
                        val cols = header.size
                        val data = rows.mapIndexed { r, row ->
                            (0 until cols).map { c ->
                                val t = row.getOrElse(c) { "" }
                                c to TableCellData(listOf(ParaData(inline(t, if (r == 0) TextLook(bold = true) else TextLook()))))
                            }
                        }
                        blocks = listOf(TableData(data, cols, widths(rows, cols)))
                    }
                    ITEM.matchEntire(l) != null && !HR.matches(l) && indentOf(l) < 4 -> {
                        val (items, next) = list(ls, i)
                        blocks = items
                        i = next
                    }
                    HTML_START.containsMatchIn(l) -> {
                        val comment = l.trimStart().startsWith("<!--")
                        var j = i
                        if (comment) { while (j < ls.size && !ls[j].contains("-->")) j++; j = minOf(j + 1, ls.size) }
                        else while (j < ls.size && ls[j].isNotBlank()) j++
                        blocks = listOf(code(ls.subList(i, j).joinToString("\n")))
                        i = j
                    }
                    DEF.matches(l) -> {
                        var j = i
                        while (j < ls.size && DEF.matches(ls[j])) j++
                        blocks = listOf(code(ls.subList(i, j).joinToString("\n")))
                        i = j
                    }
                    indentOf(l) >= 4 -> {
                        var j = i
                        while (j < ls.size && (ls[j].isBlank() || indentOf(ls[j]) >= 4)) j++
                        while (j > i && ls[j - 1].isBlank()) j--
                        blocks = listOf(code(ls.subList(i, j).joinToString("\n") { it.drop(4) }))
                        i = j
                    }
                    else -> {
                        val para = ArrayList<String>()
                        var kind = ParaKind.NORMAL
                        para.add(l)
                        i++
                        while (i < ls.size && ls[i].isNotBlank()) {
                            if (SETEXT1.matches(ls[i])) { kind = ParaKind.H1; i++; break }
                            if (SETEXT2.matches(ls[i])) { kind = ParaKind.H2; i++; break }
                            if (interrupts(ls[i])) break
                            para.add(ls[i]); i++
                        }
                        val text = joinLines(para)
                        blocks = listOf(ParaData(inline(if (kind == ParaKind.NORMAL) text else text.replace('\n', ' ')), kind))
                    }
                }
                var end = i
                while (end > start + 1 && ls[end - 1].isBlank()) end--
                out.add(Span(blocks, start, end))
            }
            return out
        }

        /** The body of a fenced code block starting at line [i], and the line after it. */
        private fun fenced(ls: List<String>, i: Int, m: MatchResult): Pair<String, Int> {
            val indent = m.groupValues[1].length
            val mark = m.groupValues[2]
            val close = Regex("^ *" + Regex.escape(mark[0].toString()) + "{${mark.length},}[ \\t]*$")
            var j = i + 1
            val body = ArrayList<String>()
            while (j < ls.size && !close.matches(ls[j])) {
                val s = ls[j]
                body.add(s.drop(minOf(indent, indentOf(s))))
                j++
            }
            return body.joinToString("\n") to minOf(j + 1, ls.size)
        }

        /** A list starting at line [i0]: one paragraph per item, the level from the indent. */
        private fun list(ls: List<String>, i0: Int): Pair<List<Block>, Int> {
            val items = ArrayList<ParaData>()
            val stack = ArrayList<Int>()
            var parts = ArrayList<Pair<String, Boolean>>() // text, isCode
            var text = ArrayList<String>()
            var kind = ListKind.BULLET
            var level = 1
            var col = 0
            var open = false

            fun endText() {
                if (text.isNotEmpty()) { parts.add(joinLines(text) to false); text = ArrayList() }
            }
            fun finish() {
                if (!open) return
                endText()
                val runs = ArrayList<RunData>()
                for ((k, p) in parts.withIndex()) {
                    if (k > 0) runs.add(RunData("\n"))
                    if (p.second) runs.add(RunData(p.first.ifEmpty { " " }, CODE_LOOK))
                    else {
                        var t = p.first
                        if (k == 0) { if (t.startsWith("[ ] ")) t = "☐ " + t.substring(4) else if (t.startsWith("[x] ", true)) t = "☑ " + t.substring(4) }
                        runs.addAll(inline(t))
                    }
                }
                items.add(ParaData(runs, list = kind, listLevel = level.coerceAtMost(10)))
                parts = ArrayList()
                open = false
            }

            var i = i0
            var blank = false
            while (i < ls.size) {
                val l = ls[i]
                if (l.isBlank()) { blank = true; i++; continue }
                val m = ITEM.matchEntire(l)
                val ind = indentOf(l)
                if (m != null && !HR.matches(l) && (stack.isEmpty() || ind < stack.last() + 4)) {
                    if (stack.isEmpty() && ind >= 4) break
                    finish()
                    while (stack.isNotEmpty() && ind < stack.last()) stack.removeAt(stack.size - 1)
                    level = stack.size + 1
                    val marker = m.groupValues[2]
                    val sp = m.groupValues[3].length - m.groupValues[4].length
                    val gap = if (m.groupValues[4].isEmpty() || sp > 4) 1 else sp
                    col = ind + marker.length + gap
                    stack.add(col)
                    kind = if (marker[0].isDigit()) ListKind.NUMBER else ListKind.BULLET
                    text.add(m.groupValues[4])
                    open = true
                    blank = false
                    i++
                    continue
                }
                if (!open) break
                val f = FENCE.matchEntire(l)
                if (f != null && ind >= minOf(col, 4).coerceAtLeast(if (blank) 1 else 0) && ind < col + 4) {
                    endText()
                    val (body, next) = fenced(ls, i, f)
                    parts.add(body to true)
                    i = next
                    blank = false
                    continue
                }
                if (blank) {
                    if (ind >= col) { endText(); text.add(l); blank = false; i++; continue }
                    break
                }
                if (ind >= col || !interrupts(l)) { text.add(l); i++; continue }
                break
            }
            finish()
            // leave the blank lines after the list to the caller
            var end = i
            while (end > i0 && ls[end - 1].isBlank()) end--
            return items to end
        }

        private fun cells(l: String): List<String> {
            var s = l.trim()
            if (s.startsWith('|')) s = s.substring(1)
            if (s.endsWith('|') && !s.endsWith("\\|")) s = s.dropLast(1)
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var i = 0
            while (i < s.length) {
                if (s[i] == '\\' && s.getOrNull(i + 1) == '|') { sb.append('|'); i += 2; continue }
                if (s[i] == '|') { out.add(sb.toString().trim()); sb.clear() } else sb.append(s[i])
                i++
            }
            out.add(sb.toString().trim())
            return out
        }

        private fun italic(b: Block): Block = if (b is ParaData) b.copy(runs = b.runs.map { if (isCode(it)) it else it.copy(look = it.look.copy(italic = true)) }) else b

        // -------------------------------------------------------------- inline

        fun inline(s: String, look: TextLook = TextLook()): List<RunData> {
            val out = ArrayList<RunData>()
            parseInline(s, look, null, out)
            // neighbours with the same look become one run
            val merged = ArrayList<RunData>()
            for (r in out) {
                val last = merged.lastOrNull()
                if (last != null && last.look == r.look && last.link == r.link) merged[merged.size - 1] = last.copy(text = last.text + r.text) else merged.add(r)
            }
            return merged
        }

        private fun parseInline(s: String, look: TextLook, link: String?, out: MutableList<RunData>) {
            val buf = StringBuilder()
            fun flush() { if (buf.isNotEmpty()) { out.add(RunData(buf.toString(), look, link)); buf.clear() } }
            var i = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '\\' && i + 1 < s.length && s[i + 1] in PUNCT -> { buf.append(s[i + 1]); i += 2 }
                    c == '`' -> {
                        val n = runLen(s, i, '`')
                        val close = findTicks(s, i + n, n)
                        if (close < 0) { buf.append(s, i, i + n); i += n }
                        else {
                            flush()
                            var code = s.substring(i + n, close).replace('\n', ' ')
                            if (code.length >= 2 && code.startsWith(' ') && code.endsWith(' ') && code.isNotBlank()) code = code.substring(1, code.length - 1)
                            out.add(RunData(code, look.copy(font = MONO), link))
                            i = close + n
                        }
                    }
                    c == '!' && s.getOrNull(i + 1) == '[' -> {
                        val m = IMAGE.matchAt(s, i)
                        if (m != null) { buf.append(m.value); i += m.value.length } else { buf.append(c); i++ }
                    }
                    c == '[' && link == null -> {
                        val r = linkAt(s, i)
                        if (r != null) { flush(); parseInline(r.first, look, r.second, out); i = r.third } else { buf.append(c); i++ }
                    }
                    c == '<' -> {
                        val auto = AUTOLINK.matchAt(s, i)
                        val tag = if (auto == null) HTML_TAG.matchAt(s, i) else null
                        when {
                            auto != null -> {
                                flush()
                                val t = auto.groupValues[1]
                                out.add(RunData(t, look, if (t.contains("://")) t else "mailto:$t"))
                                i += auto.value.length
                            }
                            tag != null -> { buf.append(tag.value); i += tag.value.length }
                            else -> { buf.append(c); i++ }
                        }
                    }
                    c == '&' -> {
                        val m = ENTITY.matchAt(s, i)
                        val ch = m?.let { entity(it.groupValues[1]) }
                        if (m != null && ch != null) { buf.append(ch); i += m.value.length } else { buf.append(c); i++ }
                    }
                    c == '*' || c == '_' || c == '~' -> {
                        val e = emphasis(s, i, look)
                        if (e != null) { flush(); parseInline(e.first, e.second, link, out); i = e.third }
                        else { val n = runLen(s, i, c); buf.append(s, i, i + n); i += n }
                    }
                    else -> { buf.append(c); i++ }
                }
            }
            flush()
        }

        private fun emphasis(s: String, i: Int, look: TextLook): Triple<String, TextLook, Int>? {
            val c = s[i]
            val len = runLen(s, i, c)
            val after = s.getOrNull(i + len)
            if (after == null || after.isWhitespace()) return null
            if (c == '~') {
                if (len != 2) return null
                val close = findClose(s, i + 2, c, 2) ?: return null
                return Triple(s.substring(i + 2, close), look.copy(strike = true), close + 2)
            }
            if (c == '_' && s.getOrNull(i - 1)?.isLetterOrDigit() == true) return null
            for (n in minOf(len, 3) downTo 1) {
                val close = findClose(s, i + n, c, n) ?: continue
                val lk = when (n) { 3 -> look.copy(bold = true, italic = true); 2 -> look.copy(bold = true); else -> look.copy(italic = true) }
                return Triple(s.substring(i + n, close), lk, close + n)
            }
            return null
        }

        private fun findClose(s: String, from: Int, c: Char, n: Int): Int? {
            var j = from
            while (j < s.length) {
                val ch = s[j]
                when {
                    ch == '\\' -> j += 2
                    ch == '`' -> {
                        val m = runLen(s, j, '`')
                        val e = findTicks(s, j + m, m)
                        j = if (e < 0) j + m else e + m
                    }
                    ch == c -> {
                        val m = runLen(s, j, c)
                        val ok = j > from && !s[j - 1].isWhitespace() && (m == n || m == 3) && m >= n &&
                            (c != '_' || s.getOrNull(j + m)?.isLetterOrDigit() != true)
                        if (ok) return j + m - n
                        j += m
                    }
                    else -> j++
                }
            }
            return null
        }

        /** [text](url), [text][label], [label]: the text, the address and where it ends. */
        private fun linkAt(s: String, i: Int): Triple<String, String, Int>? {
            var depth = 0
            var j = i
            var close = -1
            while (j < s.length) {
                when (s[j]) {
                    '\\' -> j++
                    '`' -> { val m = runLen(s, j, '`'); val e = findTicks(s, j + m, m); if (e >= 0) j = e + m - 1 else j += m - 1 }
                    '[' -> depth++
                    ']' -> { depth--; if (depth == 0) { close = j; break } }
                }
                j++
            }
            if (close < 0) return null
            val text = s.substring(i + 1, close)
            if (s.getOrNull(close + 1) == '(') {
                var d = 0
                var k = close + 1
                var end = -1
                while (k < s.length) {
                    when (s[k]) {
                        '\\' -> k++
                        '(' -> d++
                        ')' -> { d--; if (d == 0) { end = k; break } }
                    }
                    k++
                }
                if (end < 0) return null
                val inside = s.substring(close + 2, end).trim()
                val url = if (inside.startsWith('<')) inside.substringBefore('>').drop(1) else inside.split(Regex("\\s+"))[0]
                return Triple(text, url, end + 1)
            }
            if (s.getOrNull(close + 1) == '[') {
                val c2 = s.indexOf(']', close + 2)
                if (c2 > 0) {
                    val label = s.substring(close + 2, c2).ifEmpty { text }
                    defs[norm(label)]?.let { return Triple(text, it, c2 + 1) }
                }
            }
            if (text.startsWith('^')) return null
            defs[norm(text)]?.let { return Triple(text, it, close + 1) }
            return null
        }
    }

    private val AUTOLINK = Regex("<([A-Za-z][A-Za-z0-9+.-]{1,31}://[^\\s<>]*|[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*)>")

    private fun entity(name: String): String? = when {
        name.startsWith("#x") || name.startsWith("#X") -> name.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
        name.startsWith("#") -> name.substring(1).toIntOrNull()?.takeIf { it in 1..0x10FFFF }?.let { String(Character.toChars(it)) }
        else -> when (name) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
            "copy" -> "©"; "reg" -> "®"; "trade" -> "™"; "mdash" -> "—"; "ndash" -> "–"; "hellip" -> "…"; "deg" -> "°"
            else -> null
        }
    }

    private fun runLen(s: String, i: Int, c: Char): Int {
        var n = 0
        while (i + n < s.length && s[i + n] == c) n++
        return n
    }

    /** Where a run of exactly [n] backticks starts at or after [from], or -1. */
    private fun findTicks(s: String, from: Int, n: Int): Int {
        var j = from
        while (j < s.length) {
            if (s[j] == '`') {
                val m = runLen(s, j, '`')
                if (m == n) return j
                j += m
            } else j++
        }
        return -1
    }

    /** Lines of a paragraph joined: soft breaks become spaces, hard breaks (two spaces or "\" at the end) line breaks. */
    private fun joinLines(ls: List<String>): String {
        val sb = StringBuilder()
        for ((k, raw) in ls.withIndex()) {
            val l = raw.trimStart()
            if (k == ls.size - 1) { sb.append(l.trimEnd()); break }
            when {
                l.endsWith("  ") -> sb.append(l.trimEnd()).append('\n')
                l.endsWith("\\") && (l.length - l.trimEnd('\\').length) % 2 == 1 -> sb.append(l.dropLast(1)).append('\n')
                else -> sb.append(l.trimEnd()).append(' ')
            }
        }
        return sb.toString()
    }

    /** Tabs at the start of a line as spaces to the next multiple of 4 (for indents). */
    private fun expandTabs(l: String): String {
        if (!l.startsWith('\t') && !l.startsWith(" \t") && !l.startsWith("  \t") && !l.startsWith("   \t")) return l
        val sb = StringBuilder()
        var i = 0
        while (i < l.length && (l[i] == ' ' || l[i] == '\t')) {
            if (l[i] == '\t') { val n = 4 - sb.length % 4; repeat(n) { sb.append(' ') } } else sb.append(' ')
            i++
        }
        return sb.append(l, i, l.length).toString()
    }
}
