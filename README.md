# privateassistant

A private, offline-first voice assistant and home-screen launcher for a kitchen tablet. It runs on an Amazon Fire
tablet (MediaTek MT8189, Android 16) and controls the lights and the TV, keeps timers, alarms, reminders and the
shopping and to-do lists, converts kitchen units, gives cooking times and food-safety advice, and reads the weather
and the news. Speech recognition, the command models and the spoken voice all run on the tablet. General questions
are answered only by a Wikipedia lookup, and only when the household has switched lookups on and the tablet is online.

The app is one APK built from Kotlin modules in this repository, plus the Python scripts that train its models. The
source code is Apache-2.0; a built APK includes eSpeak NG and is GPL-3.0-or-later as a whole ([Licence](#licence)).

[![Asked to make the living room cosy, the tablet listens, works on it and dims the lights to 30 percent](docs/media/demo-preview.gif)](docs/media/demo.mp4)

[Watch the demo video](docs/media/demo.mp4) (70 seconds, with sound): the lights, a timer, a Wikipedia lookup, a
food-safety question, the TV remote and the night clock. It is made from the app's own screens by a test with a
pretend home, not filmed on the tablet ([how to make it again](docs/TESTING.md#the-demo-video)).

<sub>The video and its preview include text from the Wikipedia article
"[Umami](https://en.wikipedia.org/wiki/Umami)" (revision 1386835649), by Wikipedia contributors, under
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/); the video is licensed under CC BY-SA 4.0 too. Voices:
Piper "cori" and "norman", from public-domain LibriVox recordings (MIT weights).</sub>

Contents:
[Status](#status) ·
[What it does](#what-it-does) ·
[What stays on the tablet](#what-stays-on-the-tablet-and-what-goes-online) ·
[Architecture](#architecture) ·
[When each model is used](#when-each-model-is-used-and-when-it-is-not) ·
[Models](#models) ·
[Training the models](#training-the-models) ·
[Build, install, test, release](#build-install-test-release) ·
[Adding a lights provider](#adding-a-lights-provider) ·
[Privacy](#privacy) ·
[Where to read more](#where-to-read-more) ·
[Licence](#licence)

## Status

As of 29 November 2026. English only; Spanish is planned ([docs/I18N-PLAN.md](docs/I18N-PLAN.md)).

**Runs on the household's tablet:** the launcher, lights (Casambi), the TV box and the Samsung TV's sound, timers,
alarms, lists, routines, voice, FunctionGemma and the talker. Measured or tried there:

| What | Result | Doc |
|---|---|---|
| Speech recognition | Android's on-device recogniser misheard 2.2–3.3 % of words, Moonshine Tiny 5.5–6.0 %, at about 290 ms a request | [SPEECH.md](docs/SPEECH.md) |
| Command model, FunctionGemma | 38 ms a sentence for the command model; 0.5 s median a request for FunctionGemma v4. v6, the shipped file, has the same size and layout and is not benchmarked yet | [MODEL-PLAN.md](docs/MODEL-PLAN.md) |
| The talker (talker-v2, Q8_0, context 1,024) | Replies: median 1.09 s, 90th percentile 1.77 s, 118 of 125 pass `ReplyGuard`. Lookups: first word after 1.15 s. About 0.76 GB in memory (0.97 GB before the 28 November changes); Q4_K_M would save 0.26 GB more but reads too slowly (first word 1.29 s) | [TALKER.md](docs/TALKER.md), [MEMORY.md](docs/MEMORY.md) |
| Starting it without the wake phrase | The mic button on Home; press and hold Home (or swipe up from a bottom corner); **press and hold the power button, even locked with the screen off** (tried 28 November; Android's long-press-power is set to the assistant). Double-tapping the dark screen does nothing on this tablet: the touchscreen has a wake-gesture channel, but Fire OS never turns it on | [TESTING.md](docs/TESTING.md), "The tablet's assistant" |
| Echo while it talks | The tablet's echo canceller removes its own voice almost completely; the wake phrase over an answer works | [SPEECH.md](docs/SPEECH.md) |
| TV apps | The Xiaomi box opens Netflix and YouTube by link, not by `market://launch` | [TV.md](docs/TV.md) |
| Samsung TV sound | Pairing, volume and mute keys work; its UPnP volume is the TV speakers', so an exact level is refused | [TV.md](docs/TV.md) |
| Voice feedback | Typed requests show and clear as designed | [ux/VOICE-FEEDBACK.md](docs/ux/VOICE-FEEDBACK.md) |

**Not yet checked on the tablet** (each has a procedure and an empty results table in [TESTING.md](docs/TESTING.md)):
reboot and power cut, interrupting the answer by speaking, the first word of a follow-up, the app as Android's
assistant, the wake word after the 28 November changes, and finding the Samsung TV by SSDP.

**Known gaps**, highest risk first:

1. **Casambi on other networks.** The protocol port follows a reverse-engineered upstream library labelled alpha.
   Classic firmware is the least tested part, and what a device does on a bad key is assumed.
2. **TV certificate rejection.** How the box says "pair again" is inferred. A wrong guess shows as endless
   reconnecting or a false "pair again" message.
3. **The TV's debugging link ("What's playing") has not run from the tablet.** It is tested against a fake adbd and
   the dump format was read on the box from a Mac.
4. **TV standby.** Power is the box's POWER key as a toggle. A box that drops off Wi-Fi in standby cannot be woken.
5. **TV apps without a link** in the catalog (HBO Max, Apple TV and others) open by package only, which this box
   ignores. Several catalog package names are unconfirmed; the household's list learns the real ones.
6. **No alarm rings between a reboot and the first unlock of user 10.** The app is not `directBootAware`.
7. **The wake word for an accented speaker.** On the owner's takes it catches 81 % on the Mac (46 % before the
   28 November changes). The false-wake rate over hours of household noise on the tablet is unknown
   ([WAKE-WORD.md](docs/WAKE-WORD.md)).
8. **General questions answer only what a Wikipedia intro says**, and the search takes the question as asked
   ([LOOKUP-SOURCES.md](docs/LOOKUP-SOURCES.md)).
9. **The two fine-tuned models are separate downloads.** FunctionGemma (301 MB) and the talker (639 MB) are not in
   the APK: Settings → Downloads fetches them from Hugging Face ([Models](#models)). While the Hugging Face
   repositories are still private, the download says the model isn't available from Hugging Face yet, and
   **From file** installs a copy instead. Without FunctionGemma the command model answers alone; without the talker a
   lookup reads the start of the summary.
10. **Voice after a reboot or an update needs a way round Android.** It starts once Android binds the assistant
    service, or by bringing the dashboard forward with the screen on, or from a notification
    ([SPEECH.md](docs/SPEECH.md)).
11. **The weather for "this tablet's location" has no town name.** The position is deliberately not looked up.

**Not built:** several light systems or Casambi networks (designed in [LIGHT-PROVIDERS.md](docs/LIGHT-PROVIDERS.md)),
other languages, sensors, light aliases in the UI (the data model has them), a fine-tuned wake-word model, Matter,
several tablets.

## What it does

- **Launcher.** It is the tablet's home app: clock, weather, lights by room, scenes, the TV bar, timers and lists,
  an app drawer, and a dim clock screen saver while charging (`ClockDream`).
  The clock is 24-hour, 12-hour or like the tablet (the default; Settings → Your home → Units and clock), and
  spoken times follow it; one formatter writes every time (`core/ClockFormat.kt`).
- **Lights.** Casambi networks, Evolution and Classic firmware, straight over Bluetooth LE (`casambi/`). Rooms start
  as the Casambi groups; the owner can make their own (Settings → Rooms). Wall switches on Evolution networks can
  trigger routines.
- **TV.** An Android TV box over the Android TV Remote protocol v2 on the home network (`androidtv/`): keys, volume,
  power, app launch, current app. Optional: a read-only debugging link that reads whether something is playing, and
  the Samsung TV behind the box for volume and mute (`samsungtv/`, [docs/TV.md](docs/TV.md)).
- **Time and lists.** Timers, alarms, reminders, shopping and to-do lists (`core/Timers.kt`, `core/TimeTools.kt`,
  `core/Lists.kt`), all stored on the tablet and re-armed after a reboot.
- **Kitchen.** Unit conversions (cups, spoons, grams, ounces, °C/°F, gas marks, grams ↔ cups for flour, sugar,
  butter, rice and milk), cooking times, and food safety (safe inside temperatures from the USDA FSIS chart; fridge,
  freezer and out-of-the-fridge times from USDA FoodKeeper), from small fixed tables with their sources cited
  (`core/Kitchen.kt`). One Units choice, Metric or US, decides what "cup" means and whether temperatures are said in
  °C or °F.
- **Routines.** Goodnight, Good morning, Lights at sunset, Wake-up light and the owner's own, run by phrase, by time
  or by a wall switch (`core/Routines.kt`, `app/.../routines/`).
- **Weather and news.** Open-Meteo for the forecast ("Weather data by Open-Meteo.com" under the weather, as its
  licence asks), an RSS feed for headlines: BBC News by default, or another publisher's own feed in English or
  Spanish, or a typed address (Settings → Tablet & privacy → Advanced → News feed, `core/NewsFeeds.kt`). Headlines are
  said with their publisher's name ("From BBC News: …").
- **General questions, with consent.** Looked up on English Wikipedia with the question's words only, and only with
  "Look things up online" on. Otherwise the assistant declines and sends nothing. It never answers from a model's
  own knowledge.

Voice, touch and typing all go through the same tools, so everything voice can do can be tested without voice.

## What stays on the tablet and what goes online

| Stays on the tablet | Goes online, and when |
|---|---|
| Microphone audio, the wake word, voice detection, speech recognition (Android's on-device recogniser or Moonshine; both run locally) | The words of a general question, to `en.wikipedia.org`, only while "Look things up online" is on |
| What was said, and every model's reading of it; no audio or transcript is stored | The town's position (and any place asked about, "weather in Paris"), to `api.open-meteo.com` and `geocoding-api.open-meteo.com` |
| Light keys, the TV certificate, the PIN hash, settings; excluded from backups and device transfer | News headlines, from the configured feed, only when asked for the news |
| The command model, FunctionGemma, the talker, the voices | `api.casambi.com`, once, when a Casambi network is added, to fetch its keys |
| Light control (Bluetooth) and TV control (home Wi-Fi) | Model downloads you start (GitHub, Hugging Face and their download servers) and "Check for updates" (`api.github.com`) when pressed |

The same list is on Settings → Tablet & privacy → Privacy (`app/.../ui/SettingsTechnical.kt`, `PrivacyPage`). The
tablet's own software, including Alexa, sends its own data whatever this app does; turn off Alexa hands-free so two
assistants don't fight over the microphone. More in [Privacy](#privacy).

## Architecture

### Modules

`settings.gradle.kts` includes eleven Gradle modules. Everything except `app` and `llamacpp` is plain JVM Kotlin, so it
is tested off the tablet.

| Module | What it is |
|---|---|
| `core` | The device model (`Device`, `Capability`, `DeviceState`, `Command`), `Home` (merges drivers, applies the owner's rooms), name matching (`EntityResolver`), every tool (lights, scenes, TV, timers, alarms, reminders, lists, time, weather, news, routines, kitchen), the language packs (`core/src/main/resources/lang/`), allowlisted HTTP, the wake-phrase tokenizer |
| `nlu` | The command model at run time: WordPiece tokenizer and a 4-layer BERT encoder (intent + slots + confidence) in plain Kotlin. Its files are in `nlu/assets/nlu/en` (the English pack's folder, `nlu=nlu/en` in `lang/en/pack.properties`); its training code is in `nlu/train` |
| `assistant` | Turns a sentence into actions and an answer: the command model's reading → `CommandPlanner` → tool call, follow-ups and undo; the language-model loop (`CompactEngine`, `ActionVeto`); general questions (`GeneralQuestions`, `ModelLookupAnswerer`); reply wording (`ModelReplyWriter`, `ReplyGuard`); the evaluation harness (`eval/`) |
| `casambi` | The Casambi Bluetooth protocol, Evolution and Classic, a Kotlin port of `casambi-bt` (Apache-2.0, see `casambi/NOTICE`) |
| `androidtv` | Android TV Remote protocol v2 (pairing, keys, apps, state) and the read-only playback link over ADB (see `androidtv/NOTICE`) |
| `samsungtv` | The Samsung TV's remote WebSocket (volume and mute keys) and UPnP RenderingControl (volume and mute state), and finding the TV by SSDP |
| `llamacpp` | llama.cpp v1.1.0 as a JNI library (arm64, CPU) and `LlamaCppEngine`, which runs the talker |
| `voicepipeline` | The voice loop's plain-Kotlin logic, used by `app` and `speechcheck`: listening sessions and the wake seed (`Listening.kt`), barge-in, the pre-roll, the tapped and cued takes, the wake catch-up pass, `MicRunner`. Package `dev.privateassistant.app.voice.pipeline` |
| `app` | The Android app: launcher UI (Compose), first-run wizard, settings, the voice loop, the Bluetooth transport, the drivers (`CasambiController`, `TvController`, `SamsungSoundController`), the LiteRT-LM engine for FunctionGemma, model downloads (`ModelCatalog`, `ModelManager`), `AppGraph` (all wiring, no DI framework) |
| `llmeval` | Desktop harness for the language models: scores a `.litertlm` or `.gguf` model the way the app uses it, and generates FunctionGemma's training data (`TrainingData.kt`) |
| `speechcheck` | Runs the bundled speech models end to end on a desktop: the bundled voice speaks, and the wake word, voice detection and recogniser must understand it (Linux x86-64 only; skipped elsewhere) |

Outside Gradle: `nlu/train` (command model training), `finetune/` (FunctionGemma and talker training and
conversion), `voice-lab/` (wake-word experiments on the Mac), `evaluation/blind*/` (the frozen blind evaluation sets),
`llmeval/tools/` (tablet llama.cpp helpers, Wikipedia question fixtures), `docs/`. The Python folders have their own READMEs:
[nlu/README.md](nlu/README.md), [finetune/README.md](finetune/README.md), [voice-lab/README.md](voice-lab/README.md).

The Gradle dependencies (`project(...)` in each `build.gradle.kts`):

- `assistant` → `core` (api), `nlu`
- `llamacpp` → `assistant` (api)
- `voicepipeline` → `core`
- `app` → `core`, `assistant`, `casambi`, `androidtv`, `samsungtv`, `llamacpp`, `voicepipeline`
- `llmeval` → `assistant`
- `speechcheck` → `core`, `assistant`, `voicepipeline` (tests only)
- `core`, `nlu`, `casambi`, `androidtv` and `samsungtv` depend on no other module.

The diagram below shows **calls at run time**, not Gradle dependencies. A solid arrow is a call; a dotted one is
`AppGraph` building a part, or the one network call on this path, the Wikipedia lookup. Weather and news go out
from the tools in `core`.

```mermaid
flowchart LR
    subgraph app["app (Android)"]
        UI["Launcher UI<br/>Compose"]
        Voice["Voice loop<br/>VoiceController"]
        Graph["AppGraph"]
        Casambi["CasambiController"]
        Tv["TvController"]
        LiteRT["LiteRtLlmEngine<br/>FunctionGemma"]
    end
    subgraph assistant
        Asst["Assistant"]
        Planner["CommandPlanner"]
        Compact["CompactEngine + ActionVeto"]
        GQ["GeneralQuestions"]
        Words["ModelLookupAnswerer<br/>ModelReplyWriter"]
    end
    NLU["nlu<br/>BERT command model"]
    Core["core<br/>Home + tools"]
    Llama["llamacpp<br/>talker"]
    CasLib["casambi"]
    TvLib["androidtv"]
    SamLib["samsungtv"]
    Wiki(["en.wikipedia.org<br/>network call, with consent"])
    UI --> Core
    Voice --> Asst
    Asst --> NLU
    Asst --> Planner
    Asst --> Compact
    Compact --> LiteRT
    Compact --> GQ
    GQ --> Words
    GQ -. HTTPS .-> Wiki
    Words --> Llama
    Planner --> Core
    Compact --> Core
    Core --> Casambi --> CasLib
    Core --> Tv --> TvLib
    Tv --> SamLib
    Graph -.builds.-> Voice
    Graph -.builds.-> Asst
```

### The voice pipeline, end to end

One thread owns the microphone and the speech models (`app/.../voice/VoiceController.kt`). Audio stays in memory;
none is written to disk or sent anywhere.

```mermaid
sequenceDiagram
    participant Mic as Microphone<br/>VOICE_COMMUNICATION + echo canceller
    participant Wake as Wake word<br/>sherpa-onnx KWS
    participant VAD as Silero VAD
    participant STT as Recogniser<br/>Android on-device, else Moonshine
    participant A as Assistant
    participant Tools as Tools and drivers
    participant TTS as Speaker<br/>Piper or Android voice
    Mic->>Wake: 100 ms chunks, all the time
    Wake->>A: wake hit: warm FunctionGemma and the talker, turn a playing TV down
    Note over Mic,VAD: the 1.5 s before the hit is kept, so 'hey computer turn off the kitchen' in one breath works
    Mic->>VAD: listen until 0.7 s of silence (6 s to start, 15 s at most)
    VAD->>STT: one utterance, padded with 0.5 s of silence
    STT->>A: text (the wake phrase removed)
    A->>Tools: tool calls (see the next diagram)
    Tools-->>A: results, each with a spoken sentence
    A->>TTS: reply
    TTS-->>Mic: while speaking only the wake phrase at a stricter bar is listened for (barge-in), then 0.3 s for the echo
    Note over Mic,A: follow-up: 7 s to start speaking without the wake phrase, up to 4 times
```

| Step | What runs | Where | Numbers |
|---|---|---|---|
| Wake word | `WakeDetector`: sherpa-onnx open-vocabulary keyword spotter, phrase "hey computer" by default, any English phrase allowed | `voice/SpeechModels.kt`, `voice/wake/PersonalWake.kt` (`WakeKeywords`) | Bar = 0.05 + 0.40 × sensitivity (0.25 at the default 0.5); phrases of three pieces or fewer get 0.4 of that. "Teach it your voice" adds the user's own spellings |
| Voice detection | Silero VAD | `SileroSegmenter` | threshold 0.5, end after 0.7 s silence, speech from 0.15 s, 15 s at most; 6 s to start after the wake word (`NO_SPEECH_MS`) |
| Recognition | Android's on-device recogniser (`createOnDeviceSpeechRecognizer`, fed our audio through a pipe; it never opens the microphone), else Moonshine Tiny (bundled) or Base (if downloaded) | `voice/AndroidSpeech.kt`, `voice/SpeechRouter.kt`, `Transcriber` | Android gets 6 s to answer; any failure sends the same audio to Moonshine. [docs/SPEECH.md](docs/SPEECH.md) |
| Understanding | Command model, then FunctionGemma, then tools | `assistant/`, `app/.../llm/` | next section |
| Reply | The tools' own sentences, or the talker's wording when switched on | `Assistant.word`, `ModelReplyWriter` | next section |
| Speech | Piper voices through sherpa-onnx (Cori bundled; three optional downloads) or an offline Android voice; a looked-up answer is spoken sentence by sentence while the talker writes it | `voice/Speaker.kt`, `voice/SpokenVoice.kt`, `voice/SpeechQueue.kt` | |
| Barge-in | Someone talking over it (by default), the wake phrase (stricter bar, louder than the tablet's own echo) or a tap stops the answer and listens | `voicepipeline/.../BargeIn.kt` | Settings → Voice → Speech → Let me interrupt it, on by default. [docs/SPEECH.md](docs/SPEECH.md), "Interrupting the tablet" |
| Follow-up | The microphone reopens after a spoken answer | `voice/FollowUp.kt` | 7 s window, 0.3 s echo pause, at most 4 follow-ups; "thanks" or anything the models decline ends the conversation quietly |

Push-to-talk and typed requests (the **Type** button) take the same path from "Understanding" on.

### When each model is used and when it is not

The rule of the project: **models decide what a request means; code only validates, normalises values and vetoes.**
There are no hand-written phrase rules. The three language-side models each have one job, and each has a fallback
that is always true:

| Model | Its one job | Used when | Not used when | Fallback |
|---|---|---|---|---|
| Command model (BERT, 11 MB) | Read intent + slots of every sentence | Always, first | — | — |
| FunctionGemma 270M (our fine-tune) | Turn what the command model passed on into tool calls, `none`, `ask(...)` or `chat` | The command model's plan is "hand to the model" | Its file is not installed, or the runtime refuses it | "Sorry, I didn't understand that. Please say it another way." |
| The talker, Qwen3-0.6B (our fine-tune) | Put given text into words: a Wikipedia summary into an answer, and (when switched on) tool results into a reply | A lookup answer while "Look things up online" is on; a reply only with "Word replies with the talker" on | Not installed, neither job switched on, late, or its words fail the guard | The start of the Wikipedia summary, or the tools' own sentences |

```mermaid
flowchart TD
    S["Sentence: from speech, or typed"] --> R{"Command model reading<br/>confidence at least 0.88?<br/>intent has a row, every slot used,<br/>every value converts, names fit the home"}
    R -- "yes: Call" --> T["Tool call"]
    R -- "yes: Ask, Decline or Undo" --> Q1["Answered at once<br/>no language model"]
    R -- "no: hand to the model" --> P{"Exact phrase of one of<br/>the owner's routines?"}
    P -- yes --> T
    P -- no --> F{"FunctionGemma file<br/>installed and loads?"}
    F -- no --> D1["'Sorry, I didn't understand that.'"]
    F -- yes --> FG["FunctionGemma, short prompt<br/>45 s limit, 150 s for a load"]
    FG -- "command lines" --> V{"Schema check (CompactCalls)<br/>and ActionVeto:<br/>was the target said?"}
    V -- "invalid" --> D1
    V -- "vetoed" --> D2["'Please say the name.'"]
    V -- ok --> T
    FG -- none --> D3["'Okay, I'll leave it.'"]
    FG -- "ask(...)" --> Q2["Question back"]
    FG -- chat --> N{"Validated network?"}
    N -- no --> D4["'I need the internet to look that up.'<br/>nothing sent"]
    N -- yes --> L{"Look things up online on?"}
    L -- no --> D5["Decline that says where to switch it on<br/>nothing sent"]
    L -- yes --> W["Wikipedia: one search, top 3 intros ranked on the tablet<br/>a shorter second search if none fits<br/>2.5 s per request, 3 s in all"]
    W -- "failed or late" --> D6["'Couldn't reach Wikipedia just now.'"]
    W -- "no article, or a list of meanings" --> D7["'Couldn't find an answer to that.'"]
    W -- article --> K{"Talker installed<br/>and loaded?"}
    K -- no --> X["'Wikipedia says:' + first sentence or two"]
    K -- yes --> TK["Talker words it from the text only<br/>3 s budget"]
    TK -- "'The article doesn't say.'" --> D7
    TK -- "passes LookupGuard" --> Y["'Wikipedia says:' + talker's answer"]
    TK -- "fails the guard, late or error" --> X
    T --> RW{"'Word replies with the talker' on,<br/>and not one successful action<br/>whose sentence is already the answer,<br/>and no outside text?"}
    RW -- no --> S1["The tools' own sentences"]
    RW -- yes --> RT["Talker words the results<br/>2 s budget"]
    RT -- "passes ReplyGuard" --> S2["Talker's reply"]
    RT -- "fails, late or error" --> S1
```

Where each number and branch lives:

| What | Value | Code |
|---|---|---|
| Command model confidence threshold | 0.88 (one number, in the table shipped with the model) | `nlu/assets/nlu/en/intents.json` `threshold`; `CommandPlanner.plan` |
| Other reasons the command model hands over | no row for the intent, intent `other`, a slot the row doesn't use, a value that doesn't convert, a missing required slot, a follow-up after the TV or a scene, a home without the needed device | `assistant/.../CommandPlanner.kt` (`Plan.Model`) |
| Questions the code asks itself | a light reference that fits several lights or none, a follow-up with nothing to follow; it never picks one of several | `CommandPlanner.lightsTarget` |
| Routine phrases | exact match against an enabled routine's phrases, after the command model's actions but before its questions | `Assistant.answer`, `core/.../Routines.kt` `callForPhrase` |
| Conversation context (follow-ups, undo, "it") | 90 s | `Assistant(contextMillis = 90_000)` |
| FunctionGemma limits | 45 s an answer, 150 s for a load, 3 tool rounds, 6 calls a round, 1,024-token context, 128 tokens out | `Assistant.kt`, `AppGraph.kt` (`commandTierEngine`) |
| FunctionGemma loading | loaded at start once its file is installed, never unloaded for idleness; touched on the wake word if idle for 60 s | `AppGraph.keepCommandTierLoaded`, `AssistantLanguageModel.warm` |
| Veto | a light or scene call runs only if its target was said in this request or the one before | `assistant/.../ActionVeto.kt`; Settings → Tablet & privacy → Advanced → "Only act on lights and scenes you named" |
| Outside text | news, weather and looked-up answers are spoken but never handed back to a model | `ToolSpec.untrustedOutput`, `LlmTurn.outsideText` |
| Lookup decision | no validated network → decline; lookups off → decline; else look up | `assistant/.../GeneralQuestions.kt` `decide()` |
| Lookup budgets | 3 s for both Wikipedia requests together, 2.5 s timeout each | `GeneralQuestions(budgetMillis = 3_000)`, `AppGraph` (`WikipediaSearch`, `timeoutMillis = 2_500`) |
| Extractive answer | first sentence; a second only if both are at most 25 words; a first sentence over 40 words cut at its last pause | `SpokenSummary` in `GeneralQuestions.kt` |
| Talker on lookups | 3 s; at most 1,200 characters of the summary; spoken only if `LookupGuard` passes | `AppGraph` (`ModelLookupAnswerer(talker, budgetMillis = 3_000)`), `assistant/.../LookupAnswers.kt` |
| Talker on replies | 2 s; off by default (the owner's choice: it adds about 1.1 s to every reply); spoken only if `ReplyGuard` passes | `AppGraph` (`ModelReplyWriter(talker, budgetMillis = 2_000)`), `assistant/.../ReplyWriter.kt`, setting `replyWithSmallModel` |
| Talker loading | loaded while a job is on and its file is installed; its instructions are processed once and restored from `files/llama-state`; warmed on the wake word at most every 2 minutes | `AppGraph.keepTalkerLoaded`, `warmTalker` |
| Kitchen tools | FunctionGemma calls `convert_units`, `cooking_time` and `food_safety` (from v6); the command model has no kitchen intent, so without FunctionGemma they are not understood | `core/.../Kitchen.kt`, `nlu/assets/nlu/en/intents.json` |

Each request writes one log line with what answered and the tool names, never what was said
(`Request: language model (FunctionGemma), done, tools control_lights, 370 ms`).

## Models

| Model | Job | Size | Publisher, licence | Runs in | Pinned SHA-256 (`ModelCatalog`) | How it gets there |
|---|---|---|---|---|---|---|
| Wake word: sherpa-onnx KWS zipformer GigaSpeech 3.3M | Hears the wake phrase | 17 MB archive | k2-fsa (sherpa-onnx releases); permissive, needs attribution | sherpa-onnx 1.13.8 | `f170013b…6561a` | Bundled in the APK |
| Silero VAD | Start and end of speech | 0.6 MB | Silero, MIT | sherpa-onnx | `9e2449e1…b1fd6` | Bundled |
| Moonshine Tiny (English, int8) | Speech to text, fallback engine | 105 MB archive | Useful Sensors, MIT; sherpa-onnx conversion | sherpa-onnx | `d5fe6ec4…086f2` | Bundled |
| Moonshine Base (English, int8) | More accurate speech to text | 240 MB archive | Useful Sensors, MIT | sherpa-onnx | `21870cec…14e5e` | Optional download (GitHub) |
| Whisper tiny.en, base.en, small.en (int8) | Speech to text, advanced choice | 118 / 209 / 636 MB archives; 104 / 161 / 375 MB unpacked (int8 graphs only) | OpenAI, MIT; sherpa-onnx conversion | sherpa-onnx | in `ModelCatalog` (`2bd6cf96…`, `475bc705…`, `0cdba2b8…`) | Optional download (GitHub), used only when chosen |
| Whisper distil-small.en (int8) | Speech to text, advanced choice | 454 MB archive; 299 MB unpacked | Hugging Face (distil-whisper), MIT; sherpa-onnx conversion | sherpa-onnx | `1483a4dd…faa9a` | Optional download (GitHub), used only when chosen |
| NVIDIA Parakeet TDT 0.6B v2 (English, int8) | Speech to text, advanced choice | 482 MB archive; 661 MB unpacked | NVIDIA, **CC BY 4.0** (attribution: NVIDIA, `nvidia/parakeet-tdt-0.6b-v2`); sherpa-onnx conversion | sherpa-onnx | `6fc4426b…f714` | Optional download (GitHub), used only when chosen |
| Zipformer transducer GigaSpeech (icefall, 2023-12-12) | Speech to text with the home's names as hotwords, advanced choice | 310 MB archive; 74 MB unpacked | k2-fsa icefall, Apache-2.0; trained on GigaSpeech, like the wake model | sherpa-onnx | `a1e475bc…9758e` | Optional download (GitHub), used only when chosen |
| Android on-device recogniser | Speech to text, the default where available | — | Google (Android System Intelligence), on the tablet | Android | — | Android's own language pack |
| Command model: BERT L-4 H-256 fine-tune | Intent and slots of every sentence | 11.2 MB int8 + 0.23 MB vocabulary | Base `google/bert_uncased_L-4_H-256_A-4` (Apache-2.0); our fine-tune | Plain Kotlin (`nlu`) | Committed in git (`nlu/assets/nlu/en/model.bin`) | Packaged as app assets; also published on Hugging Face ([`Feleir/privateassistant-command-bert-l4-h256`](https://huggingface.co/Feleir/privateassistant-command-bert-l4-h256)) |
| FunctionGemma 270M, our fine-tune v6 (data v6) | Requests the command model passes on | 301 MB (300,822,656 bytes), int8, context 1,024, prefill 32/64/128/256 | Google FunctionGemma, Gemma Terms of Use; our fine-tune | LiteRT-LM 0.19.1, CPU | `ca91e6171e59b91891ca61cae94a1eb647ba3f3d85f95066a36e83cd7c1ac513` | Optional download (Hugging Face, [`Feleir/privateassistant-functiongemma-home`](https://huggingface.co/Feleir/privateassistant-functiongemma-home), pinned to commit `6dc6f075…`), shown with the Gemma notice; or by hand ([below](#installing-the-fine-tuned-models-by-hand)) |
| Talker: Qwen3-0.6B Q8_0 GGUF, our fine-tune round 2 (`talker-v2.gguf`) | Words lookup answers and, if switched on, replies | 639 MB (639,446,976 bytes) | Base `Qwen/Qwen3-0.6B` (Apache-2.0); our fine-tune | llama.cpp v1.1.0, CPU, 2 threads | `6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b` | Optional download (Hugging Face, [`Feleir/privateassistant-talker-qwen3-0.6b-gguf`](https://huggingface.co/Feleir/privateassistant-talker-qwen3-0.6b-gguf), pinned to commit `a890e339…`); or by hand ([below](#installing-the-fine-tuned-models-by-hand)) |
| Piper Cori (en_GB, medium) | Spoken answers | 67 MB archive | Public domain (LibriVox recordings) | sherpa-onnx | `49c9a536…fdac2b` | Bundled |
| Piper Norman (public domain), Alba (CC BY 4.0), Northern English (CC BY-SA 4.0) | Spoken answers | 67 MB each | sherpa-onnx conversions of Piper voices; Alba and Northern English were fine-tuned from Lessac (research-only recordings) | sherpa-onnx | in `ModelCatalog` | Optional downloads (GitHub) |

Every file is checked against its size and SHA-256 when downloaded or copied in (`ModelManager`). Downloads are only
allowed from GitHub, Hugging Face and the servers they hand over to (`ModelCatalog.isDownloadHost`), checked at every
redirect; our two fine-tunes are fetched at the commit of their upload (`resolve/<commit>/`), never a branch, so a
later push cannot change what an installed app gets ([docs/PUBLISHING-MODELS.md](docs/PUBLISHING-MODELS.md)). Gemma 4 E2B,
the earlier Gemma 3 270M reply model and the Lessac voice are no longer used; their files are deleted at start
(`ModelCatalog.retiredFiles`).

Licence notes for distributing the app: sherpa-onnx 1.13.8 includes eSpeak NG (GPL-3.0-or-later), so the APK is
GPL-3.0-or-later as a whole; see [Licence](#licence).
The bundled voice, Cori, is public domain. Alba and Northern English were fine-tuned from Lessac, whose recordings
are licensed for research only, and Settings says so beside them. The advanced recognisers are MIT (Whisper),
Apache-2.0 (the zipformer) and CC BY 4.0 (Parakeet, which asks for attribution to NVIDIA: Settings → Voice → Speech
and this table give it); none ships in the APK, and each is used only when chosen
([SPEECH.md](docs/SPEECH.md#more-recognisers-measured)).

## Training the models

Four things are trained or tuned for this household. All of them run on a MacBook (Apple silicon) or Linux. On macOS,
use an **arm64** Python 3.12 from uv (`~/.local/bin/uv python install 3.12`): an Intel Homebrew Python runs under
Rosetta and gets no MPS and no current torch wheels.

| What | How | Shipped | Commands and results |
|---|---|---|---|
| Command model (BERT) | Fine-tuned on sentences generated from templates (`nlu/train/templates.py`), plus CLINC150 as "not a home command". `nlu/train.sh` makes its own venv, trains in about 5 minutes on an M2, and writes `model.bin`, `vocab.txt` and the parity fixtures | Iteration 13, threshold 0.88 | [docs/NLU.md](docs/NLU.md) |
| FunctionGemma 270M | Full fine-tune (embeddings frozen) on data generated by the app's own code (`llmeval --generate-training`), in the compact format `CompactCalls.parse` reads; converted to `.litertlm` | v6 (data v6); v5 trained, not shipped | [finetune/README.md](finetune/README.md), [docs/MODEL-PLAN.md](docs/MODEL-PLAN.md) |
| Wake word | Not retrained. Settings → Voice → **Teach it your voice** decodes the user's takes with the wake model's own encoder, keeps the spellings heard twice, and calibrates a bar for each | — | [docs/WAKE-WORD.md](docs/WAKE-WORD.md) |
| The talker (Qwen3-0.6B) | LoRA fine-tune on rows written by a local Qwen3-4B teacher and checked by the app's own guards; converted to GGUF Q8_0 | talker-v2 (round 2) | [docs/TALKER.md](docs/TALKER.md), [finetune/README.md](finetune/README.md) |

**FunctionGemma, step by step** (the commands are in [finetune/README.md](finetune/README.md)):

1. Generate the data: `finetune/generate_data.sh` (count, output, seed, `--format compact`, held-out files). The
   built-in evaluation templates are always held out, and so is every file passed at the end, which is how the blind
   sets stay blind.
2. Train: `finetune/train.py --full --freeze-embeddings`. On Apple silicon pass `--bucket 32` for any long MPS run:
   without it the MPS allocator's cache grows with every batch shape until the run runs out of memory.
3. Check on the dev split, before converting: `finetune/dev_eval.py`.
4. Convert: `finetune/convert_functiongemma.py --prefill 32,64,128,256`, in its own venv without TensorFlow. The four
   prefill sizes matter: with only 256, a 35-token request is padded to 256, and a command takes 0.95 s on the
   tablet instead of 0.37 s.
5. Score with llmeval, the same code path the app runs: `--format short`, and `--rules on` for the whole stack
   (command model first).
6. Judge it on a blind set, once (rules below).
7. Ship it: upload it to the Hugging Face repository (`finetune/publish_hf.py`), then put the new SHA-256, size and
   the upload's pinned `resolve/<commit>/` address in `ModelCatalog.COMMAND_TIER` (`app/.../models/ModelCatalog.kt`)
   and `ModelCatalogTest`, in one change ([docs/PUBLISHING-MODELS.md](docs/PUBLISHING-MODELS.md), §7). To try a file
   on the tablet before its upload, install it by hand ([below](#installing-the-fine-tuned-models-by-hand)).

**The blind sets.** `evaluation/blind1/` (302 cases), `evaluation/blind2/` (154), `evaluation/blind3/` (197),
`evaluation/blind4/` (208) and `evaluation/blind5/` (215) are frozen, each on a home the models never saw, written
by someone who did not read the prompts, the training code or the other sets (see each set's `README.md`). The rules:

- Never train or tune on them, and never read their failures to fix them. Experiments go on the dev splits.
- Score a set only for a decision, read only the totals, and write down in its README that it was used.
- Once a set has judged a training round, its results must not shape the next round's data; the next round needs
  a new set. Blind set 3 judged data v3; blind set 4 judged command model iteration 13 and FunctionGemma data v5
  and v6; blind set 5 judged data v6 (its one use), so the next round needs a sixth set.

## Build, install, test, release

### Build

JDK 21 and the Android SDK (compile SDK 36, min SDK 33).

```sh
export ANDROID_HOME=~/Library/Android/sdk     # or set sdk.dir in local.properties
./gradlew test :app:assembleDebug
```

- The bundled speech models (wake word, VAD, Moonshine Tiny, Cori) are downloaded at build time from sherpa-onnx's
  releases and checked by SHA-256 (`fetchSpeechModels` in `app/build.gradle.kts`), then packaged as assets.
- The talker needs llama.cpp's native library, which builds only when NDK 29.0.14206865 is installed in the SDK (or
  with `-Pllamacpp.native=true`, which lets the Android plugin install it). Without it a debug APK builds with a
  warning and no talker; a release build stops, unless `-Pllamacpp.native=false` says a talker-less APK is meant.
- `versionCode` is the commit count, so every later build is higher.

### Install on the tablet

The details are in [docs/TESTING.md](docs/TESTING.md). The things that bite:

- **The app lives in Android user 10** on the test tablet, not user 0 (another household profile exists). Every
  command takes `--user 10`; never install for all users. `adb shell am get-current-user` gives the number.
- **Same signing key.** Android only updates the app with a build signed by the same key. The tablet's app is signed
  with the laptop's debug key; CI's debug APKs are signed with a key made on the CI machine, so installing one means
  an uninstall, which wipes the lights, the TV pairing and every setting. Switch to release signing once, before the
  real setup ([docs/RELEASING.md](docs/RELEASING.md)).
- **Wi-Fi adb.** USB adb drops when the tablet is under memory pressure. With Wireless debugging on, `adb mdns services`
  lists the tablet's `_adb-tls-connect` address; a laptop already trusted over USB can `adb connect <address>:<port>`.
  With both connected, use `-s <serial>` or set `ANDROID_SERIAL`.

```sh
./gradlew :app:assembleDebug
adb install -r -d --user 10 app/build/outputs/apk/debug/app-debug.apk
```

#### The fine-tuned models

FunctionGemma and the talker are our own fine-tunes, published on Hugging Face:
[`Feleir/privateassistant-functiongemma-home`](https://huggingface.co/Feleir/privateassistant-functiongemma-home)
(Gemma Terms of Use) and
[`Feleir/privateassistant-talker-qwen3-0.6b-gguf`](https://huggingface.co/Feleir/privateassistant-talker-qwen3-0.6b-gguf)
(Apache-2.0). Settings → Tablet & privacy → Downloads → the model → **Download** fetches the file at the commit the
app pins and checks it against its pinned SHA-256 and size before using it; nothing is fetched without that tap.
FunctionGemma's row shows the Gemma notice, with links to the Gemma Terms of Use and the Prohibited Use Policy.
While the repositories are private, the download says the model isn't available from Hugging Face yet.

#### Installing the fine-tuned models by hand

The alternative to the download, for a tablet without internet or a file you trained yourself: copy the file in from
the laptop, or put it on the tablet and use **From file**.

| Model | Pinned download | File on the laptop (from training) | Copied to | Marker |
|---|---|---|---|---|
| FunctionGemma | `https://huggingface.co/Feleir/privateassistant-functiongemma-home/resolve/6dc6f07524169d736e34453b76a2d3ee0c7c284f/functiongemma-home_q8_ekv1024.litertlm` | `runs/fg-v6-litertlm-mp/functiongemma-home_q8_ekv1024.litertlm` | `files/models/command.litertlm` | `.command.ready` |
| The talker | `https://huggingface.co/Feleir/privateassistant-talker-qwen3-0.6b-gguf/resolve/a890e339439d7c1c2ae0fec568d778ff0390e913/talker-v2.gguf` | `talker/runs/talker-v2.gguf` | `files/models/talker.gguf` | `.talker.ready` |

The training paths are under `~/.cache/privateassistant-finetune/`; anyone else downloads the file first (`curl -L -o
<file> <pinned download>`). For FunctionGemma:

```sh
F=~/.cache/privateassistant-finetune/runs/fg-v6-litertlm-mp/functiongemma-home_q8_ekv1024.litertlm   # or the downloaded file
shasum -a 256 $F          # must print the SHA-256 pinned in ModelCatalog.COMMAND_TIER
adb push $F /data/local/tmp/command.litertlm
adb shell run-as dev.privateassistant.app --user 10 sh -c "'mkdir -p files/models && rm -f files/models/.command.ready && cp /data/local/tmp/command.litertlm files/models/command.litertlm'"
adb shell rm /data/local/tmp/command.litertlm
adb shell am force-stop --user 10 dev.privateassistant.app
adb shell am start --user 10 -n dev.privateassistant.app/.MainActivity
```

The talker goes the same way, with its own file name and marker. At start the app finds a file of the pinned size
without a marker, checks its SHA-256 once, and then treats it as installed (`ModelManager.adoptCopied`). A different
file is reported in Settings and not used. Without adb: Settings → Tablet & privacy → Downloads → the model →
**From file**. Checks after installing are in [docs/TESTING.md](docs/TESTING.md), "Installing the command tier" and
"Installing the talker".

### Test

```sh
./gradlew test                                   # every module's unit tests, including Robolectric and screenshot tests
./gradlew :app:compileDebugAndroidTestKotlin     # the on-device benchmarks still compile
./gradlew :assistant:eval                        # the command model on the sample home
./gradlew :speechcheck:test                      # speech models end to end (Linux x86-64)
```

- The screenshot tests re-render every PNG in `docs/ux/proposed/`. After a run, restore the ones the change did not
  mean to alter (`git checkout -- docs/ux/proposed && git clean -fq docs/ux/proposed`).
- On the tablet, measure with `DeviceBenchmark`, `SpeechBenchmark`, `SmallModelBenchmark`, `LlamaEngineBenchmark` and
  `ReplyWriterBenchmark`, run one at a time with `adb shell am instrument --user 10 -w -e class …`
  ([docs/TESTING.md](docs/TESTING.md)).
- **Never run `connectedAndroidTest`.** It uninstalls the app afterwards and wipes the pairing, the lights and the
  models.
- Settings → Tablet & privacy → Advanced → **Check the assistant** runs about 180 requests against a copy of the real
  home without switching anything.

### Release

Push a tag `v*`: the Release workflow runs the tests, builds a release-signed APK and publishes it with its SHA-256 as
a GitHub Release. Because the APK is GPL-3.0-or-later as a whole, the release also attaches the eSpeak NG and
sherpa-onnx source it was built from and says in its notes where all the source is. Signing secrets, version numbers
and backups are in [docs/RELEASING.md](docs/RELEASING.md).

## Adding a lights provider

A new light system (Hue, Shelly, Home Assistant, …) is a `DeviceDriver` (`core/.../Home.kt`) registered in
`AppGraph`. The assistant, the tools and both models work only through names, rooms and capabilities, so nothing is
retrained. The step-by-step guide, a skeleton driver that compiles (`ExampleLightDriverTest`) and a checklist are in
[docs/LIGHT-PROVIDERS.md](docs/LIGHT-PROVIDERS.md), with the design for a provider registry and several Casambi
networks.

## Privacy

- **Audio and transcripts never leave the tablet** and are not stored. Logs carry outcomes, tool names, timings and
  lengths, never what was said, device names or tool arguments (`AssistantReply.logLine`, the voice log lines).
  Diagnostics are redacted of the light network's name and address, the TV's name and address, and the town before
  sharing (`diag/Redaction.kt`). "Keep a list of what I heard" (off by default) keeps the last requests on the
  tablet only, in the no-backup folder.
- **General questions go out only with consent**: the first-run wizard asks "Look things up online" right after
  voice (On is pre-chosen, and leaving the step records the choice); a tablet set up before that step
  is asked once and stays off until it answers. Off, or offline, a question is declined and nothing is sent. On, only
  the question's words go to English Wikipedia, under a User-Agent naming the app, its version and the project's
  repository (no person's details).
- **Nothing from outside steers the home.** News headlines, place names from the weather and looked-up answers are
  spoken but never handed back to a model, so a hostile headline cannot make it act.
- **Every internet request goes to a known host.** Some paths check the host on every request: weather and news
  through `AllowlistHttp` (https only, the weather service and the household's own feeds, no redirects), Wikipedia
  through its own `AllowlistHttp`, and model downloads through `ModelCatalog.isDownloadHost`, which checks each
  redirect too. Others rely on a fixed constant, with no check: Casambi (`NetworkRepository.API`,
  `https://api.casambi.com`; redirects are followed) and "Check for updates" (`UpdateCheck.HOST`, `api.github.com`;
  no redirects, and the repository name is validated). The TV links stay on the home network.
- **Keys stay on the tablet.** Light keys, the TV certificate and the Settings PIN hash are in app storage, excluded
  from cloud backup and device-to-device transfer. Release builds are not debuggable, so they can't be copied off over
  USB. "Teach it your voice" recordings, if kept, are in the no-backup folder.
- **What the app cannot control**: the tablet's own software, Android's location service (used only for "use this
  tablet's location"), and the one-time Android language pack download.

## Where to read more

| Doc | What it covers |
|---|---|
| [docs/MODEL-PLAN.md](docs/MODEL-PLAN.md) | The language models: the current stack, the bars, then each round's measurements |
| [docs/NLU.md](docs/NLU.md) | The command model: design, intents, retraining, evaluation, results |
| [docs/LLM-EVAL.md](docs/LLM-EVAL.md) | The `llmeval` harness |
| [finetune/README.md](finetune/README.md) | FunctionGemma and talker training and conversion commands, version pins |
| [docs/TALKER.md](docs/TALKER.md) | The talker: how it runs, its checks, streaming into speech, and its two fine-tune rounds |
| [docs/LOOKUP-SOURCES.md](docs/LOOKUP-SOURCES.md) | General-question sources compared (Wikipedia, DuckDuckGo, Wikidata, paid search, offline Kiwix) and measured |
| [docs/SPEECH.md](docs/SPEECH.md) | Speech: recognition, robustness, interrupting, and the voices |
| [docs/WAKE-WORD.md](docs/WAKE-WORD.md) | The wake word, teaching it a voice, and the measurements behind it |
| [docs/I18N-PLAN.md](docs/I18N-PLAN.md) | Languages: the owner's decisions, what phase 0 built, the models for Spanish, and the remaining phases |
| [docs/ADDING-A-LANGUAGE.md](docs/ADDING-A-LANGUAGE.md) | How to add a language: the pack's files, string resources, models to train, evaluation, licences |
| [docs/TV.md](docs/TV.md) | The TV box's two links, the Samsung TV's sound, ducking, setup, failure modes, on-device tests |
| [docs/LIGHT-PROVIDERS.md](docs/LIGHT-PROVIDERS.md) | Adding a lights provider today, and the design for a registry and several networks |
| [docs/TESTING.md](docs/TESTING.md) | Installing on the tablet, installing models by hand, benchmarks, the on-tablet checks with their results tables |
| [docs/RELEASING.md](docs/RELEASING.md) | Signing, releases, version numbers, backups, a forgotten PIN |
| [docs/UX.md](docs/UX.md) | The UI's design rules, every screen with its screenshots, and what is left to do |
| [docs/ux/VOICE-FEEDBACK.md](docs/ux/VOICE-FEEDBACK.md) | What the screen shows while the assistant listens, works and answers |
| [docs/MEMORY.md](docs/MEMORY.md) | Where the app's memory goes, model by model, and the options to save it (measured on the Mac) |
| [evaluation/README.md](evaluation/README.md) | The blind sets (what each holds, when each was used, how to score and write one) and every other test set |

The Casambi and Android TV modules are Kotlin ports of Apache-2.0 projects; see `casambi/NOTICE` and
`androidtv/NOTICE`.

## Licence

- **Source code: Apache License 2.0** ([LICENSE](LICENSE), [NOTICE](NOTICE)). Copyright 2026 the PrivateAssistant
  authors. The Casambi and Android TV modules are ports of Apache-2.0 projects (`casambi/NOTICE`,
  `androidtv/NOTICE`).
- **A built APK: GNU GPL version 3 or later, as a whole.** sherpa-onnx's native libraries, which the app uses for
  speech, have eSpeak NG (GPL-3.0-or-later) compiled in, and its data ships with the bundled voice. An APK is therefore
  passed on under [GPL-3.0-or-later](LICENSES/GPL-3.0-or-later.txt) as a combined work; our own code in it stays
  available under Apache-2.0 as well. Each GitHub Release carries its Corresponding Source: the tag's source archives,
  plus the eSpeak NG fork (`csukuangfj/espeak-ng` at `ed530aa1`) and sherpa-onnx v1.13.8, attached. Anyone who passes
  an APK on must do the same.
- **What is inside the APK, with each licence:** [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md); the app shows it,
  with every licence text, in Settings → Tablet & privacy → Privacy → Open-source licences. The full texts are in
  [LICENSES/](LICENSES).
- **Models and voices** keep their own licences (the [model table](#models)): the Gemma Terms of Use for FunctionGemma
  and our fine-tunes of it, Apache-2.0 for Qwen and our talker, Apache-2.0 for the command model, MIT for Moonshine,
  Silero VAD and Whisper, public domain or CC licences for the voices. The bundled wake-word model is Apache-2.0 but was
  trained by k2-fsa on GigaSpeech, whose data terms are research-only; fine for this free project, worth checking for
  any commercial use ([WAKE-WORD.md](docs/WAKE-WORD.md) plans a replacement).
- **Data files under other licences** are marked in [REUSE.toml](REUSE.toml): saved Wikipedia text in the tests and
  `llmeval/tools/`, and the demo video, are CC BY-SA 4.0 (© Wikipedia contributors).
- **Attribution the app gives while running:** "Weather data by Open-Meteo.com" (CC BY 4.0) under the weather,
  "Wikipedia says:" before a looked-up answer, and the news publisher's name before its headlines.
- **For forks:** Open-Meteo's free API is for non-commercial use only. An app with subscriptions or advertising, or any
  commercial product, needs an [Open-Meteo plan](https://open-meteo.com/en/pricing) (and must keep the attribution).

**Trademarks.** Casambi, Samsung, Android, Google TV, Gemma, Amazon, Fire, Alexa, Netflix, YouTube, BBC and other
names are trademarks of their owners, used here only to say what the app works with. This project is not affiliated
with or endorsed by any of them.

**Casambi.** The Casambi support is an independent implementation, ported from open-source, reverse-engineered
clients (casambi-bt and its forks). This project is not affiliated with, endorsed by or supported by Casambi
Technologies Oy. Each household connects its own Casambi network with its own network password; the app carries no
Casambi API key or shared credential.
