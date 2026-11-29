# UX

How the app looks and behaves, the rules that keep it usable from across a kitchen, and what is still open.

**Screenshots.** Every screen is the real Compose UI, rendered off the tablet by the screenshot tests
(`./gradlew :app:testDebugUnitTest`) into [`ux/proposed/`](ux/proposed) at 1920x1200 px, which is the tablet's
1280x800 dp. Despite its name, that folder holds the current screens. After a test run, restore the images a change
did not mean to alter (`git checkout -- docs/ux/proposed && git clean -fq docs/ux/proposed`). The earlier "before" pictures are in git history (`docs/ux/current/`,
`docs/ux/before-minimal/`, removed 28 November 2026).

What the screen does while the assistant listens, works and answers is in [ux/VOICE-FEEDBACK.md](ux/VOICE-FEEDBACK.md).

## The rules

The household reads the tablet from up to about 3 m away, often with wet or busy hands, and includes older people and
a colour-blind member. These rules come from the reviews (below) and are tested where they can be.

| Rule | Detail | Tested by |
|---|---|---|
| One meaning per colour | Amber is a light that is on, blue the assistant, green a timer, red something that needs attention. Buttons are neutral. Never make amber the theme's primary colour: it would mean everything again | `PaletteTest` |
| Never colour alone | On, off and no signal differ in fill, icon and words ("Off", "On 80%", "1 of 2 on", "No signal") | — |
| Size floors | Nothing on Home under 16 sp or a 56 dp target. Room names 32 sp, room status 24 sp | `TypeScaleTest` (a few steps, every M3 role on one of them) |
| Contrast | Text at least 4.5:1, indicators and edges at least 3:1, in Midnight, Dusk, Paper and Night | `PaletteTest` |
| Words, not glyphs | "Done", not a close icon | — |
| The whole room card is the switch | It toggles the room (the most frequent action), with an M3 `Switch` drawn beside its status. "›" (56 dp) or a long press opens the room's lights | `HomeLogicTest` |
| Brightness is never drag-only | − / + step 10% at 56 dp. The bar moves by how far the finger travels, never jumps to it, and a tap steps 10% towards the tap. A stock `Slider` would jump, so `LevelBar` stays custom | `LevelBarTest` |
| One brightness bar | Everywhere, the level is the luminous fill on a dark inset track, with a handle and a stop dot at 100% | `PaletteTest` |
| Dimming a partly lit room changes only the lit lights | A level sent to an off light turns it on, so "1 of 2 on" sends to each lit light; the group only when every light is lit (`Room.levelTargets`) | `HomeLogicTest` |
| Lights respond at once | A touch shows the state it asked for straight away ("Turning on…"); the lights' report confirms it. A failure reverts and says "Didn't respond" on the card, with Retry (`LightRequests.kt`) | — |
| Faults said once, in words | One line across the top of Home with what to do and a Details button. Lights that don't answer and a forecast that can't be fetched are Settings matters, never a warning on Home or the screen saver | — |
| Nothing scrolls on Home for up to six rooms | Two panes: reading on the left (clock, weather, timers, alarms, lists), acting on the right (scenes, rooms, TV) | `53-home-six-rooms*.png` |
| Back goes one level back | It closes a side panel, leaves an editor, returns from a Settings page to its group, steps back through setup. Only then Home | `BackNavigationTest` |
| Motion explains, never decorates | A panel slides in from its side, a card's fill fades, the card a voice command changed pulses once. Short, eased, no bounce, nothing looping, and nothing at all with "Remove animations" on (`Motion.kt`) | — |
| Night | From 22:00 to 07:00 Home uses the Night palette whatever the theme: softer text, near-black page, lit rooms as dark warm cards with a warm edge. Theme and Night switch only when the dashboard is next shown afresh, so the screen never flips in someone's hands | `HomeLogicTest` |
| Timers people can read | Undo, notices and answers last Android's "time to take action" (`recommendedTimeout`) | — |
| TalkBack | Room cards and light rows are switches with their state in words; the bar reads "Kitchen brightness, 40%" and can be set directly; panels have a pane title; headings are marked; setup errors are announced | `A11ySemanticsTest` |

Decisions the reviewers argued about, settled:

- **A tap on a room card toggles it** rather than opening its lights.
- **Lit cards stay solid amber by day**: that is the state measured as readable across a room and without colour
  vision. Their controls are solid dark instead (9.2:1).
