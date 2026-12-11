package org.odseditor.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Editable
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatEditText
import org.odseditor.core.OdtDocument
import org.odseditor.core.OdtParagraph
import org.odseditor.core.ParaAlign
import org.odseditor.core.Runs
import org.odseditor.core.TextLook
import org.odseditor.core.TextRun

/** The scrolling page that holds a text document; two fingers pinch to zoom. */
class DocScrollView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : ScrollView(ctx, attrs) {
    var onZoom: ((Float) -> Unit)? = null
    private var factor = 1f
    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { factor = 1f; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            factor = (factor * d.scaleFactor).coerceIn(0.3f, 4f)
            val child = getChildAt(0) ?: return true
            child.pivotX = d.focusX; child.pivotY = d.focusY + scrollY
            child.scaleX = factor; child.scaleY = factor
            return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) {
            getChildAt(0)?.let { it.scaleX = 1f; it.scaleY = 1f }
            onZoom?.invoke(factor)
        }
    })

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.pointerCount >= 2) { scaler.onTouchEvent(ev); return true }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        scaler.onTouchEvent(ev)
        if (ev.pointerCount >= 2 || scaler.isInProgress) return true
        return super.onTouchEvent(ev)
    }
}

/**
 * Shows an .odt as a column of paragraphs. While editing, the tapped paragraph turns into an
 * edit box; leaving it (tapping another, a button, Save) writes it back to the document.
 */
class TextPane(private val a: MainActivity, private val scroll: DocScrollView, private val box: LinearLayout) {

    interface Host {
        val editing: Boolean
        fun documentChanged()
        fun toast(s: String)
    }

    private val host get() = a as Host
    lateinit var doc: OdtDocument
        private set

    private val density = a.resources.displayMetrics.density
    var zoom = 1f
        private set

    private class Holder(val p: OdtParagraph, val root: LinearLayout, val row: LinearLayout, var text: TextView)
    private val holders = ArrayList<Holder>()

    /** Index of the paragraph being edited, or -1. */
    var active = -1
        private set
    private var editor: ParaEdit? = null
    private var editorRuns: List<TextRun> = emptyList()

    var selectMode = false
        private set
    private var selA = -1
    private var selB = -1

    init {
        scroll.onZoom = { f -> setZoom(zoom * f) }
    }

    // ------------------------------------------------------------------ showing

    fun show(d: OdtDocument, keepPlace: Boolean = false) {
        doc = d
        if (!keepPlace) { active = -1; selA = -1; selB = -1; scroll.scrollTo(0, 0) }
        render()
    }

    private fun ptPx(pt: Float) = pt * 4f / 3f * density * zoom

    fun setZoom(z: Float) {
        val keep = active
        val off = editor?.selectionStart ?: 0
        commit()
        val frac = if (box.height > 0) scroll.scrollY.toFloat() / box.height else 0f
        zoom = z.coerceIn(0.5f, 3f)
        Session.textZoom = zoom
        render()
        box.post { scroll.scrollTo(0, (frac * box.height).toInt()) }
        if (keep >= 0 && host.editing) openEditor(keep, off)
        host.toast("Zoom ${(zoom * 100).toInt()}%")
    }

