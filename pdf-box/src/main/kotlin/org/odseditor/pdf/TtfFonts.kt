package org.odseditor.pdf

import com.tom_roush.fontbox.ttf.TTFParser
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * One TrueType file, measured with fontbox (read whole at once, so the screen and the save can
 * measure at the same time). [bytes] are embedded in the PDF as a subset.
 */
class TtfFace(override val key: String, val bytes: ByteArray) : FontFace {
    private val ttf = TTFParser(false, false).parse(ByteArrayInputStream(bytes))
    private val cmap = ttf.getUnicodeCmapLookup(false)
    private val unitsPerEm = ttf.unitsPerEm.toFloat()
    private val widths = ConcurrentHashMap<Int, Float>()

    override val ascent: Float = (ttf.horizontalHeader?.ascender ?: 800).toFloat() / unitsPerEm
    override val descent: Float = -(ttf.horizontalHeader?.descender ?: -200).toFloat() / unitsPerEm
    override val lineHeight: Float = ascent + descent + (ttf.horizontalHeader?.lineGap ?: 0).toFloat() / unitsPerEm

    override fun has(cp: Int): Boolean = cmap.getGlyphId(cp) != 0

    override fun width(cp: Int): Float = widths.getOrPut(cp) { ttf.getAdvanceWidth(cmap.getGlyphId(cp)).toFloat() / unitsPerEm }
}

/** The app's fonts ([FontNames]); [load] reads a file of assets/fonts by name. */
class TtfFonts(private val load: (String) -> ByteArray) : FontSource {
    private val faces = ConcurrentHashMap<String, TtfFace>()

    override fun face(family: String, bold: Boolean, italic: Boolean): TtfFace {
        val file = FontNames.file(family, bold, italic)
        return faces.getOrPut(file) { TtfFace(file, load(file)) }
    }
}
