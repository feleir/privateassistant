# Status: what is measured, what is not yet checked, and the known gaps

As of 29 November 2026. English only; Spanish is planned ([I18N-PLAN.md](I18N-PLAN.md)). This page moved here from
the README, which keeps a short list of limitations.

## Runs on the test tablet

The launcher, lights (Casambi), the TV box and the Samsung TV's sound, timers, alarms, lists, routines, voice,
FunctionGemma and the talker. Measured or tried there:

| What | Result | Doc |
|---|---|---|
| Speech recognition | Android's on-device recogniser misheard 2.2–3.3 % of words, Moonshine Tiny 5.5–6.0 %, at about 290 ms a request | [SPEECH.md](SPEECH.md) |
| Command model, FunctionGemma | 38 ms a sentence for the command model; 0.5 s median a request for FunctionGemma v4. v6, the shipped file, has the same size and layout and is not benchmarked yet | [MODEL-PLAN.md](MODEL-PLAN.md) |
| The talker (talker-v2, Q8_0, context 1,024) | Replies: median 1.09 s, 90th percentile 1.77 s, 118 of 125 pass `ReplyGuard`. Lookups: first word after 1.15–1.16 s. About 0.76 GB in memory (0.97 GB before the 28 November changes); Q4_K_M would save 0.26 GB more but reads too slowly (first word 1.29 s) | [MEMORY.md](MEMORY.md), section 6; [TALKER.md](TALKER.md) |
| The whole app at rest | TOTAL PSS 2,109 MB, 10 minutes after a start, with lookups on and the talker loaded, FunctionGemma **v4** | [MEMORY.md](MEMORY.md), section 6 |
| Starting it without the wake phrase | The mic button on Home; press and hold Home (or swipe up from a bottom corner); **press and hold the power button, even locked with the screen off** (tried 28 November; Android's long-press-power is set to the assistant). Double-tapping the dark screen does nothing on this tablet: the touchscreen has a wake-gesture channel, but Fire OS never turns it on | [TESTING.md](TESTING.md), "The tablet's assistant" |
| Echo while it talks | The tablet's echo canceller removes its own voice almost completely; the wake phrase over an answer works | [SPEECH.md](SPEECH.md) |
| TV apps | The test TV box opens Netflix and YouTube by link, not by `market://launch` | [TV.md](TV.md) |
| Samsung TV sound | Pairing, volume and mute keys work; its UPnP volume is the TV speakers', so an exact level is refused | [TV.md](TV.md) |
| Voice feedback | Typed requests show and clear as designed | [ux/VOICE-FEEDBACK.md](ux/VOICE-FEEDBACK.md) |

The two talker figures in some older tables (replies 90th percentile 1.82 s, lookup first word 1.14 s) come from an
earlier run on 28 November; the figures above are the shipped configuration's run ([MEMORY.md](MEMORY.md), section 6,
"Talker quantisation on the tablet").

## Not yet checked on the tablet

Each has a procedure and an empty results table in [TESTING.md](TESTING.md): reboot and power cut, interrupting the
answer by speaking, the first word of a follow-up, the app as Android's assistant, the wake word after the
28 November changes, and finding the Samsung TV by SSDP.

Not measured yet ([MODEL-PLAN.md](MODEL-PLAN.md), "Next"; [READINESS-REVIEW.md](READINESS-REVIEW.md), "Measurements
to take on the tablet before posting"): FunctionGemma v6's speed and memory on the tablet; the shipped combination
(v6, talker-v2, default voice settings) in one session; resident memory over a day; the time from the wake word to
the first audio; the false-wake rate over hours of household noise; accuracy on real voices in a real kitchen.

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
6. **Searching the TV by voice** waits for FunctionGemma data v7: `search_tv` and `tv_status` are built, and the
   remote panel's **Search on the TV** field uses them, but the shipped v6 file is never given them
   ([TV.md](TV.md), "Search on the TV, and what's on it").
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

## Not built

Several light systems or Casambi networks (designed in [LIGHT-PROVIDERS.md](LIGHT-PROVIDERS.md)), other languages,
sensors, light aliases in the UI (the data model has them), a fine-tuned wake-word model, Matter, several tablets,
a catalogue of what to watch ([TV-SEARCH.md](TV-SEARCH.md), dropped).
