package org.odseditor.core.convert

import org.odseditor.core.ListKind
import org.odseditor.core.ParaAlign
import org.odseditor.core.ParaKind
import org.odseditor.core.TextLook

/**
 * reStructuredText (.rst) into the text model, to show it (it is edited as its source text): section titles (the first title
 * style found is Heading 1, the next Heading 2, the rest Heading 3), paragraphs, bullet and
 * numbered lists, literal blocks (after "::") and code directives as code, notes / warnings
 * with their label in bold, grid / simple / list / csv tables, field lists, definition lists,
 * line blocks, block quotes (in italics) and inline **bold**, *italic*, ``code`` and links.
 * Comments and directives the app cannot show (toctree, contents, raw, ...) are left out.
 */
object Rst {

    fun read(text: String): TextDocData = TextDocData(Reader(text).run { blocks(lines) }, 12f)

    private val CODE_LOOK = TextLook(font = Markdown.MONO, highlight = Markdown.CODE_BG)
    private const val ADORN = "=-`:'\"~^_*+#<>.!$%&(),/;?@[\\]{|}"
    private val BULLET = Regex("^([-*+•‣⁃])( +|$)(.*)$")
    private val ENUM = Regex("^(\\(?)(\\d+|#|[A-Za-z]|[ivxlcdmIVXLCDM]+)([.)])( +|$)(.*)$")
    private val DIRECTIVE = Regex("^\\.\\.\\s+([A-Za-z0-9_:+-]+)::\\s*(.*)$")
    private val TARGET = Regex("^\\.\\.\\s+_([^:]+|`[^`]+`):\\s*(.*)$")
    private val FIELD = Regex("^:([^:\\s][^:]*):(\\s+(.*))?$")
    private val GRID_BORDER = Regex("^\\+([-=]+\\+)+\\s*$")
    private val SIMPLE_BORDER = Regex("^=+( +=+)+\\s*$")
    private val OPTION = Regex("^:[A-Za-z0-9_-]+:.*$")

    private fun indentOf(l: String) = l.length - l.trimStart(' ').length

    private fun isAdorn(l: String): Boolean {
        val t = l.trimEnd()
        return t.length >= 2 && t[0] in ADORN && t.all { it == t[0] }
    }

    private fun code(text: String) = ParaData(listOf(RunData(text.ifEmpty { " " }, CODE_LOOK)))

    private class Reader(text: String) {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { l ->
            if (!l.contains('\t')) l else {
                val sb = StringBuilder()
                for (ch in l) if (ch == '\t') { val n = 8 - sb.length % 8; repeat(n) { sb.append(' ') } } else sb.append(ch)
                sb.toString()
            }
        }.map { it.trimEnd() }
        val targets = HashMap<String, String>()
        val titleStyles = ArrayList<String>()

        init {
            for (l in lines) TARGET.matchEntire(l.trim())?.let { m ->
                targets[m.groupValues[1].trim('`').lowercase()] = m.groupValues[2].trim()
            }
        }

        /** Lines from [i] that are blank or indented at least [min], until the first that is not. */
        fun indentedEnd(ls: List<String>, from: Int, min: Int): Int {
            var j = from
            while (j < ls.size && (ls[j].isBlank() || indentOf(ls[j]) >= min)) j++
            while (j > from && ls[j - 1].isBlank()) j--
            return j
        }

        /** [ls] from [a] to [b] with the common indent taken off. */
        fun dedent(ls: List<String>, a: Int, b: Int): List<String> {
            val part = ls.subList(a, b)
            val ind = part.filter { it.isNotBlank() }.minOfOrNull { indentOf(it) } ?: 0
            return part.map { if (it.isBlank()) "" else it.substring(ind) }
        }

