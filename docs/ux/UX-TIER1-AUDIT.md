# UX Tier 1 audit: after Phase 1 ("Make the lights legible")

Audit date 24 Nov 2026, against the working tree with Phase 1 in place (commit a2c6a76). It builds on [UX-CRITIQUE-M3.md](UX-CRITIQUE-M3.md) and does not repeat it. Four lenses produced the findings: WCAG 2.2 AA, Material 3 after Phase 1, launcher and wall-tablet ergonomics, and interaction states. A verifier then checked each finding against the code and the renders. 54 findings were kept (25 confirmed as written, 29 adjusted) and 1 was refuted.

How to read the references:
- Screenshot numbers point to `docs/ux/proposed/NN-*.png`. These are Robolectric renders at 1920x1200 px, hdpi, 1.5 px per dp. The layout is the same 1280x800 dp as the 2560x1600 tablet, but the renders are not photos of the device.
- Code paths are relative to `app/src/main/kotlin/dev/privateassistant/app/` (`ui/` unless stated).
- Every contrast ratio uses the WCAG formula on the hex values in `ui/Palette.kt`. Values in this report are listed in the order Midnight / Dusk / Paper / Night.
- "(unverified)" marks a claim about M3 or the platform that was not checked against source or on the device.

---

## 1. Verdict

1. **Phase 1 worked.** There is now one bar polarity (dark track, luminous fill), a handle, tap-to-step, a visible Switch on each card and each light row, lit-only dimming, and Back that goes one level at a time (31, 36, 04). It left four small regressions: the panel track lost its edge, the card status disagrees with the bar during a hold, a drag to 0% snaps to 5%, and night light rows show cream switches. The lights still do not respond until Bluetooth reports back.
2. **WCAG 2.2 AA: 10 of the 44 assessed criteria fail and 7 are partial.** All text contrast passes (lowest pair 4.97:1). The failures that matter: 1.4.4 Resize Text (room controls are clipped at about 130% font size), 4.1.2 and 1.1.1 (the mic button has no name), 4.1.3 (setup errors are never announced) and 2.2.1 (answers clear on a timer).
3. **Distance from M3:** 5 of the critique's top 10 are closed and 1 is partly closed. The stock `Switch` and `ListItem` are in. What remains is mostly the theme (colour roles collapsed, no `Shapes`, chips doing four jobs, a custom rail), plus the modal panel with a 60% scrim and no `Snackbar` action. Phase 1 added two more colour sources outside `MaterialTheme` (P1-09).
4. **Biggest launcher risk:** pressing Home while the launcher is in front does nothing, because `MainActivity` has no `onNewIntent`. Coming back from any app used for 2 minutes or more lands on the dimmed idle clock, which needs an extra tap to wake (LCH-01).
5. **Behind it:** idle brightness stays at whatever level it had when idle began, so the clock can sit at 5% all morning (LCH-03). Nobody has checked that alarms and the dashboard come back after a power cut (LCH-02). A 30-45 s cold model load looks the same as a 4 s answer (SF-02).

---

## 2. Phase 1 scorecard

These are the UX-CRITIQUE-M3 findings that Phase 1 set out to fix.

| Critique ref | Finding | Result | Evidence |
|---|---|---|---|
| #1 · M3-03, L3, WALL-1 | Bar reverses its meaning | **Fixed** | 31, 36 and 04 all show a luminous fill on a dark track. Fill against track: 9.21 / 9.21 / 7.59 / 5.14:1, asserted by `PaletteTest.theBrightnessBarFillStandsOutFromItsTrackInEveryTheme` (PaletteTest.kt:58). |
| #1 · WALL-2 | No handle; a tap does nothing | **Fixed** (polish open) | 31 shows the handle and the stop dot. A tap steps 10% (`levelAfterTap`, LevelBarTest). Still open: the handle stays inside the track and widens on drag, the reverse of M3 (P1-11). In 3 columns, levels 5-15% and 85-100% draw at the same spot (P1-06). |
| #2 (UI part) · L1 | Bar snaps back after release | **Partly fixed, with a regression** | `HeldLevel` holds the value for 2.5 s (Components.kt:83). Regression: a drag to 0 holds 0.00 but 0.05 is sent, so the bar jumps to 5% (P1-04, SF-01). Regression: the card status reads the reported level while the bar shows the held one (SF-05). Unchanged: on/off and tone still wait for the report (P1-01, SF-06). |
| #3 · M3-01 | Room on/off has no visible control | **Fixed** (crowding open) | 31: a `Switch` on every card next to "On 80%". The off thumb is the same size as the on thumb because of the always-on thumb icon (P1-12). In 34 and 23-theme-paper the status wraps to "Off · No / signal" (P1-05). |
| #3 · L9 | The hint vanishes after one tap | **Fixed** | 31: off cards say "Tap to turn on" permanently (HomeScreen.kt:490-495). |
| #4 · M3-04 | Light rows say only "On" or "Off" | **Fixed, with a regression** | 04: `ListItem` + trailing `Switch`, "35%", with bar and tone hidden when the light is off. Regression: the row's track lost the `Ink.Outline` edge it had at HEAD (1.12 / 1.24:1 against the row; A11Y-05, P1-03). From 22:00 the row switch turns into a cream pill (P1-02). |
| #4 · WALL-3, L8 | No switch per light; cut-off rows; about 2.5 lights per screen | **Partly fixed** | 04 now shows a "More below" cue. Still about 2.5 lights per screen: Floor Lamp alone is 213 dp tall, with four tone chips per light (P1-07). Still no room-level switch, bar or tone row (IA-03, phase 4). |
| #7 · L6 | ± on a partly lit room turns on the off lights | **Fixed** | `Room.levelTargets` (Rooms.kt:46); `HomeLogicTest`. |
| #5 · IA-01 | Back never closes panels or steps | **Fixed** (2 dead ends) | Handlers at Components.kt:306, AppsScreen.kt:98, SettingsScreen.kt:84, RoutinesScreen.kt:74, RoomEditor.kt:135, Onboarding.kt:52. Left over: step 0 of a re-run setup, and the picture chooser closing the whole panel (P1-14). `BackNavigationTest` covers only the panel and Settings. |
| — | TalkBack text for the bar | **Fixed, with a gap** | Reads "Kitchen brightness, 40%". The scroll actions step by 5% (− / + step by 10%) and can set 0% (P1-13). |

