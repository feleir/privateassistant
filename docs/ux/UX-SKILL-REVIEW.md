# UX review against the "mobile-app-ui-design" skill

Review date 25 Nov 2026, working tree at 09b3455. The lens is `~/.claude/skills/mobile-app-ui-design/SKILL.md` and `references/industry-conventions.md`. Each rule is judged for this product: a landscape 1280x800 dp tablet on a kitchen counter, always on, used by the whole household (older people included) from up to about 3 m away, often with wet or busy hands, and by voice. It builds on [UX-CRITIQUE-M3.md](UX-CRITIQUE-M3.md) and [UX-TIER1-AUDIT.md](UX-TIER1-AUDIT.md) and does not repeat them. Where this review agrees with them it cites their IDs.

How to read the references:
- Numbers such as "50" point to `docs/ux/proposed/NN-*.png`. These are 1920x1200 px Robolectric renders at 1.5 px per dp. All 77 renders were looked at.
- Code paths are relative to `app/src/main/kotlin/dev/privateassistant/app/ui/` unless stated.
- "Measured" means counted from the code or the render pixels. The colour shares come from a decoder run over every second pixel of the PNG, matched against the exact hex values in `Palette.kt`.
- "(unverified)" marks a claim that was not checked on the device or in the library source.
- Recent changes were taken into account. Cards now show "Turning on…" and "Didn't respond · Retry" (50, 51). Silent lights no longer warn on Home, by the owner's decision, and nothing here asks for that to be reverted.

---

## 1. Verdict

Judged by this skill, the app is a disciplined, calm, high-contrast dashboard. It already does most of what the skill asks: one font family, values bigger than labels, empty states with a call to action, selection rather than typing, strong colours kept for meaning, a 56 dp touch floor, and no gradients, glows or harsh shadows. Two of the skill's own ideas are missing. The first is **motion and emotional feedback**. There are no animations anywhere in `ui/` (a grep finds no `animate*AsState`, `AnimatedVisibility` or `Crossfade`), so every state change happens in a single frame. The second is a **tight type and colour system as the skill defines it**. The app uses 11 font sizes (9 of them on Home), several only 2 sp apart, and the accent colour covers 14–20% of Home rather than 10%. The colour share is correct for this product, because amber is the "light on" state and not a brand colour (see §4). The font-size spread is worth tightening. The new problems this review found are mostly small consistency gaps that matter more in a shared household than in a personal phone app:
- Deleting an alarm has no undo, although ticking off a list item does.
- The new Retry button is below the app's own 56 dp touch floor.
- Weather has no icons and its words are 18 sp.
- In the setup wizard, the primary button changes position from step to step.
- The two time pickers work differently.
- Settings pages scroll without a "More below" cue.

None of these is high severity. The high-severity work remaining is still the work listed in the Tier 1 audit.

---

## 2. Rule-by-rule

Verdicts: **A** = Applies, **AA** = Applies adapted, **N** = Doesn't apply here. Result: Pass / Partial / Fail / n/a. "S-nn" refers to a finding in §3.

### SKILL.md: philosophy, context and structure

| # | Rule | Verdict | Why, for this product | What the app does now (evidence) | Result |
|---|---|---|---|---|---|
| 1 | Reduce friction to the user's goal | A | Goals are few and repeated: lights, time, timers, TV, ask something | Home exposes all of them without navigation (01, 31). Voice covers the rest (08) | Pass |
| 2 | Decide how it should make people feel | AA | The right feeling is calm and trustworthy, not delight | Night palette and amber idle clock (12, 36). Faults are given in words, with no red on idle (UX.md:157) | Pass |
| 3 | One thing to notice first | A | Glance from 3 m | The clock (displayLarge, 112 sp) and the amber lit cards lead (01). The inverse slabs for a selected scene and Play/pause compete with them (02, 23). This is WALL-10 / M3-08, and this review agrees | Partial |
| 4 | Understand the context and industry conventions | A | — | UX.md records the household, distance and colour rules | Pass |
| 5 | Map the flow before and after each screen | A | — | Back goes one level at a time (Tier 1 §2, P1-14) | Pass |
| 6 | Only the MVP elements on a screen | A | — | Home has clock, weather, scenes, rooms, TV strip and assistant bar, and nothing else (01) | Pass |
| 7 | Primary actions in the thumb zone (bottom third) | AA | There is no thumb on a counter tablet. Fingers come from in front, and the bottom edge is the nearest. The relevant rule is the reach band and stable positions | The assistant bar is at the bottom (01). "All lights off" and the scenes sit in the top row (31), and the wizard's primary button moves (S-07). Tier 1 §5 (reach zones) and LCH-05 (top-right slot changes meaning) cover the top row | Partial |
| 8 | F-pattern reading order | AA | A dashboard is glanced at, not read. The F-pattern becomes "most important at top left" | Time and date at top left, then the grid (01) | Pass |
| 9 | Expose content directly, not behind taps | A | Wet hands: every tap counts | Lights, scenes and TV are one tap. Per-light control is behind "›" by design (UX.md:155) | Pass |
| 10 | Empty states with guidance, an illustration and a CTA | A | — | 17: icon, "Lights aren't set up yet", one line of guidance, "Set up lights". The reminders empty state suggests a phrase to say (TimeAndListsUi.kt:294). The Apps empty state exists (AppsScreen.kt:146-160) but the render named for it shows "Loading…" (S-11) | Pass |
| 11 | Right input method: slider or wheel for one-off setup, fields for precise entry | A | — | The wake-phrase sensitivity slider (21) is one-off setup, which is correct. Alarm and routine times use ± in 5-minute steps, which is right for wet hands, but the two pickers differ (S-08). "Add a room" is typed, although a pick list exists (S-12) | Partial |

