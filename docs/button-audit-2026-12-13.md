# Button audit: commands that look like plain text (2026-12-13)

This report only reads the code. Nothing was changed.

Apps checked (only their Android `app/` module):
ods_editor, Forest Navigator, BAF_cap (GCapAndroid), ShpPointCap.
Left out: the Forest Navigator Settings page, Layer settings page and main toolbar
(`MapActivity.kt` 2040–2364, 2576–3062, 5481–5637), because another session is redoing them.

## Style names used below

| Code | Look | For |
|---|---|---|
| **RED** | yellow text on red / dark red, blue border | Cancel, Exit, Discard, Delete, Not now, Don't save |
| **GREEN** | black / dark blue text on lime green, dark blue or yellow border | OK, Save, Save & Exit, Yes, On, Done, the main "go ahead" |
| **NAVY** | navy, violet border, yellow text | other commands, and each choice in a list |
| **FILE** | yellow, red border | file commands (Open, Save As, Restore a version) |

## What is wrong, in short

1. **Dialog buttons at the bottom of a dialog (all four apps).** Every
   `AlertDialog.Builder.setPositiveButton / setNegativeButton / setNeutralButton` is drawn by
   Android as coloured words with no box (AppCompat and Material 3 both). No app styles them
   after `show()`. This is by far the biggest group: about 130 places.
2. **Lists of choices in dialogs** (`setItems`, `setSingleChoiceItems`, `setMultiChoiceItems`):
   plain text lines (or text with radio circles). ods_editor already has the fix: `Ui.choose`
   puts one NAVY button per choice. The other three apps use plain lists.
3. **Grey default buttons**: `Button(this)` without any styling. It is a box, so it can be seen,
   but it is Android grey, not a house colour (Forest Navigator `optionDialog`, ShpPointCap
   Layer settings and Heal dialog).
4. **A few tappable text lines and rows** in BAF_cap (the "+" add-tree row, tab-like
   "Add point").

The easiest fix in each app: one small helper that, right after a dialog is shown, takes its
three buttons and gives each a style by its label (Cancel/Discard/... → RED, OK/Save/... →
GREEN, others → NAVY), plus a `choose()` like ods_editor's for lists. Then each dialog needs
one line changed, not a rewrite.

Open question for you: buttons like **Keep editing / Keep it / Back** close the dialog and do
nothing, like Cancel. In the list below they are NAVY, so they do not look the same as the RED
**Discard** next to them. Say if you want them RED instead.

---

## 1. ods_editor (`/home/mircea/projects/ODS_WRITTER_ANDR/app/src/main/java/org/odseditor/app/`)

The main toolbar, sheet tabs, Settings page, and the menus built with `Ui.choose` are already
buttons. Only the dialog buttons are text.

**Fixed 2026-12-13 (not committed):** every dialog is now built with `Ui.Builder`, which styles
its bottom buttons by label (`Ui.kindFor`: STOP = RED, GO = GREEN, Save As = FILE, others NAVY).
Delete sheet keeps its Cancel NAVY. Checked on the emulator (Open menu, Exit dialog). The tables
below show what it was before (line numbers are from before the fix).

### Shared dialogs (`Ui.kt`) — fixing these fixes 40 places at once

| file:line | Command | What it does | Style |
|---|---|---|---|
| Ui.kt:85 | Cancel | closes every `Ui.choose` menu (Font, Insert, Formula, Open, Recent, Paragraph, Settings choices, ...; 19 callers) | RED |
| Ui.kt:106 | Cancel | closes the colour picker (font colour, background, Settings colours) | RED |
| Ui.kt:126 | OK | closes every `Ui.message` notice | GREEN |

### Main page dialogs (`MainActivity.kt`)

