package org.odseditor.pdf

/** The kinds of form field the Fill Form page shows. */
enum class FieldKind { TEXT, CHECK, RADIO, CHOICE, LIST, SIGNATURE, BUTTON }

/**
 * One field of a PDF form. [name] is its full name in the file (unique); [label] what to show
 * (the field's own description when it has one). [value]: the text, the chosen option, or for a
 * check box its "on" value ([options][0]) or "Off". [boxes] are where it shows: (page, box) pairs
 * in shown coordinates (a radio group has one per button).
 */
data class FormField(
    val name: String,
    val label: String,
    val kind: FieldKind,
    val value: String,
    val options: List<String> = emptyList(),
    /** What the options are called on screen, when the file names them (same order as [options]). */
    val optionLabels: List<String> = options,
    val boxes: List<Pair<Int, Box>> = emptyList(),
    val readOnly: Boolean = false,
    val multiline: Boolean = false,
    /** Longest text the field takes, 0 = no limit. */
    val maxLen: Int = 0,
    /** Check boxes and radio buttons: the "on" value of each of [boxes]. */
    val boxNames: List<String> = emptyList(),
) {
    val page: Int get() = boxes.firstOrNull()?.first ?: -1
    /** True for the kinds the app can fill in. */
    val fillable: Boolean get() = !readOnly && kind != FieldKind.SIGNATURE && kind != FieldKind.BUTTON

    /** Check boxes: the value for "ticked". */
    val onValue: String get() = options.firstOrNull() ?: "Yes"
    val checked: Boolean get() = kind == FieldKind.CHECK && value != "Off" && value.isNotEmpty()

    companion object { const val OFF = "Off" }
}

/** What can be undone: the overlays and the form values typed so far (field name -> value). */
data class Snapshot(val overlays: List<Overlay>, val form: Map<String, String>)

/** Undo / Redo of [Snapshot]s. Every change first calls [checkpoint] with the state before it. */
class History(private val limit: Int = 60) {
    private val undo = ArrayDeque<Snapshot>()
    private val redo = ArrayDeque<Snapshot>()

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun checkpoint(before: Snapshot) {
        if (undo.lastOrNull() == before) return
        undo.addLast(before)
        while (undo.size > limit) undo.removeFirst()
        redo.clear()
    }

    /** The state to go back to from [now], or null. */
    fun undo(now: Snapshot): Snapshot? {
        val s = undo.removeLastOrNull() ?: return null
        redo.addLast(now)
        return s
    }

    fun redo(now: Snapshot): Snapshot? {
        val s = redo.removeLastOrNull() ?: return null
        undo.addLast(now)
        return s
    }

    fun clear() { undo.clear(); redo.clear() }
}

/** A [Snapshot] as lines of text, for the recovery copy (kept when the app is closed with changes). */
object SnapshotText {
    private fun enc(s: String) = java.util.Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))
    private fun dec(s: String) = String(java.util.Base64.getDecoder().decode(s), Charsets.UTF_8)

    fun write(s: Snapshot): String {
        val sb = StringBuilder("pdfedit 1\n")
        for (o in s.overlays) when (o) {
            is TextBox -> {
                val t = o.style
                sb.append(listOf("T", o.page, o.box.x, o.box.y, o.box.w, o.box.h, enc(t.font), t.size, t.bold, t.italic, t.underline, t.color,
                    t.align.name, t.valign.name, t.fit.name, t.background ?: "", t.border ?: "", t.spacing, enc(o.text)).joinToString("|")).append('\n')
            }
            is Shape -> sb.append(listOf("S", o.page, o.kind.name, o.color, o.width, o.opacity, o.points.joinToString(",")).joinToString("|")).append('\n')
        }
        for ((k, v) in s.form) sb.append("F|").append(enc(k)).append('|').append(enc(v)).append('\n')
        return sb.toString()
    }

    fun read(text: String): Snapshot {
        val lines = text.lines()
        require(lines.firstOrNull() == "pdfedit 1") { "Not a saved PDF editing state" }
        val overlays = ArrayList<Overlay>()
        val form = LinkedHashMap<String, String>()
        for (line in lines.drop(1)) {
            if (line.isBlank()) continue
            val p = line.split('|')
            when (p[0]) {
                "T" -> overlays.add(TextBox(p[1].toInt(), Box(p[2].toFloat(), p[3].toFloat(), p[4].toFloat(), p[5].toFloat()), dec(p[18]),
                    TextStyle(dec(p[6]), p[7].toFloat(), p[8].toBoolean(), p[9].toBoolean(), p[10].toBoolean(), p[11].toInt(), HAlign.valueOf(p[12]),
                        VAlign.valueOf(p[13]), Fit.valueOf(p[14]), p[15].toIntOrNull(), p[16].toIntOrNull(), p[17].toFloat())))
                "S" -> overlays.add(Shape(p[1].toInt(), ShapeKind.valueOf(p[2]), if (p[6].isEmpty()) emptyList() else p[6].split(',').map { it.toFloat() },
                    p[3].toInt(), p[4].toFloat(), p[5].toFloat()))
                "F" -> form[dec(p[1])] = dec(p[2])
            }
        }
        return Snapshot(overlays, form)
    }
}
