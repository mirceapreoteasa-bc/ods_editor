package org.odseditor.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.odseditor.core.CellRange
import org.odseditor.core.CellRef
import org.odseditor.core.OdsDocument
import org.odseditor.core.OdsFormatException
import org.odseditor.core.OdsSheet
import org.odseditor.core.OdtDocument
import org.odseditor.core.ParaAlign
import org.odseditor.core.ParaKind
import org.odseditor.core.ListKind
import org.odseditor.core.StyleChange
import org.odseditor.core.formula.FormulaException
import org.odseditor.core.formula.FunctionList
import org.odseditor.core.formula.Syntax
import org.odseditor.core.convert.Csv
import org.odseditor.core.convert.Dbf
import org.odseditor.core.convert.DocFormat
import org.odseditor.core.convert.Formats
import org.odseditor.core.convert.TextEncoding
import java.util.concurrent.Executors

/** What stays open while the screen is rebuilt (the activity keeps no state of its own). */
object Session {
    /** The open spreadsheet; null while a text document is open. */
    var doc: OdsDocument? = null
    /** The open text document (.odt); null while a spreadsheet is open. */
    var text: OdtDocument? = null
    var textZoom = 1f
    var uri: Uri? = null
    var name: String = ""
    var sheet = 0
    var editing = false
    /** The kind of file it came from and is saved as with Save (.ods, .xlsx, .txt, ...). */
    var format: DocFormat = DocFormat.ODS
    /** Text files: character set and line endings to keep. */
    var encoding: TextEncoding? = null
    /** Markdown: the text as opened, so Save keeps the parts that were not changed. .rst: its source text. */
    var original: String? = null
    /** .dbf: the table as opened or last saved, into which Save writes the changed cells. */
    var dbf: Dbf.Table? = null
    /** .csv / .tsv: the file as opened or last saved; Save writes new text only for the cells that changed. */
    var csv: Csv.Table? = null
    /** .rst: true while [text] is its source text (to edit), false while it is shown formatted. */
    var source = false
    /** Formats whose "what is lost" note was already shown for this document. */
    val noted = HashSet<DocFormat>()
    var clip: Clip? = null
    var lastCopiedText: String? = null

    class ClipCell(val input: String, val formula: String?, val styleName: String?)
    class Clip(val doc: OdsDocument, val r0: Int, val c0: Int, val cells: List<List<ClipCell>>)
}

class MainActivity : AppCompatActivity(), SheetView.Listener, TextPane.Host {

    private lateinit var prefs: Prefs
    private lateinit var recovery: Recovery
    private lateinit var sheetView: SheetView
    private lateinit var input: EditText
    private lateinit var cellName: TextView
    private lateinit var status: TextView
    private lateinit var tabs: LinearLayout
    private lateinit var pane: TextPane
    private val buttons = HashMap<String, Button>()
    private val io = Executors.newSingleThreadExecutor()
    private var busy = false

