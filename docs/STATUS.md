# Status

Everything below compiles into one APK and 368 tests pass (24 November 2026). Commands are understood by a trained command model with FunctionGemma 270M, our own fine-tune, behind it; no hand-written command rules remain (see MODEL-PLAN.md). Gemma 4 E2B was removed on 26 November 2026. **None of it has run on a real tablet, light or TV.** The tests exercise protocol logic against in-process fakes and published test vectors, which catches encoding mistakes but not wrong assumptions about real devices.

## Modules

| Module | What it is | Tests |
|---|---|---|
| `core` | Device model, home registry, name matching, tools (lights, scenes, TV, timers, time, weather, news, unit conversions and cooking times), allowlisted HTTP, wake-phrase tokenizer | 11 |
| `nlu` | Command model: WordPiece tokenizer and a small BERT encoder (intent + slots) in plain Kotlin; training code in `nlu/train` ([NLU.md](NLU.md)) | 5 |
| `assistant` | Command understanding (model reading → intent table → tool call), follow-ups and undo; tool-calling loop for the language model; general questions by Wikipedia lookup; evaluation harness | 40 |
| `casambi` | Casambi Bluetooth protocol, Evolution and Classic, pure Kotlin | 98 |
| `androidtv` | Android TV Remote protocol v2: pairing, keys, app launch, state, reconnect; the read-only playback link over ADB ([TV.md](TV.md)) | 86 |
| `speechcheck` | Runs the speech models that ship in the app end to end on a desktop: the bundled voice speaks, and the wake-word, voice-detection and recognition models must understand it | 2 |
| `app` | Launcher, home screen, first-run flow, settings, Bluetooth transport, voice pipeline, LiteRT-LM engine, model downloads | 10 screenshot tests that render every screen |

## What works in principle

- **Launcher**: registers as a home screen; dashboard with clock, weather, lights by room, scenes, TV remote, timers; app drawer for everything else. Rooms start as the Casambi groups; Settings → Rooms makes your own from any lights, gives a single light its own card, renames, deletes and hides them from Home (voice and routines use the same rooms).
- **Lights**: scan for a network, enter its password, then on/off, dimming, colour temperature, colour, groups and scenes, with live state.
- **TV**: discovery on the network, PIN pairing, remote keys, volume, app shortcuts, power, current-app and mute state. With "What's playing" set up (Settings → TV, [TV.md](TV.md)), whether it plays or is paused: Play and Pause show and send the right key, and the assistant skips a pause on a paused TV and confirms the change before saying "Paused."
- **Voice**: wake phrase → record until you pause → transcribe → act → speak. Push-to-talk and typed input use the same path. After a spoken answer, the tablet listens for a follow-up without the wake phrase. You have 7 s to start, and up to 4 follow-ups. Silence, or something the models say was not a request ("thanks"), ends the conversation quietly, and a TV with sound stays muted until it ends. Settings → Voice → Listen for a follow-up, on by default ([ux/VOICE-FEEDBACK.md](ux/VOICE-FEEDBACK.md#listening-for-a-follow-up)). Not yet tried on the tablet.
- **Answering voice, chosen in the app**: Settings → Voice → Speech → Spoken answers lists the voices with "Hear it". Natural voices are made on the tablet: Lessac (bundled) and four optional 67 MB downloads, Norman (American, male), Cori (British, female), Alba (Scottish, female) and Northern English (British, male), official sherpa-onnx Piper voices pinned by SHA-256. Tablet voices are Android's English voices that work offline; those that need the internet are not offered, since they would send every answer off the tablet. A speed choice (slower, normal, faster). The choice speaks the next answer; a removed natural voice falls back to Lessac, a vanished tablet voice to Android's default. A tablet that had "Natural voice" off starts on Android's default voice.
- **Simple commands without the language model**: lights, scenes, TV, timers, time, weather, news, follow-ups and undo, read by an 11 MB trained model ([NLU.md](NLU.md)); anything it is unsure of goes to the language model.
- **Language model**: FunctionGemma 270M, fine-tuned for this assistant, for everything else, restricted to the same tools: 0.37 s a command on the tablet, loaded at start and kept loaded, warmed when the wake word fires. Without its file the command model answers alone and says when it didn't understand.
- **General questions**: never answered from a model's own knowledge. The first-run wizard asks about "Look things up online" right after voice, with On chosen; a tablet set up before that step existed is shown it once, on its own, and stays off until it is answered. Without the internet, or with lookups off, the assistant declines and sends nothing; with them on, it looks the question up on English Wikipedia (only the question's words are sent) and reads the start of the summary. The switch stays at Settings → Tablet & privacy → Privacy.
- **Kitchen**: unit conversions (cups, spoons, grams, ounces, °C/°F, gas marks, grams to cups for common ingredients) and cooking times are built-in tools; FunctionGemma learns to call them in its next training round. One **Units** choice, Metric by default (250 ml cup, grams, °C) or US (240 ml cup, ounces, °F), decides what "cup" means, the units of an answer when none is named, the oven temperatures in cooking times, and the weather's degrees (it replaced the weather's Fahrenheit switch; a tablet that had Fahrenheit on reads as US). Settings → Your home → Units, the Weather page, and the wizard's Weather step.

## Speech, as measured

The speech models now ship inside the APK (about 210 MB of its 340 MB), so voice needs no download. The fast language model (FunctionGemma, 301 MB) is not hosted yet and is installed from a file ([TESTING.md](TESTING.md)).

