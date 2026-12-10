package org.odseditor.app

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * The Settings page from the sketch. The five defaults shape every new spreadsheet
 * (Open → New ods); files that already exist keep their own look. Recalculate decides
 * whether formulas update after every change.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var box: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = Ui.dp(this@SettingsActivity, 16f).toInt()
            setPadding(p, p, p, p)
        }
        setContentView(ScrollView(this).apply { addView(box) })
        Ui.keepClearOfBars(this)
        build()
    }

    private fun build() {
        box.removeAllViews()
        box.addView(TextView(this).apply {
            text = "Settings"; textSize = 26f; setTextColor(Ui.NAVY); gravity = Gravity.CENTER
            setPadding(0, 0, 0, Ui.dp(this@SettingsActivity, 6f).toInt())
        })
        box.addView(TextView(this).apply {
            text = "The defaults are used for new spreadsheets (Open → New ods). Files you open keep their own look."
            textSize = 14f; setTextColor(0xFF555555.toInt())
            setPadding(0, 0, 0, Ui.dp(this@SettingsActivity, 10f).toInt())
        })

        row("Default font", prefs.defaultFont) {
            Ui.choose(this, "Default font", Prefs.FONTS) { prefs.defaultFont = Prefs.FONTS[it]; build() }
        }
        row("Default size", "${prefs.defaultSize.toInt()} pt") {
            Ui.choose(this, "Default size", Prefs.SIZES.map { "${it.toInt()} pt" }) { prefs.defaultSize = Prefs.SIZES[it]; build() }
        }
        colorRow("Default font color", prefs.defaultTextColor) {
            Ui.pickColor(this, "Default font color", "Automatic (black)") { prefs.defaultTextColor = it ?: 0; build() }
        }
        colorRow("Default background", prefs.defaultBackground.takeIf { it >= 0 }) {
            Ui.pickColor(this, "Default background", "No background") { prefs.defaultBackground = it ?: -1; build() }
        }
        val borderNames = mapOf("none" to "None", "black" to "Thin black", "gray" to "Thin gray")
        row("Default cell borders", borderNames[prefs.defaultBorders] ?: "None") {
            val keys = borderNames.keys.toList()
            Ui.choose(this, "Default cell borders", keys.map { borderNames[it]!! }) { prefs.defaultBorders = keys[it]; build() }
        }
        recalcRow()
        box.addView(Ui.button(this, "Back", Ui.Kind.YELLOW_RED) { finish() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52f).toInt()).apply {
            topMargin = Ui.dp(this@SettingsActivity, 24f).toInt()
        })
    }

    private fun line(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        box.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@SettingsActivity, 60f).toInt()))
    }

    private fun row(label: String, value: String, onClick: () -> Unit) {
        val l = line()
        l.addView(Ui.label(this, label, 17f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        l.addView(Ui.button(this, value, Ui.Kind.NAVY_VIOLET) { onClick() }, LinearLayout.LayoutParams(0, Ui.dp(this, 48f).toInt(), 1f))
    }

    private fun colorRow(label: String, rgb: Int?, onClick: () -> Unit) {
        val l = line()
        l.addView(Ui.label(this, label, 17f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        val b = Button(this).apply {
            text = if (rgb == null) "None" else ""
            background = GradientDrawable().apply {
                setColor(if (rgb == null) Color.WHITE else 0xFF000000.toInt() or rgb)
                setStroke(Ui.dp(this@SettingsActivity, 3f).toInt(), Ui.VIOLET)
                cornerRadius = Ui.dp(this@SettingsActivity, 6f)
            }
            isAllCaps = false
            setOnClickListener { onClick() }
        }
        l.addView(b, LinearLayout.LayoutParams(0, Ui.dp(this, 48f).toInt(), 1f))
    }

    /** "Recalculate [ON|OFF]" as in the sketch: the chosen half is highlighted. */
    private fun recalcRow() {
        val l = line()
        l.addView(Ui.label(this, "Recalculate", 17f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        val pair = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val on = Ui.button(this, "ON", if (prefs.recalculate) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET) { prefs.recalculate = true; build() }
        val off = Ui.button(this, "OFF", if (!prefs.recalculate) Ui.Kind.ACTIVE else Ui.Kind.NAVY_VIOLET) { prefs.recalculate = false; build() }
        pair.addView(on, LinearLayout.LayoutParams(0, Ui.dp(this, 48f).toInt(), 1f))
        pair.addView(off, LinearLayout.LayoutParams(0, Ui.dp(this, 48f).toInt(), 1f))
        l.addView(pair, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(TextView(this).apply {
            text = if (prefs.recalculate) "Formulas update after every change."
            else "Formulas keep their values until Formula → Recalculate now. A new formula is still worked out when you type it."
            textSize = 13f; setTextColor(0xFF555555.toInt())
        })
    }
}
