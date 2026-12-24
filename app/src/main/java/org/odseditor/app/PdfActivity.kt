package org.odseditor.app

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Shows a PDF, read only, with Android's own PDF drawer (PdfRenderer): pages one under the
 * other, scroll with one finger, pinch or double-tap to zoom. Pages are drawn at screen width
 * and, when zoomed in, the part on screen is drawn again sharp once the finger stops.
 */
class PdfActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_NAME = "name"
        /** Result: the user pressed Open… and wants the file picker. */
        const val RESULT_OPEN_OTHER = Activity.RESULT_FIRST_USER + 1
    }

    /** All PdfRenderer calls happen on this one thread (it is not thread-safe). */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private var renderer: PdfRenderer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var copy: File? = null
    private lateinit var view: PdfPageView
    private lateinit var status: TextView
    private var name = "PDF"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: run { finish(); return }
        name = intent.getStringExtra(EXTRA_NAME) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "PDF"

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF9E9E9E.toInt()) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
            val p = Ui.dp(this@PdfActivity, 4f).toInt()
            setPadding(p, p, p, p)
            isBaselineAligned = false
        }
        val h = Ui.dp(this, 48f).toInt()
        fun add(b: Button) {
            Ui.shrinkToFit(b)
            bar.addView(b, LinearLayout.LayoutParams(0, h, 1f).apply { marginEnd = Ui.dp(this@PdfActivity, 4f).toInt() })
        }
        add(Ui.button(this, "Open…", Ui.Kind.YELLOW_RED) { setResult(RESULT_OPEN_OTHER); finish() })
        add(Ui.button(this, "Go to page", Ui.Kind.NAVY_VIOLET) { goToPage() })
        add(Ui.button(this, "Fit width", Ui.Kind.NAVY_VIOLET) { view.fitWidth() })
        add(Ui.button(this, "Close", Ui.Kind.NAVY_VIOLET) { finish() })
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        status = TextView(this).apply {
            textSize = 14f; setTextColor(Color.BLACK); setBackgroundColor(0xFFFFF9C4.toInt())
            val p = Ui.dp(this@PdfActivity, 6f).toInt()
            setPadding(p, p / 2, p, p / 2)
            isSingleLine = true
            text = "$name — opening…"
        }
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        view = PdfPageView(this)
        root.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        Ui.keepClearOfBars(this)
        open(uri)
    }

    private fun open(uri: Uri) {
        worker.execute {
            val r = runCatching {
                val r = try {
                    val fd = contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException("The file could not be read")
                    pfd = fd
                    PdfRenderer(fd)
                } catch (e: SecurityException) {
                    throw e
                } catch (e: Exception) {
                    // some apps hand out files that cannot be read at random places: work on a copy
                    runCatching { pfd?.close() }
                    val f = File(cacheDir, "view.pdf")
                    contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
                        ?: throw IllegalStateException("The file could not be read")
                    copy = f
                    val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                    pfd = fd
                    PdfRenderer(fd)
                }
                renderer = r
                val sizes = FloatArray(r.pageCount * 2)
                for (i in 0 until r.pageCount) r.openPage(i).use { p -> sizes[2 * i] = p.width.toFloat(); sizes[2 * i + 1] = p.height.toFloat() }
                sizes
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess { sizes ->
                    if (sizes.isEmpty()) { fail("This PDF has no pages."); return@onSuccess }
                    view.setPages(sizes)
                }.onFailure { e ->
                    fail(when (e) {
                        is SecurityException -> if (e.message?.contains("password", true) == true) "This PDF is password-protected. Android's PDF viewer cannot open it."
                            else "This app may no longer open this file. Open it again with File explorer."
                        is java.io.FileNotFoundException -> "The file is not there any more (moved or deleted)."
                        is java.io.IOException -> "This PDF is damaged or uses something Android's PDF viewer cannot read."
                        else -> e.message ?: e.toString()
                    })
                }
            }
        }
    }

    private fun fail(msg: String) {
        status.text = "$name — could not open"
        Ui.Builder(this).setTitle("Could not open").setMessage(msg)
            .setPositiveButton("OK") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    fun pageChanged(page: Int, count: Int) {
        status.text = "$name — page ${page + 1} / $count (read only)"
    }

    private fun goToPage() {
        val count = view.pageCount
        if (count == 0) return
        val e = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1 – $count"
            isSingleLine = true
            gravity = Gravity.CENTER
        }
        val box = LinearLayout(this).apply {
            val p = Ui.dp(this@PdfActivity, 20f).toInt()
            setPadding(p, 0, p, 0)
            addView(e, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val d = Ui.Builder(this).setTitle("Go to page (1 – $count)").setView(box)
            .setPositiveButton("OK") { _, _ -> e.text.toString().toIntOrNull()?.let { view.showPage((it - 1).coerceIn(0, count - 1)) } }
            .setNegativeButton("Cancel", null).create()
        d.show()
        e.requestFocus()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    /** Draws page [index] at [scale] (screen pixels per PDF point) into a [w] x [h] bitmap, with the page's top-left at ([dx], [dy]). */
    fun render(index: Int, w: Int, h: Int, scale: Float, dx: Float, dy: Float, done: (Bitmap?) -> Unit) {
        worker.execute {
            val bmp = runCatching {
                val r = renderer ?: return@runCatching null
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                b.eraseColor(Color.WHITE)
                r.openPage(index).use { p ->
                    val m = Matrix().apply { setScale(scale, scale); postTranslate(dx, dy) }
                    p.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
                b
            }.getOrNull()
            runOnUiThread { if (isDestroyed) bmp?.recycle() else done(bmp) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.execute {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            copy?.delete()
        }
        worker.shutdown()
    }
}

/** The pages, one under the other, with scrolling and zoom. */
class PdfPageView(private val act: PdfActivity) : View(act) {
    private var sizes = FloatArray(0)
    val pageCount get() = sizes.size / 2

    // layout at zoom 1 (page fits the width): page tops and the scale from PDF points
    private var baseScale = 1f
    private var tops = FloatArray(0)
    private var totalH = 0f
    private val gap get() = Ui.dp(act, 8f)
    private val margin get() = Ui.dp(act, 6f)

    private var zoom = 1f
    private var offX = 0f
    private var offY = 0f
    private val maxZoom = 6f

    /** Pages drawn at zoom 1, by page index. */
    private val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt().coerceAtLeast(8 shl 20)) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private val pending = HashSet<Int>()
    private var generation = 0

    /** Sharp pieces of the pages on screen, drawn for one zoom and scroll position. */
    private class Sharp(val zoom: Float, val offX: Float, val offY: Float, val rect: RectF, val bmp: Bitmap)
    private var sharp = ArrayList<Sharp>()
    private var sharpWanted = 0

    private val scroller = OverScroller(act)
    private val pagePaint = Paint().apply { color = Color.WHITE }
    private val shadow = Paint().apply { color = 0x40000000 }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GRAY; textSize = Ui.dp(act, 18f); textAlign = Paint.Align.CENTER }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var lastPage = -1

    fun setPages(s: FloatArray) {
        sizes = s
        relayout(keepPage = 0)
    }

    private fun pageW(i: Int) = sizes[2 * i] * baseScale
    private fun pageH(i: Int) = sizes[2 * i + 1] * baseScale
    private fun pageLeft(i: Int) = (width - pageW(i)) / 2f

    private fun relayout(keepPage: Int) {
        if (width == 0 || pageCount == 0) return
        var maxW = 1f
        for (i in 0 until pageCount) maxW = maxOf(maxW, sizes[2 * i])
        baseScale = (width - 2 * margin) / maxW
        tops = FloatArray(pageCount)
        var y = gap
        for (i in 0 until pageCount) { tops[i] = y; y += pageH(i) + gap }
        totalH = y
        cache.evictAll(); pending.clear(); generation++
        clearSharp()
        offY = tops[keepPage.coerceIn(0, pageCount - 1)] * zoom - gap
        clamp()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw) relayout(keepPage = currentPage()) else { clamp(); invalidate() }
    }

    fun fitWidth() {
        val p = currentPage()
        zoom = 1f; offX = 0f
        offY = tops.getOrElse(p) { 0f } - gap
        clamp(); dropSharp(); invalidate()
    }

    fun showPage(p: Int) {
        scroller.forceFinished(true)
        offY = tops[p] * zoom - gap
        clamp(); dropSharp(); invalidate()
    }

    private fun currentPage(): Int {
        if (pageCount == 0) return 0
        val mid = (offY + height / 2f) / zoom
        var p = 0
        while (p + 1 < pageCount && tops[p + 1] <= mid) p++
        return p
    }

    private fun clamp() {
        val cw = width * zoom
        offX = if (cw <= width) 0f else offX.coerceIn(0f, cw - width)
        val ch = totalH * zoom
        offY = if (ch <= height) 0f else offY.coerceIn(0f, ch - height)
    }

    /** Forgets the sharp pieces (after the layout changed). */
    private fun clearSharp() {
        for (s in sharp) s.bmp.recycle()
        sharp = ArrayList()
        dropSharp()
    }

    /** Asks for new sharp pieces once nothing moves; the old ones stay until the new ones are there. */
    private fun dropSharp() {
        sharpWanted++
        removeCallbacks(sharpen)
        if (zoom > 1.05f) postDelayed(sharpen, 200)
    }

    /** Draws the pages on screen again at the current zoom, once nothing moves. */
    private val sharpen = Runnable {
        if (zoom <= 1.05f || !scroller.isFinished || pageCount == 0) return@Runnable
        val want = ++sharpWanted
        val z = zoom; val ox = offX; val oy = offY
        val screen = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val got = ArrayList<Sharp>()
        var waiting = 0
        for (i in visiblePages()) {
            val r = RectF(pageLeft(i) * z - ox, tops[i] * z - oy, (pageLeft(i) + pageW(i)) * z - ox, (tops[i] + pageH(i)) * z - oy)
            val part = RectF(r)
            if (!part.intersect(screen)) continue
            val w = part.width().toInt().coerceAtLeast(1); val h = part.height().toInt().coerceAtLeast(1)
            waiting++
            act.render(i, w, h, baseScale * z, r.left - part.left, r.top - part.top) { bmp ->
                if (bmp != null) {
                    if (want != sharpWanted) bmp.recycle() else got.add(Sharp(z, ox, oy, RectF(part.left, part.top, part.left + w, part.top + h), bmp))
                }
                if (--waiting == 0) {
                    if (want == sharpWanted) { for (s in sharp) s.bmp.recycle(); sharp = got; invalidate() }
                    else for (s in got) s.bmp.recycle()
                }
            }
        }
    }

    private fun visiblePages(): IntRange {
        if (pageCount == 0) return IntRange.EMPTY
        val top = offY / zoom; val bottom = (offY + height) / zoom
        var a = 0
        while (a + 1 < pageCount && tops[a] + pageH(a) < top) a++
        var b = a
        while (b + 1 < pageCount && tops[b + 1] < bottom) b++
        return a..b
    }

    override fun onDraw(canvas: Canvas) {
        if (scroller.computeScrollOffset()) {
            offX = scroller.currX.toFloat(); offY = scroller.currY.toFloat()
            clamp()
            if (scroller.isFinished) dropSharp()
            postInvalidateOnAnimation()
        }
        if (pageCount == 0) return
        val pages = visiblePages()
        for (i in pages) {
            val r = RectF(pageLeft(i) * zoom - offX, tops[i] * zoom - offY, (pageLeft(i) + pageW(i)) * zoom - offX, (tops[i] + pageH(i)) * zoom - offY)
            canvas.drawRect(r.left + 3, r.top + 3, r.right + 3, r.bottom + 3, shadow)
            val b = cache.get(i)
            if (b != null && !b.isRecycled) canvas.drawBitmap(b, null, r, bmpPaint)
            else {
                canvas.drawRect(r, pagePaint)
                canvas.drawText("Page ${i + 1}", r.centerX(), (maxOf(r.top, 0f) + minOf(r.bottom, height.toFloat())) / 2f, label)
                request(i)
            }
        }
        for (s in sharp) {
            if (s.zoom != zoom || s.bmp.isRecycled) continue
            canvas.save()
            canvas.translate(s.offX - offX, s.offY - offY)
            canvas.drawBitmap(s.bmp, null, s.rect, null)
            canvas.restore()
        }
        // keep the neighbours ready
        if (pages.first > 0) request(pages.first - 1)
        if (pages.last + 1 < pageCount) request(pages.last + 1)
        val p = currentPage()
        if (p != lastPage) { lastPage = p; act.pageChanged(p, pageCount) }
    }

    private fun request(i: Int) {
        if (cache.get(i) != null || !pending.add(i)) return
        val gen = generation
        // at most 2000 pixels wide, so a phone in landscape does not run short of memory
        val s = minOf(1f, 2000f / pageW(i))
        val w = (pageW(i) * s).toInt().coerceAtLeast(1); val h = (pageH(i) * s).toInt().coerceAtLeast(1)
        act.render(i, w, h, baseScale * s, 0f, 0f) { bmp ->
            pending.remove(i)
            if (bmp == null) return@render
            if (gen != generation) { bmp.recycle(); return@render }
            cache.put(i, bmp)
            invalidate()
        }
    }

    // ------------------------------------------------------------------ touch

    private val scale = ScaleGestureDetector(act, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoomAround((zoom * d.scaleFactor).coerceIn(1f, maxZoom), d.focusX, d.focusY)
            return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) = dropSharp()
    })

    private val gestures = GestureDetector(act, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { scroller.forceFinished(true); return true }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            offX += dx; offY += dy
            clamp(); invalidate()
            removeCallbacks(sharpen)
            return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            val maxX = maxOf(0f, width * zoom - width).toInt()
            val maxY = maxOf(0f, totalH * zoom - height).toInt()
            scroller.fling(offX.toInt(), offY.toInt(), -vx.toInt(), -vy.toInt(), 0, maxX, 0, maxY)
            postInvalidateOnAnimation()
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomAround(if (zoom < 1.5f) 2.5f else 1f, e.x, e.y)
            dropSharp()
            return true
        }
    })

    private fun zoomAround(z: Float, fx: Float, fy: Float) {
        if (z == zoom) return
        offX = (offX + fx) * (z / zoom) - fx
        offY = (offY + fy) * (z / zoom) - fy
        zoom = z
        clamp()
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scale.onTouchEvent(e)
        if (!scale.isInProgress) gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (scroller.isFinished) dropSharp()
        }
        return true
    }
}
