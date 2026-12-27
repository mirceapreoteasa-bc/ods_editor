package org.odseditor.core.convert

import org.odseditor.core.OdfPackage
import org.odseditor.core.OdsDocument
import org.odseditor.core.OdsFormatException
import org.odseditor.core.OdtDocument

/** The file kinds the editor opens, and which of them it can write. */
enum class DocFormat(val ext: String, val mime: String, val sheet: Boolean, val writable: Boolean, val label: String) {
    ODS("ods", OdfPackage.MIME_ODS, true, true, "OpenDocument spreadsheet (.ods)"),
    XLSX("xlsx", Xlsx.MIME, true, true, "Excel workbook (.xlsx)"),
    XLS("xls", Xls.MIME, true, true, "Excel 97–2003 workbook (.xls)"),
    /** One sheet as text: values only. Saving keeps the separator, character set and line endings it was opened with. */
    CSV("csv", Csv.MIME, true, true, "Comma-separated values (.csv)"),
    TSV("tsv", Csv.MIME_TSV, true, true, "Tab-separated values (.tsv)"),
    ODT("odt", OdfPackage.MIME_ODT, false, true, "OpenDocument text (.odt)"),
    DOCX("docx", Docx.MIME, false, true, "Word document (.docx)"),
    DOC("doc", Doc.MIME, false, true, "Word 97–2003 document (.doc)"),
    TXT("txt", "text/plain", false, true, "Plain text (.txt)"),
    MD("md", Markdown.MIME, false, true, "Markdown (.md)"),
    /** reStructuredText: shown formatted, edited and saved as its source text. */
    RST("rst", "text/x-rst", false, true, "reStructuredText (.rst)"),
    /** dBase tables (also the attribute table of a Shapefile): cells can be changed, the table itself not. */
    DBF("dbf", Dbf.MIME, true, true, "dBase table (.dbf)"),
    /** BAF_cap's ground-call files: plain text with another extension. Read only. */
    DAT("dat", "text/plain", false, false, "BAF_cap data file (.dat, read only)");

    /** True for the OpenDocument kinds the editor works on directly (saved in place, nothing lost). */
    val native get() = this == ODS || this == ODT

    companion object {
        fun byExt(name: String?): DocFormat? {
            val e = name?.substringAfterLast('.', "")?.lowercase() ?: return null
            return entries.firstOrNull { it.ext == e } ?: when (e) {
                "ott" -> ODT
                "text" -> TXT
                "markdown", "mdown", "mkd", "mkdn" -> MD
                "rest" -> RST
                "tab" -> TSV
                else -> null
            }
        }

        /**
         * What to offer in Save As for a spreadsheet / a text document that came from [current].
         * .dbf and .rst are only copies of an opened one: they are not made from other documents.
         */
        fun saveChoices(sheet: Boolean, current: DocFormat? = null) =
            entries.filter { it.sheet == sheet && it.writable && ((it != DBF && it != RST) || it == current) }

        /** Every MIME type the Open picker should offer. */
        val openMimes = arrayOf(
            OdfPackage.MIME_ODS, OdfPackage.MIME_ODT, "application/vnd.oasis.opendocument.text-template",
            Xlsx.MIME, Xls.MIME, Docx.MIME, Doc.MIME, "text/plain", "application/octet-stream", "application/zip",
            "application/x-zip-compressed", "application/vnd.ms-office", "application/x-msexcel", "application/x-msword",
            Markdown.MIME, "text/x-markdown", "text/x-rst", Csv.MIME, "text/comma-separated-values", "text/x-csv", "application/csv", Csv.MIME_TSV, Dbf.MIME, "application/dbf", "application/dbase", "application/x-dbase",
            "application/pdf",
        )
    }
}

/** An opened file: the document the editor shows, the format it came from and how to write it back. */
class Opened(
    val sheet: OdsDocument?,
    val text: OdtDocument?,
    val format: DocFormat,
    /** For text files: character set and line endings to keep when saving. */
    val encoding: TextEncoding? = null,
    /** For Markdown: the text as read, so saving keeps the parts that were not changed. For .rst: its source, to edit. */
    val original: String? = null,
    /** Something to tell the user once the file is open (e.g. "only the first rows were read"), or null. */
    val note: String? = null,
    /** For .dbf: the table as read, into which the changed cells are written. */
    val dbf: Dbf.Table? = null,
    /** For .csv / .tsv: the file as read, whose unchanged cells keep their text at Save. */
    val csv: Csv.Table? = null,
)

object Formats {