        fun blocks(ls: List<String>): List<Block> {
            val out = ArrayList<Block>()
            var i = 0
            var literalNext = false
            while (i < ls.size) {
                val l = ls[i]
                if (l.isBlank()) { i++; continue }
                val ind = indentOf(l)
                val t = l.trim()

                // an indented block: literal (after "::") or a block quote
                if (ind > 0) {
                    val end = indentedEnd(ls, i, 1)
                    val body = dedent(ls, i, end)
                    if (literalNext) out.add(code(body.joinToString("\n")))
                    else out.addAll(blocks(body).map { italic(it) })
                    literalNext = false
                    i = end
                    continue
                }
                literalNext = false

                // titles: over- and underlined, or underlined
                if (isAdorn(l) && i + 2 < ls.size && ls[i + 1].isNotBlank() && ls[i + 2].trimEnd() == l.trimEnd() && !isAdorn(ls[i + 1])) {
                    out.add(title(ls[i + 1].trim(), "o" + l[0])); i += 3; continue
                }
                if (i + 1 < ls.size && isAdorn(ls[i + 1]) && !isAdorn(l) && ls[i + 1].trimEnd().length >= minOf(t.length, 4) &&
                    !GRID_BORDER.matches(ls[i + 1]) && !SIMPLE_BORDER.matches(ls[i + 1]) && (i + 2 >= ls.size || ls[i + 2].isBlank() || true)) {
                    out.add(title(t, "u" + ls[i + 1][0])); i += 2; continue
                }
                // a transition (rule)
                if (isAdorn(l) && t.length >= 4 && (i + 1 >= ls.size || ls[i + 1].isBlank())) {
                    out.add(ParaData(listOf(RunData(Markdown.RULE)), align = ParaAlign.CENTER)); i++; continue
                }
                if (GRID_BORDER.matches(l)) {
                    var j = i
                    while (j < ls.size && ls[j].isNotBlank() && (ls[j].startsWith('+') || ls[j].startsWith('|'))) j++
                    out.add(gridTable(ls.subList(i, j))); i = j; continue
                }
                if (SIMPLE_BORDER.matches(l)) {
                    val (table, next) = simpleTable(ls, i)
                    out.add(table); i = next; continue
                }
                if (t.startsWith("..") && (t == ".." || t.startsWith(".. "))) {
                    val end = indentedEnd(ls, i + 1, 1)
                    val dir = DIRECTIVE.matchEntire(t)
                    when {
                        dir != null -> out.addAll(directive(dir.groupValues[1].lowercase(), dir.groupValues[2], dedent(ls, i + 1, end)))
                        t.startsWith(".. [") -> {
                            // footnote / citation: shown as a paragraph
                            val body = listOf(t.substring(3)) + dedent(ls, i + 1, end)
                            out.add(ParaData(inline(joinLines(body))))
                        }
                        // targets and comments are not shown
                    }
                    i = end
                    continue
                }
                if (t.startsWith(">>>")) {
                    var j = i
                    while (j < ls.size && ls[j].isNotBlank()) j++
                    out.add(code(ls.subList(i, j).joinToString("\n"))); i = j; continue
                }
                if (t.startsWith("| ") || t == "|") {
                    val shown = ArrayList<String>()
                    var j = i
                    while (j < ls.size && ls[j].isNotBlank()) {
                        val s = ls[j]
                        if (s.startsWith("|")) shown.add(s.drop(1).removePrefix(" ")) else if (shown.isNotEmpty()) shown[shown.size - 1] += " " + s.trim()
                        j++
                    }
                    out.add(ParaData(inline(shown.joinToString("\n")))); i = j; continue
                }
                val bullet = BULLET.matchEntire(l)
                val enum = if (bullet == null) ENUM.matchEntire(l)?.takeIf { enumOk(it, ls, i) } else null
                if (bullet != null || enum != null) {
                    val (items, next) = list(ls, i)
                    out.addAll(items); i = next; continue
                }
                val field = FIELD.matchEntire(l)
                if (field != null) {
                    val end = indentedEnd(ls, i + 1, 1)
                    val body = listOf(field.groupValues[3]) + dedent(ls, i + 1, end)
                    out.add(ParaData(listOf(RunData(field.groupValues[1] + ": ", TextLook(bold = true))) + inline(joinLines(body.filter { it.isNotBlank() }))))
                    i = end
                    continue
                }
                // a paragraph; one line followed by an indented block is a definition list item
                var j = i
                val para = ArrayList<String>()
                while (j < ls.size && ls[j].isNotBlank() && indentOf(ls[j]) == 0) { para.add(ls[j]); j++ }
                if (para.size == 1 && j < ls.size && ls[j].isNotBlank() && indentOf(ls[j]) > 0) {
                    val end = indentedEnd(ls, j, 1)
                    val term = para[0].split(" : ")
                    out.add(ParaData(inline(term[0], TextLook(bold = true)) + (if (term.size > 1) inline("  (" + term.drop(1).joinToString(", ") + ")", TextLook(italic = true)) else emptyList())))
                    out.addAll(blocks(dedent(ls, j, end)))
                    i = end
                    continue
                }
                var text = joinLines(para)
                if (text.endsWith("::")) {
                    literalNext = true
                    text = when {
                        text == "::" -> ""
                        text.endsWith(" ::") -> text.dropLast(3)
                        else -> text.dropLast(1)
                    }
                }
                if (text.isNotEmpty()) out.add(ParaData(inline(text)))
                i = j
            }
            return out
        }

