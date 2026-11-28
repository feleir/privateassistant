# Languages: the plan for Spanish, and for any language after it

The owner asked (27 November 2026): "What if we need to add support for Spanish to the app? … I imagine it should
involve having internationalization on the app, so it's easier to add new languages, retraining models, etc. Take into
account that if we open-source the repo everything has to be properly documented too."

This is a plan, not a record of work done. The owner answered its questions on 28 November ("The owner's decisions", next). It covers:

1. where English is built in today, with file paths and counts;
2. how to make a language a pluggable pack, so that a third language is mostly data and training;
3. which model to use at each stage for Spanish, checked against model cards and release pages on 27 November 2026;
4. households that speak more than one language;
5. the phases, with effort, and who has to do what;
6. what an open-source contributor needs in order to add a language;
7. risks, open questions for the owner, and what to do first.

The project rule still holds: **models decide what a request means; code only validates, normalises values and
vetoes.** Nothing here adds a Spanish (or English) word list that decides an intent. The word lists that exist today
are for validation and value conversion (the guards, `SlotValues`, name fillers). They become per-language *data*;
they do not grow into rules.

Contents:
[1. Inventory](#1-inventory-where-english-is-built-in) ·
[2. Architecture](#2-architecture-a-language-is-a-pack) ·
[3. Models for Spanish](#3-models-per-stage-for-spanish) ·
[4. Mixed households](#4-mixed-language-households) ·
[5. Phases](#5-phases-effort-and-who-does-what) ·
[6. Open-source docs](#6-open-source-documentation) ·
[7. Risks, questions, first step](#7-risks-open-questions-and-the-first-step)

---

## The owner's decisions (28 November 2026)

The main point: **make the app ready for any language**, with Spanish as the first example. The owner keeps using it in
English; Spanish follows only when it is ready. The answers to §7's questions:

| # | Question | Decision |
|---|---|---|
| 1 | One language or both at once? | **One language per tablet, chosen in Settings** (§4, design 1). Bilingual mode (design 2) is not planned. |
| 2 | Which Spanish? | **es-ES** as the first example. Each language is expected to need its own trained models. |
| 3 | Spanish wake phrase | **"Holi"** by default; the owner also likes **"Topo"**. Caveat: one short two-syllable word tends to give more false wakes than a longer phrase, and "holi" is close to English "holy". Measure both on the Mac (voice-lab, the English KWS plus Teach, §3.1), together with a longer variant such as "oye Topo", before fixing the default. |
| 4 | Release order | **Release Spanish only when everything works.** |
| 5 | Translations | **Claude writes them** (string resources and the replies catalogue). The owner checks them on the tablet. |
| 6 | Spanish blind set | **Translate the English blind sets** (owner's suggestion, adopted). The translation is written and frozen *before* any Spanish training data, and the data generator never reads it. A translation keeps English word order and phrasing ("enciende las luces del salón, por favor") more than people in Spain do ("dale a la luz", "apaga la tele"), so the owner adds about 30 sentences in their own words. Those sentences count as the native check. |
| 7 | News feed | **A list of feeds to pick from** in Settings, by language (English and Spanish feeds), plus a custom URL. Built 28 November. |
| 8 | 12-hour spoken time | **Configurable:** "Like the tablet" (default), 24-hour, 12-hour. One formatter for the screens and the spoken time. Built 28 November. |
| 9 | Licence | **Fully open source.** Recommended: Apache-2.0 for the code, which matches sherpa-onnx, LiteRT-LM and the Android libraries, and is compatible with llama.cpp (MIT). Model files keep their own licences: Gemma Terms for FunctionGemma and its fine-tunes, Apache-2.0 for Qwen. **Confirmed by the owner: Apache-2.0** (`LICENSE`, 28 November). |
| 10 | One bilingual model, or a model per language? | **One model set per language, installed when the language is chosen** (below). |

**A model set per language.** §3.4 and §3.5 recommended one bilingual model. That was for switching languages
between requests (§4, design 2). With one language per tablet that need is gone, and separate packs are better:

- **English is never touched.** The English command model, FunctionGemma v4 and talker-v1 stay exactly as they are.
  A Spanish round can't regress English, so English needs no new gates or blind sets.
- **Each language is trained, gated and released on its own** (decision 4), with its own blind sets.
- **No extra memory or swapping.** The tablet loads one language's files, as it does today.
- **Download size only when chosen.** A Spanish pack is about 1 GB: command model 11 MB, FunctionGemma about
  301 MB, talker about 639 MB, voice about 65 MB, offline recogniser about 107 MB if used. Android's own recogniser
  is used where it offers es-ES.
- **Cost:** two training runs per FunctionGemma or talker round instead of one, and a not-hosted model per language
  until hosting is decided. Fine-tuned models are not uploaded today, and the owner decides whether and where packs
  are hosted for the open-source release.
- **The plan changes:**
  - §2.6: a pack lists its own model specs.
  - §3.4: the command model uses a Spanish base (or a multilingual base trained on Spanish only) instead of one
    bilingual model.
  - §3.5: a Spanish-only FunctionGemma v5-es.
  - §3.6: a Spanish talker LoRA from the same base.
  - Phase 4.4 (bilingual mode) is dropped.

**Scope for now (owner, 28 November): prepare, don't translate.** "Rather than do the full Spanish translation what
I would like you is to prepare for it." The work is phase 0: the code base ready for i18n, with English extracted as
the default pack, and `docs/ADDING-A-LANGUAGE.md` saying exactly what a new language needs. Phases 1–4 (Spanish
strings, models, voice, blind sets) wait until the owner asks for them.

**What happens first.** Phase 0 (below) makes the app pluggable with English as its only pack and no change in
behaviour: string resources, the replies catalogue, per-language value words, and models keyed by language. Spanish
work starts after that.

**Phase 0 is complete (28 November 2026).** Steps 0.1–0.8 are done (0.1 without `WakePhraseTokenizer`'s accents,
which the guide lists as a known gap). The guide for adding a language is
[ADDING-A-LANGUAGE.md](ADDING-A-LANGUAGE.md); where it and this plan differ, the guide follows the code (§6, "Done
(phase 0.8)").

---

## 1. Inventory: where English is built in

Counts come from scanning the source on 27 November 2026 (commit `b16f66b`). A "string" is a literal with a space or a
capitalised word in it, so the counts are rough. Paths are relative to the repository root; `app/...` means
`app/src/main/kotlin/dev/privateassistant/app/...`, and likewise for `core/...` and `assistant/...`.

### 1.1 Screens (Compose)

| What | Where | Count |
|---|---|---|
| Hard-coded UI text | `app/.../ui/*.kt`, mostly `Setup.kt` (144), `RoutinesScreen.kt` (119), `Health.kt` (110), `HomeScreen.kt` (71), `SettingsTechnical.kt` (66), `HomeLayouts.kt`, `SettingsScreen.kt`, `TimeAndListsUi.kt`, `AssistantBar.kt`, `Onboarding.kt` | about **1,090** literals in about 45 files; 131 are direct `Text("…")` calls, and 18 are `contentDescription = "…"` |
| Other app text shown to the user | `models/Models.kt` (titles, purposes, the "not hosted" reason: 65), `voice/SpokenVoice.kt` (23), `drivers/CasambiController.kt` and `TvController.kt` (errors), `diag/`, `routines/` | about 180 |
| String resources | `app/src/main/res/values/strings.xml` | **2** (`app_name`, `dream_name`). There are no `stringResource` calls and no `values-xx` folders |
| Hand-made plurals | `"1 app" / "$n apps"` in `AppsScreen.kt:174`, `"item"/"items"` in `TimeAndListsUi.kt:169`, `SpokenAnswers.kt:122-123`, and others | about 15 |
| Dates and days in English | `Locale.ENGLISH` with `EEEE d MMMM` in `HomeScreen.kt:312`, `HomeLayouts.kt:347,382`, `AmbientScreen.kt:111`; `d MMM` in `HomeScreen.kt:294`; `EEE HH:mm` in `SettingsScreen.kt:200` and `RoutinesScreen.kt:114`; day chips in `TimeAndListsUi.kt:435-440`; forecast day names in `HomeScreen.kt:391` | 10 places |
| The privacy text | `ui/SettingsTechnical.kt` (`PrivacyPage`, which names `en.wikipedia.org`), `PRIVACY_STATEMENT` in `ui/Setup.kt` | 1 page and 1 statement |
| Manifest | `android:localeConfig` is absent; `supportsRtl="true"` is already set | — |

**Since 28 November:** every time on screen and in speech goes through one formatter, `core/.../ClockFormat.kt` (24-hour, 12-hour or like the tablet; its `locale` is the hook for a language), and the news feeds through one list, `core/.../NewsFeeds.kt` (by language tag, English and es-ES).

### 1.2 Spoken replies and tool messages (JVM modules, not Android)

`core` and `assistant` are plain JVM Kotlin, so Android string resources cannot reach them. Their sentences are spoken,
shown in the answer card, written into FunctionGemma's training data (`TrainingData.spoken`) and handed to the
talker (`ModelReplyWriter`).

| What | Where | Count |
|---|---|---|
| Tool results (`ToolResult(…, "…")`) | `core/.../HomeTools.kt` (31), `TimeTools.kt` (42), `Kitchen.kt` (14), `RoutineEngine.kt` (12), `Info.kt` (9), `DoNotDisturb.kt` (6), `Timers.kt` (5), `Tools.kt` (4) | **123** call sites, many with several clauses. All of `core` holds about 560 literals |
| Kitchen sentences | `core/.../Kitchen.kt`: unit names and plurals, cooking-time sentences such as `"Potatoes take 15 to 20 minutes boiled …"`, aliases (`"cups"`, `"c"`, `"degrees celsius"`) | about 145 literals |
| Built-in routines | `core/.../Routines.kt`: names and phrases (`"Goodnight"`, `"good night"`, `"Good morning"`) | about 47 literals |
| TV app spoken names | `core/.../TvApps.kt` (`TvAppCatalog`) | 41 (brand names; most stay as they are) |
| Assistant sentences | `assistant/.../Assistant.kt` (`DIDNT_UNDERSTAND`, `"There's nothing I can undo."`, `"Sorry, that took too long."` …: 33), `CommandPlanner.kt` (questions back: 29), `GeneralQuestions.kt` (`NO_INTERNET_REPLY`, `SWITCHED_OFF_REPLY`, `NOT_FOUND_REPLY`, `FAILED_REPLY`) | about 70 |
| Fixed replies in the command model's table | `nlu/assets/nlu/intents.json`: `"Okay, I'll leave things as they are."`, `"What would you like me to do?"` | 2 |
| Driver and protocol errors | `CommandException("…")` in `casambi/`, `androidtv/`, `core/`, `app/.../drivers/` | 13 call sites, plus about 160 literals in `casambi` and `androidtv` (most are logs, not spoken) |
| Weather words | `core/.../Info.kt:154-180`, WMO codes to `"clear"`, `"drizzle"`, `"rain showers"`; geocoding with `language=en` (`Info.kt:100`) | about 30 |
| Spoken dates and times | `Info.kt:300-303` (`"It's $day, MMMM d"` and `"h:mm a"`: this is a 12-hour clock, unlike everything else); `ClockWords.dayPhrase`, `describeDays`, `joinWords` (`"milk, eggs and bread"`) | 6 functions |
| News feed | `HomeConfig.newsFeeds` default `https://feeds.bbci.co.uk/news/rss.xml` (`core/.../Model.kt:131`) | 1 |

### 1.3 Converting values (numbers, times, units, names)

These do not decide what a sentence means. They turn a value a model has already picked out ("half past six") into
data. Every one of them is English-only, and most of them also drop accented letters.

| What | Where | English-specific part |
|---|---|---|
| Clock times, durations, days | `core/.../ClockWords.kt` | number words `zero`…`fifty`, `"half past"`, `"quarter to"`, `"o'clock"`, `am/pm`, `"in the evening"`, `"noon"`, `weekdays`/`weekends`, day names via `Locale.ENGLISH`, `"tomorrow"`/`"tonight"` |
| Spoken numbers | `assistant/.../Numbers.kt` | `zero`…`ninety`, `"a hundred"` |
| Slot values from the command model | `assistant/.../SlotValues.kt` | `FULL`, `LOW`, `SMALL` (`"a bit"`, `"a tad"`), `LARGE`, `TODAY`, `SHOPPING_LISTS`, `COMPARATIVE` (`"warmer"`), `"a few"`/`"a couple"`, colour fillers |
| Amounts and units | `core/.../Kitchen.kt` (`KitchenUnits.find`, `Ingredients.find`, `Amounts.parse`) | aliases in English; decimals with a point (`"1.5"`); a decimal comma (`"1,5"`, normal in Spanish) is not read |
| Name matching | `core/.../EntityResolver.kt` (`FILLER`, `ALL_WORDS`, `HERE_WORDS`, `PLURAL_WORDS`, `TV_WORDS`) | `the`, `light`, `lamp`, `room`, `telly`… |
| The veto | `assistant/.../ActionVeto.kt` (`FILLER`, `ALL`, `HERE`) | as above |
| Routines, lists, TV apps | `core/.../Routines.kt:271-277`, `Lists.kt:112,134`, `TvApps.kt:161`, `TimeTools.kt:195` | filler words; list names (`"shopping"`, `"todo"`) |
| Wake-phrase removal | `app/.../voice/pipeline/Listening.kt:221-223` (`strip`) | `[A-Za-z']` only |
| Room icons | `app/.../ui/Icons.kt:70,89` | English room words pick the icon |
| Speech scoring (benchmarks) | `app/.../voice/SpeechScore.kt:24` | `[a-z0-9']` |

**A bug that matters today, in English:** fourteen places in nine files clean text with `[^a-z0-9]` (`EntityResolver.kt:87,214`,
`Routines.kt:271,274,277`, `Lists.kt:112,134`, `TimeTools.kt:195`, `SlotValues.kt:15,207`, `ActionVeto.kt:24`,
`TvApps.kt:161`, `ClockWords.kt:35`). A room called "Salón" becomes `"sal n"`. The command model strips accents
(`nlu/.../WordPiece.kt`, as BERT's uncased tokenizer does), so it hands over `"salon"`, which no longer matches
`"sal n"`. A household with Spanish room names is likely to hit this already. The fix (fold accents the same way the
tokenizer does, then keep `\p{L}`) belongs in phase 0, with tests.

**Done (phase 0.1, 27 November).** One helper, `Text.fold` (`core/.../Text.kt`): lower case with `Locale.ROOT`, NFD,
non-spacing marks dropped (exactly the tokenizer's steps, so "ñ" is "n" on both sides), then ß, æ, œ, ø and ł spelled
out. Every place above folds first and then keeps `\p{L}` where it kept `a-z` (each keeps its own `' . : %`), and so do
`ActionVeto`'s target, `Listening.strip`, `Icons`, `SpeechScore`, the Apps search, `TvRules.namesTheApp` and the done
icon's room. Nothing folded is stored: routines, lists, aliases and TV apps keep the names as typed and fold both sides
when comparing, so files saved before match as they are (tested). Tests: `core/.../AccentFoldingTest.kt`,
`assistant/.../AccentedNamesTest.kt` (through the shipped command model, with a check that `Text.fold` equals the
tokenizer's output), `app/.../AccentMatchingTest.kt`. Left for later: `WakePhraseTokenizer` still refuses an accented
wake phrase (the Settings field allows ASCII only), the speech hints keep both spellings on purpose, and the command
model's text slots (a timer label, a list item, a reminder) arrive without their accents ("café" is stored as "cafe").

**Since phase 0.6a** the English words of `ClockWords`, `Numbers`, `SlotValues`, the kitchen aliases, `EntityResolver`
and `ActionVeto` are the English pack's data (`lang/en/values.json` and `guards.json`), and the day and month names
and decimals come from the pack's locale (0.5): §2.5, "Done". `Lists.kt`, `Routines.kt`, `TvApps.kt`, `Colors` and the
room icons still hold theirs.

### 1.4 Wake word

| What | Where | English-specific part |
|---|---|---|
| Model | `ModelCatalog.WAKE` (`app/.../models/Models.kt:86`): `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01` | trained on GigaSpeech (English), 500 English BPE pieces |
| Default phrase | `AppSettings.wakePhrase = "hey computer"` (`app/.../data/Settings.kt:38`) | English |
| Tokenizer | `core/.../WakePhraseTokenizer.kt` | upper-cases and segments into the English pieces; returns null for accents ("señor" cannot be typed) |
| Teach flow | `app/.../voice/wake/TeachFlow.kt:18-21,41-42` | "Now say “The $last is over there.”" and the prompts |
| Generated negatives | `app/.../voice/wake/WakeCarriers.kt:13-16` | 14 English carrier sentences ("a new {w}", "is your {w} there") |
| Mac experiments | `voice-lab/*.py`, `core/src/test/resources/kws-expected.json` (240 phrases) | English phrases and voices |

### 1.5 Speech recognition

| What | Where | Language |
|---|---|---|
| Android on-device recogniser | `app/.../voice/AndroidSpeech.kt:206` (`EXTRA_LANGUAGE`) | `SpeechEngine.language()` (`voice/SpeechEngine.kt:34-35`) returns the tablet's English, otherwise `"en-US"`. The comment says it outright: "the assistant only understands English" |
| Moonshine Tiny (bundled), Base (download) | `ModelCatalog.STT`, `STT_BETTER` | English-only models |
| Recogniser hints | `app/.../voice/SpeechHints.kt:24-28` (`COMMAND_WORDS`) | 26 English command phrases (the home's names are passed as they are) |
| Desktop end-to-end check | `speechcheck/` | English voice, English commands |
| Tablet benchmark | `app/src/androidTest/.../SpeechBenchmark.kt` | 42 English commands |

### 1.6 Spoken voice

| What | Where | Language |
|---|---|---|
| Piper voices | `ModelCatalog.TTS` (Lessac, bundled), `TTS_NORMAN`, `TTS_CORI`, `TTS_ALBA`, `TTS_NORTHERN`; `naturalVoices` (`Models.kt:115-172`) | all English |
| Android voice fallback | `voice/Speaker.kt:313` sets `Locale.US`; `TabletVoices.of` (`SpokenVoice.kt:157`) keeps only `language == "en"`; `englishAccent()` names them | English only |
| Voice titles | `NaturalVoice.accentWords` uses `englishAccent` | English only |

### 1.7 Command model (BERT)

| What | Where | Count |
|---|---|---|
| Base model and vocabulary | `google/bert_uncased_L-4_H-256_A-4`, `nlu/assets/nlu/vocab.txt` (30,522 English WordPieces), `model.bin` (11.2 MB) | Google says the small BERTs are "English only" (https://github.com/google-research/bert) |
| Templates | `nlu/train/templates.py` | 64 intents, **391** weighted templates, plus 41 `NOTHING` and 58 `OTHER` |
| Name and value pools | `nlu/train/names.py` (rooms, fixtures, groups, scenes, places, people, colours, number words), `nlu/train/generate.py` (`TASKS`, `ITEMS`, `LISTS`, `ROUTINES`, `REPEATS`, `ALARM_LABELS`…) | about 30 pools |
| Recogniser noise | `generate.py` `MISHEARD`, `CONTRACTIONS` (`"whats"` → `"what's"`), `FILLERS` (`um`, `erm`) | English mishearings |
| Out-of-domain data | CLINC150 (CC BY 3.0, `nlu/train.sh:91-114`) | English |
| Intent table | `nlu/assets/nlu/intents.json` (66 intents) | language-neutral apart from the 2 replies |
| Tests and eval sets | `nlu/data/handwritten-test.json` (137), `ask-nothing-test.json` (55), `near-names-*.json`; `nlu/src/test/resources/parity/parity.json` | English |

### 1.8 FunctionGemma (command tier)

| What | Where | Count |
|---|---|---|
| Training data generator | `llmeval/src/main/kotlin/dev/privateassistant/llmeval/TrainingData.kt` (1,842 lines) | about **2,400** English literals: rooms, lights, scenes, cities, timer labels, routines, clock times, durations, reminders, shopping and to-do items, kitchen phrasing, do-nothing and general questions (`GENERAL`, `KNOWLEDGE`) |
| Prompts | `Assistant.systemPrompt` (`assistant/.../Assistant.kt:510-533`), `CompactFormat.shortPrompt` (`"Home commands: answer with command lines …"`, the labels `Lights:`, `Rooms:`, `Scenes:`, `There is`, `TV apps:`) | English; the short prompt is a learned trigger, so its labels can stay English |
| The date in the prompt | `Assistant.kt:503` (`EEEE d MMMM yyyy, HH:mm`, `Locale.ENGLISH`) | English |
| Tool schemas | `ToolSpec` descriptions in `core/` | English text; the **enums are language-neutral keys** (`on`, `off`, `cup`, `flour`, `shopping`), which is what makes a bilingual model straightforward |
| Free-text arguments | `time` ("as said, e.g. half past six"), `day` ("friday"), `amount`, `color`, list items, labels (`TimeTools.kt:35-36,126-127`, `HomeTools.kt:41`) | passed on as said and parsed by the English code in §1.3 |
| `ask(…)` questions | written by the model | English |
| Eval sets | `assistant/src/main/resources/eval/templates.json` (435 templates, 552 cases), `eval-blind/` (302), `eval-blind2/` (154), `eval-blind3/` (197) | English |

### 1.9 The talker and lookups

| What | Where | English-specific part |
|---|---|---|
| Reply prompt | `ModelReplyWriter.SYSTEM_PROMPT`, `plain()`, `render()` (`assistant/.../ReplyWriter.kt:113-148`) | English instructions and examples; the labels `Request:`, `Results:`, `done:`, `failed:`, `Reply:` |
| Reply guard | `ReplyGuard` (`ReplyWriter.kt:170-444`) | `NEGATIVE` (English negations), `KIND_WORDS` (about 60 English device, time and colour words), `WH`, `ON_FOLLOWERS`, `COMMON` (about 110 words), `STOP`, English number words and `"a.m."` |
| Lookup prompt | `ModelLookupAnswerer.INSTRUCTIONS`, `request()` (`LookupAnswers.kt:56-67`) | English instructions; `Question:`, `Text:` |
| Fixed sentences | `DECLINE = "The article doesn't say."` (the decline is detected by matching it), `SOURCE = "Wikipedia says:"`, `ExtractiveAnswerer`'s `"Wikipedia says: "` (`GeneralQuestions.kt:37`) | English |
| Lookup guard | `LookupGuard.same` (`LookupAnswers.kt:150-154`) compares the first **five letters** of words of 4 letters or more; `content` keeps words of at least 4 letters; `w == "I"` is the one capitalised word allowed | English-shaped heuristics |
| Summary trimming | `SpokenSummary` (`GeneralQuestions.kt:133-204`): `ABBREVIATIONS` (`mr`, `dr`, `st`, `etc`…), `"may (also) refer to"` | English |
| Wikipedia | `WikipediaSearch.HOST = "en.wikipedia.org"` (`GeneralQuestions.kt:120`), the allowlist in `AppGraph.kt:204-206`, the privacy page | English edition |
| Fixtures | `llmeval/tools/general-questions.json` (40), `general-questions-wikipedia.json`; `assistant/src/test/resources/reply/cases.json` and `assistant/.../eval/ReplyCases.kt` (125) | English |

**Since phase 0.6a** the guards' words (`ReplyGuard`, `LookupGuard`), the summary's abbreviations and "may refer to",
and the ranking's function words and endings (`LookupLanguage`) are the English pack's data (`lang/en/guards.json`,
`lookup.json`; §2.5, "Done"). **Since phase 0.6b** the prompts' instructions are the pack's (`lang/en/prompts.properties`)
and the labels stay in code, the same for every language (§2.5, "Done (phase 0.6b)"). The Wikipedia host is still in
code.

### 1.10 Tests, docs and screenshots

- About 100 test files. Roughly 280 assertions compare whole English sentences (`assertEquals("…")`), across about 33
  files. They stay as the English tests. Spanish gets its own.
- `docs/` has 14 top-level pages and `README.md`, all English. `docs/ux/` has **355 PNG screenshots**, rendered by the
  Robolectric screenshot tests (`app/src/test/.../ScreenshotTest.kt`, `@Config(qualifiers = "w1280dp-h800dp-land-hdpi")`).
  Adding `es` to the qualifiers renders the same screens in Spanish.
- There is **no `LICENSE` file** at the root. That has to be settled before outside contributors can send
  translations (§6). Since 28 November there is: `LICENSE`, Apache-2.0 (decision 9).

---

## 2. Architecture: a language is a pack

### 2.1 The idea

```mermaid
flowchart LR
    Setting["Household language<br/>HomeConfig.language<br/>(null = follow the tablet)"] --> Registry["Languages registry<br/>core: en, es"]
    Registry --> Pack["LanguagePack(es-ES)"]
    Pack --> UI["Screens<br/>res/values-es/strings.xml<br/>LocaleManager"]
    Pack --> Say["Replies<br/>core/src/main/resources/lang/es/replies.properties"]
    Pack --> Values["Value words<br/>lang/es/values.json<br/>numbers, clock, days, units, fillers"]
    Pack --> Guards["Guard words<br/>lang/es/guards.json<br/>negations, stop words, stemmer"]
    Pack --> Prompts["Talker prompts<br/>lang/es/prompts.properties"]
    Pack --> Speech["Speech<br/>wake phrase + model, recogniser tag,<br/>offline STT, Piper voices, hints"]
    Pack --> Models["Command models<br/>nlu/assets/nlu/(es or bilingual)<br/>FunctionGemma file + SHA"]
    Pack --> Lookup["Lookups<br/>es.wikipedia.org,<br/>abbreviations, disambiguation"]
```

A `LanguagePack` is one object per language in `core` (JVM, so tests see it), with its data in resource files. The
app side (`app/`) adds what only Android has: string resources, the recogniser tag, the Android voice filter. **Adding
a third language means adding files and one registry line, then training.** Code changes are needed only when the
language needs something new from the code, such as a different plural rule or a different way to write numbers.

What a pack holds:

| Part | Holds | Lives in |
|---|---|---|
| Identity | BCP-47 tag (`es-ES`), endonym ("Español"), fallback tags (`es-US` for the recogniser) | `core/.../i18n/Languages.kt` |
| Replies | every sentence the tools and the assistant say | `core/src/main/resources/lang/<tag>/replies.properties` |
| Value words | number words, clock words ("y media", "menos cuarto", "de la tarde"), relative days, repeats ("entre semana"), amount words ("un poco"), list names, name fillers ("el", "la", "luz", "lámpara"), unit and ingredient aliases, decimal separator | `lang/<tag>/values.json` |
| Guard words | negations, common sentence starters, stop words, kind words, number words, stemmer choice | `lang/<tag>/guards.json` |
| Prompts | talker reply and lookup instructions, examples, the decline sentence, the source prefix | `lang/<tag>/prompts.properties` |
| Lookups | Wikipedia host, abbreviations, the "may refer to" pattern, geocoding `language=` | `lang/<tag>/lookup.json` |
| Speech | default wake phrase, wake model spec, teach-flow prompts and carriers, recogniser tag, offline STT spec, Piper voice specs, hint words | `Languages.kt` + `ModelCatalog` (app) |
| Command models | which `nlu` model, which FunctionGemma file (SHA-256 pinned) | `ModelCatalog` + `nlu/assets/nlu/<tag>/` (`nlu/en`, 0.7) |
| UI | `values-<tag>/strings.xml` and plurals | `app/src/main/res/` |

A completeness test (`LanguagePackTest`) loads every registered pack and checks that:

- every reply key exists with the same placeholders;
- every value table is non-empty;
- the prompts parse;
- every model spec is pinned;
- `strings.xml` has every key (Android lint's `MissingTranslation` already does that last one).

**Done (phase 0.2, 28 November).** English is the only registered pack; nothing reads more than its identity yet, so
behaviour is unchanged. The code is in `core/.../i18n/`:

- **`Languages`** is the registry. `TAGS = listOf("en")` is the one line per language, and `DEFAULT_TAG = "en"`.
  `find(tag)` matches the exact tag first, then the language ("en-GB" and "en_US" find English). `of(tag)` falls back
  to English, so a tag with no pack never fails.
- **`LanguagePack`** holds:
  - `tag`, a canonical BCP 47 tag that is also the folder name;
  - `name`, the endonym;
  - `locale`, which is `Locale.ENGLISH` for English, the locale the app formats with today;
  - `recognizerTag(tablet)`, the tablet's own region if the tablet is set to that language, else the pack's `recognizer`;
  - `models` and `nluAssets`, filled in 0.7 (§2.6, "Done (phase 0.7)");
  - `text(file)` and `properties(file)`, which read the pack's files as UTF-8.

**The layout.** Each pack is one folder, `core/src/main/resources/lang/<tag>/`, on the class path of every module
and inside the APK. A Spanish pack would be `lang/es-ES/`. The folder holds only the files `PackFile` names:

| File | Step | What reads it |
|---|---|---|
| `pack.properties` | 0.2 (exists; models 0.7) | `LanguagePack.load`. Keys: `tag`, `name` (endonym), `recognizer`; from 0.7, `models.<wake\|speech\|voice\|command\|talker>=<ModelCatalog id>, …` (default first; the app's `LanguageModels`) and `nlu=<asset folder>` (`nlu/en`). Unknown keys are refused; a step adds its keys to `LanguagePack.KEYS` |
| `replies.properties` | 0.4 (exists) | `Replies` (`core/.../i18n/Replies.kt`) through `pack.properties(PackFile.REPLIES)`; the format and keys: §2.4, "Done" |
| `values.json`, `guards.json`, `lookup.json`, `speech.json` | 0.6a (exist) | `Words` (`core/.../i18n/Words.kt`): one JSON object each, a table per top-level key, decoded into the shapes `Words.kt` declares; the format and every key: §2.5, "Done (phase 0.6a)" |
| `prompts.properties` | 0.6b (exists) | `Prompts` (`core/.../i18n/Prompts.kt`) through `pack.properties(PackFile.PROMPTS)`: the parts of the models' prompts a language translates; the keys and what stays in code: §2.5, "Done (phase 0.6b)" |

**The setting.** `HomeConfig.language: String = "en"` is the first field of `HomeConfig`. A file saved before it
existed loads as English. A tag this version has no pack for is kept as saved and read as English (tested in
`LanguagesTest` and `SettingsStoreTest`).

**`LanguagePackTest`** checks:

- tags are unique, with one pack per language;
- each identity is well formed;
- every folder under `lang/` is registered, and holds no stray files.

Its hooks already run once English has the file:

- 0.4 (done): the same reply keys in every pack, each parsed by `ReplyFormat` with the same placeholders;
- 0.6a (done): the same JSON tables with the same entries, none of them empty, and each pack loaded through its
  readers (§2.5, "Done (phase 0.6a)");
- 0.6b (done): the same prompt keys in every pack, none blank, each parsed by `ReplyFormat` with English's
  placeholders, all plain values (§2.5, "Done (phase 0.6b)");
- 0.7 (done): every role named, the same roles in every pack, and each pack's `nlu` folder holding its three files;
  the ids checked against `ModelCatalog`, with the pack's language, in `:app` (§2.6, "Done (phase 0.7)").

Every hook is now filled; no `TODO(0.6b)` is left in the code.

**Speech.** `SpeechEngine.language(locale, pack)` and `AndroidSpeech(context, pack)` take the tag from the pack.
`AppGraph` passes `Languages.of(settings.home.language)`, read at start. English gives exactly the tags it gave before.

**No language row in Settings yet.** With English as the only choice, it would only change screenshots. It comes with
phase 1.2.

### 2.2 The language setting

- **One setting per household:** `HomeConfig.language` (in `core/.../Model.kt`, so tools and the assistant see it).
  As built in 0.2 it is `String = "en"`, not a nullable "follow the tablet", because the owner chose one language
  per tablet. If "Same as the tablet" is kept, it can be a value of its own. It is shown as Settings → Tablet & privacy → **Language**, with
  "Same as the tablet", "English" and "Español" as choices, and as a first step of the first-run wizard
  (`ui/Onboarding.kt`). The step shows the endonyms, so anyone can read them.
- **Screens follow it** through Android's per-app language API, `LocaleManager.setApplicationLocales`. That API needs
  API 33, and the app's minimum SDK is 33, so AppCompat is not needed. `generateLocaleConfig = true` in
  `app/build.gradle.kts` (AGP 8.1+), plus `res/resources.properties` with `unqualifiedResLocale=en-GB`, lists the
  languages in Android's own Settings → Apps → Language. Source:
  https://developer.android.com/guide/topics/resources/app-languages
- **The assistant follows it too**, but through a separate value internally (`assistantLanguage`), so §4's bilingual
  mode can later run the screens in one language and listen in two.
- **Changing the language** works like changing the wake phrase does today:
  - the wake phrase is re-tokenised and its personal profile is deleted;
  - the pack's models are offered for download if missing (§2.6);
  - built-in routines get the pack's names and phrases;
  - the owner's own names (rooms, aliases, routines, list items) are left exactly as typed.

### 2.3 Screens: Android string resources

- **Move every UI literal** into `app/src/main/res/values/strings.xml`, reading it with `stringResource` and
  `pluralStringResource`. Put Spanish in `values-es/strings.xml`. Use one `values-es` for all Spanish; add
  `values-es-rMX` only for words that really differ.
- **Plurals** go in `<plurals>`: Spanish has `one`, `many` (for millions: "1 millón de…") and `other` (CLDR,
  https://cdn.jsdelivr.net/npm/cldr-core@46.0.0/supplemental/plurals.json).
- **Text built from parts** becomes one string with placeholders. "Shopping · 3 items" is one plural, not three pieces,
  because word order changes between languages.
- **Text that comes from `core`** (Health rows from driver errors, routine names, tool replies in the answer card) goes
  through the replies catalogue (§2.4), not through resources.
- **Guard against new hard-coded text** with a unit test that fails on a new `Text("…")` or `contentDescription = "…"`
  literal in `app/.../ui` (an allowlist for brand names and symbols). Lint's `HardcodedText` only checks XML, not
  Compose.
- **Screenshots:** run the screenshot tests a second time with `qualifiers = "es-w1280dp-h800dp-land-hdpi"` and write
  the results to `docs/ux/es/`. Check a few long Spanish strings for overflow; Spanish runs about 20–30% longer than
  English.

**Done (phase 0.3, 28 November).** The words on screen are Android string resources in `app/src/main/res/values/`,
English only. Keys start with the name of the Kotlin file that uses them (`rooms_off`, `spokenanswers_title`). Three
batches did the work in parallel, one file each:

| File | What it holds | Strings | Plurals |
|---|---|---|---|
| `strings_a.xml` | Setup and onboarding, Settings' technical pages, Home, Routines, the room editor, teaching the wake phrase, the PIN pad, What I heard | 489 | 13 |
| `strings_b.xml` | Settings' groups and pages and the status rows (`Health`), the Home layouts and connection strip, the assistant bar and voice feedback, alarms, lists and the ringing screen, Spoken answers, Apps, TV apps, What's playing, TV sound | 400 | 16 |
| `strings_c.xml` | Downloads, the voice, lights, TV and Bluetooth controllers' messages, notifications, the assistant role, the update check; the rooms' and lights' state words, the TV controls, the themes, the voices and speaking speeds; the smaller screens and shared parts | 247 | 2 |
| `strings.xml` | The app's name | 2 | 0 |
| **Total** | | **1,138** | **31** |

(Recounted in 0.8 from the files: `strings_c.xml` has 247 strings, not the 256 first written here, so the total is
1,138, not 1,147.)

Two of the strings are licence names (`CC BY 4.0`, `CC BY-SA 4.0`), marked `translatable="false"`.

- **The guard.** `HardcodedTextTest` reads every Kotlin file under `app/src/main` and fails on a string literal with a
  letter in it that is passed to `Text(`, to one of the app's text composables or to a text parameter
  (`contentDescription = "…"`, `onClickLabel = "…"`). No file is exempt. Brand and product names are in
  `ALLOWED_LITERALS`.
- **Words outside composition.** Plain functions that word something take a `Context` (`Room.summary(context)`,
  `lightStatus`, `playPause`, `muteLabel`, `englishAccent`, `TabletVoice.title`), and their tests run under Robolectric
  so they still check the English words. Data that a JVM test checks without Android holds `@StringRes` ids
  (`Palette.nameRes`, `SpeakingSpeed.labelRes`, `NaturalVoice.licenceRes`).
- **Keys that are not shown.** `OTHER_LIGHTS` ("Other lights") stays the key that lights in no room are grouped and
  their room icon saved under, so icons saved before 0.3 still match. It is shown as `rooms_other_lights` through
  `roomTitle`.
- **Screenshots.** `AppClock` is the app's "now" for every time shown or scheduled: the clocks, the weather's age,
  timers, alarms and reminders, routines' next run, when a TV app was last opened, a wall switch's presses and what it
  heard. The JVM tests stop it at one moment (`TestApp`), so the screenshots are the same on every run. Timing code
  reads the system clock: latency, timeouts, the PIN pause, a notice's few seconds, the first week's example.

**Literal on purpose:**

- Brand and product names (`ALLOWED_LITERALS`), the voices' own names (Cori, Norman, Alba, Northern English), licence
  names, and symbols and digits ("−", "+", "✕", "·").
- Spoken sentences, marked `// i18n 0.4: spoken`. They go to the replies catalogue in step 0.4, as do the notices
  that `VoiceFeedback.isMishear` recognises, the Samsung TV sound messages (shown and also said) and the weather
  words.
- Dates and numbers formatted with `Locale.ENGLISH`: Home's "Thursday 26 November", the weather's "as of" and the
  percent in `Components`. These move in step 0.5.
- Text made by plain JVM code that has no Android context, each marked `i18n 0.3: left literal` with its reason:
  `weatherLine`, `forecastTime` and `weatherAsOf` (`HomeScreen`), `onLine` (`AmbientScreen`), `taughtSummary` and the
  `TeachFlow` prompts (also step 0.6), `WakeTraining.summary`, `RoutineStore.problem`,
  `TvRules.samsungAddressProblem` and a switch's stand-in name "Switch 3".
- Words stored with the data and shown as they were written: `HeardLog`'s engine and outcome words, and the saved
  place name meaning "measured here".
- Technical details in exceptions (an HTTP status, a Bluetooth address) and the shared diagnostics report, which stays
  in English like a log.

### 2.4 Replies: a catalogue the JVM modules can use

The tool sentences are needed in four places:

- spoken;
- shown in the answer card;
- written into FunctionGemma's training data (`TrainingData.kt` calls the real tools, so the targets match);
- read by the talker and `ReplyGuard`.

All four run in `core` and `assistant`, which are not Android. Three designs were considered:

| Design | For | Against |
|---|---|---|
| A. Android string resources only | one format for everything; translators know it | `core` and `assistant` cannot read them; JVM tests and `llmeval`'s data generation would need Android |
| B. One Kotlin class per language (`EnglishReplies`, `SpanishReplies`) behind an interface | type-safe; the compiler catches a missing reply; any grammar can be coded | translators have to edit Kotlin; translation tools cannot read it; a third language is code, not data |
| **C. Typed keys in Kotlin, text in `.properties` files per language, with a small ICU-style formatter** (recommended) | data, not code; Weblate, Crowdin and Transifex read Java properties; the keys and parameters are typed in Kotlin; the same files serve the app, the tests and `llmeval` | needs a small formatter and a completeness test |

**Recommended: C.**

- **Kotlin side.** `core/.../i18n/Replies.kt` declares one function per sentence with typed parameters, for example
  `fun lightNotFound(name: String): String` and `fun timerSet(seconds: Long): String`. It is backed by
  `lang/<tag>/replies.properties`, stored as UTF-8 and loaded with `PropertyResourceBundle`. An entry looks like this:

  ```properties
  light.not_found=No encuentro ninguna luz llamada {name}.
  timer.set={minutes, plural, one {Temporizador de # minuto.} other {Temporizador de # minutos.}}
  ```

- **The formatter.** About 150 lines of Kotlin. It supports `{name}`, `{n, plural, …}` with CLDR categories for each
  pack, and `{x, select, …}`. ICU4J would do this too, but it is a 13 MB jar. `android.icu` is on the tablet but not on
  the JVM.
- **Wiring.** Tools get a `Replies` from `AppGraph`, which constructs them, and are rebuilt when the language changes.
  Tests construct them with English, so all 280 English assertions keep passing without being touched.
- **Grammar to watch in Spanish.** The owner's names are used as typed, and Spanish adjectives agree in gender with
  them ("Cocina apagada" but "Salón apagado"). The code does not know the gender of "Lámpara de pie". The style rule
  for the catalogue is verb-first sentences without agreement ("He apagado Salón", "He encendido Lámpara de pie").
  The native-speaker review checks that this reads naturally; where it doesn't, a `select` on a per-device gender
  that the owner can set is the fallback, but that is not planned.

**Done (phase 0.4, 28 November).** Design C as above, English the only pack, every English sentence byte for byte
what it was. The code is in `core/.../i18n/`:

- **`lang/en/replies.properties`**: 495 replies, `key=text`, UTF-8, grouped by prefix (`lights.`, `alarm.`,
  `kitchen.`, `assistant.` …), each group with a comment saying what its placeholders hold. 444 are said by `core`
  (217 of them the kitchen tables: cooking times, food safety, unit names), 29 by `assistant` (its own sentences,
  the planner's questions back, the lookup replies) and 22 by `app` (the voice loop's notices, the drivers' spoken
  errors, the alarm's "It's 7:00.").
- **The format** (`ReplyFormat`): `{name}`; `{n, plural, =0 {…} one {…} other {…}}`, where `#` is the number and the
  categories are CLDR's for the pack's language (`PluralRules`: English and Spanish so far; a pack whose language has
  no rule is refused until one is added, a few lines); `{x, select, on {…} other {…}}`. Every plural and select has
  `other`. Unlike ICU, an apostrophe is plain text and there is no quoting: braces are always placeholders. A
  measure the household's units choose is written `[metric|US]`, as the kitchen tables did before.
- **The API.** `Say` declares each reply as a typed key, one object per prefix: `Say.Lights.notFound(name)` says
  "I couldn't find a light called {name}." in `Replies.current`. Tables keyed by data use a family instead:
  `Say.Kitchen.cooking("egg.soft")`, `Say.Weather.sky("light_rain")`, with `orNull` for an entry the table does not
  have. `Replies.load(pack)` parses a pack's file (a reply that does not parse fails naming its key); a key the pack
  lacks is said in English, so a half-done translation never goes silent.
- **Wiring.** Unlike the plan above, tools are not handed a `Replies`: `AppGraph` calls `Replies.use(pack)` once at
  start, with the pack it gives the recogniser, and every key formats with `Replies.current`, like
  `ClockFormat.current`. With one language per tablet read at start, that was the smaller change, and no tool's
  constructor or test changed.
- **Checks.** `ReplyFormatTest` (the syntax, test-first), `RepliesTest` (every key in `Say` is in English with exactly
  its placeholders, every English reply is declared, the families match the tables entry for entry) and
  `LanguagePackTest`'s 0.4 hook: every pack has English's keys, each parses with `ReplyFormat`, has the same
  placeholders (names and kinds), and uses only its language's plural categories.
- **Sentences matched by text** now match through their key: the lookup decline (`lookup.decline`, which the
  talker's instructions quote and `LookupGuard.declines` compares with), "Wikipedia says:" (`lookup.source`),
  `isMishear` (`voice.mishear`, `voice.no_speech`), `FollowUp`'s `Assistant.DIDNT_UNDERSTAND`, llmeval's time-out
  check, and `intents.json`, whose `nothing` and `ask` rows now name `planner.decline` and `planner.vague` (an older
  table's own sentence is still said as written).
- **Proof of no change.** With seed 7, `--generate-training 1500` (native and compact), `--generate-dev 300` and
  `--reply-data 1500` wrote byte-identical files before and after; `:assistant:eval` gave the same results; a dump
  of 37,000 table-driven sentences (every food, style, question, unit pair and amount, duration, day and weather
  code) was identical.

**Left as literals, and why:**

- **Prompts and model input** (step 0.6): the talker's and FunctionGemma's instructions, tool descriptions, the
  history notes "(I read out the result of …)" and llmeval's `DROPPED_REPLY`. The lookup instructions still quote the
  decline, now from the catalogue, so the text is the same.
- **Training data**: `TrainingData.kt`'s templates and `finetune/talker_data.py`'s `DECLINE` are training targets
  in their own right, outside the app (the generator calls the real tools for tool sentences, so those come from the
  catalogue already).
- **Word lists and grammar in code** (0.6): `EntityResolver`'s labels ("all lights", "X except Y"), which
  `LightsTool` also reads to pick a sentence; `ReminderTool.spoken` ("my" → "your"); `RoutineEngine.clause`
  (lower-casing a sentence's first word); the guards' words; the built-in routines' names and phrases. Since 0.6a
  the labels, the swap and the guards' words are in the pack (§2.5); the clause and the routines are not.
- **Dates and numbers** (0.5): weekday and month names (`Locale.ENGLISH`), "MMMM d", decimal points
  (`Amounts.number`); they are passed into the replies as values. Since 0.5 they come from `ClockFormat` (§2.5).
- **Screens** (0.3): app text that is shown but not spoken (driver status lines such as "Bluetooth is turned off.",
  model download errors, the teach flow) belongs to the string resources.

### 2.5 Values: parse per language, format by locale, prefer neutral forms

- **Formatting** uses the pack's `Locale`:
  - dates through `DateTimeFormatter.ofLocalizedDate` or patterns with `Locale.forLanguageTag(tag)`, and days through
    `TextStyle.FULL` in that locale;
  - numbers through `NumberFormat`: a decimal comma in Spanish ("1,5 tazas"); CLDR Spanish groups only from five
    digits, so 1000 but 10.000
    (https://cdn.jsdelivr.net/npm/cldr-numbers-full@46.0.0/main/es/numbers.json);
  - times stay 24-hour (`H:mm`), which is also CLDR's preference for Spain
    (https://cdn.jsdelivr.net/npm/cldr-core@46.0.0/supplemental/timeData.json).

  `Info.kt:303`'s `"h:mm a"` is the one 12-hour exception today. Making it 24-hour is a small, visible change, so it is
  listed separately in phase 0.
- **Units**: metric stays the default (`HomeConfig.usMeasures = false`). Spanish kitchen units ("taza", "cucharada",
  "cucharadita", "gramos") are aliases of the same `KitchenUnits` keys. Gas marks stay, but nobody in Spain uses them.
- **Parsing** of what the command model picked out (a span of words) needs per-language tables: `ClockWords`,
  `Numbers`, `SlotValues`, `Amounts`, and the name fillers. The plan is to turn the English constants into
  `lang/en/values.json` first, with no change in behaviour. Spanish then adds a `lang/es/values.json`. The functions
  stay the same code; they take the table. Spanish also needs one structural addition: "las cinco **de la tarde**"
  sets pm the way "in the evening" does, and numbers above 20 are written as one word ("veinticinco").
- **Neutral argument forms for FunctionGemma.** The tools already accept `"17:00"`, `"2026-12-03"` and digits. The
  Spanish (and later every) FunctionGemma target writes the *normalised* value:

  | Said | `time=` | `day=` | `amount=` |
  |---|---|---|---|
  | "a las cinco y media de la tarde" | `17:30` | | |
  | "a las cinco y media" (unclear) | `5:30` | | |
  | "el viernes" | | `friday` | |
  | "una taza y media" | | | `1.5` |

  The model makes the decision; the tool's existing `Prefer` logic still resolves an unclear hour. This keeps the
  Spanish parsing surface to the command model's spans only. English data keeps "as said" until a later round chooses
  to move it too.

**Done (phase 0.5, 28 November).** Dates, weekday and month names and decimals are written in one place,
`ClockFormat` (`core/.../ClockFormat.kt`), which already wrote every time of day. English writes exactly what it wrote
before; the screenshots did not change.

- **The pack.** `ClockFormat(style, tabletUses24Hour, pack = Languages.current)`; its `locale` is `pack.locale`
  (`Locale.forLanguageTag("en")` for English, the same locale as `Locale.ENGLISH`). `AppGraph` passes the household's
  pack, chosen once at start by `Languages.use(pack)`, which also calls `Replies.use(pack)` and sets
  `Languages.current`, read by `Words.current` and by a `ClockFormat` made without a pack (Clocks.kt's example).
- **Date patterns** come from the pack's `values.json` table `dates` (`DateTimeFormatter.ofPattern` letters, applied
  in the pack's locale):

  | Key | English | `ClockFormat` | Where |
  |---|---|---|---|
  | `long` | `EEEE d MMMM` | `longDate(at)` | Home's three layouts, the ambient screen |
  | `short` | `d MMM` | `shortDate(at)` | the forecast's "as of 20 Nov 08:00" (`forecastTime`) |
  | `month_day` | `MMMM d` | `monthDay(at)` | "It's Saturday, November 28." (`TimeTool`, after `weekday`) |
  | `weekday_short` | `EEE` | `dayAndClock(at)` | "Next: Mon 07:00" (Settings, Routines) |
  | `weekday_date` | `EEE d MMM` | `dateAndClock(at)` | "Mon 23 Nov, 07:00" (the list of what it heard) |

- **Names** come from the locale: `weekday(day)` ("Monday"), `weekday(day, short = true)` ("Mon") and `month(m)`
  ("December"), Java's `TextStyle.FULL` and `SHORT`. They are used for the spoken days (`ClockWords.dayPhrase`,
  `describeDays`), the date "what's the date" says, the forecast's day names and the alarm's day chips.
- **Decimals.** `decimal("1.5")` puts the locale's decimal separator in place of the point ("1,5" for Spanish; English
  keeps the point). It writes the kitchen's amounts (`Amounts.number`), a fraction in a reply's `{n}` or `#`
  (`ReplyFormat.number`) and the recogniser's confidences in the list of what it heard. Digit grouping is unchanged:
  nothing spoken is grouped, and the model sizes on screen stay `%,d` in `Locale.ROOT`.
- **The prompt's date** (`Assistant.timePreamble`, "Now: Saturday 28 November 2026, 18:25") keeps its pattern, which is
  model input, and takes its names from `ClockFormat.current.locale`; the pattern moved with the prompts (0.6b:
  `command.time_pattern`).
- **`Info.kt`'s 12-hour time** had already gone: "what time is it" follows the clock setting (decision 8).
- **Still English and not dates:** "yesterday", "as of" and "Rain" in `weatherLine`/`forecastTime` (they wait for
  string resources the JVM tests can call), technical logs (the heard-log export, wake thresholds), the voice names'
  accents (`SpokenVoice`, step 1.6).

A language needs nothing more here than its `dates` table: the names and the separator come from its locale.

**Done (phase 0.6a, 28 November).** The English value words, guard words, lookup words and speech words are data in
`core/src/main/resources/lang/en/`, read through `Words` (`core/.../i18n/Words.kt`); the code that owns each table
keeps its algorithm and reads the words from `Words.current`. Generated training data and `:assistant:eval` are
byte-identical (below). The prompts are still in the Kotlin sources (0.6b).

**How the files are read.** Each file is one JSON object; each top-level key is a table; each table is an object
whose keys are fixed. `Words.load(pack)` decodes the four files into the classes `Words.kt` declares (`ValueWords`,
`GuardWords`, `LookupWords`, `SpeechWords`), with kotlinx.serialization and snake_case keys (`every_day` for
`everyDay`): a key missing, a key unknown or a value of the wrong kind refuses the pack, naming the file. Every class
and key has a KDoc saying what it holds. The conventions:

- text is compared after the owner's own cleaning: mostly lower case with accents folded (`Text.fold`), number words
  already turned into digits where the owner does that first;
- a list of words matches whole words, each as written, and a phrase may have spaces; where the code builds a regular
  expression from a list, each entry is quoted, in the order given;
- a key ending in `_pattern` and the `rewrites` are Java regular expressions, used as they are;
- a map's keys are words or phrases and its values what they stand for: a number, or a key the code knows (a unit, a
  food, a day, a style, a question);
- no entry is empty; an entry with nothing to say is left out (`kitchen.cooking` has no `quinoa`);
- order matters only where said: `rewrites` and `clock_rewrites` apply in order, `ranking.endings` are tried in order,
  and `kitchen.units`'s order is the code's (a word two units share is the first's: "c" is a cup).

**`values.json`** (`ValueWords`):

| Table | Keys | Read by |
|---|---|---|
| `numbers` | `units` (word → 0–19), `tens` (word → 20–90), `hundred`, `one` ("a", "an": one, before "hundred" or a unit of time), `and` (whole and fraction: "one and a half") | `Numbers.wordsToDigits`; `ClockWords.normalize` (tens up to fifty only, as before); `Amounts` (units up to twelve, as before); `ReplyGuard.numbers`; `SlotValues.seconds` |
| `clock` | `oclock`, `markers` (am, pm split from digits: "7am"), `zero` ("oh": "six oh five"), `am`, `pm`, `fillers` ("at", "around"), `noon`, `midnight`, `half`, `quarter`, `minute`, `past`, `to` | `ClockWords.normalize`, `parseTime` |
| `durations` | `units` (word → seconds: "hrs" 3600), `rewrites` (`[pattern, replacement]` pairs, applied in order to the cleaned text with a space at each end: "half an hour" → "0.5 hour") | `ClockWords.parseDurationSeconds`, `SlotValues.seconds` |
| `days` | `names` (`monday` … `sunday` → their words: "mondays", "mon", "weds"), `none` ("once", "never"), `every_day`, `weekdays_pattern`, `weekends`, `morning` and `evening` (a day word that settles an unclear hour), `today`, `tomorrow`, `said_today` (for "That time has already passed today.") | `ClockWords.parseDays`, `resolve`, `saysToday`; `SlotValues.day`, `isSpokenDay` |
| `dates` | `long`, `short`, `month_day`, `weekday_short`, `weekday_date` (phase 0.5, above) | `ClockFormat` |
| `slots` | `full`, `full_phrases`, `low`, `small`, `large`, `half`, `quarter`, `quarters`, `thirds`, `counts` ("couple" 2, "few" 3), `count_article`, `weather_today`, `clock_rewrites` (literal replacements in order: "a.m." → " am "), `clock_pm`, `clock_am`, `clock_fillers`, `clock_past`, `clock_to`, `white_fillers`, `comparatives` ("warmer" → warm), `color_fillers`, `list_fillers`, `shopping_lists` ("list" alone is the shopping list, in code), `repeating`, `repeating_prefixes` ("week") | `SlotValues` |
| `names` | `filler`, `scene_filler`, `all`, `here`, `plural`, `tv`, `light` ("light", "lamp"), `determiners` ("the", "my", "our"), `plural_endings` (a label ending so takes "are": "All lights are already on.") | `EntityResolver`; `LightsTool`'s "already" sentence |
| `kitchen` | `units` (unit key → other names), `ingredients` (ingredient key → names), `fractions` ("half" 0.5, "three quarters" 0.75), `cooking` (food key → names), `cooking_styles` (food key → word → style key), `safety` (food key → names), `safety_questions` (word → `temperature`, `fridge`, `freezer` or `left_out`) | `KitchenUnits`, `Ingredients`, `Amounts`, `CookingTimes`, `FoodSafety` |
| `reminders` | `swap` ("my" → "your", "me" → "you"), `stop` (words that don't pick a reminder to cancel), `lead_ins` ("to", "i need to": dropped before what to remember) | `ReminderTool` |

**`guards.json`** (`GuardWords`):

| Table | Keys | Read by |
|---|---|---|
| `reply` | `numbers` (number words beyond `values.json`'s: "twice" 2, "dozen" 12), `time_numbers` ("noon" 12), `negative` and `negative_endings` ("n't"), `kinds` (word → the input words that allow it: "lamps" → light, lamp), `questions` (question words a question back must keep), `on_followers`, `common` (sentence starters that are not names), `stop`, `on` and `off` (the state words of the tools' confirmations), `self` ("i": also "I'll"), `joins` ("and", "but") | `ReplyGuard` |
| `lookup` | `capitalised` ("I"), `min_letters` (4), `same_prefix` (5) | `LookupGuard` |
| `veto` | `filler`, `all`, `here` (an empty target is here too, in code) | `ActionVeto` |

**`lookup.json`** (`LookupWords`): `ranking` (`function_words`, `endings`, `min_stem` 3, `same_prefix` 5;
`LookupLanguage.of(pack)`, `ENGLISH` and `current`, which `LookupRanking` and `WikipediaSearch` default to) and
`summary` (`abbreviations`, whose stop ends no sentence, and `meanings`, the phrases of a page that only lists
meanings: "may refer to"; `SpokenSummary`).

**`speech.json`** (`SpeechWords`): `hints` (the recogniser's command words after the home's names;
`SpeechHints.COMMAND_WORDS`) and `wake_carriers` (sentences with `{w}` for the wake phrase's last word;
`WakeCarriers`).

**In `replies.properties`**, because they are sentences: `lights.label_all` ("all lights") and `lights.label_except`
("{label} except {names}", the names joined by `list.and`), which `EntityResolver` builds; `EntityResolver.Match`
now says `except` itself, so `LightsTool` no longer looks for " except " in the label. And the 19 `teach.*` replies,
"Teach it your voice"'s prompts, progress and retry notices (`Say.Teach`): shown, not spoken, but `TeachFlow` runs as a
plain JVM test, where string resources can't reach; `teach.sentence` ("The {word} is over there.") is also what the
user says for the recording.

**What stayed in code, and why:**

- **The algorithms**: how a number word joins a ten, how "quarter to" counts back, the order of the checks, the edit
  distance, the guards' rules. Only their words moved.
- **Structure that is not words**: punctuation and digit patterns (`(\d)\.(\d)`, `[^\p{L}0-9 ]`), "a.m." → "am" and
  the reply guard's "a.m." in sentence splitting, the `[metric|US]` measures, `:00`, the `%` → " percent " spacing in
  `SlotValues`.
- **Keys the code and the models share**: units, foods, styles, questions, list names (`shopping`, `todo`), day keys,
  the tools' enums. A pack maps its words onto them.
- **Facts**: sizes, temperatures, gas marks, rounding.
- **`Colors`** (colour names and white tones, which `SlotValues.whiteTone` matches with "white"): not on 0.6's list;
  a language needs its colour words there next.
- **Lists, routines and TV apps** (`Lists.kt`, `Routines.kt`, `TvApps.kt` fillers, the built-in routines' names and
  phrases, `RoutineEngine.clause`), the Wikipedia host and geocoding's `language=en`, the room icons' words: not on
  0.6's list either, and left for the step that needs them.
- **Prompts** (0.6b, done below): `Assistant.systemPrompt` and `timePreamble`'s label, `CompactFormat`'s short prompt,
  `ModelReplyWriter.SYSTEM_PROMPT` with `plain()` and `render()`, and `ModelLookupAnswerer.INSTRUCTIONS` with
  `request()` and `LookupGuard.clean`'s "Answer:".

**Checks.** `LanguagePackTest`: every pack has English's tables in each file, with the same entries, and no list, map
or string empty at any depth (`everyPackHasTheDefaultPacksWordsAndPrompts`); every pack loads through `Words.load`,
the keys its maps name exist in the code (`KitchenUnits.keys`, `CookingTimes.keys` and each food's styles,
`FoodSafety.keys` and `QUESTIONS`), `days.names` covers the week, the patterns and rewrites compile, the date patterns
format, and every wake carrier has `{w}` (`everyPackLoadsThroughItsReaders`). `RepliesTest` covers the new replies.

**Proof of no change.** Before and after, with seed 7: `--generate-training 1500` native and compact, `--generate-dev
300` and `--reply-data 1500` wrote byte-identical files (the same as `finetune/generate_data.sh 1500 … 7`), and
`:assistant:eval -Pfailures` printed the same report apart from its latency lines. All tests passed unchanged, and no
screenshot changed.

**Adding a language** means writing these four files with every table and key English has (`LanguagePackTest` names
what is missing or malformed). The tables hold words; where a language's grammar differs, the code needs a change
first, with tests. For Spanish: "veinticinco" can be one more entry in `numbers.units`, but "treinta y cinco" joins a
ten and a unit with a word, which `Numbers` and `ClockWords` don't read yet; "de la tarde" after the hour fits
`clock.pm` as a phrase.

**Done (phase 0.6b, 28 November).** The prompts are in the pack, in the parts a language translates; the labels the
code writes and reads back stay in code, the same for every language. Every prompt the models are given renders byte for
byte as before (below).

**The file.** `lang/en/prompts.properties`, read by `Prompts` (`core/.../i18n/Prompts.kt`) through
`pack.properties(PackFile.PROMPTS)`. The syntax is `replies.properties`'s: `key=text`, `{name}` placeholders formatted
by `ReplyFormat`, an apostrophe plain, `\n` a new line, a line ending in `\` continued on the next (whose leading spaces
are dropped). Values are put in as they are, so braces in what the user said are never read as placeholders.
`Prompts.current` follows `Languages.current`, as `Words.current` does; a key a pack lacks is written in English, as a
reply is. Each key has a typed function (`Prompts.current.replySystem()`, `lookupSystem(decline)`), and
`Prompts.KEYS` lists every key with its placeholders.

| Key | Placeholders | Read by | Model |
|---|---|---|---|
| `command.system` | | `Assistant.systemPrompt`: the instructions before the home's names (measured on Gemma 4, variant v4) | a general model, the native training data; FunctionGemma is given only the name lines |
| `command.time`, `command.time_pattern` | `{time}` | `Assistant.timePreamble`: "Now: Saturday 28 November 2026, 18:25" (the names from the locale, 0.5) | FunctionGemma v4 |
| `command.earlier`, `command.user`, `command.you`, `command.request` | `{text}` | `LlmPrompt.firstTurn`: "Earlier in this conversation:", "User: …", "You: …", "Request: …" | FunctionGemma v4 |
| `command.read_out_result`, `command.read_out_lookup` | `{tools}` | `Assistant.readOutNote`: "(I read out the result of get_news.)", "(I read out an answer looked up online.)", in the history in place of outside text | FunctionGemma |
| `chat.system` | | `CompactEngine.CHAT_PROMPT`, a `chat` hand-over to a chat model (llmeval's `--chat-model`) | a general model |
| `reply.system` | | `ModelReplyWriter.SYSTEM_PROMPT`: instructions and two examples | talker-v1 |
| `reply.plain` | `{request}`, `{report}` | `ModelReplyWriter.plain` (`--prompting plain`) | the talker, when measured that way |
| `lookup.system` | `{decline}` | `ModelLookupAnswerer.INSTRUCTIONS` | talker-v1 |

**What a new language translates:** everything in the file. Its FunctionGemma and talker are trained on its own pack's
texts (decision 10), and the generators render through the same code in the pack `--language` chooses. The decline has
one source: `lookup.system`'s `{decline}` is `replies.properties`' `lookup.decline`, which `LookupGuard.declines` also
compares with. `command.time_pattern` is the language's date order ("EEEE d 'de' MMMM 'de' yyyy" in Spanish, say).

**What stays fixed, in code, for every language**, because a model learned it as structure and the code writes it,
reads it back or both:

| Fixed | Where | Why |
|---|---|---|
| The short prompt's first line, "Home commands: answer with command lines (tool key=value), or none, ask(question) or chat." | `CompactFormat.SHORT_PROMPT_FIRST_LINE` | The plan's learned trigger: FunctionGemma 270M is fine-tuned on it, not instructed by it. It names the answer format, whose words (`none`, `ask(…)`, `chat`, the tools, their keys and enum values) are the same in every language. `CompactEngine.isCommandPrompt` reads it back. A new language's FunctionGemma can start from English's with the same frame |
| The name labels "Lights:", "Light groups:", "Rooms:", "Scenes:", "There is one TV.", "There is no TV.", "TV apps:", and the short prompt's "Routines:" | `CompactFormat.Labels`, `NAME_LINES` | Part of the same trigger. `Assistant.systemPrompt` writes them, and `shortPrompt` and `CompactEngine` take the lines back by them; `TrainingData.systemPrompt` inserts the apps line after "There is one TV.". The names after them are the household's, in its language |
| The talker's "Request:", "Results:", "done:", "failed:", "Reply:", "Example:" and "(Failed)" | `ModelReplyWriter.Labels` | talker-v1 learned them as structure; `ModelReplyWriter.clean` reads them back; `--reply-data` writes them into the training rows. A translated `reply.system` shows its examples with these labels (`PromptsGoldenTest.everyPacksReplyExamplesUseTheFixedLabels`) |
| The lookup's "Question:", "Text:" | `ModelLookupAnswerer.QUESTION`, `TEXT` | The same, and `LookupGuard.clean` reads them back; `finetune/talker_*.py` write them too. "Answer:", which `LookupGuard.clean` drops, is never given to the model |

Also unchanged, and outside the file: `CompactCalls.instructions` and its examples (the `--format compact` style for a
model not trained on the format, Gemma 4, which is dropped) and the tools' descriptions (`ToolSpec`), which only a
native or that style's model reads: they are the tool schema and move with the tools if a language needs them. llmeval's
prompt variants (`Variants`) are a past experiment's fixed texts.

**How training scripts get the prompts.** `llmeval --print-prompts DIR [--language en]` writes
`reply.system.txt`, `lookup.system.txt` and `chat.system.txt`, the exact text (UTF-8, no new line added), rendered by the
app's own code (`PromptFiles`; `PromptFilesTest` compares them with the golden copies). `finetune/README.md`, "The
prompts", has the two lines `talker_data.py` switches to after the talker round merges; it still reads the Kotlin
sources, and its lookup reader has been broken since 0.4. `talker_eval.py` and `llmeval/tools/lookup_top3.py` import
from it. FunctionGemma's data never read the sources: `TrainingData` and `ReplyData` call `Assistant.systemPrompt`,
`CompactFormat.shortPrompt`, `Assistant.timePreamble`, `LlmPrompt.firstTurn`, `ModelReplyWriter.render` and
`ModelLookupAnswerer.request`. `--language` also chooses the pack (`Languages.use`).

**Checks.**
- `PromptsGoldenTest` (assistant) renders 21 prompts for fixed inputs and compares them byte for byte with
  `assistant/src/test/resources/prompts/`, saved from the code before the move (commit e27c49b). They are: the
  instructions with and without a TV, and empty; the short prompt with routines, without a TV, and empty; the time line;
  the user turn with history, with the time only, and bare; the chat prompt; the reply prompt, a request, an
  acknowledgement and `plain`; what the writer sends in each of its three promptings; the lookup instructions, a
  shortened request, and what the answerer sends. The history notes are asserted exactly in `ContextTest` and
  `ModelOutcomeTest`.
- `PromptsTest` (core): English has exactly `Prompts.KEYS` with their placeholders, the time pattern formats in each
  pack's locale, and the lookup prompt quotes the catalogue's decline.
- `LanguagePackTest`'s 0.6b hook: every pack has English's prompt keys, none blank, each parsing with English's
  placeholders, all plain.

**Proof of no change.** The goldens pass unchanged after the move, and the `--print-prompts` files equal them (the reply
prompt is also byte for byte what `talker_data.py`'s `kotlin_reply_prompt` read). With seed 7, `--generate-training 1500
--format compact` is `eb2e50da…433b` before and after, as at 0.7; `--generate-dev 300` is unchanged
(`67ec38b1…4190`, `817a5875…ab3f`); `:assistant:eval -Pfailures` prints the same report apart from latency. All tests
pass, and no screenshot changed.

**The generator's clock (fixed with 0.6b).** The training-data sandbox read the wall clock: `TrainingData.Sandbox`'s
timers and agenda used `System.currentTimeMillis` and the Mac's time zone, and `TimerTool`'s "time left" read
`System.currentTimeMillis` whatever its `TimerManager`'s clock was (so `ReplyData`'s fixed clock gave "0 seconds left").
Now `TimerTool` asks its manager (`TimerManager.secondsLeft`, on the app's `AppClock` as before), and the sandbox runs on
its time tool's moment, 14 March 2026 18:25 UTC (`Sandbox.SANDBOX_NOW`). Two runs with the same seed are byte-identical,
also a minute apart. The native and reply data changed once, only in those values:
- `--generate-training 1500` (native), seed 7: `0f012287…cbad4` → `e093bec3…e007`; 14 of 1,500 rows ("29 minutes 59
  seconds left" → "30 minutes left"; "feed the cat at 13:51", the Mac's time, → "at 19:05"; "at 15:00" → "tomorrow at
  3:00", the tool's next 3 o'clock after 18:25);
- `--reply-data 1500`, seed 7: `fc50835a…aea30` → `0c50aea3…e6d5`; 4 of 1,500 cases ("0 seconds left" → "7 minutes
  left");
- also identical twice, a minute apart: native 5,000 and reply 3,000 rows on seed 3.

### 2.6 Models and downloads per language

- **`ModelCatalog`** gains a language on each spec, with packs listing their specs. Only the default language's
  speech models are bundled. Other languages' models are downloads, pinned by SHA-256 like today and hosted on GitHub
  or Hugging Face (`ModelCatalog.isDownloadHost`).
- **APK size.** Bundling a Spanish offline recogniser (about 107 MB) and voice (about 60 MB) as well would add about
  170 MB to every install.
- **`nlu`**. The model, vocabulary and intent table move under a pack folder (`nlu/assets/nlu/en/`). A bilingual model
  (§3.4) is one folder that both packs point to.
- **FunctionGemma**: one file. A bilingual fine-tune (§3.5) means nothing changes on the tablet.
- **The Settings → Downloads page** groups models by language.

**Done (phase 0.7, 28 November).** Models are keyed by language, the command model lives in a pack folder, and the
training-data generator takes a phrase set. English is still the only pack; nothing changed for it (below).

- **Model keys.** `ModelSpec.language` (app, `models/Models.kt`) is a pack's BCP 47 tag, or `ModelCatalog.ANY_LANGUAGE`
  (`"any"`) for a model every language uses: only voice detection (`vad`). It defaults to the default pack's tag, so
  the English specs did not change line by line (a pin change to `TALKER` or `COMMAND` still merges cleanly); a new
  language's specs set it. English's `pack.properties`:

  | Key | Ids |
  |---|---|
  | `models.wake` | `wake` |
  | `models.speech` | `stt`, `stt-better` (the bundled one, then the optional one, used once installed) |
  | `models.voice` | `tts-cori`, `tts-norman`, `tts-alba`, `tts-northern-male` (the bundled one first, the order Settings shows) |
  | `models.command` | `command` |
  | `models.talker` | `talker` |
  | `nlu` | `nlu/en` |

- **Chosen through the pack.** `LanguageModels.of(pack)` (app) resolves the ids in `ModelCatalog` and fails on one it
  does not have. `AppGraph.languageModels` is the household's, and everything that downloads, checks or loads a model
  goes through it:
  - `ModelManager`'s specs and the Downloads page and summary: `languageModels.all`, the pack's models and `vad` in
    the catalog's order;
  - setup, Health and the voice's readiness: `voiceModels`, the wake word, `vad` and the bundled recogniser;
  - `VoiceController` and `WakeTeacher`: `wake`, `vad` and `recogniser(isReady)`, the optional recogniser once it is
    installed;
  - the command tier and the talker: `command`, `talker`;
  - the voice list and `speechRoute`: `voices` and `defaultVoice`. A stored choice that is not one of the language's
    voices falls back to the language's bundled voice. `VoiceChoice.BUNDLED` stays Cori's id, the stored default.

  English's set is exactly the ten models the app chose before, in the same order (`ModelCatalogTest`).
- **Downloads page.** Not grouped by language: a tablet has one language's set (decision 10), so the page lists that
  set and there is nothing to group. Grouping is only worth doing if two languages' sets can ever be installed at once.
- **Tests.** `LanguagePackTest` (core) checks that every pack names every role and that its `nlu` folder has
  `model.bin`, `vocab.txt` and `intents.json`. `ModelCatalogTest.everyModelAPackNamesIsInTheCatalogInThePacksLanguage`
  (`:app`, where the catalog is) checks:
  - every id a pack names is in `ModelCatalog` with that pack's language;
  - every catalog model belongs to a pack or is `any`;
  - English's resolved set is the one above.
- **`nlu` folder.** `nlu/assets/nlu/{model.bin,vocab.txt,intents.json}` moved to `nlu/assets/nlu/en/`. Everything reads
  the folder from the pack:
  - the app's assets: `$nluAssets/<file>`;
  - the root `build.gradle.kts` reads `nlu=` from `lang/en/pack.properties` (`defaultNluModel`), which the `nlu`,
    `assistant` and `speechcheck` test and evaluation tasks pass as `nlu.model`;
  - `ModelUnderstanding.findModelDir` falls back to `nlu/assets/<nlu>`.

  `nlu/train.sh` writes `nlu/assets/nlu/en` by default (`NLU_ASSETS` for another folder), and `export.py`'s usage says
  so. The parity fixtures hold no paths. The tests that read `nlu/data` beside the model now go up three folders.
- **Training data.** `llmeval/.../TrainingData.kt` is the language-neutral generator: what each example asks for,
  its calls (or `none`, `ask(...)`, `chat`, `reply`), how often, and the homes. `Phrases.kt` is the contract,
  an abstract class with about 310 members (312 abstract members, counted in 0.8; first written here as about 230) in
  the generator's sections:
  - names: rooms, lights, groups, scenes, apps, cities, timer labels, routines;
  - numbers, and the spoken answers;
  - lights, TV, timers and information;
  - nothing to do and hard negatives;
  - alarms (clock times, days), reminders (times, durations, texts), lists (items);
  - routines, corrections, "the other lights" and "everything except";
  - the v5 kinds, kitchen, food safety, general questions and acknowledgements.

  `PhrasesEn.kt` holds the English words, moved verbatim. A phrase function takes the slots (and tool values such
  as `"on"`, which English says as they are) and returns the wordings; the generator picks. Phrase sets draw from the
  generator's own random source (`Draw`) in the order the old code did, so **the data is byte-identical for the same
  seed**. Proof, SHA-256 before and after:
  - `generate_data.sh 1500 <out> 7`: native and `--format compact`;
  - `--generate-dev 300` and `--reply-data 1500`;
  - round 5's 24,000 compact rows (seed 1, blind sets 1-3 and the TV-names set held out);
  - an 8,000-row native run, a 24,000-row compact run without held-out sets, a dev set and 5,000 talker rows, on
    other seeds.

  The native and talker data were compared with the timers' time left and the listed reminders' clock times masked:
  the generator's sandbox ran them on the wall clock, so even two runs of the old code differed there. Everything else
  was compared byte for byte. (Fixed with 0.6b: the sandbox has a fixed clock, and the same seed gives the same bytes;
  §2.5, "Done (phase 0.6b)".)
- **How a new language plugs in its phrases.**
  - FunctionGemma and talker data: write `PhrasesXx : Phrases` (the compiler lists every member it still needs), add
    `"xx" to ::PhrasesXx` to `TrainingData.PHRASES`, and run the generator with `--language xx` (or
    `TrainingData(random, ::PhrasesXx)`). The held-out patterns and `TrainingData.normalise` still keep only ASCII
    letters, so a language with accents should widen them first. `ReplyData`'s own request lists are not split yet.
  - Command model data (`nlu/train`): not changed. Its English data is already apart from the grammar and the
    sampling: the sentence templates in `templates.py`, the names in `names.py`. Some word lists are still in
    `generate.py`. The command model is trained per language (§3.4), so its split is best made against the first
    real second language's templates module rather than guessed now. Its generated data was checked unchanged
    (`NLU_SCALE=0.05` and 1: the same `train.jsonl` and `val.jsonl`).
  - Prompts: the generator renders them through the app's code in the chosen pack (0.6b, §2.5).

---

## 3. Models per stage for Spanish

Facts were checked on 27 November 2026 against the linked pages. "Unverified" marks what could not be confirmed.
The tablet is an MT8189: 2× Cortex-A78 and 6× A55, 7.4 GB RAM, with about 2–3 GB free at idle
([MODEL-PLAN.md](MODEL-PLAN.md)).

### 3.1 Wake word

| Option | Facts | Verdict |
|---|---|---|
| sherpa-onnx KWS in Spanish | The `kws-models` release has English (gigaspeech 3.3M), Chinese (wenetspeech 3.3M) and Chinese+English (`zh-en-3M-2025-12-20`) models, and **no Spanish or multilingual one** (https://github.com/k2-fsa/sherpa-onnx/releases/tag/kws-models, https://k2-fsa.github.io/sherpa/onnx/kws/pretrained_models/index.html) | Not available |
| **Spanish phrase on today's English model** | It is open-vocabulary over English BPE, so "oye ordenador" tokenises without complaint. The acoustic model only heard English, so recall with the standard spelling is expected to be poor. **However, "Teach it your voice" already learns spellings from the speaker's own takes** (WAKE-WORD.md), which is the same mechanism that rescues strong accents | **Try first**, on the Mac with `voice-lab/` and the Spanish Piper voices, then on the tablet |
| Keep "hey computer" for everyone | Works today; a Spanish speaker can say an English phrase; the owner's accent issue is what Teach addresses | The zero-cost default |
| openWakeWord | "Currently, openWakeWord only supports English"; code Apache-2.0, **pretrained models CC BY-NC-SA 4.0** (https://github.com/dscripka/openWakeWord). A custom phrase can be trained from Piper samples, but the sample generator's mixing model is English-only (https://github.com/rhasspy/piper-sample-generator) | Fixed phrase per training run; drops open vocabulary; not now |
| microWakeWord | Apache-2.0, trains on Piper samples, made for TFLite Micro, no Android runtime (https://github.com/kahrendt/microWakeWord) | No |
| Porcupine | Supports Spanish and custom phrases, but it is commercial and needs an AccessKey (https://picovoice.ai/docs/porcupine/) | Not for an open-source, offline-first app |
| Fine-tune the zipformer KWS on Spanish | icefall's KWS recipe with Common Voice es or MLS es; costed for accents in WAKE-WORD.md, "Is a real fine-tune worth it?" | Only if the experiment says the English model plus Teach misses more than about 2 in 10 |

**Plan:**

1. Generate Spanish wake takes on the Mac: `voice-lab/make_audio.py` with Piper `es_ES` davefx and sharvard (two
   speakers), and macOS's Spanish voices. Phrases: "oye ordenador", "hola casa", "oye casa", and "hey computer"
   spoken by Spanish voices.
2. Measure the standard spelling and the taught spellings, and count false wakes on Spanish talk and Spanish TV audio.
   This needs Spanish carrier sentences in `WakeCarriers` ("el {w}", "mi {w} nuevo") and a Spanish teach-flow
   sentence.
3. `WakePhraseTokenizer` must fold accents (so "señor" is typed as "senor") instead of refusing the phrase.

### 3.2 Voice detection

Silero VAD is language-independent: "trained on huge corpora that include over 6000 languages"
(https://github.com/snakers4/silero-vad). **No change.**

### 3.3 Speech recognition

| Option | Size | Licence | Spanish quality | Verdict |
|---|---|---|---|---|
| **Android on-device recogniser** (Android System Intelligence on this tablet, SPEECH.md) | the system's language pack | Google's, on the tablet | best tested for English here | **First choice.** `checkRecognitionSupport` and `triggerModelDownload` are API 33 (https://developer.android.com/reference/android/speech/SpeechRecognizer). **Seen on 28 November:** the tablet's on-device recogniser lists es-ES and es-US among its downloadable language packs. Its own log line, `LanguagePackConfigImpl: Loaded languagepack (LP) flag value … es-ES3000, … es-ES3054, es-US3054, … es-ES3056, es-US3056`, was printed when the app started. Not yet installed or tried: `checkRecognitionSupport` / `triggerModelDownload` for `es-ES` is still the test to run when Spanish starts |
| **NVIDIA FastConformer es** (`sherpa-onnx-nemo-fast-conformer-transducer-es-1424-int8`) | 107 MB int8 | CC-BY-4.0 | WER 4.99 (Common Voice 12), 3.76 (MLS), for what appears to be `nvidia/stt_es_fastconformer_hybrid_large_pc` (mapping unverified) | **Offline fallback for Spanish**, a download (https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models, https://huggingface.co/nvidia/stt_es_fastconformer_hybrid_large_pc). Speed on the MT8189 to be measured |
| NVIDIA Canary-180M-flash (en, es, de, fr) | 154 MB int8 | CC-BY-4.0 | MLS 3.17, CV16 4.90 | Interesting for **bilingual** households: one model for both languages (https://huggingface.co/nvidia/canary-180m-flash). Whether sherpa-onnx's Canary needs the source language up front is to check |
| Moonshine streaming tiny-es / small-es | 27M / 113M parameters | MIT | macro WER 6.1 / about 4.7 | Ideal size, but released for Moonshine's own runtime (`.ort`), **not converted for sherpa-onnx** (https://huggingface.co/moonshine-ai/moonshine-streaming-tiny-es). Watch for a conversion |
| Moonshine base-es (sherpa-onnx, 50.8 MB) | 50.8 MB | Moonshine Community License: free under US$1M yearly revenue, registration for commercial use (https://raw.githubusercontent.com/usefulsensors/moonshine/main/LICENSE) | — | Avoid as an open-source default |
| Whisper tiny / base / small (multilingual) | 116 / 208 / 639 MB (fp32 + int8 downloads) | MIT | Spanish WER: FLEURS 15.9 / 9.9 / 5.6 (https://ar5iv.labs.arxiv.org/html/2212.04356) | Base as a second fallback; small too slow |
| Parakeet TDT 0.6B v3 (25 languages) | 487 MB int8; "≥2 GB RAM" | CC-BY-4.0 | FLEURS 3.45 | Too heavy beside FunctionGemma and the talker |
| Vosk small-es 0.42 | 39 MB | Apache-2.0 | WER 16 (Common Voice) | Last resort |
| SenseVoice, Dolphin | — | — | no Spanish | No |

**Plan:**

- `SpeechEngine.language()` returns the pack's tag (`es-ES`, falling back to `es-US`) instead of forcing English.
- The Settings Download button already exists for missing packs.
- The Moonshine fallback becomes "the pack's offline recogniser": FastConformer for Spanish, after it is measured for
  speed and accuracy on the tablet.
- `SpeechBenchmark` gets a Spanish command list (the same 42 requests, written in Spanish by a native speaker) and the
  owner's own recordings.

### 3.4 Command model (BERT)

There is **no small multilingual BERT**: Google's 24 small BERTs are English-only (https://github.com/google-research/bert).
The runtime (`nlu/`) is plain Kotlin for BERT with WordPiece.

| Option | Params / size (int8) | Tokenizer | Licence | Notes |
|---|---|---|---|---|
| **A. Today's L4-H256, bilingual templates** | 11M / 11 MB | the same English WordPiece (Spanish accent-stripped, split into more pieces) | Apache-2.0 | No pre-trained Spanish. The task is narrow and the data is generated, so it may be enough. **5-minute training run: the cheapest experiment** |
| **B. Multilingual-MiniLM-L12-H384, vocabulary trimmed to English + Spanish** | 21M transformer + about 12–15M embeddings (30–40k tokens) ≈ 35M / 35 MB; about 6× the compute of L4-H256 | XLM-R SentencePiece (needs a unigram tokenizer in Kotlin; `core/.../WakePhraseTokenizer.kt` already has a minimal SentencePiece unigram reader and Viterbi) | MIT (https://huggingface.co/microsoft/Multilingual-MiniLM-L12-H384) | Real Spanish and English pre-training. Trimming keeps quality: Ushio et al. 2023 (https://aclanthology.org/2023.findings-emnlp.981, `vocabtrimmer`). Its top 6 layers can be dropped to halve the compute |
| C. `Geotrend/distilbert-base-en-es-cased` | 6×768, 35k vocab, about 70M / 70 MB | WordPiece (the runtime as is) | Apache-2.0 (https://huggingface.co/Geotrend/distilbert-base-en-es-cased) | Fits the runtime unchanged, but is 6× larger and slower |
| D. Spanish-only small models | ALBETO tiny 5M (licence not stated, ALBERT architecture); BETO 110M (CC BY 4.0, with a caveat about its data) | — | — | No: a licence gap or too big, and Spanish-only |

**Recommendation:**

- Run **A first**, on a Spanish dev set, and move to **B** only if A misses the bar on unseen phrasings. Either way,
  train **one bilingual model**: both languages' templates in one run. That keeps the per-utterance language switch in
  §4 free, and it handles mixed sentences ("pon Netflix", "apaga the kitchen").
- **Gate:** the English scores in [NLU.md](NLU.md) must not drop (no new wrong actions on `templates.json`, the
  hand-written set or ask-and-nothing). Spanish reaches comparable numbers on its own sets.

**What changes in training:**

- `nlu/train/templates.py` becomes `templates_en.py` plus `templates_es.py`, with the same intents and slot labels.
- **The Spanish templates are authored, not translated.** Spanish says things differently ("pon la luz del salón al
  50", "baja un poco la cocina", "apágalo", where the pronoun is attached to the verb, "que no se encienda…"). An agent
  drafts them from the intent list, and the owner reviews a sample.
- `names.py` gets Spanish pools: rooms ("salón", "cocina", "dormitorio", "habitación de los niños"), fixtures
  ("lámpara de pie", "plafón", "focos"), scenes, cities, people and number words.
- `generate.py` gets Spanish noise: recogniser mistakes from the Spanish recogniser (collected in phase 2), dropped
  accents, and the fillers "eh" and "este".
- **Out-of-domain data:** add **MASSIVE es-ES** (11,514 train sentences, CC BY 4.0, cite SLURP,
  https://huggingface.co/datasets/AmazonScience/massive). Exclude its in-domain intents, as `CLINC_EXCLUDE_IDS` does
  for CLINC150:
  - `iot_hue_*`, `iot_wemo_*`;
  - `alarm_*`, `lists_*`, `weather_query`, `datetime_query`;
  - `audio_volume_*`, `play_*` where it means the TV;
  - `calendar_set` where it means a reminder.
- **Avoid mTOP:** it is CC BY-SA 4.0 (checked in the `LICENSE.txt` in `mtop.zip`), and ShareAlike may reach derived
  data.
- `train.sh` takes `NLU_LANGS=en,es` and `NLU_BASE`. The parity fixtures and `export.py` gain Spanish sentences. If B
  is chosen, `export.py` writes a SentencePiece model and the Kotlin tokenizer reads it.
- **Evaluation** (`:assistant:eval`) takes `-Plang=es`:
  - a Spanish `templates.json` translated from the built-in templates, with the *requests* in Spanish and the expected
    tool effects unchanged;
  - a Spanish hand-written set and a Spanish ask-and-nothing set;
  - a **new Spanish blind set** (§5).

### 3.5 FunctionGemma 270M

**Facts.**

- The model card says it "is intended to be fine-tuned for your specific function-calling task", and that Google's
  "evaluations… included only English language prompts" (https://huggingface.co/google/functiongemma-270m-it).
- Gemma 3 claims "multilingual support in over 140 languages" for the family, not specifically for the 270M
  (https://huggingface.co/google/gemma-3-270m).
- The 262,144-token vocabulary covers Spanish well, and 170M of the 270M parameters are embeddings
  (https://developers.googleblog.com/en/introducing-gemma-3-270m/).
- So Spanish needs Spanish training data. Nothing says it works without it.

**One bilingual model, not one per language.**

- *Memory and loading:* a second 301 MB file would need swapping, and a load is allowed 150 s (`AppGraph`), so
  switching per request is impractical.
- *The output is already language-neutral:* tool names, enum keys, and (with §2.5) normalised values. Only the
  household's names, `ask(…)` questions, list items and labels are in the user's language.
- *Size:* it is the same 301 MB file, so the tablet sees no difference.

**Data.** `TrainingData.kt` is split into:

- a language-independent generator: homes, kinds, mixes, held-out matching;
- a phrase bank per language: `PhrasesEn` holds today's 2,400 strings, and a new `PhrasesEs` holds Spanish phrasings,
  names, times, items, kitchen phrasing, do-nothing and general questions;
- a Spanish reply catalogue, so that `spoken()` yields Spanish tool sentences.

`--lang en,es` with a mix ratio (start 50/50, 24k + 24k). The held-out matcher (`normalise`, `TrainingData.kt:1791`)
must fold accents rather than drop them. The training command is the same; 48k requests is about 4 h on the M2 at
round 3's 9.7 s a step.

**Coordinate with data v4.** It is in progress and already needs a new English blind set. The bilingual round should
be **v5**, built on v4's English data, judged by:

- the new English blind set 4 (not used for v4 if v5 follows soon; otherwise blind set 5);
- a new Spanish blind set.

**Gates:**

- English: no more wrong actions than v4 on the built-in 552 and on the new English blind set.
- Spanish: the dev split shows at least 95% "same outcome" before conversion. On the Spanish blind set, the whole
  stack's wrong actions are no more than English's rate.

### 3.6 The talker (Qwen3-0.6B) and lookups

**Facts.**

- Qwen3 lists Spanish among "119 languages and dialects" (https://qwenlm.github.io/blog/qwen3/), under Apache-2.0.
- In the Qwen3 technical report (non-thinking mode), Qwen3-0.6B scores 37.1 on MMMLU (14 languages) and 39.5 on
  Spanish MMMLU, against Gemma-3-1B-IT's 32.5 overall (https://arxiv.org/html/2505.09388v1, Tables 20 and 24).
- Those are knowledge scores. The talker only *rewords given text*, so they say little. **It has to be measured** on
  Spanish reply cases and Spanish lookups.
- If Spanish wording is weak, the documented fallback is LFM2.5-1.2B. Its family lists Spanish, but its licence
  restricts commercial use above US$10M revenue (https://www.liquid.ai/lfm-license), which matters only if someone
  distributes it.

**What changes:**

- **Prompts per pack.** `ModelReplyWriter.SYSTEM_PROMPT` and `ModelLookupAnswerer.INSTRUCTIONS` move to
  `lang/<tag>/prompts.properties`. Two variants get measured: Spanish instructions, and English instructions with
  "Answer in Spanish". The decline sentence ("El artículo no lo dice.") and the source prefix ("Según Wikipedia:") come
  from the pack. `LookupGuard.declines` compares against the pack's decline sentence.
- **`LookupGuard` becomes language-aware.** The five-letter prefix in `same()` is an English stand-in for stemming.
  Spanish inflects more: "cocinar", "cocinado", "cocinamos", "cociné". Use a real stemmer per pack:
  - the Snowball Spanish stemmer (BSD-3, https://snowballstem.org/algorithms/spanish/stemmer.html);
  - or Lucene's `SpanishLightStemmer` (Apache-2.0).

  The English pack keeps the prefix rule until it is measured against Snowball English, so behaviour does not change.
  The `w == "I"` exception and the four-letter content threshold move into the guard words. Spanish capitalises less
  (days and months are lower-case), which only makes the name check stricter.
- **`ReplyGuard`'s word lists** become the pack's guard words:
  - negations: "no", "nunca", "ningún", "no pude", "lo siento";
  - number words: "uno"…"cien", "veintiuno";
  - kind words, `COMMON`, `STOP`, `ON_FOLLOWERS`.

  This is validation, as the rule allows. The English lists move first, with no change.
- **`SpokenSummary`:** the abbreviations become per pack ("Sr.", "Sra.", "Dr.", "Dra.", "etc.", "aprox.", "p. ej.",
  "a. C.", "d. C."), and so does the list-of-meanings pattern ("puede referirse a"). The `type == "disambiguation"`
  check already catches most of these.
- **Wikipedia.** `es.wikipedia.org` serves the same endpoints: `/w/api.php?action=query&list=search` and
  `/api/rest_v1/page/summary/{title}` (checked: https://es.wikipedia.org/api/rest_v1/page/summary/Madrid).
  `WikipediaSearch.HOST` comes from the pack, and the allowlist and privacy page show it.
  - RESTBase, which serves `rest_v1`, is being deprecated, with no date for `page/summary`
    (https://www.mediawiki.org/wiki/RESTBase/deprecation). That applies to English too.
  - Text is CC BY-SA 4.0. The spoken "Según Wikipedia:" plus a link and licence on screen is the safe pattern
    (https://es.wikipedia.org/wiki/Wikipedia:Derechos_de_autor). How to attribute a *spoken* extract is not covered by
    either reuse page; treat it like English.
- **Fixtures:** `llmeval/tools/general-questions-es.json` (40 questions, written in Spanish, including unanswerable and
  unrelated-top-hit cases) and a Spanish `ReplyCases` (125). The bars are the same as TALKER.md's.
- **The talker fine-tune** (TALKER.md's plan) should include Spanish data from the start if Spanish is coming. It is
  the same LoRA run with both languages' prompts.

### 3.7 Spoken voice (TTS)

Piper Spanish voices, from each voice's `MODEL_CARD` (https://huggingface.co/rhasspy/piper-voices, under
`es/<locale>/<voice>/<quality>/`), and the sherpa-onnx conversions (`tts-models`, all dated 2025-12-05,
https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models):

| Voice | Quality | Recordings' licence | sherpa-onnx conversion | Use |
|---|---|---|---|---|
| **es_ES davefx** | medium | **CC0** | yes | **Default Spanish voice** (male, Spain) |
| es_ES sharvard (2 speakers) | medium | CC BY 3.0 | yes | Optional; attribution in the voice list |
| es_ES carlfm | x_low | Public domain | yes | Low quality; no |
| es_MX ald | medium | Unlicense | yes | Optional (Mexico) |
| es_MX claude | high | Apache-2.0 | yes | Optional (Mexico, high) |
| es_ES mls_9972, mls_10246 | low | CC BY 4.0, but fine-tuned from "ryan" (CC BY-NC-SA 4.0) | no | No |
| es_AR daniela | high | CC BY-SA 4.0, fine-tuned from Lessac (research licence) | yes | No |
| es_ES miro, glados | — | not in rhasspy's index: unverified | yes | No |

- davefx, sharvard and ald's cards say "Requires Piper 1.5 or higher". `speechcheck` must confirm that the
  conversions run on sherpa-onnx 1.13.8.
- There is no female es_ES voice with a clean licence. The female options are es_MX (ald is male; claude's sex is
  unverified) or Android's own Spanish voice.
- Piper in sherpa-onnx phonemises through eSpeak NG (GPL-3.0), as for English; the licence note in README applies
  unchanged.
- **Android fallback:** `Speaker` sets the pack's locale instead of `Locale.US`. `TabletVoices.of` filters by the
  pack's language. `englishAccent` becomes a per-language name ("Español (España)") using
  `Locale.getDisplayName(packLocale)`. Whether Fire OS has an offline Spanish voice is unverified; Settings already
  says when no offline voice exists.

### 3.8 Everything else in a Spanish pack

| Item | Spanish |
|---|---|
| Weather words | translated WMO descriptions; geocoding `language=es` |
| News | a Spanish default feed; the owner chooses (an open question) |
| Built-in routines | "Buenas noches", "Buenos días", "Luces al atardecer", "Luz para despertar", with their phrases |
| Recogniser hints | Spanish command words ("enciende", "apaga", "sube", "baja", "temporizador", "alarma") |
| TV apps | already include Movistar Plus+, RTVE Play, ATRESplayer and Mitele (`TvApps.kt:74-77`); spoken names stay |
| Icons | Spanish room words for `Icons.kt`'s guesses |

---

## 4. Mixed-language households

The owner is a Spanish speaker using the assistant in English today, and the English recogniser cut words for them.
Three designs:

| Design | How | Cost | Risk |
|---|---|---|---|
| **1. One language per tablet** | The household setting picks one pack for screens and voice | lowest; everything in §2 | A bilingual household must pick one |
| **2. The wake phrase picks the language** | Two keyword lines in `files/keywords.txt`: sherpa-onnx's format already takes a tag per keyword (the app writes `@wake`), so `▁HE Y ▁COMP U TER … @en` and `▁O Y E … @es`. The hit's tag sets the recogniser language, the reply catalogue, the voice and the talker prompt for that conversation, including follow-ups | small, once a bilingual command model and FunctionGemma exist (§3.4, §3.5): no model switching, the same memory. Two Piper voices: the second is loaded on first use (about 65 MB) | The Spanish phrase on the English KWS (§3.1); false wakes from two phrases |
| 3. Detect the language from the audio | The Android extras `EXTRA_ENABLE_LANGUAGE_DETECTION` and `EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES` are API 34, but "depending on the recognizer implementation, this flag may have no effect" (https://developer.android.com/reference/android/speech/RecognizerIntent). Or a language-ID model | untested on ASI; an extra model and latency offline | Short commands ("luces", "Netflix") are hard to identify; a wrong guess sends the request to the wrong recogniser |

**Recommendation:**

- Build **1** first, keeping the assistant's language separate from the screens' internally (§2.2).
- Plan **2** as the bilingual mode, because it uses a choice the speaker already makes (which phrase they say),
  without a word list or a guess.
- Try 3 only as an experiment on the tablet. A word-list language detector is ruled out by the project rule.

**Accents** cut both ways:

- the owner in English: Teach for the wake word (WAKE-WORD.md); the Android recogniser's en-GB pack, which was better
  than Moonshine;
- an English-speaking guest in Spanish: the same.

The bilingual mode lets each person use the language they speak best. Teach stores a profile per phrase, so each
phrase gets its own (`no_backup/wake/personal.json` would become keyed by phrase).

---

## 5. Phases, effort and who does what

The estimates are agent working days, each including review and tests. "Owner" means the owner's own time: their
voice, their tablet, their Spanish.

### Phase 0: plumbing, no change in behaviour

**Phase 0 is complete (28 November 2026).** Every step below is done (0.1 as noted); what a contributor needs is in
[ADDING-A-LANGUAGE.md](ADDING-A-LANGUAGE.md), with the gaps phase 0 left in its §5.

Every English test and screenshot stays the same, apart from 0.1 and 0.5, which are deliberate fixes.

| # | Work | Effort | Who |
|---|---|---|---|
| 0.1 | **Done** (§1.3), except `WakePhraseTokenizer`. Unicode-aware text cleaning: fold accents the way the tokenizer does, keep `\p{L}`, in the fourteen places in §1.3, plus `WakePhraseTokenizer` and `Listening.strip`. Tests with "Salón", "Baño", "Habitación de Lucía" | 1–1.5 d | agent |
| 0.2 | **Done** (§2.1, "Done"). `LanguagePack` and `Languages` registry (English only), `HomeConfig.language` (`"en"`; old settings load), `LanguagePackTest`; `lang/en/pack.properties`; the recogniser's tag from the pack. Interfaces for later steps: `PackFile` and `pack.properties`/`pack.text` (0.4, 0.6), `pack.locale` (0.5), `pack.models`/`nluAssets`/`recognizerTag` (0.7) | 1–2 d | agent |
| 0.3 | **Done** (§2.3, "Done"): 1,138 strings and 31 plurals in `strings_a.xml` (489 and 13), `strings_b.xml` (400 and 16), `strings_c.xml` (247 and 2) and `strings.xml` (2); `HardcodedTextTest` with no file exempt; `AppClock` for every time shown or scheduled, fixed in the tests, so the screenshots repeat. Literal on purpose: brand, voice and licence names, symbols, spoken sentences (0.4), dates and numbers (0.5), and the text plain JVM code makes, each marked `i18n 0.3: left literal`. Missed, and moved after 0.8: `RoutineText`'s Routines-screen words, as 30 `routine_screen.*` replies (`Say.RoutineScreen`, like `Say.Teach`), its day names from `ClockFormat`. Move UI strings to `strings.xml`, about 1,100 literals in about 45 files, with plurals; the hard-coded-text test. Split by file, so agents can work in parallel. Screenshots must not change | 4–6 d | agents (parallel) |
| 0.4 | **Done** (§2.4, "Done"). The replies catalogue: `ReplyFormat` (`{name}`, plural with CLDR categories, select), typed keys in `Say`, 495 English replies in `lang/en/replies.properties` (444 from `core`, kitchen tables and weather words included; 29 from `assistant`; 22 from `app`: voice notices and driver errors); `intents.json` replies by key; `LanguagePackTest`'s keys and placeholders checked with the formatter. Training data and eval byte-identical | 3–5 d | agent |
| 0.5 | **Done** (§2.5, "Done (phase 0.5)"). Locale-aware dates and numbers: `ClockFormat` writes dates (patterns from `values.json` `dates`), weekday and month names and decimals in the pack's locale, on screen and spoken; English byte-identical, no screenshot changed. `Info.kt`'s 12-hour time had already gone with the clock setting (decision 8) | 1 d | agent |
| 0.6a | **Done** (§2.5, "Done (phase 0.6a)"). English value words, guard words, lookup and speech words into `lang/en/values.json`, `guards.json`, `lookup.json`, `speech.json`, read through `Words` (`ClockWords`, `Numbers`, `SlotValues`, `Kitchen` and `food_safety` aliases, `EntityResolver`, `ActionVeto`, `ReplyGuard`, `LookupGuard`, `SpokenSummary`, `LookupLanguage`, `WakeCarriers`, `SpeechHints`, the reminders' "my" → "your"); `EntityResolver`'s labels and `TeachFlow`'s texts into `replies.properties`; `LanguagePackTest` loads each pack through its readers. Training data and eval byte-identical | 3–4 d | agent |
| 0.6b | **Done** (§2.5, "Done (phase 0.6b)"). The prompts into `lang/en/prompts.properties` (13 keys, read through `Prompts`): `Assistant.systemPrompt`'s instructions, the time line and its pattern, `LlmPrompt.firstTurn`'s labels, the history notes, the chat prompt, `ModelReplyWriter.SYSTEM_PROMPT` and `plain()`, `ModelLookupAnswerer.INSTRUCTIONS` (the decline from `lookup.decline`). Fixed in code for every language: the short prompt's first line and name labels, the talker's request labels. `llmeval --print-prompts` for the training scripts (`talker_data.py` switches after the talker round: `finetune/README.md`). Rendered prompts byte-identical (`PromptsGoldenTest`). With it, the generator's sandbox got a fixed clock | 0.5 d | agent |
| 0.7 | **Done** (§2.6, "Done (phase 0.7)"). `ModelSpec.language` (`any` for voice detection), English's models per role in `pack.properties`, chosen through `LanguageModels` (Downloads page, voices, wake word, recogniser, command tier, talker); `nlu/assets/nlu/en/`, read from the pack's `nlu`; `TrainingData.kt` split into the generator, `Phrases` and `PhrasesEn`, the data byte-identical for the same seed. `SpeechEngine.language()` from the pack was already 0.2's | 2–3 d | agent |
| 0.8 | **Done** (§6, "Done (phase 0.8)"). [ADDING-A-LANGUAGE.md](ADDING-A-LANGUAGE.md), written against the code: what a language is, every file of a pack and its keys, `Languages`, the string resources, `ModelCatalog`, the `nlu` folder, `Phrases` and `--language`; the models per stage with commands, bars and docs; blind sets and the tests; the known gaps with their files; licences; the first PR. Linked from README | 1 d | agent |
| | **Total** | **16–23 agent-days** (about 2–3 weeks with parallel agents) | owner: 1 h (design and the 0.5 change) |

### Phase 1: Spanish screens and voice

| # | Work | Effort | Who |
|---|---|---|---|
| 1.1 | `values-es/strings.xml` and `lang/es/replies.properties`, drafted by an agent, following a short glossary (luz, lámpara, escena, rutina, temporizador, alarma, recordatorio, lista de la compra) and the verb-first style (§2.4) | 2–3 d | agent drafts; **native speaker reviews** |
| 1.2 | The language setting and wizard step; `generateLocaleConfig` | 1 d | agent |
| 1.3 | Piper es_ES davefx (and optionally sharvard, es_MX claude) in `ModelCatalog`, pinned; the Android voice filter by language | 1–2 d | agent |
| 1.4 | Spanish screenshots (`docs/ux/es/`), and fixes for text that runs too long | 1 d | agent; owner looks |
| | **Total** | **5–7 agent-days** | owner: 3–4 h reviewing about 1,100 UI strings and 300 replies (or a native reviewer) |

This is a milestone, not a release: screens and replies in Spanish while the assistant still only understands
English would confuse. It stays behind a developer switch until phase 3.

### Phase 2: the Spanish voice pipeline

| # | Work | Effort | Who |
|---|---|---|---|
| 2.1 | **Tablet check**: does ASI offer es-ES or es-US, does `triggerModelDownload` fetch it, is there an offline Spanish Android voice. A small diagnostic in Settings → Voice → Speech | 0.5 d + 15 min | agent; **owner on the tablet** |
| 2.2 | Wake-word experiment on the Mac with Spanish voices (§3.1), Spanish carriers and teach prompts; then Teach on the tablet with the owner saying the chosen phrase | 2–3 d | agent; owner 30 min |
| 2.3 | The Spanish offline recogniser (FastConformer es int8) as a download, measured for accuracy and speed with `SpeechBenchmark` in Spanish | 2–3 d | agent; tablet run by the owner |
| 2.4 | `speechcheck` in Spanish: davefx speaks, then wake, VAD and recogniser must understand | 1–2 d | agent |
| 2.5 | Real voice: the owner records the 42 Spanish commands and 10 wake takes across the kitchen | — | **owner 45 min** |
| | **Total** | **6–9 agent-days** | owner: 2 h |

### Phase 3: Spanish understanding

| # | Work | Effort | Who |
|---|---|---|---|
| 3.1 | Spanish value words (`lang/es/values.json`), with tests: "las cinco y media de la tarde", "en veinte minutos", "entre semana", "una taza y media", "1,5" | 2–3 d | agent; native review of the test list |
| 3.2 | BERT: `templates_es.py` (authored, about 400 templates), Spanish name pools and noise, MASSIVE es-ES as out-of-domain, `train.sh` bilingual; experiment A against B (§3.4) | 6–9 d (each training run takes minutes) | agent; **native review of a template sample** (1 h) |
| 3.3 | Spanish eval sets: `templates.json` in Spanish (435 templates), a hand-written set (about 140), ask-and-nothing (about 55) | 2–3 d | agent drafts; native review |
| 3.4 | FunctionGemma v5 bilingual: `PhrasesEs`, normalised values (§2.5), Spanish dev split, training (about 4 h on the M2), conversion, llmeval in both languages | 6–9 d + Mac time | agent; owner's Mac |
| 3.5 | Talker: Spanish prompts, guard words, Snowball stemmer in `LookupGuard`, `SpokenSummary` data, `es.wikipedia.org`, Spanish fixtures (40 lookups, 125 replies), measured on the tablet | 3–5 d | agent |
| 3.6 | **Spanish blind set** (about 200 cases on a home no model saw), written by a native speaker who has not read the prompts, the training code or the other sets, as `eval-blind*/README.md` requires | — | **a second native speaker**, 3–4 h; not the owner if the owner reviewed the templates, and not an agent that has read the repo |
| | **Total** | **19–29 agent-days** | owner: 2–3 h; second speaker: 3–4 h |

### Phase 4: evaluation and release

| # | Work | Effort | Who |
|---|---|---|---|
| 4.1 | Blind sets scored once (Spanish, and English for the bilingual model's regression), recorded in each README | 0.5 d | agent |
| 4.2 | On-tablet walk-through in Spanish, from TESTING.md's walk-through translated: lights, TV, timers, alarms, lists, kitchen, a lookup, follow-ups, "Check the assistant" with Spanish requests | 1 d | **owner 1–2 h** |
| 4.3 | README languages section, MODEL-PLAN/NLU/TALKER/SPEECH/WAKE-WORD results, the model table and SHA-256s, the privacy table (`es.wikipedia.org`) | 1–2 d | agent |
| 4.4 | Bilingual mode (§4, design 2), if the owner wants it | 3–5 d | agent; owner 30 min |
| | **Total** | **3–5 agent-days**, plus 3–5 for bilingual mode | owner: 2 h |

### Altogether

| | Agent-days | Owner | Others |
|---|---|---|---|
| Phase 0 | 16–23 | 1 h | — |
| Phase 1 | 5–7 | 3–4 h | (native reviewer instead of the owner, optional) |
| Phase 2 | 6–9 | 2 h | — |
| Phase 3 | 19–29 | 2–3 h | second native speaker 3–4 h |
| Phase 4 | 3–5 (+3–5 bilingual) | 2 h | — |
| **Total** | **about 50–75** (6–10 calendar weeks with agents in parallel) | **about 10–12 h** | about 4 h |

A third language after this costs mostly phases 1–3's data work, about 25–35 agent-days plus native review, because
phase 0 is done once.

**What agents can do alone:** all of phase 0; first drafts of every translation; the training and evaluation runs;
the Mac voice experiments; docs.

**What needs a native speaker:**

- the review of UI strings, replies and templates (does it sound like a person in a kitchen in Spain?);
- the hand-written and blind sets;
- the regional choice (Spain or Latin America words: "ordenador" or "computadora", "encender" or "prender", "salón"
  or "sala").

**What needs the owner's tablet or voice:** 2.1, 2.2, 2.3, 2.5, 3.5's speed check, 4.2.

---

## 6. Open-source documentation

A contributor adding Portuguese, say, should need nothing but the docs. What to write:

**`docs/ADDING-A-LANGUAGE.md`**, in the style of README's "Adding a new lights provider" (how it fits in, a minimal
pack, step by step, a checklist):

1. *How a language fits in.* The pack diagram (§2.1), what is data and what is a model, and the rule (no intent word
   lists).
2. *Step by step.*
   - Register the pack.
   - Copy `lang/en/` to `lang/<tag>/` and translate it, using the glossary and the style notes.
   - Write `values-<tag>/strings.xml`.
   - Write the value words, with their tests.
   - Choose and pin the speech models: wake, recogniser tag, offline recogniser, voice. Each needs a licence check
     against its model card.
   - Write the command-model templates and name pools.
   - Write the FunctionGemma phrase bank.
   - Write the talker prompts and guard words, and choose a stemmer.
   - Write the lookup data.
   - Run the screenshot tests with the locale.
3. *Training per language.* The exact `nlu/train.sh` and `finetune/` commands with `--lang`, the expected times, and
   the gates that must hold for every existing language.
4. *Evaluation expectations.* Which sets a language needs before release:
   - built-in templates in the language;
   - a hand-written set;
   - ask-and-nothing;
   - 125 reply cases;
   - 40 lookup questions;
   - 42 speech commands;
   - a blind set written by someone who has not read the code.

   And the bars, which are the same as English's. The rules for blind sets are restated, because they are the easiest
   to break.
5. *Checklist*, like the lights-provider checklist: pack registered; `LanguagePackTest` passes; strings complete
   (lint `MissingTranslation`); screenshots in `docs/ux/<tag>/`; models pinned and licences noted; models retrained;
   no English gate regressed; blind set used once and recorded; README languages table updated.

**`docs/TRANSLATING.md`** (or a section of the above) covers the translation workflow:

- the files (`strings.xml`, `replies.properties`, `prompts.properties`);
- placeholders and plural syntax;
- the glossary and style rules (verb-first without gender agreement; short, spoken sentences; the clock and units
  conventions);
- how to check text in screenshots;
- a Weblate or Crowdin project if the project wants one. Both read Android XML and Java properties.

**Licences**, written down per language in `docs/LANGUAGES.md` (or in the pack's README):

- the repository needs a `LICENSE` first, and a statement that translations and templates contributed are under it;
- datasets used: CLINC150 CC BY 3.0, MASSIVE CC BY 4.0 (cite SLURP), never CC BY-SA or NC sets;
- every voice's recording licence, which the voice list already shows;
- the speech models' licences (CC-BY-4.0 for NVIDIA's, needing attribution in the app's About page);
- Wikipedia's CC BY-SA attribution for lookups;
- that FunctionGemma fine-tunes fall under the Gemma Terms of Use whatever the language.

**README:**

- a short "Languages" section after "What it does": a table of languages with their status (screens, voice,
  understanding, lookups), the models per language, and a link to ADDING-A-LANGUAGE.md;
- the models table gets a "Language" column;
- the privacy table names the Wikipedia edition per language.

Docs stay in English. A translated README is not worth its upkeep.

**Done (phase 0.8, 28 November).** [ADDING-A-LANGUAGE.md](ADDING-A-LANGUAGE.md) is written against the code, with
es-ES as the running example, and linked from README's "Where to read more". Where each item above went:

| §6 item | Where |
|---|---|
| How a language fits in (diagram, data against models, the rule) | Guide §1 |
| Step by step: register, copy `lang/en/`, string resources, value words, speech models, templates, phrase bank, prompts and guard words, lookup data, screenshots | Guide §2 (every file and key), §3 (each model) |
| Training per language: commands, times, gates | Guide §3, per stage, pointing to NLU.md, finetune/README.md, TALKER.md, WAKE-WORD.md, SPEECH.md |
| Evaluation expectations and the blind-set rules | Guide §4, with decision 6 (a translated set frozen first, plus about 30 native sentences) |
| Checklist | Guide §8 |
| `TRANSLATING.md` | Not a separate page: the files, placeholders, plurals, style rules and glossary are in guide §2.1 and §2.3. Weblate or Crowdin: not set up |
| Licences per language | Guide §6. Per-language records go in README's model table and SPEECH.md's "Voice licences": a pack's folder cannot hold a README (below). `LICENSE` exists (Apache-2.0) |
| README "Languages" section, the model table's language column, the Wikipedia edition per language | Not yet: they come with the second language (phase 4.3), and the guide's checklist lists them |

**Where this plan and the code disagree** (the guide follows the code):

- §2.1's diagram and pack table: the tag is `es-ES`, so the folders are `lang/es-ES/`, `nlu/assets/nlu/es-ES/` and,
  for the screens, `values-es` (Android's qualifier for es-ES itself is `values-es-rES`); there is no bilingual `nlu`
  folder (decision 10). `lookup.json` holds the ranking and summary words only: the Wikipedia host is still
  `WikipediaSearch.HOST` and geocoding's `language=en` is in `Info.kt`. The default wake phrase is
  `AppSettings.wakePhrase`, not pack data; the teach-flow texts are `replies.properties`' `teach.*`; the pack has one
  `recognizer` tag, not a list of fallbacks.
- §2.1 and §6 ("or in the pack's README"): a pack's folder may hold only the files `PackFile` names;
  `LanguagePackTest.thePackFoldersMatchTheRegistry` fails on any other.
- §2.3 and §6: the screenshot tests have no language switch and write only to `docs/ux/proposed/`; a run in another
  language needs a change to the tests (guide §4.3, §7).
- §3.4 and §6: there is no `--lang`, `NLU_LANGS` or `-Plang`. llmeval has `--language <tag>` (the phrase set by exact
  tag, and the pack); `finetune/generate_data.sh` does not pass it; `nlu/train.sh` has `NLU_ASSETS` and `NLU_BASE`
  but no language; `:assistant:eval` and `evalBlind` take `-Pnlu=` but always score in the English pack.
- §2.5 "Done (phase 0.6b)" and finetune/README.md say `talker_data.py`'s reply-prompt reader still works and only the
  lookup reader is broken. Since 0.6b both fail, so the script raises `IndexError` on import (and `talker_eval.py`
  and `lookup_top3.py` with it). The switch to `--print-prompts` that finetune/README.md describes is now required
  before the next talker round.
- §2.3's 0.3 inventory missed `RoutineText` (`core/.../Routines.kt`): the Routines screen's trigger, step and day
  words are built in English in `core`, unmarked, where `HardcodedTextTest` cannot see them.
- Smaller points: `lang/en/prompts.properties`' header says `PromptsTest` checks `reply.system`'s labels; it is
  `PromptsGoldenTest.everyPacksReplyExamplesUseTheFixedLabels`. The `i18n 0.4: spoken` comments in
  `CasambiController.kt`, `TvController.kt`, `TimeAndLists.kt` and `VoiceController.kt` are stale (those sentences
  are already in the catalogue). `PackFile`'s KDoc still says only `pack.properties` exists. `ModelCatalogTest` has
  several English-only assertions that a second language's models will break (guide §5). The string and `Phrases`
  counts are corrected above.

---

## 7. Risks, open questions and the first step

### Risks

| Risk | Why | What reduces it |
|---|---|---|
| No Spanish wake model | sherpa-onnx has none; the English model may hear Spanish poorly | Keep "hey computer" as an option; Teach learns spellings from the speaker; measure first (2.2); a fine-tune is costed |
| The Fire tablet's recogniser may not offer Spanish | not documented; ASI behaviour on Fire OS is only known for English | Check first (2.1); FastConformer es offline |
| A bilingual FunctionGemma regresses English | the same 270M weights carry both | The English gates; keep v4 English-only pinned until v5 passes; mix ratio and data size as levers |
| The English BERT is too weak for Spanish | no Spanish pre-training | Experiment A against B with numbers; B is a known path (trimmed MiniLM) |
| The talker's Spanish wording fails the guards | untested | Measure with Spanish fixtures; the extractive fallback is always true; the talker fine-tune with Spanish data |
| Gender agreement with the owner's names | Spanish adjectives agree; the code does not know the gender of "Lámpara de pie" | Verb-first style; native review |
| Blind-set contamination | the owner is the natural Spanish reviewer *and* writer | A second Spanish speaker writes the blind set |
| Phase 0 churn breaks the English app | about 1,500 strings move | Screenshot tests, the 280 English assertions and `:assistant:eval` must not change; small PRs by file |
| APK and download size | a second language's speech models add 170+ MB | Downloads per pack; only the default language bundled |
| Licences | Moonshine's community licence, NC-licensed wake models, voices derived from NC or research data | Listed per model in §3, chosen only from clean ones |

### Open questions for the owner (answered 28 November: see "The owner's decisions" at the top)

1. **Who speaks what at home?** Would one language per tablet do, or should Spanish and English both work at once
   (bilingual mode, §4 design 2)?
2. **Which Spanish?** Spain (es-ES, and which words: "ordenador", "salón"…) or a Latin American variety? This decides
   the recogniser pack, the default voice (es_ES davefx is male; there is no clean female es_ES Piper voice) and the
   vocabulary.
3. **The Spanish wake phrase:** keep "hey computer" for everyone, or choose one ("oye ordenador", "hola casa", "oye
   casa")?
4. **Release order:** Spanish only when everything works (recommended), or the screens first behind a switch?
5. **Your time:** about 10–12 hours over the project: reviews, 45 minutes of recordings, tablet tests. Would you
   review the translations yourself, or is there another Spanish speaker?
6. **The Spanish blind set** must be written by someone who has not seen the data or the prompts. Is there someone
   (family or a friend) who could spend 3–4 hours on it?
7. **Spanish news:** which feed, if any, as the default? (RTVE, El País, or none until chosen.)
8. **The 12-hour time** in "what time is it" (`Info.kt:303`): make it 24-hour like the rest of the app? This is
   independent of Spanish.
9. **Open-sourcing:** which licence for the repository? It decides how outside translations can be accepted.
10. **FunctionGemma v4 and v5:** finish v4 English-only first (recommended), then do the bilingual v5 with new blind
    sets for both languages?

### Recommended first step

1. **Answer questions 1–3.** They decide the wake word, the voice and whether the models are trained bilingual.
2. **The 15-minute tablet check (2.1):** does the Fire tablet's recogniser offer Spanish? (It lists es-ES as downloadable, seen 28 November; still to install and try.) This one fact decides
   whether phase 2 is small or needs the offline recogniser as the main engine.
3. **Phase 0.1 and 0.2 now:**
   - the accent fix, which helps today if any room or light has an accented name;
   - the empty `LanguagePack` registry with English.

   Both are small, safe and useful even if Spanish waits.

After that, phase 0.3–0.7 can go to several agents in parallel, since every step is checked by the existing English
tests and screenshots staying the same.