    /** The file's format from its first bytes, the name only telling .dat from .txt. */
    fun detect(bytes: ByteArray, name: String?): DocFormat {
        val byName = DocFormat.byExt(name)
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            val parts = try { OdfPackage.read(bytes) } catch (e: OdsFormatException) { throw OdsFormatException("Damaged file: ${e.message}") }
            OdfPackage.mimeOf(parts)?.let { m ->
                if (m.startsWith(OdfPackage.MIME_ODS)) return DocFormat.ODS
                if (m.startsWith(OdfPackage.MIME_ODT)) return DocFormat.ODT
            }
            if (parts.keys.any { it.startsWith("xl/") }) return DocFormat.XLSX
            if (parts.keys.any { it.startsWith("word/") }) return DocFormat.DOCX
            parts["content.xml"]?.toString(Charsets.UTF_8)?.let { c ->
                if (c.contains("office:spreadsheet")) return DocFormat.ODS
                if (c.contains("office:text")) return DocFormat.ODT
            }
            throw OdsFormatException("This zip file is not a document this app can open (.ods, .odt, .xlsx, .docx)")
        }
        if (Cfb.isCfb(bytes)) {
            val names = Cfb.Reader(bytes).names
            if (names.any { it.equals("Workbook", true) || it.equals("Book", true) }) return DocFormat.XLS
            if (names.any { it.equals("WordDocument", true) }) return DocFormat.DOC
            if (names.any { it.equals("EncryptedPackage", true) }) throw OdsFormatException("This file is password-protected")
            throw OdsFormatException("This old Office file is not a workbook or a Word document")
        }
        if (bytes.size >= 5 && String(bytes, 0, 5, Charsets.ISO_8859_1) == "{\\rtf") throw OdsFormatException("RTF files are not supported. Open it in LibreOffice or Word and save it as .docx")
        if (bytes.size >= 4 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "%PDF") throw OdsFormatException("PDF files open in the PDF viewer, not in the editor")
        if (Dbf.looksLikeDbf(bytes, byName == DocFormat.DBF)) return DocFormat.DBF
        if (PlainText.looksLikeText(bytes)) return when (byName) {
            DocFormat.DAT, DocFormat.MD, DocFormat.RST, DocFormat.CSV, DocFormat.TSV -> byName
            else -> DocFormat.TXT
        }
        if (byName == DocFormat.DBF) throw OdsFormatException("This .dbf file is damaged or of an unknown kind")
        throw OdsFormatException("Not a document this app can open")
    }

    fun open(bytes: ByteArray, name: String?): Opened {
        return when (val f = detect(bytes, name)) {
            DocFormat.ODS -> Opened(OdsDocument.load(bytes), null, f)
            DocFormat.ODT -> Opened(null, OdtDocument.load(bytes), f)
            DocFormat.XLSX -> Opened(OdsDocument.load(OdfBuild.ods(Xlsx.read(bytes))), null, f)
            // .xls files from LibreOffice store text formula results as 0: work them out again
            DocFormat.XLS -> Opened(OdsDocument.load(OdfBuild.ods(Xls.read(bytes))).also { it.recalculateOnOpen() }, null, f)
            DocFormat.DOCX -> Opened(null, OdtDocument.load(OdfBuild.odt(Docx.read(bytes))), f)
            DocFormat.DOC -> Opened(null, OdtDocument.load(OdfBuild.odt(Doc.read(bytes))), f)
            DocFormat.TXT, DocFormat.DAT -> {
                val (text, enc) = PlainText.decode(bytes)
                Opened(null, plainDocument(text, f == DocFormat.DAT), f, enc)
            }
            DocFormat.MD -> {
                val (text, enc) = PlainText.decode(bytes)
                Opened(null, OdtDocument.load(OdfBuild.odt(Markdown.read(text))), f, enc, original = text)
            }
            DocFormat.RST -> {
                val (text, enc) = PlainText.decode(bytes)
                Opened(null, rstDocument(text), f, enc, original = text)
            }
            DocFormat.DBF -> {
                val (wb, note) = Dbf.read(bytes, name)
                Opened(OdsDocument.load(OdfBuild.ods(wb)), null, f, note = note, dbf = Dbf.Table(bytes))
            }
            DocFormat.CSV, DocFormat.TSV -> {
                val (wb, note, table) = Csv.read(bytes, name ?: "Sheet1.${f.ext}")
                Opened(OdsDocument.load(OdfBuild.ods(wb)), null, f, table.style.encoding, note = note, csv = table)
            }
        }
    }

    private fun plainDocument(text: String, mono: Boolean) =
        OdtDocument.load(OdfBuild.odt(TextDocData(PlainText.toDoc(text).blocks, 11f, if (mono) Markdown.MONO else null)))

    /** A .rst file as it is shown: titles, lists and tables formatted. */
    fun rstDocument(text: String): OdtDocument = OdtDocument.load(OdfBuild.odt(Rst.read(text)))

    /** A .rst file as it is edited: its own text, line by line. The formatted view leaves out comments and link names. */
    fun rstSource(text: String): OdtDocument = plainDocument(text, true)

    /** The text of a document that shows source text ([rstSource]). */
    fun sourceText(doc: OdtDocument): String = PlainText.fromDoc(Extract.text(doc))

    /**
     * The bytes of [sheet] or [text] in [format]. Marks the document saved when [markSaved].
     * Text files keep [encoding]; when an edit brought in characters the old character set
     * cannot hold, UTF-8 is used instead (the second value says so). [dbf] is the table a .dbf
     * came from. A .rst is written from its source text ([source]: [text] is that), else as it was.
     * A .csv / .tsv holds the sheet number [sheetIndex]; [csv] is the file it was opened from (then
     * only the changed cells get new text), null for a new one.
     */
    fun save(sheet: OdsDocument?, text: OdtDocument?, format: DocFormat, encoding: TextEncoding?, markSaved: Boolean = true, original: String? = null,
             dbf: Dbf.Table? = null, source: Boolean = false, csv: Csv.Table? = null, sheetIndex: Int = 0): Pair<ByteArray, TextEncoding?> {
        if (!format.writable) throw OdsFormatException("${format.label}: this kind of file is not written by the app. Use Save As")
        val out: Pair<ByteArray, TextEncoding?> = when (format) {
            DocFormat.ODS -> (sheet ?: wrong(format)).save(markSaved) to null
            DocFormat.ODT -> (text ?: wrong(format)).save(markSaved) to null
            DocFormat.XLSX -> Xlsx.write(Extract.workbook(sheet ?: wrong(format))) to null
            DocFormat.XLS -> Xls.write(Extract.workbook(sheet ?: wrong(format))) to null
            DocFormat.DBF -> {
                val table = dbf ?: throw OdsFormatException("The .dbf file as it was before could not be read, so the changes cannot be put into it. Use Save As to keep them as .ods")
                table.write((sheet ?: wrong(format)).sheets[0]) to null
            }
            DocFormat.CSV, DocFormat.TSV -> {
                val doc = sheet ?: wrong(format)
                val i = sheetIndex.coerceIn(0, doc.sheets.size - 1)
                if (csv != null && i == 0) csv.write(doc.sheets[0])
                else Csv.write(doc.sheets[i], Csv.defaultStyle(format == DocFormat.TSV).let { st -> if (encoding != null) st.copy(encoding = encoding) else st })
            }
            DocFormat.DOCX -> Docx.write(Extract.text(text ?: wrong(format))) to null
            DocFormat.DOC -> Doc.write(Extract.text(text ?: wrong(format))) to null
            DocFormat.TXT, DocFormat.DAT, DocFormat.MD, DocFormat.RST -> {
                val doc = Extract.text(text ?: wrong(format))
                val s = when {
                    format == DocFormat.MD -> Markdown.write(doc, original)
                    format == DocFormat.RST && !source -> PlainText.fromDoc(PlainText.toDoc(original ?: wrong(format)))
                    else -> PlainText.fromDoc(doc)
                }
                var enc = encoding ?: TextEncoding.DEFAULT
                if (!PlainText.fits(s, enc)) enc = enc.copy(charset = "UTF-8", bom = false)
                PlainText.encode(s, enc) to enc
            }
        }
        if (markSaved && !format.native) { sheet?.markSaved(); text?.markSaved() }
        return out
    }

    private fun wrong(f: DocFormat): Nothing = throw OdsFormatException("A ${if (f.sheet) "spreadsheet" else "text document"} cannot be saved as ${f.label}")

    /** What is lost when saving in [format], for a one-time note; null when nothing worth saying. */
    fun lossNote(format: DocFormat): String? = when (format) {
        DocFormat.ODS, DocFormat.ODT, DocFormat.DAT, DocFormat.RST -> null
        DocFormat.DBF -> "Saved as .dbf: only the values you changed are written; all else in the table stays as it was. Formulas are saved as their value, and fonts, colours and widths are not kept."
        DocFormat.MD -> "Saved as Markdown: headings, bold, italic, strike, code, links, lists and tables are kept. Parts you did not change keep their Markdown text as it was. Fonts, colours, sizes, underline, alignment and pictures are not kept."
        DocFormat.CSV, DocFormat.TSV -> "Saved as .${format.ext}: only the values of the sheet on screen are kept. Formulas are saved as their values; fonts, colours, number formats, widths and other sheets are not kept. Cells you did not change keep their text as it was."
        DocFormat.XLSX -> "Saved as .xlsx: values, formulas, fonts, colours, borders, number formats, column widths and merged cells are kept. Charts, comments, conditional formatting and other Excel extras in the original file are not."
        DocFormat.XLS -> "Saved as .xls: values, formulas, fonts, colours, borders, number formats, column widths and merged cells are kept. Formulas using named ranges are saved as their value. Charts and comments are not kept."
        DocFormat.DOCX -> "Saved as .docx: text, headings, fonts, colours, lists, tables and pictures are kept. Headers, footers, footnotes, comments and tracked changes in the original file are not."
        DocFormat.DOC -> "Saved as .doc: text, headings, fonts, colours, tables and lists (as • / 1. marks) are kept. Pictures become \"[picture]\". Headers, footers and footnotes are not kept. Use .docx to keep pictures."
        DocFormat.TXT -> "Saved as plain text: only the words are kept (no fonts, colours or pictures). Table cells are separated by tabs."
    }
}