| file:line | Dialog | Command | What it does | Style |
|---|---|---|---|---|
| MainActivity.kt:161 | Unsaved changes found | Recover | opens the recovery copy | GREEN |
| MainActivity.kt:179 | Unsaved changes found | Discard | asks to throw the copy away | RED |
| MainActivity.kt:182 | Discard the changes? | Discard | throws the copy away | RED |
| MainActivity.kt:183 | Discard the changes? | Back | back to the first question | NAVY |
| MainActivity.kt:430 | Read only | Save As | saves under another name/format | FILE |
| MainActivity.kt:431 | Read only | Cancel | closes | RED |
| MainActivity.kt:454 | Stop editing | Save | saves and stops editing | GREEN |
| MainActivity.kt:455 | Stop editing | Not now | stops without saving | RED |
| MainActivity.kt:456 | Stop editing | Cancel | keeps editing | RED |
| MainActivity.kt:554 / 558 | Column width / Row height | OK / Cancel | sets the size / closes | GREEN / RED |
| MainActivity.kt:576 / 584 | Rename sheet | OK / Cancel | renames / closes | GREEN / RED |
| MainActivity.kt:591 / 597 | Delete sheet ...? | Delete / Cancel | deletes the sheet / closes | RED / NAVY (so the two differ) |
| MainActivity.kt:915 | Could not open | OK | closes | GREEN |
| MainActivity.kt:916 | Could not open | Remove from Recent | drops the file from the Recent list | NAVY |
| MainActivity.kt:935 / 936 | Save as .xlsx (loss note) | Save / Cancel | saves / closes | GREEN / RED |
| MainActivity.kt:975 / 976 | Could not save | Save As / Cancel | Save As / closes | FILE / RED |
| MainActivity.kt:988 | Unsaved changes / Exit | Save | saves, then goes on | GREEN |
| MainActivity.kt:991 | Unsaved changes / Exit | Don't save | goes on without saving | RED |
| MainActivity.kt:992 | Unsaved changes / Exit | Cancel | stays | RED |
| MainActivity.kt:1255 / 1260 | New table | Insert / Cancel | inserts the table / closes | GREEN / RED |
| MainActivity.kt:1299 | Find | Find next | finds the next match | GREEN |
| MainActivity.kt:1305 | Find | Replace all | replaces all matches (editing only) | NAVY |
| MainActivity.kt:1304 | Find | Cancel | closes | RED |

### Record dialog (`Dictation.kt`)

| file:line | Command | What it does | Style |
|---|---|---|---|
| Dictation.kt:54 | Done | stops recording, keeps the text | GREEN |

---

## 2. Forest Navigator (`/home/mircea/projects/ForestNavigator/app/src/main/java/org/forestnav/app/MapActivity.kt`)

**Fixed 2026-12-13 (not committed, APK not rebuilt):** `DialogLook.kt` / `StyledBuilder` (same as
BAF_cap) for every dialog outside Settings, Layer settings and the main toolbar (those were left to
the Forest Navigator session, whose own changes to `MapActivity.kt` are also uncommitted). The
dialogs opened from Settings (layer/field pickers, project number, CRS, Map up) are included.
`optionDialog` buttons are navy, its Cancel red. Checked on the emulator (Navigate to, MOB).

All dialogs are in `MapActivity.kt`, so only line numbers are given. Lists of choices
(`setItems` / `setSingleChoiceItems`) should become NAVY buttons, one per choice.

### Start-up and folder

| Line | Dialog | Command | What it does | Style |
|---|---|---|---|---|
| 169 | Folder set | OK | closes | GREEN |
| 186 | That folder could not be opened | OK | closes | GREEN |
| 6942 | Layers need attention | OK | closes | GREEN |
| 6943 | Layers need attention | Layer settings | opens Layer settings | NAVY |
| 7241 | Map report | Close | closes | RED |
| 7261 | No layers could be drawn | OK | closes | GREEN |

### Navigation