    /** Rebuilds every paragraph view (after changes that add or remove paragraphs, and Undo). */
    fun render() {
        editor = null
        active = -1
        box.removeAllViews()
        holders.clear()
        val pad = (14 * density).toInt()
        box.setPadding(pad, (10 * density).toInt(), pad, (40 * density).toInt())
        var lastPlace: String? = null
        val grids = HashMap<org.w3c.dom.Element, TableGridView>()
        val pageWidth = (if (scroll.width > 0) scroll.width else a.resources.displayMetrics.widthPixels) - 2 * pad
        for ((i, p) in doc.paragraphs.withIndex()) {
            val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            // text in a table goes into its cell of the table's grid
            val outer = p.cells.firstOrNull()
            val parent: ViewGroup = if (outer == null) box else {
                val grid = grids.getOrPut(outer.table) {
                    TableGridView(a, doc.tableShape(outer.table), density * zoom).also { g ->
                        g.fallbackWidth = pageWidth
                        val side = android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = true; addView(g) }
                        box.addView(side, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = (6 * density).toInt(); bottomMargin = (6 * density).toInt()
                        })
                    }
                }
                grid.cell(outer.row, outer.col) ?: box
            }
            // a table inside a table cell is shown as its cells' text with "Table2 B1" labels
            if (p.cells.size > 1) {
                root.setBackgroundColor(0xFFEEF2F7.toInt())
                val cell = p.place
                if (cell != lastPlace) root.addView(TextView(a).apply {
                    text = cell; setTextColor(0xFF7986CB.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setPadding((4 * density).toInt(), (2 * density).toInt(), 0, 0)
                })
            }
            lastPlace = p.place
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            if (p.listMark != null) {
                row.addView(TextView(a).apply {
                    text = p.listMark
                    gravity = Gravity.END
                    setTextColor(0xFF000000.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, ptPx(doc.paragraphLook(p).sizePt))
                    setPadding(0, 0, (6 * density * zoom).toInt(), 0)
                }, LinearLayout.LayoutParams((26 * density * zoom * p.listLevel).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val tv = display(p, i)
            row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            root.addView(row)
            parent.addView(root, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            holders.add(Holder(p, root, row, tv))
        }
        paintSelection()
    }

    /** How far down the page [v] is (it may sit inside a table cell). */
    private fun topInPage(v: View): Int {
        var y = 0
        var c: View? = v
        while (c != null && c !== box) { y += c.top; c = c.parent as? View }
        return y
    }

    private fun styleView(tv: TextView, p: OdtParagraph) {
        val look = doc.paragraphLook(p)
        tv.setTextColor(look.color?.let { 0xFF000000.toInt() or it } ?: 0xFF000000.toInt())
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, ptPx(look.sizePt))
        tv.typeface = typeface(look)
        tv.setLineSpacing(0f, 1.1f)
        tv.includeFontPadding = true
        val align = doc.paragraphAlign(p)
        tv.gravity = when (align) {
            ParaAlign.CENTER -> Gravity.CENTER_HORIZONTAL
            ParaAlign.END -> Gravity.END
            else -> Gravity.START
        }
        if (android.os.Build.VERSION.SDK_INT >= 26)
            tv.justificationMode = if (align == ParaAlign.JUSTIFY) Layout.JUSTIFICATION_MODE_INTER_WORD else Layout.JUSTIFICATION_MODE_NONE
        val top = if (p.headingLevel > 0) 10f else 3f
        tv.setPadding((4 * density).toInt(), (top * density * zoom).toInt(), (4 * density).toInt(), (3 * density * zoom).toInt())
    }

    private fun display(p: OdtParagraph, index: Int): TextView {
        val tv = TextView(a)
        styleView(tv, p)
        tv.setText(spannable(doc.runs(p), doc.paragraphLook(p)), TextView.BufferType.SPANNABLE)
        var downX = 0f; var downY = 0f
        tv.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y }; false }
        tv.setOnClickListener { tapped(index, tv.getOffsetForPosition(downX, downY)) }
        return tv
    }

    private fun tapped(index: Int, offset: Int) {
        if (selectMode) {
            if (selA < 0 || selB != selA) { selA = index; selB = index } else { selB = index }
            paintSelection()
            host.documentChanged()
            return
        }
        if (!host.editing) return
        openEditor(index, offset)
    }

    private fun paintSelection() {
        val lo = minOf(selA, selB); val hi = maxOf(selA, selB)
        holders.forEachIndexed { i, h ->
            h.row.setBackgroundColor(if (selectMode && selA >= 0 && i in lo..hi) 0xFFBBDEFB.toInt() else 0)
        }
    }

    // ------------------------------------------------------------------ spans

    private val typefaces = HashMap<String, Typeface>()

