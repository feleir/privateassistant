# UX review and redesign

The first UI was reviewed by five personas, redesigned, then critiqued again by three reviewers, and the must-fix findings of that second round were applied. Every screenshot here is the real app rendered off-device by `./gradlew :app:testDebugUnitTest`; none of it has been used on a tablet yet.

Before: [`ux/current/`](ux/current). After: [`ux/proposed/`](ux/proposed).

| Before | After |
|---|---|
| ![Old dashboard](ux/current/02-dashboard.png) | ![New home](ux/proposed/01-home.png) |

## Who reviewed it

| Round | Persona | Looked at |
|---|---|---|
| 1 | Marta, non-technical household member | Everyday use in passing, wet hands, across the room, children and guests |
| 1 | Voice interaction designer | Listening, working and answering states, failures, idle screen |
| 1 | Accessibility specialist | A 72-year-old visitor and a colour-blind household member |
| 1 | The owner who installs it | First run, permissions, downloads, diagnosing faults |
| 1 | Visual design director | Layout, hierarchy, type, colour, components |
| 2 | Family user + accessibility | The redesign, with measured contrast ratios |
| 2 | Design director + voice designer | The redesign |
| 2 | Installing owner | Setup flow, status and privacy claims, checked against the code |

## What the first round found

All five agreed on the core problems:

- A wall of per-fixture tiles: no way to switch a room or everything, and no answer to "is anything on in the bedroom?".
- The dashboard scrolled, with the TV below the fold.
- A thin slider inside a tappable tile: a near miss toggled the light or set it to 3%.
- Only the clock was readable from across the room; light state was 12 sp.
- Amber meant everything; "unreachable" looked like "off".
- Voice state was a small caption on one screen; failures were silent.
- All permissions were demanded at launch, before any explanation.
- Settings mixed everyday items with developer tools; nothing showed whether the home was healthy.
- No idle or night behaviour for an always-on screen.

## The design

**Home** ([01](ux/proposed/01-home.png), [02](ux/proposed/02-home-scene-and-timer.png), [03](ux/proposed/03-home-all-off-undo.png))

- Left pane is for reading: clock, weather with three days ahead, timers, warnings. Right pane is for acting: scenes, rooms, TV.
- One card per room. The whole card is the switch, with an M3 switch drawn beside its status, and an off card says "Tap to turn on". − and + step 10%; the bar between them moves by a sideways drag, and a tap on it steps 10% towards the tap. The control row swallows taps, so a near miss never switches the room.
- Nothing scrolls for up to six rooms.
- "All lights off" becomes "Turn lights back on" for 20 seconds.
- Pause and volume for the TV are always on screen. Switching it off takes two taps rather than a long press.

**One tap away** ([04](ux/proposed/04-room-panel.png), [05](ux/proposed/05-tv-remote.png))

- A room's panel lists each light with its own switch, brightness, and white tone (warm, neutral, cool, daylight) where the fitting supports it.
- The TV remote panel has navigation, playback, volume and app shortcuts, and fits without scrolling.

**State language**

- One meaning per colour: amber is a light that is on, blue is the assistant, green is a timer, red needs attention. Buttons are neutral.
- On, off and no signal differ in fill, outline, icon and wording ([10](ux/proposed/10-home-lights-not-responding.png)), never in hue alone.
- Nothing on Home is under 16 sp or a 56 dp target. Room names are 32 sp.
- Measured contrast: dark text on amber 9.2:1; controls on amber are solid dark with amber marks at the same ratio; the "off" outline 5.2:1; secondary text 7.0:1.

**Assistant** ([06](ux/proposed/06-assistant-listening.png), [07](ux/proposed/07-assistant-working.png), [08](ux/proposed/08-assistant-answer.png), [09](ux/proposed/09-assistant-didnt-catch.png))

- A bar under every screen, in a slot of fixed height so nothing moves when it wakes.
- Idle names the wake phrase and says "Mic on" in words. Listening fills blue with large text and a meter that moves with your voice. Working shows what was heard and a moving bar. The answer is large text with what you said beneath.
- A mishear says so and reopens the microphone once by itself, so it can be corrected from across the room. A second tone marks the end of listening.
- Answers clear after 12 seconds.

**Idle** ([11](ux/proposed/11-idle-day.png), [12](ux/proposed/12-idle-night.png), [45](ux/proposed/45-ringing-alarm-over-idle.png))