| Line | Dialog | Command | What it does | Style |
|---|---|---|---|---|
| 645 | Navigate to | list of choices | picks what to navigate to | NAVY list |
| 653 | Navigate to | Cancel | closes | RED |
| 852–862 | `optionDialog` (Waypoint too far from road, and 3 other callers: 807, 5918, 6544) | Direct line / Tap on screen / Cancel / Bypass ... | grey default buttons, not house colours | NAVY each, "Cancel" RED |
| 1775 | Waypoint in layer | list of labels | picks a waypoint | NAVY list |
| 1776 | Waypoint in layer | Change field | picks another label field | NAVY |
| 1784 | Waypoint in layer | Cancel | closes | RED |
| 5711 / 5720 | Nothing to go to | Choose / Cancel | picks a Go to layer / closes | GREEN / RED |
| 5726 | Go to… | list of labels | centres on the chosen point | NAVY list |
| 5729 / 5737 | Go to… | Change field / Cancel | other label field / closes | NAVY / RED |
| 7719 / 7720 | Navigate here? (long press) | Navigate / Cancel | starts navigation / clears the waypoint | GREEN / RED |

### Flight plan and flight line

| Line | Dialog | Command | What it does | Style |
|---|---|---|---|---|
| 1324 | Flight plan not built | OK | closes | GREEN |
| 1501 / 1502 | Which flight path? | list / Cancel | picks a path file / closes | NAVY list / RED |
| 1511 / 1512 | Build flight line? | Yes / Cancel | goes on / closes | GREEN / RED |
| 1526 / 1544 | Name of the new line layer | Build / Cancel | builds / closes | GREEN / RED |
| 1538 / 1539 | Replace ....shp? | Replace / Cancel | overwrites / closes | RED / NAVY |
| 1571, 1582 | Flight line built / not built | OK | closes | GREEN |
| 1643 / 1644 | STRAIGHT-LINE PLAN | Show it anyway / Discard plan | keeps / drops the plan | GREEN / RED |
| 1665 / 1673 | Start the flight plan at | list / Cancel | picks the start / closes | NAVY list / RED |
| 2380 / 2381 | Export a straight-line plan? | Export anyway / Cancel | exports / closes | GREEN / RED |
| 2472 / 2473 | Export NOT complete | Try again / Close | retries / closes | GREEN / RED |
| 2502 | Export result (`showExportDialog`) | OK | closes | GREEN |

### Networks, prepare, heal, cut (map tools)

| Line | Dialog | Command | What it does | Style |
|---|---|---|---|---|
| 3473 / 3474 | Build a network | list / Close | picks a layer / closes | NAVY list / RED |
| 3537 / 3543 | Build ... network? | BUILD / Cancel | builds / closes | GREEN / RED |
| 3637 | Network report | OK | closes | GREEN |
| 4058 / 4061 | Prepare layers | Leave as is / Act on one | closes / picks a layer | RED / NAVY |
| 4076 / 4085 | Which layer? | list / Back | picks a layer / back | NAVY list / NAVY |
| 4081 / 4082 | (layer) | Do it / Leave it | applies / closes | GREEN / RED |
| 4127 / 4130 | Heal which line layer? | list / Cancel | picks / closes | NAVY list / RED |
| 4244 / 4245 | Heal ... | Choose a tolerance / Cancel | goes on / closes | GREEN / RED |
| 4262 / 4263 | Tolerance for ... | list / Cancel | picks a tolerance / closes | NAVY list / RED |
| 4276 / 4277 | Heal at ... m? | Heal it / Cancel | heals / closes | GREEN / RED |
| 4384 / 4385 | Cut which line layer? | list / Cancel | picks / closes | NAVY list / RED |
| 4401 / 4419 | Cut ...? | Arm the cut / Cancel | arms / closes | GREEN / RED |
| 4478, 4492 | Cannot cut here / No line to cut here | OK | closes | GREEN |
| 4537 / 4549 | Cut ... here? | Stage the cut / Keep it | cuts / closes | GREEN / NAVY |
| 5288 | Verify layers | Close | closes | RED |

### Editing points, tracks, MOB

