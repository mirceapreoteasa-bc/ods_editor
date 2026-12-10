# ods_editor — agent notes

Android editor for OpenDocument spreadsheets (`.ods`); text documents (`.odt`) come next.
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
    so a recalculation is not a step of its own.
  - `formula/` — `Syntax` (user form `=SUM(A1:B2)` <-> file form `of:=SUM([.A1:.B2])`),
    `Parser`, `Evaluator` (~150 functions, list in `FunctionList`). Unknown functions and
    named ranges keep the value saved in the file.
- `app` — Android UI, XML layout + Kotlin views, package `org.odseditor.app`,
  minSdk 26 / targetSdk 35, one APK for all phones. `SheetView` draws the grid.

## Build & test

```
./gradlew :ods-core:test            # unit tests
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
ODS_SAMPLE=/path/x.ods ODS_SAMPLE_OUT=/path/y.ods ./gradlew :ods-core:test   # real LibreOffice file test
```

Check saved files with LibreOffice: `soffice --headless --convert-to csv y.ods`.

UI checks without a phone: emulator `gcap_test` (1080 px wide, 420 dpi = same dp width as
the Armor 30 Pro), `emulator -avd gcap_test -no-window`, drive with `adb -s emulator-5554
shell input tap` + `uiautomator dump`. adb `input` has no two-finger gestures: pinch and
two-finger scroll must be tried on a real phone.

## House rules (same as BAF_cap)

- Buttons: yellow with red border (file buttons) or navy with violet border and yellow text.
- Plain wording in explanations. Commit and push only when asked.
- Phones over adb: Armor 30 Pro (Android 15, two displays:
  `screencap -p -d <display id, see AGENTS.local.md>`), BV5200 Pro (Android 12,
  PIN-locked: never enter the PIN). Ask before installing on a phone.
- Installers: newest in `release/`, older in `release/archive/`; copies to
  the installer folders in `AGENTS.local.md` as
  `ods_editor-debug-<yyyyMMdd-HHmm>.apk`.

## Build & Installer Freshness Rules
- After changing source, compare with the newest APK in `release/`; if older, say so and
  offer to rebuild. Move the old APK to `release/archive/` when rebuilding.

## Latest Build
- `release/ods_editor-debug.apk`: 2026-12-10 14:46 (3.4 MB), copies
  `ods_editor-debug-20261210-1446.apk`. Installed on the Armor 30 Pro (keeps clear of the status bar,
  landscape: buttons in a side panel, 5 rows of 3). Not on the BV5200 Pro. Pinch zoom and two-finger scroll confirmed working by the user.
- Notes on what works: `docs/NOTES-2026-12-10.md`.
