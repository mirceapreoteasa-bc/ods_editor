package org.odseditor.pdf

/**
 * The measurements of one font file the layout needs. The same file is embedded in the PDF and
 * drawn on screen, so what the screen shows lines up with what is saved.
 */
interface FontFace {
    /** Which file (for caching the embedded font). */
    val key: String
    /** Height above the baseline and below it (positive), per 1 pt of font size. */
    val ascent: Float
    val descent: Float
    /** Line height per 1 pt of font size (ascent + descent + line gap). */
    val lineHeight: Float
    fun has(cp: Int): Boolean
    /** Advance width of one character for a font size of 1 pt. */
    fun width(cp: Int): Float

    fun width(s: String, size: Float): Float {
        var w = 0f
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            w += width(cp)
            i += Character.charCount(cp)
        }
        return w * size
    }

    /** [s] with the characters this font has no picture for replaced by '?'. */
    fun clean(s: String): String {
        val b = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            when {
                cp == '\t'.code -> b.append("    ")
                cp == '\n'.code -> b.append('\n')
                cp < 32 -> {}
                has(cp) -> b.appendCodePoint(cp)
                else -> b.append(if (has('?'.code)) '?' else ' ')
            }
            i += Character.charCount(cp)
        }
        return b.toString()
    }
}

/** Gives the face of a family in a style. */
fun interface FontSource {
    fun face(family: String, bold: Boolean, italic: Boolean): FontFace
}

/** The three font families the app carries (Liberation: they measure like Arial, Times and Courier). */
object FontNames {
    const val SANS = "Liberation Sans"
    const val SERIF = "Liberation Serif"
    const val MONO = "Liberation Mono"
    const val DEFAULT = SANS
    val all = listOf(SANS, SERIF, MONO)

    /** Short names for the buttons. */
    fun label(family: String) = when (family) { SERIF -> "Serif"; MONO -> "Mono"; else -> "Sans" }

    /** The file of [family] in a style, as in the app's assets/fonts. */
    fun file(family: String, bold: Boolean, italic: Boolean): String {
        val base = if (family in all) family.replace(" ", "") else SANS.replace(" ", "")
        val style = when { bold && italic -> "BoldItalic"; bold -> "Bold"; italic -> "Italic"; else -> "Regular" }
        return "$base-$style.ttf"
    }
}
