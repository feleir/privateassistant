# What to do next

> **Historical.** This is the 24 November 2026 to-do list, kept for the reasoning behind early decisions; much of it has since been
> built, changed or dropped. For the app as it is now, see [README.md](../README.md) and [STATUS.md](STATUS.md).

Written 24 November 2026 from five parallel investigations of the code, the target tablet and how smart displays are used:

- **Device readiness:** what will break on the Alexa Tablet 11.
- **Code audit:** bugs the tests miss.
- **Assistant:** language model and speech.
- **Privacy, security and operations.**
- **Product:** which features to build next.

Nothing here has been verified on the tablet. Speed figures are estimates from published phone benchmarks, not measurements.

## Where things stand

The app is broad but untested on hardware. The investigations agree that the next gains come from:

1. **Fixing a handful of real bugs** in the voice loop, model downloads and Bluetooth reconnection. Several were found independently by two investigators, and two were demonstrated with a small test.
2. **Getting it onto the tablet with a way to report problems.**
3. **Only then adding features**, starting with routines and wall switches.

Ruled out: native libraries are correctly aligned for 16 KB memory pages. Edge-to-edge, predictive back, boot limits and Doze are not a problem here.

## Phase 0: fix before the first real test (about 3–4 days)

| # | Problem | Effect on the tablet | Found by | Effort |
|---|---|---|---|---|
| 1 | Restarting voice waits only 1.5 s for the old microphone thread, then starts another | Two microphone loops: double wake detections, double answers, the user cut off mid-sentence | Device, audit | 2 h |
| 2 | Speech recognition runs on the main thread, and the recogniser can be freed while a transcription is queued | The screen freezes for each request; possible crash when voice restarts | Audit | 3 h |
| 3 | A language-model answer cannot be stopped: the 45 s timeout and the Stop button wait for it to finish (demonstrated) | Stuck on "Working on it…"; a second request can collide with the first | Audit, assistant | 3 h |
| 4 | A click can count as speech without producing a sentence, and listening then never ends | The microphone stays open and acts on what the TV says next | Assistant | 1 h |
| 5 | Reconnecting to the lights uses the saved Bluetooth address without scanning first | Lights very likely stop working after a reboot or when that one fitting is off | Device | 1 day |
| 6 | Timers are held only in memory and use a clock that stops while the CPU sleeps | A timer is lost if Android stops the app, and may ring late | Device, product | 0.5 day |
| 7 | Model downloads: resuming can splice two files together, Cancel doesn't stop the transfer, a corrupt partial file can never be retried, and the first unpack can run twice (one demonstrated) | Corrupt models marked as installed; downloads stuck failing; voice stops after first start | Audit, device | 0.5 day |
| 8 | Settings and keys are not written atomically, and a damaged settings file silently resets to defaults | A power cut can wipe the lights, TV pairing and setup | Audit | 2 h |
| 9 | Privacy text overstates. A place name in "weather in Paris" goes to Open-Meteo. Location goes through Amazon's or Google's service. The tablet's own software sends its own data. News headlines are fed back to the language model, which can act on the home | A promise the app breaks; a hostile feed could in principle switch things | Privacy | 2 h |
| 10 | Smaller items | Removed lights linger until restart. A rejected TV code says "try again" but the pairing is already closed. The TV is remembered by IP address, so a new address loses it. Tool results may reach the model double-encoded | Audit, device, assistant | 0.5 day |

## Phase 1: first real-tablet test, instrumented (about 2 days)

- **Release build before the real setup.** Changing from the current debug signature to a release signature later forces an uninstall, which wipes the lights and TV pairing. A non-debuggable release build also stops anyone with a USB cable copying the light and TV keys. It needs version numbers that increase, settings excluded from device-to-device transfer, and a GitHub Releases workflow. **Needs a decision from the owner:** where the signing key lives.
- **Share diagnostics.** A recent log with transcripts removed, plus app version and the state of each device, sent through the share sheet. All five investigations ran into the lack of it.
- **Status checks for two silent failures:**
  - the app is no longer the home app (voice cannot start after a reboot without it);
  - another app (Alexa) is taking the microphone, so this app records silence.
- **Measure the language model on the tablet**, on the CPU and the graphics chip: load time, time to first word, accuracy on all 180 evaluation cases (add a "skip the rules" switch). Default to the CPU until the graphics chip is shown to give correct tool calls; other people report corrupted output on similar chips.

## Phase 2: make it feel good every day (about 2 weeks)

In order of expected value:

1. **Routines:** "goodnight", "good morning", lights at sunset, a wake-up fade. Stored lists of the existing actions, plus a scheduler that survives sleep. Start with a fixed "goodnight" phrase (half a day).
2. **Wall switches as triggers.** The Casambi library already decodes button presses; nothing listens yet. First show presses on the Status page to prove they arrive, then let a button run a routine.
3. **Follow-ups and undo:** "turn it off", "a bit brighter", "and the bedroom?", "undo". Remember the last command and the previous state for about 90 seconds. About a day.
4. **Speech in the real kitchen.** Keep the words said in the same breath as the wake phrase (currently the first word is lost). Turn the TV down while listening. Half a day each.
5. **Faster language-model answers.** Process the fixed instructions once and reuse them, moving the time out of them. Estimated first-word wait drops from 10–20 s to 1–3 s.
6. **Shopping and to-do list on the tablet** ("add milk to the list"), shown in the empty space under the forecast.
7. **Reminders and alarms**, built on the persistent timers from Phase 0.
8. **A PIN on Settings**, plus checksums on every model file so the download address cannot be pointed at an arbitrary file.

## Phase 3: later

- A read-only calendar from the owner's own server (not Google or iCloud).
- Internet radio on the tablet; "play X on the TV".
- Photo frame from a local folder on the idle screen.
- Speaking long answers sentence by sentence.
- Earlier end-of-speech detection for short commands.
- Moonshine v2 recogniser if real voices are misheard.
- A fine-tuned FunctionGemma only if measurements show home control is too slow.
- Running the model in a separate process so a native crash cannot take down the home screen.
- Answering at night over the dimmed clock.
- A licences screen.

## Deliberately not building

- **Intercom and messages:** needs a second device and syncing.
- **Presence or "nobody home":** without cameras it relies on tracking phones; "goodnight" and "all off" cover most of the benefit.
- **Matter, Zigbee, Sonos, thermostats:** no such devices in the house. The device model leaves room for them.
- **Multiple tablets or a phone app:** syncing and pairing. Revisit if the shopping list creates the need.
- **Notifications from other devices:** most need a vendor cloud.

## Before ever publishing the app

Fine for a private tablet, but these would have to change:

- The optional Alba and Northern English voices were fine-tuned from Piper's "lessac", whose recordings are licensed for research only (docs/SPEECH.md, "Voice licences"). The bundled voice, Cori, is public domain.
- The speech library includes eSpeak NG (GPL-3.0).
- Licence notices are stripped from the APK.
- From 2027, Google's developer verification makes installing an unregistered APK from the browser harder. Installing with `adb` is exempt.

Gemma 4 is Apache-2.0. The other bundled models (Moonshine, Silero, the wake-word model) have permissive licences that need attribution.

## Status, 24 November 2026

Phases 0–2 are built (untested on hardware). Since then: the hand-written command rules were replaced by a trained command model, the language model was measured and given a safety veto, and Home was simplified. Next: [MODEL-PLAN.md](MODEL-PLAN.md), starting with putting the app on the tablet.
