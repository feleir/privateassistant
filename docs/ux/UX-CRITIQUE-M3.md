# UX critique: lights and Material Design 3

Multi-agent review, 24 Nov 2026. Four lenses (M3 conformance, everyday lights tasks, wall-tablet ergonomics and accessibility, navigation and setup) each critiqued the app. A verifier then checked every finding against the renders in `docs/ux/proposed/` and the code. This report merges the findings that held up. Refuted findings are listed in the appendix so they are not raised again.

Conventions:
- Screenshot numbers refer to `docs/ux/proposed/NN-*.png`. The renders are 1920x1200 px, which is the same 1280x800 dp as the 2560x1600 tablet.
- Code references are relative to `app/src/main/kotlin/dev/privateassistant/app/ui/` unless another path is given.
- "(from knowledge, unverified)" marks an M3 claim whose m3.material.io page could not be fetched, because those pages render with JavaScript.
- The Compose Material3 version is a fact: Gradle resolves `material3-android` **1.4.0** (BOM 2025.10.01). Its classes include `SegmentedButton`, `Switch`, `Slider`, `ListItem`, `Card`, `NavigationRail`, `WideNavigationRail` and `Snackbar`. It has **no side sheet** and **no `ButtonGroup`/`ToggleButton`** (the Expressive components). This was checked against the AAR in the Gradle cache.

---

## 1. Verdict

1. The lights are hard to use because **nothing on screen shows how to work them, and nothing responds straight away**. The room switch is an invisible whole-card gesture. A light's switch is just the word "On". The brightness bar has no handle and ignores taps. Every touch waits for the Bluetooth round trip.
2. **The brightness bar reverses its meaning.** On a lit daytime card the *dark* part is the level (31: Kitchen at 80% looks mostly dark). In the room panel and at night the *bright* part is the level (04, 36).
3. **The room panel gives less control than the card.** It has no room switch, room brightness or room tone, and no way to set colour by touch. It hides the card it is changing, and the system Back gesture does not close it.
4. **The app uses Compose Material3 as a toolkit, not as a design system.** Every lights control is hand-built. Theme.kt collapses five container roles into one tone and sets `primary` to the text colour. Amber lives outside `MaterialTheme`.
5. **Distance to M3 is moderate, not a rewrite.** The layout (rail, reading pane, action pane), the 16 sp/56 dp floors and the one-meaning-per-colour rule all fit M3. About five shippable steps would close the gap. Two deliberate departures should stay: the relative-drag bar and the whole-card toggle.

---

## 2. Top 10 issues (merged, ranked by user impact)

