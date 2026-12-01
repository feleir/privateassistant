# Architecture: how the app is put together

The detail behind the README: what each feature is and where its code lives, the modules, the calls at run time,
the voice pipeline, when each model is used (with every number and branch), every model file the app knows, and
privacy as the code enforces it. Moved here from the README on 29 November 2026. The language models' rules and
measured rounds are in [MODEL-PLAN.md](MODEL-PLAN.md); what is measured and what is still open is in
[STATUS.md](STATUS.md).

## What it does, and where in the code

- **Launcher.** It is the tablet's home app: clock, weather, lights by room, scenes, the TV bar, timers and lists,
  an app drawer, and a dim clock screen saver while charging (`ClockDream`).
  The clock is 24-hour, 12-hour or like the tablet (the default; Settings → Your home → Units and clock), and
  spoken times follow it; one formatter writes every time (`core/ClockFormat.kt`).
- **Lights.** Casambi networks, Evolution and Classic firmware, straight over Bluetooth LE (`casambi/`). Rooms start
  as the Casambi groups; the household can make its own (Settings → Rooms). Wall switches on Evolution networks can
  trigger routines.
- **TV.** An Android TV box over the Android TV Remote protocol v2 on the home network (`androidtv/`): keys, volume,
  power, app launch, current app. Optional: a read-only debugging link that reads whether something is playing, and
  the Samsung TV behind the box for volume and mute (`samsungtv/`, [TV.md](TV.md)).
- **What to watch.** A film or series looked up on Watchmode with the household's own key, the ways to watch it in
  the chosen country on the TV's apps, and "Play on TV" by app link (`core/.../watch/`, `tv/watch-links.json`,
  `app/.../watch/WhatToWatch.kt`, `app/.../watch/WatchVoice.kt`, `app/.../data/ApiKeyVault.kt`,
  [TV.md](TV.md#what-to-watch-watchmode)). Works by touch, dictation, and voice search/browse (`search_tv` and
  `what_to_watch` in FunctionGemma v8).
- **Time and lists.** Timers, alarms, reminders, shopping and to-do lists (`core/Timers.kt`, `core/TimeTools.kt`,
  `core/Lists.kt`), all stored on the tablet and re-armed after a reboot.
- **Kitchen.** Unit conversions (cups, spoons, grams, ounces, °C/°F, gas marks, grams ↔ cups for flour, sugar,
  butter, rice and milk), cooking times, and food safety (safe inside temperatures from the USDA FSIS chart; fridge,
  freezer and out-of-the-fridge times from USDA FoodKeeper), from small fixed tables with their sources cited
  (`core/Kitchen.kt`). One Units choice, Metric or US, decides what "cup" means and whether temperatures are said in
  °C or °F.
- **Routines.** Goodnight, Good morning, Lights at sunset, Wake-up light and the household's own, run by phrase, by time
  or by a wall switch (`core/Routines.kt`, `app/.../routines/`).
- **Weather and news.** Open-Meteo for the forecast ("Weather data by Open-Meteo.com" under the weather, as its
  licence asks), an RSS feed for headlines: BBC News by default, or another publisher's own feed in English or
  Spanish, or a typed address (Settings → Tablet & privacy → Advanced → News feed, `core/NewsFeeds.kt`). Headlines are
  said with their publisher's name ("From BBC News: …").
- **General questions, with consent.** Looked up on English Wikipedia with the question's words only, and only with
  "Look things up online" on. Otherwise the assistant declines and sends nothing. It never answers from a model's
  own knowledge.

Voice, touch and typing all go through the same tools, so everything voice can do can be tested without voice.

## Modules

`settings.gradle.kts` includes twelve Gradle modules. Everything except `app`, `lights` and `llamacpp` is plain JVM
Kotlin, so it is tested off the tablet.

