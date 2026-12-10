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

    enum class Kind { YELLOW_RED, NAVY_VIOLET, ACTIVE }

    /** Android 15 draws apps under the status bar and keyboard: pad the page clear of both. */
    fun keepClearOfBars(a: Activity) {
        val root = a.findViewById<View>(android.R.id.content)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val t = androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            val bars = ins.getInsets(t)
            val ime = ins.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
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

    fun style(b: Button, kind: Kind) {
        val a = b.context as Activity
        val (fill, stroke, text) = when (kind) {
            Kind.YELLOW_RED -> Triple(YELLOW, RED, Color.BLACK)
            Kind.NAVY_VIOLET -> Triple(NAVY, VIOLET, YELLOW)
            // "switched on" (Select ON, Start Editing while editing): yellow on navy frame
            Kind.ACTIVE -> Triple(YELLOW, NAVY, NAVY)
        }
        val pressed = shape(a, if (kind == Kind.NAVY_VIOLET) VIOLET else 0xFFFFC107.toInt(), stroke, 3f)
        b.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), shape(a, fill, stroke, if (kind == Kind.ACTIVE) 4f else 3f))
        }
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

    /** A dialog listing big buttons, one per choice. */
    fun choose(a: Activity, title: String, items: List<String>, kind: Kind = Kind.NAVY_VIOLET, onPick: (Int) -> Unit): AlertDialog {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(a, 12f).toInt(), dp(a, 4f).toInt(), dp(a, 12f).toInt(), dp(a, 4f).toInt()) }
        val scroll = ScrollView(a).apply { addView(box) }
        val dlg = AlertDialog.Builder(a).setTitle(title).setView(scroll).setNegativeButton("Cancel", null).create()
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
        val dlg = AlertDialog.Builder(a).setTitle(title).setView(box).setNegativeButton("Cancel", null).create()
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
        AlertDialog.Builder(a).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }

    fun label(a: Activity, text: String, sizeSp: Float = 16f) = TextView(a).apply {
        this.text = text; textSize = sizeSp; setTextColor(Color.BLACK); gravity = Gravity.CENTER_VERTICAL
    }
}