| Line | Dialog | Command | What it does | Style |
|---|---|---|---|---|
| 5894 / 5904 | Name this point | Add / Cancel | adds the point / closes | GREEN / RED |
| 5970, 5985 | Cuts NOT saved / cuts saved | OK | closes | GREEN |
| 6026 / 6027 / 6034 | Unsaved points (Stop editing) | Save and stop / Discard / Cancel | saves / drops / stays | GREEN / RED / RED |
| 6072 / 6073 / 6074 | Unsaved points (Exit) | Save and exit / Discard / Cancel | saves and exits / exits / stays | GREEN / RED / RED |
| 6208 / 6209 / 6216 | Save track? | Save and exit / Discard / Cancel | as named | GREEN / RED / RED |
| 6224 / 6225 | Discard this track? | Discard / Keep it | drops / keeps | RED / NAVY |
| 6244 / 6247 | Save track to ....shp | Save / Discard | saves / drops | GREEN / RED |
| 6284 / 6297 / 6304 | Recover a track? | Save it / Discard / Later | saves / drops / asks next time | GREEN / RED / NAVY |
| 6533 / 6536 | MOB at present position | Save / Cancel | saves the MOB / closes | GREEN / RED |

### Dialogs opened from the Settings page

These are separate dialogs, but they open from Settings. Check with the session redoing
Settings before fixing them, so the work is not done twice.

| Line | Dialog | Command | Style |
|---|---|---|---|
| 1921 / 1922 / 1929 | `chooseWithSave` (also Record track target, 4351) | radio list / Save / Cancel | NAVY list / GREEN / RED |
| 2006 / 2007 / 2034 | Choose ... layer | radio list / Next / Cancel | NAVY list / GREEN / RED |
| 2024 / 2025 / 2030 | ... field in layer | radio list / Save / Cancel | NAVY list / GREEN / RED |
| 3105 / 3124 | Project number prompts | Save / Cancel | GREEN / RED |
| 3144 / 3156 | Waypoint projection limit | Save / Cancel | GREEN / RED |
| 5375 / 5388 / 5394 | Default CRS | list / Automatic / Cancel | NAVY list / NAVY / RED |
| 5445 / 5458 | Map up (also from the toolbar, 539) | radio list / Cancel | NAVY list / RED |

---

## 3. BAF_cap (`/home/mircea/projects/GCapAndroid/app/src/main/java/org/gcap/app/`)

**Fixed 2026-12-13 (not committed, APK not rebuilt):** new `DialogLook.kt` with `StyledBuilder`;
every dialog now uses it. Bottom buttons get their look from the label, and `setItems` lists
become one button per choice (file lists yellow, others navy). The Cancel next to Delete is kept
NAVY. Also: "+" row → navy "+" button, Add point → navy, Save Exit (Points and Summary) → lime,
both EXIT buttons → yellow on red with a blue border, SAVE_CHANGES lime / DISCARD_CHANGES red,
Layer settings Save lime / Cancel red, Lock ON lime. Left as they were: the GPS layer checklist
(check boxes) and the help taps on headers. Checked on the emulator. The tables below show what
it was before (line numbers are from before the fix).

The main menu, sample page, comments, summary and GPS page buttons are already styled. The
command dialog (`MainActivity.commandDialog`, line 764) already has NAVY buttons, but its own
Cancel (775) is still text.

### Shared dialogs (`UiFlow.kt`)

| file:line | Dialog | Command | What it does | Style |
|---|---|---|---|---|
| UiFlow.kt:51 | Save failed | OK | closes | GREEN |
| UiFlow.kt:75 | Discard changes? | Keep editing | stays | NAVY |
| UiFlow.kt:76 | Discard changes? | Exit no save | leaves without saving | RED |
| UiFlow.kt:91 | warning popups (many callers) | OK | closes | GREEN |
| UiFlow.kt:110 / 111 | This sample has only N heights! | Keep editing / Leave anyway | stays / leaves | NAVY / RED |
| UiFlow.kt:137 / 159 / 161 | Permission denied | Open Settings / (retry label) / Close | opens phone settings / asks again / closes | NAVY / GREEN / RED |

### Main menu (`MainActivity.kt`)