| Module | What it is |
|---|---|
| `core` | The device model (`Device`, `Capability`, `DeviceState`, `Command`), `Home` (merges drivers, applies the household's rooms), name matching (`EntityResolver`), every tool (lights, scenes, TV, timers, alarms, reminders, lists, time, weather, news, routines, kitchen), the language packs (`core/src/main/resources/lang/`), allowlisted HTTP, the Watchmode client and TV links for What to watch (`watch/`), the wake-phrase tokenizer |
| `nlu` | The command model at run time: WordPiece tokenizer and a 4-layer BERT encoder (intent + slots + confidence) in plain Kotlin. Its files are in `nlu/assets/nlu/en` (the English pack's folder, `nlu=nlu/en` in `lang/en/pack.properties`); its training code is in `nlu/train` |
| `assistant` | Turns a sentence into actions and an answer: the command model's reading → `CommandPlanner` → tool call, follow-ups and undo; the language-model loop (`CompactEngine`, `ActionVeto`); general questions (`GeneralQuestions`, `ModelLookupAnswerer`); reply wording (`ModelReplyWriter`, `ReplyGuard`); the evaluation harness (`eval/`) |
| `casambi` | The Casambi Bluetooth protocol, Evolution and Classic, a Kotlin port of `casambi-bt` (Apache-2.0, see `casambi/NOTICE`) |
| `androidtv` | Android TV Remote protocol v2 (pairing, keys, apps, state) and the read-only playback link over ADB (see `androidtv/NOTICE`) |
| `samsungtv` | The Samsung TV's remote WebSocket (volume and mute keys) and UPnP RenderingControl (volume and mute state), and finding the TV by SSDP |
| `llamacpp` | llama.cpp v1.1.0 as a JNI library (arm64, CPU) and `LlamaCppEngine`, which runs the talker |
| `voicepipeline` | The voice loop's plain-Kotlin logic, used by `app` and `speechcheck`: listening sessions and the wake seed (`Listening.kt`), barge-in, the pre-roll, the tapped and cued takes, the wake catch-up pass, `MicRunner`. Package `dev.privateassistant.app.voice.pipeline` |
| `app` | The Android app: launcher UI (Compose), first-run wizard, settings, the voice loop, the Bluetooth transport, the drivers (`CasambiController`, `TvController`, `SamsungSoundController`), the LiteRT-LM engine for FunctionGemma, model downloads (`ModelCatalog`, `ModelManager`), `AppGraph` (all wiring, no DI framework) |
| `lights` | Standalone Android phone companion APK (~22 MB, Apache-2.0) for Casambi BLE lights: tile grid, home-screen widget, 8 Quick Settings tiles, and Android Device Controls ([LIGHTS-APP.md](LIGHTS-APP.md)) |
| `llmeval` | Desktop harness for the language models: scores a `.litertlm` or `.gguf` model the way the app uses it, and generates FunctionGemma's training data (`TrainingData.kt`) |
| `speechcheck` | Runs the bundled speech models end to end on a desktop: the bundled voice speaks, and the wake word, voice detection and recogniser must understand it (Linux x86-64 and Apple-silicon Macs; skipped elsewhere) |

Outside Gradle: `nlu/train` (command model training), `finetune/` (FunctionGemma and talker training and
conversion), `voice-lab/` (wake-word experiments on the Mac), `evaluation/blind*/` (the frozen blind evaluation sets),
`llmeval/tools/` (tablet llama.cpp helpers, Wikipedia question fixtures), `docs/`. The Python folders have their own READMEs:
[nlu/README.md](../nlu/README.md), [finetune/README.md](../finetune/README.md), [voice-lab/README.md](../voice-lab/README.md).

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

## The voice pipeline, end to end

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
| Recognition | Android's on-device recogniser (`createOnDeviceSpeechRecognizer`, fed our audio through a pipe; it never opens the microphone), else Moonshine Tiny (bundled) or Base (if downloaded) | `voice/AndroidSpeech.kt`, `voice/SpeechRouter.kt`, `Transcriber` | Android gets 6 s to answer; any failure sends the same audio to Moonshine. [SPEECH.md](SPEECH.md) |
| Understanding | Command model, then FunctionGemma, then tools | `assistant/`, `app/.../llm/` | next section |
| Reply | The tools' own sentences, or the talker's wording when switched on | `Assistant.word`, `ModelReplyWriter` | next section |
| Speech | Piper voices through sherpa-onnx (Cori bundled; three optional downloads) or an offline Android voice; a looked-up answer is spoken sentence by sentence while the talker writes it | `voice/Speaker.kt`, `voice/SpokenVoice.kt`, `voice/SpeechQueue.kt` | |
| Barge-in | Someone talking over it (by default), the wake phrase (stricter bar, louder than the tablet's own echo) or a tap stops the answer and listens | `voicepipeline/.../BargeIn.kt` | Settings → Voice → Speech → Let me interrupt it, on by default. [SPEECH.md](SPEECH.md), "Interrupting the tablet" |
| Follow-up | The microphone reopens after a spoken answer | `voice/FollowUp.kt` | 7 s window, 0.3 s echo pause, at most 4 follow-ups; "thanks" or anything the models decline ends the conversation quietly |

Push-to-talk and typed requests (the **Type** button) take the same path from "Understanding" on.

## When each model is used and when it is not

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
    R -- "no: hand to the model" --> P{"Exact phrase of one of<br/>the household's routines?"}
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
| Talker on replies | 2 s; off by default (it adds about 1.1 s to every reply); spoken only if `ReplyGuard` passes | `AppGraph` (`ModelReplyWriter(talker, budgetMillis = 2_000)`), `assistant/.../ReplyWriter.kt`, setting `replyWithSmallModel` |
| Talker loading | loaded while a job is on and its file is installed; its instructions are processed once and restored from `files/llama-state`; warmed on the wake word at most every 2 minutes | `AppGraph.keepTalkerLoaded`, `warmTalker` |
| Kitchen tools | FunctionGemma calls `convert_units`, `cooking_time` and `food_safety` (from v6); the command model has no kitchen intent, so without FunctionGemma they are not understood | `core/.../Kitchen.kt`, `nlu/assets/nlu/en/intents.json` |

Each request writes one log line with what answered and the tool names, never what was said
(`Request: language model (FunctionGemma), done, tools control_lights, 370 ms`).

## Every model file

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
| FunctionGemma 270M, our fine-tune v8 (data v8) | Requests the command model passes on | 301 MB (300,822,656 bytes), int8, context 1,024, prefill 32/64/128/256 | Google FunctionGemma, Gemma Terms of Use; our fine-tune | LiteRT-LM 0.19.1, CPU | `87e2ecbe7d3fd7b24806af685671d4c16c8f0dfbba84a9411c14bd288715dee0` | Optional download (Hugging Face, [`Feleir/privateassistant-functiongemma-home`](https://huggingface.co/Feleir/privateassistant-functiongemma-home), pinned to commit `0a52d756…`), shown with the Gemma notice; or by hand ([TESTING.md](TESTING.md#installing-the-models-by-hand)) |
| Talker: Qwen3-0.6B Q8_0 GGUF, our fine-tune round 2 (`talker-v2.gguf`) | Words lookup answers and, if switched on, replies | 639 MB (639,446,976 bytes) | Base `Qwen/Qwen3-0.6B` (Apache-2.0); our fine-tune | llama.cpp v1.1.0, CPU, 2 threads | `6ebaac3fa06bb6fe26d219d56a91d55e3eb9ab000a033474544f2cf28197920b` | Optional download (Hugging Face, [`Feleir/privateassistant-talker-qwen3-0.6b-gguf`](https://huggingface.co/Feleir/privateassistant-talker-qwen3-0.6b-gguf), pinned to commit `a890e339…`); or by hand ([TESTING.md](TESTING.md#installing-the-models-by-hand)) |
| Piper Cori (en_GB, medium) | Spoken answers | 67 MB archive | Public domain (LibriVox recordings) | sherpa-onnx | `49c9a536…fdac2b` | Bundled |
| Piper Norman (public domain), Alba (CC BY 4.0), Northern English (CC BY-SA 4.0) | Spoken answers | 67 MB each | sherpa-onnx conversions of Piper voices; Alba and Northern English were fine-tuned from Lessac (research-only recordings) | sherpa-onnx | in `ModelCatalog` | Optional downloads (GitHub) |

Every file is checked against its size and SHA-256 when downloaded or copied in (`ModelManager`). Downloads are only
allowed from GitHub, Hugging Face and the servers they hand over to (`ModelCatalog.isDownloadHost`), checked at every
redirect; our two fine-tunes are fetched at the commit of their upload (`resolve/<commit>/`), never a branch, so a
later push cannot change what an installed app gets ([PUBLISHING-MODELS.md](PUBLISHING-MODELS.md)). Gemma 4 E2B,
the earlier Gemma 3 270M reply model and the Lessac voice are no longer used; their files are deleted at start
(`ModelCatalog.retiredFiles`).

Licence notes for distributing the app: sherpa-onnx 1.13.8 includes eSpeak NG (GPL-3.0-or-later), so the APK is
GPL-3.0-or-later as a whole; see [the README's Licence section](../README.md#licence).
The bundled voice, Cori, is public domain. Alba and Northern English were fine-tuned from Lessac, whose recordings
are licensed for research only, and Settings says so beside them. The advanced recognisers are MIT (Whisper),
Apache-2.0 (the zipformer) and CC BY 4.0 (Parakeet, which asks for attribution to NVIDIA: Settings → Voice → Speech
and this table give it); none ships in the APK, and each is used only when chosen
([SPEECH.md](SPEECH.md#more-recognisers-measured)).

## Adding a lights provider

A new light system (Hue, Shelly, Home Assistant, …) is a `DeviceDriver` (`core/.../Home.kt`) registered in
`AppGraph`. The assistant, the tools and both models work only through names, rooms and capabilities, so nothing is
retrained. The step-by-step guide, a skeleton driver that compiles (`ExampleLightDriverTest`) and a checklist are in
[LIGHT-PROVIDERS.md](LIGHT-PROVIDERS.md), with the design for a provider registry and several Casambi
networks.

## Privacy, in the code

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
- **What to watch goes out only when set up**: with "Find what to watch online" on (off by default), a key stored and a
  network, only the words searched for, a title's id and the country go to `api.watchmode.com`, with the household's
  key in the `X-API-Key` header (never in a URL). Its log lines have the host and the HTTP status only. Answers are
  kept 10 minutes (searches, in memory) and 24 hours (sources, in the no-backup folder), and deleted with the key.
- **Every internet request goes to a known host.** Some paths check the host on every request: weather and news
  through `AllowlistHttp` (https only, the weather service and the household's own feeds, no redirects), Wikipedia
  through its own `AllowlistHttp`, Watchmode through its own (`api.watchmode.com` only, and only while What to watch
  is on; no image host, as the app shows no posters), and model downloads through `ModelCatalog.isDownloadHost`, which checks each
  redirect too. Others rely on a fixed constant, with no check: Casambi (`NetworkRepository.API`,
  `https://api.casambi.com`; redirects are followed) and "Check for updates" (`UpdateCheck.HOST`, `api.github.com`;
  no redirects, and the repository name is validated). The TV links stay on the home network.
- **Keys stay on the tablet.** Light keys, the TV certificate and the Settings PIN hash are in app storage, excluded
  from cloud backup and device-to-device transfer. The household's Watchmode key is sealed with AES-256-GCM by a key
  in the Android Keystore (`ApiKeyVault`) in the no-backup folder; it is never in `settings.json`, a diagnostics
  report, a log or on screen (Settings shows its last four characters). Release builds are not debuggable, so they can't be copied off over
  USB. "Teach it your voice" recordings, if kept, are in the no-backup folder.
- **What the app cannot control**: the tablet's own software, Android's location service (used only for "use this
  tablet's location"), and the one-time Android language pack download.