Net result: 6 fixed, 3 partly fixed, 4 regressions. All four regressions are low or medium severity and each takes a few lines to fix (see §4 #10, and P1-02).

---

## 3. WCAG 2.2 AA

### Measured contrast (Palette.kt)

| Pair | Midnight | Dusk | Paper | Night | Needs | Result |
|---|---|---|---|---|---|---|
| text / page | 16.20 | 15.44 | 15.07 | 12.86 | 4.5 | Pass |
| text / raised | 12.25 | 11.12 | 13.15 | 10.44 | 4.5 | Pass |
| textSecondary / card | 7.00 | 7.52 | 7.79 | 6.57 | 4.5 | Pass |
| textSecondary / raised | 5.94 | 6.20 | 5.92 | 5.73 | 4.5 | Pass |
| onLight / lightOn (lit card text) | 9.21 | 9.21 | 7.59 | 9.59 | 4.5 | Pass |
| assistant / card | 7.45 | 8.01 | 6.65 | 6.44 | 4.5 | Pass |
| timer / card | 8.87 | 8.98 | 6.55 | 7.72 | 4.5 | Pass |
| alert / raised (the lowest text pair) | 6.33 | 5.95 | **4.97** | 6.32 | 4.5 | Pass |
| Bar fill / track | 9.21 | 9.21 | 7.59 | 5.14 (B8793A/1A1208) | 3 | Pass |
| Bar track / light row (raised) | **1.12** | **1.24** | 12.44 | **1.13** | 3 | Fail as a boundary (state also given in words) |
| Bar track / night lit card | — | — | — | **1.23** | 3 | Same as above (it was 1:1 before Phase 1) |
| Settings Slider inactive track / card | **1.18** | **1.21** | **1.31** | **1.15** | 3 | Fail as a boundary (the value is in text) |
| Outline / raised (switch, rim) | 4.40 | 4.94 | 4.56 | 3.76 | 3 | Pass |
| Off card / page | 1.12 | 1.14 | 1.15 | 1.07 | — | Not required (text and the Switch identify the card) |
| PIN empty dot (hairline) / page | **1.67** | **1.76** | **1.46** | **1.39** | 3 | Fail (minor; the filled dots and the TalkBack count carry the state) |
| Night lit edge B8793A / page, / off card | 5.61 / 5.22 | | | | 3 | Pass |
| Focus state layer on amber (F2B950 + 10% E8ECF1) | **1.04** | | | | — | 2.4.7 sets no ratio, but focus is effectively invisible |
| Status-bar icons: white on Paper page, black on Midnight | 1.15 / 1.09 | | | | — | System UI; see LCH-04 |

### Criteria

| SC | Name | Result | Evidence | Fix |
|---|---|---|---|---|
| 1.1.1 | Non-text Content | **Fail** | The mic button is icon-only: `contentDescription = null`, no text child (AssistantBar.kt:111-131). Decorative icons inside merged rows are correctly null. | `contentDescription` "Talk to the assistant" or "Stop listening" (A11Y-07). |
| 1.3.1 | Info and Relationships | **Fail** | No `heading()` anywhere in main. Settings, onboarding and panel titles are plain Text (A11Y-08). | A shared `SectionTitle` with `semantics { heading() }`. |
| 1.3.2 | Meaningful Sequence | Pass | Compose reading order follows the layout: left column, then the grid, then the bar. | — |
| 1.3.3 | Sensory Characteristics | Pass | Instructions use words ("Tap to turn on"), not shape or position. | — |
| 1.3.4 | Orientation | Pass | No `screenOrientation` lock (AndroidManifest.xml:52-57). A portrait layout is missing, which is LCH-07 (low), not a failure. | — |
| 1.3.5 | Identify Input Purpose | N.A. | No fields collect the user's personal data. Network password, city and wake phrase are not in the purpose list. | — |
| 1.4.1 | Use of Color | Pass | Amber is always paired with words and the Switch ("On 80%", "Off"). The fault uses an icon plus "No signal" (34). | — |
| 1.4.3 | Contrast (Minimum) | Pass | Lowest text pair: alert on Paper raised, 4.97:1 (table above). | — |
| 1.4.4 | Resize Text | **Fail** | At fontScale 1.0 a lit card has about 9 dp of slack (render 08: 167 dp card against 158 dp of fixed content). The first-use hint already overflows in 08. AssistantBar is a fixed `height(112.dp)`. Status uses `maxLines = 2`, SceneRow a fixed 64 dp. No fontScale test exists (A11Y-02). | Measure-and-fall-back card, `heightIn(min)`, "Show all". Roborazzi at 1.3 and 2.0. |
| 1.4.5 | Images of Text | Pass | None. | — |
| 1.4.10 | Reflow | Partial | Mostly N.A. for a fixed landscape launcher. But 3-column cards (5-6 rooms) leave about 34 dp for the status and 74 dp for the bar (P1-05, P1-06), which is the same failure mode as 1.4.4. | 2 columns plus scroll for 5 or more rooms. |
| 1.4.11 | Non-text Contrast | Partial | Fill/track, Outline and edges all pass (table). Failing: the light-row track at 1.12 / 1.24 / 1.13 (a Phase 1 regression), the Settings Slider track at 1.15-1.31, and empty PIN dots at 1.39-1.76. State always has a second cue in words (A11Y-05, A11Y-04). | A 2 dp Outline rim (4.40 / 4.94 / 3.76), `checkedBorderColor` = fill (8.19:1), Slider `inactiveTrackColor = Outline`, ringed PIN dots. |
| 1.4.12 | Text Spacing | N.A. | Android has no user text-spacing override. Line-height resilience is covered by 1.4.4. | — |
| 1.4.13 | Content on Hover or Focus | N.A. | No tooltips or hover content. | — |
| 2.1.1 | Keyboard | Partial (not tested on the device) | Keys and cards are `clickable`, so Tab and Enter work. The PIN pad ignores typed digits (PinPad.kt:55-108; A11Y-04). Long-press "Open room" also has the › button, so there is no gap there. | `onPreviewKeyEvent` for digits, Backspace and Enter. |
| 2.1.2 | No Keyboard Trap | Pass (from code) | No custom focus traps. | — |
| 2.1.4 | Character Key Shortcuts | N.A. | None. | — |
| 2.2.1 | Timing Adjustable | **Fail** | Answer clears 4 s after speech ends, or 12 s when typed (VoiceController.kt:467, :474). The 20 s undo is fixed (HomeScreen.kt:135-140). `RecommendedTimeout` is not used. The idle timeout passes because "Dim to a clock when idle" can be switched off (A11Y-01, A11Y-11). | Scale every timer with `calculateRecommendedTimeoutMillis`; restart on touch. |
| 2.2.2 | Pause, Stop, Hide | Pass | Ambient drift is slow repositioning, not animation. The ringing overlay has Stop. | — |
| 2.3.1 | Three Flashes | Pass | Nothing flashes. | — |
| 2.4.3 | Focus Order | **Fail** (keyboard and D-pad) | Tab reaches Home cards under an open SidePanel and Home under the ringing overlay. No `focusProperties` or `FocusRequester` is used (A11Y-03). TalkBack is probably not affected, because Compose prunes covered nodes (to check on the device). | `focusProperties { canFocus = false }` under overlays; move focus to "Done" when a panel opens. |
| 2.4.6 | Headings and Labels | Partial | The wake-phrase `OutlinedTextField` has no label (Setup.kt:390). Other fields are labelled. | `label = { Text("Wake phrase") }`. |
| 2.4.7 | Focus Visible | **Fail** | Focus shows only as the 10% state layer: 1.04:1 on amber, at most 1.32:1 elsewhere. No focus border anywhere in ui/ (A11Y-06). | A shared `focusRing` modifier, 3 dp. |
| 2.4.11 | Focus Not Obscured (Minimum) | **Fail** (keyboard) | Same cause as 2.4.3: focus lands on controls fully covered by the panel or the overlay. | Same fix as 2.4.3. |
| 2.5.1 | Pointer Gestures | Pass | The drag-only bar also has − / + and tap-to-step. Scrolling is not a path-based gesture (A11Y-10). | — |
| 2.5.2 | Pointer Cancellation | Pass | Compose `clickable` acts on pointer up. | — |
| 2.5.3 | Label in Name | Partial | The mic has no name at all (1.1.1). Elsewhere the name contains the visible label ("Open Kitchen" on ›, "Done"). | Covered by the 1.1.1 fix. |
| 2.5.4 | Motion Actuation | N.A. | — | — |
| 2.5.7 | Dragging Movements | Pass | − / + (56 dp) and tap-to-step on every bar (31, 04). | — |
| 2.5.8 | Target Size (Minimum) | Pass | `Dim.Touch` is 56 dp. The card Switch is decorative (`onCheckedChange = null`), and the whole card is the target. | — |
| 3.1.1 | Language of Page | Pass | Platform locale. | — |
| 3.2.1 / 3.2.2 | On Focus / On Input | Pass | No context change on focus or input. | — |
| 3.2.3 | Consistent Navigation | Pass | The rail is stable. The top-right slot changing meaning (LCH-05) is an ergonomics problem, not navigation. | — |
| 3.2.4 | Consistent Identification | Pass | — | — |
| 3.2.6 | Consistent Help | N.A. | No help mechanism. | — |
| 3.3.1 | Error Identification | Pass (weakly) | Errors are given in text. Setup errors appear after the button, not on the field (Setup.kt:207). Touch failures appear in a top-centre snackbar with no device name (SF-03). | Attach errors with `isError` and `supportingText`. |
| 3.3.2 | Labels or Instructions | **Fail** | The wake-phrase field has no label or placeholder, only a separate Text at Setup.kt:381 (A11Y-07). | Same as 2.4.6. |
| 3.3.3 | Error Suggestion | Partial | Choosing the wrong network of two with the same name reports "Wrong network password." (SF-04). The TV code error says to try again but then clears the field (A11Y-09). | Suggest the other network; keep the code. |
| 3.3.4 | Error Prevention (Legal, Financial, Data) | N.A. | No such transactions. (Stop ending every ringing item is a usability issue, SF-11.) | — |
| 3.3.7 | Redundant Entry | Partial | The 6-character TV code is wiped after a typo (Setup.kt:262). "Try again" after a typed request opens the mic and loses the text (SF-12). | Keep the code while pairing is alive; "Send again". |
| 3.3.8 | Accessible Authentication (Minimum) | N.A. (doubtful) | An optional household PIN that keeps children out of Settings does not verify identity (A11Y-04). Typed digits should still work (2.1.1). | — |
| 4.1.2 | Name, Role, Value | **Fail** | Mic has no name. Chips that create a room claim `Role.RadioButton` (RoomEditor.kt:178). `clickable(enabled = false) {}` touch-blockers merge the panel title and the alarm text into one disabled node (A11Y-03). Room status is read twice (HomeScreen.kt:463-466). | Role.Button for actions; `pointerInput` blockers; drop the duplicate stateDescription. |
| 4.1.3 | Status Messages | **Fail** | Setup `Problem()` is plain Text with no live region (Setup.kt:62-64), so failed "Add network" or "Use this town" is silent for TalkBack (A11Y-09). The touch-failure snackbar is announced, so that part passes (P1-01). | `liveRegion = Polite` or `semantics { error(msg) }`. |

Totals over 44 criteria: 10 fail (1.1.1, 1.3.1, 1.4.4, 2.2.1, 2.4.3, 2.4.7, 2.4.11, 3.3.2, 4.1.2, 4.1.3), 7 partial (1.4.10, 1.4.11, 2.1.1, 2.4.6, 2.5.3, 3.3.3, 3.3.7), 19 pass, 8 N.A. (the 3.2.1 / 3.2.2 row counts as two). The ones that matter most for this household are **1.4.4** (lights controls lost at larger text), **1.1.1 / 4.1.2** (the most-used control has no name), **4.1.3** (setup failures are silent) and **2.2.1** (answer timing). The keyboard ones (2.4.3, 2.4.7, 2.4.11) are real failures with little impact on a wall tablet.

---

## 4. Top 12 open issues (deduplicated, ranked by user impact)

| # | Issue | Sev | Reference | Evidence | Fix | Effort |
|---|---|---|---|---|---|---|
| 1 | **Home does nothing while the launcher is in front. Returning from an app lands on the dimmed clock.** *(LCH-01, LCH-13)* | High | Launcher contract: `onNewIntent` for a singleTask HOME activity | MainActivity.kt:12-43 has no `onNewIntent` or ON_START handling. The idle effect (AppRoot.kt:115-122) keeps counting while another app is in front, so on return AmbientScreen shows and its first tap only wakes it (AmbientScreen.kt:78). Panel flags are local (HomeScreen.kt:130-133). | Handle `CATEGORY_HOME` in `onNewIntent`: emit a `homePressed` flow, set screen = HOME, idle = false, close all panels, lock PinGate again. Reset `lastTouch` on ON_START. Add a Robolectric `onNewIntent` test. | S-M |
| 2 | **Lights still wait for Bluetooth for on/off and tone, and failures land far from the card.** *(P1-01, SF-06, SF-03, critique #2)* | High | M3 Switch; M3 Snackbar with action | `AppGraph.act` (AppGraph.kt:183-191) keeps no requested state. Switch `checked` and the fill come from the report (HomeScreen.kt:433, :643). Failures appear as "The lights didn't respond." with no name and no action at TopCenter (AppRoot.kt:106, :168). The TV remote queues one error per key (TvController.kt:304; buffer 8 at AppGraph.kt:134). | Bring Phase 2 forward: requested state for power, level and tone; "Turning off…" while waiting; on timeout revert and show "Didn't respond · Retry" on the card; SnackbarHost at BottomCenter with `actionLabel`; collapse duplicate messages. | M |
| 3 | **Idle brightness stays at the level set when idle began, and turning off idle also turns off all night dimming.** *(LCH-03, LCH-12, WALL-5)* | High | `screenBrightness` is a window override that lasts until changed | `LaunchedEffect(idle)` (AppRoot.kt:124) ignores `night`, which changes every 60 s. A quiet night gives a 5% clock all morning. Going idle at 21:59 gives 30% all night. A night touch restores full brightness (MainActivity.kt:35). With idle off, nothing dims at all. | Derive one level from (idle, night), key the effect on that level, cap brightness after a night touch, and apply the night cap whatever `ambientMode` is. Add a test that flips `nightOverride` while idle. | S |
| 4 | **A 30-45 s cold model load looks the same as a 4 s answer.** *(SF-02)* | High | M3 Progress indicators; 4.1.3 | 07 shows only a small blue "Still working on it…" under a 6 dp bar (AssistantBar.kt:152-155). `slow` is set after 3 s whatever the cause (VoiceController.kt:212-215). The model unloads after 2 min (AppGraph.kt:100-102). "Sorry, that took too long." clears 4 s after it is spoken. | Expose the engine's loading state. Say once "One moment, I'm getting ready" and show "Getting ready… about 40 s" at headline size. Show a timeout as a notice with Try again, kept at least 12 s. Do **not** pre-warm the model on every listen (2.5-2.9 GB, AppGraph.kt:100-101). | M |
| 5 | **Larger font sizes clip the brightness row, the answer and the status, with no cue.** *(A11Y-02, P1-05, P1-06, WALL-8)* | High | WCAG 1.4.4 | Card slack is about 9 dp at fontScale 1.0 (08); the hint line overflows already. "Off · No / signal" wraps in 34 and 23-theme-paper. In 3 columns: status about 34 dp, bar 74 dp, handle clamped across 5-15%. Every test uses `w1280dp-h800dp-land-hdpi`. | Roborazzi at fontScale 1.3 and 2.0, plus a 6-room case. Drop the hint first, then fall back to scrolling rows. `AssistantBar heightIn(min = 112.dp)` with "Show all". Map the handle into the inset range. 2 columns plus scroll for 5 or more rooms. | M |
| 6 | **Nobody has checked that the dashboard, voice and alarms come back after a power cut.** *(LCH-02)* | High (conditional) | Multi-user boot; Direct Boot | The app runs in user 10 (MODEL-PLAN.md:15). BootReceiver.kt:12-15 is empty. No `directBootAware` and no LOCKED_BOOT_COMPLETED. STATUS.md:52 assumes it happens. No reboot test is recorded. | First, on the device: `adb reboot`, `am get-current-user`, and does the dashboard appear with no touch? Record the result in TESTING.md. Then add a Health row or installer guidance, or make alarms directBootAware. | S (check), M (fix) |
| 7 | **The top-right corner means four different things.** *(LCH-05, IA-08)* | Medium | Wall-panel motor memory | 31: "All lights off" at y≈36-130 px. 34: "Details" in that spot (opens Settings or the PIN pad), with "All lights off" pushed to y≈170. 30: the "TV" chip. The Kitchen + moves between 438, 503 and 522 px across 36, 34 and 31. | Put the fault line in the left column under the clock. Keep the TV strip slot always, with Turn on and Remote when the TV is off. Keep "All lights off" in place, disabled when nothing is on. Assert the grid bounds are the same in 31, 34 and 36. | M |
| 8 | **A missed alarm disappears without a trace, and Stop silences everything that is ringing.** *(SF-11)* | Medium | Android alarm conventions | Non-reminder items expire after 4 min with a notice only for timers (Agenda.kt:251-256, :305). `stopRinging()` empties the whole list (Agenda.kt:191-197). The overlay shows only "and N more" (TimeAndListsUi.kt:442). | Add a notice for expired alarms. Make Stop end only the item shown, with a secondary "Stop all". | S |
| 9 | **The mic has no name, nothing is a heading, panels never announce themselves, and blockers merge text into disabled nodes.** *(A11Y-07, A11Y-08, A11Y-03, P1-08, WALL-12)* | Medium | WCAG 1.1.1, 1.3.1, 2.4.3, 4.1.2 | AssistantBar.kt:111-131; no `heading()`, `paneTitle`, `isTraversalGroup` or `focusProperties` in main; `clickable(enabled = false) {}` at Components.kt (panel column) and TimeAndListsUi.kt:411; ChoiceChip is always RadioButton (Components.kt:419). | One semantics pass: mic name; `SectionTitle`; `paneTitle` + traversal group + focus moved to "Done"; `pointerInput` touch-blockers; `focusProperties { canFocus = false }` under overlays; Role.Button for "Make a card" chips; `selectableGroup()`. | S |
| 10 | **Phase 1 hold mismatches: card status against bar, and 0% turning into 5%.** *(P1-04, SF-05, SF-01, P1-13)* | Medium | M3 Slider value label follows the thumb | Status from `room.summary` (Rooms.kt:24, :34), bar from `rememberHeldLevel` (HomeScreen.kt:511). Drag clamps to 0..1 (Components.kt:247-248) but 0.05 is sent, and the report releases the hold only within 0.02 (:116-119). TalkBack steps 5% and can set 0 (:181-182). | Clamp once at `MIN_LEVEL` in `hold`, `levelAfterDrag` and `setProgress`. Hoist `HeldLevel` and build "On N%" from `held.value`. `ProgressBarRangeInfo(steps = 9)`. LevelBarTest: a drag to 0 holds 0.05; the scroll action steps +10%. | S |
| 11 | **At night, on/off cannot be read from 2-3 m, and the panel switches turn into cream pills.** *(LCH-08, P1-02, WALL-4, WALL-7)* | Medium | Visual angle (about 5 arcmin for a 20/20 letter); UX.md night rule | Night lit card against page 1.35:1. The cue depends on a 2 dp edge (HomeScreen.kt:452) and a fill whose size depends on the level (36). The idle "On:" line is headlineSmall: 24 sp is 3.6 arcmin at 3 m (39). Night panel rows: track F0C98A, cream bulb disc (HomeScreen.kt:554-563, :647). No night render of the panel exists. | 4 dp night edge plus a lit-state area that does not depend on the level. Idle "On:" and alarm lines at displaySmall 40 sp. Light switch and bulb disc taken from the bar's role pair with `checkedBorderColor` = fill (4.55:1). Add a night roomPanel render. | S |
| 12 | **Scene tick and "All lights off" report success even when they fail.** *(SF-07, SF-08, L10, L11)* | Medium | M3 Chips; Snackbar with Undo | `_activeScene` is set before sending (AppGraph.kt:184). 10 shows scenes enabled under "Lights unreachable". `allOff`/`restore` swallow failures (AppGraph.kt:229-242). The undo snapshot is `remember` in HomeScreen and is lost when leaving Home (:134-140). | Set the tick only on success and clear it on failure. Disable scenes while `linkDown`. Route all-off through the requested-state path. Keep the snapshot in AppGraph and add an undo countdown. | S-M |

Next in line (medium): LCH-04 system-bar icons follow the OS mode, not the palette (1.15 / 1.09:1); LCH-10 "Choose home app" can fail silently; SF-13 the TV remote shows no connection state; A11Y-01 answer timing and 2-line truncation; A11Y-09 setup errors not announced and the TV code wiped; A11Y-06 focus ring; SF-04 the network list re-sorts during setup; LCH-06 a third-party app left open ends the wall display; P1-07 / P1-08 / P1-09 (the panel layout, the scrim, the colour roles).

---

## 5. Launcher and wall-tablet ergonomics

**Reach zones.** At 1280x800 dp mounted at chest height, the comfortable band is roughly y 200-650 dp. The left column and the room grid sit there (31). The weak spots:
- The top row (y 24-88 dp: scenes, "All lights off") is the hardest band for short users and children, and it holds the bedtime action. It also changes meaning when a fault appears (LCH-05, §4 #7).
- The 56 dp × 56 dp "›" in each card's top-right corner is the only open-room target apart from long-press. Fine at 56 dp, but it sits next to the Switch hit area of the whole card. Keep it.
- The AssistantBar at the bottom (y 712-784 dp) is fine for touch. Its height changes push the TV strip (WALL-6, already in phase 5).

**Glanceability (1-3 m).**

| What a glance needs to answer | Today | Readable at 3 m? |
|---|---|---|
| Time | displayLarge clock, 112 sp: 16.9 arcmin at 3 m | Yes |
| Which rooms are lit (day) | Amber card fill (31) | Yes |
| Which rooms are lit (night) | 2 dp B8793A edge plus a fill that depends on the level (36); card against page 1.35:1 | Up close only (LCH-08) |
| What is on (idle) | "On: Kitchen, Living Room, TV" in headlineSmall 24 sp: 3.6 arcmin at 3 m (39) | No (WALL-7) |
| Assistant answer | 28 sp, cleared about 4 s after speech, 2 lines (08) | Borderline (A11Y-01, WALL-6) |
| Is the assistant thinking or stuck | bodySmall "Still working on it…" (07) | No (SF-02) |
| Something wrong | Fault line with an icon at the top (34); idle "Lights" mark (39) | Yes, but it shifts the layout (LCH-05) |

**Home-role duties.**

| Duty | Status | Evidence | Action |
|---|---|---|---|
| Home intent returns to the dashboard | Missing | No `onNewIntent` (LCH-01) | §4 #1 |
| Survives reboot and power cut unattended | Unverified | Empty BootReceiver, user 10, no Direct Boot (LCH-02) | Reboot test first |
| Becomes the default home app | Can fail silently | `runCatching` around ACTION_HOME_SETTINGS (Setup.kt:476); Health checks only the role (Health.kt:37-44) (LCH-10) | ROLE_HOME request, then fallbacks, then a "Press Home now" check |
| Back never leaves the launcher | Done | Root BackHandler (AppRoot.kt:109) plus layered handlers (LCH-13) | Fix the 2 dead ends (P1-14) |
| Screen stays on, dims at night | Partly | FLAG_KEEP_SCREEN_ON always set; frozen brightness; nothing dims with idle off (LCH-03, LCH-12) | §4 #3 |
| System bars fit the palette | No | `enableEdgeToEdge()` defaults, called once; uiMode in configChanges (LCH-04) | Set `isAppearanceLightStatusBars` from `palette.isLight`; hide the bars on the ambient and ringing screens |
| Reclaims the screen after another app | No | Only the app's own window keeps the screen on (LCH-06) | On ACTION_SCREEN_OFF, bring MainActivity forward in idle. No default "after N minutes" timer. |
| App drawer | Basic | No search, no live updates, no App info (LCH-09, low) | Reload on ON_RESUME; filter above about 20 apps; no Uninstall |
| Burn-in on static marks | Minor | The fault mark and mic dot do not drift (AmbientScreen.kt:75, :108, :118) | Drift them with the clock block |
| Portrait or narrow window | Untested | Fixed 96 + 352 dp columns (LCH-07, low) | One portrait Roborazzi case; a header-row fallback below 900 dp |

*Since 2026-11-25 (owner's decision):* the in-app idle clock and its countdown are gone. Idling is Android's screen timeout and then the app's own screen saver (`ClockDream`, the same clock, dimmed through its own window); the dashboard keeps the screen on only while talking or ringing. The dashboard shows over Android's lock screen; Settings, Apps, setup and other apps need Android's unlock (`LockPolicy`), and the app's PIN remains only for a tablet without a screen lock. Coming back after the screen saver, the lock screen or another app lands on the dashboard. See TESTING.md, "Screen saver" and "Lock screen".

---

## 6. States and feedback matrix

✔ present · ◐ partial or misleading · ✘ missing · — not applicable. The **bold ✘ and ◐** are gaps that matter for the household.

| Flow | Loading / pending | Success | Error | Empty | Offline / unreachable |
|---|---|---|---|---|---|
| Room on/off (card) | **✘** waits for the report (SF-06) | ✔ fill, Switch, words (31) | **◐** top-centre snackbar, no name, no Retry (SF-03) | ✔ "No lights yet" via 17 | ✔ "Unavailable" and a fault line with Fix (10) |
| Room or light brightness | ✔ held value (Phase 1) | ◐ status differs from bar during hold (SF-05) | **✘** silent revert after 2.5 s (SF-01) | — | ✔ bar hidden when unavailable |
| Light row (panel) on/off | **✘** (SF-06) | ✔ Switch and "35%" (04) | **◐** snackbar only | — | ◐ every row red "No signal" while Bluetooth is off (SF-10) |
| White tone | **✘** | ◐ none selected for 3200 K (P1-07) | **◐** snackbar only | — | — |
| Scenes | **✘** tick shown before success | **◐** tick stays after failure (SF-07) | **◐** snackbar, tick kept | ✔ row hidden when there are no scenes | **◐** chips live under "Lights unreachable" (10) |
| All lights off / undo | ◐ button flips at once | ✔ "Turn lights back on" (03) | **✘** failures swallowed (SF-08) | ✔ hidden when nothing is on | ✔ hidden while the link is down |
| TV strip | ✔ keys gated on `ready` | ✔ "Netflix" (32) | ◐ snackbar per key | ✔ "TV" chip when off (30) | ◐ keys gated, no reason given |
| TV remote panel | **✘** | ✔ | **◐** one queued error per press (SF-13) | — | **✘** every key live (SF-13) |
| Voice command (31 ms model) | ✔ "Listening…" (06) | ✔ answer plus effect (08) | ◐ "Didn't catch that" (09); partial failures dropped (SF-09) | — | — (on-device) |
| Voice answer (LLM) | **◐** cold 30-45 s looks like warm 4 s (SF-02) | ◐ 2 lines, cleared 4 s after speech (A11Y-01) | **◐** "took too long" cleared in 4 s | — | — |
| Typed request | ✔ | ◐ "Heard:" label for typed text (SF-12) | ◐ "Try again" opens the mic and loses the text | — | — |
| Timers, alarms, reminders | ✔ | ✔ ringing overlay (41-43) | — | ✔ (44) | **✘** a missed alarm leaves no notice (SF-11) |
| Weather line | ✘ blank until the first fetch (HomeScreen.kt:261) | ✔ (31) | ◐ only on the Health page (Health.kt:103) | ✔ hidden when no place is set | **◐** last report shown with no age stamp after failures (AppGraph.kt:160-163; observation, not ranked) |
| Casambi setup | ◐ only a "Connecting…" label (Setup.kt:197) | ✔ | **◐** wrong network reported as wrong password; not announced (SF-04, A11Y-09) | ✔ "Found N…" | ✔ Bluetooth fault and Fix |
| TV pairing | **✘** no indicator while waiting for the code (SF-14) | ✔ | ◐ the code is wiped after a typo | ✔ | ◐ |
| Room editor | — | ✔ (47) | — | ◐ blames setup when the saved network failed to load (SF-15) | ✘ no offline mark on rows |
| Home-app setup | — | ◐ Health trusts the role holder only | **✘** fails silently (LCH-10) | — | — |
| All apps | ✔ `produceState(null)` | ✔ (22-apps-all) | — | ✔ "No other apps…" (AppsScreen.kt:134) | — |

---

## 7. Recommended Tier 2 scope

Five items, in order. Phase 3 (theme roles) and Phase 4 (room in the right pane) from the critique stay next after these. Item 5 starts `LocalLightColors` for the night fix only.

| # | Redesign | Closes | M3 components and APIs | Verify |
|---|---|---|---|---|
| 1 | **Lights that respond** (critique phase 2, brought forward). A requested state for power, level and tone, kept in AppGraph. "Turning off…" in the status line. On timeout, revert and show "Didn't respond · Retry" on that card or row. One clamp at `MIN_LEVEL`. Status taken from the held value. Scene tick only on success, scenes disabled while `linkDown`. All-off through the same path, with the snapshot in AppGraph and an undo countdown. | §4 #2, #10, #12; SF-01, 05, 06, 07, 08, 09; P1-01, 04, 13; L1, L10, L11 | `Switch` (checked = requested ?: reported); `Snackbar` with `actionLabel = "Retry"` and SnackbarHost at BottomCenter above the AssistantBar; determinate `LinearProgressIndicator` for undo; `animateColorAsState` for the card fill | Unit tests with a fake driver that never reports, throws, or reports late (ScreenshotTest fake `execute`). LevelBarTest: drag to 0 holds 0.05; the scroll action steps +10%. New Roborazzi: "Turning off…", "Didn't respond", 35 with scenes disabled. Semantics test: the card stateDescription matches the bar during a hold. |
| 2 | **Launcher duties.** Home intent, ON_START reset, one idle brightness derived from (idle, night) with a night-touch cap, system-bar appearance from the palette, bars hidden on the ambient and ringing screens, ROLE_HOME request with fallbacks, a reboot test, screen-off reclaim. | §4 #1, #3, #6; LCH-01-04, 06, 10, 12, 13; WALL-5 | Not M3 components: `onNewIntent`, `RoleManager.createRequestRoleIntent(ROLE_HOME)`, `WindowInsetsControllerCompat`, `PredictiveBackHandler` in SidePanel | Robolectric: `onNewIntent(HOME)` closes a room panel and resets idle; flipping `nightOverride` while idle changes the brightness. A "Reboot test" and "Home key" checklist in TESTING.md, run on the Fire tablet in both OS dark modes. |
| 3 | **A layout that survives larger text and stays put.** A measure-and-fall-back room card, 2 columns plus scroll for 5 or more rooms, the bar handle mapped into the inset range, `AssistantBar heightIn` with "Show all", fixed slots for the fault line (left column), the TV strip and "All lights off". | §4 #5, #7; A11Y-02; P1-05, 06; LCH-05; WALL-6, 8; IA-08 | `LazyVerticalGrid` for 5 or more rooms; `TextButton("Show all")` opening the existing SidePanel; disabled `FilledTonalButton` for "All lights off" when nothing is on | Roborazzi at fontScale 1.3 and 2.0 for 02, 04, 08 and 31, asserting that − / + on each lit card are displayed. A 6-room case. Assert that the room grid bounds are equal in 31, 34 and 36, and that the TV strip y is equal in 06 and 08. |
| 4 | **Semantics and focus pass.** Mic name; `SectionTitle` headings; SidePanel `paneTitle`, traversal group and focus moved to "Done" (back to › on close); focus disabled under overlays; touch-blockers through `pointerInput`; a shared `focusRing`; setup errors as live regions on their fields; chip roles; recommended timeouts on the answer, notice and undo; hardware digits on the PIN pad. | §4 #9; A11Y-01, 03, 04, 06, 07, 08, 09, 11; P1-08 | `OutlinedTextField(label, isError, supportingText)`; `Slider` with `contentDescription` and `inactiveTrackColor = Outline`; `selectableGroup()`; `LocalAccessibilityManager.calculateRecommendedTimeoutMillis` | Compose semantics tests: the mic `hasContentDescription`; `isHeading()` count on every Settings page; `paneTitle` present while a panel is open; no `isFocusable()` node under the panel (keyboard only; this is not TalkBack evidence); Problem() has a liveRegion. One Robolectric screenshot after Tab. A TalkBack walk-through on the device for the panel and the alarm. |
| 5 | **Night and voice status readable across the room.** The night light switch and bulb disc use the bar's roles, through the first slice of `LocalLightColors` (replacing `Palettes.levelBar` and `lightSwitchColors`). 4 dp night edge plus a lit area that does not depend on the level. Idle "On:" and alarm lines at displaySmall. A "Getting ready… about 40 s" state for a cold model load, and timeouts shown as notices. Light-row track rim and `checkedBorderColor`. | §4 #4, #11; SF-02; LCH-08; P1-02, 03, 09 (part); A11Y-05; WALL-4, 7 | `Switch` colours from `LocalLightColors`; `LinearProgressIndicator` (indeterminate, then determinate when the load reports progress); typography displaySmall | PaletteTest, extended to: switch thumb against track, border against raised at 3:1 or more, rim against raised and card at 3:1 or more, all in 4 palettes. The night edge width asserted, not just its colour pair (it already passes 5.22:1). New Roborazzi: night roomPanel, idle "On:" at 40 sp, cold-load state. On the device: a check from 3 m. |

---

## 8. Appendix

### A. WCAG 2.2 AA conformance (kept)

| ID | Finding | Sev | Status | Verdict | Used in |
|---|---|---|---|---|---|
| A11Y-01 | Answers clear 4 s after speech (12 s typed), cut to 2 lines, timer not adjustable | Medium | new (WALL-6 was about size) | adjusted | §3 2.2.1, §7 #4 |
| A11Y-02 | Larger text clips card controls, the answer bar and the status | High | new | confirmed (+ the hint line overflows at 1.0) | §4 #5, §7 #3 |
| A11Y-03 | Keyboard focus reaches controls under panels and the overlay; no pane semantics; blockers merge text into disabled nodes | Medium | still-open (WALL-12) | adjusted | §4 #9, §7 #4 |
| A11Y-04 | PIN pad takes no typed digits; faint empty dots; forgotten PIN wipes setup | Low | new | adjusted | §3 2.1.1, 1.4.11 |
| A11Y-05 | Tracks at 1.12-1.24:1 against their row; the Settings Slider at 1.15-1.31:1 | Low | regressed by Phase 1 (light row only) | adjusted | §2, §3, §7 #5 |
| A11Y-06 | Focus shown only by a 10% layer (1.04:1 on amber) | Medium | new | confirmed | §3 2.4.7, §7 #4 |
| A11Y-07 | Unnamed mic, unlabelled field and slider, chips announced as radios, status read twice | Medium | still-open (WALL-12) | adjusted | §4 #9 |
| A11Y-08 | No headings anywhere | Medium | new | confirmed | §4 #9 |
| A11Y-09 | Setup errors not announced; TV code cleared after a typo | Medium | new | adjusted (the real failure is 4.1.3) | §3 4.1.3, §7 #4 |
| A11Y-10 | Scenes and lights beyond the visible area need a swipe; the cues cannot be tapped | Low | new | adjusted (not 2.5.7) | §3 2.5.1 |
| A11Y-11 | Idle timeout discards Settings drafts; IME typing does not count as activity | Low | new | confirmed | §3 2.2.1 |
| A11Y-12 | Off cards and light-row step buttons have near-invisible edges | Low | still-open (WALL-11) | confirmed | Phase 3 |

### B. Material 3 delta after Phase 1 (kept)

| ID | Finding | Sev | Status | Verdict | Used in |
|---|---|---|---|---|---|
| P1-01 | Switch shows on/off only after the report; failures shown at top centre | High | still-open (L1) | adjusted (4.1.3 not failed) | §4 #2 |
| P1-02 | Night light-row Switch and bulb disc become cream pills | Medium | new | adjusted (+ border needed) | §4 #11 |
| P1-03 | Checked track on a panel row has no edge by day | Low | new | adjusted | §7 #5 |
| P1-04 | Card status reads the reported level while the bar shows the held one; 0% held as 0, 5% sent | Medium | new | adjusted | §4 #10 |
| P1-05 | Switch crowds the status line; 3 columns leave about 34 dp | Medium | new | confirmed (recommendation replaced) | §4 #5 |
| P1-06 | 3-column bar clips its value; levels near the ends collapse | Medium | still-open (WALL-8) | adjusted | §4 #5 |
| P1-07 | Four tone chips per light; inverse "Warm ✓"; about 2.5 lights per screen | Medium | still-open (M3-05) | confirmed | Phase 3/4 |
| P1-08 | Panel covers its card with a 60% scrim; no pane semantics | Medium | still-open (M3-07) | adjusted | §4 #9, Phase 4 |
| P1-09 | Theme roles still collapsed; Phase 1 added two more colour sources | Medium | still-open (M3-02) | confirmed | §7 #5, Phase 3 |
| P1-11 | Handle stays inside the track and widens on drag | Low | new | adjusted | §2 |
| P1-12 | Bulb icon in both thumb states removes the size cue | Low | new | confirmed | §2 |
| P1-13 | TalkBack steps 5%, not 10%, and can set 0% | Low | new | adjusted (not 3.2.4; steps = 9) | §4 #10 |
| P1-14 | Back is layered, with two dead ends left | Low | fixed by Phase 1 (residuals) | adjusted | §2 |
| P1-15 | Fixed: one polarity, room switch, light-row switches, lit-only dimming | Low | fixed by Phase 1 | confirmed | §2 |

### C. Launcher and wall-tablet ergonomics (kept)

| ID | Finding | Sev | Status | Verdict | Used in |
|---|---|---|---|---|---|
| LCH-01 | Home does not return to the dashboard; the idle clock appears after other apps | High | new | confirmed | §4 #1 |
| LCH-02 | Reboot into user 10 or before first unlock is untested | High | new | confirmed | §4 #6 |
| LCH-03 | Idle brightness frozen at the value set when idle began | High | new | confirmed | §4 #3 |
| LCH-04 | System-bar icons follow the OS mode; the idle clock keeps the status bar | Medium | new | confirmed | §5 |
| LCH-05 | Layout shifts with a fault or the TV strip; the top-right corner changes action | Medium | new | adjusted (30 shows "TV") | §4 #7 |
| LCH-06 | A third-party app left open ends the wall display | Medium | new | adjusted (no default timer) | §5 |
| LCH-07 | No portrait or narrow layout, untested | Low | new | adjusted | §5 |
| LCH-08 | On/off and status legible only up close at night and from 2-3 m | Medium | still-open (WALL-4, WALL-7) | confirmed | §4 #11 |
| LCH-09 | App drawer: no search, App info or live updates | Low | new | adjusted | §5 |
| LCH-10 | "Choose home app" can fail silently; Health is blind to a Fire override | Medium | new | confirmed | §5 |
| LCH-11 | On lit day cards the fill is the card's own colour (1.00:1) | Low | new | adjusted (by design; check on the device) | — |
| LCH-12 | Keep-screen-on has no off hours; with idle off nothing dims | Low | new | confirmed | §4 #3 |
| LCH-13 | Back layered (fixed); no predictive-back preview | Low | fixed by Phase 1 | confirmed | §5 |

### D. Interaction states, latency and feedback (kept)

| ID | Finding | Sev | Status | Verdict | Used in |
|---|---|---|---|---|---|
| SF-01 | Brightness with no matching report reverts silently after 2.5 s; drag to 0 snaps back | Medium | still-open (#2) | adjusted | §4 #10, §7 #1 |
| SF-02 | A cold model load looks like a 4 s answer | High | new | adjusted (no pre-warm) | §4 #4 |
| SF-03 | All touch failures go to one top-centre snackbar with no action or name | High | still-open (#2, WALL-9) | confirmed | §4 #2 |
| SF-04 | Same-named networks: list re-sorts; wrong network reported as wrong password | Medium | new | adjusted | §3 3.3.3 |
| SF-05 | Lit card bar and status disagree during the hold | Low | regressed by Phase 1 | adjusted | §4 #10 |
| SF-06 | On/off, light switch and tone still wait for the report | Medium | still-open (#2) | adjusted | §4 #2 |
| SF-07 | Scene tick shown before the lights change and kept on failure | Medium | new | confirmed | §4 #12 |
| SF-08 | All-off and undo swallow failures; snapshot lost when leaving Home | Medium | still-open (L10) | confirmed | §4 #12 |
| SF-09 | Voice drops errors on partial success; success means written, not changed | Low | new | adjusted | §7 #1 |
| SF-10 | Bluetooth off shows every row as red "No signal" | Low | new | adjusted | §6 |
| SF-11 | A missed alarm leaves no trace; Stop ends everything ringing | Medium | new | confirmed | §4 #8 |
| SF-12 | "Try again" after a typed failure opens the mic and loses the text | Low | new | adjusted | §3 3.3.7 |
| SF-13 | TV remote has no connection state; every key stays live | Medium | new | confirmed | §6 |
| SF-14 | TV pairing gives no progress and wipes a wrong code | Low | new | confirmed | §6 |
| SF-15 | Room editor's empty state blames setup when the network failed to load | Low | new | confirmed | §6 |

### E. Refuted and corrected claims (do not raise again)

| Claim | Why |
|---|---|
| **P1-10:** show a disabled Switch on unreachable rooms and lights instead of removing it | Refuted. A disabled Switch still shows on or off, but the real state is unknown. The three variants map to three different states. |
| TalkBack reads and activates the Home cards under an open panel (A11Y-03, P1-08) | Most likely false. Compose drops nodes covered by a full-screen sibling with semantics. Only keyboard and D-pad focus reach them. Check with TalkBack on the device. |
| The answer is visible for only 4 s (A11Y-01) | It stays up while it is spoken, then for 4 s more: about 10 s for two sentences. |
| A picture unlock or volume-key reset for the PIN (A11Y-04) | Would defeat the lock's purpose of keeping children out. |
| Swiping the scene row fails 2.5.7 (A11Y-10) | Scrolling a platform scroll container is not a dragging movement, and assistive tech can scroll it. |
| "No hint where the Casambi password comes from" (A11Y-09) | The label says "(from the Casambi app)". |
| Touch failures are not announced, so 4.1.3 fails (P1-01) | The SnackbarHost is a polite live region (unverified). The problem is where the message appears. |
| Night thumb against row, 1.09:1 (P1-02) | Wrong pair. The thumb sits on the track, at 9.59:1. |
| `steps = 18` gives about 10% steps (P1-13) | It gives 19 intervals of 5%. Use `steps = 9` over 0..1. |
| Smaller handle end margin (P1-06) | Would clip the 48 dp handle in the 20 dp rounded ends. |
| Switch into the header row on 3-column cards (P1-05) | Would leave the room name about 34 dp wide. |
| Warm up the model on every listen, or keep it loaded while the screen is awake (SF-02) | 2.5-2.9 GB, with swap and app kills measured (AppGraph.kt:100-101). |
| A default "return after N minutes in another app" timer (LCH-06) | Would pull people out of recipe and reading apps. Screen-off reclaim covers the abandoned case. |
| Android 16 forces rotation (LCH-07) | The app never locked orientation. |
| Uninstall in the app drawer's long-press (LCH-09) | Invites accidents on a shared panel. |
| A brighter amber fill on lit day cards (LCH-11) | FFD27A against F2B950 is 1.25:1 and adds a fifth amber. Widen the dark inset if a check on the device shows it misreads. |
| A second tap resends the same SetPower, which is a defect (SF-06) | It is idempotent and harmless. |
| The "one light out of mesh range" example for SF-09 | It never throws, so the proposed partial-result fix would not catch it. |