| file:line | Dialog | Command | Style |
|---|---|---|---|
| MainActivity.kt:135 / 136 | Storage access needed | Continue / Not now | GREEN / RED |
| MainActivity.kt:226 / 227 | Clear chosen data folder? | Keep current folder / Clear folder | NAVY / RED |
| MainActivity.kt:340 / 341 | New Ground Call | Cancel / Save | RED / GREEN |
| MainActivity.kt:386 | Loading samples… | Cancel | RED |
| MainActivity.kt:400 / 401 | No samples | OK / Refresh | GREEN / NAVY |
| MainActivity.kt:411 | Open sample | list of samples | FILE list |
| MainActivity.kt:419 / 420 | Open sample | Restore a version… / Clean up empty files… | FILE / NAVY |
| MainActivity.kt:498 / 499 | Clean up empty files? | Cancel / Delete these N files | NAVY / RED |
| MainActivity.kt:556 | Clean up — done | OK | GREEN |
| MainActivity.kt:583 / 584 | Restore a version | list / Cancel | FILE list / RED |
| MainActivity.kt:597 / 598 | Restore (id) | list of versions / Reload list | FILE list / NAVY |
| MainActivity.kt:644 / 648 / 649 | Sample (id) | OPEN / Cancel / Save As | FILE / RED / FILE |
| MainActivity.kt:663 / 664 | Save As | Save As / Cancel | FILE / RED |
| MainActivity.kt:775 | command dialog (CREATE_XGVs_SUMMARY etc.) | Cancel | RED |
| MainActivity.kt:816 / 823 | MISSING_AGES | Create / Cancel | GREEN / RED |
| MainActivity.kt:841 / 853 | IMPORT_1.3AGES: filled list | list of files / Cancel | FILE list / RED |
| MainActivity.kt:880 | IMPORT_1.3AGES | OK | GREEN |
| MainActivity.kt:893 / 896 / 897 | IMPORT_1.3AGES: file | OK / Import N ages / Cancel | GREEN / GREEN / RED |
| MainActivity.kt:948, 966, 999 | IMPORT_COORDINATES | OK | GREEN |
| MainActivity.kt:969 / 970 | IMPORT_COORDINATES | Copy into N calls / Cancel | GREEN / RED |
| MainActivity.kt:1013 / 1020 | Crew Name for Shapefile | Create / Cancel | GREEN / RED |
| MainActivity.kt:1037 | About | OK | GREEN |

### Sample page (`SampleActivity.kt`)

| file:line | What | Problem | Style |
|---|---|---|---|
| SampleActivity.kt:764–781 | "+" row under the trees | a whole row with only a "+" text adds a tree | NAVY button "+ Add tree" (or drop it: there is an Add Tree button) |
| SampleActivity.kt:356–367 | Add point | light grey tab with grey text, looks like an unselected tab, not a command | NAVY |
| SampleActivity.kt:423 | Dist / Slope column headers | tap shows help; looks like a plain header | small NAVY "?" or leave (help only) |
| SampleActivity.kt:541 | tree number cell | tap explains In/Out; looks like a cell | leave (help only) |
| SampleActivity.kt:699 / 700 / 701 | Species starting with ... | list / Keep typing / Cancel | NAVY list / NAVY / RED |
| SampleActivity.kt:733 / 739 | TCls / CCls picker | list / Cancel | NAVY list / RED |
| SampleActivity.kt:806 / 814 | Delete tree ...? | Delete / Cancel | RED / NAVY |
| SampleActivity.kt:823 / 833 | Delete point ...? | Delete / Cancel | RED / NAVY |
| SampleActivity.kt:1470 / 1474 | CCls conflict | Existing: x / Incoming: y | NAVY both |
| SampleActivity.kt:1486 / 1490 | Delete TCls letter? | Yes, delete / Cancel | RED / NAVY |

### Settings page (`SettingsActivity.kt`)