    // ------------------------------------------------------------------ setup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Ui.keepClearOfBars(this)
        prefs = Prefs(this)
        recovery = Recovery(this)
        sheetView = findViewById(R.id.sheet)
        input = findViewById(R.id.input)
        cellName = findViewById(R.id.cellName)
        status = findViewById(R.id.status)
        tabs = findViewById(R.id.sheetTabs)
        sheetView.listener = this
        pane = TextPane(this, findViewById(R.id.docScroll), findViewById(R.id.docBox))
        buildToolbar()
        Ui.style(findViewById(R.id.ok), Ui.Kind.NAVY_VIOLET)
        findViewById<Button>(R.id.ok).setOnClickListener { commitInput(moveDown = false) }
        input.setOnEditorActionListener { _, actionId, ev ->
            if (actionId == EditorInfo.IME_ACTION_DONE || (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)) {
                commitInput(moveDown = true); true
            } else false
        }
        val freshStart = Session.doc == null && Session.text == null
        if (freshStart) {
            Session.doc = OdsDocument.newSpreadsheet(prefs.newDocDefaults())
            Session.uri = null
            Session.name = "New spreadsheet.ods"
            Session.format = DocFormat.ODS; Session.encoding = null; Session.original = null; Session.dbf = null; Session.csv = null; Session.source = false; Session.noted.clear()
        }
        showDocument(keepSelection = savedInstanceState != null)
        // the app was closed with unsaved changes: offer them back before anything else
        val kept = if (freshStart) recovery.info() else null
        val then = { offerPdfRecovery(freshStart) { handleViewIntent(intent) } }
        if (kept != null) offerRecovery(kept, then) else then()
    }

    // ------------------------------------------------------------------ recovery copy

    private val autosave = android.os.Handler(android.os.Looper.getMainLooper())
    private var keptVersion = -1L
    private var keptDoc: Any? = null
    private val autosaveTick = object : Runnable {
        override fun run() {
            keepRecoveryCopy()
            autosave.postDelayed(this, 60_000)
        }
    }

    /** Writes the recovery copy when there are unsaved changes it does not have yet; removes it when there are none. */
    private fun keepRecoveryCopy() {
        // while the kept copy is being offered, the (empty) open document must not replace or remove it
        if (busy || offeringRecovery) return
        if (textMode) pane.commit()
        val d: Any = Session.text ?: Session.doc ?: return
        val version = Session.text?.version ?: Session.doc!!.version
        if (!modifiedNow) {
            if (keptDoc != null || keptVersion != -1L) { keptDoc = null; keptVersion = -1L }
            io.execute { recovery.clear() }
            return
        }
        if (d === keptDoc && version == keptVersion) return
        val bytes = runCatching { Session.text?.save(markSaved = false) ?: Session.doc!!.save(markSaved = false) }.getOrNull() ?: return
        keptDoc = d; keptVersion = version
        val uri = Session.uri; val name = Session.name; val kind = if (textMode) "odt" else "ods"; val sheet = Session.sheet
        val format = Session.format; val enc = Session.encoding; val table = Session.dbf?.bytes ?: Session.csv?.bytes
        io.execute { runCatching { recovery.write(bytes, uri, name, kind, sheet, format, enc, table) } }
    }

    /** The document was saved or closed: the recovery copy is not needed. */
    private fun dropRecoveryCopy() {
        keptDoc = null; keptVersion = -1L
        io.execute { recovery.clear() }
    }

    private var offeringRecovery = false

    private fun offerRecovery(info: Recovery.Info, then: () -> Unit) {
        offeringRecovery = true
        val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(info.time))
        Ui.Builder(this).setTitle("Unsaved changes found")
            .setMessage("ods_editor was closed while ${info.name} had changes that were not saved.\n\nKept copy from $time.")
            .setCancelable(false)
            .setPositiveButton("Recover") { _, _ ->
                offeringRecovery = false
                val r = runCatching {
                    val bytes = recovery.bytes()
                    if (info.kind == "odt") OdtDocument.load(bytes) else OdsDocument.load(bytes)
                }
                r.onSuccess { d ->
                    if (d is OdtDocument) { Session.text = d; Session.doc = null; d.markModified() }
                    else { Session.doc = d as OdsDocument; Session.text = null; d.markModified() }
                    Session.uri = info.uri; Session.name = info.name; Session.sheet = info.sheet
                    Session.format = info.format?.takeIf { it.sheet == (d is OdsDocument) } ?: if (d is OdtDocument) DocFormat.ODT else DocFormat.ODS
                    Session.encoding = info.encoding; Session.original = null; Session.dbf = null; Session.csv = null; Session.source = false; Session.noted.clear()
                    Session.source = Session.format == DocFormat.RST   // only its source text is ever changed
                    Session.editing = Session.format.writable
                    if (Session.format == DocFormat.DBF) Session.dbf = runCatching { recovery.table()?.let { Dbf.Table(it) } }.getOrNull()
                    if (Session.format == DocFormat.CSV || Session.format == DocFormat.TSV)
                        Session.csv = runCatching { recovery.table()?.let { Csv.Table(it, Session.format == DocFormat.TSV) } }.getOrNull()
                    showDocument()
                    toast("Recovered. Save it to keep the changes in the file.")
                }.onFailure { e -> Ui.message(this, "Could not recover", e.message ?: e.toString()) }
                then()
            }
            .setNegativeButton("Discard") { _, _ ->
                Ui.Builder(this).setTitle("Discard the changes?")
                    .setMessage("The unsaved changes to ${info.name} will be gone.")
                    .setPositiveButton("Discard") { _, _ -> offeringRecovery = false; dropRecoveryCopy(); then() }
                    .setNegativeButton("Back") { _, _ -> offerRecovery(info, then) }
                    .setCancelable(false).show()
            }.show()
    }

    /** A PDF was being edited when the app was closed: offer its changes back. */
    private fun offerPdfRecovery(freshStart: Boolean, then: () -> Unit) {
        val rec = PdfRecovery(this)
        val info = if (freshStart) rec.info() else null
        if (info == null) { then(); return }
        val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(java.util.Date(info.time))
        Ui.Builder(this).setTitle("Unsaved PDF changes found")
            .setMessage("ods_editor was closed while ${info.name} had changes that were not saved (text boxes, drawings or form values).\n\nKept from $time.")
            .setCancelable(false)
            .setPositiveButton("Recover") { _, _ ->
                startActivityForResult(Intent(this, PdfActivity::class.java).setData(info.uri ?: Uri.fromFile(rec.source))
                    .putExtra(PdfActivity.EXTRA_NAME, info.name).putExtra(PdfActivity.EXTRA_RECOVER, true), REQ_PDF)
            }
            .setNegativeButton("Discard") { _, _ ->
                Ui.Builder(this).setTitle("Discard the changes?")
                    .setMessage("The unsaved changes to ${info.name} will be gone.")
                    .setPositiveButton("Discard") { _, _ -> rec.clear(); then() }
                    .setNegativeButton("Back") { _, _ -> offerPdfRecovery(freshStart, then) }
                    .setCancelable(false).show()
            }.show()
    }

    override fun onStart() {
        super.onStart()
        autosave.removeCallbacks(autosaveTick)
        autosave.postDelayed(autosaveTick, 60_000)
    }

    override fun onStop() {
        dictation?.finish()   // no listening in the background
        autosave.removeCallbacks(autosaveTick)
        keepRecoveryCopy()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(i: Intent?) {
        val uri = i?.data ?: return
        if (i.action != Intent.ACTION_VIEW && i.action != Intent.ACTION_EDIT) return
        i.data = null
        // a PDF opens in its own viewer: the open document stays as it is
        if (i.type == "application/pdf" || uri.toString().endsWith(".pdf", true)) openUri(uri, persist = false)
        else confirmDiscard { openUri(uri, persist = false) }
    }

    private val sheetButtons = listOf(
        listOf("Open", "Start\nEditing", "Copy", "Insert\nrow", "Exit"),
        listOf("Save", "Stop\nEditing", "Paste", "Insert\ncolumn", "Formula"),
        listOf("Save As", "Font", "Undo", "Select", "Settings"),
    )
    /** Text documents: same places; Insert row / Insert column / Formula become Paragraph / Insert / Find. */
    private val textButtons = listOf(
        listOf("Open", "Start\nEditing", "Copy", "Paragraph", "Exit"),
        listOf("Save", "Stop\nEditing", "Paste", "Insert", "Find"),
        listOf("Save As", "Font", "Undo", "Select", "Settings"),
    )
    private val textMode get() = Session.text != null
    private val rowsOfButtons get() = if (textMode) textButtons else sheetButtons
    private var toolbarForText: Boolean? = null
    private val fileButtons = setOf("Save As", "Settings")

    /** Buttons with a picture above their word (the pictures and looks of ShpPointCap where it has them). */
    private val icons = mapOf(
        "Open" to R.drawable.ic_open_folder, "Save" to R.drawable.ic_save_floppy,
        "Copy" to R.drawable.ic_copy_pages, "Paste" to R.drawable.ic_paste_clipboard,
        "Undo" to R.drawable.ic_undo_arrow, "Select" to R.drawable.ic_select_feature,
        "Start Editing" to R.drawable.ic_edit_grid,
    )

    private fun kindOf(key: String): Ui.Kind = when (key) {
        "Open" -> Ui.Kind.OPEN
        "Save" -> Ui.Kind.SAVE
        "Exit" -> Ui.Kind.EXIT
        "Undo" -> Ui.Kind.UNDO
        "Select" -> Ui.Kind.SELECT
        "Stop Editing" -> Ui.Kind.STOP_SIGN
        in fileButtons -> Ui.Kind.YELLOW_RED
        else -> Ui.Kind.NAVY_VIOLET
    }

    private fun buildToolbar() {
        toolbarForText = textMode
        val grid = findViewById<LinearLayout>(R.id.toolbarGrid)
        val side = findViewById<android.widget.FrameLayout>(R.id.sidePanel)
        val main = findViewById<LinearLayout>(R.id.mainColumn)
        grid.removeAllViews()
        buttons.clear()
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        // landscape: the panel sits on the right, the sheet gets the full height.
        // Each column of the sketch becomes one row of the panel.
        (grid.parent as ViewGroup).removeView(grid)
        if (landscape) {
            side.addView(grid, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            side.visibility = View.VISIBLE
        } else {
            main.addView(grid, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            side.visibility = View.GONE
        }
        val layoutRows = if (landscape) rowsOfButtons[0].indices.map { c -> rowsOfButtons.map { it[c] } } else rowsOfButtons
        val m = Ui.dp(this, 2.5f).toInt()
        for (row in layoutRows) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            for (label in row) {
                val key = label.replace("\n", " ")
                if (label.isEmpty()) {
                    line.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(m, m, m, m) })
                    continue
                }
                val b = Ui.button(this, label, kindOf(key)) { onButton(key) }
                b.setLineSpacing(0f, 0.9f)
                val icon = icons[key]
                if (key == "Stop Editing") Ui.iconOnly(b, R.drawable.ic_stop_sign)
                else if (icon != null) {
                    if (key == "Start Editing") { b.contentDescription = key; b.text = "edit" }
                    Ui.withIcon(b, icon)
                }
                else {
                    // shrink the text to fit instead of breaking a word ("Formul-a")
                    b.maxLines = if (label.contains('\n')) 2 else 1
                    b.setAutoSizeTextTypeUniformWithConfiguration(8, if (label.contains('\n')) 13 else 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                }
                // Redo has no place of its own: hold Undo
                if (key == "Undo") b.setOnLongClickListener { if (!busy) needEditing { redo() }; true }
                buttons[key] = b
                line.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(m, m, m, m) })
            }
            grid.addView(line, if (landscape) LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 46f).toInt() + 2 * m))
        }
    }

    private fun onButton(key: String) {
        if (busy) { toast("Please wait…"); return }
        when (key) {
            "Open" -> openMenu()
            "Start Editing" -> startEditing()
            "Stop Editing" -> stopEditing()
            "Copy" -> if (textMode) textCopy() else copy()
            "Paragraph" -> needEditing { paragraphMenu() }
            "Insert" -> needEditing { textInsertMenu() }
            "Find" -> findDialog()
            "Paste" -> needEditing { if (textMode) textPaste() else paste() }
            "Undo" -> needEditing { if (textMode) textUndo() else undo() }
            "Insert row" -> needEditing { insertMenu(rows = true) }
            "Insert column" -> needEditing { insertMenu(rows = false) }
            "Formula" -> needEditing { formulaMenu() }
            "Font" -> needEditing { if (textMode) textFontMenu() else fontMenu() }
            "Select" -> if (textMode) textToggleSelect() else toggleSelect()
            "Save" -> save()
            "Save As" -> saveAs()
            "Settings" -> startActivity(Intent(this, SettingsActivity::class.java))
            "Exit" -> confirmDiscard(exiting = true) { Session.doc = null; Session.text = null; dropRecoveryCopy(); finishAndRemoveTask() }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        buildToolbar()
        updateButtons()
    }

    override fun onResume() {
        super.onResume()
        updateStatus() // Recalculate may have changed in Settings
    }

    // ------------------------------------------------------------------ showing the document

    private val doc get() = Session.doc!!

    private val modifiedNow get() = Session.text?.modified ?: Session.doc?.modified ?: false

    private fun showDocument(keepSelection: Boolean = false) {
        val forText = textMode
        sheetView.visibility = if (forText) View.GONE else View.VISIBLE
        findViewById<View>(R.id.inputBar).visibility = if (forText) View.GONE else View.VISIBLE
        findViewById<View>(R.id.tabsScroll).visibility = if (forText) View.GONE else View.VISIBLE
        findViewById<View>(R.id.docScroll).visibility = if (forText) View.VISIBLE else View.GONE
        if (toolbarForText != forText) buildToolbar()
        if (forText) {
            hideKeyboard()
            if (pane.zoom != Session.textZoom) pane.setZoom(Session.textZoom)
            pane.show(Session.text!!, keepPlace = keepSelection)
            updateStatus()
            updateButtons()
            return
        }
        if (Session.sheet >= doc.sheets.size) Session.sheet = 0
        val r = sheetView.anchorR; val c = sheetView.anchorC; val range = sheetView.range
        sheetView.sheet = doc.sheets[Session.sheet]
        if (keepSelection) sheetView.setRange(r, c, range) else sheetView.select(0, 0)
        buildTabs()
        updateStatus()
        updateButtons()
    }

    private fun buildTabs() {
        tabs.removeAllViews()
        val h = Ui.dp(this, 36f).toInt()
        val m = Ui.dp(this, 2f).toInt()
        doc.sheets.forEachIndexed { i, s ->
            val b = Ui.button(this, s.name, if (i == Session.sheet) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET) {
                if (Session.sheet != i) { Session.sheet = i; showDocument() }
            }
            b.textSize = 13f
            b.setPadding(Ui.dp(this, 12f).toInt(), 0, Ui.dp(this, 12f).toInt(), 0)
            b.setOnLongClickListener { if (!busy) sheetMenu(i); true }
            tabs.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h).apply { setMargins(m, m, m, m) })
        }
        // a .dbf keeps its shape; a .csv / .tsv holds one sheet
        if (Session.editing && Session.format != DocFormat.DBF && Session.format != DocFormat.CSV && Session.format != DocFormat.TSV) {
            val add = Ui.button(this, "+ Sheet", Ui.Kind.YELLOW_RED) { addSheet() }
            add.textSize = 13f
            add.setPadding(Ui.dp(this, 12f).toInt(), 0, Ui.dp(this, 12f).toInt(), 0)
            tabs.addView(add, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, h).apply { setMargins(m, m, m, m) })
        }
        (tabs.parent as HorizontalScrollView).post {
            tabs.getChildAt(Session.sheet)?.let { (tabs.parent as HorizontalScrollView).smoothScrollTo(it.left, 0) }
        }
    }

    private fun updateStatus() {
        val mode = if (Session.editing) "EDITING" else "VIEW ONLY"
        if (textMode) {
            val star = if (modifiedNow) " *" else ""
            val sel = if (pane.selectMode) "  ·  SELECT ON" else ""
            status.text = "$mode$sel  ·  ${pane.statusInfo()}  ·  ${Session.name}$star"
            return
        }
        val star = if (doc.modified) " *" else ""
        val sel = if (sheetView.selectMode) "  ·  SELECT ON" else ""
        // mode first: on a narrow screen the file name is what gets cut
        status.text = "$mode$sel  ·  Recalc ${if (prefs.recalculate) "ON" else "OFF"}  ·  ${Session.name}$star"
    }

    private fun updateButtons() {
        val selecting = if (textMode) pane.selectMode else sheetView.selectMode
        Ui.style(buttons["Start Editing"]!!, if (Session.editing) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET)
        Ui.style(buttons["Select"]!!, if (selecting) Ui.Kind.SELECT_ON else Ui.Kind.SELECT)
        buttons["Select"]!!.apply { text = if (selecting) "select\non" else "select"; maxLines = if (selecting) 2 else 1 }
        val editOnly = if (textMode) listOf("Paste", "Paragraph", "Insert", "Font", "Stop Editing", "Undo")
            else listOf("Paste", "Insert row", "Insert column", "Formula", "Font", "Stop Editing", "Undo")
        for (k in editOnly) {
            buttons[k]!!.alpha = if (Session.editing) 1f else 0.45f
        }
                input.isEnabled = Session.editing
        input.hint = if (Session.editing) "Type here, then OK" else "Press Start Editing to change cells"
    }

    override fun onSelectionChanged(anchorRow: Int, anchorCol: Int, range: CellRange) {
        val name = CellRef.name(anchorRow, anchorCol)
        cellName.text = if (range.rows > 1 || range.cols > 1)
            "${CellRef.name(range.r1, range.c1)}:${CellRef.name(range.r2, range.c2)}" else name
        val info = doc.sheets[Session.sheet].info(anchorRow, anchorCol)
        input.setText(info.input)
        if (Session.editing) input.setSelection(input.text.length)
    }

    override fun onCellDoubleTap(row: Int, col: Int) {
        if (!Session.editing) { toast("Press Start Editing first"); return }
        focusInput()
    }

    private fun focusInput() {
        input.requestFocus()
        input.setSelection(input.text.length)
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
    }

    override fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override val editing get() = Session.editing

    override fun documentChanged() = updateStatus()

    // ------------------------------------------------------------------ editing

    private fun needEditing(block: () -> Unit) {
        if (!Session.editing) toast("Press Start Editing first") else block()
    }

    private fun startEditing() {
        if (!Session.format.writable) {
            Ui.Builder(this).setTitle("Read only")
                .setMessage(if (Session.format == DocFormat.DAT) "${Session.format.label}: the app does not change these files, so the data in them stays as BAF_cap wrote it.\n\nUse Save As to keep a copy (.txt, .odt, .docx, ...) and edit that."
                    else "${Session.format.label}: the app shows these files but does not write them.\n\nUse Save As to keep a copy (${if (textMode) ".odt, .docx, .md, ..." else ".ods, .xlsx, .xls"}) and edit that.")
                .setPositiveButton("Save As") { _, _ -> saveAs() }
                .setNegativeButton("Cancel", null).show()
            return
        }
        if (Session.format == DocFormat.DBF) Session.dbf?.readOnlyReason?.let { why ->
            Ui.Builder(this).setTitle("This table cannot be edited").setMessage("$why\n\nUse Save As to keep a copy (.ods, .xlsx, .xls) and edit that.")
                .setPositiveButton("Save As") { _, _ -> saveAs() }
                .setNegativeButton("Cancel", null).show()
            return
        }
        // the formatted view of a .rst leaves things out (comments, link names): its own text is edited
        val toSource = Session.format == DocFormat.RST && !Session.source && Session.original != null
        if (toSource) { Session.text = Formats.rstSource(Session.original!!); Session.source = true; showDocument() }
        Session.editing = true
        updateButtons(); updateStatus()
        if (textMode) { toast(if (Session.source) "Editing the .rst text itself; Stop shows it formatted" else "Editing on: tap a paragraph and type"); return }
        buildTabs()
        toast("Editing on: tap a cell, type, press OK")
    }

    /** A .rst that is saved and not being edited is shown formatted again. */
    private fun showFormatted() {
        if (!Session.source || Session.editing || modifiedNow) return
        Session.original = Formats.sourceText(Session.text!!)
        Session.text = Formats.rstDocument(Session.original!!)
        Session.source = false
        showDocument()
    }

    private fun stopEditing() {
        if (!Session.editing) return
        if (textMode) pane.closeEditor()
        fun stop() {
            Session.editing = false
            hideKeyboard()
            if (textMode) { updateButtons(); updateStatus(); showFormatted(); return }
            updateButtons(); updateStatus(); buildTabs()
            onSelectionChanged(sheetView.anchorR, sheetView.anchorC, sheetView.range)
        }
        if (modifiedNow) {
            Ui.Builder(this).setTitle("Stop editing")
                .setMessage("Save the changes now?")
                .setPositiveButton("Save") { _, _ -> stop(); save() }
                .setNeutralButton("Not now") { _, _ -> stop() }
                .setNegativeButton("Cancel", null).show()
        } else stop()
    }

    private fun commitInput(moveDown: Boolean) {
        if (!Session.editing) { toast("Press Start Editing first"); return }
        val r = sheetView.anchorR; val c = sheetView.anchorC
        val text = input.text.toString()
        if (text == doc.sheets[Session.sheet].info(r, c).input) {
            if (moveDown) sheetView.select(r + 1, c).also { sheetView.reveal(r + 1, c) }
            return
        }
        try {
            setTyped(r, c, text, prefs.recalculate)
        } catch (e: FormulaException) {
            Ui.message(this, "Formula not understood", "${e.message}\n\nThe cell was not changed.")
            return
        } catch (e: Exception) {
            Ui.message(this, "Could not change the cell", e.message ?: e.toString())
            return
        }
        sheetView.contentChanged()
        updateStatus()
        if (moveDown) { sheetView.select(r + 1, c); sheetView.reveal(r + 1, c) }
        else onSelectionChanged(r, c, sheetView.range)
    }

    /** Puts [typed] into a cell. In a .dbf the field decides: text stays text, and what it cannot hold is refused here. */
    private fun setTyped(r: Int, c: Int, typed: String, recalc: Boolean) {
        val table = Session.dbf ?: return doc.setInput(Session.sheet, r, c, typed, recalc)
        val s = table.input(r, c, typed)
        val value = if (s.startsWith("=")) null else OdsSheet.parseInput(s)
        // a formula is checked when its value is known, on Save
        (if (value != null || r == 0) table.problem(r, c, value ?: org.odseditor.core.Value.Text(s)) else null)
            ?.let { throw OdsFormatException("${CellRef.name(r, c)}: $it") }
        doc.setInput(Session.sheet, r, c, s, recalc)
    }

    /** True (after saying why) when the open file is a .dbf: its rows, fields and sheet stay as they are. */
    private fun fixedTable(): Boolean {
        if (Session.format != DocFormat.DBF) return false
        Ui.message(this, "The table keeps its shape", "In a .dbf the app changes values only. Rows and columns are not added, deleted or moved: in a Shapefile each record belongs to one shape.\n\nTo change more, use Save As .ods and edit that copy.")
        return true
    }

    private fun format(change: StyleChange) {
        try {
            doc.format(Session.sheet, sheetView.range, change)
        } catch (e: IllegalArgumentException) {
            Ui.message(this, "Too many cells", e.message ?: ""); return
        }
        sheetView.contentChanged()
        updateStatus()
    }

    /** Font button: everything about how the selected cells look. */
    private fun fontMenu() {
        val look = doc.styles.look(doc.sheets[Session.sheet].cellStyleName(sheetView.anchorR, sheetView.anchorC))
        val items = listOf(
            "Font name  (${look.fontName ?: "default"})",
            "Size  (${look.fontSizePt?.let { if (it % 1f == 0f) it.toInt().toString() else it.toString() } ?: "10"} pt)",
            if (look.bold) "Bold: ON → turn off" else "Bold",
            if (look.italic) "Italic: ON → turn off" else "Italic",
            "Text color",
            "Background color",
            "Cell borders",
            if (look.wrap) "Wrap text: ON → turn off" else "Wrap text (long text on several lines)",
        )
        Ui.choose(this, "Font", items) { i ->
            when (i) {
                0 -> Ui.choose(this, "Font name", Prefs.FONTS) { format(StyleChange.FontName(Prefs.FONTS[it])) }
                1 -> Ui.choose(this, "Size", Prefs.SIZES.map { "${it.toInt()} pt" }) { format(StyleChange.FontSize(Prefs.SIZES[it])) }
                2 -> format(StyleChange.Bold(!look.bold))
                3 -> format(StyleChange.Italic(!look.italic))
                4 -> Ui.pickColor(this, "Text color", "Automatic (black)") { format(StyleChange.TextColor(it)) }
                5 -> Ui.pickColor(this, "Background color", "No background") { format(StyleChange.Background(it)) }
                6 -> Ui.choose(this, "Cell borders", listOf("Thin black", "Thin gray", "No borders")) { b ->
                    format(StyleChange.Borders(b != 2, if (b == 1) 0x808080 else 0x000000))
                }
                else -> wrapText(!look.wrap)
            }
        }
    }

    /** Wrap text on or off; rows grow so the wrapped lines show (one Undo step). */
    private fun wrapText(on: Boolean) {
        val rg = sheetView.range
        try {
            doc.batch(if (on) "Wrap text" else "No wrap") {
                doc.format(Session.sheet, rg, StyleChange.Wrap(on))
                if (on) {
                    sheetView.refresh()
                    for (r in rg.r1..minOf(rg.r2, rg.r1 + 500)) {
                        val need = sheetView.neededRowHeightCm(r) ?: continue
                        if (need > sheetView.rowHeightCm(r) + 0.01f) doc.setRowHeight(Session.sheet, r, r, need.toDouble().coerceAtMost(50.0))
                    }
                }
            }
        } catch (e: IllegalArgumentException) { Ui.message(this, "Too many cells", e.message ?: ""); return }
        sheetView.refresh()
        updateStatus()
    }

    /** A size in cm, typed in. */
    private fun askCm(title: String, now: Float, then: (Double) -> Unit) {
        val e = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(String.format(java.util.Locale.ROOT, "%.2f", now))
            setSelectAllOnFocus(true); requestFocus()
        }
        val box = android.widget.FrameLayout(this).apply {
            val m = Ui.dp(this@MainActivity, 20f).toInt()
            setPadding(m, Ui.dp(this@MainActivity, 8f).toInt(), m, 0)
            addView(e)
        }
        val d = Ui.Builder(this).setTitle(title).setMessage("Centimetres (the default column is 2.26, the default row 0.45)").setView(box)
            .setPositiveButton("OK") { _, _ ->
                val v = e.text.toString().replace(',', '.').toDoubleOrNull()
                if (v == null || v < 0.1 || v > 50) toast("Type a size between 0.1 and 50 cm") else then(v)
            }
            .setNegativeButton("Cancel", null).create()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
    }

    /** Hold a sheet tab: rename or delete that sheet. */
    private fun sheetMenu(i: Int) {
        if (!Session.editing) { toast("Start Editing to rename or delete sheets"); return }
        if (fixedTable()) return
        val name = doc.sheets[i].name
        Ui.choose(this, "Sheet $name", listOf("Rename…", "Delete sheet")) { pick ->
            if (pick == 0) {
                val e = EditText(this).apply { setText(name); isSingleLine = true; setSelectAllOnFocus(true); requestFocus() }
                val box = android.widget.FrameLayout(this).apply {
                    val m = Ui.dp(this@MainActivity, 20f).toInt()
                    setPadding(m, Ui.dp(this@MainActivity, 8f).toInt(), m, 0)
                    addView(e)
                }
                val d = Ui.Builder(this).setTitle("Rename sheet").setView(box)
                    .setPositiveButton("OK") { _, _ ->
                        val n = e.text.toString().trim()
                        val problem = doc.sheetNameProblem(n, i)
                        if (problem != null) { Ui.message(this, "Cannot rename", problem); return@setPositiveButton }
                        doc.renameSheet(i, n)
                        buildTabs(); sheetView.contentChanged(); updateStatus()
                        toast("Renamed to $n; formulas pointing at it follow")
                    }
                    .setNegativeButton("Cancel", null).create()
                d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
                d.show()
            } else {
                if (doc.sheets.size == 1) { toast("A spreadsheet keeps at least one sheet"); return@choose }
                Ui.Builder(this, navy = setOf("Cancel")).setTitle("Delete sheet $name?")
                    .setMessage("Its cells go too. Formulas on other sheets that use it show #REF!. Undo brings it back.")
                    .setPositiveButton("Delete") { _, _ ->
                        doc.deleteSheet(i)
                        if (Session.sheet >= doc.sheets.size) Session.sheet = doc.sheets.size - 1
                        showDocument()
                        toast("Deleted sheet $name (Undo brings it back)")
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
    }

    /** Insert row / Insert column: as many as are selected, before or after; or delete them. */
    private fun insertMenu(rows: Boolean) {
        val rg = sheetView.range
        val n = if (rows) rg.rows else rg.cols
        val what = if (rows) (if (n == 1) "row" else "$n rows") else (if (n == 1) "column" else "$n columns")
        val first = if (rows) "row ${rg.r1 + 1}" else "column ${CellRef.colName(rg.c1)}"
        val last = if (rows) "row ${rg.r2 + 1}" else "column ${CellRef.colName(rg.c2)}"
        val which = if (rows) (if (n == 1) "row ${rg.r1 + 1}" else "rows ${rg.r1 + 1}–${rg.r2 + 1}")
        else (if (n == 1) "column ${CellRef.colName(rg.c1)}" else "columns ${CellRef.colName(rg.c1)}–${CellRef.colName(rg.c2)}")
        val nowCm = if (rows) sheetView.rowHeightCm(rg.r1) else sheetView.columnWidthCm(rg.c1)
        val size = String.format(java.util.Locale.ROOT, "%.2f cm", nowCm)
        val items = if (rows) listOf("Insert $what above $first", "Insert $what below $last", "Delete $which", "Row height…  (now $size)")
        else listOf("Insert $what left of $first", "Insert $what right of $last", "Delete $which", "Column width…  (now $size)")
        Ui.choose(this, if (rows) "Rows" else "Columns", items) { i ->
            if (i == 3) {
                askCm(if (rows) "Row height for $which" else "Column width for $which", nowCm) { cm ->
                    try {
                        if (rows) doc.setRowHeight(Session.sheet, rg.r1, rg.r2, cm) else doc.setColumnWidth(Session.sheet, rg.c1, rg.c2, cm)
                    } catch (e: Exception) { Ui.message(this, "Could not change the size", e.message ?: e.toString()); return@askCm }
                    sheetView.refresh(); updateStatus()
                }
                return@choose
            }
            if (fixedTable()) return@choose
            val recalc = prefs.recalculate
            val at = when (i) {
                0 -> if (rows) rg.r1 else rg.c1
                1 -> if (rows) rg.r2 + 1 else rg.c2 + 1
                else -> if (rows) rg.r1 else rg.c1
            }
            try {
                when {
                    i == 2 && rows -> doc.deleteRows(Session.sheet, at, n, recalc)
                    i == 2 -> doc.deleteColumns(Session.sheet, at, n, recalc)
                    rows -> doc.insertRows(Session.sheet, at, n, recalc)
                    else -> doc.insertColumns(Session.sheet, at, n, recalc)
                }
            } catch (e: Exception) {
                Ui.message(this, "Could not change the sheet", e.message ?: e.toString()); return@choose
            }
            sheetView.refresh()
            if (i == 2) {
                sheetView.select(if (rows) rg.r1 else rg.r1, if (rows) rg.c1 else rg.c1)
                toast("Deleted $which (Undo brings it back)")
            } else {
                val newRange = if (rows) CellRange(at, rg.c1, at + n - 1, rg.c2) else CellRange(rg.r1, at, rg.r2, at + n - 1)
                sheetView.setRange(newRange.r1, newRange.c1, newRange)
                toast("Inserted $what")
            }
            updateStatus()
        }
    }

    private fun undo() {
        val what = doc.undo()
        if (what == null) { toast("Nothing to undo"); return }
        if (Session.sheet >= doc.sheets.size) Session.sheet = doc.sheets.size - 1
        sheetView.replaceSheet(doc.sheets[Session.sheet])   // the sheets were rebuilt
        sheetView.setRange(sheetView.anchorR, sheetView.anchorC, sheetView.range)
        buildTabs()
        updateStatus()
        toast("Undone: $what  (hold Undo to redo)")
    }

    /** Brings back what Undo took back (hold the Undo button). */
    private fun redo() {
        val what = if (textMode) pane.redo() else doc.redo()
        if (what == null) { toast("Nothing to redo"); return }
        if (!textMode) {
            if (Session.sheet >= doc.sheets.size) Session.sheet = doc.sheets.size - 1
            sheetView.replaceSheet(doc.sheets[Session.sheet])
            sheetView.setRange(sheetView.anchorR, sheetView.anchorC, sheetView.range)
            buildTabs()
        }
        updateStatus()
        toast("Redone: $what")
    }

    private fun formulaMenu() {
        val groups = FunctionList.groups
        Ui.choose(this, "Formula", listOf("Recalculate now") + groups.map { it.first }) { i ->
            if (i == 0) {
                val n = doc.recalculate()
                sheetView.contentChanged(); updateStatus()
                toast("Recalculated: $n cell(s) changed")
                return@choose
            }
            val (group, fns) = groups[i - 1]
            Ui.choose(this, group, fns.map { it.second }) { k -> insertFunction(fns[k].first) }
        }
    }

    private fun insertFunction(name: String) {
        val t = input.text
        val pos = if (input.hasFocus()) input.selectionStart.coerceAtLeast(0) else t.length
        val insert = (if (t.isEmpty()) "=" else "") + "$name()"
        t.insert(pos, insert)
        focusInput()
        input.setSelection(pos + insert.length - 1) // cursor between the brackets
    }

    private fun toggleSelect() {
        sheetView.selectMode = !sheetView.selectMode
        updateButtons(); updateStatus()
        if (sheetView.selectMode) toast("Select ON: tap first corner, then far corner (or drag one finger). Two fingers move the sheet.")
    }

    private fun addSheet() {
        var n = doc.sheets.size + 1
        while (doc.sheetIndex("Sheet$n") >= 0) n++
        Session.sheet = doc.addSheet("Sheet$n")
        showDocument()
    }

    // ------------------------------------------------------------------ copy / paste

    private fun copy() {
        val s = doc.sheets[Session.sheet]
        val rg = sheetView.range
        if (rg.rows.toLong() * rg.cols > 50_000) { Ui.message(this, "Too many cells", "Copy at most 50 000 cells at a time."); return }
        val cells = (rg.r1..rg.r2).map { r -> (rg.c1..rg.c2).map { c -> s.info(r, c).let { Session.ClipCell(it.input, it.formula, s.cellStyleName(r, c)) } } }
        val tsv = (rg.r1..rg.r2).joinToString("\n") { r -> (rg.c1..rg.c2).joinToString("\t") { c -> s.shown(r, c).first.replace('\n', ' ').replace('\t', ' ') } }
        Session.clip = Session.Clip(doc, rg.r1, rg.c1, cells)
        Session.lastCopiedText = tsv
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("cells", tsv))
        toast("Copied ${rg.rows * rg.cols} cell(s)")
    }

    private fun paste() {
        val r0 = sheetView.anchorR; val c0 = sheetView.anchorC
        val sys = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        val clip = Session.clip
        var count = 0
        try { doc.batch("Paste") {
            if (clip != null && (sys == null || sys == Session.lastCopiedText)) {
                val dr = r0 - clip.r0; val dc = c0 - clip.c0
                for ((i, row) in clip.cells.withIndex()) for ((j, cell) in row.withIndex()) {
                    val text = cell.formula?.let { runCatching { Syntax.shift(it, dr, dc) }.getOrDefault(it) } ?: cell.input
                    setTyped(r0 + i, c0 + j, text, false)
                    if (clip.doc === doc) doc.setStyleName(Session.sheet, r0 + i, c0 + j, cell.styleName)
                    count++
                }
            } else if (sys != null) {
                for ((i, line) in sys.trimEnd('\n', '\r').split(Regex("\r?\n")).withIndex()) for ((j, v) in line.split('\t').withIndex()) {
                    setTyped(r0 + i, c0 + j, v, false)
                    count++
                }
            } else { toast("Nothing to paste"); return@batch }
            if (prefs.recalculate) doc.recalculate()
        } } catch (e: Exception) {
            Ui.message(this, "Paste stopped", (e.message ?: e.toString()) + "\n\n$count cell(s) were pasted before this.")
        }
        if (count == 0) return
        sheetView.contentChanged()
        onSelectionChanged(sheetView.anchorR, sheetView.anchorC, sheetView.range)
        updateStatus()
        toast("Pasted $count cell(s)")
    }

    // ------------------------------------------------------------------ files

    private fun openMenu() {
        val items = listOf("File explorer", "Recent (last ${Prefs.MAX_RECENT})", "New ods", "New odt")
        Ui.choose(this, "Open", items, Ui.Kind.YELLOW_RED) { i ->
            when (i) {
                0 -> confirmDiscard { pickFile() }
                1 -> recentMenu()
                2 -> confirmDiscard { newSpreadsheet() }
                3 -> confirmDiscard { newText() }
            }
        }
    }

    private fun recentMenu() {
        val list = prefs.recent()
        if (list.isEmpty()) { Ui.message(this, "Recent", "No files opened yet."); return }
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
        Ui.choose(this, "Recent", list.map { "${it.name}\n${fmt.format(java.util.Date(it.time))}" }, Ui.Kind.NAVY_VIOLET) { i ->
            confirmDiscard { openUri(list[i].uri, persist = false) }
        }
    }

    private fun newText() {
        val d = prefs.newDocDefaults()
        Session.text = OdtDocument.newText(d.copy(fontSizePt = maxOf(d.fontSizePt, 11f)))
        Session.doc = null
        Session.uri = null
        Session.name = "New document.odt"
        Session.format = DocFormat.ODT; Session.encoding = null; Session.original = null; Session.dbf = null; Session.csv = null; Session.source = false; Session.noted.clear()
        Session.editing = true
        dropRecoveryCopy()
        showDocument()
        pane.openEditor(0, 0)
        toast("New text document: editing is on. Use Save As to name it.")
    }

    private fun newSpreadsheet() {
        Session.text = null
        Session.doc = OdsDocument.newSpreadsheet(prefs.newDocDefaults())
        Session.uri = null
        Session.name = "New spreadsheet.ods"
        Session.format = DocFormat.ODS; Session.encoding = null; Session.original = null; Session.dbf = null; Session.csv = null; Session.source = false; Session.noted.clear()
        Session.sheet = 0
        Session.editing = true
        dropRecoveryCopy()
        showDocument()
        toast("New spreadsheet: editing is on. Use Save As to name it.")
    }

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            // some file managers call .ods "octet-stream"; the file is checked when read
            putExtra(Intent.EXTRA_MIME_TYPES, DocFormat.openMimes)
        }
        startActivityForResult(i, REQ_OPEN)
    }

    /** The format picked in Save As, used when the file picker comes back. */
    private var saveAsFormat: DocFormat? = null

    /** Save As: first the kind of file (the current one first), then where. */
    private fun saveAs() {
        val choices = DocFormat.saveChoices(sheet = !textMode, current = Session.format).sortedBy { if (it == Session.format) 0 else 1 }
        // the note comes before the file picker: the picker makes the file, Cancel after it would leave it empty
        Ui.choose(this, "Save As", choices.map { it.label }, Ui.Kind.YELLOW_RED) { k -> withLossNote(choices[k]) { saveAs(choices[k]) } }
    }

    private fun saveAs(format: DocFormat) {
        // a value the table cannot hold is told before the picker, which would leave an empty file
        if (format == DocFormat.DBF) try { Formats.save(Session.doc, null, format, null, markSaved = false, dbf = Session.dbf) } catch (e: Exception) {
            Ui.message(this, "Could not save", e.message ?: e.toString()); return
        }
        val ext = "." + format.ext
        val base = Session.name.ifBlank { if (textMode) "Document" else "Spreadsheet" }
            .let { if (it.endsWith(ext, true)) it else it.substringBeforeLast('.', it) + ext }
        saveAsFormat = format
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = format.mime
            putExtra(Intent.EXTRA_TITLE, base)
        }
        startActivityForResult(i, REQ_SAVE_AS)
    }

    @Deprecated("plain startActivityForResult keeps this simple")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PHOTO) {
            if (resultCode == Activity.RESULT_OK) photoFile()?.let { addPicture(Uri.fromFile(it), fromCamera = true) }
            return
        }
        if (requestCode == REQ_PICTURE) {
            if (resultCode == Activity.RESULT_OK) data?.data?.let { addPicture(it, fromCamera = false) }
            return
        }
        if (requestCode == REQ_PDF) {
            if (resultCode == PdfActivity.RESULT_OPEN_OTHER) pickFile()
            return
        }
        val uri = data?.data ?: return
        if (resultCode != Activity.RESULT_OK) return
        when (requestCode) {
            REQ_OPEN -> openUri(uri, persist = true)
            REQ_SAVE_AS -> {
                keepPermission(uri)
                val f = saveAsFormat ?: Session.format.takeIf { it.writable } ?: if (textMode) DocFormat.ODT else DocFormat.ODS
                saveAsFormat = null
                writeTo(uri, displayName(uri) ?: "${if (textMode) "Document" else "Spreadsheet"}.${f.ext}", f)
            }
        }
    }

    private fun keepPermission(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.onFailure {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    private fun openUri(uri: Uri, persist: Boolean) {
        if (persist) keepPermission(uri)
        busy = true
        status.text = "Opening…"
        io.execute {
            // a PDF goes to the PDF viewer (read only, page by page: the file is not read in whole here)
            val pdf = runCatching {
                contentResolver.openInputStream(uri)?.use { s -> ByteArray(5).let { b -> s.read(b) == 5 && String(b, Charsets.ISO_8859_1) == "%PDF-" } } ?: false
            }.getOrDefault(false)
            if (pdf) {
                val name = displayName(uri) ?: "Document.pdf"
                runOnUiThread {
                    busy = false
                    updateStatus()
                    prefs.addRecent(uri, name)
                    startActivityForResult(Intent(this, PdfActivity::class.java).setData(uri).putExtra(PdfActivity.EXTRA_NAME, name)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), REQ_PDF)
                }
                return@execute
            }
            val result = runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("The file could not be read")
                val name = displayName(uri)
                Formats.open(bytes, name) to name
            }
            runOnUiThread {
                busy = false
                result.onSuccess { (o, shownName) ->
                    val name = shownName ?: "${if (o.text != null) "Document" else "Spreadsheet"}.${o.format.ext}"
                    if (o.text != null) { Session.text = o.text; Session.doc = null } else { Session.doc = o.sheet; Session.text = null }
                    Session.uri = uri; Session.name = name; Session.sheet = 0
                    Session.format = o.format; Session.encoding = o.encoding; Session.original = o.original; Session.dbf = o.dbf; Session.csv = o.csv; Session.source = false; Session.noted.clear()
                    Session.editing = false
                    sheetView.selectMode = false
                    if (pane.selectMode) pane.toggleSelect()
                    prefs.addRecent(uri, name)
                    dropRecoveryCopy()
                    showDocument()
                    if (o.note != null) Ui.message(this, name, o.note + if (!o.format.writable) "\n\n${o.format.label}: read only. Use Save As to keep a copy you can edit." else "")
                    else if (!o.format.writable) toast("${o.format.label}: read only. Use Save As to keep a copy you can edit.")
                }.onFailure { e ->
                    updateStatus()
                    val msg = when (e) {
                        is OdsFormatException -> e.message ?: "Not a document this app can open"
                        is SecurityException -> "This app may no longer open this file. Open it again with File explorer."
                        is java.io.FileNotFoundException -> "The file is not there any more (moved or deleted)."
                        else -> e.message ?: e.toString()
                    }
                    Ui.Builder(this).setTitle("Could not open").setMessage(msg)
                        .setPositiveButton("OK", null)
                        .setNeutralButton("Remove from Recent") { _, _ -> prefs.removeRecent(uri) }
                        .show()
                }
            }
        }
    }

    private fun save(after: (() -> Unit)? = null) {
        val uri = Session.uri
        if (uri == null || !Session.format.writable) { saveAs(); return }
        withLossNote(Session.format) { writeTo(uri, Session.name, Session.format, after) }
    }

    /** Runs [then] after telling, once per document and format, what that format does not keep. */
    private fun withLossNote(format: DocFormat, then: () -> Unit) {
        val note = Formats.lossNote(format)
        if (note == null || format in Session.noted) { then(); return }
        Ui.Builder(this).setTitle("Save as .${format.ext}")
            .setMessage(note + "\n\nTo keep everything, use Save As and pick ." + (if (textMode) "odt" else "ods") + ".")
            .setPositiveButton("Save") { _, _ -> Session.noted.add(format); then() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun writeTo(uri: Uri, name: String, format: DocFormat, after: (() -> Unit)? = null) {
        if (textMode) pane.commit()
        hideKeyboard()
        busy = true
        status.text = "Saving…"
        // the source text of a .rst saved as another kind of document: formatted first
        val unwrap = Session.source && format != DocFormat.RST && format != DocFormat.TXT
        val sheetDoc = Session.doc
        val oldFormat = Session.format
        val oldEncoding = Session.encoding
        val original = Session.original.takeIf { oldFormat == format }
        val txt: OdtDocument?
        val (bytes, encoding) = try {
            txt = if (unwrap) Formats.rstDocument(Formats.sourceText(Session.text!!)) else Session.text
            Formats.save(sheetDoc, txt, format, oldEncoding, original = original, dbf = Session.dbf, source = Session.source,
                csv = Session.csv.takeIf { oldFormat == format }, sheetIndex = Session.sheet)
        } catch (e: Exception) {
            busy = false; updateStatus()
            Ui.message(this, "Could not save", e.message ?: e.toString()); return
        }
        io.execute {
            val r = runCatching {
                val out = runCatching { contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                    ?: contentResolver.openOutputStream(uri, "w")
                    ?: throw IllegalStateException("The file could not be opened for writing")
                out.use { it.write(bytes) }
            }
            runOnUiThread {
                busy = false
                r.onSuccess {
                    Session.uri = uri; Session.name = name; Session.format = format
                    val csv = format == DocFormat.CSV || format == DocFormat.TSV
                    val asText = format == DocFormat.TXT || format == DocFormat.MD || format == DocFormat.RST || csv
                    if (asText) Session.encoding = encoding
                    if (format != oldFormat) Session.original = null
                    Session.dbf = if (format == DocFormat.DBF) Dbf.Table(bytes) else null
                    Session.csv = if (csv) runCatching { Csv.Table(bytes, format == DocFormat.TSV) }.getOrNull() else null
                    if (format != DocFormat.RST) Session.source = false
                    if (unwrap) { Session.text = txt; showDocument() }
                    prefs.addRecent(uri, name)
                    if (!modifiedNow) dropRecoveryCopy()
                    updateStatus()
                    if (asText && oldEncoding != null && encoding?.charset != oldEncoding.charset)
                        Ui.message(this, "Saved $name", "The text now has characters ${oldEncoding.charset} cannot hold, so the file was saved as ${encoding?.charset}.")
                    else toast("Saved $name")
                    showFormatted()
                    after?.invoke()
                }.onFailure { e ->
                    txt?.markModified() ?: sheetDoc?.markModified()
                    updateStatus()
                    Ui.Builder(this).setTitle("Could not save")
                        .setMessage("${e.message ?: e}\n\nThis can happen with files opened from another app. Use Save As to pick a place.")
                        .setPositiveButton("Save As") { _, _ -> saveAs() }
                        .setNegativeButton("Cancel", null).show()
                }
            }
        }
    }

    /** Runs [then] after asking about unsaved changes. */
    private fun confirmDiscard(exiting: Boolean = false, then: () -> Unit) {
        if (textMode) pane.commit()
        if (!modifiedNow) { then(); return }
        Ui.Builder(this).setTitle(if (exiting) "Exit" else "Unsaved changes")
            .setMessage("${Session.name} has changes that are not saved.")
            .setPositiveButton("Save") { _, _ ->
                if (Session.uri == null || !Session.format.writable) { saveAs(); toast("Save it first, then try again") } else save(then)
            }
            .setNeutralButton("Don't save") { _, _ -> then() }
            .setNegativeButton("Cancel", null).show()
    }

    @Deprecated("Back asks like Exit does")
    override fun onBackPressed() {
        if (textMode && pane.selectMode) { textToggleSelect(); return }
        if (!textMode && sheetView.selectMode) { toggleSelect(); return }
        // the Android 15 edge swipe is Back too, and easy to make by mistake while pinching:
        // Back first closes the edit box, and leaving the app takes a second Back
        if (textMode && pane.active >= 0) { pane.closeEditor(); updateStatus(); return }
        val now = android.os.SystemClock.elapsedRealtime()
        if (!modifiedNow && now - lastBack > 2500) {
            lastBack = now
            toast("Press Back again to leave ods_editor")
            return
        }
        confirmDiscard(exiting = true) { Session.doc = null; Session.text = null; dropRecoveryCopy(); finishAndRemoveTask() }
    }

    private var lastBack = 0L

    // ------------------------------------------------------------------ text documents

    private fun needParagraph(block: () -> Unit) {
        if (pane.targets().isEmpty()) toast("Tap a paragraph first") else block()
    }

    private fun textFontMenu() = needParagraph {
        val look = pane.currentLook() ?: return@needParagraph
        fun pt(f: Float) = if (f % 1f == 0f) f.toInt().toString() else String.format(java.util.Locale.ROOT, "%.1f", f)
        val items = listOf(
            "Font name  (${look.font ?: "default"})",
            "Size  (${pt(look.sizePt)} pt)",
            if (look.bold) "Bold: ON → turn off" else "Bold",
            if (look.italic) "Italic: ON → turn off" else "Italic",
            if (look.underline) "Underline: ON → turn off" else "Underline",
            if (look.strike) "Strikethrough: ON → turn off" else "Strikethrough",
            "Text color",
            "Highlight color",
        )
        fun apply(label: String, f: (org.odseditor.core.TextLook) -> org.odseditor.core.TextLook) {
            if (!pane.applyLook(label, f)) toast("Tap a paragraph first")
            updateStatus()
        }
        Ui.choose(this, "Font", items) { i ->
            when (i) {
                0 -> Ui.choose(this, "Font name", Prefs.FONTS) { k -> apply("Font") { it.copy(font = Prefs.FONTS[k]) } }
                1 -> Ui.choose(this, "Size", Prefs.SIZES.map { "${it.toInt()} pt" }) { k -> apply("Size") { it.copy(sizePt = Prefs.SIZES[k]) } }
                2 -> apply("Bold") { it.copy(bold = !look.bold) }
                3 -> apply("Italic") { it.copy(italic = !look.italic) }
                4 -> apply("Underline") { it.copy(underline = !look.underline) }
                5 -> apply("Strikethrough") { it.copy(strike = !look.strike) }
                6 -> Ui.pickColor(this, "Text color", "Automatic (black)") { c -> apply("Text color") { it.copy(color = c) } }
                else -> Ui.pickColor(this, "Highlight color", "No highlight") { c -> apply("Highlight") { it.copy(highlight = c) } }
            }
        }
    }

    private fun paragraphMenu() = needParagraph {
        val p = pane.currentParagraph() ?: return@needParagraph
        val d = Session.text!!
        val kind = d.paragraphKind(p)
        val align = d.paragraphAlign(p)
        val kinds = ParaKind.entries
        val aligns = listOf(ParaAlign.START to "Align left", ParaAlign.CENTER to "Center", ParaAlign.END to "Align right", ParaAlign.JUSTIFY to "Justify")
        val n = pane.targets().size
        val listNow = d.listKind(p)
        val lists = ListKind.entries
        val inList = listNow != ListKind.NONE
        val levels = if (inList) listOf("List: one level deeper  →", "List: one level up  ←") else emptyList()
        val items = kinds.map { if (it == kind) "${it.label}  ✓" else it.label } +
            lists.map { if (it == listNow) "${it.label}  ✓" else it.label } + levels +
            aligns.map { (al, label) -> if (al == align) "$label  ✓" else label } +
            listOf(if (n > 1) "Delete $n paragraphs" else "Delete paragraph")
        val listAt = kinds.size
        val levelAt = listAt + lists.size
        val alignAt = levelAt + levels.size
        val deleteAt = alignAt + aligns.size
        Ui.choose(this, "Paragraph  (${d.paragraphStyleLabel(p)})", items) { i ->
            when {
                i < listAt -> pane.setKind(kinds[i])
                i < levelAt -> pane.setList(lists[i - listAt])
                i < alignAt -> if (!pane.changeListLevel(deeper = i == levelAt)) toast("An item can only go deeper under the item above it")
                i < deleteAt -> pane.setAlign(aligns[i - alignAt].first)
                else -> { val k = pane.deleteParagraphs(); toast("Deleted $k paragraph(s) (Undo brings it back)") }
            }
            updateStatus()
        }
    }

    private fun textInsertMenu() {
        val table = pane.tableInfo()
        val base = listOf("Record (speak, the words are written in)…", "New paragraph below", "New table…", "Picture from the gallery…", "Take a photo…", "Line break (same paragraph)", "Today's date", "Date and time")
        // in a table cell: rows and columns too (deleting them sits here, like for sheets)
        val tableItems = if (table == null) emptyList() else listOf(
            "Table: row above", "Table: row below", "Table: column left", "Table: column right",
            "Table: delete this row", "Table: delete this column",
        )
        Ui.choose(this, if (table == null) "Insert" else "Insert  (table $table)", tableItems + base) { pick ->
            val d = Session.text!!
            if (pick < tableItems.size) {
                when (pick) {
                    0, 1 -> pane.tableChange { d.insertTableRow(it, below = pick == 1) }?.let { toast("Row inserted") }
                    2, 3 -> pane.tableChange { d.insertTableColumn(it, right = pick == 3) }?.let { toast("Column inserted") }
                    4 -> pane.tableChange { d.deleteTableRow(it) }.let { toast(if (it == true) "Row deleted (Undo brings it back)" else "A table keeps at least one row") }
                    else -> pane.tableChange { d.deleteTableColumn(it) }.let { toast(if (it == true) "Column deleted (Undo brings it back)" else "A table keeps at least one column") }
                }
                updateStatus()
                return@choose
            }
            when (base[pick - tableItems.size]) {
                "Record (speak, the words are written in)…" -> record()
                "New paragraph below" -> needParagraph { pane.newParagraphBelow() }
                "New table…" -> needParagraph { newTableDialog() }
                "Picture from the gallery…" -> needParagraph { pickPicture() }
                "Take a photo…" -> needParagraph { takePhoto() }
                "Line break (same paragraph)" -> if (!pane.insertText("\n", asLineBreak = true)) toast("Tap in a paragraph first")
                else -> {
                    val fmt = if (base[pick - tableItems.size] == "Today's date") "yyyy-MM-dd" else "yyyy-MM-dd HH:mm"
                    val s = java.text.SimpleDateFormat(fmt, java.util.Locale.ROOT).format(java.util.Date())
                    if (!pane.insertText(s)) toast("Tap in a paragraph first")
                }
            }
            updateStatus()
        }
    }

    // ------------------------------------------------------------------ Record (.odt)

    private var dictation: Dictation? = null

    /** Speech to text at the cursor; asks for the microphone the first time. */
    private fun record() {
        if (pane.active < 0) { toast("Tap in a paragraph first: the words go in at the cursor"); return }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        hideKeyboard()
        dictation = Dictation(this, { pane.textBeforeCursor() }, { pane.insertText(it) }) { words ->
            dictation = null
            updateStatus()
            if (words > 0) toast("$words word(s) written in. Undo takes them back.")
        }.also { it.start() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_MIC) return
        if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) record()
        else Ui.message(this, "Record", "Record needs the microphone. If Android no longer asks, allow it in the phone's settings (Apps → ods_editor → Permissions → Microphone).")
    }

    // ------------------------------------------------------------------ pictures (.odt)

    private fun pickPicture() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) }
        runCatching { startActivityForResult(Intent.createChooser(i, "Picture for the document"), REQ_PICTURE) }
            .onFailure { toast("No gallery app found") }
    }

    private fun photoFile(): java.io.File? = java.io.File(cacheDir, "photos").let { it.mkdirs(); java.io.File(it, "photo.jpg") }

    private fun takePhoto() {
        val f = photoFile() ?: return
        f.delete()
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.photos", f)
        val i = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivityForResult(i, REQ_PHOTO) }.onFailure { toast("No camera app found") }
    }

    /**
     * Reads the picture, turns it upright, makes a big photo smaller (at most 1600 pixels on the long
     * side, JPEG): a phone photo is 3–8 MB, in the document it becomes about 300 KB. Then it goes
     * into a new paragraph below the current one, up to 15 cm wide and 12 cm high.
     */
    private fun addPicture(uri: Uri, fromCamera: Boolean) {
        busy = true
        status.text = "Adding the picture…"
        io.execute {
            val r = runCatching {
                val raw = if (uri.scheme == "file") java.io.File(uri.path!!).readBytes()
                    else contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("The picture could not be read")
                preparePicture(raw)
            }
            if (fromCamera) photoFile()?.delete()
            runOnUiThread {
                busy = false
                r.onSuccess { (bytes, mime, size) ->
                    val (wPx, hPx) = size
                    var w = 15.0
                    var h = w * hPx / wPx
                    if (h > 12.0) { w = w * 12.0 / h; h = 12.0 }
                    if (pane.insertPicture(bytes, mime, w, h)) {
                        updateStatus()
                        toast("Picture added (${bytes.size / 1024} KB). Undo takes it back.")
                    } else toast("Tap in a paragraph first")
                }.onFailure { e ->
                    updateStatus()
                    Ui.message(this, "Could not add the picture", e.message ?: e.toString())
                }
            }
        }
    }

    /** Bytes to store, their type, and the picture's size in pixels. */
    private fun preparePicture(raw: ByteArray): Triple<ByteArray, String, Pair<Int, Int>> {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0) throw IllegalStateException("This is not a picture Android can read")
        val rotation = runCatching {
            when (android.media.ExifInterface(raw.inputStream()).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        }.getOrDefault(0)
        val maxSide = 1600
        val long = maxOf(bounds.outWidth, bounds.outHeight)
        // small PNG / JPEG pictures that need no turning are kept as they are
        if (rotation == 0 && long <= maxSide && raw.size <= 1_500_000 && bounds.outMimeType in setOf("image/png", "image/jpeg")) {
            return Triple(raw, bounds.outMimeType!!, bounds.outWidth to bounds.outHeight)
        }
        var sample = 1
        while (long / (sample * 2) >= maxSide) sample *= 2
        var bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalStateException("This is not a picture Android can read")
        val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        val m = android.graphics.Matrix()
        if (scale < 1f) m.postScale(scale, scale)
        if (rotation != 0) m.postRotate(rotation.toFloat())
        if (!m.isIdentity) bmp = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
        return Triple(out.toByteArray(), "image/jpeg", bmp.width to bmp.height)
    }

    /** Rows and columns for a new table, then the table goes after the current paragraph. */
    private fun newTableDialog() {
        fun picker(max: Int, start: Int) = android.widget.NumberPicker(this).apply {
            minValue = 1; maxValue = max; value = start; wrapSelectorWheel = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        val rows = picker(50, 3)
        val cols = picker(10, 3)
        fun column(label: String, p: android.widget.NumberPicker) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            addView(Ui.label(this@MainActivity, label, 16f).apply { gravity = android.view.Gravity.CENTER })
            addView(p)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(0, Ui.dp(this@MainActivity, 8f).toInt(), 0, 0)
            addView(column("Rows", rows), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(column("Columns", cols), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        Ui.Builder(this).setTitle("New table").setView(box)
            .setPositiveButton("Insert") { _, _ ->
                val r = rows.value; val c = cols.value
                pane.tableChange { Session.text!!.insertTable(it, r, c) }?.let { toast("Table $r × $c inserted (Undo takes it back)") }
                updateStatus()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun textCopy() {
        val t = pane.copyText()
        if (t == null) { toast("Tap a paragraph first (or use Select)"); return }
        Session.lastCopiedText = t
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("text", t))
        toast(if (t.length > 40) "Copied ${t.length} characters" else "Copied: $t")
    }

    private fun textPaste() {
        val sys = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (sys.isNullOrEmpty()) { toast("Nothing to paste"); return }
        if (!pane.insertText(sys.replace("\r\n", "\n").replace('\r', '\n'))) toast("Tap in a paragraph first, where the text should go")
    }

    private fun textUndo() {
        val what = pane.undo()
        toast(if (what == null) "Nothing to undo" else "Undone: $what  (hold Undo to redo)")
        updateStatus()
    }

    private fun textToggleSelect() {
        pane.toggleSelect()
        updateButtons(); updateStatus()
        if (pane.selectMode) toast("Select ON: tap the first paragraph, then the last. Font, Paragraph and Copy work on them.")
    }

    private var lastFind = ""

    private fun findDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(this@MainActivity, 16f).toInt(), 0, Ui.dp(this@MainActivity, 16f).toInt(), 0) }
        val what = EditText(this).apply { hint = "Find"; setText(lastFind); setSingleLine() }
        val with = EditText(this).apply { hint = "Replace with (for Replace all)"; setSingleLine() }
        box.addView(what)
        if (Session.editing) box.addView(with)
        val b = Ui.Builder(this).setTitle("Find").setView(box)
            .setPositiveButton("Find next") { _, _ ->
                lastFind = what.text.toString()
                if (!pane.findNext(lastFind)) toast("Not found: $lastFind")
                updateStatus()
            }
            .setNegativeButton("Cancel", null)
        if (Session.editing) b.setNeutralButton("Replace all") { _, _ ->
            lastFind = what.text.toString()
            val n = pane.replaceAll(lastFind, with.text.toString())
            toast(if (n == 0) "Not found: $lastFind" else "Replaced $n time(s) (Undo takes it back)")
            updateStatus()
        }
        b.show()
        what.requestFocus()
    }

    companion object {
        private const val REQ_OPEN = 1
        private const val REQ_SAVE_AS = 2
        private const val REQ_PICTURE = 3
        private const val REQ_PHOTO = 4
        private const val REQ_MIC = 5
        private const val REQ_PDF = 6
    }
}
