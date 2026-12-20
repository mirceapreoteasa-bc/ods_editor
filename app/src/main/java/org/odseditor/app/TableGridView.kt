package org.odseditor.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.ViewGroup
import android.widget.LinearLayout
import org.odseditor.core.TableShape

/**
 * A text document's table drawn as a grid: one box per cell (merged cells span several rows /
 * columns), column widths in the table's own proportions, thin grey lines between cells.
 * The paragraphs of a cell go into [cell]'s box. Too many columns for the screen: the grid
 * gets wider than the screen and its parent scrolls sideways.
 */
class TableGridView(ctx: Context, private val shape: TableShape, private val scale: Float) : ViewGroup(ctx) {

    /** Width to use when the parent (a sideways scroller) does not give one. */
    var fallbackWidth = 0

    private val boxes = HashMap<Long, LinearLayout>()
    private val line = Paint().apply { color = 0xFF9E9E9E.toInt(); strokeWidth = maxOf(1f, scale); style = Paint.Style.STROKE }
    private var colX = IntArray(0)
    private var rowY = IntArray(0)

    init {
        setWillNotDraw(false)
        val pad = (3 * scale).toInt()
        for (c in shape.cells) {
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
                c.background?.let { setBackgroundColor(0xFF000000.toInt() or it) }
            }
            boxes[key(c.row, c.col)] = box
            addView(box)
        }
    }

    private fun key(r: Int, c: Int) = r.toLong() shl 32 or c.toLong()

    /** The box for the cell starting at [row], [col]; null for a position covered by a merged cell. */
    fun cell(row: Int, col: Int): LinearLayout? = boxes[key(row, col)]

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val given = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) fallbackWidth else MeasureSpec.getSize(widthSpec)
        val n = shape.cols.coerceAtLeast(1)
        val minCol = (72 * scale).toInt()
        val sw = kotlin.math.ceil(line.strokeWidth).toInt()
        val room = given - sw   // room for the last line
        val sum = shape.widths.sum().takeIf { it > 0f } ?: n.toFloat()
        // the table's own proportions across the page, but no column narrower than a short word;
        // the wider columns give up room for that, and only when even that does not fit
        // (many columns) it gets wider than the page and scrolls sideways
        val share = FloatArray(n) { shape.widths.getOrElse(it) { sum / n } / sum }
        val w = IntArray(n) { maxOf(minCol, (share[it] * room).toInt()) }
        if (w.sum() > room && n * minCol <= room) {
            val atMin = BooleanArray(n)
            while (true) {
                val fixed = (0 until n).filter { atMin[it] }.size * minCol
                val freeShare = (0 until n).filter { !atMin[it] }.sumOf { share[it].toDouble() }.toFloat()
                var changed = false
                for (i in 0 until n) if (!atMin[i]) {
                    val v = if (freeShare > 0f) (share[i] / freeShare * (room - fixed)).toInt() else minCol
                    if (v < minCol) { atMin[i] = true; changed = true }
                    w[i] = maxOf(minCol, v)
                }
                if (!changed) break
            }
        }
        colX = IntArray(n + 1)
        for (i in 0 until n) colX[i + 1] = colX[i] + w[i]
        val total = colX[n]
        // heights: single-row cells first, then merged cells make their last row taller if needed
        val rows = shape.rows.coerceAtLeast(1)
        val rowH = IntArray(rows) { (20 * scale).toInt() }
        val heights = HashMap<Long, Int>()
        for (c in shape.cells) {
            val box = boxes[key(c.row, c.col)] ?: continue
            val w = colX[minOf(n, c.col + c.colSpan)] - colX[minOf(n, c.col)]
            box.measure(MeasureSpec.makeMeasureSpec(maxOf(0, w), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            heights[key(c.row, c.col)] = box.measuredHeight
            if (c.rowSpan == 1 && c.row < rows) rowH[c.row] = maxOf(rowH[c.row], box.measuredHeight)
        }
        for (c in shape.cells) {
            if (c.rowSpan <= 1) continue
            val last = minOf(rows, c.row + c.rowSpan) - 1
            val have = (c.row..last).sumOf { rowH[it] }
            val need = heights[key(c.row, c.col)] ?: 0
            if (need > have) rowH[last] += need - have
        }
        rowY = IntArray(rows + 1)
        for (i in 0 until rows) rowY[i + 1] = rowY[i] + rowH[i]
        // every box as tall as its rows, so backgrounds fill the cell
        for (c in shape.cells) {
            val box = boxes[key(c.row, c.col)] ?: continue
            val w = colX[minOf(n, c.col + c.colSpan)] - colX[minOf(n, c.col)]
            val h = rowY[minOf(rows, c.row + c.rowSpan)] - rowY[minOf(rows, c.row)]
            box.measure(MeasureSpec.makeMeasureSpec(maxOf(0, w), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(maxOf(0, h), MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(total + sw, rowY[rows] + sw)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val n = shape.cols.coerceAtLeast(1); val rows = shape.rows.coerceAtLeast(1)
        for (c in shape.cells) {
            val box = boxes[key(c.row, c.col)] ?: continue
            val x = colX[minOf(n, c.col)]; val y = rowY[minOf(rows, c.row)]
            box.layout(x, y, x + box.measuredWidth, y + box.measuredHeight)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val n = shape.cols.coerceAtLeast(1); val rows = shape.rows.coerceAtLeast(1)
        val half = line.strokeWidth / 2
        for (c in shape.cells) {
            val x1 = colX[minOf(n, c.col)] + half; val x2 = colX[minOf(n, c.col + c.colSpan)] + half
            val y1 = rowY[minOf(rows, c.row)] + half; val y2 = rowY[minOf(rows, c.row + c.rowSpan)] + half
            canvas.drawRect(x1, y1, x2, y2, line)
        }
    }

    override fun checkLayoutParams(p: LayoutParams?) = true
    override fun generateDefaultLayoutParams() = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
}