| file:line | Dialog | Command | Style |
|---|---|---|---|
| SettingsActivity.kt:265 / 266 | Edit (list) | Don't change / Update | RED / GREEN |
| SettingsActivity.kt:305 / 306 | Edit (range) | Don't change / Update | RED / GREEN |
| SettingsActivity.kt:333 / 334 | Autosave edits every | Don't change / Update | RED / GREEN |
| SettingsActivity.kt:426 | Verify report | OK | GREEN |
| SettingsActivity.kt:442 / 444 / 447 | report text | OK / Details / OK | GREEN / NAVY / GREEN |

### Summary page (`SummaryActivity.kt`)

| file:line | Dialog | Command | Style |
|---|---|---|---|
| SummaryActivity.kt:133 / 138 | Plot Type Conflict | 1. BAF / 2. RADIUS | NAVY both |
| SummaryActivity.kt:973 / 974 | Save As | Save As / Cancel | FILE / RED |

### GPS page (`GpsActivity.kt`)

| file:line | Dialog | Command | Style |
|---|---|---|---|
| GpsActivity.kt:272 / 275 | Location access needed | Continue / Not now | GREEN / RED |
| GpsActivity.kt:1258 | Verification report | OK | GREEN |
| GpsActivity.kt:1657 / 1658 / 1659 | Save edits? | Yes, save / No, discard / Cancel | GREEN / RED / RED |
| GpsActivity.kt:1689 / 1702 | Add point | Save / Cancel | GREEN / RED |
| GpsActivity.kt:1790 / 1791 / 1799 | Available layers in GPS_MAP | check list / OK / Cancel | NAVY list / GREEN / RED |
| GpsActivity.kt:1844 / 1848 | Remove layer | list / Cancel | NAVY list / RED |
| GpsActivity.kt:1938 / 1943 / 1946 | Mapsheet changed? | Update / Keep old / Cancel | GREEN / NAVY / RED |
| GpsActivity.kt:2045 / 2050 | Far from the saved location | Use (id) / Keep saved location | GREEN / NAVY |

### Buttons that are boxes but break the new colour rule

Not plain text, so lower priority, but they go against the Cancel/Exit = red, Save & Exit =
lime rule you gave today:

| file:line | Button | Now | Should be |
|---|---|---|---|
| res/layout/activity_sample.xml:64 (`btnSaveExit`) | Save Exit | yellow text on red, blue border | GREEN |
| res/layout/activity_comments.xml:290 (`btnCommentsExit`) | EXIT | white text on red, yellow border | RED (yellow text, blue border) |
| SummaryActivity.kt:786 (`exitBtn`) | EXIT | white text on red, yellow border | RED (yellow text, blue border) |
| SettingsActivity.kt:389 | DISCARD_CHANGES | yellow function button | RED |
| SettingsActivity.kt:395 | SAVE_CHANGES | yellow function button | GREEN |
| MainActivity.kt:264–272 | Lock ON / OFF | lime / pink | ON = GREEN; OFF = RED |

Note: `GpsActivity.exitBtn` (line 707) has a "red text on white" style but nothing calls it.

---

## 4. ShpPointCap (`/home/mircea/projects/ShpPointCap/app/src/main/java/org/shppointcap/app/`)

**Fixed 2026-12-13 (not committed, APK not rebuilt):** `DialogLook.kt` / `StyledBuilder` (same
as BAF_cap) for every dialog; lists become navy buttons; Replace and Restore are red with a navy
Cancel; Remove layer now has a Cancel; "Use now" greys out while it cannot be used. Heal "Fix"
buttons lime, Layer settings Up / Down navy, Border only navy (off) / lime (on). Save / Cancel bars
on Settings and Layer settings: lime / red. Left as they were: the radio list in "Open map". Checked
on the emulator except Remove layer and the Heal dialog. The tables below show what it was before.

The map toolbar (`MapActivity.mapBtn`, line 599) and the Settings rows (`actionButton`,
`commandButton`) are already styled.

### Map page (`MapActivity.kt`)

