# ods_editor

An Android app for editing spreadsheets and text documents on a phone, made for work in the
field: big yellow and navy buttons, a file opens read-only until you press **Start Editing**,
and unsaved changes are kept safe if the phone closes the app.

It works on OpenDocument files (`.ods`, `.odt`, the LibreOffice formats) and edits them in
place: only what you change is rewritten, so everything else in the file stays as it was.
It also opens and saves Excel and Word files (`.xlsx`, `.xls`, `.docx`, `.doc`), plain
text (`.txt`), Markdown (`.md`) and comma- or tab-separated tables (`.csv`, `.tsv`), shows reStructuredText (`.rst`) and dBase tables
(`.dbf`, also the attribute tables of Shapefiles), and shows PDFs, where it can fill in forms, add
text boxes and draw with a finger.

<p>
  <img src="docs/screenshot-sheet.png" width="300" alt="A spreadsheet open in ods_editor: toolbar of 15 buttons, sheet tab, cell input box and grid with formula results">
  &nbsp;
  <img src="docs/screenshot-text.png" width="300" alt="A text document open in ods_editor: heading, paragraph, bullet list and a table">
</p>

**How to use it:** see the [user guide](docs/USER_GUIDE.md).

## What it does

### Spreadsheets

- Type numbers, text, dates (`2026-12-10`), times (`13:30`), percentages (`25%`) and
  TRUE / FALSE into cells.
- Formulas written as in LibreOffice (`=SUM(B2:B4)`, `=Sheet2!A1`, `,` or `;` between
  arguments), about 150 functions. The **Formula** button lists them by group.
  Typing a value recalculates only the formulas that depend on it, so big sheets stay quick.
- Select cells with a tap on each corner or a one-finger drag; whole rows and columns
  from their headers.
- Copy / Paste: inside the app formulas shift like in LibreOffice and formatting comes
  along; text from other apps pastes as values.
- Insert and delete rows and columns (formulas follow), font, size, bold, italic, text and
  background colour, borders, wrap text, column width, row height.
- Add, rename and delete sheets. Merged cells are shown.

### Text documents

- Tap a paragraph to edit it. Headings, title, bold / italic / underline, font, size, colours,
  alignment, bullet and numbered lists.
- Tables: shown as grids, cells editable, rows and columns can be added or removed.
- Pictures: shown, and new ones can be added from the gallery or the camera.
- Find, line breaks, today's date.
- **Record**: speak, and the phone's speech recognizer writes the words in at the cursor
  (Insert → Record). Needs a speech recognizer on the phone, such as Google's.

### Everywhere

- **Undo** (last 30 steps); hold **Undo** for Redo.
- A copy of unsaved changes is kept every minute and when the app goes to the background,
  and offered back the next time the app starts.
- **Save** writes the file back in its own format. **Save As** first asks which kind of file,
  then where.

## File formats

| Format | Open | Save | Notes |
|---|---|---|---|
| `.ods` OpenDocument spreadsheet | yes | yes | Native: nothing in the file is lost. |
| `.odt` OpenDocument text | yes | yes | Native: nothing in the file is lost. |
| `.xlsx` Excel workbook | yes | yes | Values, formulas, fonts, colours, borders, number formats, column widths and merged cells are kept. Charts, comments and conditional formatting are not. |
| `.xls` Excel 97–2003 | yes | yes | As `.xlsx`; formulas with named ranges are saved as their value. |
| `.csv` / `.tsv` tables | yes | yes | One sheet. Finds the separator (comma, semicolon or tab), character set and line endings, and keeps them at Save. Numbers and dates become values; codes like `007` stay text. Formulas are saved as their values. Cells you did not change keep their text exactly as it was. |
| `.docx` Word document | yes | yes | Text, headings, fonts, colours, lists, tables and pictures are kept. Headers, footers, footnotes, comments and tracked changes are not. |
| `.doc` Word 97–2003 | yes | yes | Text, headings, fonts, colours, tables and lists. Pictures become "[picture]". |
| `.txt` plain text | yes | yes | Keeps the file's character set and line endings. |
| `.md` Markdown | yes | yes | Headings, bold, italic, strike, code, links, lists, tables. Parts you did not change keep their Markdown text exactly as it was. |
| `.rst` reStructuredText | yes | yes | Shown formatted (titles, lists, code, notes, tables, links); Start Editing shows its own text, which is saved exactly. |
| `.dbf` dBase table | yes | yes | As a spreadsheet (field names in the first row). Also the `.dbf` of a Shapefile. Values can be changed; records and fields are not added, removed or moved. Only the changed cells are written. |
| `.pdf` | yes | yes | Opens in a PDF page: scroll, pinch or double-tap to zoom, Go to page. Start Editing fills in form fields, adds text boxes (font, size, bold, italic, colour, alignment) and draws with a pen or marker; Save writes them into the PDF. The pages themselves are not changed. |
| `.dat` text data files | yes | no | Read only; Save As keeps a copy in another format. |

When you save in a format that loses something, the app says what, once, before saving.
Use `.ods` / `.odt` to keep everything.

## Install

Download the APK from the [latest release](https://github.com/mirceapreoteasa-bc/ods_editor/releases/latest)
and open it on the phone (steps in the [user guide](docs/USER_GUIDE.md#install)), or build
it from the source (below). Android 8 (API 26) or newer, one APK for all phones.

## Build and test

You need JDK 17 and the Android SDK (`local.properties` with `sdk.dir=...`).

```bash
./gradlew :ods-core:test        # unit tests of the file and formula code
./gradlew :app:assembleDebug    # APK: app/build/outputs/apk/debug/app-debug.apk
```

For a signed release APK (`./gradlew :app:assembleRelease`), copy
`keystore.properties.example` to `keystore.properties` and fill in your own key and passwords.
That file is never committed; without it the release APK is left unsigned.

Saved files are checked by opening them in LibreOffice, for example
`soffice --headless --convert-to csv saved.ods`.

## How it is built

- **`ods-core`**: a plain Kotlin library with no dependencies (Java 17), tested with JUnit 5.
  It reads and writes the document files: only `content.xml` and `styles.xml` are parsed,
  every other part of the file is written back byte for byte. It also holds the formula
  engine (`formula/`) and the readers and writers for the Excel, Word and text formats
  (`convert/`). A foreign file is turned into an OpenDocument file, edited as usual, and
  written back in its own format when saved.
- **`app`**: the Android user interface (Kotlin, XML layouts). `SheetView` draws the grid,
  `TextPane` shows a text document one paragraph at a time.
- `docs/`: notes, the original hand-drawn design sketches, test files.
- `AGENTS.md`: detailed notes on the code, for whoever works on it next.

## Status

Young and changing quickly (version 0.1). Used and tested on a few rugged Android phones
(Android 12–15) and the Android emulator. Not done yet: merging cells, cell comments,
charts, and many of the less common number formats.

## License

MIT: free to use, change and share, also in other projects, as long as the copyright notice
stays with it. See [LICENSE](LICENSE).