### Typography

| # | Rule | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 12 | One font family (two at most, each with a purpose) | A | — | System sans-serif everywhere. Monospace only for hostnames in Privacy (SettingsScreen.kt:253, :470; render 20) | Pass |
| 13 | At most 4 font sizes and 2 weights | AA | M3 has 15 type roles, and reading at 3 m needs a bigger display tier. A cap of about 5–6 steps per screen still makes sense | **Measured:** 11 distinct sizes app-wide (16, 18, 20, 22, 24, 28, 32, 40, 56, 112, and 179 sp on the idle clock, AmbientScreen.kt:82). 9 sizes in Home code paths and 8 visible in 01. 3 weights (Light, Normal, Medium; Theme.kt:103-117) | Fail (sizes), Pass (weights): S-04 |
| 14 | Monospace for large numbers | AA | Use tabular figures, not a monospace face | No `fontFeatureSettings` anywhere in ui/. The clock, timer (02) and bar % depend on the default font's figures. Roboto's are tabular, but which system font the Fire tablet uses is unknown (unverified) | Unverified: S-04 |
| 15 | Text containers under 600 px wide | AA | Read as about 600 dp for running text only | The Welcome text is up to 820 dp wide (Onboarding.kt:74), about 98 characters a line in 13. Settings is 720 dp (SettingsScreen.kt:114), about 84 characters a line in 20 | Fail: S-05 |
| 16 | Hierarchy from size, weight and opacity, not bold everywhere | A | — | Medium weight only on titles and labels. Secondary text uses a solid token (`textSecondary`, 7.0:1) rather than alpha | Pass |

### Colour

| # | Rule | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 17 | 60 / 30 / 10 split | AA | Amber is the "light on" state, not a brand colour. Its share should follow how many lights are on (§4) | **Measured, Midnight by day (01):** page 44.6%, card 27.4%, raised 6.6%, amber 13.7%, dark ink on amber 3.2%, text 2.4%. **31:** amber 17.9%. **46 (3 of 4 lit):** amber 20.4%. **Paper (23):** page 40.7%, card 30.0%, amber 13.0%. **Night (36):** the lit fill 33240F is 12.1% (muted), the bright edge and fill B8793A 1.6%. **Nothing on (30):** 0% amber. The neutral share is about 79% | Pass (adapted) |
| 18 | Opacity steps for text (100 / 80 / 60–70%) | AA | M3 uses solid role tokens, and fixed tokens can be tested for contrast | Solid `text` and `textSecondary` per palette, checked in PaletteTest (Tier 1 §3) | Pass |
| 19 | Accent at 5% opacity for secondary buttons and highlights | N | Amber anywhere else would break "amber = a light is on" (UX.md:55) | Neutral buttons (Theme.kt:70) | n/a |
| 20 | Shadow colour matched to the background | N | No shadows are used (a grep finds no `shadow` or `elevation` in ui/) | — | n/a |
| 21 | Keep strong colours (red) for meaningful moments | A | Faults have to stand out across the room | Red only for faults, "Needs attention" and destructive actions (10, 18, 47). But a failed command on a card shows no signal apart from the words (S-01), and the idle warning uses the lights' amber (S-09) | Partial |

### Spacing

| # | Rule | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 22 | Spacing values divisible by 8 or 4 | A | — | **Measured:** almost every spacing literal is a multiple of 4. 12 dp is the most common (102 uses, 78 of them `spacedBy`). Off-grid spacing appears in about 11 places: 6 dp (TimeAndListsUi.kt:148, :226, :232, :343; AssistantBar.kt:227), 10 dp (TimeAndListsUi.kt:178; RoutinesScreen.kt:435), 14/26 dp (TimeAndListsUi.kt:261; Components.kt:241). Icons at 22, 26 and 30 dp (TimeAndListsUi.kt:137, :147, :195, :263; Components.kt:427; AssistantBar.kt:130) break M3's 24 dp icon grid. 1–3 dp values are strokes, which is fine. Fix: round them to 8/12/16 dp and to 24 or 28 dp icons, in one pass | Pass (minor) |
| 23 | Related items closer, unrelated items further apart | A | — | `Dim.Gap` 16 dp between cards. Clock and date sit close together. Tonal surfaces separate the groups (01) | Pass |
| 24 | 2× multiplier between groups | AA | Groups here are separated by surfaces, not white space | Mostly 12 dp inside groups and 16 dp between them. The surfaces carry the grouping | Pass |
| 25 | Section padding 80–96 px (160 on large screens) | N | A landing-page rule. Home has to fit 1280x800 dp without scrolling | — | n/a |
| 26 | Card padding 24–32 | AA | Lit cards have about 9 dp of slack (A11Y-02), so card padding is tight on purpose | Settings and panels use `Dim.Pad` 24 (SettingsScreen.kt:110). Room cards use 12–20 dp (HomeScreen.kt:480) | Pass (adapted) |
| 27 | Larger text gets more space | A | — | The idle clock and the ringing screens are mostly empty space (11, 41) | Pass |

