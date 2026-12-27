package org.odseditor.pdf

/*
 * Copied from the desktop pdf_editor (~/projects/PDF_EDITOR/pdf-core, Overlay.kt), without
 * pictures. Things added on top of a page: text boxes and drawings. They stay separate (can be
 * moved, changed, deleted) until the file is saved; then Flatten writes them into the pages.
 *
 * Coordinates are in points (1/72 inch) on the page **as it is shown**: origin at the top-left
 * corner of the visible page (its crop box, after the page's own rotation), x to the right,
 * y down. [PageSpace] turns them into the page's PDF coordinates.
 */
sealed class Overlay {
    abstract val page: Int
    abstract val bounds: Box
    abstract fun moved(dx: Float, dy: Float): Overlay
}

data class Box(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right get() = x + w
    val bottom get() = y + h
    fun contains(px: Float, py: Float, slack: Float = 0f) = px >= x - slack && px <= right + slack && py >= y - slack && py <= bottom + slack
    fun moved(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy)

    companion object {
        /** The box between two corners given in any order. */
        fun corners(x1: Float, y1: Float, x2: Float, y2: Float) =
            Box(minOf(x1, x2), minOf(y1, y2), Math.abs(x2 - x1), Math.abs(y2 - y1))
    }
}

enum class HAlign(val label: String) { LEFT("Left"), CENTER("Centre"), RIGHT("Right") }
enum class VAlign { TOP, MIDDLE, BOTTOM }

/** How text fits its box: wrap lines at the box width, or also make the letters smaller until all of it fits. */
enum class Fit(val label: String) {
    WRAP("Wrap lines (size stays)"),
    SHRINK("Shrink to fit the box"),
}

/** RGB colour 0xRRGGBB. */
typealias Rgb = Int

data class TextStyle(
    val font: String = FontNames.DEFAULT,
    val size: Float = 12f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val color: Rgb = 0x000000,
    val align: HAlign = HAlign.LEFT,
    val valign: VAlign = VAlign.TOP,
    val fit: Fit = Fit.WRAP,
    /** Fill behind the text (null = see-through): white hides what was printed there. */
    val background: Rgb? = null,
    /** Line around the box (null = none). */
    val border: Rgb? = null,
    /** Line spacing: 1.0 = the font's own. */
    val spacing: Float = 1.0f,
)

data class TextBox(
    override val page: Int,
    val box: Box,
    val text: String,
    val style: TextStyle = TextStyle(),
) : Overlay() {
    override val bounds get() = box
    override fun moved(dx: Float, dy: Float) = copy(box = box.moved(dx, dy))
}

enum class ShapeKind { PEN, HIGHLIGHT }

/** A finger drawing through [points] (x0, y0, x1, y1, ...). [opacity] < 1 lets the page show through. */
data class Shape(
    override val page: Int,
    val kind: ShapeKind,
    val points: List<Float>,
    val color: Rgb = 0xFF0000,
    val width: Float = 2f,
    val opacity: Float = 1f,
) : Overlay() {
    override val bounds: Box get() {
        var x1 = Float.MAX_VALUE; var y1 = Float.MAX_VALUE; var x2 = -Float.MAX_VALUE; var y2 = -Float.MAX_VALUE
        for (i in 0 until points.size / 2) {
            x1 = minOf(x1, points[2 * i]); x2 = maxOf(x2, points[2 * i])
            y1 = minOf(y1, points[2 * i + 1]); y2 = maxOf(y2, points[2 * i + 1])
        }
        val pad = width / 2
        return Box(x1 - pad, y1 - pad, x2 - x1 + 2 * pad, y2 - y1 + 2 * pad)
    }
    override fun moved(dx: Float, dy: Float) = copy(points = points.mapIndexed { i, v -> if (i % 2 == 0) v + dx else v + dy })

    companion object {
        /** The look of a highlighter stroke: wide, see-through yellow. */
        fun highlight(page: Int, points: List<Float>, color: Rgb = 0xFFEB3B, width: Float = 12f) =
            Shape(page, ShapeKind.HIGHLIGHT, points, color, width, 0.4f)
    }
}
