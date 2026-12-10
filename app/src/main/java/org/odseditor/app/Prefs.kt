package org.odseditor.app

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.odseditor.core.NewDocDefaults

/** Settings page values and the Recent list, kept in SharedPreferences. */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("ods_editor", Context.MODE_PRIVATE)

    var defaultFont: String
        get() = p.getString("font", "Liberation Sans")!!
        set(v) = p.edit().putString("font", v).apply()

    var defaultSize: Float
        get() = p.getFloat("size", 10f)
        set(v) = p.edit().putFloat("size", v).apply()

    var defaultTextColor: Int
        get() = p.getInt("textColor", 0x000000)
        set(v) = p.edit().putInt("textColor", v).apply()

    /** -1 = no background. */
    var defaultBackground: Int
        get() = p.getInt("background", -1)
        set(v) = p.edit().putInt("background", v).apply()

    /** "none", "black" or "gray". */
    var defaultBorders: String
        get() = p.getString("borders", "none")!!
        set(v) = p.edit().putString("borders", v).apply()

    var recalculate: Boolean
        get() = p.getBoolean("recalc", true)
        set(v) = p.edit().putBoolean("recalc", v).apply()

    fun newDocDefaults() = NewDocDefaults(
        fontName = defaultFont,
        fontSizePt = defaultSize,
        textColor = defaultTextColor,
        background = defaultBackground.takeIf { it >= 0 },
        borders = defaultBorders != "none",
        borderColor = if (defaultBorders == "gray") 0x808080 else 0x000000,
    )

    // ------------------------------------------------------------------ recent files

    data class Recent(val uri: Uri, val name: String, val time: Long)

    fun recent(): List<Recent> {
        val arr = runCatching { JSONArray(p.getString("recent", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val o = arr.getJSONObject(i)
                Recent(Uri.parse(o.getString("uri")), o.getString("name"), o.optLong("time"))
            }.getOrNull()
        }
    }

    fun addRecent(uri: Uri, name: String) {
        val list = listOf(Recent(uri, name, System.currentTimeMillis())) + recent().filter { it.uri != uri }
        save(list.take(MAX_RECENT))
    }

    fun removeRecent(uri: Uri) = save(recent().filter { it.uri != uri })

    private fun save(list: List<Recent>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("uri", it.uri.toString()).put("name", it.name).put("time", it.time)) }
        p.edit().putString("recent", arr.toString()).apply()
    }

    companion object {
        const val MAX_RECENT = 15
        val FONTS = listOf(
            "Liberation Sans", "Liberation Serif", "Liberation Mono",
            "Arial", "Calibri", "Times New Roman", "Courier New", "DejaVu Sans",
        )
        val SIZES = listOf(6f, 7f, 8f, 9f, 10f, 11f, 12f, 14f, 16f, 18f, 20f, 24f, 28f, 36f)
    }
}