### Shadows

| # | Rule | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 28 | Soft shadows, never harsh | AA | M3 conveys depth by tone. Shadows hardly show on dark themes | No shadows. Depth comes from page, card and raised tones. Off cards are 1.12:1 against the page (WALL-11, this review agrees) | Partial |
| 29 | Tinted shadows | N | No shadows | — | n/a |
| 30 | White inner shadow on buttons | N | Decorative, and invisible from 3 m | — | n/a |
| 31 | Faded drop shadows for depth | N | As #28 | — | n/a |

### Visual cues and imagery

| # | Rule | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 32 | Icons and illustrations make information easier to take in | A | Icons can be read further away than words, and help people who don't read English well | Rooms (01, 28), scenes, timers, alarms (44) and ringing screens (41-43) have icons. **Weather has none** (01, 37; S-03) and neither does the routines list (40-routines; S-14) | Partial |
| 33 | Photos > initials > generic icons for people | N | No people are shown | — | n/a |
| 34 | Colour-coded categories | N | Colour has one meaning each (UX.md:55). Rooms differ by picture and name | — | n/a |
| 35 | One consistent visual style | A | — | One Material icon set (Icons.kt). The room pictures share a style (28) | Pass |
| 36 | Curated or AI-made imagery matching the palette | N | No imagery. It is offline and private | — | n/a |

### Emotion (peak-end)