Measured with synthetic speech from the bundled voice, which is easier than a real kitchen:

- **Wake phrase.** "Hey computer", "hello house" and "hey jarvis" were detected 8 of 8 times at the default sensitivity. "Hey home" and "okay home" were detected 3 of 8, so short phrases automatically get a lower bar (8 of 8 at that setting). No false trigger occurred on unrelated speech, on a small sample. The default is now "hey computer".
- **Commands.** 45 of 48 spoken commands became the right action (22–23 of 24 in the automated test). The larger recogniser scored the same, so the small, faster one is bundled; the larger one is an optional download.
- **Recognition engine.** Android's on-device recogniser is now the default where the tablet has one and its language pack is installed. It is fed our own audio and never opens the microphone, and Moonshine stands in whenever it is missing or fails. On the tablet it misheard 2.2–3.3 % of words, against 5.5–6.0 % for Moonshine Tiny and 3.3–3.8 % for Base, at about 290 ms a request ([SPEECH.md](SPEECH.md)).
- **Found and fixed by this check:** the natural voice produced no sound at all (the speech library's version 2 dropped pronunciation support for it, so the app now uses version 1.13.8); the library's default wake-word boost missed short phrases; voice detection cut off first consonants ("Turn off" heard as "Run off"); and several consistent mishearings of the command word ("Twitch the lights on", "Didn't the kitchen") are now in the command model's training data instead of a repair table.

One consequence to know about: version 1.13.8 of the speech library includes eSpeak NG for pronunciation, which is licensed under GPL-3.0. That is fine for a private install but would matter if the app were ever distributed. The same goes for the bundled Lessac voice: its model card points to the Blizzard 2013 Lessac data licence, a research licence. The optional voices were picked for their licences (public domain, CC BY 4.0, CC BY-SA 4.0; Piper voices recorded under non-commercial licences were left out), though Alba and Northern English were fine-tuned from Lessac. Each voice's licence is recorded in `ModelCatalog`.

## Known gaps and risks

Highest risk first.

1. **Casambi against real hardware.** The upstream protocol work is itself reverse-engineered and labelled alpha. Classic support is the least certain part. A wrong network password is detected from the cloud's HTTP status, and what a device does on a bad key is assumed, not known.
2. **TV certificate rejection.** How the Xiaomi box signals "pair again" is inferred. A wrong guess shows up as either endless reconnecting or a false "pair again" message.
2a. **The playback link has not run from the tablet.** The dump format and the play/pause/stop transitions were read on the household's box from a Mac; the tablet's dadb connection, the "Allow debugging?" approval and the polling are tested only against a fake adbd (docs/TV.md). Apps that keep no media session report nothing, and the buttons stay the plain Play/pause there.
3. **TV standby.** Power uses the POWER key as a toggle. If the box drops off Wi-Fi in standby, it cannot be woken from the tablet.
4. **The app's Android layer is untested on a device.** The screens render off-device (see [UX.md](UX.md)), but Bluetooth GATT, the microphone service, audio playback, permissions and location have only been compiled.
5. **The fast language model is not hosted anywhere.** It is our own fine-tune and is installed from a file or with adb; a tablet without it has the command model only. General questions answer only what a Wikipedia summary says: 9 of 40 kitchen questions had their answer there, and the search takes the question as asked.
6. **TV apps are opened by link first, then by package.** Tried on the household's Xiaomi TV Box on 26 November: it ignores `market://launch?id=` for every app (Netflix and YouTube stayed closed), and opens both by link within 3 s. So a catalog app with a link goes by link; if the TV has not switched to the app 5 s later, the driver sends `market://launch?id=` once (for TVs that work the other way round). Apps with no link in the catalog (HBO Max, Apple TV and others) still go by package only and are expected not to open on this TV until links are found and tried. The catalog of 34 common apps (core `TvAppCatalog`) has package names from community usage; several (marked "unsure", mostly the Spanish and UK ones) may differ on a TV and correct themselves once the app has been opened there, because the household's list (Settings → TV) learns the package the TV reports.
7. **Wake phrase and recognition are measured only with synthetic speech.** Real voices, distance and a running TV will do worse; false-trigger rate over hours of household noise is unknown. Accents were measured on the Mac with 16 accented synthetic voices: the standard spelling caught 13 % of their takes, and Settings → Voice → Teach it your voice raises that by learning how the model hears the user ([WAKE-WORD.md](WAKE-WORD.md)). It has not yet been tried with the owner.
8. **No barge-in.** The microphone is ignored while the assistant speaks.
8a. **Weather location from the tablet has no town name.** Measured position is deliberately not looked up through Android's place service; the weather shows for "this tablet's location" unless a town is typed.
9. **Language model speed** is measured for FunctionGemma alone (0.37 s a command on the tablet); the whole stack in the app with the new file, and the wake-word warm-up after a long idle spell, are not.
10. **Voice does not start by itself after a reboot** until the dashboard is on screen; Android forbids starting microphone services from the background. As the home screen this happens anyway.

## Not built

Sensors and switches, routines, aliases in the UI (the data model supports them), a fine-tuned wake-word model (teaching it a voice is built; see WAKE-WORD.md), the talker fine-tune (Qwen3-0.6B is wired in untrained for looked-up answers; replies wait for the fine-tune, docs/TALKER.md), Matter, multiple tablets.
