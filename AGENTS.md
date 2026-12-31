# ods_editor — agent notes

Android editor for OpenDocument spreadsheets (`.ods`) and text documents (`.odt`).
Design: hand sketches in `docs/sketches/` (main toolbar, Settings page), changed since:
Color/Bold/Size/Italic live in the Font button menu; their places hold Insert row and
Insert column; the Size place holds **Undo**. The sketch's Italic place holds
**Select** (phones have no mouse); Italic is in the Font menu.

Two modules:

- `ods-core` — plain Kotlin/JVM library, Java 17 bytecode, no dependencies. JUnit 5 tests.
  - `OdsDocument` opens the zip, parses only `content.xml` / `styles.xml`, writes every
    other part back byte for byte. Edits change only the touched cells: repeated rows/cells
    (`number-rows-repeated` etc.) are split around the edited cell (`OdsSheet.ensureCell`).
  - `StyleBook` reads cell looks and makes new automatic styles (`ceW1`, ...) for format
    changes, reusing an identical one when it exists.
  - Undo: before each change `checkpoint()` keeps a deflated copy of content.xml (30 steps,
    40 MB); `batch {}` makes one step of many changes (Paste). Inner calls use `recalcAll()`
    so a recalculation is not a step of its own. Redo: Undo keeps the state it left on a redo
    stack; any new change clears it (`touch()`), not Undo/Redo themselves (`restoring`).
  - Recalc: typing a plain value recalculates only the formulas that read that cell, directly or
    through other formulas (`deps()`: which formula reads which cells; dropped by `touch()`
    unless inside `valuesOnly {}`). NOW/RAND/INDIRECT/OFFSET/named ranges: always.
  - Sheets: column width / row height (automatic styles `coW#`, `roW#`), Wrap text
    (`StyleChange.Wrap`), rename / delete sheet (formulas follow / become #REF!),
    `OdsSheet.merges` for merged cells (shown only, no merging yet).
  - `formula/` — `Syntax` (user form `=SUM(A1:B2)` <-> file form `of:=SUM([.A1:.B2])`),
    `Parser`, `Evaluator` (~150 functions, list in `FunctionList`). Unknown functions and
    named ranges keep the value saved in the file.
  - `OdtDocument` — text documents, same idea: only edited paragraphs are rewritten. A paragraph
    is a list of `TextRun`s (text + `TextLook` + the span style names it came from); pictures,
    fields, notes, bookmarks are one `\uFFFC` run each and are moved back untouched. New looks
    become automatic text styles `TW1`..., alignment `PW1`...; Heading/Title styles are added to
    styles.xml only when missing. Table rows/columns work on a `Grid` of the table (repeats split
    only when changing; merged cells grow / shrink). Lists: `setList` (bullets / numbering /
    none, styles `LW_Bullet` / `LW_Number`), `changeListLevel`. Pictures: `picture(objectId)`,
    `insertPicture` (file in Pictures/, listed in META-INF/manifest.xml, anchored as-char). `Runs` = split / restyle / replace helpers. `OdfPackage` = zip
    read/write shared by both document kinds.
- `app` — Android UI, XML layout + Kotlin views, package `org.odseditor.app`,
  minSdk 26 / targetSdk 35, one APK for all phones. `SheetView` draws the grid; `TextPane`
  shows a text document as one view per paragraph and swaps in an edit box for the tapped one.
  Table paragraphs go into the cell boxes of a `TableGridView` (shape from `OdtDocument.tableShape`).
  In text mode Insert row / Insert column / Formula become **Paragraph** / **Insert** / **Find**.
  Hold **Undo** = Redo. `Recovery` keeps a copy of a changed document in the app's storage
  (every minute and when the app goes to the background) and offers it at the next start.
  `TextPane.render()` keeps the views of unchanged paragraphs (`Holder.sig`), updates the page in
  place when it can (`update()`), else builds it in steps between frames (`Build`). Horizontal rows
  need `isBaselineAligned = false`: otherwise every frame lays out all paragraph text twice.

## Fork: pdf_editor (2026-12-26)
- Desktop PDF editor for Ubuntu (Kotlin + Swing) in `~/projects/PDF_EDITOR`, GitHub
  `mirceapreoteasa-bc/pdf_editor` (public, releases v0.1.0 and v0.1.1 with a `.deb`). Text in a dragged
  rectangle, drawing, pictures, pages, joining PDFs, printing; documents to and from PDF through
  LibreOffice, poppler-utils and this project's format code.
- Its `ods-core` is a copy of this one from commit 5c9b8ec (package `org.odseditor.core` kept). Only
  change there: test paths (`MoreFormatsTest` reads that project's Markdown files, and
  `docs/test-files/` was copied). A fix to the format code (`convert/`, `OdsDocument`, `OdtDocument`, ...)
  should go into both projects; nothing syncs them.
- Same house rules and button colours. Its own notes: `~/projects/PDF_EDITOR/AGENTS.md`.

## Done (2026-12-26): editing PDFs (plan: `docs/PLAN-PDF-EDITING.md`)
- New modules: `pdf-core` (plain Kotlin, no dependencies: `Overlay` / `TextBox` / `Shape`, `TextLayout` wrap /
  shrink, `PageSpace` = shown page <-> PDF space for rotation and crop box, `FormField`, `History`, `SnapshotText`
  for recovery) and the source folder `pdf-box/` (PDFBox code: `PdfDoc`, `PdfForms` read / fill, `Flatten` writes
  text boxes and drawings into the page content, `TtfFonts`). `pdf-box/` is compiled into the app with
  PdfBox-Android 2.0.27.0 (`com.tom_roush`, bouncycastle left out); `pdf-box-test/` copies it with the package
  names changed to `org.apache.pdfbox` and tests it against `/usr/share/java/pdfbox2.jar` (only included when that
  file exists). Much of it adapted from pdf_editor's `pdf-core` (desktop); nothing syncs them.
- Fonts: Liberation Sans / Serif / Mono, 12 TTFs in `app/src/main/assets/fonts` (OFL, licence file beside them),
  embedded as subsets at Save, drawn on screen from the same files (`textScaleX` matches fontbox widths).
- App: `PdfActivity` Start Editing loads a cache copy into PDFBox (32 MB in memory, rest in a temp folder): Fill
  Form, Text, Pen, Marker (hold = colour), Undo (hold = Redo), Save (asks once: over / copy), Save As, Stop Editing.
  `PdfRecovery` keeps the changes + a copy of the PDF (`files/pdf-recovery`), offered by `MainActivity` at start.
  Locked PDFs: the lock is removed in the saved copy (owner password only; a password to open = refused).
  Missing form fonts in a field's DA (e.g. `/HeBo`) get Helvetica added (`PdfForms.addMissingFont`).
- APK: debug 9.1 MB, release 7.6 MB (was 2.9 MB).
- Checked: `pdf-core` 7 tests, `pdf-box-test` 6 tests (rotations 0/90/180/270 and crop box with `pdftotext -bbox`,
  fonts with `pdffonts`, forms); `REAL_PDFS=list REAL_OUT=dir` fills and saves real PDFs (128 from this PC: all
  saved or refused cleanly). `FORM_OUT=file.pdf` writes a small test form with a turned page 2, and (test
  `writeTestFiles`) `file-big.pdf` (400 pages) and `file-locked.pdf` (owner password, no changes allowed).
- Tried on the Armor 30 Pro 2026-12-26 (release-signed, over 0.3.0, settings kept): all of the above incl. Save
  into the file in Downloads and recovery after a force-stop. Second round: Save As (new file, original kept),
  move / resize a text box, 400-page PDF (ready to edit and saved in under 5 s each, 24 MB Java heap), locked
  PDF (warning shown, saved copy unlocked). The user tried pinch zoom and two-finger moving while editing: they work.

## Done (2026-12-26): .csv / .tsv
- `convert/Csv.kt`: `Csv.Table(bytes)` keeps the opened file split into records (each field as written,
  quotes included, and each line ending), so joining them gives the bytes back; `write` puts new text only
  into the cells whose value changed (`same`), keeps separator / character set / BOM / line endings
  (`PlainText.raw`, new: writes text with its line endings untouched). Separator found from the first 50
  lines (comma / semicolon / tab, a tie goes to tab then semicolon). Values: `OdsSheet.parseInput`, but
  leading-zero codes and >15 digits stay text; semicolon files with `3,5` and no `3.5` read decimal commas
  (`Style.decimalComma`, also used when writing changed numbers). At most 100 000 cells read (same as the
  .dbf edit limit, 400 000 ran out of the 256 MB test heap); the lines after them are written back as they were.
- `Opened.csv` / `Session.csv` (also in the recovery folder, as the dbf table is); Save writes the sheet on
  screen (`Formats.save(sheetIndex=)`), no "+ Sheet" for csv/tsv. Formulas saved as values (`lossNote`).
- Checked: all 1 438 .csv/.tsv files on the Ryzen 9 save byte for byte the same unchanged
  (`CSV_SAMPLES=dir`, test `CsvTest.realFiles`); edited files read the same in LibreOffice 24.2
  (`CSV_LO=dir`, test `libreOfficeReadsWhatIsWritten`) except codes like 001, which LibreOffice makes numbers.
- Tried on the Armor 30 Pro 2026-12-26 (release-signed build over 0.3.0, versionCode 4, settings kept): a semicolon file opened
  right (001 text, 32,5 a number, quoted "cedar; red"), one cell edited, Save changed only that field. Not installed elsewhere.
- pdf_editor's copy of ods-core has neither `Csv.kt` nor `PlainText.raw`.

## Done (2026-12-23): saving .dbf and .rst
- `.dbf`: `Dbf.Table` keeps the opened bytes (`Opened.dbf`, `Session.dbf`, also in the recovery folder);
  `write` puts only the changed cells into a copy. Never adds, removes or moves records (record N = shape N)
  or fields; `problem` refuses what a field cannot hold, at typing (`MainActivity.setTyped`) and at Save.
  At most 100 000 cells: every Undo step keeps the whole sheet (200 000 ran out of 256 MB).
- `.rst`: the formatted view drops comments and link names, so editing swaps in the source text
  (`Formats.rstSource`, `Session.source`); shown formatted again after saving and Stop Editing.
- Stay as they are: `.dat` read only (the user asked for that: BAF_cap data), `.pdf` viewer only.
- Checked: 1 210 real tables and 62 .rst files save byte for byte the same unchanged; 1 128 edited tables
  compared with GDAL, only the edited cells differ. Tests `realTables` / `realRstFiles` in `SaveInPlaceTest`
  (`DBF_LIST`, `DBF_OUT`, `TEXT_LIST`). Tried on the Armor 30 Pro and BV5200 Pro, with recovery.

## Done (2026-12-19/20): Markdown, RST, DBF, PDF viewer (commit 1fc5814 + 2026-12-20 fixes)

- `convert/Markdown.kt`: read + write. Code blocks = mono font + grey highlight (`CODE_BG`), inline
  code = mono only, rules = centered `RULE`, task boxes ☐ / ☑, block quotes italic. Saving keeps the
  original text of unchanged parts: `Formats.save(original = ...)` re-reads the opened text and
  writes back the source of each piece whose rendering is unchanged (and the blank lines between
  unchanged neighbours). `Opened.original` / `Session.original` carry it. All 150 .md files under
  ~/projects round-trip byte for byte (`MD_SAMPLES=dir`, test `realMarkdownFilesRoundTrip`).
- `convert/Rst.kt`: for showing (editing: see 2026-12-23). `convert/Dbf.kt`: dBase III–7, FoxPro, one sheet,
  max 400 000 cells, `Opened.note` tells what was left out. Checked against `ogrinfo` on QGIS .dbf
  files. `FORMAT_SAMPLES=dir` test `sampleFiles` prints what real files give.
- App: `PdfActivity.kt` (PdfRenderer, pinch / double-tap zoom, sharp redraw when zoomed, Go to page);
  `openUri` sends files starting with `%PDF-` there (the open document stays). Manifest: new MIME
  types for Open with. Tried on the Armor 30 Pro 2026-12-20: all four open; PDF double-tap zoom,
  sharp redraw and Go to page work. Pinch zoom in the PDF viewer not yet tried by hand.
- 2026-12-20: DBF column widths and Markdown / RST table widths come from the text in them;
  `TableGridView` shrinks wide columns so a table fits the page (scrolls sideways only when even
  the narrowest columns do not fit). Markdown save on the phone not yet tried (core tests cover it).
- Kept for later (easy): OBJ / STL / PLY in one simple 3D view. Dropped as not easy: DWG, DXF,
  DGN, RVT, IFC, STEP, IGES, Navisworks, Shapefile geometry, GeoPackage, LAS/LAZ, GeoTIFF,
  LandXML, DWF, DITA/DocBook, glTF, SVG, ODG, Blend, USD, Alembic.

## Done (2026-12-12): more file types + voice Record

Details: `docs/WIP-2026-12-12-formats.md`. Committed (8f03593), in the 2026-12-12 18:23 APK.

- `ods-core/.../convert/`: xlsx, xls (BIFF8 in an OLE compound file, `Cfb`), docx, doc (Word 97),
  txt read + write; BAF_cap `.dat` read only (text, CRLF kept). A foreign file is read into a plain
  model (`Model.kt`), built into an .ods / .odt package (`OdfBuild`) and edited as usual; saving
  goes back through `Extract` -> writer. `Formats.detect/open/save` and `DocFormat` tie it together.
- Checked with LibreOffice 24.2 (all written files open, text/values match). Formula test files:
  `docs/test-files/formulas.*`. Tests: `ConvertTest`, `FormulaNamespaceTest`.
  `CONVERT_SAMPLES=dir CONVERT_OUT=dir ./gradlew :ods-core:test --tests '*ConvertTest.realFiles'`
  writes every sample in every format for LibreOffice checks.
- Fixed: formulas in spreadsheets made with New ods showed Err:510 in LibreOffice (the `of`
  namespace was not declared).
- App: Open / Save / Save As handle every format (Save As asks the format first; .dat read only).
- Record for .odt (Insert menu, `Dictation.kt`, SpeechRecognizer): done, not yet tried with a voice.
- Next: try on the phones (Record with a voice, open/save the new formats).

## Build & test

```
./gradlew :ods-core:test            # unit tests
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease      # signed app-release.apk (needs keystore.properties, below)
ODS_SAMPLE=/path/x.ods ODS_SAMPLE_OUT=/path/y.ods ./gradlew :ods-core:test   # real LibreOffice file test
ODT_SAMPLE=/path/x.odt ODT_SAMPLE_OUT=/path/y.odt ./gradlew :ods-core:test   # same for text documents
ODT_MERGED=/path/m.odt ...   # also edits a table with merged cells, writes m.odt.table.odt
```

Check saved files with LibreOffice: `soffice --headless --convert-to csv y.ods`.

UI checks without a phone: emulator `gcap_test` (1080 px wide, 420 dpi = same dp width as
the Armor 30 Pro), `emulator -avd gcap_test -no-window`, drive with `adb -s emulator-5554
shell input tap` + `uiautomator dump`. adb `input` has no two-finger gestures: pinch and
two-finger scroll must be tried on a real phone.

Release signing: `keystore.properties` at the project root (not in git, filled in by the user;
layout in `keystore.properties.example`) names the key `~/keys/ods_editor-release.jks`, alias
`ods_editor`, certificate `CN=ods_editor`. Never read, print or ask for the passwords. Without the
file, release builds come out unsigned. Phones with the debug build must uninstall it once
before a release-signed APK installs (different key).

## House rules (same as BAF_cap)

- Buttons: yellow with red border (file buttons) or navy with violet border and yellow text.
  Toolbar since 2026-12-20 (looks and pictures from ShpPointCap, `Ui.Kind` OPEN / SAVE / EXIT /
  UNDO / SELECT): Open = yellow folder on light blue, Save = floppy on lime, Exit = light red,
  Undo = red arrow on pink, Select = rectangle-select on lavender (darker + red border when on),
  Copy / Paste = pictures on navy. `Ui.withIcon`: word on the left in small letters, drawn narrower (`textScaleX` 0.8), picture on
  the right at 85% of the button height.
  Start Editing = "edit" + tall table grid with a red pencil (`ic_edit_grid`).
  App icon = the same picture on navy, adaptive (`ic_launcher` = `ic_launcher_background` +
  `ic_launcher_foreground`; copy changes to `ic_edit_grid` into the foreground by hand).
  Stop Editing = ForestNavigator's stop sign with white STOP letters drawn in (no word beside it) on white, dark-red border (`Ui.iconOnly`).
- Every command in a menu or page must look like a command button (colors above), never plain
  text: a new user must see it can be tapped.
- Plain wording in explanations. Commit and push only when asked.
- Phones over adb: Armor 30 Pro (Android 15, two displays: screenshots need the display id),
  BV5200 Pro (Android 12, PIN-locked: never enter the PIN), Active 8 Pro. Serials, display id
  and installer folders are in `AGENTS.local.md` (not in git). Ask before installing on a phone.
- Installers: newest in `release/`, older in `release/archive/`; copies to the two installer
  folders named in `AGENTS.local.md` as `ods_editor-debug-<yyyyMMdd-HHmm>.apk`.

## Build & Installer Freshness Rules
- After changing source, compare with the newest APK in `release/`; if older, say so and
  offer to rebuild. Move the old APK to `release/archive/` when rebuilding.

## This PC (2026-12-20)
- The Android SDK was reinstalled in `~/Android/Sdk` (cmdline-tools, platform 35, build-tools
  34.0.0, platform-tools, emulator, system image android-35 google_apis x86_64) and the AVD
  `gcap_test` made again (pixel_5, 420 dpi). KVM is not loaded (`kvm_intel` / `kvm_amd` missing),
  so the emulator is very slow: test on the phones.
- `./gradlew` lost its executable bit in the working tree once (also the two sketches); put back 2026-12-26. If it happens again: `chmod 755 gradlew` (`git status` shows a mode change), or run `bash gradlew`.
- New debug signing key (`~/.android/debug.keystore`, made 2026-12-20): phones with an older
  debug build must uninstall it once. Done on the Armor 30 Pro (settings restored with run-as)
  and on the BV5200 Pro and Active 8 Pro (they had no settings to keep).
- udev rule `/etc/udev/rules.d/51-android-mediatek.rules` (vendor `0e8d`) lets adb reach the
  BV5200 Pro; without it adb says "no permissions".
- The release key `~/keys/ods_editor-release.jks` is back on this PC (2026-12-23; its certificate matches
  the 0.1.0 release). The two installer folders (`~/Desktop/App_installers`,
  `~/SOFTWARE/VRI_SOFTWARE/App_installers`) are still missing.
- The git remote is HTTPS. 2026-12-26 on the Ryzen 9: there is no SSH key (`~/.ssh` has none), so the
  SSH push (`git push git@github.com:mirceapreoteasa-bc/ods_editor.git main`) is refused there; plain
  `git push origin main` works (HTTPS with the `gh` login). Use the SSH push only on a PC that has a key.

## Brought from the Ryzen 7 (2026-12-31)
- From the memory stick (`BACKUP_RYZEN7_20261227`, one .tar.gz per project; `projects_ryzen9` beside
  it is the 27 Dec backup of this PC). Only newer work was taken, nothing here overwritten.
- This project: same code (bfbf070) on both PCs; only `release/RELEASE_NOTES_0.2.0.md` and `0.3.0.md`
  came over (`release/` is not in git).
- Other projects in `~/projects`: ForestNavigator +18 commits (branch `test-cli-workflows`, no GitHub
  remote) and its 24 Dec APKs (13 Dec ones in `release/archive/`); mdb_editor to 0.55.0; 3d_viewer +3
  commits (folder renamed from `3d_viewerRyzen7` to `3d_viewer`); new: 3d_navigator, bafcap_backups,
  CONTROLfilesDATEM_FraserPRJ, DATEM_SUN, DATEMvin, og3d_projects, gitHubProjects.odt, to_do_3d.odt;
  extra files in INSTALLERS, TestingDataforapps, vri_qgis_plugin, nomad-synce-installer, GCapAndroid.

## Latest Build
- `release/ods_editor-0.4.0.apk`: 2026-12-26, versionCode 5, release-signed (same key as 0.3.0, 7.6 MB). Edits PDFs
  (forms, text boxes, pen, marker) and .csv / .tsv. Notes in `release/RELEASE_NOTES_0.4.0.md`. Published as GitHub release v0.4.0 on 2026-12-26. Installed on the Armor 30 Pro and BV5200 Pro.
- `release/ods_editor-0.3.0.apk`: 2026-12-23, versionCode 4, release-signed. Saves .dbf and .rst; navy strip behind the
  status bar on Android 15 (`Ui.keepClearOfBars`); PDF viewer button words shrink to fit (`Ui.shrinkToFit`).
  Published 2026-12-23. On the Armor 30 Pro, BV5200 Pro, Active 8 Pro
  and Blackview Tab 8E (Android 10). (0.2.1 was never published.)
- `release/ods_editor-0.2.0.apk`: 2026-12-23, versionCode 2, release-signed with the 0.1.0 key, same code as the
  14:05 debug build. For the GitHub release v0.2.0 (notes in `release/RELEASE_NOTES_0.2.0.md`). Published there 2026-12-23.
- `release/ods_editor-debug.apk`: 2026-12-20 14:05 (new debug key): new app icon, STOP letters, "edit" + grid
  picture, stop sign, new Paste picture, word left / picture right (one line, shrinks to fit).
  Installed on all three phones.
- 2026-12-20 13:16 build (in `release/archive/`): toolbar pictures and ShpPointCap colours
  (commit 3c9704a). Installed on all three phones. No installer-folder
  copies (the folders are missing).
- 2026-12-20 12:50 build (in `release/archive/`): Markdown, RST, DBF, PDF viewer, table widths.
- 2026-12-13 14:02 build (4.1 MB), copies
  `ods_editor-debug-20261213-1402.apk` (18:23 build in `release/archive/`). Adds: dialog buttons
  look like buttons (`Ui.Builder`: Cancel / Discard red, OK / Save lime, others navy), commit
  6cbc45d. Installed on the Armor 30 Pro, BV5200 Pro (PIN-locked, not looked at) and Active 8 Pro,
  starts on all.
- 2026-12-12 18:23 build added: open / save / Save As in xlsx, xls, docx, doc, txt (Save As asks
  the format; BAF_cap .dat read only), Record (voice to text) for .odt, recovery copy no longer
  lost while its question is open. Record not yet tried with a voice.
- Notes on what works: `docs/NOTES-2026-12-10.md`.