| # | Rule | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 37 | Identify the peak moment | AA | The peak is "the light answered", by touch or by voice. Smaller ones: the wall switch was heard, setup finished | Optimistic "Turning on…" now makes touch feel immediate (50) | Partial |
| 38 | Design the peak: micro-animations, celebration | AA | Confirmation, not celebration. Calm and ambient | No motion. A voice command changes its card in one frame with nothing linking the two (08; S-10). "Heard: Hall switch, button 2" is a plain line (42; S-13) | Fail |
| 39 | Design the ending | AA | Endings here are "lights off for the night" and "setup done" | Undo appears in place (03). Ready lists what is done and "finish later" (16) | Pass |
| 40 | Emotional feedback loops (bounce, glow, sparkle) | AA | Subtle and the same every time | A success tone exists (voice/Speaker.kt:84). There is no visual counterpart (S-10) | Partial |
| 41 | Celebrate small wins | N | Turning on a light is not an achievement. Confirmation (#40) is enough | — | n/a |
| 42 | Motion as a trust signal | A | Older users lose track when panels appear from nowhere | No motion at all (S-10). The card fill fade was already asked for in critique #2 and Tier 1 §7 #1, and this review agrees | Fail |

### Polish

| # | Rule | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 43 | Glow behind key elements | N | Always-on screen, readability across the room | — | n/a |
| 44 | White inner shadow on primary buttons | N | As #30 | — | n/a |
| 45 | 5% primary-colour border on secondary elements | N | Edges have to reach 3:1 (WCAG 1.4.11). The app uses `Outline` (Tier 1 §3) | — | n/a |
| 46 | Micro-animations for state changes | A | — | None (S-10) | Fail |
| 47 | Touch targets at least 44x44 pt | AA | Android's minimum is 48 dp, and the house floor is 56 dp (Theme.kt:58) | 56 dp throughout Home, except **Retry at 48 dp** (HomeScreen.kt:589; 50; S-01) | Partial |
| 48 | Check contrast | A | — | All text pairs are at least 4.97:1 (Tier 1 §3). The non-text failures are listed there (A11Y-05) | Pass (text) |
| 49 | Design error, empty, loading and success states | A | — | See the Tier 1 §6 matrix. New here: the Apps empty state has never been rendered (S-11), and failure lines are weak (S-01) | Partial |

### Smart patterns

| # | Rule | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 50 | Personalise by user stage | A | Household members differ: first week, everyday user, installer | First-week hints and example phrases (38). "Advanced" is labelled "for whoever set this tablet up" (21) | Pass |
| 51 | Never a blank search screen | AA | The only search-like screen is All apps | No search at all (22-apps-all). LCH-09 covers it (filter above about 20 apps) | Partial |
| 52 | Status tracking with a confident message and a visual timeline | AA | Pending lights, the assistant working, timers | "Turning on…" (50), "Listening…" / "Working on it…" (06, 07). A cold model load is not distinguished (SF-02, this review agrees) | Partial |
| 53 | Category screens with colour-coded cards | N | No category browsing | — | n/a |
| 54 | Selection over manual input, with "Other" | A | Typing on a counter tablet with wet hands is the worst case | Wake-phrase chips plus a field (19), room pictures (28), "When" chips and day presets (41-when). "Add a room" is typing only (48; S-12) | Partial |

### Anti-patterns

| # | Anti-pattern | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 55 | Flashy gradients and blur | A | — | Only the scroll-cue fades (Components.kt:442, :459) | Pass |
| 56 | More than 4 sizes or 3 weights | AA | See #13 | 11 sizes and 3 weights | Fail (sizes): S-04 |
| 57 | Random spacing values | A | — | See #22 | Pass (minor) |
| 58 | Key content behind banners or extra taps | A | — | The fault line is one line of words. Silent lights are listed in Settings by decision | Pass |
| 59 | CTAs outside the thumb zone | AA | See #7 | The wizard's primary button moves (S-07). The top row is covered by Tier 1 §5 | Partial |
| 60 | Generic empty states | A | — | 17, 44 | Pass |
| 61 | Sliders for frequent or precise entry | A | Brightness is frequent but not precise | The bar has ± and tap-to-step, and does not jump to the touch point (UX-CRITIQUE §3) | Pass |
| 62 | Everything at the same visual weight | A | — | The hierarchy is clear on Home. The failure line is weaker than routine status (S-01) | Partial |
| 63 | Labels bigger than values | AA | On a room card the name identifies the card and the state is carried by fill plus Switch. Elsewhere values must lead | Timer 56 sp over its label at 18 sp (02). Temperature 28 sp over the words at 18 sp (01). Alarm time 32 sp (44). The room name is 32 sp over the 24 sp status, which is acceptable because amber and the Switch carry the state (31). Night legibility is LCH-08 | Pass |
| 64 | Pure grey or black shadows on colour | N | No shadows | — | n/a |

### Implementation notes (taken as principles only)

| # | Note | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 65 | Tailwind and CSS variables, read as design tokens | AA | Same principle in Compose | `Ink`, `Palette` and `Dim` tokens (Theme.kt:27-65). Roles are collapsed in `MaterialTheme` (M3-02 / P1-09, this review agrees) | Partial |
| 66 | One icon library (Lucide) | AA | Material Icons | One set, `material-icons-extended` (gradle/libs.versions.toml:29) | Pass |
| 67 | A chart library | N | No charts | — | n/a |
| 68 | Transitions for micro-interactions | AA | Compose animation APIs | None (S-10) | Fail |
| 69 | Design for a 375 px phone first | N | A fixed landscape 1280x800 dp launcher | — | n/a |
| 70 | Large corner radii (`rounded-2xl` / `3xl`) | AA | M3 shape scale | 28 dp cards, 20 dp controls (Theme.kt:63-64). No `Shapes` is passed to the theme (M3-09) | Pass |
| 71 | Backdrop blur, glassmorphism | N | Contrast cannot be predicted, and the cost on the MT8189 GPU is unmeasured | — | n/a |
| 72 | Store screenshots (ASO) | N | Not distributed through a store | — | n/a |

### industry-conventions.md

| # | Convention | Verdict | Why | Now | Result |
|---|---|---|---|---|---|
| 73 | AI / tech products: moving elements and animation that signal intelligence | AA | Only where it says "the assistant is working" | Level meter while listening (06), progress bar while working (07). No motion elsewhere | Partial |
| 74 | Crypto: "polish builds trust" (motion and transitions as core features) | AA | The lesson applies, the aesthetic does not | See S-10 | Fail |
| 75 | Finance: blue for trust, conservative look | N | Blue is reserved for the assistant | — | n/a |
| 76 | Health: approachable, onboarding that doesn't intimidate | AA | Older household members, first contact | The Welcome step is a wall of privacy text with no icons (13; S-05) | Partial |
| 77 | Sleep: minimal, ambient, low contrast, calm colours | AA | Idle and night. Warm amber rather than purple or blue (no blue light at night). Contrast must stay readable | 12, 36, 41-night: warm, dim, minimal. Readability is LCH-08 | Pass |
| 78 | Education: characters and playful colour | N | — | — | n/a |
| 79 | Fitness: energetic colour, progress | N | — | — | n/a |
| 80 | Productivity: dense but organised, strong grid, quick actions (keyboard shortcuts) | A | Home is a quick-action panel. Keyboard shortcuts don't apply | 2x2 grid, scenes row, one-tap undo (01, 03) | Pass |
| 81 | E-commerce and food: photography, checkout | N | — | — | n/a |
| 82 | Map the journey for peaks, stress and quiet | AA | Morning, cooking, going out, bedtime | Not documented as a map. UX.md's per-screen rationale is close | Partial |
| 83 | One "wow" peak moment | AA | A quiet one: the light answers immediately | Optimistic state (50) does this for touch. Voice has no link from the answer to the card (08; S-10) | Partial |
| 84 | Never let the experience just stop: close it | AA | — | "Turn lights back on" (03). Setup "Ready" (16) | Pass |
| 85 | Reduce negative peaks (wait screens, errors, uplifting microcopy) | A | — | 09 gives example phrases. 50 puts the failure on the card. A cold load looks like a hang (SF-02). The failure line is weak (S-01) | Partial |
| 86 | Test and iterate on timing and on icons vs emoji | A | — | Voice eval sets exist (commit 62099ec). No household usability test is recorded | Not assessable |
| 87 | Emotional feedback (gentle correction, proportional celebration) | AA | — | The correction in 09 is gentle. Success has sound only | Partial |
| 88 | Trojan Horse: complex tech behind a familiar interface | A | An on-device LLM behind one bar | "Say 'Hey computer'" plus "You said: …" (01, 08) | Pass |
| 89 | Vanity Mirror: shareable identity insights | N | Private and offline, with nothing to share | — | n/a |
| 90 | Comfort Trap: the same logic everywhere | A | A shared panel builds household habits | Three inconsistencies: delete vs undo (S-02), wizard button position (S-07), two time pickers (S-08) | Partial |
| 91 | Client process (mood boards, 3–5 directions, wireframes) | N | Agency process, not product quality | — | n/a |
| 92 | Keep the UI and UX lenses separate | A | Method | This review keeps them separate | n/a |

**Counts (92 rules):** Applies 34 · Applies adapted 33 · Doesn't apply 25.
**Results for the 67 that apply:** Pass 33 · Partial 23 · Fail 8 (#13, #15, #38, #42, #46, #56, #68, #74; #13 and #56 pass on weights) · Unverified 1 (#14) · Not assessable 1 (#86) · method only 1 (#92).

---

## 3. Findings (new: not in UX-CRITIQUE-M3 or UX-TIER1-AUDIT)

Severity: 0 high · 4 medium · 10 low.

### S-01 · The failure line is the weakest thing on the card, and Retry is below the 56 dp floor (medium, S)
- **Screens:** Home cards, 50. Snackbar, 51.
- **Rule:** keep strong signals for meaningful moments (#21). No same-weight information (#62). Touch targets (#47).
- **What's wrong:** "Didn't respond" is `titleMedium` (20 sp), smaller than the 24 sp status line above it ("1 of 2 on"), in the card's own ink, with no icon (HomeScreen.kt:586). Retry is `heightIn(min = 48.dp)` (HomeScreen.kt:589; measured at 47 dp in 50). That is the only control on Home below `Dim.Touch` = 56 dp, a house rule ("nothing on Home is smaller than 56 dp to touch", Theme.kt:58).
- **Why it matters:** a command that didn't take is exactly what someone across the kitchen needs to notice. At 20 sp with no glyph it reads like an ordinary status. Retry is the one button you press with a wet finger right after a failure.
- **Fix:** In `DidntRespond`:
  - Lead with `Icon(Icons.Outlined.ErrorOutline, 28.dp, tint = ink)` and set the text in `headlineSmall` (24 sp).
  - Keep the colour neutral on amber, which UX.md requires. On dark off cards, tint only the icon with `Ink.Alert`.
  - Set Retry to `heightIn(min = Dim.Touch)`.
  - Optionally name the failed verb ("Didn't turn on") when only one command was sent.
  - Re-record 50 and check the 3-column case (P1-05).

### S-02 · Deleting an alarm or reminder is instant, with no confirm and no undo (medium, S)
- **Screens:** Alarms and lists, 44 (both themes).
- **Rule:** Comfort Trap: the same logic everywhere (#90). Reduce negative peaks (#85).
- **What's wrong:** `OutlinedButton { Text("Delete") }` calls `cancelAlarm` / `cancelReminder` at once (TimeAndListsUi.kt:302, :339). In the same panel, ticking off a list item gives a 6 s Undo (TimeAndListsUi.kt:72, :223-226). Deleting a room or routine asks first (`ConfirmButton`, Components.kt:334).
- **Why it matters:** this is a shared tablet. One mis-tap with a wet hand silently removes someone else's weekday 7:00 alarm, and the first anyone knows of it is a missed morning. SF-11 (a missed alarm leaves no trace) makes it worse.
- **Fix:** Reuse the list's undo pattern. Keep the deleted alarm in a `Ticked`-like holder and show `OutlinedButton(Undo)` in its place for `UNDO_MILLIS`. Or use `SnackbarHostState.showSnackbar("Alarm 7:00 deleted", actionLabel = "Undo")`. Prefer undo to a confirm dialog: it costs no extra tap when the delete was meant.

### S-03 · Weather is text only, and its words are 18 sp (medium, S)
- **Screens:** Home left column (01, 23, 31). Forecast panel (37).
- **Rule:** icons make information easier to take in (#32). Glance from 3 m.
- **What's wrong:** The Home weather line is "12°" at 28 sp followed by "Partly cloudy · Rain 30% · 7–14°" in `titleSmall` 18 sp (HomeScreen.kt:279-282). The forecast panel shows four rows of words with no icon (HomeScreen.kt:301-314). Scaling Tier 1's figure (24 sp ≈ 3.6 arcmin at 3 m), 18 sp is about 2.7 arcmin, too small to read across the room. "Will it rain?" is a question asked on the way out of the door.
- **Fix:**
  - Map `WeatherProvider` codes to `Icons.Outlined.WbSunny / Cloud / WbCloudy / Grain (rain) / AcUnit / Thunderstorm / Foggy`. `material-icons-extended` is already a dependency (Icons.kt:24 uses `WbSunny`).
  - Draw the icon at 40 dp before the temperature, and show rain as `Umbrella` + "30%" in `titleLarge`. In the forecast panel, add a 32 dp icon per row.
  - Keep the words for TalkBack and for meaning. No colour is needed.

### S-04 · Too many type sizes, too close together (low, M)
- **Screens:** every screen. Home measured in 01.
- **Rule:** at most 4 sizes (#13, #56). Monospace numbers (#14).
- **What's wrong:**
  - 11 distinct sizes app-wide and 9 in Home code paths (16, 18, 20, 22, 24, 28, 32, 56, 112). 16, 18, 20 and 22 sp are 2 sp apart. On one Home screen (01), 18 sp (weather words, "Alarms and lists", Play/pause, "Mic on"), 20 sp (scene labels, bar %) and 22 sp (TV strip title, "Say 'Hey computer'") sit side by side. From 2–3 m nobody can tell them apart, so they add unevenness without adding hierarchy.
  - Separately, no style sets tabular figures, so the 1 s countdown in 02 and 11 and the bar % depend on the system font's defaults (unverified on Fire OS).
- **Why it matters:** with fewer steps, each step carries a meaning the eye learns: "big = name, medium = state, small = hint".
- **Fix:**
  - Keep the M3 roles, but limit Home to five steps: 112 (clock) / 56 (big numbers) / 32 (names, titles) / 24 (state, answers, primary labels) / 20 (secondary and buttons), with 16 only for hints.
  - In Theme.kt, set `titleSmall`, `bodyMedium` and `labelLarge` to 20 sp, and `titleLarge` to 24 sp. Then fix the layouts that overflow, which A11Y-02 already requires.
  - Add `fontFeatureSettings = "tnum"` to `displayLarge`, `displayMedium` and the bar-value style.
  - This is consistent with the critique's "settle each role's use" (§4 Type) and does not contradict the refuted M3-11.

### S-05 · Long text runs too wide (low, S)
- **Screens:** Welcome (13). Settings → Privacy (20), Routines (40), This tablet (27).
- **Rule:** text containers under 600 (#15). Onboarding that doesn't intimidate (#76).
- **What's wrong:** paragraphs fill `widthIn(max = 820.dp)` (Onboarding.kt:74), about 98 characters a line in 13, and `widthIn(max = 720.dp)` in Settings (SettingsScreen.kt:114), about 84 characters a line in 20. The comfortable range for running text is roughly 50–75 characters. Welcome opens with a six-sentence paragraph, the first thing a new household member sees.
- **Fix:**
  - Give paragraph `Text` its own `Modifier.widthIn(max = 600.dp)`, and leave rows and controls at full width.
  - On Welcome, put a short statement on the left and "The internet is used only for:" as icon rows on the right, using the spare 1000 dp of width visible in 13.

### S-06 · Settings pages scroll with no "More below" cue (low, S)
- **Screens:** 20 (the last hostname is cut mid-line), 21 (the next download row is half visible), 27 (the weather paragraph is cut), 41-routine-editor, 47, 49.
- **Rule:** don't hide content (#9, #58). States (#49).
- **What's wrong:** the detail column is `verticalScroll(rememberScrollState())` with no cue (SettingsScreen.kt:110). Home panels use `ScrollCue` (Components.kt:436; HomeScreen.kt:163, :424, :634), so the app has the pattern but doesn't use it here.
- **Fix:** Hoist the `ScrollState`, wrap the column in a `Box`, and add `ScrollCue(state, Modifier.align(BottomCenter), surface = Ink.Card)`. Do the same for the wizard column (Onboarding.kt:74).

### S-07 · The wizard's primary button changes position (low, M)
- **Screens:** 13, 16 (filled button bottom right) against 14, 15 (bottom right says "Skip for now", the step's action is inline at top left).
- **Rule:** primary actions in a stable reach position (#7, #59). Comfort Trap (#90).
- **What's wrong:** Onboarding.kt:125-131 puts "Start", "Next" and "Go to the dashboard" bottom right, but shows `QuietButton("Skip for now")` there on any unfinished step. The step's real action ("Allow Bluetooth to find lights", "Turn on voice") is drawn by the shared `LightsSetup` and `VoiceSetup` inside the content (Setup.kt:159, :316). The code says this is deliberate ("never competes").
- **Why it matters:** after "Start", the bottom-right corner means "go on". An older user tapping there on step 1 skips the lights, and the product is then empty (17). This can be recovered, but it is a poor first ending.
- **Fix:** Let each step publish its primary action, for example `var primary by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }` passed into `LightsSetup(onPrimary = …)`. Render it as the bottom-right `BigButton`, and move "Skip for now" to a `TextButton` next to Back. Settings keeps the inline button.

### S-08 · Two different time-and-days pickers (low, S)
- **Screens:** Alarms (44) against the routine "When" section (41-when, both themes).
- **Rule:** Comfort Trap (#90). Selection over input (#54).
- **What's wrong:**
  - Alarms use a single row "− 07 + : − 00 +" with plain day toggles (no tick, filled when on) and no presets (TimeAndListsUi.kt:343-372).
  - Routines use separate Hour and Minute rows, day chips with a ✓, and "Every day / Weekdays / Weekends" presets (RoutinesScreen.kt:349-377).
  - The same job looks and works differently in two places.
- **Fix:** Extract one `TimeStepper` and one `DaysPicker` (ticked chips plus the three presets) and use them in both places. The presets also help alarms: "Weekdays" is one tap instead of five.

### S-09 · The idle warning uses the lights' amber (low, S)
- **Screens:** idle by day, 11 and 39.
- **Rule:** one meaning per colour, strong colours kept for meaning (#21). UX.md:55.
- **What's wrong:** "⚠ Lights" is drawn in `Ink.Caution` E0A24A (Theme.kt:55; AmbientScreen.kt:113-114), almost the same hue as `lightOn` F2B950, a few lines above "On: Kitchen, Living Room, TV". Glanced at, amber next to the word "Lights" reads as "lights are on". UX.md:157 chose amber deliberately so that the idle screen has no red.
- **Fix:** Keep the ⚠ shape and the word. Draw them in `Ink.Text` by day, so the glyph carries the meaning and amber stays exclusive to lights. Night already uses the night ink (AmbientScreen.kt:113). This keeps "no red on idle".

### S-10 · Nothing moves: panels, the assistant bar and voice effects change in one frame (medium, M)
- **Screens:** 04, 05, 37, 44 (panels with a 60% veil). 06 → 07 → 08 (the bar changes height and content). 08 (Kitchen goes dark under "Kitchen off.").
- **Rule:** micro-animations (#46), motion as trust (#42), designing the peak (#38). The AI convention (#73).
- **What's wrong:** there is no `animate*AsState`, `AnimatedVisibility`, `Crossfade` or `animateContentSize` in ui/ (grep). `SidePanel` appears and disappears instantly (Components.kt:304-316). When voice changes a room, nothing ties the answer to the card it changed. The card fill fade was already raised (critique #2, Tier 1 §7 #1), and this review agrees: it is still not done.
- **Why it matters:** motion shows where something came from and what changed. That matters most for older users and for anyone glancing over from the hob. Answering "Kitchen off." with no visible link to the Kitchen card makes people search the screen.
- **Fix:**
  - `AnimatedVisibility(enter = slideInHorizontally { it } + fadeIn(tween(200)), exit = …)` for `SidePanel`, with the veil fading in.
  - `Modifier.animateContentSize(tween(200))` on the AssistantBar. Together with WALL-6's fixed slot, this stops the grid from jumping.
  - `animateColorAsState(container, tween(200))` on room cards.
  - After a voice or routine change, one 600 ms outline pulse (`Animatable` on border alpha) on each affected card.
  - No bounce and no sparkle. Check that Compose respects the system "Remove animations" setting on Fire OS (unverified). If it doesn't, read `Settings.Global.ANIMATOR_DURATION_SCALE` and skip the animations.

### S-11 · The "none chosen" Apps render shows the loading state, so the empty state has never been reviewed (low, S)
- **Screens:** 22-apps-none-chosen.
- **Rule:** design every state (#49). Empty states (#10).
- **What's wrong:** the render shows only "Loading…" at top left. `AppsScreenshotTest.kt:71` captures the screen before `produceState` has loaded the apps (AppsScreen.kt:96, :102-104). The real empty state ("Pick the apps you use", AppsScreen.kt:146-160) is in the code but not in the review set. The loading state is also bare text.
- **Fix:** In the test, `compose.waitUntil { compose.onAllNodesWithText("Pick the apps you use").fetchSemanticsNodes().isNotEmpty() }` before the shot. Leave the loading text as it is: loading is fast.

### S-12 · "Add a room" asks for typing although a pick list exists (low, S)
- **Screens:** 48. The picture chooser is 28.
- **Rule:** selection over manual input, with "Other" (#54).
- **What's wrong:** adding a room is an `OutlinedTextField` "Room name" plus Add. The app already has 14 room types with pictures (`RoomIcons`, shown in 28: Kitchen, Bathroom, Laundry, Dining, Children, Office, Garage, Terrace, Garden…).
- **Fix:** Above the field, show the room types not yet used as chips with their pictures. One tap creates "Bathroom" with the bathroom picture. The text field stays as the "Other name" fallback. This also sets the picture, which today is only possible from the panel (IA-02).

### S-13 · The wall-switch "heard it" moment is a plain line (low, S)
- **Screens:** 42-routine-button-heard (both themes), after the 24 s listening state in 42-press-button-now.
- **Rule:** design the peak, emotional feedback (#38, #40, #87).
- **What's wrong:** after the user walks to the switch and presses it, success is "Heard: Hall switch, button 2" in `titleMedium`, the same weight as the section labels around it.
- **Fix:** Show it as a row with `Icons.Default.CheckCircle` (in `Ink.Text`, not green, which means timer), the switch name in `headlineSmall`, and the existing ACK tone (voice/Speaker.kt:84). Keep it in place: it is the end of the step.

### S-14 · The routines list has no trigger icons (low, S)
- **Screens:** 40-routines-list (both themes).
- **Rule:** icons make information easier to take in (#32).
- **What's wrong:** each row is three lines of text: name, trigger ("Voice only", "At sunset", "Weekdays at 07:00"), steps. The trigger, which tells routines apart, has no glyph.
- **Fix:** Add a leading 28 dp icon per trigger type: `Mic` (voice), `Schedule` (time), `WbTwilight` (sunrise or sunset), `ToggleOn` or `RadioButtonChecked` (wall switch), using `ListItem(leadingContent = …)`, which also moves the list towards M3.

---

## 4. Where the skill conflicts with M3 or accessibility, and which wins

| Conflict | Skill says | M3 / accessibility / product says | Winner here, and why |
|---|---|---|---|
| Touch target size | 44x44 pt | Android and M3 48 dp. WCAG 2.5.8 24 px minimum. House rule 56 dp | **56 dp on Home, 48 dp minimum elsewhere.** Wet hands, tremor and older users. The only breach is S-01 |
| Number of font sizes and weights | At most 4 sizes, 2 weights (the anti-pattern list allows 3) | The M3 type scale has 15 roles. WCAG 1.4.4 needs text to scale | **M3 roles stay, but each screen uses about 5 steps** (S-04). Sizes stay in `sp` so fontScale works. Never fix sizes to hit a count |
| Monospace numbers | Use a monospace face | One family (the skill's own rule) | **Tabular figures (`tnum`) in the same family.** A monospace face would add a second family and look technical |
| 60/30/10 with a brand accent | Accent at about 10%, plus 5% tints on secondary buttons | The product's colour rule: amber means a light is on and nothing else (UX.md:55). Lit cards were measured as readable without colour vision (UX.md:100) | **The product rule wins.** Measured amber share: 0% (30), 13.7% (01), 17.9% (31), 20.4% (46). The amount of amber should match how many lights are on. Never cap it, and never tint other elements amber |
| Opacity for secondary text | 60–70% opacity | M3 role tokens (`onSurfaceVariant`). WCAG 1.4.3 | **Solid tested tokens.** 60% of Paper's text on white is about 4.6:1, too close to the 4.5:1 limit. Fixed hex values can be asserted in PaletteTest |
| Colour-coded categories | Coloured cards per category | One meaning per colour. WCAG 1.4.1 | **Icons and names, not colour,** tell rooms apart (28, 46) |
| Shadows, glow, inner shadows, blur | Soft tinted shadows, glows, white inner shadows, glass | M3 tonal elevation. WCAG 1.4.11 needs edges of at least 3:1. Always-on screen | **Tonal surfaces with 3:1 edges.** Glows and blur make contrast unpredictable and are invisible from 3 m. Keep none |
| Thumb zone | Primary actions in the bottom third | M3 large-screen layouts put actions near their content. Counter-stand ergonomics | **Stable positions in the comfortable band** (Tier 1 §5) beat "bottom third". The bottom edge is still the easiest place for frequent actions: the assistant bar is right there. Pressing near the top of a stand-mounted tablet can also tip it (unverified for this stand) |
| Peak celebration (sparkle, bounce, badges) | Make peaks memorable | WCAG 2.2.2 / 2.3.3 (motion). Calm-technology rule in UX.md. A shared, ambient screen. Burn-in | **Short, functional motion only** (S-10): 200 ms transitions, one pulse to show what changed, nothing looping, and respect for "Remove animations" |
| Section padding 80–160 | Generous vertical rhythm | One-screen dashboard, no scroll up to six rooms (critique §3) | **The product wins.** Space goes to targets and type, not margins |
| Card padding 24–32 | Baseline | Lit cards have about 9 dp of slack (A11Y-02) | **12–20 dp on room cards** until the measure-and-fall-back card (Tier 1 §7 #3) exists. 24 dp elsewhere |
| 600 px text width | Narrow columns | Large landscape screen | **Adapted to about 600 dp for paragraphs only** (S-05). Controls and lists stay wide |

---

## 5. Top 5 recommendations (priority order)

1. **Undo for alarm and reminder delete** (S-02, medium, S). This is the only finding where a single mis-tap loses someone else's data with no trace. Reuse the list's 6 s undo.
2. **Make a failed command the loudest line on its card** (S-01, medium, S): Retry at 56 dp, an `ErrorOutline` icon, 24 sp text. It finishes the recent "Didn't respond" work (50) to the house's own standard.
3. **Weather icons and a readable weather line** (S-03, medium, S). It is cheap because the icon library is already a dependency, and it answers "do I need a coat?" from across the room.
4. **Functional motion** (S-10, medium, M): panel slide, bar `animateContentSize`, card fill `animateColorAsState` (already asked for in critique #2 and Tier 1 §7 #1), and a one-off pulse on the card a voice command changed. Respect "Remove animations".
5. **Settings scroll cue and 600 dp paragraphs** (S-06 + S-05, low, S). Two small modifier changes that stop content being cut off mid-line and make the Welcome and Privacy text readable for older household members.

Next in line: the shared time and days picker (S-08), the stable wizard primary button (S-07), the 5-step Home type scale with tabular figures (S-04), and pick-a-room-type chips (S-12).