        /** "A." at the start of a sentence is a list only when the next line is not a plain continuation. */
        private fun enumOk(m: MatchResult, ls: List<String>, i: Int): Boolean {
            val v = m.groupValues[2]
            if (m.groupValues[1] == "(" && m.groupValues[3] != ")") return false
            if (m.groupValues[4].isEmpty() && m.groupValues[5].isEmpty()) return true
            if (v.length == 1 && v[0].isLetter() || v.all { it in "ivxlcdmIVXLCDM" }) {
                // letters and roman numerals: the next line must be blank, indented or another item
                val n = ls.getOrNull(i + 1) ?: return true
                return n.isBlank() || indentOf(n) > 0 || ENUM.matches(n)
            }
            return true
        }

        private fun title(text: String, style: String): ParaData {
            if (style !in titleStyles) titleStyles.add(style)
            val kind = when (titleStyles.indexOf(style)) { 0 -> ParaKind.H1; 1 -> ParaKind.H2; else -> ParaKind.H3 }
            return ParaData(inline(text), kind)
        }

        private fun list(ls: List<String>, i0: Int): Pair<List<Block>, Int> {
            val out = ArrayList<Block>()
            var i = i0
            while (i < ls.size) {
                val l = ls[i]
                if (l.isBlank()) {
                    var j = i
                    while (j < ls.size && ls[j].isBlank()) j++
                    if (j < ls.size && indentOf(ls[j]) == 0 && (BULLET.matches(ls[j]) || ENUM.matches(ls[j]))) { i = j; continue }
                    break
                }
                if (indentOf(l) != 0) break
                val b = BULLET.matchEntire(l)
                val e = if (b == null) ENUM.matchEntire(l) else null
                if (b == null && e == null) break
                val first = b?.groupValues?.get(3) ?: e!!.groupValues[5]
                val col = if (b != null) b.groupValues[1].length + b.groupValues[2].length.coerceAtLeast(1)
                    else e!!.groupValues.let { it[1].length + it[2].length + it[3].length + it[4].length.coerceAtLeast(1) }
                val end = indentedEnd(ls, i + 1, col.coerceAtLeast(1))
                val body = listOf(first) + ls.subList(i + 1, end).map { if (it.isBlank()) "" else it.substring(minOf(col, indentOf(it))) }
                val kind = if (b != null) ListKind.BULLET else ListKind.NUMBER
                out.addAll(item(blocks(body), kind))
                i = end
            }
            return out to i
        }