- Android's screen saver, provided by the app ("Private Assistant clock"), after the screen timeout while charging: clock, date, temperature, what is on, the next alarm and timers on black, drifting slightly each minute. Dimmer and warmer between 22:00 and 07:00. A problem is still shown as one line. A touch, the wake phrase or a ringing alarm brings the dashboard back.
- Settings → Display → Screen saver says whether it is the chosen screen saver and opens Android's setting ([65](ux/proposed/65-settings-screen-saver.png)).

**Lock screen** ([63](ux/proposed/63-dashboard-over-lock-screen.png), [64](ux/proposed/64-setup-unlock-first.png))

- The dashboard shows over Android's lock screen, so lights, the TV, timers, alarms and voice work without unlocking. Settings, Apps, setup and other apps ask for Android's unlock; Apps and Settings carry a padlock until then. The app's PIN is used only on a tablet without a screen lock.

**First run** ([13](ux/proposed/13-setup-welcome.png)–[17](ux/proposed/17-home-nothing-set-up.png))

- Welcome, Lights, TV, Voice, Looking things up ([lookups](ux/proposed/15-setup-lookups.png)), Weather with Units ([weather](ux/proposed/15-setup-weather-units.png)), Home screen, Ready. The lookup step explains On and Off and shows On chosen; leaving it writes the choice. A tablet set up before it existed is shown that step once, on its own, with "Done". Each permission is requested by the step that needs it; a permission Android will no longer ask for leads to system settings and is noticed on return.
- Nothing touches the internet before the Welcome screen has been read.
- An unfinished step offers "Skip for now"; "Next" appears only once the step is done.
- Turning voice on, allowing the microphone and downloading 258 MB are three separate, stated actions.

**Settings** ([overview](ux/proposed/85-settings-overview.png), [needs you](ux/proposed/85-settings-overview-needs-you.png), [silent lights](ux/proposed/85-settings-overview-silent-lights.png), [your home](ux/proposed/85-settings-home.png), [voice](ux/proposed/85-settings-voice.png), [display](ux/proposed/85-settings-display.png), [tablet & privacy](ux/proposed/85-settings-tablet.png))

- Five groups, by who uses them: Overview; Your home (rooms, lights, TV, TV apps, routines, this tablet's room, units and clock); Voice (the switch, wake phrase, speech, and the opt-in list of what it heard: [on](ux/proposed/89-settings-voice-heard-on.png), [the list](ux/proposed/89-settings-voice-heard-list.png), [cleared](ux/proposed/89-settings-voice-heard-empty-paper.png)); Display (theme, voice feedback, screen saver, weather); Tablet & privacy (home screen, the tablet's assistant, Do Not Disturb access, PIN, privacy, downloads, and Advanced for the installer). A group's page is a short list of rows, each with its value; a row opens its page, with the way back above its title.
- Overview puts what needs you first: real faults and permission requests, each as a card with its one action. Below, every part's state at a glance in a word or two ("8 lights", "Connected"); a tile explains itself only when something is not simply working. The same health list feeds the warning on Home.
- Lights that don't answer are a Settings-only matter, and even there neutral: "7 of 8 answering — No signal from Wardrobe. Check the wall switch." on their tile and under Lights, never an action card. "Connecting" and "TV off or asleep" are neutral too.
- Choices about how the screen looks are made by eye. Theme, Home layout and Voice feedback are each a row of cards with a small picture of the option, its name below, and the chosen one ringed in the text colour with a tick; a screen reader hears the name, what it does and "selected". Home layout's pictures are drawn from the layout code's own measures (`HomeGeometry`). Voice feedback's are drawn with the real feedback's drawing over the household's layout. Both use the current theme. The cards wrap two to a row on a narrow page ([home layout](ux/proposed/87-settings-home-layout-midnight.png), [in Paper](ux/proposed/87-settings-home-layout-paper.png), [voice feedback](ux/proposed/87-settings-voice-feedback-midnight.png), [in Paper](ux/proposed/87-settings-voice-feedback-paper.png), [over Rooms first in Dusk](ux/proposed/87-settings-voice-feedback-rooms-first-dusk.png), [narrow](ux/proposed/87-settings-voice-feedback-narrow.png)). The code is in `ui/DisplayChoices.kt`.
- Settings → Your home → Units and clock: below the Units choice, Like the tablet (the default, which names what the tablet uses), 24-hour or 12-hour, as chips. It shares the page with Units, both being household formats, because Display has no room for another row without scrolling. Every clock on screen and every time it says follows it; in 12-hour the big clocks draw AM/PM smaller beside the digits ([units and clock](ux/proposed/85-settings-units.png), [Home in 12-hour](ux/proposed/90-home-clock-12-hour.png)).
- Settings → Tablet & privacy → Advanced → News feed: publishers' own feeds as chips under their language (English, Español (España)), and "Custom address…" with the old https field ([news feed](ux/proposed/90-settings-news-feed-midnight.png)).
- One line of help per control at most; longer explanations are behind "About this". Removing a network, TV or the PIN asks first; removing a download is an ordinary button.
- The privacy page lists exactly what uses the internet, and was corrected against the code in round two.

