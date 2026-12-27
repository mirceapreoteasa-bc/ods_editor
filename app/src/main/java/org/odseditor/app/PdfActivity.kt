package org.odseditor.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.odseditor.pdf.Box
import org.odseditor.pdf.FieldKind
import org.odseditor.pdf.Fit
import org.odseditor.pdf.FontNames
import org.odseditor.pdf.FormField
import org.odseditor.pdf.HAlign
import org.odseditor.pdf.History
import org.odseditor.pdf.LaidOut
import org.odseditor.pdf.Overlay
import org.odseditor.pdf.PageSpace
import org.odseditor.pdf.PdfDoc
import org.odseditor.pdf.PdfLockedException
import org.odseditor.pdf.Shape
import org.odseditor.pdf.ShapeKind
import org.odseditor.pdf.Snapshot
import org.odseditor.pdf.TextBox
import org.odseditor.pdf.TextLayout
import org.odseditor.pdf.TextStyle
import org.odseditor.pdf.TtfFonts
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Shows a PDF with Android's own PDF drawer (PdfRenderer): pages one under the other, scroll with
 * one finger, pinch or double-tap to zoom. It opens VIEW ONLY; Start Editing loads the file into
 * PDFBox (PdfBox-Android) to fill its form fields, add text boxes and draw with a finger. Save
 * writes them into the file ([PdfDoc.save]); until then they are a list drawn over the pages.
 */
class PdfActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_NAME = "name"
        /** Start from the recovery copy ([PdfRecovery]): editing, with the kept changes. */
        const val EXTRA_RECOVER = "recover"
        /** Result: the user pressed Open… and wants the file picker. */
        const val RESULT_OPEN_OTHER = Activity.RESULT_FIRST_USER + 1
        private const val REQ_SAVE_AS = 1
    }

    /** All PdfRenderer calls happen on this one thread (it is not thread-safe). */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    /** All PDFBox work happens on this one. */
    private val pdfbox: ExecutorService = Executors.newSingleThreadExecutor()
    private var renderer: PdfRenderer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var copy: File? = null
    private lateinit var view: PdfPageView
    private lateinit var status: TextView
    private lateinit var bars: LinearLayout
    private lateinit var panel: LinearLayout
    private var name = "PDF"
    private var uri: Uri? = null
    private lateinit var recovery: PdfRecovery

    val fonts: TtfFonts by lazy { TtfFonts { f -> assets.open("fonts/$f").use { it.readBytes() } } }
    private val typefaces = HashMap<String, Typeface>()

    // ------------------------------------------------------------------ editing state
    enum class Tool { SELECT, TEXT, PEN, HIGHLIGHT }

    var editing = false; private set
    var busy = false; private set
    /** The PDF opened in PDFBox; only touched on the [pdfbox] thread. */
    private var doc: PdfDoc? = null
    /** The file [doc] was read from (a copy in the app's cache). */
    private var source: File? = null
    private var sourceNo = 0
    var spaces: List<PageSpace> = emptyList(); private set
    var fields: List<FormField> = emptyList(); private set
    private var fieldsByPage: Map<Int, List<FormField>> = emptyMap()
    var overlays: List<Overlay> = emptyList(); private set
    /** Form values typed in, by field name. */
    var form: Map<String, String> = emptyMap(); private set
    private val history = History()
    var selected = -1; private set
    var tool = Tool.SELECT; private set
    private var lastStyle = TextStyle()
    var penColor = 0xD32F2F; private set
    var highlightColor = 0xFFEB3B; private set
    private var askedSaveOver = false
    private var saveAsPending: Snapshot? = null

    private val snapshot get() = Snapshot(overlays, form)
    /** The form values that differ from the file. */
    fun changedForm(): Map<String, String> {
        val was = fields.associate { it.name to it.value }
        return form.filter { (k, v) -> was[k] != v }
    }
    val dirty get() = overlays.isNotEmpty() || changedForm().isNotEmpty()
    fun fieldsOn(page: Int) = fieldsByPage[page] ?: emptyList()
    fun valueOf(f: FormField) = form[f.name] ?: f.value

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val u = intent.data ?: run { finish(); return }
        // recovered changes whose file is not known: only Save As
        uri = u.takeIf { it.scheme != "file" }
        recovery = PdfRecovery(this)
        name = intent.getStringExtra(EXTRA_NAME) ?: u.lastPathSegment?.substringAfterLast('/') ?: "PDF"

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF9E9E9E.toInt()) }
        bars = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        root.addView(bars, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE); visibility = View.GONE }
        root.addView(panel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        Ui.keepClearOfBars(this)
        buildBars()
        if (intent.getBooleanExtra(EXTRA_RECOVER, false)) recover() else open(u)
    }

    // ------------------------------------------------------------------ buttons

    private val h get() = Ui.dp(this, 48f).toInt()

    private fun row(vararg buttons: Button): LinearLayout {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val p = Ui.dp(this@PdfActivity, 3f).toInt()
            setPadding(p, p, p, p)
            isBaselineAligned = false
        }
        for (b in buttons) {
            if (b.compoundDrawables.all { it == null } && b.foreground == null) Ui.shrinkToFit(b)
            r.addView(b, LinearLayout.LayoutParams(0, h, 1f).apply { marginEnd = Ui.dp(this@PdfActivity, 3f).toInt() })
        }
        return r
    }

    private fun btn(text: String, kind: Ui.Kind, click: () -> Unit) = Ui.button(this, text, kind) { if (!busy) click() }

    private fun buildBars() {
        bars.removeAllViews()
        val edit = btn("Start Editing", if (editing) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET) { if (!editing) startEditing() }
        Ui.withIcon(edit, R.drawable.ic_edit_grid)
        if (!editing) {
            bars.addView(row(
                btn("Open…", Ui.Kind.YELLOW_RED) { setResult(RESULT_OPEN_OTHER); finish() },
                edit,
                btn("Go to page", Ui.Kind.NAVY_VIOLET) { goToPage() },
                btn("Fit width", Ui.Kind.NAVY_VIOLET) { view.fitWidth() },
                btn("Close", Ui.Kind.EXIT) { leave { finish() } },
            ))
            return
        }
        val save = btn("Save", Ui.Kind.SAVE) { save() }
        Ui.withIcon(save, R.drawable.ic_save_floppy)
        val stop = btn("Stop Editing", Ui.Kind.STOP_SIGN) { stopEditing() }
        Ui.iconOnly(stop, R.drawable.ic_stop_sign)
        val undo = btn("Undo", Ui.Kind.UNDO) { undo() }
        Ui.withIcon(undo, R.drawable.ic_undo_arrow)
        undo.setOnLongClickListener { if (!busy) redo(); true }
        bars.addView(row(save, btn("Save As", Ui.Kind.YELLOW_RED) { saveAs() }, stop, btn("Go to page", Ui.Kind.NAVY_VIOLET) { goToPage() },
            btn("Close", Ui.Kind.EXIT) { leave { finish() } }))
        fun toolBtn(label: String, t: Tool) = btn(label, if (tool == t) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET) { setTool(if (tool == t) Tool.SELECT else t) }
        val pen = toolBtn("Pen", Tool.PEN)
        pen.setOnLongClickListener { if (!busy) Ui.pickColor(this, "Pen colour", null) { c -> if (c != null) { penColor = c; setTool(Tool.PEN) } }; true }
        val marker = toolBtn("Marker", Tool.HIGHLIGHT)
        marker.setOnLongClickListener { if (!busy) Ui.pickColor(this, "Marker colour", null) { c -> if (c != null) { highlightColor = c; setTool(Tool.HIGHLIGHT) } }; true }
        bars.addView(row(btn("Fill Form", Ui.Kind.NAVY_VIOLET) { fillForm(null) }, toolBtn("Text", Tool.TEXT), pen, marker, undo))
    }

    private fun setTool(t: Tool) {
        tool = t
        if (t != Tool.SELECT) select(-1)
        buildBars()
        updateStatus()
    }

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ opening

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
                sizesOf(r)
            }
            runOnUiThread { opened(r) }
        }
    }

    private fun sizesOf(r: PdfRenderer): FloatArray {
        val sizes = FloatArray(r.pageCount * 2)
        for (i in 0 until r.pageCount) r.openPage(i).use { p -> sizes[2 * i] = p.width.toFloat(); sizes[2 * i + 1] = p.height.toFloat() }
        return sizes
    }

    private fun opened(r: Result<FloatArray>, keepPage: Int = 0, then: (() -> Unit)? = null) {
        if (isFinishing || isDestroyed) return
        r.onSuccess { sizes ->
            if (sizes.isEmpty()) { fail("This PDF has no pages."); return@onSuccess }
            view.setPages(sizes, keepPage)
            updateStatus()
            then?.invoke()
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

    /** Shows [file] instead of what is shown now (after Save: the saved file). */
    private fun showFile(file: File, then: (() -> Unit)? = null) {
        val keep = view.currentPage()
        worker.execute {
            val r = runCatching {
                runCatching { renderer?.close() }; runCatching { pfd?.close() }
                val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                pfd = fd
                val rr = PdfRenderer(fd)
                renderer = rr
                sizesOf(rr)
            }
            runOnUiThread { opened(r, keep, then) }
        }
    }

    private fun fail(msg: String) {
        status.text = "$name — could not open"
        Ui.Builder(this).setTitle("Could not open").setMessage(msg)
            .setPositiveButton("OK") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private var page = 0
    fun pageChanged(page: Int, count: Int) {
        this.page = page
        updateStatus()
    }

    fun updateStatus() {
        if (busy) return
        val count = view.pageCount
        val where = if (count > 0) " — page ${page + 1} / $count" else ""
        status.text = if (!editing) "VIEW ONLY · $name$where" else {
            val hint = when (tool) {
                Tool.TEXT -> "Text: drag a box on the page"
                Tool.PEN -> "Pen: draw with one finger"
                Tool.HIGHLIGHT -> "Marker: draw over text with one finger"
                Tool.SELECT -> "EDITING"
            }
            "$hint · $name${if (dirty) " *" else ""}$where"
        }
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
                if (index >= r.pageCount) return@runCatching null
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

    // ------------------------------------------------------------------ start / stop editing

    private fun setBusy(b: Boolean, text: String? = null) {
        busy = b
        if (b && text != null) status.text = text
        if (!b) updateStatus()
    }

    /** The editing copy number [n] in the cache. */
    private fun sourceFile(n: Int) = File(cacheDir, "edit-$n.pdf")

    private fun startEditing(from: File? = null, kept: Snapshot? = null) {
        val u = uri
        if (u == null && from == null) return
        setBusy(true, "$name — getting ready to edit…")
        pdfbox.execute {
            val r = runCatching {
                PDFBoxResourceLoader.init(applicationContext)
                // the editing copy: the file is read once, and Save can write over it later
                cacheDir.listFiles()?.filter { it.name.startsWith("edit-") }?.forEach { it.delete() }
                sourceNo = 0
                val src = sourceFile(0)
                if (from != null) from.copyTo(src, true)
                else (contentResolver.openInputStream(u!!) ?: throw IllegalStateException("The file could not be read")).use { i -> src.outputStream().use { i.copyTo(it) } }
                loadDoc(src)
            }
            runOnUiThread {
                setBusy(false)
                r.onSuccess { info ->
                    editing = true
                    tool = Tool.SELECT
                    overlays = kept?.overlays ?: emptyList()
                    form = kept?.form ?: emptyMap()
                    history.clear()
                    askedSaveOver = false
                    buildBars(); updateStatus(); view.invalidate()
                    val notes = ArrayList<String>()
                    if (info.locked) notes.add("This PDF is locked against changes. The copy you save will not have the lock.")
                    if (info.signed) notes.add("This PDF is signed. Saving changes makes the signature invalid.")
                    if (info.xfa) notes.add("Its form is of a kind (XFA) the app cannot fill. Text boxes and the pen still work.")
                    if (info.pagesDiffer) notes.add("Android shows this PDF with a different number of pages than it has. Text boxes may not land where you put them.")
                    if (notes.isNotEmpty()) Ui.message(this, "Editing $name", notes.joinToString("\n\n"))
                    else if (kept == null) toast(if (fields.any { it.fillable }) "Editing on. Fill Form lists the form's fields." else "Editing on. Text: drag a box on the page.")
                    if (kept != null) toast("Recovered. Save to keep the changes in the file.")
                }.onFailure { e ->
                    Ui.message(this, "Cannot edit this PDF", when (e) {
                        is PdfLockedException -> e.message!!
                        is OutOfMemoryError -> "This PDF is too large to edit on this phone."
                        is SecurityException -> "This app may no longer read this file. Open it again with File explorer."
                        else -> "PDFBox could not read it: ${e.message ?: e}"
                    })
                }
            }
        }
    }

    private class Loaded(val locked: Boolean, val signed: Boolean, val xfa: Boolean, val pagesDiffer: Boolean)

    /** Opens [src] in PDFBox (on the pdfbox thread) and reads its pages and fields. */
    private fun loadDoc(src: File): Loaded {
        runCatching { doc?.close() }
        val scratch = File(cacheDir, "pdfbox").apply { mkdirs() }
        val d = PdfDoc.open(src, scratch)
        doc = d
        source = src
        val sp = (0 until d.pageCount).map { d.space(it) }
        val read = d.form()
        runOnUiThread {
            spaces = sp
            fields = read.fields
            fieldsByPage = read.fields.flatMap { f -> f.boxes.map { it.first to f } }.groupBy({ it.first }, { it.second }).mapValues { (_, v) -> v.distinct() }
        }
        return Loaded(d.wasLocked, read.signed, read.xfa, sp.size != view.pageCount)
    }

    private fun stopEditing() {
        leave {
            editing = false
            select(-1)
            overlays = emptyList(); form = emptyMap(); history.clear()
            pdfbox.execute { runCatching { doc?.close() }; doc = null }
            recovery.clear()
            buildBars(); updateStatus(); view.invalidate()
        }
    }

    /** Runs [then] once unsaved changes are saved or dropped (asks first). */
    private fun leave(then: () -> Unit) {
        if (!editing || !dirty) { then(); return }
        Ui.Builder(this).setTitle("Save the changes?")
            .setMessage("$name has changes that are not saved.")
            .setPositiveButton("Save") { _, _ -> save(after = then) }
            .setNeutralButton("Don't save") { _, _ -> overlays = emptyList(); form = emptyMap(); recovery.clear(); then() }
            .setNegativeButton("Cancel", null).show()
    }

    @Deprecated("Back asks before dropping changes")
    override fun onBackPressed() {
        if (busy) return
        if (selected >= 0) { select(-1); return }
        if (editing && tool != Tool.SELECT) { setTool(Tool.SELECT); return }
        leave { finish() }
    }

    // ------------------------------------------------------------------ changes

    /** Every change: keep the state before it for Undo, then do it. */
    private fun change(block: () -> Unit) {
        history.checkpoint(snapshot)
        block()
        changed()
    }

    private fun changed() {
        view.invalidate()
        updateStatus()
        keepRecovery()
    }

    private fun replace(i: Int, o: Overlay) {
        if (i !in overlays.indices) return
        overlays = overlays.toMutableList().also { it[i] = o }
    }

    fun overlayAt(page: Int, x: Float, y: Float, slack: Float): Int {
        for (i in overlays.indices.reversed()) {
            val o = overlays[i]
            if (o.page == page && o is TextBox && o.box.contains(x, y, slack)) return i
        }
        for (i in overlays.indices.reversed()) {
            val o = overlays[i]
            if (o.page == page && o is Shape && o.bounds.contains(x, y, slack)) return i
        }
        return -1
    }

    fun fieldAt(page: Int, x: Float, y: Float): FormField? =
        fieldsOn(page).firstOrNull { f -> f.fillable && f.boxes.any { (p, b) -> p == page && b.contains(x, y) } }

    fun addTextBox(page: Int, box: Box) {
        change { overlays = overlays + TextBox(page, box, "", lastStyle) }
        tool = Tool.SELECT
        buildBars()
        select(overlays.size - 1, keyboard = true)
    }

    fun addStroke(page: Int, points: List<Float>) {
        val s = if (tool == Tool.HIGHLIGHT) Shape.highlight(page, points, highlightColor) else Shape(page, ShapeKind.PEN, points, penColor, 2.5f)
        change { overlays = overlays + s }
    }

    /** A move or resize starts: one Undo step for the whole drag. */
    fun beginDrag() = history.checkpoint(snapshot)

    fun dragTo(i: Int, o: Overlay) { replace(i, o); view.invalidate() }

    fun endDrag() { updateStatus(); keepRecovery() }

    private fun undo() {
        val s = history.undo(snapshot) ?: run { toast("Nothing to undo"); return }
        restore(s)
    }

    private fun redo() {
        val s = history.redo(snapshot) ?: run { toast("Nothing to redo"); return }
        restore(s)
        toast("Redone")
    }

    private fun restore(s: Snapshot) {
        select(-1)
        overlays = s.overlays; form = s.form
        changed()
    }

    // ------------------------------------------------------------------ selection and the style panel

    private var editor: EditText? = null
    private var typingChecked = false
    private var settingText = false

    fun select(i: Int, keyboard: Boolean = false) {
        // a text box left empty goes away
        val old = overlays.getOrNull(selected)
        if (old is TextBox && old.text.isBlank() && selected != i) {
            overlays = overlays.toMutableList().also { it.removeAt(selected) }
            if (i > selected) return select(i - 1, keyboard)
        }
        selected = if (i in overlays.indices) i else -1
        typingChecked = false
        buildPanel(keyboard)
        view.invalidate()
        updateStatus()
    }

    private fun hideKeyboard() {
        editor?.let { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(it.windowToken, 0) }
    }

    private fun buildPanel(keyboard: Boolean) {
        hideKeyboard()
        panel.removeAllViews()
        editor = null
        val o = overlays.getOrNull(selected)
        if (o == null) { panel.visibility = View.GONE; return }
        panel.visibility = View.VISIBLE
        val del = btn("Delete", Ui.Kind.STOP) { val i = selected; selected = -1; change { overlays = overlays.toMutableList().also { it.removeAt(i) } }; buildPanel(false) }
        val done = btn("Done", Ui.Kind.GO) { select(-1) }
        when (o) {
            is Shape -> panel.addView(row(
                btn("Colour", Ui.Kind.NAVY_VIOLET) { Ui.pickColor(this, "Colour", null) { c -> if (c != null) restyleShape { it.copy(color = c) } } },
                btn("Thinner", Ui.Kind.NAVY_VIOLET) { restyleShape { it.copy(width = maxOf(0.5f, it.width / 1.5f)) } },
                btn("Thicker", Ui.Kind.NAVY_VIOLET) { restyleShape { it.copy(width = minOf(40f, it.width * 1.5f)) } },
                del, done,
            ))
            is TextBox -> {
                val st = o.style
                panel.addView(row(
                    btn(FontNames.label(st.font), Ui.Kind.NAVY_VIOLET) {
                        Ui.choose(this, "Font", FontNames.all.map { FontNames.label(it) }) { k -> restyle { it.copy(font = FontNames.all[k]) } }
                    },
                    btn("Size −", Ui.Kind.NAVY_VIOLET) { restyle { it.copy(size = maxOf(4f, if (it.size > 12) it.size - 2 else it.size - 1)) } },
                    btn("${fmt(st.size)} pt", Ui.Kind.NAVY_VIOLET) {
                        val sizes = listOf(6f, 8f, 9f, 10f, 11f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 36f, 48f, 72f)
                        Ui.choose(this, "Size", sizes.map { "${fmt(it)} pt" }) { k -> restyle { it.copy(size = sizes[k]) } }
                    },
                    btn("Size +", Ui.Kind.NAVY_VIOLET) { restyle { it.copy(size = minOf(144f, if (it.size >= 12) it.size + 2 else it.size + 1)) } },
                    btn("B", if (st.bold) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET) { restyle { it.copy(bold = !it.bold) } },
                    btn("I", if (st.italic) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET) { restyle { it.copy(italic = !it.italic) } },
                ))
                panel.addView(row(
                    btn("Colour", Ui.Kind.NAVY_VIOLET) { Ui.pickColor(this, "Text colour", null) { c -> if (c != null) restyle { it.copy(color = c) } } },
                    btn(st.align.label, Ui.Kind.NAVY_VIOLET) { restyle { it.copy(align = HAlign.entries[(it.align.ordinal + 1) % HAlign.entries.size]) } },
                    btn(if (st.fit == Fit.WRAP) "Wrap" else "Shrink", if (st.fit == Fit.SHRINK) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET) {
                        restyle { it.copy(fit = if (it.fit == Fit.WRAP) Fit.SHRINK else Fit.WRAP) }
                    },
                    btn("White back", if (st.background != null) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET) {
                        restyle { it.copy(background = if (it.background == null) 0xFFFFFF else null) }
                    },
                    del,
                ))
                val e = EditText(this).apply {
                    setText(o.text)
                    hint = "Type the text here"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                    maxLines = 3
                    textSize = 18f
                    setTextColor(Color.BLACK)
                    setSelection(text.length)
                }
                e.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        if (settingText) return
                        val t = overlays.getOrNull(selected) as? TextBox ?: return
                        if (!typingChecked) { history.checkpoint(snapshot); typingChecked = true }
                        replace(selected, t.copy(text = s.toString()))
                        view.invalidate(); updateStatus(); keepRecovery()
                    }
                })
                editor = e
                val last = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false
                    val p = Ui.dp(this@PdfActivity, 3f).toInt(); setPadding(p, 0, p, p)
                    addView(e, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 4f))
                    addView(done, LinearLayout.LayoutParams(0, h, 1f))
                }
                panel.addView(last)
                if (keyboard) {
                    e.requestFocus()
                    e.post { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(e, InputMethodManager.SHOW_IMPLICIT) }
                }
            }
        }
    }

    private fun fmt(f: Float) = if (f % 1f == 0f) f.toInt().toString() else f.toString()

    private fun restyle(f: (TextStyle) -> TextStyle) {
        val t = overlays.getOrNull(selected) as? TextBox ?: return
        val st = f(t.style)
        lastStyle = st
        val keepKeyboard = editor?.hasFocus() == true
        change { replace(selected, t.copy(style = st)) }
        buildPanel(keepKeyboard)
    }

    private fun restyleShape(f: (Shape) -> Shape) {
        val s = overlays.getOrNull(selected) as? Shape ?: return
        val n = f(s)
        if (n.kind == ShapeKind.PEN) penColor = n.color else highlightColor = n.color
        change { replace(selected, n) }
    }

    // ------------------------------------------------------------------ drawing helpers for the view

    private val layouts = object : LruCache<TextBox, LaidOut>(200) {}

    fun layout(t: TextBox): LaidOut = layouts.get(t) ?: TextLayout.layout(t, fonts).also { layouts.put(t, it) }

    fun typeface(st: TextStyle): Typeface {
        val file = FontNames.file(st.font, st.bold, st.italic)
        return typefaces.getOrPut(file) { Typeface.createFromAsset(assets, "fonts/$file") }
    }

    // ------------------------------------------------------------------ form

    /** The Fill Form page: one row per field (or only [only], tapped on the page). */
    fun fillForm(only: FormField?) {
        val list = only?.let { listOf(it) } ?: fields.filter { it.fillable }
        if (list.isEmpty()) {
            Ui.message(this, "Fill Form", if (fields.isEmpty()) "This PDF has no form fields." else "This PDF's fields cannot be filled here (signatures, buttons and read-only fields).")
            return
        }
        select(-1)
        val values = LinkedHashMap<String, String>()
        for (f in list) values[f.name] = valueOf(f)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = Ui.dp(this@PdfActivity, 14f).toInt(); setPadding(p, 0, p, p)
        }
        val skipped = fields.count { !it.fillable }
        if (only == null && skipped > 0) box.addView(Ui.label(this, "$skipped field${if (skipped == 1) "" else "s"} cannot be filled here (signatures, buttons, read only).", 13f))
        var dlg: androidx.appcompat.app.AlertDialog? = null
        for (f in list) {
            val title = Ui.label(this, f.label + if (f.page >= 0 && only == null) "   (page ${f.page + 1})" else "", 15f).apply {
                setTypeface(typeface, Typeface.BOLD); setPadding(0, Ui.dp(this@PdfActivity, 12f).toInt(), 0, Ui.dp(this@PdfActivity, 4f).toInt())
            }
            box.addView(title)
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            val input: View = when (f.kind) {
                FieldKind.TEXT -> EditText(this).apply {
                    setText(values[f.name])
                    textSize = 17f; setTextColor(Color.BLACK)
                    inputType = InputType.TYPE_CLASS_TEXT or (if (f.multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
                    if (f.multiline) maxLines = 4 else isSingleLine = true
                    if (f.maxLen > 0) filters = arrayOf(InputFilter.LengthFilter(f.maxLen))
                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                        override fun afterTextChanged(s: Editable?) { values[f.name] = s.toString() }
                    })
                }
                FieldKind.CHECK -> {
                    lateinit var b: Button
                    fun look() { val on = values[f.name] != FormField.OFF && values[f.name]!!.isNotEmpty(); b.text = if (on) "☑  Ticked" else "☐  Not ticked"; Ui.style(b, if (on) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET) }
                    b = Ui.button(this, "", Ui.Kind.NAVY_VIOLET) {
                        values[f.name] = if (values[f.name] != FormField.OFF && values[f.name]!!.isNotEmpty()) FormField.OFF else f.onValue
                        look()
                    }
                    look(); b
                }
                else -> {
                    lateinit var b: Button
                    fun shown(v: String) = if (v.isEmpty() || v == FormField.OFF) "(none chosen)" else f.optionLabels.getOrNull(f.options.indexOf(v))?.takeIf { it.isNotBlank() } ?: v
                    b = Ui.button(this, shown(values[f.name]!!) + "  ▾", Ui.Kind.NAVY_VIOLET) {
                        val labels = f.options.mapIndexed { i, o -> f.optionLabels.getOrNull(i)?.takeIf { it.isNotBlank() } ?: o } + "(none)"
                        Ui.choose(this, f.label, labels) { k ->
                            values[f.name] = if (k == f.options.size) (if (f.kind == FieldKind.RADIO) FormField.OFF else "") else f.options[k]
                            b.text = shown(values[f.name]!!) + "  ▾"
                        }
                    }
                    b
                }
            }
            line.addView(input, LinearLayout.LayoutParams(0, if (input is Button) h else ViewGroup.LayoutParams.WRAP_CONTENT, 3f))
            if (only == null && f.page >= 0) line.addView(Ui.button(this, "Show", Ui.Kind.NAVY_VIOLET) {
                dlg?.dismiss(); apply(values); view.showBox(f.page, f.boxes[0].second)
            }, LinearLayout.LayoutParams(0, h, 1f).apply { marginStart = Ui.dp(this@PdfActivity, 6f).toInt() })
            box.addView(line)
        }
        dlg = Ui.Builder(this).setTitle(if (only != null) "Fill in" else "Fill Form").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Done") { _, _ -> apply(values) }
            .setNegativeButton("Cancel", null).create()
        dlg.show()
    }

    private fun apply(values: Map<String, String>) {
        val next = form.toMutableMap()
        for ((k, v) in values) next[k] = v
        if (next.filter { (k, v) -> form[k] ?: fields.firstOrNull { it.name == k }?.value != v }.isEmpty()) return
        change { form = next }
    }

    // ------------------------------------------------------------------ saving

    private fun save(after: (() -> Unit)? = null) {
        if (!dirty) { toast("No changes to save"); after?.invoke(); return }
        if (uri == null) { saveAs(); return }
        if (askedSaveOver) { write(null, after); return }
        Ui.Builder(this, navy = setOf("Save As a copy")).setTitle("Save over $name?")
            .setMessage("The text boxes, drawings and form values are written into the PDF. Text boxes and drawings cannot be moved after that.\n\nTo keep the PDF as it is, save a copy instead.")
            .setPositiveButton("Save") { _, _ -> askedSaveOver = true; write(null, after) }
            .setNeutralButton("Save As a copy") { _, _ -> saveAs() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun saveAs() {
        select(-1)
        val base = name.let { if (it.endsWith(".pdf", true)) it.dropLast(4) else it } + (if (dirty) " (edited)" else "") + ".pdf"
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            putExtra(Intent.EXTRA_TITLE, base)
        }
        @Suppress("DEPRECATION") startActivityForResult(i, REQ_SAVE_AS)
    }

    @Deprecated("plain startActivityForResult keeps this simple")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SAVE_AS || resultCode != Activity.RESULT_OK) return
        val target = data?.data ?: return
        runCatching { contentResolver.takePersistableUriPermission(target, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        write(target, null)
    }

    /** Writes the changes into the file ([target], or the open one), then goes on from the saved file. */
    private fun write(target: Uri?, after: (() -> Unit)?) {
        select(-1)
        val dest = target ?: uri ?: return
        val snap = snapshot
        val values = changedForm()
        setBusy(true, "Saving $name…")
        pdfbox.execute {
            val out = File(cacheDir, "edit-out.pdf")
            val r = runCatching {
                val d = doc ?: throw IllegalStateException("The PDF is not open for editing")
                val failed = d.save(out, snap.overlays, values, fonts)
                val stream = runCatching { contentResolver.openOutputStream(dest, "wt") }.getOrNull() ?: contentResolver.openOutputStream(dest, "w")
                    ?: throw IllegalStateException("The file could not be opened for writing")
                stream.use { o -> out.inputStream().use { it.copyTo(o) } }
                failed
            }
            // go on from the saved file, or (when saving failed) from the one before: the changes stay
            val next = if (r.isSuccess) sourceFile(++sourceNo).also { out.renameTo(it) } else source
            val reload = runCatching { loadDoc(next!!) }
            runOnUiThread {
                setBusy(false)
                r.onSuccess { failed ->
                    if (target != null) { uri = target; name = displayName(target) ?: name; Prefs(this).addRecent(target, name) }
                    overlays = emptyList(); form = emptyMap(); history.clear()
                    recovery.clear()
                    view.invalidate(); updateStatus()
                    showFile(next!!)
                    cacheDir.listFiles()?.filter { it.name.startsWith("edit-") && it != next }?.forEach { it.delete() }
                    if (failed.isNotEmpty()) Ui.message(this, "Saved $name", "These fields could not be drawn by the app; other PDF viewers will show their values: ${failed.joinToString(", ")}.")
                    else toast("Saved $name")
                    after?.invoke()
                }.onFailure { e ->
                    val why = when (e) {
                        is SecurityException -> "This app may not write to this file (it was opened from another app)."
                        is OutOfMemoryError -> "The phone ran out of memory."
                        else -> e.message ?: e.toString()
                    }
                    Ui.Builder(this).setTitle("Could not save").setMessage("$why\n\nYour changes are still here. Save As saves a copy somewhere else.")
                        .setPositiveButton("Save As") { _, _ -> saveAs() }
                        .setNegativeButton("Cancel", null).show()
                }
                reload.onFailure { e -> Ui.message(this, "Editing stopped", "The PDF could not be read again: ${e.message ?: e}"); editing = false; buildBars(); updateStatus() }
            }
        }
    }

    private fun displayName(u: Uri): String? = runCatching {
        contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    // ------------------------------------------------------------------ recovery copy

    private val recoveryTick = Runnable { writeRecovery() }

    /** Writes the recovery copy a little after the last change. */
    private fun keepRecovery() {
        view.removeCallbacks(recoveryTick)
        view.postDelayed(recoveryTick, 3000)
    }

    private fun writeRecovery() {
        if (!editing) return
        val src = source ?: return
        if (!dirty) { pdfbox.execute { recovery.clear() }; return }
        val s = snapshot; val u = uri; val n = name
        pdfbox.execute { runCatching { recovery.write(src, u, n, s) } }
    }

    private fun recover() {
        val info = recovery.info() ?: run { finish(); return }
        name = info.name
        val kept = runCatching { recovery.snapshot() }.getOrNull()
        val file = File(cacheDir, "view.pdf")
        recovery.source.copyTo(file, true)
        copy = file
        showFile(file) { startEditing(from = file, kept = kept) }
    }

    override fun onStop() {
        view.removeCallbacks(recoveryTick)
        writeRecovery()
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.execute {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            copy?.delete()
        }
        worker.shutdown()
        pdfbox.execute { runCatching { doc?.close() } }
        pdfbox.shutdown()
    }
}

/** The pages, one under the other, with scrolling and zoom; while editing, the overlays on them. */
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

    fun setPages(s: FloatArray, keepPage: Int = 0) {
        sizes = s
        lastPage = -1
        relayout(keepPage = keepPage.coerceIn(0, maxOf(0, pageCount - 1)))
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

    /** Scrolls so that [box] (shown points) on page [p] is in the upper part of the screen. */
    fun showBox(p: Int, box: Box) {
        if (p !in 0 until pageCount) return
        scroller.forceFinished(true)
        val k = kOf(p) / zoom
        offY = (tops[p] + box.y * k) * zoom - height / 4f
        offX = (pageLeft(p) + box.x * k) * zoom - width / 4f
        clamp(); dropSharp(); invalidate()
    }

    fun currentPage(): Int {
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
            val r = pageRect(i)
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

    /** Where page [i] is on the screen now. */
    private fun pageRect(i: Int) = RectF(pageLeft(i) * zoom - offX, tops[i] * zoom - offY, (pageLeft(i) + pageW(i)) * zoom - offX, (tops[i] + pageH(i)) * zoom - offY)

    /** Screen pixels per shown PDF point on page [i]. */
    private fun kOf(i: Int): Float {
        val sp = act.spaces.getOrNull(i) ?: return baseScale * zoom
        return pageW(i) * zoom / sp.width
    }

    /** The page under screen point ([x], [y]) (the nearest one), and the point in its shown coordinates. */
    private fun pageAt(x: Float, y: Float): Triple<Int, Float, Float>? {
        if (pageCount == 0) return null
        val docY = (offY + y) / zoom
        var p = 0
        while (p + 1 < pageCount && tops[p + 1] - gap / 2 <= docY) p++
        val r = pageRect(p); val k = kOf(p)
        return Triple(p, (x - r.left) / k, (y - r.top) / k)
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
            val r = pageRect(i)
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
        if (act.editing) for (i in pages) drawEdits(canvas, i)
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

    // ------------------------------------------------------------------ drawing the edits

    private val fieldFill = Paint().apply { color = 0x2A2196F3 }
    private val fieldLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x902196F3.toInt(); style = Paint.Style.STROKE; strokeWidth = 2f }
    private val white = Paint().apply { color = Color.WHITE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD50000.toInt(); style = Paint.Style.STROKE; strokeWidth = 3f; pathEffect = DashPathEffect(floatArrayOf(14f, 8f), 0f) }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x991A237E.toInt() }
    private val newBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A237E.toInt(); style = Paint.Style.STROKE; strokeWidth = 3f; pathEffect = DashPathEffect(floatArrayOf(10f, 6f), 0f) }
    private val handleR get() = Ui.dp(act, 7f)

    private fun drawEdits(c: Canvas, i: Int) {
        val r = pageRect(i); val k = kOf(i)
        fun rect(b: Box) = RectF(r.left + b.x * k, r.top + b.y * k, r.left + b.right * k, r.top + b.bottom * k)
        // form fields: tinted; the ones with a new value show it
        for (f in act.fieldsOn(i)) {
            if (!f.fillable) continue
            val v = act.valueOf(f)
            val changed = v != f.value
            f.boxes.forEachIndexed { j, (p, b) ->
                if (p != i) return@forEachIndexed
                val rr = rect(b)
                if (changed) c.drawRect(rr, white)
                c.drawRect(rr, fieldFill); c.drawRect(rr, fieldLine)
                if (!changed) return@forEachIndexed
                val shown = when (f.kind) {
                    FieldKind.CHECK -> if (v != FormField.OFF && v.isNotEmpty()) "✓" else ""
                    FieldKind.RADIO -> if (f.boxNames.getOrNull(j) == v) "●" else ""
                    FieldKind.CHOICE, FieldKind.LIST -> f.optionLabels.getOrNull(f.options.indexOf(v))?.takeIf { it.isNotBlank() } ?: v
                    else -> v
                }
                if (shown.isEmpty()) return@forEachIndexed
                textPaint.typeface = Typeface.SANS_SERIF; textPaint.textScaleX = 1f; textPaint.color = Color.BLACK
                val check = f.kind == FieldKind.CHECK || f.kind == FieldKind.RADIO
                textPaint.textSize = if (check) rr.height() * 0.85f else minOf(rr.height() * 0.7f, 12f * k)
                c.save(); c.clipRect(rr)
                if (check) { textPaint.textAlign = Paint.Align.CENTER; c.drawText(shown, rr.centerX(), rr.centerY() + textPaint.textSize * 0.35f, textPaint); textPaint.textAlign = Paint.Align.LEFT }
                else {
                    var y = rr.top + textPaint.textSize
                    for (line in shown.split('\n')) { c.drawText(line, rr.left + 2 * k, if (f.multiline) y else rr.centerY() + textPaint.textSize * 0.35f, textPaint); y += textPaint.textSize * 1.15f }
                }
                c.restore()
            }
        }
        act.overlays.forEachIndexed { n, o ->
            if (o.page != i) return@forEachIndexed
            when (o) {
                is TextBox -> drawText(c, o, rect(o.box), k)
                is Shape -> drawShape(c, o, r, k)
            }
            if (n == act.selected) {
                val b = rect(o.bounds)
                c.drawRect(b, selPaint)
                if (o is TextBox) for ((x, y) in listOf(b.left to b.top, b.right to b.top, b.left to b.bottom, b.right to b.bottom)) c.drawCircle(x, y, handleR, handlePaint)
            }
        }
        // what the finger is making now
        when (val d = drag) {
            is Drag.NewBox -> if (d.page == i) c.drawRect(rect(Box.corners(d.x0, d.y0, d.x1, d.y1)), newBoxPaint)
            is Drag.Stroke -> if (d.page == i) drawShape(c, d.shape(act), r, k)
            else -> {}
        }
    }

    private fun drawText(c: Canvas, t: TextBox, rr: RectF, k: Float) {
        val st = t.style
        st.background?.let { bg -> c.drawRect(rr, Paint().apply { color = 0xFF000000.toInt() or bg }) }
        st.border?.let { line -> c.drawRect(rr, Paint().apply { color = 0xFF000000.toInt() or line; style = Paint.Style.STROKE; strokeWidth = 0.75f * k }) }
        if (t.text.isBlank()) { c.drawRect(rr, newBoxPaint); return }
        val lay = act.layout(t)
        c.save(); c.clipRect(rr)
        textPaint.typeface = act.typeface(st)
        textPaint.textSize = lay.size * k
        textPaint.color = 0xFF000000.toInt() or st.color
        for (line in lay.lines) {
            if (line.text.isEmpty()) continue
            // the same width as in the PDF (fontbox measured it), so lines break and align alike
            textPaint.textScaleX = 1f
            val m = textPaint.measureText(line.text)
            if (m > 0) textPaint.textScaleX = (line.width * k / m).coerceIn(0.5f, 2f)
            val x = rr.left + line.x * k; val y = rr.top + line.baseline * k
            c.drawText(line.text, x, y, textPaint)
            if (st.underline) c.drawRect(x, y + lay.size * 0.08f * k, x + line.width * k, y + lay.size * 0.13f * k, textPaint)
        }
        c.restore()
    }

    private fun drawShape(c: Canvas, s: Shape, r: RectF, k: Float) {
        val p = s.points
        if (p.size < 2) return
        val path = Path()
        path.moveTo(r.left + p[0] * k, r.top + p[1] * k)
        if (p.size == 2) path.lineTo(r.left + p[0] * k + 0.5f, r.top + p[1] * k)
        for (j in 1 until p.size / 2) path.lineTo(r.left + p[2 * j] * k, r.top + p[2 * j + 1] * k)
        linePaint.color = ((s.opacity * 255).toInt() shl 24) or s.color
        linePaint.strokeWidth = s.width * k
        c.drawPath(path, linePaint)
    }

    // ------------------------------------------------------------------ touch

    /** What one finger is doing while editing. */
    private sealed class Drag {
        class NewBox(val page: Int, val x0: Float, val y0: Float, var x1: Float, var y1: Float) : Drag()
        class Stroke(val page: Int, val points: ArrayList<Float>) : Drag() {
            fun shape(a: PdfActivity) = if (a.tool == PdfActivity.Tool.HIGHLIGHT) Shape.highlight(page, points, a.highlightColor) else Shape(page, ShapeKind.PEN, points, a.penColor, 2.5f)
        }
        class Move(val index: Int, val orig: Overlay, val x0: Float, val y0: Float, var started: Boolean = false) : Drag()
        /** [fx], [fy]: the corner that stays. */
        class Resize(val index: Int, val orig: TextBox, val fx: Float, val fy: Float, var started: Boolean = false) : Drag()
    }

    private var drag: Drag? = null
    private var downX = 0f
    private var downY = 0f

    private fun startDrag(x: Float, y: Float): Drag? {
        val (p, px, py) = pageAt(x, y) ?: return null
        val sp = act.spaces.getOrNull(p) ?: return null
        val cx = px.coerceIn(0f, sp.width); val cy = py.coerceIn(0f, sp.height)
        return when (act.tool) {
            PdfActivity.Tool.TEXT -> Drag.NewBox(p, cx, cy, cx, cy)
            PdfActivity.Tool.PEN, PdfActivity.Tool.HIGHLIGHT -> Drag.Stroke(p, arrayListOf(cx, cy))
            PdfActivity.Tool.SELECT -> {
                val o = act.overlays.getOrNull(act.selected) ?: return null
                if (o.page != p) return null
                val k = kOf(p)
                val slack = Ui.dp(act, 22f) / k
                if (o is TextBox) {
                    val b = o.box
                    for ((ax, ay) in listOf(b.x to b.y, b.right to b.y, b.x to b.bottom, b.right to b.bottom)) {
                        if (Math.abs(px - ax) <= slack && Math.abs(py - ay) <= slack)
                            return Drag.Resize(act.selected, o, if (ax == b.x) b.right else b.x, if (ay == b.y) b.bottom else b.y)
                    }
                }
                if (o.bounds.contains(px, py, slack / 2)) Drag.Move(act.selected, o, px, py) else null
            }
        }
    }

    private fun moveDrag(x: Float, y: Float) {
        val d = drag ?: return
        val (_, _, _) = pageAt(x, y) ?: return
        fun local(page: Int): Pair<Float, Float> {
            val r = pageRect(page); val k = kOf(page)
            val sp = act.spaces[page]
            return ((x - r.left) / k).coerceIn(0f, sp.width) to ((y - r.top) / k).coerceIn(0f, sp.height)
        }
        when (d) {
            is Drag.NewBox -> { val (px, py) = local(d.page); d.x1 = px; d.y1 = py }
            is Drag.Stroke -> {
                val (px, py) = local(d.page)
                val n = d.points.size
                // skip points closer than a pixel to the last one
                if (Math.hypot((px - d.points[n - 2]).toDouble(), (py - d.points[n - 1]).toDouble()) * kOf(d.page) >= 2) { d.points.add(px); d.points.add(py) }
            }
            is Drag.Move -> {
                val (px, py) = local(d.orig.page)
                if (!d.started) {
                    if (Math.hypot((x - downX).toDouble(), (y - downY).toDouble()) < Ui.dp(act, 6f)) return
                    d.started = true; act.beginDrag()
                }
                act.dragTo(d.index, d.orig.moved(px - d.x0, py - d.y0))
            }
            is Drag.Resize -> {
                val (px, py) = local(d.orig.page)
                if (!d.started) { d.started = true; act.beginDrag() }
                var b = Box.corners(d.fx, d.fy, px, py)
                if (b.w < 12f) b = b.copy(w = 12f, x = if (px < d.fx) d.fx - 12f else d.fx)
                if (b.h < 8f) b = b.copy(h = 8f, y = if (py < d.fy) d.fy - 8f else d.fy)
                act.dragTo(d.index, d.orig.copy(box = b))
            }
        }
        invalidate()
    }

    private fun endDrag() {
        val d = drag ?: return
        drag = null
        when (d) {
            is Drag.NewBox -> {
                val sp = act.spaces[d.page]
                var b = Box.corners(d.x0, d.y0, d.x1, d.y1)
                // a tap or a tiny drag: a box of the usual size there
                if (b.w < 15f || b.h < 10f) b = Box(d.x0.coerceAtMost(sp.width - 200f).coerceAtLeast(0f), d.y0.coerceAtMost(sp.height - 30f).coerceAtLeast(0f), minOf(200f, sp.width), minOf(30f, sp.height))
                act.addTextBox(d.page, b)
            }
            is Drag.Stroke -> act.addStroke(d.page, d.points.toList())
            is Drag.Move -> if (d.started) act.endDrag()
            is Drag.Resize -> if (d.started) act.endDrag()
        }
        invalidate()
    }

    private var lastFx = 0f
    private var lastFy = 0f

    private val scale = ScaleGestureDetector(act, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { lastFx = d.focusX; lastFy = d.focusY; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            // two fingers also move the page
            offX += lastFx - d.focusX; offY += lastFy - d.focusY
            lastFx = d.focusX; lastFy = d.focusY
            zoomAround((zoom * d.scaleFactor).coerceIn(1f, maxZoom), d.focusX, d.focusY)
            clamp(); invalidate()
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
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (!act.editing || act.busy || act.tool != PdfActivity.Tool.SELECT) return false
            val (p, px, py) = pageAt(e.x, e.y) ?: return false
            val i = act.overlayAt(p, px, py, Ui.dp(act, 10f) / kOf(p))
            if (i >= 0) { act.select(i, keyboard = false); return true }
            val f = act.fieldAt(p, px, py)
            if (f != null) { act.select(-1); act.fillForm(f); return true }
            act.select(-1)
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
        if (e.pointerCount > 1) {
            // a second finger: zoom / move, never draw
            if (drag != null) { drag = null; invalidate() }
            return true
        }
        if (act.editing && !act.busy) when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                drag = startDrag(e.x, e.y)
                if (drag != null) { scroller.forceFinished(true); return true }
            }
            MotionEvent.ACTION_MOVE -> if (drag != null) { moveDrag(e.x, e.y); return true }
            MotionEvent.ACTION_UP -> if (drag != null) {
                val d = drag
                // a tap on the selected box: not a move
                if (d is Drag.Move && !d.started) { drag = null; return true }
                endDrag(); return true
            }
            MotionEvent.ACTION_CANCEL -> if (drag != null) { drag = null; invalidate(); return true }
        }
        if (!scale.isInProgress) gestures.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (scroller.isFinished) dropSharp()
        }
        return true
    }
}