        /** The blocks of one list item as list paragraphs: the first is the item, nested lists go one level deeper, other paragraphs join the item. */
        private fun item(bs: List<Block>, kind: ListKind): List<Block> {
            val out = ArrayList<Block>()
            var head: ParaData? = null
            for (b in bs) when {
                b is ParaData && b.list != ListKind.NONE -> {
                    head?.let { out.add(it); head = null }
                    out.add(b.copy(listLevel = (b.listLevel + 1).coerceAtMost(10)))
                }
                b is ParaData && head == null && out.isEmpty() -> head = b.copy(kind = ParaKind.NORMAL, list = kind, listLevel = 1)
                b is ParaData && head != null -> head = head!!.copy(runs = head!!.runs + RunData("\n") + b.runs)
                b is ParaData -> out.add(b) // after a nested list: shown as a plain paragraph
                else -> { head?.let { out.add(it); head = null }; out.add(b) }
            }
            head?.let { out.add(it) }
            if (out.isEmpty()) out.add(ParaData(emptyList(), list = kind))
            return out
        }

        private fun directive(name: String, arg0: String, body0: List<String>): List<Block> {
            var k = 0
            // a long argument goes on over lines ending with "\"
            var arg = arg0
            while (arg.endsWith("\\") && k < body0.size) { arg = arg.dropLast(1).trimEnd() + " " + body0[k].trim(); k++ }
            val options = HashMap<String, String>()
            while (k < body0.size && OPTION.matches(body0[k].trim())) {
                val o = body0[k].trim()
                options[o.substring(1).substringBefore(':')] = o.substringAfter(':').substringAfter(':').trim()
                k++
            }
            val body = body0.drop(k).dropWhile { it.isBlank() }
            return when (name) {
                "code-block", "code", "sourcecode", "math", "parsed-literal", "literalinclude" ->
                    if (body.isEmpty()) (if (name == "literalinclude") listOf(ParaData(listOf(RunData("[file: $arg]", TextLook(italic = true))))) else emptyList())
                    else listOf(code(body.joinToString("\n")))
                "note", "warning", "tip", "important", "hint", "caution", "danger", "attention", "error", "seealso", "todo",
                "admonition", "versionadded", "versionchanged", "deprecated", "topic", "sidebar", "rubric" -> {
                    val label = when (name) {
                        "admonition", "topic", "sidebar", "rubric" -> arg
                        "seealso" -> "See also"
                        "versionadded" -> "New in version $arg"
                        "versionchanged" -> "Changed in version $arg"
                        "deprecated" -> "Deprecated since version $arg"
                        else -> name.replaceFirstChar { it.uppercase() }
                    }
                    val own = if (name in setOf("admonition", "topic", "sidebar", "rubric", "versionadded", "versionchanged", "deprecated")) "" else arg
                    val inner = blocks(if (own.isNotBlank()) listOf(own) + body else body)
                    val first = inner.firstOrNull() as? ParaData
                    val labelRun = RunData("$label: ", TextLook(bold = true))
                    if (first != null && first.list == ListKind.NONE && first.kind == ParaKind.NORMAL && first.runs.none { it.look.highlight == Markdown.CODE_BG })
                        listOf(first.copy(runs = listOf(labelRun) + first.runs)) + inner.drop(1)
                    else listOf(ParaData(listOf(labelRun.copy(text = label)))) + inner
                }
                "image", "figure" -> listOf(ParaData(listOf(RunData("[picture: $arg]", TextLook(italic = true))))) + blocks(body)
                "list-table" -> titleBlock(arg) + listOfNotNull(listTable(body, options, arg))
                "csv-table" -> titleBlock(arg) + listOfNotNull(csvTable(body, options, arg))
                "table" -> (if (arg.isNotBlank()) listOf(ParaData(inline(arg, TextLook(bold = true)))) else emptyList()) + blocks(body)
                "container", "class", "compound", "highlights", "epigraph", "pull-quote", "line-block", "centered" -> blocks(body)
                "toctree", "contents", "index", "raw", "include", "only", "highlight", "default-role", "role", "sectnum",
                "meta", "title", "header", "footer", "autosummary", "automodule", "autoclass", "autofunction", "currentmodule",
                "module", "tabularcolumns", "glossary", "ifconfig" -> emptyList()
                // Sphinx descriptions (py:function, c:type, ...): the signature in code font, then the text
                else -> if (name.contains(':') && arg.isNotBlank()) listOf(ParaData(listOf(RunData(arg.replace(Regex("\\\\\\s+"), " "), TextLook(font = Markdown.MONO, bold = true))))) + blocks(body)
                    else blocks(body)
            }
        }