| file:line | Dialog | Command | Style |
|---|---|---|---|
| MapActivity.kt:247 | The app closed unexpectedly | OK | GREEN |
| MapActivity.kt:330 / 333 | Data folder permission lost | Open Settings / Use internal storage | NAVY / NAVY |
| MapActivity.kt:785 / 790 | MOB point | Save / Cancel | GREEN / RED |
| MapActivity.kt:1273 / 1274 / 1279 | Open map | radio list / Open / Cancel | FILE list / FILE / RED |
| MapActivity.kt:1885 / 1886 / 1887 | Save edits? | Yes, save / No, discard / Cancel | GREEN / RED / RED |
| MapActivity.kt:1899 / 1902 | Add point to (layer) | list / Cancel | NAVY list / RED |
| MapActivity.kt:1948 / 1950 | Collecting GPS point | Cancel / Use now | RED / GREEN |
| MapActivity.kt:2053 / 2062 | Add point | Save / Cancel | GREEN / RED |
| MapActivity.kt:2145 / 2146 | Save track? (Exit) | Save and exit / Discard | GREEN / RED |
| MapActivity.kt:2150 / 2151 / 2154 | Discard the track? | Discard / Keep recording / Cancel | RED / NAVY / RED |
| MapActivity.kt:2216 / 2230 | Go to… | list / Cancel | NAVY list / RED |
| MapActivity.kt:2362 / 2371 | Unsaved track | Save it / Discard | GREEN / RED |
| MapActivity.kt:2375 / 2376 / 2379–2380 | Discard the track? | Discard / Keep it / Later | RED / NAVY / NAVY |
| MapActivity.kt:2526 / 2534 | Editable layer | list / Cancel | NAVY list / RED |
| MapActivity.kt:2625 | Remove layer | list only, **no Cancel button at all** (only Back or tapping outside closes it) | NAVY list + RED Cancel |
| MapActivity.kt:2750 / 2751 | Add layer (exists) | Replace / Cancel | RED / NAVY |

### Settings page (`SettingsActivity.kt`)

| file:line | Dialog / place | Command | Style |
|---|---|---|---|
| SettingsActivity.kt:580 / 584 | Restore defaults? | Restore / Cancel | RED / NAVY |
| SettingsActivity.kt:786 / 797 | Create new layer | Create / Cancel | GREEN / RED |
| SettingsActivity.kt:968 | Verification report | OK | GREEN |
| SettingsActivity.kt:1083 | Layers compatibility | OK | GREEN |
| SettingsActivity.kt:1138 | Point layer report | Close | RED |
| SettingsActivity.kt:1195, 1219 | Heal layers dialog | **Fix** buttons: grey default Android buttons, small (11 sp) | NAVY |
| SettingsActivity.kt:1243 | Heal layers | Close | RED |
| SettingsActivity.kt:1251 / 1256 | Confirm fix | Fix / Cancel | GREEN / RED |

### Layer settings page (`LayerSettingsActivity.kt`)

| file:line | Command | Problem | Style |
|---|---|---|---|
| LayerSettingsActivity.kt:323 | Up | grey default Android button | NAVY |
| LayerSettingsActivity.kt:329 | Down | grey default Android button | NAVY |
| LayerSettingsActivity.kt:356 | Border only / Border only ✓ | grey default button used as an on/off switch | NAVY when off, GREEN when on |
| LayerSettingsActivity.kt:84 | Cancel | yellow action button | RED (new rule) |

### GPS signal dialog (`GpsSignalDialog.kt`)

| file:line | Command | Style |
|---|---|---|
| GpsSignalDialog.kt:158 | Close | RED |

---

## Counts

| App | Text dialog buttons | Plain lists | Other |
|---|---|---|---|
| ods_editor | 30 (3 of them in shared helpers) | 0 (already buttons) | — |
| Forest Navigator (outside skipped parts) | about 75 | 16 | `optionDialog` grey buttons |
| BAF_cap | about 70 | 12 | "+" row, Add point tab, 6 colour-rule mismatches |
| ShpPointCap | about 35 | 5 | 5 grey buttons, Remove layer with no Cancel |
