package org.odseditor.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import org.odseditor.core.Align
import org.odseditor.core.CellLook
import org.odseditor.core.CellRange
import org.odseditor.core.CellRef
import org.odseditor.core.OdsSheet
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The spreadsheet grid. Sizes come from the file (column widths, row heights) at
 * LibreOffice's 100 % (1 cm = 37.8 dp), times [zoom].
 *
 * Touch:
 *  - one finger drags the sheet (or, in Select mode, drags out a range of cells)
 *  - two fingers always drag and pinch-zoom
 *  - tap selects a cell (in Select mode it stretches the selection to the tapped cell)
 *  - long press stretches the selection to the pressed cell
 *  - tap a column letter / row number selects the whole column / row
 *  - double tap asks to type into the cell (when editing is on)
 */
class SheetView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    interface Listener {
        fun onSelectionChanged(anchorRow: Int, anchorCol: Int, range: CellRange)
        fun onCellDoubleTap(row: Int, col: Int)
    }

    var listener: Listener? = null
    var sheet: OdsSheet? = null
        set(v) {
            field = v
            if (!keepView) { scrollX0 = 0f; scrollY0 = 0f; anchorR = 0; anchorC = 0; range = CellRange(0, 0, 0, 0) }
            refresh()
        }
    private var keepView = false

    /** Same sheet re-read (after Undo): keep scroll, zoom and selection. */
    fun replaceSheet(s: OdsSheet) { keepView = true; sheet = s; keepView = false }

    /**
     * Select mode: one-finger drag makes a range instead of moving the sheet; taps go
     * first corner, far corner, first corner, ...
     */
    var selectMode = false
        set(v) { field = v; waitingForCorner = false }
    private var waitingForCorner = false

    var zoom = 1.25f
        private set

    private val dp = resources.displayMetrics.density
    private val cmToDp = 37.8f
    private val defaultColCm = 2.258f
    private val defaultRowCm = 0.452f
    private val headerW get() = 44 * dp
    private val headerH get() = 26 * dp

    private var rows = 0
    private var cols = 0
    private var colX = FloatArray(1)   // left edge of each column at zoom 1, in px; colX[cols] = total width
    private var rowY = FloatArray(1)

    private var scrollX0 = 0f
    private var scrollY0 = 0f

    var anchorR = 0; private set
    var anchorC = 0; private set
    var range = CellRange(0, 0, 0, 0); private set

    private val shownCache = HashMap<Long, Pair<String, Boolean>>()

    /** Merged areas of the sheet, and for every cell in one: its area. */
    private var mergeAreas: List<CellRange> = emptyList()
    private val mergeOf = HashMap<Long, CellRange>()
    private fun key(r: Int, c: Int) = (r.toLong() shl 32) or c.toLong()

    private val gridPaint = Paint().apply { color = 0xFFD0D0D0.toInt(); strokeWidth = 1f }
    private val borderPaint = Paint().apply { color = Color.BLACK; strokeWidth = max(1f, dp * 0.8f) }
    private val fillPaint = Paint()
    private val headerPaint = Paint().apply { color = 0xFFE8EAF6.toInt() }
    private val headerSelPaint = Paint().apply { color = 0xFFFFE082.toInt() }
    private val headerText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A237E.toInt(); textAlign = Paint.Align.CENTER; textSize = 12 * dp }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selFill = Paint().apply { color = 0x332962FF }
    private val selBorder = Paint().apply { color = 0xFF2962FF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.5f * dp }

    private val scroller = OverScroller(ctx)

    // ------------------------------------------------------------------ layout from the sheet

    /** Re-reads sizes and cell texts after the sheet changed. */
    fun refresh() {
        shownCache.clear()
        val s = sheet
        if (s == null) { rows = 0; cols = 0; invalidate(); return }
        mergeAreas = s.merges
        mergeOf.clear()
        for (m in mergeAreas) {
            if (m.rows.toLong() * m.cols > 20_000) continue
            for (r in m.r1..m.r2) for (c in m.c1..m.c2) mergeOf[key(r, c)] = m
        }
        rows = min(OdsSheet.MAX_ROWS, max(max(s.usedRows + 60, 200), range.r2 + 40))
        cols = min(OdsSheet.MAX_COLS, max(max(s.usedCols + 8, 26), range.c2 + 8))
        colX = FloatArray(cols + 1)
        for (c in 0 until cols) {
            val w = if (s.columnHidden(c)) 0f
            else (s.doc.styles.columnWidthCm(s.columnStyleName(c))?.toFloat() ?: defaultColCm) * cmToDp * dp
            colX[c + 1] = colX[c] + w
        }
        rowY = FloatArray(rows + 1)
        // row styles mostly repeat; cache by name
        val heights = HashMap<String?, Float>()
        for (r in 0 until rows) {
            val h = if (r < s.rowTotal && s.rowHidden(r)) 0f else {
                val name = if (r < s.rowTotal) s.rowStyleName(r) else null
                heights.getOrPut(name) { (s.doc.styles.rowHeightCm(name)?.toFloat() ?: defaultRowCm).coerceAtLeast(0.3f) * cmToDp * dp }
            }
            rowY[r + 1] = rowY[r] + h
        }
        clampScroll()
        invalidate()
    }

    /** Only cell texts changed (typing, formatting): cheaper than [refresh]. */
    fun contentChanged() {
        val s = sheet ?: return
        if (s.usedRows + 20 > rows || s.usedCols + 4 > cols) refresh() else { shownCache.clear(); invalidate() }
    }

    private fun contentW() = colX[cols] * zoom
    private fun contentH() = rowY[rows] * zoom

    private fun clampScroll() {
        val maxX = max(0f, contentW() - (width - headerW))
        val maxY = max(0f, contentH() - (height - headerH))
        scrollX0 = scrollX0.coerceIn(0f, maxX)
        scrollY0 = scrollY0.coerceIn(0f, maxY)
    }

    private fun search(edges: FloatArray, count: Int, pos: Float): Int {
        // last index with edges[i] <= pos
        var lo = 0
        var hi = count - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (edges[mid] <= pos) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun colAt(x: Float): Int = search(colX, cols, (x - headerW + scrollX0) / zoom)
    private fun rowAt(y: Float): Int = search(rowY, rows, (y - headerH + scrollY0) / zoom)

    // ------------------------------------------------------------------ selection

    fun select(r: Int, c: Int, extend: Boolean = false) {
        if (extend) {
            range = CellRange.of(anchorR, anchorC, r, c)
        } else {
            // a tap anywhere in merged cells picks the whole area; its text sits in the top-left cell
            val m = mergeOf[key(r, c)]
            anchorR = m?.r1 ?: r; anchorC = m?.c1 ?: c
            range = m ?: CellRange(r, c, r, c)
        }
        if (range.r2 + 20 > rows || range.c2 + 4 > cols) refresh()
        listener?.onSelectionChanged(anchorR, anchorC, range)
        invalidate()
    }

    fun setRange(anchorRow: Int, anchorCol: Int, r: CellRange) {
        anchorR = anchorRow; anchorC = anchorCol; range = r
        listener?.onSelectionChanged(anchorR, anchorC, range)
        invalidate()
    }

    /** Scrolls so the anchor cell is on screen. */
    fun reveal(r: Int, c: Int) {
        if (r >= rows || c >= cols) refresh()
        val l = colX[c] * zoom; val rr = colX[min(c + 1, cols)] * zoom
        val t = rowY[r] * zoom; val b = rowY[min(r + 1, rows)] * zoom
        val vw = width - headerW; val vh = height - headerH
        if (l < scrollX0) scrollX0 = l else if (rr > scrollX0 + vw) scrollX0 = rr - vw
        if (t < scrollY0) scrollY0 = t else if (b > scrollY0 + vh) scrollY0 = b - vh
        clampScroll()
        invalidate()
    }

    // ------------------------------------------------------------------ touch

    private var twoFinger = false
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var dragSelecting = false

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val old = zoom
            zoom = (zoom * d.scaleFactor).coerceIn(0.35f, 4f)
            val f = zoom / old
            // keep the point under the fingers in place
            val fx = d.focusX - headerW
            val fy = d.focusY - headerH
            scrollX0 = (scrollX0 + fx) * f - fx
            scrollY0 = (scrollY0 + fy) * f - fy
            clampScroll()
            invalidate()
            return true
        }
    })

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (sheet == null) return false
            when {
                e.x < headerW && e.y < headerH -> {
                    val s = sheet!!
                    setRange(0, 0, CellRange(0, 0, max(0, s.usedRows - 1), max(0, s.usedCols - 1)))
                }
                e.y < headerH -> {
                    val c = colAt(e.x)
                    val lastRow = max(anchorR, max(0, (sheet?.usedRows ?: 1) - 1))
                    if (selectMode) setRange(0, anchorC, CellRange.of(0, anchorC, lastRow, c))
                    else setRange(0, c, CellRange(0, c, lastRow, c))
                }
                e.x < headerW -> {
                    val r = rowAt(e.y)
                    val lastCol = max(anchorC, max(0, (sheet?.usedCols ?: 1) - 1))
                    if (selectMode) setRange(anchorR, 0, CellRange.of(anchorR, 0, r, lastCol))
                    else setRange(r, 0, CellRange(r, 0, r, lastCol))
                }
                else -> {
                    select(rowAt(e.y), colAt(e.x), extend = selectMode && waitingForCorner)
                    if (selectMode) waitingForCorner = !waitingForCorner
                }
            }
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (e.x < headerW || e.y < headerH || sheet == null) return false
            val r = rowAt(e.y); val c = colAt(e.x)
            select(r, c)
            listener?.onCellDoubleTap(r, c)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (e.x < headerW || e.y < headerH || sheet == null || twoFinger) return
            performHapticFeedback(HAPTIC_FEEDBACK_ENABLED)
            select(rowAt(e.y), colAt(e.x), extend = true)
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (twoFinger) return true
            if (selectMode) {
                if (!dragSelecting && e1 != null && e1.x >= headerW && e1.y >= headerH) {
                    dragSelecting = true
                    select(rowAt(e1.y), colAt(e1.x))
                }
                if (dragSelecting) {
                    waitingForCorner = false
                    select(rowAt(max(e2.y, headerH)), colAt(max(e2.x, headerW)), extend = true)
                    autoScrollNearEdge(e2)
                }
                return true
            }
            scrollX0 += dx; scrollY0 += dy
            clampScroll()
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (twoFinger || selectMode) return false
            scroller.fling(
                scrollX0.toInt(), scrollY0.toInt(), -vx.toInt(), -vy.toInt(),
                0, max(0f, contentW() - (width - headerW)).toInt(), 0, max(0f, contentH() - (height - headerH)).toInt(),
            )
            postInvalidateOnAnimation()
            return true
        }
    })

    private fun autoScrollNearEdge(e: MotionEvent) {
        val edge = 40 * dp
        val step = 18 * dp
        if (e.x > width - edge) scrollX0 += step else if (e.x < headerW + edge / 2) scrollX0 -= step
        if (e.y > height - edge) scrollY0 += step else if (e.y < headerH + edge / 2) scrollY0 -= step
        clampScroll()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { twoFinger = false; dragSelecting = false }
            MotionEvent.ACTION_POINTER_DOWN -> {
                twoFinger = true
                dragSelecting = false
                focus(e).let { lastFocusX = it.first; lastFocusY = it.second }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // keep panning smoothly with the fingers that remain
                focus(e, skip = e.actionIndex).let { lastFocusX = it.first; lastFocusY = it.second }
            }
            MotionEvent.ACTION_MOVE -> if (twoFinger && e.pointerCount >= 2) {
                val (fx, fy) = focus(e)
                scrollX0 -= fx - lastFocusX
                scrollY0 -= fy - lastFocusY
                lastFocusX = fx; lastFocusY = fy
                clampScroll()
                invalidate()
            }
        }
        gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) dragSelecting = false
        return true
    }

    private fun focus(e: MotionEvent, skip: Int = -1): Pair<Float, Float> {
        var sx = 0f; var sy = 0f; var n = 0
        for (i in 0 until e.pointerCount) {
            if (i == skip) continue
            sx += e.getX(i); sy += e.getY(i); n++
        }
        return if (n == 0) e.x to e.y else (sx / n) to (sy / n)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollX0 = scroller.currX.toFloat()
            scrollY0 = scroller.currY.toFloat()
            clampScroll()
            postInvalidateOnAnimation()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        clampScroll()
    }

    // ------------------------------------------------------------------ drawing

    private fun drawCellText(canvas: Canvas, s: OdsSheet, r: Int, c: Int, look: CellLook, left: Float, top: Float, right: Float, bottom: Float) {
        val (text, numeric) = shown(s, r, c)
        if (text.isEmpty()) return
        setTextPaint(look, zoom)
        val pad = 2 * dp * zoom
        val fm = textPaint.fontMetrics
        val align = look.align ?: if (numeric) Align.END else Align.START
        fun xFor(line: String): Float {
            val tw = textPaint.measureText(line)
            return when (align) {
                Align.START -> left + pad
                Align.CENTER -> (left + right - tw) / 2
                Align.END -> right - pad - tw
            }
        }
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        if (!look.wrap && !text.contains('\n')) {
            canvas.drawText(text, xFor(text), bottom - pad - fm.descent, textPaint)
        } else {
            // several lines: the cell's own line breaks, and long lines broken at spaces
            val lines = wrapLines(text, right - left - 2 * pad, textPaint)
            val lh = fm.descent - fm.ascent
            val total = lines.size * lh
            var y = (if (total <= bottom - top - 2 * pad) bottom - pad - total else top + pad) - fm.ascent
            for (line in lines) {
                if (y + fm.ascent > bottom) break
                canvas.drawText(line, xFor(line), y, textPaint)
                y += lh
            }
        }
        canvas.restore()
    }

    private fun setTextPaint(look: CellLook, z: Float) {
        textPaint.typeface = typeface(look)
        textPaint.textSize = (look.fontSizePt ?: 10f) * (96f / 72f) * dp * z
        textPaint.color = 0xFF000000.toInt() or (look.color ?: 0)
        textPaint.isUnderlineText = look.underline
    }

    private fun wrapLines(text: String, width: Float, paint: Paint): List<String> {
        val out = ArrayList<String>()
        for (para in text.split('\n')) {
            var rest = para
            if (rest.isEmpty()) { out.add(""); continue }
            while (rest.isNotEmpty() && out.size < 500) {
                var n = paint.breakText(rest, true, width.coerceAtLeast(1f), null).coerceAtLeast(1)
                if (n < rest.length) { val sp = rest.lastIndexOf(' ', n); if (sp > 0) n = sp + 1 }
                out.add(rest.substring(0, n).trimEnd())
                rest = rest.substring(n).trimStart()
            }
        }
        return out
    }

    /**
     * Height in cm that row [r] needs to show all lines of its wrapped cells, or null when it has
     * none. For Wrap text: the row grows to fit.
     */
    fun neededRowHeightCm(r: Int): Float? {
        val s = sheet ?: return null
        val styles = s.doc.styles
        var need: Float? = null
        for (c in 0 until min(max(s.usedCols, 1), cols)) {
            if (mergeOf.containsKey(key(r, c))) continue
            val look = styles.look(s.cellStyleName(r, c))
            val text = shown(s, r, c).first
            if (text.isEmpty() || (!look.wrap && !text.contains('\n'))) continue
            setTextPaint(look, 1f)
            val pad = 2 * dp
            val lines = wrapLines(text, colX[c + 1] - colX[c] - 2 * pad, textPaint)
            val fm = textPaint.fontMetrics
            val h = (lines.size * (fm.descent - fm.ascent) + 2 * pad) / (cmToDp * dp)
            need = max(need ?: 0f, h)
        }
        return need
    }

    /** Row [r]'s height in cm as drawn now. */
    fun rowHeightCm(r: Int): Float = if (r < rows) (rowY[r + 1] - rowY[r]) / (cmToDp * dp) else defaultRowCm

    /** Column [c]'s width in cm as drawn now. */
    fun columnWidthCm(c: Int): Float = if (c < cols) (colX[c + 1] - colX[c]) / (cmToDp * dp) else defaultColCm

    private fun typeface(look: CellLook): Typeface {
        val name = look.fontName?.lowercase() ?: ""
        val family = when {
            name.contains("mono") || name.contains("courier") || name.contains("consol") -> Typeface.MONOSPACE
            (name.contains("serif") && !name.contains("sans")) || name.contains("times") || name.contains("georgia") || name.contains("cambria") -> Typeface.SERIF
            else -> Typeface.SANS_SERIF
        }
        val style = when {
            look.bold && look.italic -> Typeface.BOLD_ITALIC
            look.bold -> Typeface.BOLD
            look.italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        return Typeface.create(family, style)
    }

    private fun shown(s: OdsSheet, r: Int, c: Int): Pair<String, Boolean> {
        val k = (r.toLong() shl 20) or c.toLong()
        return shownCache.getOrPut(k) { s.shown(r, c) }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.WHITE)
        val s = sheet ?: return
        if (rows == 0 || cols == 0) return
        val hw = headerW; val hh = headerH
        val c0 = colAt(hw); val c1 = colAt(width.toFloat())
        val r0 = rowAt(hh); val r1 = rowAt(height.toFloat())
        fun x(c: Int) = hw + colX[c] * zoom - scrollX0
        fun y(r: Int) = hh + rowY[r] * zoom - scrollY0

        canvas.save()
        canvas.clipRect(hw, hh, width.toFloat(), height.toFloat())
        val styles = s.doc.styles
        // backgrounds and text
        for (r in r0..r1) {
            val top = y(r); val bottom = y(r + 1)
            if (bottom <= top) continue
            for (c in c0..c1) {
                val left = x(c); val right = x(c + 1)
                if (right <= left) continue
                if (mergeOf.containsKey(key(r, c))) continue   // drawn below, as one
                val look = styles.look(s.cellStyleName(r, c))
                look.background?.let {
                    fillPaint.color = 0xFF000000.toInt() or it
                    canvas.drawRect(left, top, right, bottom, fillPaint)
                }
                drawCellText(canvas, s, r, c, look, left, top, right, bottom)
            }
        }
        // grid lines
        for (c in c0..c1 + 1) { val xx = x(min(c, cols)); canvas.drawLine(xx, hh, xx, height.toFloat(), gridPaint) }
        for (r in r0..r1 + 1) { val yy = y(min(r, rows)); canvas.drawLine(hw, yy, width.toFloat(), yy, gridPaint) }
        // merged cells: one box over the grid lines inside it
        for (m in mergeAreas) {
            if (m.r2 < r0 || m.r1 > r1 || m.c2 < c0 || m.c1 > c1) continue
            val l = x(m.c1); val rr = x(min(m.c2 + 1, cols)); val t = y(m.r1); val b = y(min(m.r2 + 1, rows))
            if (rr <= l || b <= t) continue
            val look = styles.look(s.cellStyleName(m.r1, m.c1))
            fillPaint.color = look.background?.let { 0xFF000000.toInt() or it } ?: Color.WHITE
            canvas.drawRect(l + 1, t + 1, rr - 1, b - 1, fillPaint)
            drawCellText(canvas, s, m.r1, m.c1, look, l, t, rr, b)
        }
        // cell borders from the file
        for (r in r0..r1) for (c in c0..c1) {
            if (mergeOf.containsKey(key(r, c))) continue   // merged: its outline below
            val look = styles.look(s.cellStyleName(r, c))
            if (!(look.borderTop || look.borderBottom || look.borderLeft || look.borderRight)) continue
            val l = x(c); val rr = x(c + 1); val t = y(r); val b = y(r + 1)
            if (look.borderTop) canvas.drawLine(l, t, rr, t, borderPaint)
            if (look.borderBottom) canvas.drawLine(l, b, rr, b, borderPaint)
            if (look.borderLeft) canvas.drawLine(l, t, l, b, borderPaint)
            if (look.borderRight) canvas.drawLine(rr, t, rr, b, borderPaint)
        }
        for (m in mergeAreas) {
            if (m.r2 < r0 || m.r1 > r1 || m.c2 < c0 || m.c1 > c1) continue
            val look = styles.look(s.cellStyleName(m.r1, m.c1))
            val l = x(m.c1); val rr = x(min(m.c2 + 1, cols)); val t = y(m.r1); val b = y(min(m.r2 + 1, rows))
            if (look.borderTop) canvas.drawLine(l, t, rr, t, borderPaint)
            if (look.borderBottom) canvas.drawLine(l, b, rr, b, borderPaint)
            if (look.borderLeft) canvas.drawLine(l, t, l, b, borderPaint)
            if (look.borderRight) canvas.drawLine(rr, t, rr, b, borderPaint)
        }
        // selection
        val sl = x(range.c1); val sr = x(min(range.c2 + 1, cols)); val st = y(range.r1); val sb = y(min(range.r2 + 1, rows))
        if (range.rows > 1 || range.cols > 1) canvas.drawRect(sl, st, sr, sb, selFill)
        canvas.drawRect(sl, st, sr, sb, selBorder)
        if ((range.rows > 1 || range.cols > 1) && mergeOf[key(anchorR, anchorC)] != range) {
            canvas.drawRect(x(anchorC), y(anchorR), x(min(anchorC + 1, cols)), y(min(anchorR + 1, rows)), selBorder.apply { alpha = 120 })
            selBorder.alpha = 255
        }
        canvas.restore()

        // headers on top
        canvas.drawRect(0f, 0f, width.toFloat(), hh, headerPaint)
        canvas.drawRect(0f, 0f, hw, height.toFloat(), headerPaint)
        val baseline = hh / 2 - (headerText.descent() + headerText.ascent()) / 2
        canvas.save()
        canvas.clipRect(hw, 0f, width.toFloat(), hh)
        for (c in c0..c1) {
            val l = x(c); val r = x(c + 1)
            if (r <= l) continue
            if (c in range.c1..range.c2) canvas.drawRect(l, 0f, r, hh, headerSelPaint)
            canvas.drawLine(r, 0f, r, hh, gridPaint)
            canvas.drawText(CellRef.colName(c), (l + r) / 2, baseline, headerText)
        }
        canvas.restore()
        canvas.save()
        canvas.clipRect(0f, hh, hw, height.toFloat())
        for (r in r0..r1) {
            val t = y(r); val b = y(r + 1)
            if (b <= t) continue
            if (r in range.r1..range.r2) canvas.drawRect(0f, t, hw, b, headerSelPaint)
            canvas.drawLine(0f, b, hw, b, gridPaint)
            if (b - t > 8 * dp) canvas.drawText((r + 1).toString(), hw / 2, (t + b) / 2 - (headerText.descent() + headerText.ascent()) / 2, headerText)
        }
        canvas.restore()
        canvas.drawLine(hw, 0f, hw, height.toFloat(), gridPaint)
        canvas.drawLine(0f, hh, width.toFloat(), hh, gridPaint)
    }

}