        private fun titleBlock(caption: String) = if (caption.isBlank()) emptyList() else listOf(ParaData(inline(caption, TextLook(bold = true))))

        private fun table(rows: List<List<String>>, headerRows: Int, caption: String): Block? {
            if (rows.isEmpty()) return null
            val cols = rows.maxOf { it.size }.coerceAtLeast(1)
            val data = rows.mapIndexed { r, row ->
                (0 until cols).map { c ->
                    val txt = row.getOrElse(c) { "" }
                    val look = if (r < headerRows) TextLook(bold = true) else TextLook()
                    c to TableCellData(txt.split("\n\n").map { p -> ParaData(inline(p.replace('\n', ' ').trim(), look)) })
                }
            }
            return TableData(data, cols, Markdown.widths(rows, cols))
        }

        private fun listTable(body: List<String>, options: Map<String, String>, caption: String): Block? {
            val rows = ArrayList<MutableList<String>>()
            var rowIndent = -1
            for (l in body) {
                if (l.isBlank()) { rows.lastOrNull()?.let { r -> if (r.isNotEmpty()) r[r.size - 1] += "\n\n" }; continue }
                val ind = indentOf(l)
                val t = l.trim()
                val m = BULLET.matchEntire(t)
                if (m != null && (rowIndent < 0 || ind == rowIndent)) {
                    rowIndent = ind
                    rows.add(ArrayList())
                    val rest = m.groupValues[3]
                    val inner = BULLET.matchEntire(rest)
                    if (inner != null) rows.last().add(inner.groupValues[3])
                    else if (rest.isNotBlank()) rows.last().add(rest)
                } else if (m != null && rows.isNotEmpty()) rows.last().add(m.groupValues[3])
                else rows.lastOrNull()?.let { r -> if (r.isEmpty()) r.add(t) else r[r.size - 1] = (r[r.size - 1].trimEnd(' ') + " " + t).trimStart() }
            }
            return table(rows.map { r -> r.map { it.trim() } }, options["header-rows"]?.toIntOrNull() ?: 0, caption)
        }

        private fun csvTable(body: List<String>, options: Map<String, String>, caption: String): Block? {
            val rows = ArrayList<List<String>>()
            options["header"]?.let { rows.add(csv(it)) }
            val headerRows = if (options.containsKey("header")) 1 else options["header-rows"]?.toIntOrNull() ?: 0
            for (l in body) if (l.isNotBlank()) rows.add(csv(l.trim()))
            return table(rows, headerRows, caption)
        }

        private fun csv(l: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var q = false
            var i = 0
            while (i < l.length) {
                val c = l[i]
                when {
                    q && c == '"' && l.getOrNull(i + 1) == '"' -> { sb.append('"'); i++ }
                    c == '"' -> q = !q
                    !q && c == ',' -> { out.add(sb.toString().trim()); sb.clear() }
                    else -> sb.append(c)
                }
                i++
            }
            out.add(sb.toString().trim())
            return out
        }

        private fun gridTable(ls: List<String>): Block {
            val border = ls[0]
            val bounds = border.indices.filter { border[it] == '+' }
            val rows = ArrayList<List<String>>()
            var header = 0
            var cur = Array(bounds.size - 1) { StringBuilder() }
            var has = false
            for (l in ls.drop(1)) {
                if (l.startsWith('+')) {
                    if (has) rows.add(cur.map { it.toString().trim() })
                    if (l.contains('=')) header = rows.size
                    cur = Array(bounds.size - 1) { StringBuilder() }
                    has = false
                    continue
                }
                // split at the column lines that are there ('|'); a merged cell keeps its text in its first column
                var c = 0
                while (c < bounds.size - 1) {
                    var e = c + 1
                    while (e < bounds.size - 1 && (bounds[e] >= l.length || l[bounds[e]] != '|')) e++
                    val a = bounds[c] + 1
                    val b = minOf(bounds[e], l.length)
                    val piece = if (a < b) l.substring(a, b).trim() else ""
                    if (piece.isNotEmpty()) { if (cur[c].isNotEmpty()) cur[c].append(' '); cur[c].append(piece) }
                    else if (cur[c].isNotEmpty() && !cur[c].endsWith("\n\n")) cur[c].append("\n\n")
                    has = true
                    c = e
                }
            }
            if (has) rows.add(cur.map { it.toString().trim() })
            return table(rows, header, "")!!
        }