**Apps** ([favourites and every app](ux/proposed/86-apps.png), [searching](ux/proposed/86-apps-searching.png), [editing](ux/proposed/86-apps-editing.png), [none pinned](ux/proposed/86-apps-none-chosen.png), [Paper](ux/proposed/86-apps-paper.png))

- One page: the household's favourites as large tiles on top, every installed app A to Z below, and a search field whose keyboard comes up only when it is tapped.
- Press and hold any app to pin or unpin it. Edit (for anyone who can't long-press) marks every app, pins with a tap, and adds arrows to reorder the favourites.
- **Tablet settings** is a quiet button with the settings mark, beside Edit. Android's own Settings is not among the launcher's apps on the tablet, and this app's Settings is not where Wi-Fi or Bluetooth live. A search for "settings", "wifi", "bluetooth" or "android" puts it first, as a card that says what it holds ([searching for settings](ux/proposed/86-apps-search-settings.png)). It opens like any other app: Android's unlock comes first if the tablet has locked, and Android's Settings keeps its own PIN prompts.

## What the second round changed

- No-signal rooms were still amber with stale brightness; they are now dark with a red outline and no brightness controls.
- Controls on amber cards were nearly invisible (1.3:1); they are now solid dark.
- The assistant bar growing shifted every control by a few pixels; its height is now fixed.
- Listening, working and answering looked alike at a distance; each now differs in fill, size and icon.
- Recovery from a mishear needed a tap; it now listens again once.
- The weather lookup ran before the Welcome screen; it now starts at the Weather step.
- Measured location was being turned into a town name through Android's place lookup, which would send it to a third party; that lookup is removed.
- Several status lines could be false (Bluetooth off, permission revoked, models still downloading, forecast not yet fetched); each now has its own wording.
- The answer screenshot contradicted the screen because the test fixture ignored the command; it now applies it.

## Where reviewers disagreed

- **Tap on a room card.** The family reviewer wanted it to toggle the room; the design director wanted it to open the lights. It toggles, because that is the most frequent action, and the lights panel has its own button.
- **Solid amber cards.** The design director found them too dominant and suggested a dark card with an amber edge. They stay solid: it is the state that was measured as readable across a room and without colour vision. Their controls were darkened instead.
- **Switching the TV off.** One reviewer asked for press-and-hold; accessibility asked that nothing need a long press. It is two taps.

## Themes and icons, and their critique round

Added after the main redesign, then reviewed by the design director, the accessibility specialist and the family user.

**Themes** ([Midnight](ux/proposed/23-theme-midnight.png), [Dusk](ux/proposed/23-theme-dusk.png), [Paper](ux/proposed/23-theme-paper.png), [picker](ux/proposed/27-settings-appearance.png))

- Three themes: Midnight (blue-black), Dusk (warm brown) and Paper (light). A fourth, Graphite, was dropped after two reviewers found the dark themes indistinguishable from across a room.
- **Automatic is the default**: light in daylight, dark otherwise, using the forecast's sunrise and sunset (07:00–17:00 without one). It changes only when the dashboard is next shown afresh (after the screen saver, or Home), so the screen never flips in someone's hands. It uses whichever dark theme was picked last.
- A test checks every theme against contrast thresholds. The critique found pairings the first version of the test let through, and those are now covered.

**Icons** ([chooser](ux/proposed/28-room-icon-chooser.png))

- Each room gets a picture guessed from its name; tapping the picture in the room's panel changes it. Each scene gets one from its name.
- The app has a proper icon for the tablet's app list.

**What the critique changed**

- In Paper, a lit amber card was only 1.55:1 against the page. Lit rooms there now have a dark edge and a deeper amber.
- The status bulb grew from 22 to 32 dp and the status text to 24 sp, since after the icons they carry on/off together with the card's fill.
- Outlined buttons had an edge of about 1.5:1 in every theme; they now use the outline colour (at least 3:1).
- "Selected" was drawn four different ways. It is now one: filled with the text colour, plus a tick, everywhere.
- A selected scene keeps its picture.
- When the tablet itself loses the lights (Bluetooth off), rooms are greyed as "Not connected" with one warning, instead of every card turning red ([26](ux/proposed/26-theme-paper-no-signal.png)).
- Icon guesses matched substrings: "Garden" got a sofa (it contains "den") and "Master bathroom" a bed. They now match whole words in a deliberate order.
- The icon chooser opened below the visible area; it now opens at the top of the panel.
- The "tap to turn off" hint disappears after the cards have been tapped eight times.

**Left for later**

- With Paper, the screen goes from cream to the black idle clock every time it idles.
- The kitchen and hall pictures are still not obvious without their names.
- An ambient light sensor would be a better trigger for Automatic than sunrise and sunset.
- Status dots on the Status page are still colour-coded (words sit beside them).

## Minimalism round

Four reviews of Home and the idle screens (design director, family glance test, calm technology, accessibility) were merged into one list. The aim: the screen shows what is happening and nothing else, without losing a labelled, tappable control for anything people do often.

Before: [`ux/before-minimal/`](ux/before-minimal). After: [`ux/proposed/`](ux/proposed).

| Before | After |
|---|---|
| ![Home before](ux/before-minimal/01-home.png) | ![Home with the TV playing](ux/proposed/32-home-tv-playing.png) |
| ![Fault before](ux/before-minimal/10-home-lights-not-responding.png) | ![Lights unreachable](ux/proposed/35-home-lights-unreachable.png) |
| ![Timer and list before](ux/before-minimal/40-home-shopping-list-and-timer-paper.png) | ![Timer, alarm and list](ux/proposed/33-home-timer-running.png) |
| ![Idle before](ux/before-minimal/11-idle-day.png) | ![Idle with the On line](ux/proposed/39-idle-on-line.png) |
| ![Ringing before](ux/before-minimal/41-ringing-timer-midnight.png) | ![Ringing at night](ux/proposed/41-ringing-timer-night.png) |

More states: [nothing on](ux/proposed/30-home-nothing-on.png), [lights on](ux/proposed/31-home-lights-on.png), [one light without signal](ux/proposed/34-home-fault-one-light.png), [night](ux/proposed/36-home-night.png), [forecast](ux/proposed/37-forecast.png), [first week](ux/proposed/38-home-first-week.png), [Paper](ux/proposed/23-theme-paper.png), [ringing alarm](ux/proposed/42-ringing-alarm-paper.png).

**What changed, and who asked**

- **Room cards** (design director, family). The whole card still toggles. The "N lights" pill became a "›" button (56 dp, "Open Kitchen" to TalkBack) to the per-light panel; a long press opens it too. The status is always a word at 24 sp: "Off", "On 80%", "1 of 2 on". Off rooms show no brightness controls; lit rooms keep − / + and the bar, which no longer repeats "Off" or a percentage already in the status. Off cards lost their outline: one tonal surface, amber only for lit rooms. The tap hint goes after the first tap instead of the eighth.
- **Brightness drag** (accessibility, bug). Dragging moved the level to wherever the finger landed. It now moves by how far the finger travels, from the current level (`levelAfterDrag`, tested in `HomeLogicTest` and `LevelBarTest`).
- **Faults said once** (calm technology, family). One line across the top of Home, in words, with what to do and a 56 dp Details button to the right Settings page; the separate warning card is gone. A room with a fault shows ⚠ and "No signal" beside its status, nothing more. When the lights are lost as a whole (Bluetooth, out of range) the line reads "Lights unreachable … Fix" and the cards say a neutral "Unavailable" instead of repeating "Not connected". The idle screen shows at most an amber ⚠ and one word; no red anywhere.
- **TV** (design director, calm technology). The strip shows only while the TV is on or its state is not known yet. It reads "Living room TV · Netflix", with a larger filled Play/pause, Vol − and Vol +, and More (Mute, Remote, Turn TV off). With the TV known to be off, a "TV" button in the scene row is the touch path to switching it on, because the remote panel has no power key.
- **Weather** (family). Three forecast tiles became one line, "12° Partly cloudy · Rain 30% · 7–14°", with the rain chance before the range. Tapping it opens the four-day forecast.
- **Weather that can't be fetched** (owner, on the tablet). Wi-Fi is often not back yet after a restart or a wake, so a failed forecast is a Settings matter, like silent lights: never a warning on Home or the screen saver. The last good forecast is kept on disk and shown at once after a restart; older than about three hours it says "as of 17:36" ([Home](ux/proposed/37-home-weather-as-of.png), [forecast](ux/proposed/37-forecast-as-of.png)). With none at all, Home and the screen saver say "Weather unavailable" quietly ([Home](ux/proposed/37-home-weather-unavailable.png), [screen saver](ux/proposed/37-idle-weather-unavailable.png)). Settings → Status says why and when the last forecast arrived ([unreachable](ux/proposed/37-settings-weather-unreachable.png), [last forecast](ux/proposed/37-settings-weather-last-forecast.png)). A failure is retried after 10 s, 30 s, then every minute, and at once when the network comes back.
- **Assistant bar** (calm technology, accessibility). A 72 dp strip: mic, "Say 'Hey computer'", "Mic on"/"Mic off" in words, Type. The example request shows in the first week (a new `firstUseAtMillis` setting) and for ten minutes after a request it did not understand. It grows only to show an answer.
- **Scenes** (design director). Tonal chips without outlines; the chosen one keeps its tick. "All lights off" appears only while a light is on (or as "Turn lights back on" while undo is possible).
- **Left column** (calm technology). Only what is happening: a running timer (large, with Stop), an alarm or reminder within 12 hours ("Alarm 7:00 tomorrow"), and the shopping list as one row, "Shopping · 4 items", with a large Add. Tapping the row opens the whole list. With nothing to show it is a single quiet "Alarms and lists" link, so alarms stay reachable by touch. A "More below" cue appears whenever this column or a large room grid is clipped.
- **Night Home** (calm technology). From 22:00 to 07:00 Home uses a Night palette whatever theme was chosen: softer text, a near-black page, and lit rooms as dark warm cards with a warm edge and warm words instead of amber slabs. Its contrast is tested like the other themes'. Like sunset changes, the switch waits until the dashboard is next shown afresh (after the screen saver, or Home).
- **Idle** (family). One quiet line, "On: Living room, TV", when anything is on, and the next alarm within 12 hours. Otherwise unchanged.
- **Ringing** (family). What is ringing ("Pasta timer", "Gym", the reminder's words) is the largest text; the clock is small at the top. At night the Stop slab is warm amber with dark text (7:1), not white.
- **Rail** unchanged: its labels are needed.

**The one disagreement: − / + on room cards.** The calm-technology and design-director reviews wanted the step buttons gone, leaving a drag-only bar, so a lit card is as quiet as an off one. Accessibility refused: a drag is hard with a tremor or wet hands, and the step buttons are the precise, one-tap way to change brightness. Resolved by showing them only where they can do something: an off room has no brightness controls at all, a lit room keeps − / + at 56 dp beside the bar. Brightness is never drag-only.

**Checked against the accessibility rules**

- Targets: every new control is at least 56 dp (chevron, − / +, Details/Fix, weather line, TV buttons and menu items, Add, Type, mic).
- Text: nothing under 16 sp; room status words 24 sp.
- Contrast: unchanged themes still pass `PaletteTest`; the Night palette, the night lit-room colours and the night Stop slab are checked in `HomeLogicTest`.
- Two ways: on/off is fill, bulb glyph and the status word; faults are ⚠ and words; the mic is a dot and "Mic on"/"Mic off".
- TalkBack: room cards are switches with a state description ("1 of 2 on"); the brightness bar is its own node; the chevron reads "Open Kitchen".
- Nothing new hides by itself; actions fire on release, not on touch-down; snackbars stay 10 s.

**Left for later**

- The "Turn lights back on" undo still disappears after 20 seconds, and the list's tick-off undo after 6; both predate this round.
- Changing the theme in Settings between 22:00 and 07:00 shows no change on screen until morning, because Night overrides it.
- The More menu is not in a screenshot: Robolectric does not capture popups in the root image.

## Your own rooms

([Home](ux/proposed/46-home-own-rooms.png), [editor](ux/proposed/47-room-editor-midnight.png), [Paper](ux/proposed/47-room-editor-paper.png), [add](ux/proposed/48-room-editor-add.png), [hidden](ux/proposed/49-room-editor-hidden.png))

Home starts as Casambi has it: one card per group, the rest under "Other lights". Settings → Rooms (also "Edit rooms" at the foot of a room's panel) changes that.

- One chip per room, as on Home, then "Hidden from Home" and "Add room". The chosen room lists every light as a 72 dp tick row that says where the light is now ("In Kitchen"). Ticking moves a light here; a light is in one room at a time. The room's own lights are listed first, and rows keep their place while being ticked.
- Rename, Hide from Home / Show on Home, and Delete room (only for rooms you made or renamed; their lights go back to their Casambi groups). Unticking a light sends it back to its group, or to Other lights when it was in its own group's room.
- "Add room" takes a name, then you tick its lights. "Or give one light a card of its own" puts a single light on Home by itself in one tap.
- Hidden lights leave Home and the idle line only. They still answer to voice and routines, and "All lights off" still turns them off, so hiding a card never makes a light unreachable.
- Voice and routines use the same rooms: "turn off the reading corner" works once that room exists, and a routine step can target a room or one light.
- A card switches its Casambi group with one command only while the room holds exactly that group's lights; once you move a light in or out, it switches each light instead, so a light you moved elsewhere never follows its old group.

## Lights made legible (M3 critique, phase 1)

From [`ux/UX-CRITIQUE-M3.md`](ux/UX-CRITIQUE-M3.md) §6 phase 1. Renders: [lights on](ux/proposed/31-home-lights-on.png), [night](ux/proposed/36-home-night.png), [first week](ux/proposed/38-home-first-week.png), [room panel](ux/proposed/04-room-panel.png), [Paper panel](ux/proposed/25-theme-paper-room-panel.png), [own rooms](ux/proposed/46-home-own-rooms.png).

- **One brightness bar** (critique #1). On a lit day card the level used to be the *dark* part, and in the panel and at night the *bright* part. Now it is the same everywhere: a dark inset pill with the level as the luminous fill inside it (amber by day, the warm edge colour at night), a handle at the edge of the fill that widens while dragging, and a stop dot at 100%. `PaletteTest` checks fill against track (≥ 3:1) and the percentage on either part (≥ 4.5:1) in every theme including Night.
- **The bar answers a tap** (critique #1). The relative drag stays (no jump to the finger), but a tap now steps 10% towards it, the same step as − / +, instead of doing nothing. A tap on the handle itself changes nothing.
- **No snap back** (critique #2, the part that is UI only). After a drag, tap or − / +, the bar and the light's "35%" show the new level at once and hold it until the lights report it, or 2.5 s pass. Quick − / + taps step on from what is shown, so they no longer resend the old level. Pending, failed and Retry states are phase 2.
- **A visible switch** (critique #3, #4). Each room card shows an M3 `Switch` (bulb in the thumb, dark track and amber thumb on a lit card) beside "On 80%"; the whole card stays the touch target and the one TalkBack switch. Off cards always say "Tap to turn on"; lit cards still say "Tap the card to turn off" only until the first tap. In the room panel each light is a list row with a trailing `Switch` (the whole 72 dp row toggles), its level or "Off" or "No signal" in words, and its bar and white tone only while it is on. The panel shows "More below" when a light is cut off.
- **Dimming a partly lit room changes only the lit lights** (critique #7). A level sent to an off light turns it on, so "1 of 2 on" dimmed used to light the other one. Brightness now goes to the lit lights one by one; the Casambi group is used only when every light is lit (`Room.levelTargets`, `HomeLogicTest`).
- **System Back goes one level back** (critique #5). It closes any side panel (room, TV remote, alarms and lists, forecast), leaves Apps' editing and clears its search, leaves the routine editor and a room rename, returns from a Settings page to its group and from a group to Overview, and steps back through setup. Only then does it go to Home, and on Home it does nothing. `BackNavigationTest` covers the room panel and Settings.
- TalkBack: the bar reads "Kitchen brightness, 40%" and can be set directly; the card and light rows are switches with their state in words.

## Not done

Raised by reviewers and left for later:

- A connection log on the privacy page, so the privacy claims can be checked on the device.
- Highlighting the room a voice command changed, and undo for single voice commands.
- Voice use at night currently brings back the full dashboard at full brightness; it should answer over the idle clock.
- Night mode by ambient light sensor instead of fixed hours.
- The first touch on the idle screen only wakes it.
- Mute and play/pause do not show the TV's current state.
- Side panels cut across the room cards instead of aligning to the right pane.
- Hiding Settings from children.
- Homes with more than six rooms scroll the room grid.