- **Switching the TV off takes two taps**, not a long press: nothing needs a long press.
- **− / + stay on lit cards**: a drag is hard with a tremor or wet hands. An off room shows no brightness controls.

## The screens

**Home** ([nothing on](ux/proposed/30-home-nothing-on.png), [lights on](ux/proposed/31-home-lights-on.png),
[TV playing](ux/proposed/32-home-tv-playing.png), [timer](ux/proposed/33-home-timer-running.png),
[one light without signal](ux/proposed/34-home-fault-one-light.png),
[lights unreachable](ux/proposed/35-home-lights-unreachable.png), [night](ux/proposed/36-home-night.png),
[first week](ux/proposed/38-home-first-week.png), [turning on and didn't respond](ux/proposed/50-home-turning-on-and-didnt-respond.png))

- One card per room: the status word, the switch, and for a lit room − / + and the bar.
- The scene row; "All lights off" appears only while a light is on, and becomes "Turn lights back on" for 20 seconds.
- The TV strip shows only while the TV is on: "Living room TV · Netflix · paused", Play or Pause, Vol − and Vol +, and
  More (Mute, Remote, Turn TV off). With the TV off, a "TV" button in the scene row switches it on.
- The weather is one line ("12° Partly cloudy · Rain 30% · 7–14°") that opens the four-day
  [forecast](ux/proposed/37-forecast.png). The last good forecast is kept on disk; older than about three hours it
  says "as of 17:36" ([Home](ux/proposed/37-home-weather-as-of.png)), and with none it says "Weather unavailable"
  quietly ([Home](ux/proposed/37-home-weather-unavailable.png)).
- The left column shows only what is happening: a running timer with Stop, an alarm or reminder within 12 hours,
  and the shopping list as one row with a large Add. With nothing to show, a single "Alarms and lists" link.
- Three layouts, chosen in Settings → Display → Home layout: [Clock first](ux/proposed/80-home-clockfirst-lights-on.png)
  (the default), Rooms first (the screens above) and [Bands](ux/proposed/81-home-bands-lights-on.png),
  each with a [portrait](ux/proposed/80-home-clockfirst-portrait-nothing-on.png) arrangement where it applies.

**One tap away** ([room panel](ux/proposed/04-room-panel.png), [TV remote](ux/proposed/05-tv-remote.png),
[alarms and lists](ux/proposed/44-alarms-and-lists-midnight.png))

- A room's panel lists each light as a row with its own switch, its level in words, and its bar and white tone
  (warm, neutral, cool, daylight) only while it is on.
- The TV remote has navigation, playback, volume and app shortcuts, and fits without scrolling.
- Deleting an alarm or reminder offers Undo ([deleted](ux/proposed/44-alarm-deleted-undo-midnight.png)), as ticking
  off a list item does.

**Assistant bar** ([listening](ux/proposed/06-assistant-listening.png), [answer](ux/proposed/08-assistant-answer.png))

- A strip under every screen: mic, "Say 'Hey computer'", "Mic on" or "Mic off" in words, and Type. The example
  request shows in the first week and for ten minutes after a request it did not understand.

**Idle and ringing** ([screen saver](ux/proposed/39-idle-on-line.png), [ringing at night](ux/proposed/41-ringing-timer-night.png),
[alarm](ux/proposed/42-ringing-alarm-paper.png), [alarm over the screen saver](ux/proposed/45-ringing-alarm-over-idle.png))

- Android's screen saver, provided by the app ("Private Assistant clock", `ClockDream`), after the screen timeout
  while charging: clock, date, temperature, one quiet "On: Living room, TV" line, the next alarm and timers on
  black, drifting slightly each minute, dimmer and warmer at night. A touch, the wake phrase or a ringing alarm
  brings the dashboard back. Settings → Display → Screen saver says whether it is chosen
  ([page](ux/proposed/65-settings-screen-saver.png)).
- Ringing: what rings ("Pasta timer", the reminder's words) is the largest text; at night the Stop slab is warm amber
  with dark text.

**Lock screen** ([dashboard over it](ux/proposed/63-dashboard-over-lock-screen.png), [setup asks to unlock](ux/proposed/64-setup-unlock-first.png))

- The dashboard shows over Android's lock screen, so lights, the TV, timers, alarms and voice work without unlocking.
  Settings, Apps, setup and other apps ask for Android's unlock first. The app's own PIN is used only on a tablet
  without a screen lock.

**First run** ([welcome](ux/proposed/13-setup-welcome.png), [lights](ux/proposed/14-setup-lights.png),
[voice](ux/proposed/15-setup-voice.png), [lookups](ux/proposed/15-setup-lookups.png),
[weather and units](ux/proposed/15-setup-weather-units.png), [ready](ux/proposed/16-setup-ready.png))

- Welcome, Lights, TV, Voice, Looking things up, Weather with Units, Home screen, Ready. Nothing touches the internet
  before Welcome has been read. Each permission is asked for by the step that needs it.
- The lookup step explains On and Off and shows On chosen; leaving it records the choice. A tablet set up before the
  step existed is shown it once, on its own.
- An unfinished step offers "Skip for now"; "Next" appears once the step is done.

**Settings** ([overview](ux/proposed/85-settings-overview.png), [needs you](ux/proposed/85-settings-overview-needs-you.png),
[silent lights](ux/proposed/85-settings-overview-silent-lights.png), [your home](ux/proposed/85-settings-home.png),
[voice](ux/proposed/85-settings-voice.png), [display](ux/proposed/85-settings-display.png),
[tablet & privacy](ux/proposed/85-settings-tablet.png))

- Five groups, by who uses them: Overview; Your home (rooms, lights, TV, TV apps, routines, this tablet's room, units
  and clock); Voice (the switch, wake phrase, speech, teaching it a voice, the opt-in list of what it heard); Display
  (theme, home layout, voice feedback, screen saver, weather); Tablet & privacy (home screen, the tablet's assistant,
  Do Not Disturb access, PIN, privacy, downloads, and Advanced for the installer).
- Overview puts what needs you first, each as a card with its one action, then every part's state in a word or two.
  Lights that don't answer are neutral there: "7 of 8 answering — No signal from Wardrobe. Check the wall switch."
- Theme, Home layout and Voice feedback are chosen by eye: a row of cards, each a small picture of the option drawn
  with the real layout or feedback code, in the current theme ([home layout](ux/proposed/87-settings-home-layout-midnight.png),
  [voice feedback](ux/proposed/87-settings-voice-feedback-midnight.png), `ui/DisplayChoices.kt`).
- [Units and clock](ux/proposed/85-settings-units.png): Metric or US, and the clock as Like the tablet (the default),
  24-hour or 12-hour ([Home in 12-hour](ux/proposed/90-home-clock-12-hour.png)).
- Advanced → [News feed](ux/proposed/90-settings-news-feed-midnight.png): publishers' own feeds under their language,
  or a custom https address.
- Privacy → [Open-source licences](ux/proposed/85-settings-licences.png): the GPL statement with where this version's
  source is, the online sources' attributions, and every notice and licence text as plain text read from the APK, a
  page of 300 lines at a time ([a text open](ux/proposed/85-settings-licence-gpl.png), `ui/Licences.kt`).
- One line of help per control at most; longer explanations behind "About this". Removing a network, the TV or the
  PIN asks first.

**Apps** ([favourites and every app](ux/proposed/86-apps.png), [searching](ux/proposed/86-apps-searching.png),
[editing](ux/proposed/86-apps-editing.png), [tablet settings](ux/proposed/86-apps-search-settings.png))

- The household's favourites as large tiles, every installed app A to Z below, and a search field whose keyboard
  comes up only when tapped. Press and hold to pin or unpin; Edit does the same for anyone who can't long-press.
- **Tablet settings**, beside Edit, opens Android's own Settings, which is not among the launcher's apps on the Fire
  tablet. A search for "settings", "wifi", "bluetooth" or "android" puts it first.

**Themes and icons** ([Midnight](ux/proposed/23-theme-midnight.png), [Dusk](ux/proposed/23-theme-dusk.png),
[Paper](ux/proposed/23-theme-paper.png), [icon chooser](ux/proposed/28-room-icon-chooser.png))

- Midnight (blue-black), Dusk (warm brown) and Paper (light). **Automatic** is the default: light in daylight, dark
  otherwise, from the forecast's sunrise and sunset (07:00–17:00 without one), using the dark theme picked last.
- Each room and scene gets a picture guessed from its name (whole words, in a fixed order); tap the picture in a
  room's panel to change it.

**Your own rooms** ([Home](ux/proposed/46-home-own-rooms.png), [editor](ux/proposed/47-room-editor-midnight.png),
[add](ux/proposed/48-room-editor-add.png), [hidden](ux/proposed/49-room-editor-hidden.png))

- Home starts as Casambi has it: one card per group, the rest under "Other lights". Settings → Rooms (also "Edit
  rooms" at the foot of a room's panel) moves lights between rooms, adds, renames, hides and deletes rooms, or gives
  one light a card of its own.
- Hidden lights leave Home and the idle line only. They still answer to voice and routines, and "All lights off"
  still turns them off.
- Voice and routines use the same rooms. A card switches its Casambi group with one command only while the room
  holds exactly that group's lights; otherwise it switches each light.

**Larger text** ([Home at 1.3](ux/proposed/52-text-13-home.png), [at 2.0](ux/proposed/52-text-20-home.png),
[room panel at 2.0](ux/proposed/52-text-20-room-panel.png), [six rooms](ux/proposed/53-home-six-rooms-text-13.png))

## How it got here

1. **First review** (24 November 2026): five personas (a non-technical household member, a voice designer, an
   accessibility specialist, the installing owner, a design director). Found a wall of per-fixture tiles, a
   scrolling dashboard, sliders inside tappable tiles, amber meaning everything, silent failures and every
   permission at launch. The redesign gave one card per room and the two panes. After:
   [Home](ux/proposed/01-home.png).
2. **Second review and themes**: contrast measured, no-signal rooms made distinct, the assistant bar fixed in height,
   the weather fetch moved after Welcome, Android's place lookup removed (it would send the position to a third party),
   status lines that could be false given their own wording, three themes.
3. **Minimalism round**: the screen shows what is happening and nothing else. After:
   [Home](ux/proposed/32-home-tv-playing.png), [fault](ux/proposed/35-home-lights-unreachable.png),
   [idle](ux/proposed/39-idle-on-line.png).
4. **Material 3 critique and a WCAG 2.2 AA audit**: one bar polarity, visible switches, lit-only dimming, layered
   Back, lights that respond at once, the launcher's duties (Home key, screen saver, lock screen), the semantics pass.
5. **Review against a mobile UI design checklist**: motion, a smaller type scale, alarm undo, weather icons, a
   56 dp Retry, a scroll cue on Settings pages.

The full reviews are in git history (`docs/ux/UX-CRITIQUE-M3.md`, `UX-TIER1-AUDIT.md`, `UX-SKILL-REVIEW.md`, deleted
on 28 November 2026).

## Still open

From the reviews, checked against the code on 28 November 2026:

- **The room panel gives less control than the card**: no room-wide switch, brightness or white tone, colour only by
  voice, and the panel covers the card it changes. The proposal was a room detail that replaces the room grid in
  the right pane.
- **The theme is not on M3's colour roles**: container roles are collapsed into one tone, and amber lives outside
  `MaterialTheme`. The proposal was an extended `LightColors` role group, tonal buttons and `Shapes`.
- **Stop on the ringing screen stops everything that rings.** It should end the item shown, with a separate
  "Stop all".
- **Two different time pickers**: alarms use one row with plain day toggles, routines separate rows with ticked days
  and presets (Every day, Weekdays, Weekends). One `TimeStepper` and one `DaysPicker` would serve both.
- **The wizard's bottom-right button changes meaning**: "Start" and "Next" there, but "Skip for now" on an unfinished
  step, where the step's own action is inline. An older user tapping there on Lights skips the lights.
- **Adding a room needs typing**, although the app has 14 room types with pictures that could be one-tap choices.
- **The routines list has no trigger icons** (voice, time, sunrise or sunset, wall switch).
- **The PIN pad ignores a hardware keyboard.**
- Changing the theme between 22:00 and 07:00 shows nothing until morning, because Night overrides it.
- With Paper, the screen goes from cream to the black screen saver every time it idles; an ambient light sensor
  would be a better trigger for Automatic and Night than the clock.
- The kitchen and hall pictures are not obvious without their names.
- A connection log on the privacy page, so its claims can be checked on the tablet.
- Homes with more than six rooms scroll the room grid.
