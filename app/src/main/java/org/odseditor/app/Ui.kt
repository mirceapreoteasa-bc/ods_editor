package org.odseditor.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/** Buttons in the two house styles, and small dialogs built from them. */
object Ui {
    const val YELLOW = 0xFFFFEB3B.toInt()
    const val RED = 0xFFD32F2F.toInt()
    const val NAVY = 0xFF1A237E.toInt()
    const val VIOLET = 0xFF8E24AA.toInt()
    const val LIME = 0xFFC6FF00.toInt()
    const val DARK_RED = 0xFFB71C1C.toInt()
    const val BLUE = 0xFF1E88E5.toInt()

    /**
     * YELLOW_RED = file buttons, NAVY_VIOLET = other commands, ACTIVE = "switched on",
     * STOP = Cancel / Discard / Delete (yellow on dark red, blue border),
     * GO = OK / Save / Done (dark blue on lime, dark blue border).
     */
    enum class Kind {
        YELLOW_RED, NAVY_VIOLET, ACTIVE, STOP, GO,
        /** Toolbar buttons with a picture, in the looks of ShpPointCap: Open light blue, Save lime,
         *  Exit light red, Undo pink, Select lavender (darker with a red border while on). */
        OPEN, SAVE, EXIT, UNDO, SELECT, SELECT_ON,
        /** Stop Editing: a stop sign on white, dark-red border (as Stop navigating in ForestNavigator). */
        STOP_SIGN,
    }

    /**
     * Android 15 draws apps under the status bar and keyboard: pad the page clear of both. It also
     * ignores the theme's status bar colour, so the navy strip behind the white clock and battery
     * is drawn here, over the padding (older phones have no padding there and colour it themselves).
     */
    fun keepClearOfBars(a: Activity) {
        val root = a.findViewById<View>(android.R.id.content)
        androidx.core.view.WindowCompat.getInsetsController(a.window, root).isAppearanceLightStatusBars = false
        val strip = android.graphics.Paint().apply { color = NAVY }
        root.background = object : android.graphics.drawable.Drawable() {
            override fun draw(canvas: android.graphics.Canvas) {
                canvas.drawRect(0f, 0f, bounds.width().toFloat(), root.paddingTop.toFloat(), strip)
            }
            override fun setAlpha(alpha: Int) {}
            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
            @Deprecated("Deprecated in Java")
            override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
        }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val t = androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            val bars = ins.getInsets(t)
            val ime = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            v.invalidate()
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
    }

    fun landscape(a: Activity) =
        a.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    fun dp(a: Activity, v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.resources.displayMetrics)

