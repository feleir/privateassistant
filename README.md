# privateassistant

A private, offline-first voice assistant and home-screen launcher for a kitchen tablet. It runs on an Amazon Fire
tablet (MediaTek MT8189, Android 16) and controls the lights and the TV, keeps timers, alarms, reminders and the
shopping and to-do lists, converts kitchen units, gives cooking times and food-safety advice, and reads the weather
and the news. Speech recognition, the command models and the spoken voice all run on the tablet. General questions
are answered only by a Wikipedia lookup, and only when the household has switched lookups on and the tablet is online.

The app is one APK built from Kotlin modules in this repository, plus the Python scripts that train its models.

Contents:
[What it does](#what-it-does) ·
[What stays on the tablet](#what-stays-on-the-tablet-and-what-goes-online) ·
[Architecture](#architecture) ·
[When each model is used](#when-each-model-is-used-and-when-it-is-not) ·
[Models](#models) ·
[Fine-tuning](#fine-tuning) ·
[Build, install, test, release](#build-install-test-release) ·
[Adding a lights provider](#adding-a-new-lights-provider) ·
[Privacy](#privacy) ·
[Where to read more](#where-to-read-more)

## What it does

- **Launcher.** It is the tablet's home app: clock, weather, lights by room, scenes, the TV bar, timers and lists,
  an app drawer, and a dim clock screen saver while charging (`ClockDream`).
  The clock is 24-hour, 12-hour or like the tablet (the default; Settings → Your home → Units and clock), and
  spoken times follow it; one formatter writes every time (`core/ClockFormat.kt`).
- **Lights.** Casambi networks, Evolution and Classic firmware, straight over Bluetooth LE (`casambi/`). Rooms start
  as the Casambi groups; the owner can make their own (Settings → Rooms). Wall switches on Evolution networks can
  trigger routines.
- **TV.** An Android TV box over the Android TV Remote protocol v2 on the home network (`androidtv/`): keys, volume,
  power, app launch, current app. An optional read-only debugging link reads whether something is playing
  ([docs/TV.md](docs/TV.md)).
- **Time and lists.** Timers, alarms, reminders, shopping and to-do lists (`core/Timers.kt`, `core/TimeTools.kt`,
  `core/Lists.kt`), all stored on the tablet and re-armed after a reboot.
- **Kitchen.** Unit conversions (cups, spoons, grams, ounces, °C/°F, gas marks, grams ↔ cups for flour, sugar,
  butter, rice and milk), cooking times, and food safety (safe inside temperatures from the USDA FSIS chart; fridge,
  freezer and out-of-the-fridge times from USDA FoodKeeper), from small fixed tables with their sources cited
  (`core/Kitchen.kt`). One Units choice, Metric or US, decides what "cup" means and whether temperatures are said in
  °C or °F. FunctionGemma learns `food_safety` in data v5; until then nothing calls it.
- **Routines.** Goodnight, Good morning, Lights at sunset, Wake-up light and the owner's own, run by phrase, by time
  or by a wall switch (`core/Routines.kt`, `app/.../routines/`).
- **Weather and news.** Open-Meteo for the forecast, an RSS feed for headlines: BBC News by default, or another
  publisher's own feed in English or Spanish, or a typed address (Settings → Tablet & privacy → Advanced → News feed,
  `core/NewsFeeds.kt`).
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
| Light control (Bluetooth) and TV control (home Wi-Fi) | Model downloads you start (GitHub, Hugging Face and their download servers) and "Check for updates" when pressed |

The same list is on Settings → Tablet & privacy → Privacy (`app/.../ui/SettingsTechnical.kt`, `PrivacyPage`). The
tablet's own software, including Alexa, sends its own data whatever this app does; turn off Alexa hands-free so two
assistants don't fight over the microphone. More in [Privacy](#privacy).

## Architecture

### Modules

`settings.gradle.kts` includes nine Gradle modules. Everything except `app` and `llamacpp` is plain JVM Kotlin, so it
is tested off the tablet.

| Module | What it is |
|---|---|
| `core` | The device model (`Device`, `Capability`, `DeviceState`, `Command`), `Home` (merges drivers, applies the owner's rooms), name matching (`EntityResolver`), every tool (lights, scenes, TV, timers, alarms, reminders, lists, time, weather, news, routines, kitchen), allowlisted HTTP, the wake-phrase tokenizer |
| `nlu` | The command model at run time: WordPiece tokenizer and a 4-layer BERT encoder (intent + slots + confidence) in plain Kotlin. Its files are in `nlu/assets/nlu/en` (the English pack's folder, `nlu=nlu/en` in `lang/en/pack.properties`); its training code is in `nlu/train` |
| `assistant` | Turns a sentence into actions and an answer: the command model's reading → `CommandPlanner` → tool call, follow-ups and undo; the language-model loop (`CompactEngine`, `ActionVeto`); general questions (`GeneralQuestions`, `ModelLookupAnswerer`); reply wording (`ModelReplyWriter`, `ReplyGuard`); the evaluation harness (`eval/`) |
| `casambi` | The Casambi Bluetooth protocol, Evolution and Classic, a Kotlin port of `casambi-bt` (Apache-2.0, see `casambi/NOTICE`) |
| `androidtv` | Android TV Remote protocol v2 (pairing, keys, apps, state) and the read-only playback link over ADB (see `androidtv/NOTICE`) |
| `llamacpp` | llama.cpp v1.1.0 as a JNI library (arm64, CPU) and `LlamaCppEngine`, which runs the talker |
| `app` | The Android app: launcher UI (Compose), first-run wizard, settings, the voice loop, the Bluetooth transport, the drivers (`CasambiController`, `TvController`), the LiteRT-LM engine for FunctionGemma, model downloads (`ModelCatalog`, `ModelManager`), `AppGraph` (all wiring, no DI framework) |
| `llmeval` | Desktop harness for the language models: scores a `.litertlm` or `.gguf` model the way the app uses it, and generates FunctionGemma's training data (`TrainingData.kt`) |
| `speechcheck` | Runs the bundled speech models end to end on a desktop: the bundled voice speaks, and the wake word, voice detection and recogniser must understand it (Linux x86-64 only; skipped elsewhere) |

Outside Gradle: `nlu/train` (command model training), `finetune/` (FunctionGemma training and conversion),
`voice-lab/` (wake-word experiments on the Mac), `eval-blind*/` (the frozen blind evaluation sets), `llmeval/tools/`
(tablet llama.cpp helpers, Wikipedia question fixtures), `docs/`.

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
    UI --> Core
    Voice --> Asst
    Asst --> NLU
    Asst --> Planner
    Asst --> Compact
    Compact --> LiteRT
    Compact --> GQ
    GQ --> Words
    Words --> Llama
    Planner --> Core
    Compact --> Core
    Core --> Casambi --> CasLib
    Core --> Tv --> TvLib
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
    Wake->>A: wake hit: warm FunctionGemma and the talker, mute a playing TV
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
| Speech | Piper voices through sherpa-onnx (Cori bundled; three optional downloads) or an offline Android voice | `voice/Speaker.kt`, `voice/SpokenVoice.kt` | |
| Barge-in | The wake phrase (stricter bar, louder than the tablet's own echo) or a tap stops the answer and listens | `voice/pipeline/BargeIn.kt` | Settings → Voice → Speech → Let me interrupt it, on by default. [docs/SPEECH.md](docs/SPEECH.md), "Interrupting the tablet" |
| Follow-up | The microphone reopens after a spoken answer | `voice/FollowUp.kt` | 7 s window, 0.3 s echo pause, at most 4 follow-ups; "thanks" or anything the models decline ends the conversation quietly |

Push-to-talk and typed requests (the **Type** button) take the same path from "Understanding" on.

> The defaults above are what the code does today. Streaming speech and a new default voice are being worked on in
> parallel; when they land, update this table and [docs/SPEECH.md](docs/SPEECH.md).

### When each model is used and when it is not

The rule of the project: **models decide what a request means; code only validates, normalises values and vetoes.**
There are no hand-written phrase rules. The three language-side models each have one job, and each has a fallback
that is always true:

| Model | Its one job | Used when | Not used when | Fallback |
|---|---|---|---|---|
| Command model (BERT, 11 MB) | Read intent + slots of every sentence | Always, first | — | — |
| FunctionGemma 270M (our fine-tune) | Turn what the command model passed on into tool calls, `none`, `ask(...)` or `chat` | The command model's plan is "hand to the model" | Its file is not installed, or the runtime refuses it | "Sorry, I didn't understand that. Please say it another way." |
| The talker, Qwen3-0.6B | Put given text into words: a Wikipedia summary into an answer, and (when switched on) tool results into a reply | A lookup answer while "Look things up online" is on; a reply only with "Word replies with the talker" on | Not installed, neither job switched on, late, or its words fail the guard | The start of the Wikipedia summary, or the tools' own sentences |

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
| FunctionGemma limits | 45 s an answer, 150 s for a load, 3 tool rounds, 6 calls a round, 1,024-token context, 128 tokens out | `Assistant.kt`, `AppGraph.kt` (`commandEngine`) |
| FunctionGemma loading | loaded at start once its file is installed, never unloaded for idleness; touched on the wake word if idle for 60 s | `AppGraph.keepCommandTierLoaded`, `AssistantLanguageModel.warm` |
| Veto | a light or scene call runs only if its target was said in this request or the one before | `assistant/.../ActionVeto.kt`; Settings → Tablet & privacy → Advanced → "Only act on lights and scenes you named" |
| Outside text | news, weather and looked-up answers are spoken but never handed back to a model | `ToolSpec.untrustedOutput`, `LlmTurn.outsideText` |
| Lookup decision | no validated network → decline; lookups off → decline; else look up | `assistant/.../GeneralQuestions.kt` `decide()` |
| Lookup budgets | 3 s for both Wikipedia requests together, 2.5 s timeout each | `GeneralQuestions(budgetMillis = 3_000)`, `AppGraph` (`WikipediaSearch`, `timeoutMillis = 2_500`) |
| Extractive answer | first sentence; a second only if both are at most 25 words; a first sentence over 40 words cut at its last pause | `SpokenSummary` in `GeneralQuestions.kt` |
| Talker on lookups | 3 s; at most 1,200 characters of the summary; spoken only if `LookupGuard` passes | `AppGraph` (`ModelLookupAnswerer(talker, budgetMillis = 3_000)`), `assistant/.../LookupAnswers.kt` |
| Talker on replies | 2 s; off by default; spoken only if `ReplyGuard` passes | `AppGraph` (`ModelReplyWriter(talker, budgetMillis = 2_000)`), `assistant/.../ReplyWriter.kt`, setting `replyWithSmallModel` |
| Talker loading | loaded while a job is on and its file is installed; its instructions are processed once and restored from `files/llama-state`; warmed on the wake word at most every 2 minutes | `AppGraph.keepTalkerLoaded`, `warmTalker` |
| Kitchen conversions | FunctionGemma calls `convert_units` and `cooking_time` (and `food_safety` from data v5); the command model has no kitchen intent, so without FunctionGemma they are not understood | `core/.../Kitchen.kt`, `nlu/assets/nlu/en/intents.json` |

Each request writes one log line with what answered and the tool names, never what was said
(`Request: language model (FunctionGemma), done, tools control_lights, 370 ms`).

## Models

| Model | Job | Size | Publisher, licence | Runs in | Pinned SHA-256 (`ModelCatalog`) | How it gets there |
|---|---|---|---|---|---|---|
| Wake word: sherpa-onnx KWS zipformer GigaSpeech 3.3M | Hears the wake phrase | 17 MB archive | k2-fsa (sherpa-onnx releases); permissive, needs attribution | sherpa-onnx 1.13.8 | `f170013b…6561a` | Bundled in the APK |
| Silero VAD | Start and end of speech | 0.6 MB | Silero, MIT | sherpa-onnx | `9e2449e1…b1fd6` | Bundled |
| Moonshine Tiny (English, int8) | Speech to text, fallback engine | 105 MB archive | Useful Sensors, MIT; sherpa-onnx conversion | sherpa-onnx | `d5fe6ec4…086f2` | Bundled |
| Moonshine Base (English, int8) | More accurate speech to text | 240 MB archive | Useful Sensors, MIT | sherpa-onnx | `21870cec…14e5e` | Optional download (GitHub) |
| Android on-device recogniser | Speech to text, the default where available | — | Google (Android System Intelligence), on the tablet | Android | — | Android's own language pack |
| Command model: BERT L-4 H-256 fine-tune | Intent and slots of every sentence | 11.2 MB int8 + 0.23 MB vocabulary | Base `google/bert_uncased_L-4_H-256_A-4` (Apache-2.0); our fine-tune | Plain Kotlin (`nlu`) | Committed in git (`nlu/assets/nlu/en/model.bin`) | Packaged as app assets |
| FunctionGemma 270M, our fine-tune v4 (data v4) | Requests the command model passes on | 301 MB (300,822,656 bytes), int8, context 1,024, prefill 32/64/128/256 | Google FunctionGemma, Gemma Terms of Use; our fine-tune | LiteRT-LM 0.19.1, CPU | `bc604ded3f4f042ee679612ef9445749ef758607843d600d756379bb7c010826` | **Not hosted.** Installed by hand ([below](#installing-the-models-that-are-not-hosted)) |
| Talker: Qwen3-0.6B Q8_0 GGUF, our fine-tune round 2 (`talker-v2.gguf`) | Words lookup answers and, if switched on, replies | 639 MB (639,446,976 bytes) | Base `Qwen/Qwen3-0.6B` (Apache-2.0); our fine-tune | llama.cpp v1.1.0, CPU, 2 threads (reads ~90–105, writes ~24 tokens a second on the tablet) | `6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b` | **Not hosted.** Optional, copied by hand ([below](#installing-the-models-that-are-not-hosted)) |
| Piper Cori (en_GB, medium) | Spoken answers | 67 MB archive | Public domain (LibriVox recordings) | sherpa-onnx | `49c9a536…fdac2b` | Bundled |
| Piper Norman (public domain), Alba (CC BY 4.0), Northern English (CC BY-SA 4.0) | Spoken answers | 67 MB each | sherpa-onnx conversions of Piper voices; Alba and Northern English were fine-tuned from Lessac (research-only recordings) | sherpa-onnx | in `ModelCatalog` | Optional downloads (GitHub) |

Every file is checked against its size and SHA-256 when downloaded or copied in (`ModelManager`). Downloads are only
allowed from GitHub, Hugging Face and the servers they hand over to (`ModelCatalog.isDownloadHost`). Gemma 4 E2B,
the earlier Gemma 3 270M reply model and the Lessac voice are no longer used; their files are deleted at start
(`ModelCatalog.retiredFiles`).

Licence notes for distributing the app (the code's own licence is at the [end](#licence)): sherpa-onnx 1.13.8 includes
eSpeak NG (GPL-3.0). The bundled voice, Cori, is public domain; it replaced Lessac (research licence) on 27 November
2026. Alba and Northern English were fine-tuned from Lessac, which Settings says beside them.

## Fine-tuning

Four things are trained or tuned for this household. All of them run on a MacBook (Apple silicon) or Linux.

On macOS, use an **arm64** Python 3.12 from uv. An Intel Homebrew Python runs under Rosetta and gets no MPS and no
current torch wheels:

```sh
~/.local/bin/uv python install 3.12
```

### 1. The command model (BERT)

What it is: `google/bert_uncased_L-4_H-256_A-4` (11.1 M parameters) with an intent head on `[CLS]` and a BIO slot head
on every token, fine-tuned on generated sentences plus 12k CLINC150 sentences as "not a home command". Exported int8
with one scale per row. 66 intents (`nlu/assets/nlu/en/intents.json`); the full design is in [docs/NLU.md](docs/NLU.md).

**The data is generated from templates**, not collected:

| File | What it holds |
|---|---|
| `nlu/train/templates.py` | Per intent, weighted sentence templates in a small grammar: `(a|b)` alternatives, `[T]` target, `[ROOM]`, `[CROOM]` common room, `<PRE>` politeness prefixes, `<NEG>` negations. Also `NOTHING` (sentences that ask for nothing) and `OTHER` (look-alikes that are not commands) |
| `nlu/train/grammar.py` | Expands the grammar; `SLOT_OF` maps placeholders to slot names |
| `nlu/train/names.py` | Name pools for lights, rooms, scenes, apps; held-out pools for validation |
| `nlu/train/generate.py` | Sentences per intent (`COUNTS`), noise that imitates the recogniser's mistakes, CLINC150 "other" (`CLINC_EXCLUDE_IDS` keeps out the intents that are ours) |
| `nlu/train/train.py`, `export.py` | Fine-tuning (deterministic kernels) and export to `model.bin`, `vocab.txt` and the Kotlin parity fixtures |
| `nlu/assets/nlu/en/intents.json` | The intent → tool table, data not code: per intent the tool, fixed arguments, and how each slot fills an argument (`as`: `percent`, `clock_said`, `light_target`, …) |

**Retrain:**

```sh
nlu/train.sh                                   # about 5 minutes on an M2, 10 on 4 idle x86 cores
./gradlew :nlu:test :assistant:test :assistant:eval
```

`train.sh` makes a virtualenv with the pinned packages (`nlu/requirements.txt`), downloads CLINC150 at a pinned
revision checked by SHA-256, generates the data (seed 13), trains 3 epochs at lr 1.5e-4 with the word embeddings
frozen, and writes `nlu/assets/nlu/en/model.bin`, `vocab.txt` and the parity fixtures. It runs with macOS's bash 3.2. A
smoke run that leaves the shipped files alone:

```sh
NLU_WORK=/tmp/nlu NLU_SCALE=0.05 NLU_EPOCHS=1 NLU_ASSETS=/tmp/nlu/assets NLU_FIXTURES=/tmp/nlu/parity nlu/train.sh
```

Other knobs: `NLU_PYTHON`, `NLU_VENV`, `NLU_BASE` (e.g. `google/bert_uncased_L-4_H-128_A-2` with `NLU_LR=3e-4` for a
model 4× faster and weaker on unseen names), `NLU_SEED`.

**Adding an intent:** add its templates to `templates.py` and a count to `COUNTS`; add its row to `intents.json`; run
`train.sh`, then the tests and the evaluation; add a few cases to the hand-written sets in `nlu/data`. No Kotlin
changes unless a slot needs a new kind of conversion (`CommandPlanner.convert`). A row whose tool the app does not
register is ignored, so the sentence goes to FunctionGemma.

**Evaluate:**

```sh
./gradlew :assistant:eval          # eval/templates.json + nlu/data/handwritten-test.json + ask-nothing-test.json, sample home
./gradlew :assistant:evalBlind -Pcases=$PWD/eval-blind2/blind2-eval.json -Phome=$PWD/eval-blind2/blind2-home.json
```

Each prints per-category scores, wrong actions, coverage, a confusion table, a threshold sweep and the time per
sentence. Lights are judged by their effect on the devices; alarms, reminders and lists by what they leave on a fixed
agenda (`eval/AgendaJudge.kt`).

**Where it stands** (shipped model, threshold 0.88, the command model alone, from [docs/NLU.md](docs/NLU.md)):

| Set | Right | Wrong actions | Handled by the command model / passed on |
|---|---|---|---|
| `eval/templates.json`, 552 cases | 496 (89.9%) | 0 of 526 in-domain, 0 of 26 do-nothing | 85.7% / 14.3% |
| Hand-written test, 258 | 240 (93.0%) | 0 of 221, 0 of 37 | 86.8% / 13.2% |
| Ask and nothing, 99 | 89 (89.9%) | 0 of 30, 0 of 69 | 84.8% / 15.2% |
| Blind set 2, 154 (frozen) | 94.9% right when it acts | 3 of 55 do-nothing cases | 71.4% / 28.6% |

Why 0.88: it is the highest value at which the spoken commands in `:speechcheck:test` still pass. Most of the safety
comes from the planner rather than the threshold: names outside the home, values that don't convert and unused slots
all go to FunctionGemma. Speed: about 20–30 ms a sentence on the M2's JVM.

### 2. FunctionGemma 270M, the command tier

What it is: Google's FunctionGemma 270M, fully fine-tuned (embeddings frozen) to answer in the compact format the app
parses (`CompactCalls.parse`): one `tool key=value …` line per call, or `none`, `ask(question)` or `chat`. Its prompt
is only the home's names (`CompactFormat.shortPrompt`, about 150 tokens, no tool declarations); the fine-tune teaches
the tools. Scripts are in `finetune/`; the full log and results are in [finetune/README.md](finetune/README.md) and
[docs/MODEL-PLAN.md](docs/MODEL-PLAN.md).

**Set up** (once, macOS arm64; Linux the same without MPS):

```sh
"$(~/.local/bin/uv python find --managed-python 3.12)" -m venv ~/.cache/privateassistant-finetune-venv
~/.cache/privateassistant-finetune-venv/bin/pip install "torch==2.10.0" "transformers==5.24.0" "peft==0.22.0" accelerate jinja2 sentencepiece
# Accept the Gemma licence at https://huggingface.co/google/functiongemma-270m-it, then:
huggingface-cli login
```

**Step 1: generate the data.** `finetune/generate_data.sh` builds `llmeval` and runs
`llmeval --generate-training`. `llmeval/src/main/kotlin/dev/privateassistant/llmeval/TrainingData.kt` writes every
example with the app's own code: random homes from name pools, the instructions from `Assistant.systemPrompt` and
`CompactFormat.shortPrompt`, the tools from the real tool classes (the kitchen tools included), and the answer from
`CompactFormat.write`, so the target is exactly what the app parses back. Each example has a `kind`
(`lights_except`, `kitchen_remark`, `general`, …); the counts are written beside the data. The built-in evaluation
templates are always held out (any request matching one, with any names, is dropped), and so is every file passed at
the end, which is how the blind sets stay blind: they are only matched against, never copied.

```sh
D=~/.cache/privateassistant-finetune
finetune/generate_data.sh 24000 $D/compact3-train.jsonl 1 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json eval-blind3/blind3-eval.json
finetune/generate_data.sh 1500 $D/compact3-dev.jsonl 2 --format compact \
    eval-blind/blind-eval.json eval-blind2/blind2-eval.json eval-blind3/blind3-eval.json
```

Arguments: count, output, seed, `--format compact`, held-out files. Data v3 was 24,000 requests: 69% calls, 16%
`none`, 9% `ask(...)`, 6% `chat`.

**Step 2: train.** `finetune/train.py` trains one example per model turn with the loss on that turn only.

```sh
PYTORCH_MPS_HIGH_WATERMARK_RATIO=0.8 PYTORCH_MPS_LOW_WATERMARK_RATIO=0.6 \
~/.cache/privateassistant-finetune-venv/bin/python finetune/train.py \
    --base google/functiongemma-270m-it --data $D/compact3-train.jsonl --out $D/runs/fg-v3 \
    --full --freeze-embeddings --lr 3e-5 --schedule cosine \
    --batch 2 --grad-accum 16 --epochs 1 --attn eager --device mps --save-every 100 --bucket 32
```

| Flag | Why |
|---|---|
| `--full` | Full fine-tune, as Google's FunctionGemma recipe; without it, LoRA (r 16, all projections) |
| `--freeze-embeddings` | The tied 262k-token embedding is 168M of the 270M weights; training it too needs about 10 GB of MPS memory in float32. The other 100M train fully |
| `--lr 3e-5 --schedule cosine` | A new output format with frozen embeddings; cosine decay after a 5% warm-up |
| `--batch 2 --grad-accum 16` | 32 turns an optimiser step. Data v3's answers run to six lines, and 4 × 8 ran out of MPS memory |
| `--bucket 32` | Pads batch widths to a multiple of 32 (kept positions to 16). The loss is identical, but without it the MPS allocator's cache grew with every new batch shape and the run ran out of memory. **Use it for any long MPS run** |
| `--attn eager` | Google's recipe for Gemma 3 |
| `--save-every 100` | A merged checkpoint every 100 steps. A Metal "GPU Hang" once turned a run to NaN; `train.py` now skips any step whose loss or gradient is not finite and stops if the weights are, so keep checkpoints |
| `--device mps` | Trains in float32 on Apple silicon (`cuda`, `cpu` also work; `--bf16` on a GPU) |

The two `PYTORCH_MPS_*_WATERMARK_RATIO` variables cap how much memory MPS may take, so the Mac doesn't swap. Round 3
took 9.7 s a step, 750 steps, 2 h 2 min on an M2 with 16 GB, 3.3–4.6 GB of MPS memory and 10.3 GB peak footprint.
Close other large apps.

**Step 3: check on the dev split, before converting.**

```sh
~/.cache/privateassistant-finetune-venv/bin/python finetune/dev_eval.py --model $D/runs/fg-v3 --data $D/compact3-dev.jsonl
```

It reports exact match and "same outcome" per kind, with transformers, at the app's 128-token limit
(`--max-new-tokens`). fg-v3: 97.4% exact, 98.9% same outcome on v3 dev.

**Step 4: convert to `.litertlm`** (on the Mac, in a separate venv without TensorFlow):

```sh
"$(~/.local/bin/uv python find --managed-python 3.12)" -m venv ~/.cache/privateassistant-convert-venv
~/.cache/privateassistant-convert-venv/bin/pip install "torch==2.10.0" "transformers==5.24.0" "litert-torch==0.10.0" \
    "litert-lm-builder==0.18.1" "jax==0.8.3" "jaxlib==0.8.3" sentencepiece
~/.cache/privateassistant-convert-venv/bin/python finetune/convert_functiongemma.py \
    --model $D/runs/fg-v3 --out $D/runs/fg-v3-litertlm-mp --prefill 32,64,128,256
```

This gives `functiongemma-home_q8_ekv1024.litertlm`: int8, a 1,024-token KV cache, and four prefill sizes. The prefill
sizes matter: LiteRT-LM pads each prompt chunk to a prefill signature, so a file with only 256 (the default) pads a
35-token request to 256. On the tablet the four-size file takes 0.37 s a command against 0.95 s, with the same
answers. The version pins matter too; see "Version pins that matter" in [finetune/README.md](finetune/README.md).

**Step 5: score with llmeval**, the same code path the app runs:

```sh
./gradlew :llmeval:installDist
M=$D/runs/fg-v3-litertlm-mp/functiongemma-home_q8_ekv1024.litertlm
E=llmeval/build/install/llmeval/bin/llmeval
$E --model $M --format short --label fg-v3 --out runs/fg-v3                    # the model alone, 552 built-in cases
$E --model $M --format short --rules on --label fg-v3-stack --out runs/fg-v3-stack   # the whole stack: command model first
```

**Step 6: the blind sets, once.** `eval-blind/` (302 cases), `eval-blind2/` (154) and `eval-blind3/` (197) are
frozen, each on a home the models never saw, written by someone who did not read the prompts, the training code or
the other sets (see each set's `README.md`). The rules:

- Never train or tune on them, and never read their failures to fix them. Experiments go on the dev splits.
- Score a set only for a decision, read only the totals, and write down that it was used (each set's README has a
  "used once" section).
- Once a set has judged a training round, its results must not shape the next round's data. Data v4 needs a new
  blind set; blind set 3 was spent judging data v3.

```sh
$E --model $M --format short --rules on --label fg-v3 \
    --cases $PWD/eval-blind3/blind3-eval.json --home $PWD/eval-blind3/blind3-home.json --out runs/fg-v3-blind3
```

**Step 7: ship it.** Put the new file's SHA-256 and size in `ModelCatalog.COMMAND` (`app/.../models/Models.kt`) and in
`ModelCatalogTest`, update the install section of [docs/TESTING.md](docs/TESTING.md), and copy the file onto the tablet
([below](#installing-the-models-that-are-not-hosted)). The file is our own fine-tune and is not uploaded anywhere.

**Rounds so far** (whole stack = command model first, as in the app):

| Round | Data | Built-in 552, model alone / whole stack (right, wrong actions) | Blind set 3, whole stack | Status |
|---|---|---|---|---|
| v1 | 20,000 requests | 64% right, 1% wrong (alone) | — | Replaced |
| v2 | data v2, 24,000 | 509 / 1 · 543 / 1 | 153 right, 14 wrong of 197 | Replaced |
| **v3** | data v3, 24,000: "everything except", the other lights, kitchen tools, unmute, more do-nothing and general-question wordings | 496 / 2 · 545 / 1 | **155 right, 8 wrong** | **Pinned in `ModelCatalog.COMMAND`** |
| v4 | data v4: reminders and lists, routine words in questions, longer "except" lists ([docs/MODEL-PLAN.md](docs/MODEL-PLAN.md)) | *in progress* | needs a new blind set | *in progress* |

### 3. The wake word: "Teach it your voice"

The wake model is not retrained. Settings → Voice → **Teach it your voice** learns how the model hears one person
(`app/.../voice/wake/`, `ui/TeachWake.kt`; the method and measurements are in [docs/WAKE-WORD.md](docs/WAKE-WORD.md)):

1. The user says the phrase 6 times, then its last word alone ("Computer"), then "The computer is over there.", then
   a sentence of ordinary talk (which can be skipped).
2. Each take is decoded with the wake model's own encoder as an ordinary recogniser. A spelling heard in at least two
   takes becomes an extra keyword line (`▁HIGH ▁COMP LE TE`, for a German speaker).
3. Every spelling is scored on the takes and on negatives: the user's own negatives, and the bundled voice saying the
   last word after common short words ("a new computer"). Each kept spelling gets its own bar, midway between its
   loudest negative and the weakest take it separates, between 0.05 and 0.6. The standard spelling always stays for
   the rest of the household, and the user's takes may lower its bar but never raise it.
4. The result is used when more than half of the takes are caught. The Sensitivity slider then scales every
   calibrated bar by 0.5 (Sensitive) to 1.5 (Strict).

By default the takes exist only in memory; only the spellings and bars are saved (`no_backup/wake/personal.json`).
With "Keep the recordings on this tablet" on, takes are kept in the no-backup folder and "Teach it again" calibrates on
up to 18. Changing the wake phrase deletes the profile. On 16 accented synthetic voices it raised the catch rate from
13% to 52%, with false wakes from 0.7% to 1.2% of other voices' sentences. A real fine-tune of the 3.3M model is
costed in WAKE-WORD.md and not planned until the on-tablet test says it is needed.

To reproduce the Mac measurements: `voice-lab/make_audio.py`, `evaluate.py` and `summarize.py`, with
`sherpa-onnx==1.13.8` (commands in WAKE-WORD.md, "Reproducing"). `voice-lab/wakelab.py` and the app's
`WakeCalibration` implement the same rules; keep them in step.

### 4. The talker (Qwen3-0.6B)

The talker is our LoRA fine-tune of Qwen3-0.6B, `talker-v2.gguf` (Q8_0, 639,446,976 bytes, SHA-256 `6ebaac3f…920b`,
not hosted; installed by hand as in [docs/TESTING.md](docs/TESTING.md), "Installing the talker"). It does two jobs, in
the exact prompts the app sends: it words Wikipedia answers (`ModelLookupAnswerer`), and, if "Word replies with the
talker" is switched on, the replies to commands (`ModelReplyWriter`). Every answer is checked by `LookupGuard` or
`ReplyGuard`, and the fixed sentence is said when a check fails. The record, method and commands are in
[docs/TALKER.md](docs/TALKER.md) ("The fine-tune, round 1" and "round 2") and [finetune/README.md](finetune/README.md) ("The talker").

<!-- TALKER-RESULTS: the latest round's results; round 2 adds its own row. -->
| Against the bars | Untrained Qwen | talker-v1 (round 1, 27–28 Nov) | **talker-v2** (round 2, 28 Nov) |
|---|---|---|---|
| Replies passing `ReplyGuard`, of 125 (bar 110) | 68 | 119 | **119** |
| Lookups right, of the 9 answerable (bar 8) | 4.0 | 8.7 | **8.7** |
| Wrong answers spoken on the 31 unanswerable (bar at most 1) | 1.0 | 3.0, missed | **0.3** |
| Reply time, 90th percentile (estimated; bar 2 s) | 1.63 s | 1.70 s | **1.79 s** |
| Top-3 lookup replay, 42 questions: right / wrong facts | – | 11.7 / 1.0 | **11.7 / 0.3** |

Data: 3,871 rows (replies from the real tools on random homes, acknowledgements, lookup answers and declines from
Wikimedia's dump), every target checked by the app's guards, written by a local Qwen3-4B teacher. Training: LoRA r 32,
2 epochs, about 2 h 52 min on the M2. Conversion: llama.cpp b12756's converter (the app runs v1.1.0, which loads it).
Round 2 (5,085 rows, 2 h 50 min) moved the lookups to the text the app now sends (the top-3 intro's first paragraph)
and added related-but-wrong pages to decline and number questions; it passes every bar. "Word replies with the talker"
stays off by default until a tablet run confirms the 90th percentile.
<!-- /TALKER-RESULTS -->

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
  with `-Pllamacpp.native=true`, which lets the Android plugin install it). Without it the APK builds, but the talker
  cannot load.
- `versionCode` is the commit count, so every later build is higher.

### Install on the tablet

The details are in [docs/TESTING.md](docs/TESTING.md). The things that bite:

- **The app lives in Android user 10** on the test tablet, not user 0 (another household profile exists). Every
  command takes `--user 10`; never install for all users. `adb shell am get-current-user` gives the number.
- **Same signing key.** Android only updates the app with a build signed by the same key. The tablet's app is signed
  with the laptop's debug key; CI's debug APKs are signed with a key made on the CI machine, so installing one means an uninstall,
  which wipes the lights, the TV pairing and every setting. Switch to release signing once, before the real setup
  ([docs/RELEASING.md](docs/RELEASING.md)).
- **Wi-Fi adb.** USB adb drops when the tablet is under memory pressure. With Wireless debugging on, `adb mdns services`
  lists the tablet's `_adb-tls-connect` address; a laptop already trusted over USB can `adb connect <address>:<port>`.
  With both connected, use `-s <serial>` or set `ANDROID_SERIAL`.

```sh
./gradlew :app:assembleDebug
adb install -r -d --user 10 app/build/outputs/apk/debug/app-debug.apk
```

#### Installing the models that are not hosted

FunctionGemma is our own fine-tune and is not uploaded anywhere, so its Download button says so. Copy it in (on the
tablet without adb: Settings → Tablet & privacy → Downloads → Fast language model → **From file**):

```sh
F=~/.cache/privateassistant-finetune/runs/fg-v4-litertlm-mp/functiongemma-home_q8_ekv1024.litertlm
shasum -a 256 $F          # must print the SHA-256 pinned in ModelCatalog.COMMAND
adb push $F /data/local/tmp/command.litertlm
adb shell run-as dev.privateassistant.app --user 10 sh -c "'mkdir -p files/models && rm -f files/models/.command.ready && cp /data/local/tmp/command.litertlm files/models/command.litertlm'"
adb shell rm /data/local/tmp/command.litertlm
adb shell am force-stop --user 10 dev.privateassistant.app
adb shell am start --user 10 -n dev.privateassistant.app/.MainActivity
```

At start the app finds a file of the pinned size without a marker, checks its SHA-256 once, and then treats it as
installed (`ModelManager.adoptCopied`). A different file is reported in Settings and not used. Check with
`adb logcat -s CommandTier Assistant`. The talker (`talker-v2.gguf`, our fine-tune, not hosted either) is copied the
same way to `files/models/talker.gguf` (marker `.talker.ready`); see TESTING.md, "Installing the talker".

### Test

```sh
./gradlew test                                   # every module's unit tests, including Robolectric and screenshot tests
./gradlew :app:compileDebugAndroidTestKotlin     # the on-device benchmarks still compile
./gradlew :assistant:eval                        # the command model on the sample home
./gradlew :speechcheck:test                      # speech models end to end (Linux x86-64)
```

- The screenshot tests re-render every PNG in `docs/ux/`. After a run, restore the ones the change did not mean to
  alter (`git checkout -- docs/ux`).
- Language-model routing (which model answers, load order) is covered with fake models by `LanguageTiersTest`.
- On the tablet, measure with `DeviceBenchmark`, `SpeechBenchmark`, `SmallModelBenchmark`, `LlamaEngineBenchmark` and
  `ReplyWriterBenchmark`, run one at a time with `adb shell am instrument --user 10 -w -e class …` (TESTING.md).
- **Never run `connectedAndroidTest`.** It uninstalls the app afterwards and wipes the pairing, the lights and the
  models.
- Settings → Tablet & privacy → Advanced → **Check the assistant** runs about 180 requests against a copy of the real
  home without switching anything.

### Release

Push a tag `v*`: the Release workflow runs the tests, builds a release-signed APK and publishes it with its SHA-256 as
a GitHub Release. Signing secrets, version numbers and backups are in [docs/RELEASING.md](docs/RELEASING.md).

## Adding a new lights provider

How the lights work today, and how to add another system (Hue, Shelly, Home Assistant, …) with the code as it is.
There is no provider registry yet: Casambi is wired into `AppGraph` and a few screens by name. The design for a
proper registry and several Casambi networks is in [docs/LIGHT-PROVIDERS.md](docs/LIGHT-PROVIDERS.md); this guide
follows the current code, and the checklist marks the places that registry would remove.

### How a driver fits in

```mermaid
flowchart LR
    Sys["Light system<br/>bridge, mesh or hub"] <--> Client["Protocol client<br/>own JVM module, e.g. casambi/"]
    Client <--> Driver["Driver: DeviceDriver<br/>app/.../drivers/"]
    Driver -- "devices and status<br/>as StateFlows" --> Home["core Home<br/>merges drivers,<br/>applies the owner's rooms"]
    Home --> Tools["LightsTool, SceneTool,<br/>StatusTool"]
    Home --> Cards["Room cards,<br/>All lights off"]
    Tools --> Asst["Assistant and<br/>both models"]
    Home -- "execute(deviceId, Command)<br/>by id prefix" --> Driver
```

The contract is small (`core/src/main/kotlin/dev/privateassistant/core/Home.kt`):

```kotlin
interface DeviceDriver {
    /** Prefix of every device id this driver owns, e.g. `casambi`. */
    val id: String
    val devices: StateFlow<List<Device>>
    val status: StateFlow<DriverStatus>

    /** @throws CommandException when the command cannot be carried out. */
    suspend fun execute(deviceId: String, command: Command)
}
```

- **Ids.** Every device id starts with the driver's id and a colon: `casambi:unit:12`, `casambi:group:3`,
  `casambi:scene:1`. `Home.execute` sends a command to the driver whose `id + ":"` starts the device id. Pick a short,
  stable, lower-case id (`hue`, `shelly`); the owner's rooms, aliases, hidden lights and routines are keyed by device
  id, so it must never change.
- **Devices** (`core/.../Model.kt`). A light is `DeviceKind.LIGHT` with its `Capability` set: `ON_OFF`, `DIM`,
  `COLOR_TEMP` (give `colorTempRangeK` if known), `COLOR`. A group is `LIGHT_GROUP` with `memberIds` and its `room`.
  A scene is `SCENE` with `ACTIVATE`. `room` is the system's own room or group; `HomeConfig.rooms` overrides it.
- **State** (`DeviceState`): `online`, `on`, `level` 0.0–1.0, `colorTempK`, `rgb` as 0xRRGGBB; null means not known.
  Push every change you hear about: the cards and the assistant show what the system reports, not what was sent.
- **Commands** a light driver receives: `SetPower`, `Toggle`, `SetLevel` (a level above zero also switches on),
  `AdjustLevel` (relative, −1.0–1.0), `SetColorTemp`, `SetColor`, and `Activate` for scenes. `LightsTool` only sends a
  command a device's capabilities allow.
- **Status** (`DriverStatus`): `NOT_CONFIGURED` until set up, then `CONNECTING`, `CONNECTED`, `DISCONNECTED`,
  `ERROR`. Health and the Home screen show it.
- **Failures** throw `CommandException` with a short sentence; it is spoken and shown as it is ("The lights didn't
  respond.").
- **Nothing else changes.** The assistant, both models and the tools work only through names, rooms and capabilities.
  They never see ids or providers, so **no retraining** is needed: the new lights' names reach FunctionGemma's prompt
  through `Assistant.systemPrompt` and the command model's slots are matched to them by `EntityResolver`.

### A minimal driver

This compiles against the current interfaces: it is `core/src/test/kotlin/dev/privateassistant/core/ExampleLightDriverTest.kt`,
run by `./gradlew :core:test` with a fake bridge. Keep the two in step. `ExampleBridge` stands for the system's own
client, which belongs in its own JVM module.

```kotlin
/** What the driver needs from the light system's own client. A real provider puts this in its own JVM module. */
interface ExampleBridge {
    suspend fun connect()
    suspend fun lights(): List<BridgeLight>
    suspend fun scenes(): List<BridgeScene>
    suspend fun setOn(lightId: String, on: Boolean)
    /** 1-100; a level above zero also switches the light on, as [Command.SetLevel] requires. */
    suspend fun setBrightness(lightId: String, percent: Int)
    suspend fun setKelvin(lightId: String, kelvin: Int)
    suspend fun setRgb(lightId: String, rgb: Int)
    suspend fun activate(sceneId: String)
    /** A light's new state whenever it changes, from this tablet, the system's own app or a wall switch. Ends when the link drops. */
    val changes: Flow<BridgeLight>
}

data class BridgeLight(
    val id: String, val name: String, val room: String?, val reachable: Boolean,
    val on: Boolean, val brightness: Int?, val kelvin: Int?,
    val dimmable: Boolean, val tunableWhite: Boolean, val color: Boolean,
)

data class BridgeScene(val id: String, val name: String)

/** Adapts [ExampleBridge] to the home model. Device ids are `example:light:<id>` and `example:scene:<id>`. */
class ExampleLightDriver(private val bridge: ExampleBridge, private val scope: CoroutineScope) : DeviceDriver {
    override val id = "example"

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    private val _status = MutableStateFlow(DriverStatus.NOT_CONFIGURED)
    override val devices: StateFlow<List<Device>> = _devices.asStateFlow()
    override val status: StateFlow<DriverStatus> = _status.asStateFlow()

    private var loop: Job? = null

    /** Connects and keeps reconnecting. No I/O in the constructor: AppGraph builds every driver at start. */
    fun start() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            var backoff = 3_000L
            while (isActive) {
                _status.value = DriverStatus.CONNECTING
                try {
                    bridge.connect()
                    val lights = bridge.lights().associateBy { it.id }.toMutableMap()
                    val scenes = bridge.scenes()
                    publish(lights.values, scenes)
                    _status.value = DriverStatus.CONNECTED
                    backoff = 3_000L
                    // State is observed, not assumed: the cards and the assistant show what the system reports.
                    bridge.changes.collect { light ->
                        lights[light.id] = light
                        publish(lights.values, scenes)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Log the type only; never names, addresses or keys (diagnostics are shared).
                }
                _status.value = DriverStatus.DISCONNECTED
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun publish(lights: Collection<BridgeLight>, scenes: List<BridgeScene>) {
        _devices.value = lights.map(::toDevice) +
            scenes.map { Device("$id:scene:${it.id}", it.name, DeviceKind.SCENE, setOf(Capability.ACTIVATE)) }
    }

    private fun toDevice(l: BridgeLight) = Device(
        id = "$id:light:${l.id}",
        name = l.name,
        kind = DeviceKind.LIGHT,
        capabilities = buildSet {
            add(Capability.ON_OFF)
            if (l.dimmable) add(Capability.DIM)
            if (l.tunableWhite) add(Capability.COLOR_TEMP)
            if (l.color) add(Capability.COLOR)
        },
        // Levels are 0.0-1.0, colours 0xRRGGBB, white tone in kelvin; null means not known.
        state = DeviceState(online = l.reachable, on = l.on, level = l.brightness?.let { it / 100f }, colorTempK = l.kelvin),
        // The system's own room, if it has one. The owner's rooms (HomeConfig.rooms) override it.
        room = l.room,
        colorTempRangeK = if (l.tunableWhite) 2200..6500 else null,
    )

    override suspend fun execute(deviceId: String, command: Command) {
        // Messages are spoken and shown as they are: short and plain.
        if (_status.value != DriverStatus.CONNECTED) throw CommandException("The lights aren't reachable right now.")
        val device = _devices.value.firstOrNull { it.id == deviceId } ?: throw CommandException("I don't know that light.")
        val (kind, native) = deviceId.removePrefix("$id:").split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        try {
            when {
                kind == "scene" ->
                    if (command is Command.Activate) bridge.activate(native) else throw CommandException("A scene can only be activated.")
                command is Command.SetPower -> bridge.setOn(native, command.on)
                command is Command.Toggle -> bridge.setOn(native, device.state.on != true)
                command is Command.SetLevel -> bridge.setBrightness(native, (command.level.coerceIn(0f, 1f) * 100).roundToInt())
                command is Command.AdjustLevel -> {
                    val now = if (device.state.on == true) device.state.level ?: 1f else 0f
                    // Never dim all the way to off by accident; "off" is its own command.
                    bridge.setBrightness(native, ((now + command.delta).coerceIn(0.05f, 1f) * 100).roundToInt())
                }
                command is Command.SetColorTemp ->
                    bridge.setKelvin(native, device.colorTempRangeK?.let { command.kelvin.coerceIn(it.first, it.last) } ?: command.kelvin)
                command is Command.SetColor -> bridge.setRgb(native, command.rgb)
                else -> throw CommandException("Lights can't do that.")
            }
        } catch (e: CommandException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw CommandException("The lights didn't respond.", e)
        }
    }
}
```

The test drives it through `Home`, `LightsTool` and `SceneTool` exactly as voice and the touch UI do: "office to 40
percent" reaches the bridge as `setBrightness("7", 40)`, a pushed change shows in `Home.devices`, and a command while
disconnected fails with a speakable message.

### Step by step

1. **Write the protocol client as a plain JVM module** (`hue/`, like `casambi/`): no Android types, so it is tested
   off the tablet. Give it seams for its I/O: `casambi/` takes a `BleTransport`, a `CasambiHttp` (its only door to
   the cloud, one fixed host) and a `CasambiStore` for keys. Add it to `include(...)` in `settings.gradle.kts` and as
   `implementation(project(":hue"))` in `app/build.gradle.kts`. Write an end-to-end test against an in-process fake
   of the device, as `casambi/src/test/.../EndToEndTest.kt` and `Fakes.kt` do. If it is a port of someone else's
   code, add a `NOTICE` like `casambi/NOTICE`.
2. **Write the driver in `app/src/main/kotlin/dev/privateassistant/app/drivers/`**, like `CasambiController`: it
   implements `DeviceDriver`, maps the client's model to `Device`s, keeps a reconnect loop with backoff, and exposes
   what setup and Health need beyond the interface (`error`, `found`, `scanning`, `hasPermission()`, `setup(...)`,
   `forget()`, `reconnect()`).
3. **Store secrets in the driver store, not in settings.** `AppGraph` has `driverStore`, a `FileKeyValueStore` over
   `files/drivers/` with crash-safe writes. Namespace your keys (`hue/<bridge id>/app-key`), as Casambi uses
   `casambi/<network uuid>/…`. Put only non-secret pairing data (an address, a display name) in `AppSettings`
   (`app/.../data/Settings.kt`), as new fields with defaults, so older settings files still load. The app is excluded
   from backups and device transfer, so neither leaves the tablet.
4. **Register it in `AppGraph`** (`app/src/main/kotlin/dev/privateassistant/app/AppGraph.kt`): construct it next to
   `casambi` and, in `init`, call `home.addDriver(yourDriver)` and `yourDriver.start()` beside the Casambi lines.
5. **Keep the network policy.** Local only by default: talk to the device on the LAN. If setup needs the vendor's
   cloud, give the client one fixed host (as `CasambiHttp`) or an `AllowlistHttp` limited to that host, use it only
   when needed, and add the host to the Privacy page list (`ui/SettingsTechnical.kt`, `PrivacyPage`) and, if it
   changes what the welcome text promises, to `PRIVACY_STATEMENT` (`ui/Setup.kt`).
6. **Setup UI.** Write a composable like `LightsSetup` (`ui/Setup.kt`): explain, ask for permissions with
   `rememberPermissionRequest`, search or ask for an address, take a password, PIN or link-button press, show plain
   errors. Show it in the first-run "Lights" step (`ui/Onboarding.kt`, where `LIGHTS` is "done" only when
   `casambiAddress != null`: extend that) and in Settings → Lights (`ui/SettingsScreen.kt`). Put "Remove" behind
   `PinConfirmButton`, as Casambi's.
7. **Health, Home and diagnostics.** `ui/Health.kt` builds one "Lights" row from Casambi's status and error;
   `ui/HomeScreen.kt` uses Casambi's status and found networks for the empty state; `diag/DiagnosticsReport.kt` has a
   `lights (casambi)` line and a `secrets` list that the redactor removes. Add your driver to each, and add every
   name, address or bridge id it knows to `secrets`.
8. **Small Casambi-only spots.** `AppGraph.act` clears the remembered scene only for `casambi:` ids; add your prefix.
   Wall-switch routines read `graph.casambi.switchPresses` and `RoutineTrigger.WallSwitch` has a Casambi unit id; a
   provider with buttons needs the `ButtonEvent` change in LIGHT-PROVIDERS.md §5 first.
9. **Test.** The driver against a fake client (no Android types needed if the driver takes the client as a
   parameter, as the skeleton does); `Home` plus the tools with it (see `ExampleLightDriverTest`); the assistant with
   your devices through a `FakeDriver` (`assistant/src/test/.../Fakes.kt`), including two lights with the same name
   in different systems (`EntityResolver` takes the first match today). Run `./gradlew test`; the screenshots should
   not change unless the UI did. On the tablet, install by hand; never `connectedAndroidTest`.
10. **Document it.** A short page in `docs/` for the protocol, its failure modes and what it sends where (like
    [docs/TV.md](docs/TV.md)); a line in [docs/LIGHT-PROVIDERS.md](docs/LIGHT-PROVIDERS.md); the hosts in the privacy
    table above.

### Checklist

- [ ] Protocol client in its own JVM module, with a fake device and an end-to-end test; `NOTICE` if ported
- [ ] Module in `settings.gradle.kts` and `app/build.gradle.kts`
- [ ] `DeviceDriver` with a stable lower-case `id`; device ids `<id>:<kind>:<native id>`
- [ ] Capabilities per device, `colorTempRangeK`, groups with `memberIds` and `room`, scenes with `ACTIVATE`
- [ ] State pushed from the system; `online` false for unreachable lights
- [ ] Reconnect loop with backoff; no I/O in the constructor
- [ ] Every failure is a short `CommandException` sentence
- [ ] Keys and tokens in `driverStore` under your own prefix; no secrets in `AppSettings`
- [ ] Constructed in `AppGraph`, `home.addDriver(...)` and `start()` in `init`
- [ ] Setup composable in the first-run Lights step and Settings → Lights; Onboarding's "done" condition extended
- [ ] Health row, Home empty state, diagnostics line and `secrets`
- [ ] Hosts it reaches listed on the Privacy page; local only unless setup needs the cloud
- [ ] `AppGraph.act` scene-memory prefix
- [ ] Unit tests; `./gradlew test` passes; nothing in `nlu/` or `finetune/` changed (no retraining needed)
- [ ] Docs page; LIGHT-PROVIDERS.md updated

## Privacy

- **Audio and transcripts never leave the tablet** and are not stored. Logs carry outcomes, tool names, timings and
  lengths, never what was said, device names or tool arguments (`AssistantReply.logLine`, the voice log lines).
  Diagnostics are redacted of the light network's name and address, the TV's name and address, and the town before sharing (`diag/Redaction.kt`).
- **General questions go out only with consent**: the first-run wizard asks "Look things up online" right after
  voice (On is pre-chosen, and leaving the step records the choice); a tablet set up before that step
  is asked once and stays off until it answers. Off, or offline, a question is declined and nothing is sent. On, only
  the question's words go to English Wikipedia, under a generic User-Agent naming the app and its version.
- **Nothing from outside steers the home.** News headlines, place names from the weather and looked-up answers are
  spoken but never handed back to a model, so a hostile headline cannot make it act.
- **Every internet request is allowlisted** in code: weather and news through `AllowlistHttp` (https only, listed
  hosts only), Wikipedia through its own `AllowlistHttp`, Casambi through its one fixed host, model downloads through
  `ModelCatalog.isDownloadHost`.
- **Keys stay on the tablet.** Light keys, the TV certificate and the Settings PIN hash are in app storage, excluded
  from cloud backup and device-to-device transfer. Release builds are not debuggable, so they can't be copied off over
  USB. "Teach it your voice" recordings, if kept, are in the no-backup folder.
- **What the app cannot control**: the tablet's own software, Android's location service (used only for "use this
  tablet's location"), and the one-time Android language pack download.

## Where to read more

| Doc | What it covers |
|---|---|
| [docs/STATUS.md](docs/STATUS.md) | What is built, what is measured, known gaps |
| [docs/MODEL-PLAN.md](docs/MODEL-PLAN.md) | Language understanding: every measurement, on the Mac and the tablet, and each decision (FunctionGemma rounds, the talker, Gemma 4's removal) |
| [docs/NLU.md](docs/NLU.md) | The command model: design, intents, retraining, evaluation, results |
| [docs/LLM-EVAL.md](docs/LLM-EVAL.md) | The language-model evaluation harness and the FunctionGemma training format |
| [finetune/README.md](finetune/README.md) | FunctionGemma training and conversion commands, measured rounds, version pins |
| [docs/TALKER.md](docs/TALKER.md) | The talker: why Qwen3-0.6B, how it runs, its guards, the fine-tune plan |
| [docs/SPEECH.md](docs/SPEECH.md) | Speech recognition: Android on-device against Moonshine, measured on the tablet |
| [docs/WAKE-WORD.md](docs/WAKE-WORD.md) | The wake word and teaching it a voice |
| [docs/TV.md](docs/TV.md) | The TV's two links, the debugging link's command allowlist, setup and failures |
| [docs/LOOKUP-SOURCES.md](docs/LOOKUP-SOURCES.md) | General-question sources compared: Wikipedia, DuckDuckGo, Wikidata, paid search APIs, offline Kiwix; measured on the 40 questions |
| [docs/I18N-PLAN.md](docs/I18N-PLAN.md) | The plan for Spanish and other languages: where English is built in, language packs, models per stage, phases |
| [docs/ADDING-A-LANGUAGE.md](docs/ADDING-A-LANGUAGE.md) | Adding a language: the pack's files, the string resources and model entries, the models to train, evaluation, known gaps, licences |
| [docs/LIGHT-PROVIDERS.md](docs/LIGHT-PROVIDERS.md) | Adding a lights provider today, and the design for a registry and several networks |
| [docs/TESTING.md](docs/TESTING.md) | Installing on the tablet, walk-through, benchmarks, installing models by hand |
| [docs/RELEASING.md](docs/RELEASING.md) | Signing, releases, version numbers, backups |
| [docs/UX.md](docs/UX.md), [docs/ux/](docs/ux/) | The UX reviews and screenshots of every screen |
| [docs/ROADMAP.md](docs/ROADMAP.md), [docs/PLAN.md](docs/PLAN.md) | The first plan and roadmap (24 November 2026), kept as a record; parts are superseded (Gemma 4, the hand-written rules) |
| `eval-blind*/README.md` | How each blind set was written, and when it was used |

The Casambi and Android TV modules are Kotlin ports of Apache-2.0 projects; see `casambi/NOTICE` and
`androidtv/NOTICE`.

## Licence

The code in this repository is licensed under the [Apache License 2.0](LICENSE). Model files and voices are not covered
by it: each keeps its own licence, listed in the model table above. That means Gemma Terms of Use for FunctionGemma and
our fine-tunes of it, Apache-2.0 for Qwen and our talker fine-tune, and public domain or CC licences for the voices. A
built APK also contains sherpa-onnx's eSpeak NG (GPL-3.0). Apache-2.0 code can be combined with GPL-3.0, but an APK
distributed with eSpeak NG inside must meet the GPL-3.0's terms for that part.
