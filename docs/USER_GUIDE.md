# ods_editor user guide

How to use ods_editor on an Android phone: opening files, editing spreadsheets and text
documents, saving, and what to do when something goes wrong.

**Contents:**
[Install](#install) ·
[The screen](#the-screen) ·
[Opening files](#opening-files) ·
[Spreadsheets](#spreadsheets) ·
[Text documents](#text-documents) ·
[Undo and Redo](#undo-and-redo) ·
[Saving](#saving) ·
[Unsaved changes are kept safe](#unsaved-changes-are-kept-safe) ·
[Settings](#settings) ·
[When something goes wrong](#when-something-goes-wrong)

## Install

1. On the phone, open the [latest release](https://github.com/mirceapreoteasa-bc/ods_editor/releases/latest)
   and download the `.apk` file.
2. Open the downloaded file. Android asks you to allow installing apps from your browser or
   file manager: allow it for this install.
3. Tap **Install**, then **Open**.

Android 8 or newer.

## The screen

<img src="screenshot-sheet.png" width="300" align="right" alt="ods_editor with a spreadsheet open">

- **Toolbar**: 15 buttons in three rows. Yellow buttons with a red border work on files
  (Open, Save, Save As, Exit, Settings). Navy buttons edit the document; they are greyed out
  until you press **Start Editing**.
- **Status line** under the toolbar: `VIEW ONLY` or `EDITING`, then details, then the file
  name. A `*` after the name means there are changes that are not saved yet.
- **Spreadsheets** also show the sheet tabs, the cell name (`A1`) with the input box and
  **OK**, and the grid.
- **Text documents** show the page. Three buttons change there: **Insert row** becomes
  **Paragraph**, **Insert column** becomes **Insert**, and **Formula** becomes **Find**.

Turning the phone sideways works too: the toolbar gets shorter buttons.

<br clear="right">

## Opening files

Press **Open**:

- **File explorer**: Android's file picker. Pick any file the app can open.
- **Recent**: the last 15 files you opened, newest first.
- **New ods**: a new, empty spreadsheet (uses the defaults from Settings).
- **New odt**: a new, empty text document.

You can also open a file from a file manager or an email: choose **Open with → ods_editor**.

Files the app opens:

| Kind | Files |
|---|---|
| Spreadsheets | `.ods`, `.xlsx`, `.xls` |
| Text tables | `.csv`, `.tsv` (values separated by commas, semicolons or tabs), see [CSV and TSV files](#csv-and-tsv-files) |
| Tables | `.dbf` (dBase, also the table of a Shapefile): values can be changed, see [dBase tables](#dbase-tables-dbf) |
| Text documents | `.odt`, `.docx`, `.doc`, `.txt`, `.md` (Markdown), `.rst` (reStructuredText) |
| Read only | `.dat` (text data files): shown, never changed; use **Save As** to make a copy you can edit |
| PDF | `.pdf` opens in its own page; forms can be filled in and text and drawings added, see [PDF files](#pdf-files) |

**PDF files** open in their own page, see [PDF files](#pdf-files).

A file always opens **VIEW ONLY**, so nothing changes by an accidental tap. Press
**Start Editing** to make changes, and **Stop Editing** when done: if there are unsaved
changes it asks whether to save.

A **`.rst`** file is shown formatted. **Start Editing** shows its own text, with its marks, and that
is what you change and save; after **Stop Editing** it is shown formatted again.

## Spreadsheets

### Moving around

- **One finger** drags the sheet. **Two fingers** also move it, and **pinch** to zoom in or out.
- **Tap a sheet tab** to switch sheets.

### Typing into cells

1. Press **Start Editing**.
2. Tap a cell. Its name and contents show next to the input box.
3. Tap the input box (or double-tap the cell), type, and press **OK** or the keyboard's
   Enter. Enter also moves down one cell, ready for the next value.

What you type becomes:

| You type | You get |
|---|---|
| `12.5`, `-3` | a number |
| `25%` | a percentage |
| `2026-12-10` | a date |
| `13:30` | a time |
| `TRUE`, `FALSE` | a true / false value |
| `'007` | the text `007` (a leading `'` keeps it as text) |
| anything else | text |

### Formulas

Start with `=`, as in LibreOffice or Excel:

- `=B2*2`, `=SUM(B2:B10)`, `=AVERAGE(B2:B10)`, `=IF(B4<0;"neg";"pos")`
- Another sheet: `=Sheet2!A1`, or with spaces in the name `='My sheet'!B2`.
- `,` or `;` both work between arguments.

The **Formula** button helps:

- **Most used** first (SUM, AVERAGE, IF, ROUND, COUNT, VLOOKUP, ...), then groups: Math,
  Conditional, Statistics, Text, Date and time, Lookup, Information. Tapping a function
  puts `NAME()` in the input box with the cursor inside the brackets.
- **Recalculate now** works out every formula again.

When **Recalculate** is ON in Settings (the normal case), formulas update after every change.

### Selecting cells

- **A block**: press **Select** (it shows `Select ON`), tap the first corner, then the far
  corner. Or drag one finger over the cells. Press **Select** again to turn it off.
- **Without the Select button**: tap a cell, then **long-press** another cell to stretch the
  selection to it.
- **A whole column or row**: tap its letter or number.
- **Everything used**: tap the empty top-left corner of the grid.

Font, Copy, Insert row / column work on the selection.

### Copy and Paste

- **Copy** copies the selected cells.
- **Paste** puts them at the selected cell. Inside the app, formulas move along like in
  LibreOffice (`=A1` pasted one row lower becomes `=A2`) and the formatting comes too.
- Text copied in another app (for example a table from an email) pastes as values; tabs
  separate the columns.

### Rows and columns

**Insert row** (or **Insert column**) opens a menu for the selected rows (columns):

- **Insert above / below** (left / right): as many as are selected.
- **Delete** the selected rows (columns).
- **Row height** (column width): type a size in cm.

Formulas follow the change: `=SUM(A1:A3)` grows when a row is inserted inside it.

### Font and look

**Font** opens a menu for the selected cells. It shows what the first cell has now:

- Font name, Size, Bold, Italic
- Text color, Background color, Cell borders (thin black, thin gray, none)
- **Wrap text**: long text goes on several lines and the row grows to show them.

### Sheets

- **+ Sheet** (next to the tabs, while editing) adds a sheet.
- **Hold a sheet tab** to **Rename** or **Delete** it. Formulas that point at the sheet
  follow the new name; after deleting, they show `#REF!`.

## Text documents

<img src="screenshot-text.png" width="300" align="right" alt="ods_editor with a text document open">

### Reading and moving around

Scroll with one finger; **pinch** with two fingers to make the text bigger or smaller.

### Editing text

1. Press **Start Editing**.
2. **Tap a paragraph**: it turns into an edit box with the keyboard.
3. Type. **Enter** starts a new paragraph. **Backspace** at the start of a paragraph joins
   it to the one above.
4. Tap another paragraph to go on there.

In lists, Enter on an empty item ends the list; Backspace at the start of an item first takes
away its bullet or number.

Table cells are edited the same way: tap the cell.

### Paragraph

**Paragraph** changes the paragraph you are in (or all selected paragraphs). A ✓ marks what
it is now:

- **Normal, Title, Heading 1–3**
- **Bullets, Numbering, No list**; in a list, **one level deeper →** or **one level up ←**
- **Align left, Center, Align right, Justify**
- **Delete paragraph**

### Font

**Font** changes the selected words (select them in the edit box with a long press), or the
whole paragraph when nothing is selected: Font name, Size, Bold, Italic, Underline,
Strikethrough, Text color, Highlight color.

### Insert

**Insert** puts things in at the paragraph you are editing:

- **Record**: speak instead of typing (see below).
- **New paragraph below**, **Line break** (a new line inside the same paragraph).
- **New table…**: choose the number of rows and columns.
- **Picture from the gallery…** or **Take a photo…**: the picture goes into the document.
- **Today's date** or **Date and time**.
- Inside a table also: **row above / below**, **column left / right**, **delete this row /
  column**.

### Record (speech to text)

1. Tap in a paragraph where the words should go.
2. **Insert → Record**. The first time, Android asks to allow the microphone: allow it.
3. Speak when it shows **Listening… speak now**. The words appear in the dialog as they are
   heard, and go into the document at the end of each sentence, with a space and a capital
   letter where needed.
4. Keep speaking: it listens sentence after sentence. Press **Done** when finished.

It stops by itself after half a minute of silence, or when you leave the app. **Undo** takes
the words back. It uses the phone's speech recognizer (Google's on most phones) and the
phone's language; without an internet connection it needs the language downloaded for
offline voice typing.

### Find and Replace

**Find**: type a word and press **Find next**. The page scrolls to it and marks it in yellow
(while editing, the paragraph opens with the word selected). Press **Find** again for the next
one; upper and lower case are treated the same. While editing, **Replace all** replaces every
place it occurs (Undo takes it back).

### Selecting paragraphs, Copy and Paste

- **Select**, then tap the first and the last paragraph: **Font**, **Paragraph** and
  **Copy** then work on all of them.
- **Copy** with words selected in the edit box copies those words; otherwise the paragraph(s).
- **Paste** puts copied text in at the cursor. New lines in it become new paragraphs.

## PDF files

A PDF opens in its own page: scroll with one finger, pinch or double-tap to zoom in.
**Go to page** jumps to a page, **Fit width** zooms back out, **Close** goes back to the
document you had open (it stays open), **Open…** picks another file.

Press **Start Editing** to change it. The words already in the PDF cannot be changed; what you
can do is put things on top of the pages:

- **Fill Form**: if the PDF is a form (fields to fill in), this lists every field in page order.
  Type into the boxes; tick boxes and choices are buttons. **Show** scrolls to the field on the
  page. You can also tap a field on the page (fields are tinted blue) to fill in just that one.
- **Text**: drag a box on the page with one finger (a tap makes a box of the usual size), then
  type in the box at the bottom of the screen. The buttons above it change the font (Sans,
  Serif, Mono), the size, **B**old, **I**talic, the colour, the alignment (Left / Center /
  Right), and what happens to text that does not fit: **Wrap** onto more lines or **Shrink**
  the letters. **White back** puts the text on white, to cover what is under it.
  **Done** closes the box, **Delete** removes it.
- **Pen** and **Marker**: draw with one finger (the marker is see-through, for marking text).
  Hold the button to choose its colour.
- With no tool on, tap a text box or a drawing to choose it: drag it to move it, drag a corner
  dot to make a text box bigger or smaller. Two fingers always zoom and move the page, and never draw.
- **Undo** takes back the last change; hold it to redo.

**Save** writes everything into the PDF. After that the text boxes and drawings are part of
the page and cannot be moved any more, so the first Save asks whether to save over the file or
**Save As a copy**. If the PDF is locked against changes, the saved copy has no lock; if it is
signed, saving makes the signature invalid (the app says so when you start editing). Forms of
the XFA kind cannot be filled in here.

Unsaved PDF changes are kept like those of other documents: if the phone closes the app, they
are offered back the next time it starts.

## Undo and Redo

- **Undo** takes back the last change (typing, paste, formatting, insert, delete, ...).
  It keeps the last 30 steps. A short message says what was undone.
- **Hold Undo** to **Redo** what was just undone.

## Saving

- **Save** writes the changes back to the same file, in the same format.
- **Save As** first asks **which kind of file** (`.ods` / `.xlsx` / `.xls` / `.csv` / `.tsv` for spreadsheets,
  `.odt` / `.docx` / `.doc` / `.txt` / `.md` for text), then **where** and **under which name**.
- A **new** document has no file yet: Save opens Save As.

`.ods` and `.odt` keep everything. Other formats cannot hold everything the app can show:
the first time you save in one of them, a note says what is not kept (for example charts in
`.xlsx`, or pictures in `.doc`), with **Save** or **Cancel**. `.txt`, `.md` and `.rst` files keep their
character set and line endings. In a `.md` file, the parts you did not change are saved
exactly as they were.

### CSV and TSV files

A `.csv` or `.tsv` file opens as one sheet. The app finds by itself whether the values are
separated by commas, semicolons or tabs, which character set the file uses and how its lines end,
and Save writes the file back the same way.

- Numbers, dates (`2026-12-31`), times, percentages and TRUE / FALSE become values you can
  calculate with. Codes with a leading zero (`007`, `0123`) and very long numbers (more than 15
  digits) stay text, so nothing is lost. In a file separated by semicolons, `3,5` is a number.
- **Save writes new text only for the cells you changed**; every other cell keeps its text, quotes
  and spacing exactly as they were.
- A CSV file has no formulas, fonts or colours: formulas are saved as their **values**, and fonts,
  colours and widths are not kept. To keep them, use **Save As** and pick `.ods` or `.xlsx`.
- It holds **one sheet**: **Save As** `.csv` from a workbook saves the sheet on screen.
- To type a code with a leading zero, start it with `'` (for example `'007`).
- Very large files: only the first 100 000 cells are shown; Save keeps the rest of the file as it was.

### dBase tables (.dbf)

A `.dbf` opens as a spreadsheet with the field names in the first row. You can change the
**values**; Save writes only the cells you changed, and everything else in the file stays as it was.

- **Rows and columns are not added, deleted or moved**, and field names are not changed: in a
  Shapefile each record belongs to one shape.
- A field takes only what it was made for. Text in a number field, or a text that is too long, is
  refused with the reason. Numbers are rounded to the decimals of the field.
- In a text field, `007` or `2026-01-02` stays as typed. Formulas are saved as their value.
- Memo fields are not shown or changed. Tables with more than 100 000 cells can only be viewed.
- Keep a copy of important data before editing it, and do not edit a table that is open in a GIS program.

To change more than values, use **Save As** and pick `.ods`.

**Exit** (or the phone's Back button twice) closes the app. With unsaved changes it asks:
**Save**, **Don't save** or **Cancel**.

## Unsaved changes are kept safe

While a document has unsaved changes, the app keeps a copy of them every minute and whenever
it goes to the background. If the phone closes the app (low memory, battery, a crash), the
next start shows **Unsaved changes found**:

- **Recover** brings the document back with the changes, in editing mode. Save it to keep
  them in the file.
- **Discard** throws the changes away (it asks once more).

The copy is removed as soon as the document is saved or closed normally.

## Settings

- **Default font, size, font color, background, cell borders**: used for **New ods**
  spreadsheets. Files you open keep their own look.
- **Recalculate ON / OFF**: ON updates formulas after every change. OFF leaves them until
  **Formula → Recalculate now** (useful for very big sheets); a newly typed formula is still
  worked out.

## When something goes wrong

| Message | What to do |
|---|---|
| **Press Start Editing first** | The file is view only: press **Start Editing**. |
| **Could not save** | Some apps lend a file for reading only. Use **Save As** and pick a place. |
| **This app may no longer open this file** | Android withdrew the permission (often for files opened from another app). Open it again with **Open → File explorer**. |
| **The file is not there any more** | It was moved or deleted. **Remove from Recent** clears it from the list. |
| **Read only** (`.dat` files) | These are never changed. Use **Save As** to make an editable copy. |
| **This table cannot be edited** | The `.dbf` is too large, empty, or of a kind the app does not write. Use **Save As** to make an editable copy. |
| **Record stopped** | Allow the microphone (phone Settings → Apps → ods_editor → Permissions), check the internet connection, or download the phone's language for offline voice typing. |