        private fun simpleTable(ls: List<String>, i0: Int): Pair<Block, Int> {
            val border = ls[i0]
            val starts = ArrayList<Int>()
            for (k in border.indices) if (border[k] == '=' && (k == 0 || border[k - 1] == ' ')) starts.add(k)
            val rows = ArrayList<MutableList<String>>()
            var header = 0
            var borders = 1
            var i = i0 + 1
            while (i < ls.size) {
                val l = ls[i]
                if (SIMPLE_BORDER.matches(l) || (l.isNotBlank() && l.trim().all { it == '=' })) {
                    borders++
                    i++
                    // a border followed by the end or a blank line closes the table; else it ends the header
                    if (i >= ls.size || ls[i].isBlank()) break
                    if (borders == 2) header = rows.size
                    continue
                }
                if (l.isBlank()) { i++; continue }
                val cells = starts.mapIndexed { k, s ->
                    val e = if (k + 1 < starts.size) starts[k + 1] else l.length
                    if (s < l.length) l.substring(s, minOf(e, l.length)).trim() else ""
                }
                if (cells[0].isEmpty() && rows.isNotEmpty()) {
                    for ((k, c) in cells.withIndex()) if (c.isNotEmpty()) rows.last()[k] = (rows.last()[k] + " " + c).trim()
                } else rows.add(cells.toMutableList())
                i++
            }
            return table(rows, header, "")!! to i
        }

        private fun italic(b: Block): Block = if (b is ParaData) b.copy(runs = b.runs.map { if (it.look.highlight == Markdown.CODE_BG) it else it.copy(look = it.look.copy(italic = true)) }) else b

        // -------------------------------------------------------------- inline

        private val URL = Regex("(https?|ftp)://[^\\s<>]*[^\\s<>.,;:!?)\\]'\"]")
        private val ROLE = Regex(":([A-Za-z0-9_:+-]+):`([^`]+)`")

        fun inline(s: String, look: TextLook = TextLook()): List<RunData> {
            val out = ArrayList<RunData>()
            parse(s, look, out)
            val merged = ArrayList<RunData>()
            for (r in out) {
                val last = merged.lastOrNull()
                if (last != null && last.look == r.look && last.link == r.link) merged[merged.size - 1] = last.copy(text = last.text + r.text) else merged.add(r)
            }
            return merged
        }

        private fun startOk(s: String, i: Int) = i == 0 || s[i - 1].isWhitespace() || s[i - 1] in "-:/'\"<([{"
        private fun endOk(s: String, j: Int) = j >= s.length || s[j].isWhitespace() || s[j] in "-.,:;!?\\/'\")]}>_"

        /** Where [mark] closes after [from] (not after a space), or -1. */
        private fun close(s: String, from: Int, mark: String): Int {
            var j = s.indexOf(mark, from)
            while (j >= 0) {
                if (j > from && !s[j - 1].isWhitespace() && s[j - 1] != '\\' && endOk(s, j + mark.length)) return j
                j = s.indexOf(mark, j + 1)
            }
            return -1
        }