    private fun typeface(look: TextLook): Typeface {
        val n = (look.font ?: "").lowercase()
        val family = when {
            n.contains("mono") || n.contains("courier") || n.contains("consol") -> "monospace"
            (n.contains("serif") && !n.contains("sans")) || n.contains("times") || n.contains("georgia") || n.contains("cambria") -> "serif"
            else -> "sans-serif"
        }
        val style = (if (look.bold) Typeface.BOLD else 0) or (if (look.italic) Typeface.ITALIC else 0)
        return typefaces.getOrPut("$family|$style") { Typeface.create(family, style) }
    }

    /** Carries one run of the document: how it looks and where it came from. */
    inner class RunSpan(val run: TextRun) : MetricAffectingSpan() {
        override fun updateMeasureState(tp: TextPaint) {
            tp.textSize = ptPx(run.look.sizePt)
            tp.typeface = typeface(run.look)
        }
        override fun updateDrawState(tp: TextPaint) {
            updateMeasureState(tp)
            val link = run.linkId >= 0 && run.look.color == null
            tp.color = if (link) 0xFF1565C0.toInt() else 0xFF000000.toInt() or (run.look.color ?: 0)
            tp.isUnderlineText = run.look.underline || link
            tp.isStrikeThruText = run.look.strike
            run.look.highlight?.let { tp.bgColor = 0xFF000000.toInt() or it }
        }
    }

