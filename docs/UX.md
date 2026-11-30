# UX

How the app looks and behaves, the rules that keep it usable from across a kitchen, and what is still open.

**Screenshots.** Every screen is the real Compose UI, rendered off the tablet by the screenshot tests
(`./gradlew :app:testDebugUnitTest`) into `app/build/screenshots/` (not tracked) at 1920x1200 px, which is the
tablet's 1280x800 dp. The few shown here and in the README are copied to [`media/screenshots/`](media/screenshots) by
`scripts/update-screenshots.sh`; run it after a change to one of those screens.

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
| Nothing scrolls on Home for up to six rooms | Two panes: reading on the left (clock, weather, timers, alarms, lists), acting on the right (scenes, rooms, TV) | The six-room screenshots |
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

![Home, Clock first layout, lights on](media/screenshots/80-home-clockfirst-lights-on.png)

**Home.** One card per room: the status word, the switch, and for a lit room − / + and the bar. The scene row; "All
lights off" appears only while a light is on, and becomes "Turn lights back on" for 20 seconds. The TV strip shows
only while the TV is on ("Living room TV · Netflix · paused", Play or Pause, Vol − and Vol +, More, and **What to
watch** for a TV that opens app links); with the TV off, a "TV" button in the scene row switches it on. The strip keeps
one row while its words have room beside the buttons (760 dp, more with larger text: Rooms first and Bands at the normal
size); narrower (Clock first, upright, larger text) the words and What to watch go above and the playback controls
below, Play or Pause widest. The weather is one line that opens a four-day forecast; the last good
forecast is kept, and an old one says "as of 17:36". The left column shows only what is happening: a running timer,
an alarm or reminder within 12 hours, the shopping list. Three layouts (Settings → Display → Home layout): Clock
first (the default, above), Rooms first (below) and Bands, each with a portrait arrangement where it applies.

![Home, Rooms first layout, lights on](media/screenshots/31-home-lights-on.png)