        private fun parse(s: String, look: TextLook, out: MutableList<RunData>) {
            val buf = StringBuilder()
            fun flush() { if (buf.isNotEmpty()) { out.add(RunData(buf.toString(), look)); buf.clear() } }
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) { if (!s[i + 1].isWhitespace()) buf.append(s[i + 1]); i += 2; continue }
                if (startOk(s, i)) {
                    if (s.startsWith("``", i)) {
                        val e = close(s, i + 2, "``")
                        if (e > 0) { flush(); out.add(RunData(s.substring(i + 2, e), look.copy(font = Markdown.MONO))); i = e + 2; continue }
                    }
                    if (s.startsWith("**", i)) {
                        val e = close(s, i + 2, "**")
                        if (e > 0) { flush(); out.add(RunData(s.substring(i + 2, e), look.copy(bold = true))); i = e + 2; continue }
                    }
                    if (c == '*' && s.getOrNull(i + 1)?.isWhitespace() == false) {
                        val e = close(s, i + 1, "*")
                        if (e > 0) { flush(); out.add(RunData(s.substring(i + 1, e), look.copy(italic = true))); i = e + 1; continue }
                    }
                    if (c == ':') {
                        val m = ROLE.matchAt(s, i)
                        if (m != null) {
                            flush()
                            val role = m.groupValues[1].substringAfterLast(':')
                            var txt = m.groupValues[2]
                            val angle = Regex("^(.*?)\\s*<([^>]+)>$").find(txt)
                            if (angle != null) txt = angle.groupValues[1].ifBlank { angle.groupValues[2] }
                            val lk = when (role) {
                                "code", "literal", "math", "file", "samp", "command", "kbd", "envvar", "program", "option" -> look.copy(font = Markdown.MONO)
                                "strong" -> look.copy(bold = true)
                                "emphasis", "dfn", "title-reference", "t" -> look.copy(italic = true)
                                else -> if (role in setOf("func", "meth", "class", "mod", "attr", "data", "obj", "exc", "const")) look.copy(font = Markdown.MONO) else look
                            }
                            out.add(RunData(txt, lk))
                            i += m.value.length
                            continue
                        }
                    }
                    if (c == '`') {
                        val e = s.indexOf('`', i + 1)
                        if (e > i + 1) {
                            flush()
                            val inner = s.substring(i + 1, e)
                            var j = e + 1
                            val isRef = s.getOrNull(j) == '_'
                            if (isRef) { j++; if (s.getOrNull(j) == '_') j++ }
                            val angle = Regex("^(.*?)\\s*<([^>]+)>$").find(inner)
                            if (angle != null) {
                                val url = angle.groupValues[2]
                                out.add(RunData(angle.groupValues[1].ifBlank { url }, look, url.takeIf { it.contains("://") || it.startsWith("mailto:") }))
                            } else if (isRef) {
                                out.add(RunData(inner, look, targets[inner.lowercase()]?.takeIf { it.contains("://") }))
                            } else out.add(RunData(inner, look.copy(italic = true)))
                            i = j
                            continue
                        }
                    }
                    if (c == '|') {
                        val e = s.indexOf('|', i + 1)
                        if (e > i + 1 && !s[i + 1].isWhitespace() && !s[e - 1].isWhitespace()) {
                            flush(); out.add(RunData(s.substring(i + 1, e), look))
                            i = e + 1
                            if (s.getOrNull(i) == '_') { i++; if (s.getOrNull(i) == '_') i++ }
                            continue
                        }
                    }
                    if (c == '[') {
                        val m = Regex("\\[([0-9]+|#[A-Za-z0-9_-]*|\\*|[A-Za-z][A-Za-z0-9_.-]*)]_").matchAt(s, i)
                        if (m != null) { buf.append('[').append(m.groupValues[1]).append(']'); i += m.value.length; continue }
                    }
                    val url = URL.matchAt(s, i)
                    if (url != null) { flush(); out.add(RunData(url.value, look, url.value)); i += url.value.length; continue }
                    // word_ : a reference to a named target
                    val word = Regex("([A-Za-z0-9][A-Za-z0-9.-]*)__?(?![A-Za-z0-9])").matchAt(s, i)
                    if (word != null) {
                        val target = targets[word.groupValues[1].lowercase()]?.takeIf { it.contains("://") }
                        if (target != null) { flush(); out.add(RunData(word.groupValues[1], look, target)); i += word.value.length; continue }
                    }
                }
                buf.append(c)
                i++
            }
            flush()
        }
    }

    private fun joinLines(ls: List<String>) = ls.joinToString(" ") { it.trim() }.trim()
}