    private fun shape(a: Activity, fill: Int, stroke: Int, strokeDp: Float) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(a, strokeDp).toInt(), stroke)
        cornerRadius = dp(a, 6f)
    }

    fun style(b: Button, kind: Kind) = styleOn(b.context as Activity, b, kind)

    fun styleOn(a: Activity, b: Button, kind: Kind) {
        val (fill, stroke, text) = when (kind) {
            Kind.YELLOW_RED -> Triple(YELLOW, RED, Color.BLACK)
            Kind.NAVY_VIOLET -> Triple(NAVY, VIOLET, YELLOW)
            // "switched on" (Select ON, Start Editing while editing): yellow on navy frame
            Kind.ACTIVE -> Triple(YELLOW, NAVY, NAVY)
            Kind.STOP -> Triple(DARK_RED, BLUE, YELLOW)
            Kind.GO -> Triple(LIME, NAVY, NAVY)
            Kind.OPEN -> Triple(0xFF90CAF9.toInt(), 0xFF1565C0.toInt(), Color.BLACK)
            Kind.SAVE -> Triple(0xFFB2FF59.toInt(), 0xFF0D2B6B.toInt(), Color.BLACK)
            Kind.EXIT -> Triple(0xFFFF8A80.toInt(), 0xFFB71C1C.toInt(), Color.BLACK)
            Kind.UNDO -> Triple(0xFFF8BBD0.toInt(), 0xFF8B0000.toInt(), Color.BLACK)
            Kind.SELECT -> Triple(0xFFF3E5F5.toInt(), 0xFF6A1B9A.toInt(), Color.BLACK)
            Kind.SELECT_ON -> Triple(0xFFCE93D8.toInt(), 0xFFD50000.toInt(), Color.BLACK)
            Kind.STOP_SIGN -> Triple(Color.WHITE, 0xFF8B0000.toInt(), Color.BLACK)
        }
        val pressedFill = when (kind) {
            Kind.NAVY_VIOLET -> VIOLET
            Kind.STOP -> RED
            Kind.GO -> 0xFF76FF03.toInt()
            Kind.OPEN -> 0xFF64B5F6.toInt()
            Kind.SAVE -> 0xFF76FF03.toInt()
            Kind.EXIT -> 0xFFFF5252.toInt()
            Kind.UNDO -> 0xFFF48FB1.toInt()
            Kind.SELECT, Kind.SELECT_ON -> 0xFFBA68C8.toInt()
            Kind.STOP_SIGN -> 0xFFFFCDD2.toInt()
            else -> 0xFFFFC107.toInt()
        }
        val pressed = shape(a, pressedFill, stroke, 3f)
        b.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), shape(a, fill, stroke, if (kind == Kind.ACTIVE) 4f else 3f))
        }
        b.backgroundTintList = null
        b.setTextColor(text)
        b.isAllCaps = false
        b.setTypeface(b.typeface, Typeface.BOLD)
        b.stateListAnimator = null
        b.elevation = 0f
    }

    fun button(a: Activity, text: String, kind: Kind, onClick: (View) -> Unit): Button =
        Button(a).apply {
            this.text = text
            textSize = 14f
            minHeight = 0; minimumHeight = 0
            setPadding(dp(a, 2f).toInt(), dp(a, 2f).toInt(), dp(a, 2f).toInt(), dp(a, 2f).toInt())
            style(this, kind)
            setOnClickListener(onClick)
        }

    /**
     * Puts picture [res] on the right of [b], [fraction] of the button's height tall (so it grows
     * with the button on every phone), and the word on the left in small letters, drawn a little
     * narrower than usual so it looks tall. The word shrinks to fit the room the picture leaves.
     */
    fun withIcon(b: Button, res: Int, fraction: Float = 0.85f) {
        val a = b.context as Activity
        val d = androidx.core.content.ContextCompat.getDrawable(a, res)!!.mutate()
        b.isAllCaps = false
        b.text = b.text.toString().lowercase()
        b.textScaleX = 0.8f
        // one line, so a narrow button shrinks the word instead of splitting it ("op / en")
        b.maxLines = if (b.text.contains('\n')) 2 else 1
        b.gravity = Gravity.CENTER
        val pad = dp(a, 4f).toInt()
        b.setPadding(pad, 0, pad, 0)
        b.compoundDrawablePadding = dp(a, 2f).toInt()
        b.setAutoSizeTextTypeUniformWithConfiguration(7, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        b.setCompoundDrawables(null, null, d, null)
        b.addOnLayoutChangeListener { _, l, t, r, bottom, _, _, _, _ ->
            var h = ((bottom - t) * fraction).toInt()
            var w = h * d.intrinsicWidth / d.intrinsicHeight.coerceAtLeast(1)
            val maxW = ((r - l) * 0.5f).toInt()          // leave at least half the width to the word
            if (w > maxW) { h = h * maxW / w.coerceAtLeast(1); w = maxW }
            if (h > 0 && (d.bounds.width() != w || d.bounds.height() != h)) {
                d.setBounds(0, 0, w, h)
                b.post { b.setCompoundDrawables(null, null, d, null) }
            }
        }
    }

    /**
     * Picture [res] alone on [b], centred, [fraction] of the button's height; no word on the face
     * (the word stays as the description screen readers say).
     */
    fun iconOnly(b: Button, res: Int, fraction: Float = 0.95f) {
        val a = b.context as Activity
        b.contentDescription = b.text.toString().replace('\n', ' ')
        b.text = ""
        val layer = android.graphics.drawable.LayerDrawable(arrayOf(
            androidx.core.content.ContextCompat.getDrawable(a, res)!!.mutate()))
        layer.setLayerGravity(0, Gravity.CENTER)
        b.foreground = layer
        b.addOnLayoutChangeListener { _, l, t, r, bottom, _, _, _, _ ->
            val side = minOf(((bottom - t) * fraction).toInt(), r - l)
            if (layer.getLayerWidth(0) != side) { layer.setLayerSize(0, side, side); b.invalidate() }
        }
    }

    /** Lets the words of [b] shrink until they fit in at most two lines, for phones set to large text. */
    fun shrinkToFit(b: Button) {
        b.maxLines = 2
        b.includeFontPadding = false
        b.setAutoSizeTextTypeUniformWithConfiguration(8, 14, 1, TypedValue.COMPLEX_UNIT_SP)
    }

    /** Which look a dialog's bottom button gets, from its label. */
    fun kindFor(label: String): Kind = when (label) {
        "Cancel", "Discard", "Delete", "Not now", "Don't save" -> Kind.STOP
        "OK", "Save", "Done", "Recover", "Insert", "Find next" -> Kind.GO
        "Save As" -> Kind.YELLOW_RED
        else -> Kind.NAVY_VIOLET
    }

    /** Gives the bottom buttons of a shown dialog the house looks (never plain text). */
    fun styleButtons(d: AlertDialog, navy: Set<String> = emptySet()) {
        val a = d.context.let { generateSequence(it) { c -> (c as? android.content.ContextWrapper)?.baseContext }.firstOrNull { c -> c is Activity } } as? Activity ?: return
        for (which in intArrayOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_POSITIVE)) {
            val b = d.getButton(which) ?: continue
            if (b.visibility != View.VISIBLE) continue
            val label = b.text.toString()
            styleOn(a, b, if (label in navy) Kind.NAVY_VIOLET else kindFor(label))
            val h = dp(a, 10f).toInt()
            b.setPadding(h, 0, h, 0)
            b.minHeight = dp(a, 46f).toInt(); b.minimumHeight = b.minHeight
            (b.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.marginStart = dp(a, 6f).toInt(); b.layoutParams = it }
        }
    }

    /** AlertDialog.Builder whose dialogs come with house-style buttons ([navy]: labels to keep NAVY). */
    class Builder(ctx: Activity, private val navy: Set<String> = emptySet()) : AlertDialog.Builder(ctx) {
        override fun create(): AlertDialog = super.create().also { d -> d.setOnShowListener { styleButtons(d, navy) } }
    }

    /** A dialog listing big buttons, one per choice. */
    fun choose(a: Activity, title: String, items: List<String>, kind: Kind = Kind.NAVY_VIOLET, onPick: (Int) -> Unit): AlertDialog {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(a, 12f).toInt(), dp(a, 4f).toInt(), dp(a, 12f).toInt(), dp(a, 4f).toInt()) }
        val scroll = ScrollView(a).apply { addView(box) }
        val dlg = Builder(a).setTitle(title).setView(scroll).setNegativeButton("Cancel", null).create()
        items.forEachIndexed { i, s ->
            box.addView(button(a, s, kind) { dlg.dismiss(); onPick(i) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, if (landscape(a)) 40f else 50f).toInt()).apply {
                topMargin = dp(a, if (landscape(a)) 3f else 5f).toInt()
            })
        }
        dlg.show()
        return dlg
    }

    val PALETTE = listOf(
        0x000000, 0x424242, 0x808080, 0xC0C0C0, 0xFFFFFF,
        0xD32F2F, 0xFF5722, 0xFF9800, 0xFFEB3B, 0xFFF59D,
        0x2E7D32, 0x66BB6A, 0xC8E6C9, 0x00897B, 0x80DEEA,
        0x1A237E, 0x1976D2, 0x90CAF9, 0x8E24AA, 0xF8BBD0,
    )

    /** Colour swatches; [none] adds a "No colour / Automatic" button that gives null. */
    fun pickColor(a: Activity, title: String, none: String?, onPick: (Int?) -> Unit) {
        val grid = GridLayout(a).apply { columnCount = 5; setPadding(dp(a, 12f).toInt(), dp(a, 8f).toInt(), dp(a, 12f).toInt(), 0) }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(grid) }
        val dlg = Builder(a).setTitle(title).setView(box).setNegativeButton("Cancel", null).create()
        val size = dp(a, 52f).toInt()
        for (c in PALETTE) {
            val v = View(a).apply {
                background = GradientDrawable().apply {
                    setColor(0xFF000000.toInt() or c); setStroke(dp(a, 2f).toInt(), 0xFF9E9E9E.toInt()); cornerRadius = dp(a, 6f)
                }
                setOnClickListener { dlg.dismiss(); onPick(c) }
            }
            grid.addView(v, GridLayout.LayoutParams().apply { width = size; height = size; setMargins(6, 6, 6, 6) })
        }
        if (none != null) {
            box.addView(button(a, none, Kind.YELLOW_RED) { dlg.dismiss(); onPick(null) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 48f).toInt()).apply {
                setMargins(dp(a, 12f).toInt(), dp(a, 10f).toInt(), dp(a, 12f).toInt(), 0)
            })
        }
        dlg.show()
    }

    fun message(a: Activity, title: String, text: String) {
        Builder(a).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }

    fun label(a: Activity, text: String, sizeSp: Float = 16f) = TextView(a).apply {
        this.text = text; textSize = sizeSp; setTextColor(Color.BLACK); gravity = Gravity.CENTER_VERTICAL
    }
}
