# Work in progress 2026-12-12: more file types, voice Record (paused)

Asked: read/write xls, xlsx, doc, docx, txt; read-only BAF_cap .dat; "Record" voice-to-text for .odt;
review earlier work; build and test on the 3 phones (Armor 30 Pro, Active 8 Pro, BV5200 Pro).

## Done (nothing committed)
- `ods-core/.../convert/`: Model (plain sheet/text model), OdfBuild (model -> .ods/.odt), Extract
  (open document -> model), PlainText (txt/.dat, keeps charset + line endings), Ooxml, Xlsx, Docx,
  Cfb (OLE compound file), Xls + XlsFormula (BIFF8, formulas as tokens), Doc (Word 97 read + plain
  writer), Formats (detect / open / save / loss notes; DocFormat enum incl. DAT read-only).
- StyleBook.numberFormat(), OdsDocument/OdtDocument.markSaved().
- Tests: ConvertTest (12, all pass), FormulaNamespaceTest (new).
- Checked with LibreOffice 24.2: every file written (ods/xls/xlsx, odt/doc/docx/txt) opens; text and
  values match the originals for the real samples (mircea_projects.ods, merge2.ods, ulefone30.odt,
  ods_editor.odt, pictures.odt, 053.dat). Formulas survive xlsx both ways; xls except IFERROR
  (not in the Excel 97 format: saved as value).
- FIXED an existing bug: spreadsheets made with "New ods" saved formulas LibreOffice showed as
  Err:510 (the "of" namespace was never declared). Now declared in the template, the builder,
  and added on save when missing.

## Next
1. DONE: Xls reader. LibreOffice-written .xls stores text formula results as 0 (no STRING record),
   so `Formats.open` now runs `OdsDocument.recalculateOnOpen()` for .xls (no undo step, not
   marked changed). Newer functions (IFERROR) stored as NAME "_xlfn.X" + user-function call are
   decoded. Test: `ConvertTest.xlsFromLibreOfficeShowsTextResults`.
2. DONE: OdfBuild writes date (yyyy-mm-dd), date-time (yyyy-mm-dd hh:mm:ss) and time (hh:mm:ss)
   data styles; LibreOffice shows 2026-12-12. Test: `ConvertTest.builtOdsHasDateStyles`.
   Small difference: a time of 24 h or more shows 30:00:00 in LibreOffice, 06:00:00 in the app.
3. DONE (app, MainActivity / Recovery / manifest): Session.format + encoding; Open uses
   Formats.open and DocFormat.openMimes; "Open with" for xlsx/xls/docx/doc/txt; Save writes the
   file's own format (what-is-lost note once per document and format, shown BEFORE the file
   picker in Save As); Save As asks the format first; .dat: Start Editing explains read only and
   offers Save As; Recovery keeps format + encoding. Tried on emulator gcap_test: xls open
   (text results), edit + Save .xls, Save As .xlsx, .dat -> .txt (CRLF kept), recovery of a .txt,
   docx edit + save; all checked with LibreOffice.
4. DONE (not yet tried with a real voice): Insert -> "Record (speak, the words are written in)…"
   in text mode. `Dictation.kt`: SpeechRecognizer in a dialog, keeps listening sentence after
   sentence until Done, words go in at the edit box's cursor (space + capital letter where
   needed), stops after 30 s of silence or when the app goes to the background. Asks for the
   microphone the first time (RECORD_AUDIO, <queries> for RecognitionService). Emulator: permission
   question, dialog, silence stop, Done leaves the edit box open. Speak into it on the phones.
   Also fixed (old bug): the recovery copy was deleted by the 1-minute autosave while the
   "Unsaved changes found" question was still open, so Recover then failed.
5. Built 2026-12-12 18:23, installed on the Armor 30 Pro and BV5200 Pro (Active 8 Pro not connected).
   Still to do there: Record with a voice, open / save the new formats on the phone.
Test files: scratchpad samples are temporary; regenerate with soffice from the samples above.
