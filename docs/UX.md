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
- One card per room. The whole card is the switch and says so ("Tap to turn off"). − and + step 10%; the bar between them only responds to a sideways drag. The control row swallows taps, so a near miss never switches the room.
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

**Idle** ([11](ux/proposed/11-idle-day.png), [12](ux/proposed/12-idle-night.png))

- After two minutes: clock, date, temperature and timers on black, drifting slightly each minute. Dimmer and warmer between 22:00 and 07:00. A problem is still shown as one line.

**First run** ([13](ux/proposed/13-setup-welcome.png)–[17](ux/proposed/17-home-nothing-set-up.png))

- Welcome, Lights, TV, Voice, Weather, Home screen, Ready. Each permission is requested by the step that needs it; a permission Android will no longer ask for leads to system settings and is noticed on return.
- Nothing touches the internet before the Welcome screen has been read.
- An unfinished step offers "Skip for now"; "Next" appears only once the step is done.
- Turning voice on, allowing the microphone and downloading 258 MB are three separate, stated actions.

**Settings** ([18](ux/proposed/18-settings-status.png)–[21](ux/proposed/21-settings-advanced.png))

- Two panes. Status is first: one row per dependency with its state, a plain-language cause and the action that fixes it. The same list feeds the warnings on Home.
- "Connecting" and "TV not answering (it may be off)" are neutral, not warnings.
- Installer-only items are under Advanced. Removing a network, TV or model asks first.
- The privacy page lists exactly what uses the internet, and was corrected against the code in round two.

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
- **Automatic is the default**: light in daylight, dark otherwise, using the forecast's sunrise and sunset (07:00–17:00 without one). It changes only while the idle clock is showing, so the screen never flips in someone's hands. It uses whichever dark theme was picked last.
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