**One tap away.** A room's panel lists each light with its own switch, its level in words, and its bar and white tone
(warm, neutral, cool, daylight) only while it is on. The TV remote has navigation, playback, volume and app shortcuts,
and, for a TV that opens app links, a **What to watch** button and a **Search YouTube** field below them, which it
scrolls to. **What to watch** (from the TV strip, or from the remote in its place) is a wider panel: a search field with
a microphone (hidden with Voice off) whose words fill the field and are looked up at once, top picks before any search
("Popular in Switzerland", "New on streaming", "Updated 09:14"), text cards for the titles (no posters), and a title's
ways to watch: the TV's apps with **Play on TV**, apps the TV has not shown yet with **Try on TV**, and services with no
TV app listed without a button ([TV.md](TV.md#what-to-watch-watchmode)). While the microphone listens the field says
so in the assistant's blue, with the voice level under it, and the microphone becomes **Stop listening**.
Deleting an alarm or reminder offers Undo, as ticking off a list item does.

![A room's panel](media/screenshots/04-room-panel.png)
![The TV remote](media/screenshots/05-tv-remote.png)

**Assistant bar.** A strip under every screen: mic, "Say 'Hey computer'", "Mic on" or "Mic off" in words, and Type.
The example request shows in the first week and for ten minutes after a request it did not understand.

![An answer in the assistant bar](media/screenshots/08-assistant-answer.png)

**Idle and ringing.** Android's screen saver, provided by the app ("Private Assistant clock", `ClockDream`), after the
screen timeout while charging: clock, date, temperature, one quiet "On: Living room, TV" line, the next alarm and
timers on black, drifting slightly each minute, dimmer and warmer at night. A touch, the wake phrase or a ringing
alarm brings the dashboard back. When something rings, what rings ("Pasta timer", the reminder's words) is the
largest text; at night the Stop slab is warm amber with dark text.

![The screen saver](media/screenshots/39-idle-on-line.png)

**Lock screen.** The dashboard shows over Android's lock screen, so lights, the TV, timers, alarms and voice work
without unlocking. Settings, Apps, setup and other apps ask for Android's unlock first. The app's own PIN is used only
on a tablet without a screen lock.

**First run.** Welcome, Lights, TV, Voice, Looking things up, Weather with Units, Home screen, Ready. Nothing touches
the internet before Welcome has been read, and each permission is asked for by the step that needs it. The lookup
step explains On and Off and shows On chosen; leaving it records the choice. A tablet set up before the step existed
is shown it once, on its own. An unfinished step offers "Skip for now"; "Next" appears once the step is done.

![The lookup step of the first run](media/screenshots/15-setup-lookups.png)

**Settings.** Five groups, by who uses them: Overview; Your home (rooms, lights, TV, TV apps with "Add an app the TV
has" from the catalog, routines, this tablet's room, units and clock); Voice (the switch, wake phrase, speech, teaching
it a voice, the opt-in list of what it heard); Display (theme, home layout, voice feedback, screen saver, weather); Tablet & privacy (home screen, the
tablet's assistant, Do Not Disturb access, PIN, privacy, downloads, and Advanced for the installer).
- Overview puts what needs you first, each as a card with its one action, then every part's state in a word or two.
  Lights that don't answer are neutral there: "7 of 8 answering — No signal from Wardrobe. Check the wall switch."
- Theme, Home layout and Voice feedback are chosen by eye: a row of cards, each a small picture of the option drawn
  with the real layout or feedback code, in the current theme (`ui/DisplayChoices.kt`).
- Privacy lists what stays on the tablet and what goes online, and opens **Open-source licences**: the GPL statement
  with where this version's source is, the online sources' attributions, and every notice and licence text read from
  the APK (`ui/Licences.kt`).
- One line of help per control at most; longer explanations behind "About this". Removing a network, the TV or the
  PIN asks first.

![Settings, Overview](media/screenshots/85-settings-overview.png)
![Settings, Privacy](media/screenshots/20-settings-privacy.png)

**Apps.** The household's favourites as large tiles, every installed app A to Z below, and a search field whose
keyboard comes up only when tapped. Press and hold to pin or unpin; Edit does the same for anyone who can't
long-press. **Tablet settings** opens Android's own Settings, which is not among the launcher's apps on the Fire
tablet.

**Themes and icons.** Midnight (blue-black), Dusk (warm brown) and Paper (light). **Automatic** is the default: light
in daylight, dark otherwise, from the forecast's sunrise and sunset (07:00–17:00 without one), using the dark theme
picked last. Each room and scene gets a picture guessed from its name; tap it in a room's panel to change it.

**Your own rooms.** Home starts as Casambi has it: one card per group, the rest under "Other lights". Settings → Rooms
moves lights between rooms, adds, renames, hides and deletes rooms, or gives one light a card of its own. Hidden
lights leave Home and the idle line only: they still answer to voice and routines, and "All lights off" still turns
them off. A card switches its Casambi group with one command only while the room holds exactly that group's lights;
otherwise it switches each light.

**Larger text.** Home, a room's panel, an answer and two Settings pages are also rendered at Android's font scales
1.3 and 2.0, and the TV strip with What to watch in every layout (`WatchFromHomeTest`: the button whole, at least 56 dp,
a named button to TalkBack, beside Play or Pause, Vol −, Vol + and More).

## Voice feedback

What the screen shows from the wake phrase to the answer, readable from the hob. Settings → Display → **Voice
feedback**: Full screen (the default, `VoiceFeedbackStyle.DEFAULT`), Edge glow, Spotlight or Bar only. Code:
`ui/VoiceFeedback.kt` (the shared state model, text, buttons and motion), one file per style (`ui/VoiceWash.kt`,
`ui/VoiceEdgeGlow.kt`, `ui/VoiceSpotlight.kt`), `voice/VoiceDone.kt` (when a reply confirms an action); `AppRoot`
hosts the overlay. `VoiceFeedbackScreenshotTest` renders every state of every style by day and at night.

![Full screen voice feedback: a light turned off](media/screenshots/70-voice-wash-done-paper.png)

- **One state model, three drawings.** Every style draws the same states: wake heard, listening (moving with the
  voice level), heard (the transcript), working, getting ready (a cold model load, with a progress bar), done (a tool
  changed something: the reply at 112 sp in the result's colour), answer (56 sp, paged when long), didn't catch, and
  problem. Amber means a light came on, green a timer, blue anything else, as everywhere in the app. Whether a reply is
  "done" comes from the tool calls made, never from the spoken words.
- **Endings.** A confirmation stays 1.5 s after the tablet stops talking (3 s for a typed request); a mishear or
  problem 5 s; an answer at a reading pace of 400 ms a word. A large **Stop** is on screen in every busy state, a tap
  anywhere does the obvious thing, **Try again** follows a mishear, and **Close** is there once it has finished.
- **Interrupting** (Settings → Voice → Speech → Let me interrupt it, on by default): while it talks, **Stop and
  listen** comes first; a tap or the wake phrase stops speech mid-word and listens.
- **Follow-up** (Settings → Voice → Listen for a follow-up, on by default): after a spoken answer the answer stays on
  screen with a small meter and "Listening for a follow-up…"; nobody speaking ends it quietly. A TV with sound stays
  muted for the whole conversation.
- **Readable from 3 m.** 112 sp is about 3.4 times a 20/20 letter at 3 m, 56 sp 1.7 times, 40 sp 1.2 times; 24 sp
  hints are for reading up close.
- **Night** (22:00–07:00): nothing flashes; fields and edges are dimmed, and the overlay never raises the screen's
  brightness.
- **Remove animations:** each state is a still frame that still looks different; the voice level shows as five
  stepped bars.
- **TalkBack and the rest.** The overlay is a pane titled "Assistant" whose headline announces each state once; it
  shows over the lock screen like the dashboard; a ringing timer, alarm or reminder always wins over it.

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

## History

The UI was reviewed five times between 24 and 28 November 2026: five personas (a non-technical household member, a
voice designer, an accessibility specialist, the installer, a design director), then contrast and themes, a
minimalism round, a Material 3 critique with a WCAG 2.2 AA audit, and a mobile UI checklist. The reviews gave the
rules above: one card per room instead of per-fixture tiles, no scrolling Home, no sliders inside tappable tiles, one
meaning per colour, failures said in words, and permissions asked for by the step that needs them. The reviews, the
"before" screenshots and the voice feedback proposal (three styles compared; Full screen chosen as the default) are
in git history.
