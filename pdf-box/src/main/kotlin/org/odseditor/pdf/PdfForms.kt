package org.odseditor.pdf

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDPushButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTerminalField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField

/** Reading and filling the form fields (AcroForm) of a PDF. */
object PdfForms {

    class Read(
        val fields: List<FormField>,
        /** The form is an XFA form (made with Adobe LiveCycle): its fields are not AcroForm fields the app can fill. */
        val xfa: Boolean,
        /** The file is signed: saving it again makes the signature invalid. */
        val signed: Boolean,
    )

    fun read(doc: PDDocument): Read {
        val acro = doc.documentCatalog.acroForm ?: return Read(emptyList(), false, false)
        // where each widget is: page by page, as the page lists them
        val pageOf = HashMap<Any, Int>()
        for ((i, page) in doc.pages.withIndex()) for (a in runCatching { page.annotations }.getOrDefault(emptyList())) pageOf[a.cosObject] = i
        val out = ArrayList<FormField>()
        var signed = false
        for (f in acro.fieldTree) {
            if (f !is PDTerminalField) continue
            if (f is PDSignatureField && f.signature != null) signed = true
            val boxes = ArrayList<Pair<Int, Box>>()
            val boxNames = ArrayList<String>()
            for (w in f.widgets) {
                val page = pageOf[w.cosObject] ?: w.page?.let { p -> doc.pages.indexOf(p).takeIf { it >= 0 } } ?: continue
                val r = w.rectangle ?: continue
                boxes.add(page to pageSpace(doc.getPage(page)).boxToShown(r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY))
                boxNames.add(onValues(listOf(w)).firstOrNull() ?: "")
            }
            val name = f.fullyQualifiedName ?: continue
            val label = f.alternateFieldName?.takeIf { it.isNotBlank() } ?: f.partialName ?: name
            val value = runCatching { f.valueAsString }.getOrDefault("") ?: ""
            out.add(when (f) {
                is PDTextField -> FormField(name, label, FieldKind.TEXT, value, boxes = boxes, readOnly = f.isReadOnly, multiline = f.isMultiline, maxLen = maxOf(0, f.maxLen))
                is PDCheckBox -> FormField(name, label, FieldKind.CHECK, value.ifEmpty { FormField.OFF }, listOf(runCatching { f.onValue }.getOrNull() ?: "Yes"), boxes = boxes, readOnly = f.isReadOnly, boxNames = boxNames)
                is PDRadioButton -> {
                    val opts = onValues(f.widgets)
                    FormField(name, label, FieldKind.RADIO, value.ifEmpty { FormField.OFF }, opts, boxes = boxes, readOnly = f.isReadOnly, boxNames = boxNames)
                }
                is PDChoice -> {
                    val opts = runCatching { f.optionsExportValues }.getOrDefault(emptyList())
                    val shown = runCatching { f.optionsDisplayValues }.getOrDefault(opts).let { if (it.size == opts.size) it else opts }
                    val v = runCatching { f.value.firstOrNull() }.getOrNull() ?: ""
                    FormField(name, label, if (f is PDComboBox) FieldKind.CHOICE else FieldKind.LIST, v, opts, shown, boxes, f.isReadOnly)
                }
                is PDSignatureField -> FormField(name, label, FieldKind.SIGNATURE, "", boxes = boxes, readOnly = true)
                is PDPushButton -> FormField(name, label, FieldKind.BUTTON, "", boxes = boxes, readOnly = true)
                else -> FormField(name, label, FieldKind.BUTTON, value, boxes = boxes, readOnly = true)
            })
        }
        // in page order, then top to bottom, then left to right
        out.sortWith(compareBy({ if (it.page < 0) Int.MAX_VALUE else it.page }, { it.boxes.firstOrNull()?.second?.y ?: 0f }, { it.boxes.firstOrNull()?.second?.x ?: 0f }))
        val xfa = runCatching { acro.xfaIsDynamic() }.getOrDefault(false) || (out.isEmpty() && acro.xfa != null)
        return Read(out, xfa, signed)
    }

    private fun set(f: PDField, value: String) {
        when (f) {
            is PDCheckBox -> if (value != FormField.OFF && value.isNotEmpty()) f.check() else f.unCheck()
            is PDRadioButton -> f.setValue(value.ifEmpty { FormField.OFF })
            is PDChoice -> if (value.isEmpty()) f.setValue(emptyList<String>()) else f.setValue(value)
            is PDTextField -> f.setValue(value)
        }
    }

    private val DA_FONT = Regex("/([^\\s/]+)\\s+[-\\d.]+\\s+Tf")

    /** Adds the font named in [f]'s look ("/HeBo 0 Tf ...") to the form's fonts when it is missing; true when it did. */
    private fun addMissingFont(acro: PDAcroForm, f: PDField): Boolean {
        val da = (f as? com.tom_roush.pdfbox.pdmodel.interactive.form.PDVariableText)?.defaultAppearance ?: acro.defaultAppearance ?: return false
        val name = DA_FONT.find(da)?.groupValues?.get(1) ?: return false
        val res = acro.defaultResources ?: PDResources().also { acro.defaultResources = it }
        val cos = COSName.getPDFName(name)
        if (runCatching { res.getFont(cos) }.getOrNull() != null) return false
        val bold = name.contains("Bo", ignoreCase = true) || name.contains("Bd", ignoreCase = true)
        res.put(cos, if (bold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA)
        return true
    }

    /** The "on" names of radio buttons, in the order of their widgets. */
    private fun onValues(widgets: List<PDAnnotationWidget>): List<String> {
        val out = LinkedHashSet<String>()
        for (w in widgets) {
            val n = w.appearance?.normalAppearance ?: continue
            if (!n.isSubDictionary) continue
            for (k in n.subDictionary.keys) if (k.name != FormField.OFF) out.add(k.name)
        }
        return out.toList()
    }

    /**
     * Puts [values] (field name -> value) into the form and draws their look. Returns the labels of
     * the fields that could not be set (their value is stored, and viewers are asked to draw them).
     */
    fun fill(doc: PDDocument, values: Map<String, String>): List<String> {
        if (values.isEmpty()) return emptyList()
        val acro = doc.documentCatalog.acroForm ?: return emptyList()
        acro.needAppearances = false   // so PDFBox draws the look of each value it sets
        val failed = ArrayList<String>()
        for ((name, value) in values) {
            val f: PDField = acro.getField(name) ?: continue
            if (f !is PDCheckBox && f !is PDRadioButton && f !is PDChoice && f !is PDTextField) continue
            try {
                try {
                    set(f, value)
                } catch (e: java.io.IOException) {
                    // the field's look names a font the form does not carry: lend it Helvetica, try again
                    if (!addMissingFont(acro, f)) throw e
                    set(f, value)
                }
            } catch (e: Exception) {
                failed.add(f.alternateFieldName?.takeIf { it.isNotBlank() } ?: f.partialName ?: name)
                if (f is PDTextField || f is PDChoice) runCatching { f.cosObject.setString(COSName.V, value) }
            }
        }
        if (failed.isNotEmpty()) acro.needAppearances = true
        return failed
    }
}