    /** A picture, field or note: drawn as a small grey label, kept as it was. */
    inner class ObjSpan(val run: TextRun) : ReplacementSpan() {
        private fun labelPaint(p: Paint) = Paint(p).apply { textSize = ptPx(run.look.sizePt) * 0.8f; color = 0xFF5C6BC0.toInt(); typeface = Typeface.DEFAULT }
        override fun getSize(p: Paint, t: CharSequence?, s: Int, e: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) { val m = p.fontMetricsInt; fm.ascent = m.ascent; fm.descent = m.descent; fm.top = m.top; fm.bottom = m.bottom }
            if (run.label.isEmpty()) return 0
            return (labelPaint(p).measureText(run.label) + 8 * density).toInt()
        }
        override fun draw(c: Canvas, t: CharSequence?, s: Int, e: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
            if (run.label.isEmpty()) return
            val lp = labelPaint(p)
            val w = lp.measureText(run.label) + 8 * density
            val bg = Paint().apply { color = 0xFFE8EAF6.toInt(); isAntiAlias = true }
            c.drawRoundRect(RectF(x + density, top + 2 * density, x + w - density, bottom - 2 * density), 4 * density, 4 * density, bg)
            c.drawText(run.label, x + 4 * density, y.toFloat(), lp)
        }
    }

    /** Marks a '\n' that is a line break inside the paragraph (not a new paragraph). */
    class BreakSpan

    private fun spannable(runs: List<TextRun>, base: TextLook): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        setRunSpans(sb, runs, base, append = true)
        return sb
    }

    /** Puts the spans for [runs] on [sb] (appending their text first when [append]). */
    private fun setRunSpans(sb: Editable, runs: List<TextRun>, base: TextLook, append: Boolean) {
        if (!append) {
            for (s in sb.getSpans(0, sb.length, RunSpan::class.java)) sb.removeSpan(s)
            for (s in sb.getSpans(0, sb.length, ObjSpan::class.java)) sb.removeSpan(s)
        }
        // all text first: a span set before more text is appended would stretch over it
        if (append) for (r in runs) sb.append(r.text)
        var pos = 0
        for ((i, r) in runs.withIndex()) {
            val start = pos
            pos += r.text.length
            if (r.isObject) {
                sb.setSpan(ObjSpan(r), start, pos, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                sb.setSpan(RunSpan(r), start, pos, if (i == 0) Spanned.SPAN_INCLUSIVE_INCLUSIVE else Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
                if (append) for (k in start until pos) if (r.text[k - start] == '\n') sb.setSpan(BreakSpan(), k, k + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        if (runs.isEmpty()) sb.setSpan(RunSpan(TextRun("", base)), 0, 0, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    }

    /** The edit box's text back as runs. Text typed outside any run gets the paragraph's look. */
    private fun runsOf(t: Spanned, base: TextLook): List<TextRun> {
        val out = ArrayList<TextRun>()
        val n = t.length
        fun runSpanAt(i: Int): RunSpan? = t.getSpans(i, i + 1, RunSpan::class.java)
            .filter { t.getSpanStart(it) <= i && t.getSpanEnd(it) > i }.minByOrNull { t.getSpanStart(it) }
        var i = 0
        while (i < n) {
            if (t[i] == TextRun.OBJ) {
                val o = t.getSpans(i, i + 1, ObjSpan::class.java).firstOrNull { t.getSpanStart(it) == i }
                if (o != null) out.add(o.run)
                i++; continue
            }
            val rs = runSpanAt(i)
            var j = i + 1
            while (j < n && t[j] != TextRun.OBJ && runSpanAt(j) === rs) j++
            val text = t.subSequence(i, j).toString()
            out.add(rs?.run?.copy(text = text, objectId = -1) ?: TextRun(text, base))
            i = j
        }
        if (out.isEmpty()) {
            // an empty paragraph keeps the look chosen for what will be typed
            t.getSpans(0, 0, RunSpan::class.java).firstOrNull()?.let { return listOf(it.run.copy(text = "")) }
        }
        return out
    }

    // ------------------------------------------------------------------ editing

    /** The edit box. Backspace at its start joins the paragraph to the one above. */
    inner class ParaEdit(ctx: Context) : AppCompatEditText(ctx) {
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            val ic = super.onCreateInputConnection(outAttrs) ?: return null
            return object : InputConnectionWrapper(ic, true) {
                override fun deleteSurroundingText(before: Int, after: Int): Boolean {
                    if (before > 0 && after == 0 && atStart()) { post { backspaceAtStart() }; return true }
                    return super.deleteSurroundingText(before, after)
                }
                override fun sendKeyEvent(event: KeyEvent): Boolean {
                    if (event.keyCode == KeyEvent.KEYCODE_DEL && atStart()) {
                        if (event.action == KeyEvent.ACTION_DOWN) post { backspaceAtStart() }
                        return true
                    }
                    return super.sendKeyEvent(event)
                }
            }
        }
        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            if (keyCode == KeyEvent.KEYCODE_DEL && atStart()) { backspaceAtStart(); return true }
            return super.onKeyDown(keyCode, event)
        }
        private fun atStart() = selectionStart == 0 && selectionEnd == 0
    }

    fun openEditor(index: Int, offset: Int, selEnd: Int = offset) {
        if (index == active && editor != null) { editor!!.setSelection(offset.coerceIn(0, editor!!.length()), selEnd.coerceIn(0, editor!!.length())); return }
        closeEditor()
        if (index !in holders.indices) return
        val h = holders[index]
        val p = h.p
        val base = doc.paragraphLook(p)
        editorRuns = Runs.merged(doc.runs(p))
        val ed = ParaEdit(a)
        styleView(ed, p)
        ed.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(0xFFFFFDE7.toInt()); setStroke((2 * density).toInt(), Ui.VIOLET); cornerRadius = 4 * density
        }
        ed.inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE or
            EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT
        ed.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        ed.isSingleLine = false
        ed.setHorizontallyScrolling(false)
        ed.maxLines = Int.MAX_VALUE
        ed.setText(spannable(editorRuns, base), TextView.BufferType.EDITABLE)
        ed.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable) {
                if (newParagraphs(s).isNotEmpty()) ed.post { splitAtNewlines() }
            }
        })
        val idx = h.row.indexOfChild(h.text)
        h.row.removeView(h.text)
        h.row.addView(ed, idx, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        h.text = ed
        editor = ed
        active = index
        ed.requestFocus()
        ed.setSelection(offset.coerceIn(0, ed.length()), selEnd.coerceIn(0, ed.length()))
        (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(ed, InputMethodManager.SHOW_IMPLICIT)
        host.documentChanged()
    }

    /** '\n' typed or pasted (not a line break that was in the file): positions of new paragraphs. */
    private fun newParagraphs(s: Spanned): List<Int> =
        s.indices.filter { s[it] == '\n' && s.getSpans(it, it + 1, BreakSpan::class.java).isEmpty() }

    /** Writes the edit box back into the document if it changed. */
    fun commit() {
        val ed = editor ?: return
        if (active !in holders.indices) return
        val p = holders[active].p
        val runs = Runs.merged(runsOf(ed.text!!, doc.paragraphLook(p)))
        if (runs != editorRuns) {
            doc.setRuns(p, runs)
            editorRuns = Runs.merged(doc.runs(p))
            host.documentChanged()
        }
    }

    /** Commits and turns the edit box back into plain text. */
    fun closeEditor() {
        val ed = editor ?: return
        commit()
        val i = active
        editor = null
        active = -1
        if (i !in holders.indices) return
        val h = holders[i]
        val tv = display(h.p, i)
        val idx = h.row.indexOfChild(ed)
        h.row.removeView(ed)
        h.row.addView(tv, idx, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        h.text = tv
        (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(ed.windowToken, 0)
    }

    private fun splitAtNewlines() {
        val ed = editor ?: return
        val i = active
        val t = ed.text ?: return
        val cuts = newParagraphs(t)
        if (cuts.isEmpty()) return
        val cursor = ed.selectionStart
        val p = holders[i].p
        val all = runsOf(t, doc.paragraphLook(p))
        // pieces between the new-paragraph marks; the marks themselves go
        val pieces = ArrayList<List<TextRun>>()
        var rest = all
        var done = 0
        for (c in cuts) {
            val (left, right) = Runs.split(rest, c - done)
            pieces.add(left)
            rest = Runs.split(right, 1).second
            done = c + 1
        }
        pieces.add(rest)
        editor = null // the views are rebuilt below
        doc.batch("New paragraph") {
            doc.setRuns(p, Runs.merged(pieces[0]))
            var cur = doc.paragraphOf(p.el) ?: p
            for (piece in pieces.drop(1)) cur = doc.insertAfter(cur, Runs.merged(piece))
        }
        val lastIndex = i + pieces.size - 1
        val off = (cursor - (cuts.last() + 1)).coerceAtLeast(0)
        render()
        host.documentChanged()
        openEditor(lastIndex, off)
    }

    private fun backspaceAtStart() {
        val ed = editor ?: return
        val i = active
        if (i <= 0) return
        val prev = holders[i - 1].p
        val cur = holders[i].p
        if (!doc.canJoin(prev, cur)) { host.toast("Text in a table cell cannot join the paragraph above"); return }
        val curRuns = Runs.merged(runsOf(ed.text!!, doc.paragraphLook(cur)))
        editor = null
        val at = doc.join(prev, cur, curRuns)
        render()
        host.documentChanged()
        openEditor(i - 1, at)
    }

    // ------------------------------------------------------------------ toolbar actions

    /** The paragraphs a Font / Paragraph change applies to: the selection, or the one being edited. */
    fun targets(): List<Int> = when {
        selectMode && selA >= 0 -> (minOf(selA, selB)..maxOf(selA, selB)).toList()
        active >= 0 -> listOf(active)
        else -> emptyList()
    }

    fun currentParagraph(): OdtParagraph? = targets().firstOrNull()?.let { holders.getOrNull(it)?.p }

    /** Look at the cursor (or of the selected paragraph), for the Font menu. */
    fun currentLook(): TextLook? {
        val ed = editor
        if (ed != null && active >= 0) {
            val t = ed.text!!
            val at = if (ed.selectionStart < ed.selectionEnd) ed.selectionStart else (ed.selectionStart - 1).coerceAtLeast(0)
            val runs = runsOf(t, doc.paragraphLook(holders[active].p))
            var pos = 0
            for (r in runs) { if (at < pos + r.text.length) return r.look; pos += r.text.length }
            return runs.lastOrNull()?.look ?: doc.paragraphLook(holders[active].p)
        }
        val p = currentParagraph() ?: return null
        return doc.runs(p).firstOrNull()?.look ?: doc.paragraphLook(p)
    }

    /** Font menu: the selected words, or the whole paragraph(s). */
    fun applyLook(label: String, change: (TextLook) -> TextLook): Boolean {
        val ed = editor
        if (ed != null && !selectMode) {
            val t = ed.text!!
            val p = holders[active].p
            val base = doc.paragraphLook(p)
            var s = ed.selectionStart; var e = ed.selectionEnd
            if (s == e) { s = 0; e = t.length }
            val runs = runsOf(t, base)
            val fresh = if (t.isEmpty()) listOf(TextRun("", change(runs.firstOrNull()?.look ?: base)))
                else Runs.restyle(runs, s, e, change)
            val ss = ed.selectionStart; val se = ed.selectionEnd
            if (t.isEmpty()) {
                for (sp in t.getSpans(0, 0, RunSpan::class.java)) t.removeSpan(sp)
                t.setSpan(RunSpan(fresh[0]), 0, 0, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
                host.toast("Applies to what you type next")
            } else setRunSpans(t, fresh, base, append = false)
            ed.setSelection(ss, se)
            ed.invalidate(); ed.requestLayout()
            commit()
            return true
        }
        val list = targets()
        if (list.isEmpty()) return false
        val keep = scroll.scrollY
        doc.batch(label) {
            for (i in list) {
                val p = holders[i].p
                doc.setRuns(p, Runs.merged(doc.runs(p).map { it.copy(look = change(it.look)) }))
            }
        }
        refreshKeepingPlace(keep)
        return true
    }

    private fun refreshKeepingPlace(keepScroll: Int = scroll.scrollY, reopen: Int = -1, offset: Int = 0) {
        render()
        scroll.post { scroll.scrollTo(0, keepScroll) }
        if (reopen >= 0) openEditor(reopen, offset)
        host.documentChanged()
    }

    fun setKind(kind: org.odseditor.core.ParaKind) {
        val list = targets(); if (list.isEmpty()) return
        val reopen = if (selectMode) -1 else active
        val off = editor?.selectionStart ?: 0
        commit(); editor = null
        val keep = scroll.scrollY
        doc.batch("Paragraph: ${kind.label}") { for (i in list) doc.setKind(doc.paragraphs[i], kind) }
        refreshKeepingPlace(keep, reopen, off)
    }

    fun setAlign(align: ParaAlign) {
        val list = targets(); if (list.isEmpty()) return
        val reopen = if (selectMode) -1 else active
        val off = editor?.selectionStart ?: 0
        commit(); editor = null
        val keep = scroll.scrollY
        doc.batch("Alignment") { for (i in list) doc.setAlign(doc.paragraphs[i], align) }
        refreshKeepingPlace(keep, reopen, off)
    }

    fun deleteParagraphs(): Int {
        val list = targets(); if (list.isEmpty()) return 0
        commit(); editor = null
        val keep = scroll.scrollY
        val els = list.map { doc.paragraphs[it] }
        doc.batch("Delete paragraph") { for (p in els) doc.paragraphOf(p.el)?.let { doc.delete(it) } }
        selA = -1; selB = -1
        refreshKeepingPlace(keep)
        return els.size
    }

    /** Insert menu: a new empty paragraph after the current one. */
    fun newParagraphBelow() {
        val i = targets().lastOrNull() ?: return
        commit(); editor = null
        val keep = scroll.scrollY
        doc.insertAfter(doc.paragraphs[i], emptyList())
        if (selectMode) toggleSelect()
        refreshKeepingPlace(keep, i + 1, 0)
    }

    /** "row 2 of 3, column 1 of 2" when the current paragraph is in a table cell, else null. */
    fun tableInfo(): String? = currentParagraph()?.let { doc.tableInfo(it) }

    /**
     * A table change on the current cell. [op] returns the paragraph to put the cursor in
     * (a new cell), true when done, or null / false when it could not be done.
     */
    fun tableChange(op: (OdtParagraph) -> Any?): Any? {
        val p = currentParagraph() ?: return null
        commit(); editor = null
        val keep = scroll.scrollY
        val result = try { op(doc.paragraphOf(p.el) ?: p) } catch (e: IllegalArgumentException) { host.toast(e.message ?: "Could not change the table"); null }
        if (selectMode) toggleSelect()
        render()
        scroll.post { scroll.scrollTo(0, keep) }
        val goTo = (result as? OdtParagraph) ?: doc.paragraphOf(p.el)
        if (goTo != null && host.editing) doc.paragraphs.indexOfFirst { it.el === goTo.el }.takeIf { it >= 0 }?.let { openEditor(it, 0) }
        host.documentChanged()
        return result
    }

    /** Puts text at the cursor of the edit box (Insert menu, Paste). New lines become new paragraphs. */
    fun insertText(s: String, asLineBreak: Boolean = false): Boolean {
        val ed = editor ?: return false
        val t = ed.text ?: return false
        val st = ed.selectionStart.coerceAtLeast(0); val en = ed.selectionEnd.coerceAtLeast(0)
        t.replace(minOf(st, en), maxOf(st, en), s)
        if (asLineBreak) t.setSpan(BreakSpan(), minOf(st, en), minOf(st, en) + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return true
    }

    /** Text for Copy: the selected words, or the selected / current paragraphs. */
    fun copyText(): String? {
        val ed = editor
        if (ed != null && !selectMode && ed.selectionStart < ed.selectionEnd)
            return ed.text!!.subSequence(ed.selectionStart, ed.selectionEnd).toString().replace(TextRun.OBJ.toString(), "")
        commit()
        val list = targets()
        if (list.isEmpty()) return null
        return list.joinToString("\n") { doc.text(holders[it].p).replace(TextRun.OBJ.toString(), "") }
    }

    fun toggleSelect() {
        selectMode = !selectMode
        if (selectMode) {
            commit()
            selA = active; selB = active
            closeEditor()
        } else { selA = -1; selB = -1 }
        paintSelection()
    }

    fun undo(): String? {
        commit(); editor = null
        val keep = scroll.scrollY
        val what = doc.undo() ?: return null
        selA = -1; selB = -1
        refreshKeepingPlace(keep)
        return what
    }

    // ------------------------------------------------------------------ find

    private var findPara = 0
    private var findOff = 0

    /** Next place of [q] after the cursor, wrapping round. Shows it; false when it is nowhere. */
    fun findNext(q: String): Boolean {
        if (q.isEmpty()) return false
        commit()
        val n = holders.size
        var startPara = if (active >= 0) active else findPara
        var startOff = if (active >= 0) (editor?.selectionEnd ?: 0) else findOff
        if (startPara >= n) { startPara = 0; startOff = 0 }
        for (step in 0..n) {
            val i = (startPara + step) % n
            val text = doc.text(holders[i].p)
            val from = if (step == 0) startOff else 0
            val at = text.indexOf(q, from, ignoreCase = true)
            if (at >= 0) {
                findPara = i; findOff = at + q.length
                if (host.editing && !selectMode) openEditor(i, at, at + q.length)
                else {
                    closeEditor()
                    val tv = holders[i].text
                    val sp = SpannableStringBuilder(tv.text)
                    sp.setSpan(android.text.style.BackgroundColorSpan(0xFFFFEB3B.toInt()), at, at + q.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    tv.setText(sp, TextView.BufferType.SPANNABLE)
                }
                val v = holders[i].root
                scroll.post { scroll.smoothScrollTo(0, (topInPage(v) - scroll.height / 3).coerceAtLeast(0)) }
                return true
            }
        }
        return false
    }

    fun replaceAll(q: String, with: String): Int {
        if (q.isEmpty()) return 0
        commit(); editor = null
        val keep = scroll.scrollY
        var total = 0
        doc.batch("Replace all") {
            for (p in doc.paragraphs) {
                val (runs, n) = Runs.replaceAll(doc.runs(p), q, with)
                if (n > 0) { doc.setRuns(p, runs); total += n }
            }
        }
        refreshKeepingPlace(keep)
        return total
    }

    /** "Heading 1", "Text Body"... of the paragraph being edited, for the status line. */
    fun statusInfo(): String {
        val p = currentParagraph() ?: return "${doc.paragraphs.size} paragraphs"
        val list = targets()
        return if (list.size > 1) "${list.size} paragraphs selected" else doc.paragraphStyleLabel(p)
    }
}
