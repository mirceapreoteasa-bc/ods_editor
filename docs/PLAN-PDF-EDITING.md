# Plan: editing PDFs on the phone (fill forms, text boxes)

Status: **built** (2026-12-26). The user approved it with all three fonts. Built as planned, with these
differences: the PDFBox code is in `pdf-box/` (compiled into the app) and tested on the PC against desktop
PDFBox 2.0.29 by `pdf-box-test/`; the highlighter button is called **Marker**. Tried on the Armor 30 Pro
(forms, text boxes, pen, marker, Undo / Redo, Save, Save As, move / resize, recovery, a 400-page PDF and a locked
one). The user tried pinch zoom and two-finger moving while editing.

Today a `.pdf` opens in `PdfActivity` (Android's own PdfRenderer): view only, nothing is written.
Goal: (a) fill in the form fields a PDF already has, (b) add text boxes like the desktop
pdf_editor, (c) finger pen and highlighter (cheap, since the desktop code already has them).

## 1. New dependency (needs the user's OK)

Android cannot write PDFs by itself. **PdfBox-Android** (`com.tom-roush:pdfbox-android:2.0.27.0`,
Apache-2.0, Maven Central) is a port of PDFBox 2.0, the same library the desktop pdf_editor uses,
so its code carries over with only the package names changed (`org.apache.pdfbox` →
`com.tom_roush.pdfbox`).

- Size: the library is 1.8 MB of code plus 4.6 MB of resources (character maps, one font), so the
  APK grows by about **3.5–4 MB** (0.3.0 is 2.9 MB → about 6.5–7 MB).
- It pulls in BouncyCastle (another 11 MB). That is only needed for PDFs locked with a
  certificate, so it is **left out** (`exclude(group = "org.bouncycastle")`). Normal password locks
  still work.
- Fonts for text boxes: Liberation Sans, Serif and Mono, 4 styles each (free, SIL Open Font
  License, the same files as on Ubuntu) as app assets: about **+2.5 MB** more in the APK. Smaller
  choice: Sans only (+0.8 MB). The same font file is used to draw on screen and to write into the
  PDF, so line breaks are the same in both.

## 2. What goes where

- **`pdf-core`** (new plain Kotlin/JVM module, no dependencies, like `ods-core`): copied from
  `~/projects/PDF_EDITOR/pdf-core`, not changed there.
  - `Overlay.kt` (text box, pen / highlight stroke, box, style, Wrap / Shrink) as is.
  - `TextLayout.kt`: line breaking, shrinking, alignment; it measures through a small `Measure`
    interface instead of fontbox directly, so it is testable without PDFBox.
  - `PageSpace` (from `Flatten.kt`): page as shown (crop box, turned 0/90/180/270) ↔ PDF points.
  - `FormField` model: name, kind (text, multi-line text, check box, radio group, list, choice),
    value, choices, page and box, read only / required, max length.
  - Undo of the overlay list and form values (plain lists: cheap).
  - JUnit tests: layout, shrink-to-fit, rotation / crop-box mapping (the desktop tests' numbers).
- **`app`**: everything that touches PDFBox-Android or the screen.
  - `PdfEdit.kt`: open with PDFBox, read form fields, fill them, write overlays into pages
    (desktop `Flatten.kt` with Android font loading), save.
  - `PdfActivity.kt` grows an edit mode; `PdfPageView` draws overlays over the rendered page.
  - Fonts: `assets/fonts/Liberation*.ttf`, loaded by fontbox (measure + embed as a subset) and by
    `Typeface.createFromAsset` (screen).

## 3. On the phone

Same house rules: big buttons, yellow / red for file commands, navy / violet for editing, every
command a button, plain words.

- A PDF still opens **VIEW ONLY** in the PdfRenderer viewer (fast, low memory; unchanged).
- **Start Editing** (the usual "edit" button) loads the file into PDFBox in the background and
  shows the editing buttons: **Fill Form** (only when the PDF has fields), **Text**, **Pen**,
  **Highlight**, **Select**, **Undo** (hold = Redo), **Save**, **Save As**, **Stop Editing**.
- **Fill Form**: a page with one input box per field, in page order, each with its name:
  text boxes, check boxes as ON / OFF buttons, radio groups and lists as buttons to choose from.
  **Show on page** jumps to the field. Saving sets the values and their look in the file; the form
  stays fillable (not flattened). XFA-only forms (some government forms) are refused with a plain
  message.
- **Text**: drag a rectangle with one finger (pinch still zooms), type into it (the keyboard opens),
  then a button bar: **Font** (Sans / Serif / Mono), **Size − / +**, **B**, **I**, **Colour**
  (colour buttons), **Align** (left / centre / right), **Fit** (Wrap / Shrink), **Delete**.
  **Select**: tap a box to change it, drag it to move, drag a big corner handle to resize.
- **Pen / Highlight**: draw with one finger; colour and width buttons.
- **Save**: writes the text boxes and strokes into the pages (like the desktop app) and the form
  values, then shows the saved file. After saving, text boxes are part of the page and cannot be
  moved any more (same as the desktop). The first Save asks once: "Save over the PDF, or Save As a
  copy?". The file as opened is kept in the app's storage until the next file is opened.
- **Unsaved changes are kept safe**: the overlay list and form values go into the recovery folder
  (as the other documents do) and are offered at the next start.

## 4. Memory and speed (256 MB phones)

- The viewer stays PdfRenderer: opening and scrolling are as fast as today.
- PDFBox is only loaded at Start Editing, with `MemoryUsageSetting.setupMixed` (at most ~32 MB in
  memory, the rest in a temporary file in the app's cache), so big PDFs do not run out of memory.
- Save writes to a temporary file first, then copies to the chosen file, so a failed save never
  leaves half a PDF. Overlays are kept as a list until Save (no PDF work while typing).
- Fonts are embedded as subsets (only the letters used): a few KB per font in the saved PDF.
- PDFs locked with a password to open: refused for editing (viewing as today). Locked only against
  changes: edited, and the lock is taken off in the saved copy (the user is told).

## 5. Tests

- `pdf-core` JUnit tests on the PC (layout, mapping, form model, undo).
- Writer: first check whether PdfBox-Android's code runs in a plain JVM test (its core is Java;
  only pictures and drawing use Android). If yes, JVM tests write PDFs and check them with
  `pdftotext -bbox` / `pdfinfo` like the desktop `PdfCoreTest` (word positions, rotated and
  cropped pages, form values read back with the desktop PDFBox from the Ubuntu package, already on this PC). If not, the same
  checks run on PDFs saved by the app on the emulator / phone and copied back.
- Real files: the 66 PDFs with form fields and the 14 with turned pages that the desktop app was
  tried on: fill every field, add a text box on the first and last page, save, read back.
- By hand on the Armor 30 Pro (asking before installing): drag / type / move / resize, pinch while
  in Text, keyboard covering the box, Save over a file from the Files app.

## 6. Order of work

1. Dependency + fonts, check PdfBox-Android in JVM tests, `pdf-core` with tests.
2. Form filling (smaller, most useful): read fields, Fill Form page, save, tests.
3. Text boxes: drawing on the page, typing, style bar, move / resize, Save, tests.
4. Pen / highlight, Undo / Redo, recovery.
5. Docs (README, user guide, AGENTS.md), debug APK, then the phones.

Later, not in this plan: pictures and signatures, comments (PDF annotations), page changes
(turn / delete / join), incremental save (keeps digital signatures valid).