| # | Issue | Sev | Evidence | M3 reference | Fix |
|---|---|---|---|---|---|
| 1 | **The brightness bar reverses its meaning and has no handle.** On a lit day card the level is a dark fill on a pale amber track. In the panel and at night the level is a bright fill on a dark track. A tap does nothing. *(M3-03, L3, WALL-1, WALL-2)* | High | 31 (Kitchen 80% is about 80% dark brown, with no number), 04 (amber on dark), 36 (warm on dark). HomeScreen.kt:509-516, :619. Components.kt:69-140 (drag only, no thumb). HomeScreen.kt:504 swallows taps. | Compose Slider anatomy: track, thumb, value label, stop indicator, custom `thumb`/`track` slots ([fetched](https://developer.android.com/develop/ui/compose/components/slider)) | Use one rule everywhere: **the level is the luminous fill on a dark track.** On amber day cards, set a dark `onLight` inset pill with an amber fill (9.2:1 each way, computed). Draw a handle the full height of the bar at the fill edge. It grows and shows the % while dragging. Add a stop dot at 100%. Acknowledge a tap by stepping 10% toward it. **Keep the relative drag:** a stock `Slider` jumps to the touch point, which UX.md:30 and Components.kt:69-77 rule out. Add a PaletteTest check that fill vs track is at least 3:1. |
| 2 | **Nothing changes on screen until the lights report back.** Cards and ± wait for the BLE round trip. After a drag the bar snaps back. Quick ± taps resend the same value. A failure appears as a generic snackbar at the top centre, away from the card. *(L1, WALL-9, M3-10)* | High | AppGraph.kt:180-188 `act()` only launches `home.execute`. CasambiClient.kt:343-363 sends without updating local state. Components.kt:99-100 and :121-124 (the drag value is dropped on release). HomeScreen.kt:508/523/618/620 compute ± from the reported level. AppRoot.kt:106/:167 put the SnackbarHost at TopCenter. | Snackbar with action and duration ([fetched](https://developer.android.com/develop/ui/compose/components/snackbar)); M3 interaction states (from knowledge, unverified) | Keep a per-device **requested state** in AppGraph and render it at once. The driver's report confirms or corrects it. Compute ± from requested-or-reported. Hold the drag value until it is confirmed or about 2 s pass. Show "Turning off…" in the status line while waiting. On failure, revert that card, show "Didn't respond" on it, and show a Snackbar with **Retry** at BottomCenter above the assistant bar. Fade the card fill with `animateColorAsState` (about 200 ms). |
| 3 | **A room's on/off has no visible control.** The whole card is the switch, and the only drawn button (›) opens the room. The one hint disappears for the whole household after the first tap. *(M3-01, L9)* | High | 38 shows "Tap the card to turn off". 31 and 03 show no hint. HomeScreen.kt:201 `showHint = settings.roomTaps < 1`, :446-458 `combinedClickable(role = Role.Switch)`, :486-487. UX.md:43 still says the card "says so". | M3 Switch ([Compose](https://developer.android.com/develop/ui/compose/components/switch); guideline from knowledge, unverified) | **Keep the whole card as the toggle target** (UX.md:30, :101). Replace the status bulb with a large M3 `Switch` (thumb icon = bulb, `onCheckedChange = null`, so the card still handles the tap). Use the amber role when checked. It then reads "(●) On · 80%" and shows both state and effect without a hint. Keep "Tap to turn on" permanently on off cards in secondary text, which fills the empty space in 31. |
| 4 | **In the room panel, a light's switch is only the word "On"/"Off".** An off light keeps an active bar and +, and the list is cut off with no "More below" cue. *(M3-04, WALL-3, L8)* | High | 04, 25: "Floor Lamp … On", "Dining Pendant … Off", the last cut off at the bottom. HomeScreen.kt:596 `toggleable(Role.Switch)` draws only text (:610-614). :618 '−' is `enabled = on`, but :619-620 (bar, +) are not. :547 `verticalScroll` without ScrollCue. Routines already does this right: RoutinesScreen.kt:98-101, rendered in 40. | Compose Switch; M3 Lists with trailing switch (from knowledge, unverified) | Make each light a `ListItem`: leading bulb, headline name, supporting "35% · Warm" or "No signal", and a trailing `Switch` in an 88x56 dp toggle target, copied from RoutinesScreen.kt:98-101. Hide the bar and tone controls while the light is off. Add ScrollCue. |
| 5 | **System Back never closes a panel, a sub-view or a wizard step.** It only switches to Home. On Home with a room panel open it does nothing. *(IA-01)* | High | AppRoot.kt:108 `BackHandler(enabled = true) { screen = HOME }` is the only BackHandler in the app (grep). SidePanel Components.kt:189-214, AppsScreen views :83-122, Onboarding.kt:47-131. | [Android navigation principles](https://developer.android.com/guide/navigation/principles); M3 side sheet dismiss on back (from knowledge, unverified) | Make Back layered: SidePanel `BackHandler { onClose() }` (or `PredictiveBackHandler`), Apps `view != FAVOURITES`, Rename cancel, wizard `step--`. Enable the AppRoot "go Home" handler only when `screen != HOME`. |
| 6 | **The room panel gives less control than the card: no room switch, brightness or tone, and colour only by voice.** It covers the card it changes. Its scrim is heavy. *(IA-03, L5, M3-07, L2, L8)* | Medium | 04: the Living Room panel hides the Living Room card. It has a Warm/Neutral/Cool/Daylight row for every light and no room row. HomeScreen.kt:531-561, :623-631 (tone only within 300 K, so 3200 K selects nothing). `Room.send` is used only for power and level (:458, :508, :512, :523). No `Capability.COLOR` in ui/, although CasambiController.kt:391/:425 support it. Scrim is 60% at Components.kt:192. | Supporting/detail pane ([canonical layouts](https://developer.android.com/develop/ui/compose/layouts/adaptive/canonical-layouts)); [Segmented buttons](https://developer.android.com/develop/ui/compose/components/segmented-button) (not fetched) | Add a room header to the open room: the room switch, the same brightness bar, and a room-wide tone `SingleChoiceSegmentedButtonRow` sent with `Room.send(SetColorTemp)`. Add colour swatches only when the room has COLOR lights and the fittings report RGB. Per light, select the nearest tone. Show the room in the right pane instead of over it (§3). |
| 7 | **On a partly lit room, − / + and drag also turn on the lights that were off.** *(L6)* | Medium | Rooms.kt:21 averages `lit` only. Rooms.kt:36-39 sends to the group or every light. CasambiController.kt:414 → `setLevel` lights an off unit. 46 shows "1 of 2 on". | n/a (logic) | Send SetLevel only to the lit lights (`litTargets`). Use the group command only when every light is lit. |
| 8 | **Scenes: the tick goes stale, the chips stay live while the lights are unreachable, and the scene and tone chips share one "radio chip" component with navigation and actions.** *(L11, M3-05)* | Medium | AppGraph.kt:181 is the only place `activeScene` is cleared (apart from all-off). 02 shows "Movie Night ✓" after outside changes. 35 shows enabled chips under "Lights unreachable". The ChoiceChip at Components.kt:285-318 is used for tone, scenes, editor tabs and "+ Add room ✓" (48). | [Chips](https://developer.android.com/develop/ui/compose/components/chip), [Segmented buttons](https://developer.android.com/develop/ui/compose/components/segmented-button) (not fetched) | Clear `activeScene` on any light change the app did not cause, and on voice or routine light commands. Disable scenes while `linkDown` (HomeScreen.kt:125 already computes it). Split ChoiceChip by meaning: segmented buttons for tone, tonal buttons with a check for scenes, `Button` for actions, list rows for navigation. |
| 9 | **The theme's colour roles are collapsed and amber is outside `MaterialTheme`.** The result is white or black slab buttons, three different "selected" marks, mixed shapes, and stock components with no secondary emphasis. *(M3-02, WALL-10, M3-08, M3-09, L14, WALL-11)* | Medium | Theme.kt:67-97 (`primary = text`; primaryContainer, secondaryContainer, surfaceVariant, surfaceContainerHigh and surfaceContainerHighest all `raised`; `onSurfaceVariant = text`). Theme.kt:27-56 (`Ink`), :124 (no `shapes`). 03 and 23: white or black "Details", "Stop", "Play/pause" (HomeScreen.kt:686 hard-codes `Ink.Text`). 27: rail underline vs settings bar vs inverse chip. Off cards are 1.12:1 against the page (31). | [Compose Material 3 theming](https://developer.android.com/develop/ui/compose/designsystems/material3); custom colours (from knowledge, unverified) | Do **not** make amber the primary colour, which would repeat "amber meant everything" (UX.md:32). Add an extended `LightColors` role group provided through a CompositionLocal. Give the neutral scheme real tonal steps. Use `FilledTonalButton` for everyday buttons. Pass `Shapes`. See §4. |
| 10 | **Room editing is split between two places, opens the wrong room, and uses chips as tabs.** Moves apply silently, and a room can disappear from Home. *(IA-02, L7, IA-09, M3-06, L4, L13)* | Medium | HomeScreen.kt:215 passes no room. RoomEditor.kt:69 `names.first()`. The picture is set only in the panel (28), everything else only in Settings (47). RoomEditor.kt:73-77 puts rooms, "Hidden from Home" and "Add room" in one chip row. 48 shows "+ Add room ✓". 47 vs 48: the Bedroom chip vanishes after its last light moves. RoomEditor.kt:183-186 makes a card in one tap. | [List-detail](https://developer.android.com/develop/ui/compose/layouts/adaptive/list-detail) (not fetched); Snackbar Undo (fetched) | Open the editor on the room you came from. Put the picture chooser in the editor. Show rooms as a vertical list, make "Add room" a `Button`, and keep "Hidden from Home" a per-light attribute (it holds light ids, RoomEditor.kt:82-88). Show "Bedroom has no lights left and is no longer on Home · Undo". Label the one-tap choices ("Kitchen Island · in Kitchen · Make a card"). |

Next in line (full detail in the appendix): voice answer smaller than "Listening…" and shifting the grid by 40 dp (WALL-6); a fault's "Details" opening the Casambi setup page instead of the silent light's room (IA-10); night touch restoring full system brightness (WALL-5); 5-6 rooms switching to 3 cramped columns (WALL-8); TV power as a chip among the scenes (IA-08).

---

## 3. Lights redesign proposal

### Principles to keep (and why)

| Keep | Why |
|---|---|
| The whole room card toggles the room (now with a visible Switch) | It is the most frequent action and the target is large from across a room. The reviewers settled this (UX.md "Where reviewers disagreed"). |
| Solid amber lit cards by day, warm-edged dark cards at night | Measured as readable across a room and without colour vision (UX.md:100). Night keeps the room dark. |
| Relative-drag brightness, no tap-to-jump, 56 dp − / + | Guards against wet thumbs, children and tremor (UX.md:30, :156, :168; Components.kt:69-77). Brightness is never drag-only. |
| One meaning per colour: amber = a light is on, and nothing else | Fixes a measured first-round failure (UX.md:32, :55). |
| Words, not glyphs ("Done", "Off", "No signal") | A household rule (UX.md:101; Components.kt:146). |
| Two panes on Home: reading on the left, acting on the right; no scroll up to six rooms | It works when glanced at (01, 31). |
| "All lights off" turning into "Turn lights back on" in place | The undo sits exactly where the mistaken tap was made (03). |
| 16 sp / 56 dp floors and the enlarged type scale | Needed for reading across the kitchen. M3-11 was refuted. |

### Target interaction, expressed in M3 components

| Task | Today | Target | M3 component (in 1.4.0) |
|---|---|---|---|
| Switch a room | Invisible whole-card tap | Whole card tap, **and** a visible Switch in the status line: "(●) On · 80%" | `Switch` with a thumb icon, `onCheckedChange = null`, inside a toggleable card (`Surface(checked, onCheckedChange)` or the existing Box) |
| Dim a room | Bar reversed by day, no handle | Dark inset track, amber fill, handle, value while dragging, ± 56 dp | Custom `LevelBar` that copies the Slider's anatomy and colour roles; `FilledTonalIconButton` for ± |
| Partly lit room | ± lights the off lights | ± affects only the lit lights. Status "1 of 2 on · 80%". Optional small dots, one per light | logic (Rooms.kt) |
| Open a room | 600 dp modal over the cards, 60% scrim | A room **detail pane that replaces the room grid in the right pane**. The clock stays. No scrim. Back or "Done" returns. | Custom pane (there is no side sheet in 1.4.0), `paneTitle` semantics, `BackHandler` |
| Room-wide control | Missing | Header row: room Switch, room bar, room tone | `ListItem` + `Switch`, `LevelBar`, `SingleChoiceSegmentedButtonRow` |
| Single light on/off | Word "On" | Trailing Switch on each light row | `ListItem` + `Switch` (pattern from RoutinesScreen.kt:98-101) |
| Single light dim | Always shown, even when off | Shown only when lit, as the row's second line | `LevelBar` |
| White tone | 4 chips per light, often none selected | Room-level segmented row. Per light, a compact "Warm ▾" button that opens a menu, with the nearest preset selected | `SingleChoiceSegmentedButtonRow`, `DropdownMenu` |
| Colour | Voice only | Only if a light reports RGB: a row of 6 labelled swatches plus "Other colour…", and the current colour shown as a dot by the light's name | `FilledTonalIconToggleButton`-style round swatches with text for TalkBack; a dialog for "Other" |
| Scenes | Radio chips, stale tick | Tonal buttons. The active one has a check. Cleared on outside change. Disabled when unreachable | `FilledTonalButton` with a leading check (move to Expressive `ToggleButton` when on material3 1.5, from knowledge, unverified) |
| All off / undo | In place, 20 s, no countdown, silent failure | In place, with a shrinking progress line under the label. Restores the scene tick. Failures appear on cards | `Button` + determinate `LinearProgressIndicator` |
| Pending / failed | Nothing | "Turning on…" in the status line. "Didn't respond" on the card plus a Snackbar with Retry at the bottom | `Snackbar` with `actionLabel` |
| Edit a room | Settings → first room | "Edit room" in the detail header opens the editor **on this room**, and returns to it | `TextButton` in the header |

### Wireframe: Home, 1280x800 dp (2560x1600 px), lights on, day

```
+--------+------------------------------+---------------------------------------------------------------------+
| ( H )  | 16:36                        | [Movie Night ✓] [Dinner] [Relax]                    [⏻ All lights off] |
|  Home  | Tuesday 24 November          | +-------------------------------+  +-------------------------------+ |
|  ----  |                              | | [▣] Kitchen               [ › ] |  | [▣] Living Room           [ › ] | |
|        | 12° Partly cloudy · Rain 30% | |     (●━━) On · 80%            |  |     (●━━) 2 of 3 on · 48%     | |
| ( A )  |     · 7–14°               ›  | |                               |  |                               | |
|  Apps  |                              | | [ − ] [▓▓▓▓▓▓▓▓▓▓▓▓┃░░░] [ + ] |  | [ − ] [▓▓▓▓▓▓┃░░░░░░░░░] [ + ] | |
|        | [o] Alarm 7:00 tomorrow        | +-------------------------------+  +-------------------------------+ |
|        | [=] Shopping · 4 items  [Add] | +-------------------------------+  +-------------------------------+ |
|        |                              | | [▣] Bedroom               [ › ] |  | [▣] Hall                  [ › ] | |
|        |                              | |     (━━○) Off                 |  |     (━━○) Off                 | |
|        |                              | |                               |  |                               | |
|        |                              | |     Tap to turn on            |  |     Tap to turn on            | |
|        |                              | +-------------------------------+  +-------------------------------+ |
| ( S )  |                              | Living room TV · Netflix     [▶ Play/pause] [Vol −] [Vol +] [More]   |
|Settings|                              |                                                                     |
+--------+------------------------------+---------------------------------------------------------------------+
| (mic)  Say "Hey computer"                                                         ● Mic on      [Type]     |
+-------------------------------------------------------------------------------------------------------------+
 80 dp      352 dp                          784 dp (2 columns up to 6 rooms; scroll + "More below" beyond)

 Lit day card: amber container; the bar is a dark onLight pill with an amber fill ▓ and a full-height handle ┃.
 (●━━) is an M3 Switch: it is the card's state, and tapping anywhere on the card toggles it.
 Settings sits at the foot of the M3 NavigationRail, apart from the daily destinations.
```

### Wireframe: an open room (detail replaces the grid in the right pane)

```
+--------+------------------------------+---------------------------------------------------------------------+
| ( H )  | 16:36                        | ‹ Rooms    [▣] Living Room                       [Edit room] [Done] |
|  Home  | Tuesday 24 November          | ------------------------------------------------------------------- |
|  ----  |                              | Whole room  (●━━) 2 of 3 on    [ − ] [▓▓▓▓▓▓┃░░░░░░░ 48%] [ + ]      |
|        | 12° Partly cloudy · …     ›  | White tone  [  Warm ✓  |  Neutral  |   Cool   |  Daylight  ]         |
| ( A )  |                              | Colour      (◯ Red)(◯ Amber)(◯ Green)(◯ Blue)(◯ Pink)  [Other…]    |
|  Apps  | ⚠ No signal from Wardrobe.   | ------------------------------------------------------------------- |
|        |   Check the wall switch.     | LIGHTS                                                              |
|        |                    [Show]    | [ * ] Floor Lamp        35% · [Warm ▾]                       (●━━)   |
|        |                              |      [ − ] [▓▓▓▓▓┃░░░░░░░░░░░░░░░░░░░░░] [ + ]                     |
|        |                              | [ * ] Sofa Spots  ● red  60% · Colour                         (●━━)   |
|        |                              |      [ − ] [▓▓▓▓▓▓▓▓▓▓┃░░░░░░░░░░░░░░░░] [ + ]                     |
|        |                              | [○ ] Dining Pendant     Off                                 (━━○)   |
| ( S )  |                              | [⚠ ] Wall Washer        No signal · check its wall switch     —    |
|Settings|                              |                              ▼ More below                           |
+--------+------------------------------+---------------------------------------------------------------------+
| (mic)  Say "Hey computer"                                                         ● Mic on      [Type]     |
+-------------------------------------------------------------------------------------------------------------+

 No scrim and no covered card: the room's own controls are the header. Back, "Done" and "‹ Rooms" all close it.
 Lit light rows are about 128 dp (two lines). Off and unreachable rows are 72 dp. So about 4 lights fit without scrolling (today about 2.5).
 The colour row appears only when the room has RGB-capable lights. Tone rows appear only for tunable lights.
 The left fault line's action is "Show", which opens the affected room (IA-10), not Settings → Lights.
```

### Room editor (Settings → Rooms)

```
Settings list  | Rooms                                             | Reading Corner                [Rename] [Delete room]
  Status       | +-----------------------------------------------+ | Shown on Home                              (●━━)
  Routines     | | [▣] Kitchen          2 lights · on Home       | | [◐] Picture  [sofa][bed][desk][lamp]…
  Lights ▸     | | [▣] Reading Corner   2 lights · on Home  ◀    | | LIGHTS IN THIS ROOM
    Rooms      | | [▣] Living Room      3 lights · on Home       | | [☑] Floor Lamp      In Reading Corner   [Blink]
  …            | | [▣] Hall             1 light  · hidden        | | [☑] Bedside Lamp    In Reading Corner   [Blink]
               | +-----------------------------------------------+ | OTHER LIGHTS
               | [ + Add room ]                                    | [☐] Wardrobe        In Bedroom (its last light) [Blink]
```

- A vertical room list with the detail beside it, inside the Settings detail area. Settings already shows its own list, so this is not a third nested pane level. If the width is too tight, use a list then drill-in.
- "Add room" is a `Button` that opens a name dialog and saves the room at once (today the name-only room is held in `remember` only, RoomEditor.kt:66).
- Hidden from Home stays per light: a "Hidden from Home" supporting line plus a per-light toggle. The room-level "Shown on Home" switch is separate.
- Moving a room's last light warns inline ("its last light"). Afterwards a Snackbar says "Bedroom is no longer on Home · Undo".
- "Blink" identifies the fitting (L13). "Other lights" always sorts last (Rooms.kt:53-54).

---

## 4. Theme migration

**Recommendation: a fixed (static) colour scheme per palette, not dynamic colour.** The amber, blue, green and red meanings must not move with a wallpaper. Every palette's contrast is checked in `PaletteTest`, which cannot cover dynamic colour. The household picks Midnight, Dusk or Paper, and Night is forced from 22:00 to 07:00. Record this in UX.md as a deliberate departure from M3's default. Optionally seed each palette's tonal steps from Material Theme Builder, then pin the hex values and test them.

### Colour roles: today vs target (Midnight shown; repeat for Dusk, Paper, Night)

| M3 role | Today (Theme.kt:67-97) | Target | Notes |
|---|---|---|---|
| background / surface | `background` 0B0F14 | same | |
| surfaceContainerLowest | `background` | same | |
| surfaceContainerLow | `card` | `card` 151C26 | off room cards, panels |
| surfaceContainer | `card` | a step between card and raised | list rows |
| surfaceContainerHigh | `raised` | `raised` 1F2A37 | tonal buttons, scene buttons |
| surfaceContainerHighest | `raised` | new, one step above raised (about 2A3747) | pressed and dragged states |
| primary / onPrimary | `text` / `background` | keep neutral, but use it **only** for one primary action per screen (Next, Save) | stops white slabs on Home (WALL-10) |
| primaryContainer | `raised` | `raised` | |
| secondary | `assistant` | same (blue = assistant) | already correct |
| secondaryContainer | `raised` (no visible indicator) | a real indicator tone, e.g. **4E6178** (computed: 3.0:1 against the page, text on it 5.4:1) | rail, segmented and selected list indicators, so no underline or side bar is needed (M3-08) |
| tertiary | `timer` | same (green = timer) | already correct |
| error | `alert` | same | |
| onSurfaceVariant | `text` | `textSecondary` 9AA7B6 (7.0:1, UX.md:58) | gives stock components their secondary emphasis back. Check OutlinedButton labels after the change (Theme.kt:90-92 comment). |
| outline / outlineVariant | `outline` / `outline` | `outline` / `hairline`, but pass the button border explicitly | keeps outlined button edges at 3:1 or more |

**Extended role group for lights** (a new `LightColors` data class, provided with `CompositionLocalProvider(LocalLightColors provides …)` inside `HomeTheme`):

| Extended role | Replaces | Day (Midnight) | Night |
|---|---|---|---|
| `lightOnContainer` | `Ink.LightOn` | F2B950 | 33240F |
| `onLightOnContainer` | `Ink.OnLight` | 2A1E00 | F0C98A |
| `lightOnEdge` | `Ink.LitEdge` | none (Paper: 2A1E00) | B8793A (draw it at 3-4 dp, WALL-4) |
| `levelTrack` | the 25%-alpha track at HomeScreen.kt:516 | 2A1E00 (an inset on the amber card) | 1A1208 |
| `levelFill` | `Ink.OnLight` by day, NIGHT_LIT_EDGE at night | F2B950 (9.2:1 against the track) | B8793A |
| `litControl` / `onLitControl` | `Ink.LitControl` / `LitControlInk` | 2A1E00 / F2B950 | 4A361A / F0C98A |

Use these only in the lights' Switch `checkedTrackColor`, `LevelBar` and room cards. Do not use amber anywhere else.

### Type and shape

- **Typography:** keep the enlarged scale (Theme.kt:101-119). Settle each role's use: room name `headlineLarge` 32, room status `headlineSmall` 24, voice answer at least `headlineLarge` and ideally `displaySmall` 40 (WALL-6), idle "On:" line `displaySmall` (WALL-7).
- **Shapes:** pass `Shapes(extraSmall = 8.dp, small = 12.dp, medium = 16.dp, large = Dim.ControlRadius /*20*/, extraLarge = Dim.CardRadius /*28*/)` to `MaterialTheme`. `ButtonDefaults.shape` is still the full pill, so wrap `Button` and `OutlinedButton` once with `shape = MaterialTheme.shapes.large` (M3-09).

### Custom component → M3 component

| Custom (file:line) | Replace with | Keep custom because… |
|---|---|---|
| Room card Box (HomeScreen.kt:446-458) | Keep the container. Add a `Switch` indicator. Optionally `Surface(checked, onCheckedChange)` | the long press opens the room |
| `LightRow` header (HomeScreen.kt:587-633) | `ListItem` + trailing `Switch` | — |
| `LevelBar` (Components.kt:78-140) | **Keep.** Restyle it with the Slider anatomy (handle, stop, value label) and `LocalLightColors` | the stock `Slider` jumps to the touch point |
| `StepButton` (Components.kt:176-186) | `FilledTonalIconButton` at 56 dp or larger, with contentDescription "Dimmer"/"Brighter" | — (it also gains M3 disabled tokens, M3-10) |
| `TonalButton` (Components.kt:149-175) | `FilledTonalButton` | — |
| `ChoiceChip` (Components.kt:285-318) | Tone: `SingleChoiceSegmentedButtonRow`. Scenes: `FilledTonalButton` + check. Actions: `Button`. Editor rooms: `ListItem` | — |
| `SidePanel` (Components.kt:189-214) | Keep for the TV remote and agenda. Add `BackHandler`, `paneTitle`, `isTraversalGroup`, and a scrim of about 32%. The room uses the right-pane detail instead. | material3 1.4.0 has no side sheet (verified) |
| Rail (AppRoot.kt:173-205) | `NavigationRail` + `NavigationRailItem(alwaysShowLabel = true)`, with Settings at the bottom | — |
| Hard-coded Play/pause fill (HomeScreen.kt:686) | `FilledTonalButton` | — |
| Mic Box (AssistantBar.kt:111-131) | Keep the shape. Add `contentDescription` (WALL-12) | — |

---

## 5. Navigation and setup

**Model**

- **Rail:** Home and Apps at the top, Settings at the foot (M3 `NavigationRail`). Alarms and lists stay a Home entry (UX.md:162). An "Alarms & lists" destination is optional. `NavigationSuiteScaffold` adds nothing on a fixed-landscape launcher.
- **Layered back stack:** panel or room detail → sub-view (All apps, Rename) → screen → Home (IA-01). The idle timeout still returns to Home (AppRoot.kt:118).
- **Home → room detail** is a drill-in within the right pane. Faults about one light open that room ("Show"). Connection-level faults keep "Fix" → Settings (IA-10).
- **Settings is list-detail** (as today). Group the light settings: **Lights** (connections) with **Rooms**, "This tablet is in", and "Only act on lights you named" next to it. Move wake-phrase sensitivity to Voice. Name sections to match the Status rows that open them (IA-04).
- **TV:** add a Power key to the remote header. While the TV is off, the strip slot shows "Living room TV · Off [Turn on] [Remote]", so the TV no longer appears among the scenes. Add "No TV in this home" to the wizard and to Settings (IA-08).
- Wording: use "Go to Home", not "Go to the dashboard". Call the Android role "Default home app" (IA-12).

**Wizard: choosing light systems.** The design already exists in `docs/LIGHT-PROVIDERS.md` §3. Build it as written (IA-06 was refuted because it duplicated that plan). In M3 terms:

| Step | M3 rendering |
|---|---|
| "Which lights do you have?" (only when 2 or more providers are registered; skipped while Casambi is the only one) | A list of `ListItem`s with a leading `Checkbox`: name, one-line "how it connects" ("Bluetooth", "Hue Bridge on your Wi-Fi"), plus "None of these". `Continue` is the one filled button. |
| Per provider: "Lights · Casambi (1 of 2)" | A step header with a determinate `LinearProgressIndicator`. The `SetupStep` states map as in LIGHT-PROVIDERS.md's table. Found networks become `ListItem`s with radio selection, not chips. |
| Back / Skip | System Back runs `step--` (IA-01). "Skip for now" is a `TextButton`. Re-running setup shows "Close" (IA-07). |
| Ready | Each row that is not done becomes a clickable `ListItem` with a trailing "Set up ›" that jumps to that step (IA-07). |

---

## 6. Phased plan

| Phase | Scope (findings) | Files touched | Effort | Verify |
|---|---|---|---|---|
| **1. Make the lights legible** | One bar polarity with a dark inset and amber fill, handle, stop dot, tap = step (M3-03, L3, WALL-1, WALL-2). Switch indicator on room cards and a permanent hint on off cards (M3-01, L9). `ListItem` + Switch on light rows, bar hidden when off, ScrollCue (M3-04, WALL-3, L8). Lit-only dimming (L6). Layered Back (IA-01). | HomeScreen.kt, Components.kt, Rooms.kt, AppRoot.kt, AppsScreen.kt, Onboarding.kt, PaletteTest.kt, HomeLogicTest.kt, LevelBarTest.kt | M | Re-record Roborazzi 31, 36, 38, 04, 25, 46 (`ScreenshotTest.home`, `roomPanel`, `themes`). PaletteTest: fill vs track ≥ 3:1 in every palette including Night. A HomeLogicTest for `litTargets`. A Compose UI test: Back closes the panel. |
| **2. Make the lights respond** | Optimistic requested state, pending status, per-card failure, bottom Snackbar with Retry, fill animation (L1, WALL-9, M3-10). Scene tick cleared on outside change, scenes disabled while `linkDown` (L11). Undo countdown and scene restore (L10). | AppGraph.kt, HomeScreen.kt, Components.kt, AppRoot.kt | M | Unit tests with a fake driver that delays or throws (the ScreenshotTest fake `execute` at :61). New screenshots: "Turning off…", "Didn't respond", 35 with disabled scenes. |
| **3. Put the theme on M3 roles** | Tonal steps, secondaryContainer indicator, onSurfaceVariant, `LocalLightColors`, `Shapes` (M3-02, M3-09, WALL-11). Swap StepButton, TonalButton and ChoiceChip for M3 components (M3-05, L14). FilledTonal Details, Fix and Play/pause (WALL-10). `NavigationRail` with Settings at the bottom (M3-08, IA-05). | Theme.kt, Palette.kt, Components.kt, HomeScreen.kt, AppRoot.kt, SettingsScreen.kt, RoomEditor.kt, PaletteTest.kt | M | PaletteTest asserts every new role pairing (text ≥ 4.5:1, indicators ≥ 3:1) for all 4 palettes. Full Roborazzi re-record. Side-by-side review of 23-27 and 40. |
| **4. Redesign the open room** | Room detail in the right pane with room switch, bar and segmented tone (IA-03, L5, M3-07). RGB swatches gated on capability (L2). Compact light rows, "Edit room" in the header (L7, IA-02). Fault "Show" → room (IA-10). | New RoomDetail.kt (split from HomeScreen.kt), HomeScreen.kt, Health.kt, Components.kt | L | New screenshots: room with 3 and with 5 lights, an RGB light, a light with no signal, Night, Paper. Test that `SetColorTemp` goes through `Room.send`. A semantics test for `paneTitle`. |
| **5. Editor, navigation, setup and the glanceable extras** | Room list-detail, "Add room" button plus persistence, emptied-room Undo, labelled one-tap cards, Blink, Other lights last (IA-09, M3-06, L4, L13). Settings regrouping, TV power key (IA-04, IA-08). Wizard Close and actionable Ready rows, provider chooser per LIGHT-PROVIDERS.md (IA-07, IA-12). Fixed assistant slot and larger answer (WALL-6), idle line size (WALL-7), night brightness (WALL-5), 2 columns plus scroll for 5+ rooms (WALL-8). | RoomEditor.kt, Rooms.kt, SettingsScreen.kt, RemotePanel.kt, Onboarding.kt, AssistantBar.kt, AmbientScreen.kt, AppRoot.kt, ScreenshotTest.kt | L (can be split) | Extend `ownRoomsAndTheRoomEditor` (the editor opens on the room you came from, Undo restores it). New cases: 6 rooms, fontScale 1.3, assistant answer (the TV strip y-position does not change between 06 and 08). RoomEditsTest for the persisted empty room. |

---

## 7. Appendix

### A. Material Design 3 conformance (kept)

| ID | Finding | Sev | Verdict | Used in |
|---|---|---|---|---|
| M3-01 | Room on/off has no visible control; the hint vanishes after one tap | High | adjusted | #3 |
| M3-02 | Colour roles collapsed; amber outside MaterialTheme (use an extended role, not primary) | Medium | adjusted | #9, §4 |
| M3-03 | The brightness bar reverses its meaning; no handle | High | adjusted | #1 |
| M3-04 | Light rows show on/off only as the words "On" and "Off" | High | confirmed | #4 |
| M3-05 | One ChoiceChip for segmented choices, scenes, tabs and actions | Medium | confirmed | #8, #10 |
| M3-06 | Room editor chip "tabs"; hidden is per light, not per room | Low | adjusted | #10 |
| M3-07 | Panel: heavy scrim, no room tone, no colour by touch (keep "Done") | Medium | adjusted | #6 |
| M3-08 | Three different "selected" styles | Medium | confirmed | #9 |
| M3-09 | No Shapes; pills beside 20 dp controls | Low | adjusted | #9, §4 |
| M3-10 | Custom controls miss disabled tokens and the after-release state | Low | adjusted | #2 |

### B. Lights: everyday tasks (kept)

| ID | Finding | Sev | Verdict | Used in |
|---|---|---|---|---|
| L1 | No optimistic feedback; the bar snaps back; ± repeats values; failures shown away from the card | High | confirmed | #2 |
| L2 | No colour by touch; the current colour is never shown | Medium | adjusted | #6 |
| L3 | Bar drawn in opposite ways; no handle | High | adjusted | #1 |
| L4 | Editor moves are instant; an emptied room disappears silently | Medium | adjusted | #10 |
| L5 | White tone per light only; in-between values show no selection | Medium | confirmed | #6 |
| L6 | ± on a partly lit room turns on the off lights | Medium | confirmed | #7 |
| L7 | "Edit rooms" loses the room; the button is below the fold | Medium | adjusted | #10 |
| L8 | Panel: no switch per light, asymmetric ±, about 2.5 lights per screen, covers the card | Medium | confirmed | #4, #6 |
| L9 | The hint is device-wide and vanishes after one tap (keep the whole-card toggle) | Low | adjusted | #3 |
| L10 | Undo: no countdown, silent failures, scene tick lost | Low | adjusted | §3, phase 2 |
| L11 | Stale scene tick; scenes live while unreachable | Medium | confirmed | #8 |
| L12 | A partly lit room is fully amber | Low | adjusted | §3 (optional dots) |
| L13 | Editor can't identify a fitting; "Other lights" position varies | Low | confirmed | §3, phase 5 |
| L14 | Lights use hand-built look-alikes while other screens use M3 | Low | adjusted | #9, §4 |

### C. Wall tablet ergonomics and accessibility (kept)

| ID | Finding | Sev | Verdict | Used in |
|---|---|---|---|---|
| WALL-1 | Day lit bar inverted (two encodings, not three) | High | adjusted | #1 |
| WALL-2 | No handle; a tap gives no response (keep no-jump) | Medium | adjusted | #1 |
| WALL-3 | No per-light switch, no room control, cut-off rows with no cue | High | confirmed | #4, #6 |
| WALL-4 | Night lit edge only 2 dp (contrast passes) | Low | adjusted | §4 extended roles |
| WALL-5 | Touch or voice at night restores the system brightness | Medium | confirmed | Phase 5 |
| WALL-6 | Answer 28 sp, smaller than "Listening…" 32 sp; the bar pushes the grid up 40 dp | Medium | confirmed | §4 type, phase 5 |
| WALL-7 | Idle "On:" line at 24 sp; the first tap only wakes the screen | Medium | adjusted | §4 type, phase 5 |
| WALL-8 | 5-6 rooms → 3 columns, names about 94 dp, bar about 74 dp; untested | Medium | confirmed | Phase 5 |
| WALL-9 | No pending state; failures at the top centre; no animation | Medium | adjusted | #2 |
| WALL-10 | Near-white or black slabs (Details, Play/pause) dominate Home | Low | confirmed | #9 |
| WALL-11 | Off cards 1.12:1 against the page; PaletteTest checks an outline no longer drawn | Low | confirmed | #9, phase 3 |
| WALL-12 | Mic has no name; SidePanel has no pane semantics | Low | confirmed | §4 table |

### D. Navigation, setup and settings flows (kept)

| ID | Finding | Sev | Verdict | Used in |
|---|---|---|---|---|
| IA-01 | Back never closes panels, sub-views or wizard steps | High | confirmed | #5 |
| IA-02 | Room editing split; the handoff opens the wrong room | Medium | adjusted | #10 |
| IA-03 | The room panel drops room-level control | Medium | confirmed | #6 |
| IA-04 | Settings mixes household and installer items; light settings scattered | Medium | confirmed | §5 |
| IA-05 | Settings has the same weight as daily destinations in the rail | Low | adjusted | §5, phase 3 |
| IA-07 | Rerun setup has no exit; Ready rows are not actionable | Low | adjusted | §5 wizard |
| IA-08 | TV power split; "TV" button among the scenes | Medium | adjusted | §5 |
| IA-09 | Editor chip row mixes navigation, a pseudo-room and an action | Medium | confirmed | #10 |
| IA-10 | "Details" on a single-light fault opens the Casambi setup page | Medium | adjusted | §3, phase 4 |
| IA-11 | Inconsistent close: outlined "Done" in panels, filled "Done" in Apps | Low | adjusted | §4 (filled = primary only) |
| IA-12 | "Home" means several different things | Low | confirmed | §5 |

### E. Refuted (do not reintroduce)

| ID | Claim | Why refuted |
|---|---|---|
| M3-11 | The enlarged type scale has collapsed label styles | The recommended values are already the theme's (Theme.kt:115-117). The 16 sp floor is deliberate. |
| IA-06 | The wizard and editor are hard-wired to Casambi with no plan | `docs/LIGHT-PROVIDERS.md` already specifies the provider chooser, per-provider sub-steps and Settings → Lights. With one provider today, nobody is confused. |

Partial refutations folded into kept findings:
- Making amber the primary colour (M3-02) would break UX.md:32.
- Rebuilding LevelBar on the stock Slider (M3-03, L3, L14) would break the no-jump rule.
- "Hidden from Home" is per light, not per room (M3-06).
- A close icon instead of "Done" would break the words-not-glyphs rule (M3-07).
- "No feedback while dragging" is wrong (M3-10); the gap is after release.
- Undo does not lose tones (L10).
- "Unavailable looks like Off" is wrong (L12).
- Google Home's tile change is not a reason to drop tap-to-toggle (L9).
- Night lit cards pass 3:1 through their edge and bar (WALL-4).
- The card has a ripple, and a second tap does not toggle back (WALL-9).
- Role.Tab on the rail is correct (IA-05).
