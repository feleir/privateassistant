# Status: what is measured, what is still open, and known gaps

As of 30 November 2026. English only; Spanish is planned ([I18N-PLAN.md](I18N-PLAN.md)).

## Measured on the test tablet

The launcher, lights (Casambi), the TV box and the Samsung TV's sound, What to watch, timers, alarms, lists, routines,
voice, FunctionGemma v7 and the talker all run on the test tablet (Amazon Fire tablet, MT8189, 8 GB RAM / 7.4 GB
usable, Android 16). Measured or tried there:

| What | Result | Doc |
|---|---|---|
| Speech recognition | Android's on-device recogniser misheard 2.2–3.3 % of words, Moonshine Tiny 5.5–6.0 %, at about 290 ms a request | [SPEECH.md](SPEECH.md) |
| Command model (BERT, iteration 13) | 38 ms median a sentence in the whole stack (31.5 ms alone) | [NLU.md](NLU.md), [MODEL-PLAN.md](MODEL-PLAN.md) |
| FunctionGemma v7 (`command.litertlm`, 301 MB) | **60 / 60 right**, **0.5 s median** per request (load 0.2 s, first reply 0.6 s; 422–424 read / 35 tok/s write; +0.2 GB RSS, thermal 0), both alone and beside the talker | [MEMORY.md](MEMORY.md) §7, [MODEL-PLAN.md](MODEL-PLAN.md) |
| The talker (`talker-v2`, Q8_0, context 1,024, mmap) | Replies: median 1.09–1.16 s, 90th percentile 1.77–1.91 s, 118 of 125 pass `ReplyGuard`. Lookups: first word 1.15–1.17 s, whole answer 1.45–1.49 s. +757 MB memory, load 1.3 s | [MEMORY.md](MEMORY.md) §6–7, [TALKER.md](TALKER.md) |
| The whole app at rest (v7 + talker-v2) | **TOTAL PSS 2,103 MB** (Native Heap PSS 1,782 MB; `MemAvailable` 2,161 / 7,387 MB); flash storage ~1.24 GB beyond the ~416 MB APK (301 MB FunctionGemma, 639 MB talker, 273 MB LiteRT cache, 26 MB llama states) | [MEMORY.md](MEMORY.md) §7 |
| Starting it without the wake phrase | The mic button on Home; press and hold Home (or swipe up from a bottom corner); **press and hold the power button, even locked with the screen off** (Android's long-press-power is set to the assistant). Double-tapping the dark screen does nothing on this tablet: Fire OS never enables the wake-gesture channel | [TESTING.md](TESTING.md), "The tablet's assistant" |
| Echo while it talks | The tablet's echo canceller removes its own voice almost completely; the wake phrase over an answer works | [SPEECH.md](SPEECH.md) |
| TV apps & What to watch | Netflix, YouTube, Prime Video and Disney+ open by link on the test box; What to watch runs on the tablet with top picks, dictation and voice search (`search_tv` → numbered cards) | [TV.md](TV.md) |
| Samsung TV sound | Pairing, volume and mute keys work; its UPnP volume is the TV speakers', so an exact level is refused | [TV.md](TV.md) |
| Voice feedback | Typed requests show and clear as designed | [UX.md](UX.md), "Voice feedback" |

## Still to measure or check on the tablet

Each hands-on check has a procedure in [TESTING.md](TESTING.md): reboot and power cut, interrupting the answer by
speaking (barge-in), follow-up pre-roll, wake word catch/false-wake rate in a real kitchen, and finding the Samsung TV
by SSDP.

**What to watch** ([TV.md](TV.md#what-to-watch-watchmode)) is verified on the test box for **Netflix, Prime Video and
Disney+**. Still to verify with the TV in view:
- **Remaining services:** HBO Max, Apple TV, SkyShowtime, Movistar Plus+, RTVE Play, ATRESplayer and Play Suisse
  (`verified` flags in `tv/watch-links.json`).
- **Profile screen timing:** Netflix's cold-start profile prompt delay against the 4 s default.
- **Spain (`ES`) search:** response behaviour on a free-plan Watchmode key.

**Remaining performance measurements** (commands in [MEMORY.md](MEMORY.md) §5 and [TESTING.md](TESTING.md)):
1. **Peak memory in use:** straight after 20 lookups, 20 FunctionGemma commands and a 30-second spoken answer (Piper's arena peak).
2. **24-hour soak:** PSS, anonymous memory, swap, process restarts, and thermal status over a full day of normal use.
3. **Wake word to first audio:** median and p90 from `Voice` and `Assistant` log lines across command-model, FunctionGemma, timer and Wikipedia requests.
4. **Wake word in a real kitchen:** catch rate (≥ 50 tries, ≥ 2 speakers at kitchen distance) and false wakes per hour over 8 hours of household noise with the TV on.

## Known gaps, highest risk first

1. **Casambi on other networks.** The protocol port follows a reverse-engineered upstream library labelled alpha.
   Classic firmware is the least tested part, and what a device does on a bad key is assumed.
2. **TV certificate rejection.** How the box says "pair again" is inferred. A wrong guess shows as endless
   reconnecting or a false "pair again" message.
3. **The TV's debugging link ("What's playing") has not run from the tablet.** It is tested against a fake adbd and
   the dump format was read on the box from a Mac.
4. **TV standby.** Power is the box's POWER key as a toggle. A box that drops off Wi-Fi in standby cannot be woken.
5. **TV apps without a link** in the catalog (HBO Max, Apple TV and others) open by package only, which the test box
   ignores. Several catalog package names are unconfirmed; the household's list learns the real ones.
6. **Direct TV search is YouTube only; other streaming apps go through What to watch:** Netflix and other streaming
   apps have no search link the box opens, and the box's SEARCH key opens only the Assistant. Explicit YouTube
   searches open YouTube's results link (`search_tv`); with What to watch enabled, non-YouTube title searches look up
   streaming availability on Watchmode and open verified title links on the box ([TV.md](TV.md#what-to-watch-watchmode)).
7. **No alarm rings between a reboot and the first unlock** of the profile the app lives in. The app is not
   `directBootAware`.
8. **The wake word for an accented speaker.** On one speaker's recorded takes it catches 81 % on the Mac (46 % before
   the 28 November changes). The false-wake rate over hours of household noise on the tablet is unknown
   ([WAKE-WORD.md](WAKE-WORD.md)).
9. **General questions answer only what a Wikipedia intro says**, and the search takes the question as asked
   ([LOOKUP-SOURCES.md](LOOKUP-SOURCES.md)).
10. **The two fine-tuned models are separate downloads.** FunctionGemma (301 MB) and the talker (639 MB) are not in
    the APK: Settings → Tablet & privacy → Downloads fetches them from Hugging Face. While the Hugging Face
    repositories are still private, the download says the model isn't available from Hugging Face yet, and
    **From file** installs a copy instead. Without FunctionGemma the command model answers alone; without the talker a
    lookup reads the start of the summary.
11. **Voice after a reboot or an update needs a way round Android.** It starts once Android binds the assistant
    service, or by bringing the dashboard forward with the screen on, or from a notification
    ([SPEECH.md](SPEECH.md)).
12. **The weather for "this tablet's location" has no town name.** The position is deliberately not looked up.

## Roadmap / What's next

- **Languages:** Spanish (`es-ES`) is the planned second language; the language-pack architecture is in place ([I18N-PLAN.md](I18N-PLAN.md), [ADDING-A-LANGUAGE.md](ADDING-A-LANGUAGE.md)).
- **Light providers:** a provider registry for additional ecosystems (Hue, Shelly, Home Assistant, Matter) and multiple Casambi networks ([LIGHT-PROVIDERS.md](LIGHT-PROVIDERS.md)).
- **Wake word:** retraining the keyword spotter on permissively licensed (CC BY / CC0) audio ([WAKE-WORD.md](WAKE-WORD.md)).
- **What to watch:** verifying the remaining streaming app links in `tv/watch-links.json` ([TV.md](TV.md#what-to-watch-watchmode)) and shipping voice browse queries (*"what's new on Netflix"*, *"what's popular to watch"*) with FunctionGemma v8.
- **UI & polish:** room detail pane, unified time pickers, hardware keyboard PIN support, and other items in [UX.md](UX.md#still-open).
- **Not yet built:** sensors, light aliases in the UI (already in the data model), Matter, multi-tablet sync.

See [CONTRIBUTING.md](../CONTRIBUTING.md) if you'd like to help with any of these.
