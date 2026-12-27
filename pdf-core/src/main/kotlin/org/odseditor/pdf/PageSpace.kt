package org.odseditor.pdf

/**
 * The page as it is shown: [width] x [height] points after its crop box and rotation (from the
 * desktop pdf_editor's Flatten.kt, without PDFBox). [matrix] turns shown coordinates (origin
 * bottom-left, y up) into the page's own PDF coordinates; [toPdf] / [toShown] do the same for
 * points with the origin at the top-left and y down, as overlays use.
 */
class PageSpace(rotation: Int, val llx: Float, val lly: Float, val cropW: Float, val cropH: Float) {
    val rotation: Int = ((rotation % 360) + 360) % 360
    val width: Float = if (this.rotation == 90 || this.rotation == 270) cropH else cropW
    val height: Float = if (this.rotation == 90 || this.rotation == 270) cropW else cropH

    /** a, b, c, d, e, f as in a PDF "cm": x' = a·x + c·y + e, y' = b·x + d·y + f. */
    val matrix: FloatArray get() = when (rotation) {
        90 -> floatArrayOf(0f, 1f, -1f, 0f, llx + cropW, lly)
        180 -> floatArrayOf(-1f, 0f, 0f, -1f, llx + cropW, lly + cropH)
        270 -> floatArrayOf(0f, -1f, 1f, 0f, llx, lly + cropH)
        else -> floatArrayOf(1f, 0f, 0f, 1f, llx, lly)
    }

    /** PDF point of the shown point ([x], [y]) (top-left origin, y down). */
    fun toPdf(x: Float, y: Float): FloatArray {
        val m = matrix
        val yy = height - y
        return floatArrayOf(m[0] * x + m[2] * yy + m[4], m[1] * x + m[3] * yy + m[5])
    }

    /** Shown point (top-left origin, y down) of the PDF point ([px], [py]). */
    fun toShown(px: Float, py: Float): FloatArray {
        val m = matrix
        val det = m[0] * m[3] - m[1] * m[2]
        val dx = px - m[4]; val dy = py - m[5]
        val x = (m[3] * dx - m[2] * dy) / det
        val yy = (-m[1] * dx + m[0] * dy) / det
        return floatArrayOf(x, height - yy)
    }

    /** The shown box of a PDF rectangle (any two corners). */
    fun boxToShown(x1: Float, y1: Float, x2: Float, y2: Float): Box {
        val a = toShown(x1, y1); val b = toShown(x2, y2)
        return Box.corners(a[0], a[1], b[0], b[1])
    }
}
