# Languages: decisions and plan

**Where things stand.** The app is ready for a second language, and English is still its only language pack. Phase 0
(finished 28 November 2026) moved every English word, sentence, prompt and model choice into a pack, and English
behaves exactly as before. Spanish (Spain, `es-ES`) is the planned first example. No Spanish work has started: the
owner asked to "prepare for it" rather than translate it now.

- **To add a language**, follow [ADDING-A-LANGUAGE.md](ADDING-A-LANGUAGE.md). It is written against the code and
  lists every file, model, test and known gap. This page does not repeat it.
- **This page** holds the owner's decisions, a short record of what phase 0 built, the model choices for Spanish,
  and the phases still to do.

The project rule holds for every language: **models decide what a request means; code only validates, normalises
values and vetoes.** A pack holds words for value conversion and the guards, never a word list that picks an intent.

Contents:
[Decisions](#the-owners-decisions) ·
[Phase 0](#what-phase-0-built) ·
[Models for Spanish](#models-for-spanish) ·
[Remaining phases](#remaining-phases) ·
[Risks](#risks) ·
[Not planned](#considered-and-not-planned)

---

## The owner's decisions

Answered on 28 November 2026. The aim is **an app ready for any language**, with Spanish as the first example. The
owner keeps using it in English, and Spanish ships only when all of it works.

| # | Question | Decision |
|---|---|---|
| 1 | One language or two at once? | **One language per tablet**, chosen in Settings. A bilingual mode is not planned. |
| 2 | Which Spanish? | **es-ES**. Each language gets its own trained models. |
| 3 | Spanish wake phrase | **"Holi"** by default; the owner also likes **"Topo"**. Measure both, and a longer phrase such as "oye Topo", before fixing the default (phase 2.2). |
| 4 | Release order | **Release a language only when everything works.** |
| 5 | Translations | **Claude writes them** (string resources and the replies catalogue). The owner checks them on the tablet. |
| 6 | Spanish blind set | **Translate the English blind sets**, written and frozen *before* any Spanish training data exists; the data generator never reads it. The owner adds about 30 sentences in their own words, which count as the native check. |
| 7 | News feed | **A list of feeds by language** in Settings, plus a custom URL. Built (`core/.../NewsFeeds.kt`). |
| 8 | 12-hour spoken time | **Configurable**: like the tablet (default), 24-hour or 12-hour, one formatter for screens and speech. Built (`core/.../ClockFormat.kt`). |
| 9 | Licence | **Apache-2.0** for the code (`LICENSE`). Model files keep their own: Gemma Terms for FunctionGemma and its fine-tunes, Apache-2.0 for Qwen3. |
| 10 | One bilingual model, or a set per language? | **One model set per language**, installed when the language is chosen. |

**Why a model set per language** (decision 10):

- **English is never touched.** The English command model, FunctionGemma v4 and talker-v2 stay as they are. A Spanish
  round cannot regress English, so English needs no new gates or blind sets because of it.
- **Each language is trained, gated and released on its own**, with its own blind sets (decision 4).
- **No extra memory or model swapping.** The tablet loads one language's files, as it does today.
- **Download size only for the chosen language.** A Spanish set is about 1 GB: command model 11 MB, FunctionGemma
  about 301 MB, talker about 639 MB, voice about 65 MB, and an offline recogniser about 107 MB if one is used.
- **Cost:** a training run per language for each FunctionGemma or talker round. The English fine-tunes are published
  on Hugging Face and downloaded from a pinned commit ([PUBLISHING-MODELS.md](PUBLISHING-MODELS.md)); another
  language's files would be new files or repositories there, pinned the same way.

---

## What phase 0 built

Phase 0 made a language a pack of data plus a model set, with English as the only pack and no change in behaviour.
ADDING-A-LANGUAGE.md describes the result file by file; this table is the record of what each step did.

| Step | What it built | In the guide |
|---|---|---|
| 0.1 | **Accent folding.** `Text.fold` (`core/.../Text.kt`) lower-cases, drops accents the way the command model's tokenizer does (so "ñ" is "n" on both sides) and spells out ß, æ, œ, ø, ł. Every name comparison folds both sides and keeps `\p{L}` instead of `a-z`, so "Salón" matches the command model's "salon". Names are stored as typed. Tests: `AccentFoldingTest`, `AccentedNamesTest`, `AccentMatchingTest`. Not done: `WakePhraseTokenizer` still refuses accents | §5 |
| 0.2 | **The registry and the pack folder.** `Languages` (`TAGS`, `find`, `of`, which falls back to English), `LanguagePack`, `PackFile`, `lang/en/pack.properties`, and `HomeConfig.language` (`"en"`; older settings load as English). The recogniser's tag comes from the pack. `LanguagePackTest` checks every registered pack against English | §1, §2.1, §2.2 |
| 0.3 | **Screen text as Android resources.** 1,138 strings and 31 plurals in `strings_a.xml`, `strings_b.xml`, `strings_c.xml` and `strings.xml`. `HardcodedTextTest` fails on any new literal passed as screen text. `AppClock` fixes "now" in the JVM tests, so screenshots repeat. Text that plain JVM code makes is left literal, each marked `i18n 0.3: left literal` | §2.3, §5 |
| 0.4 | **The replies catalogue.** Every spoken sentence in `lang/en/replies.properties` (599 keys on 29 November 2026, including the 30 `routine_screen.*` texts added after 0.8), typed keys in `Say`, the `ReplyFormat` syntax (`{name}`, CLDR plurals, `select`, `[metric\|US]`). `Replies.use(pack)` is called once at start; a key a pack lacks is said in English | §2.1 |
| 0.5 | **Dates and decimals by locale.** `ClockFormat` writes dates from the pack's `dates` patterns, day and month names and the decimal separator from the pack's locale | §2.1 |
| 0.6a | **Word tables.** Value, guard, lookup and speech words in `values.json`, `guards.json`, `lookup.json` and `speech.json`, read through `Words`. The code keeps its algorithms; only the words moved | §2.1 |
| 0.6b | **Prompts.** The translatable parts of the models' prompts in `prompts.properties` (13 keys, read through `Prompts`). The labels the models learned as structure stay fixed in code. `llmeval --print-prompts DIR` writes the rendered prompts for the training scripts; `finetune/talker_data.py` reads them (`TALKER_PROMPTS`). `PromptsGoldenTest` holds every rendered prompt byte for byte | §2.1 |
| 0.7 | **Models keyed by language.** `ModelSpec.language` (`any` for voice detection only), each role's ids in `pack.properties`, chosen through `LanguageModels` (now `PackModels`). The command model moved to `nlu/assets/nlu/en/`. `TrainingData.kt` was split into the generator, the `Phrases` contract and `PhrasesEn`; `--language` picks the phrase set and the pack | §2.4, §2.5, §2.6 |
| 0.8 | **The guide**, [ADDING-A-LANGUAGE.md](ADDING-A-LANGUAGE.md) | — |

Design choices made on the way, and why:

- **Replies are `.properties` files with typed Kotlin keys**, not Android resources (which `core` and `assistant`
  cannot read, and neither can `llmeval`'s data generation) and not one Kotlin class per language (which translators
  and translation tools cannot edit). A small formatter (`ReplyFormat`) replaces ICU4J, a 13 MB jar.
- **The language is read once at start** (`Languages.use`, which also sets `Replies`, `Words` and `Prompts`), not
  passed to each tool. With one language per tablet that was the smaller change, and no tool's constructor or test
  changed.
- **The Downloads page is not grouped by language**: a tablet holds one language's set.
- **The command model's training data (`nlu/train/`) was not split by language.** The split is best made against the
  first real second language's templates, not guessed now.

**How "no change" was checked.** At every step, with seed 7, `llmeval --generate-training 1500` (native and compact),
`--generate-dev 300` and `--reply-data 1500` wrote byte-identical files before and after, `:assistant:eval -Pfailures`
printed the same report apart from latency, every test passed unchanged and no screenshot changed. One deliberate
change came with 0.6b: the generator's sandbox had read the wall clock (timers' time left, the Mac's time zone), so it
now runs at a fixed moment, `TrainingData.Sandbox.SANDBOX_NOW` (14 March 2026, 18:25 UTC). Native and reply data
changed once, only in those values (14 of 1,500 and 4 of 1,500 rows), and two runs with the same seed are now
identical.

---

## Models for Spanish

Facts checked on 27 November 2026 against the linked pages. The tablet is an MT8189 (2× Cortex-A78, 6× A55, 7.4 GB,
about 2–3 GB free at idle). ADDING-A-LANGUAGE.md §3 has the commands and bars for each stage.

### Wake word

There is **no Spanish or multilingual sherpa-onnx keyword model**: the `kws-models` release has English, Chinese and
Chinese+English only (https://github.com/k2-fsa/sherpa-onnx/releases/tag/kws-models). The plan is to try the
Spanish phrase on the English model with "Teach it your voice" first.

**Already measured, and a warning for decision 3:** on the English model, Spanish Piper voices saying "topo" were
caught 0 of 20 times at beam 4 and at beam 16, and the owner's own teaching of "topo" caught 1 of 6
([WAKE-WORD.md](WAKE-WORD.md), "Other phrases"). Words rare in English audiobooks are beyond this 3.3M model. One
short word also tends to wake falsely more than a longer phrase, and "holi" is close to English "holy". So phase 2.2
measures "holi", "topo" and "oye Topo" before choosing, and a fixed-phrase model is the likely route if they fail.

| Option | Verdict |
|---|---|
| Spanish phrase on the English KWS, plus Teach | **Try first** (phase 2.2) |
| openWakeWord, one trained head per phrase | The best catch rate in the English comparison, but more false wakes, a second runtime, and pretrained models under CC BY-NC-SA 4.0 (https://github.com/dscripka/openWakeWord). The fallback for words the KWS cannot hear |
| Fine-tune the zipformer KWS (icefall, Common Voice es or MLS es) | Only if the English model with Teach misses more than about 2 in 10; costed in WAKE-WORD.md, "Is a real fine-tune worth it?" |
| Porcupine | Commercial, needs an AccessKey: no |
| microWakeWord | No Android runtime: no |

### Voice detection

Silero VAD is language-independent ("trained on huge corpora that include over 6000 languages",
https://github.com/snakers4/silero-vad). No change.

### Speech recognition

**Android's on-device recogniser first**, as for English. On the owner's Fire tablet it lists es-ES and es-US among
its downloadable language packs (its log at start, 28 November 2026). Installing one and recognising Spanish is still
to try (phase 2.1).

| Option | Size | Licence | Spanish WER | Verdict |
|---|---|---|---|---|
| Android on-device | the system's pack | Google's | not measured here | **First choice** |
| NVIDIA FastConformer es (`sherpa-onnx-nemo-fast-conformer-transducer-es-1424-int8`) | 107 MB int8 | CC-BY-4.0 | 4.99 Common Voice 12, 3.76 MLS (the model-card mapping is unverified) | **Offline fallback**, a download; speed on the tablet to measure (https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models) |
| Moonshine tiny-es / small-es | 27M / 113M parameters | MIT | 6.1 / about 4.7 | Not converted for sherpa-onnx; watch for one |
| Moonshine base-es (sherpa-onnx) | 50.8 MB | Moonshine Community License | — | Not as an open-source default |
| Whisper base | 208 MB | MIT | 9.9 FLEURS | A second fallback |
| Parakeet TDT 0.6B v3 | 487 MB int8 | CC-BY-4.0 | 3.45 FLEURS | Too heavy beside FunctionGemma and the talker |
| Vosk small-es 0.42 | 39 MB | Apache-2.0 | 16 Common Voice | Last resort |

### Command model (BERT)

Google's small BERTs are English only (https://github.com/google-research/bert), and there is no small multilingual
one. The Spanish model is trained on Spanish only (decision 10).

| Option | Size (int8) | Tokenizer | Licence | Notes |
|---|---|---|---|---|
| **A. Today's L4-H256 on Spanish templates** | 11 MB | the English WordPiece (Spanish split into more pieces, accents dropped) | Apache-2.0 | No Spanish pre-training, but the task is narrow and the data generated. A training run takes minutes: **try first** |
| **B. Multilingual-MiniLM-L12-H384, vocabulary trimmed** | about 35 MB, about 6× the compute | XLM-R SentencePiece (needs a unigram tokenizer in the Kotlin runtime) | MIT | Real Spanish pre-training; trimming keeps quality (Ushio et al. 2023, https://aclanthology.org/2023.findings-emnlp.981) |
| C. `Geotrend/distilbert-base-en-es-cased` | about 70 MB | WordPiece (fits the runtime) | Apache-2.0 | 6× larger and slower |
| D. ALBETO, BETO | — | — | licence gap or CC BY 4.0 with a data caveat | No |

Move to B only if A misses the bar on unseen phrasings. **Author the Spanish templates; don't translate them**
("pon la luz del salón al 50", "baja un poco la cocina", "apágalo"). For out-of-domain data use **MASSIVE es-ES**
(CC BY 4.0, cite SLURP, https://huggingface.co/datasets/AmazonScience/massive), excluding its home intents
(`iot_hue_*`, `iot_wemo_*`, `alarm_*`, `lists_*`, `weather_query`, `datetime_query`, `audio_volume_*`, and `play_*`
or `calendar_set` where they mean the TV or a reminder). Avoid mTOP: it is CC BY-SA 4.0.

### FunctionGemma 270M

The model card says it "is intended to be fine-tuned for your specific function-calling task", and Google's
"evaluations… included only English language prompts" (https://huggingface.co/google/functiongemma-270m-it). Its
262,144-token vocabulary covers Spanish. So Spanish needs Spanish training data: a Spanish fine-tune from the same
base, trained on `PhrasesEs` and the Spanish pack's prompts and replies.

**Normalised values in the targets** (proposed for Spanish). The tools already accept `17:00`, dates and digits. A
Spanish target writes the normalised value, so only the command model's spans need Spanish parsing:

| Said | `time=` | `day=` | `amount=` |
|---|---|---|---|
| "a las cinco y media de la tarde" | `17:30` | | |
| "a las cinco y media" (unclear) | `5:30` | | |
| "el viernes" | | `friday` | |
| "una taza y media" | | | `1.5` |

The tool's existing logic still settles an unclear hour. English keeps "as said".

### Talker (Qwen3-0.6B) and lookups

- Qwen3 lists Spanish among "119 languages and dialects" (https://qwenlm.github.io/blog/qwen3/), Apache-2.0. The
  talker only rewords given text, so knowledge scores say little: **measure it** on Spanish reply cases and lookups.
  The fallback is LFM2.5-1.2B, whose licence limits commercial use above US$10M revenue.
- A Spanish LoRA from the same base, trained on the Spanish pack's prompts (decision 10).
- `LookupGuard.same` compares a five-letter prefix, an English stand-in for stemming. Spanish inflects more
  ("cocinar", "cocinado", "cociné"): use a real stemmer, the Snowball Spanish stemmer (BSD-3,
  https://snowballstem.org/algorithms/spanish/stemmer.html) or Lucene's `SpanishLightStemmer` (Apache-2.0).
- `es.wikipedia.org` serves the same endpoints (`/w/api.php?action=query&list=search`,
  `/api/rest_v1/page/summary/{title}`). The host has to move into the pack first (guide §5). Text is CC BY-SA 4.0,
  as in English.

### Voice (Piper)

From each voice's `MODEL_CARD` (https://huggingface.co/rhasspy/piper-voices) and the sherpa-onnx conversions
(https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models):

| Voice | Quality | Recordings' licence | Use |
|---|---|---|---|
| **es_ES davefx** | medium | **CC0** | **Default Spanish voice** (male, Spain) |
| es_ES sharvard (2 speakers) | medium | CC BY 3.0 | Optional, with attribution |
| es_MX ald | medium | Unlicense | Optional (Mexico) |
| es_MX claude | high | Apache-2.0 | Optional (Mexico) |
| es_ES carlfm | x_low | public domain | Too low quality |
| es_ES mls_9972, mls_10246 | low | CC BY 4.0, fine-tuned from "ryan" (CC BY-NC-SA 4.0) | No |
| es_AR daniela | high | CC BY-SA 4.0, fine-tuned from Lessac (research only) | No |

There is no female es_ES voice with a clean licence. davefx, sharvard and ald need "Piper 1.5 or higher": confirm
they run on the app's sherpa-onnx 1.13.8.

### The rest of a Spanish pack

| Item | Spanish |
|---|---|
| Weather | translated WMO descriptions (already replies); geocoding with `language=es` (still `language=en` in code) |
| Built-in routines | "Buenas noches", "Buenos días", with their phrases (still in code: guide §5) |
| Recogniser hints | "enciende", "apaga", "sube", "baja", "temporizador", "alarma" |
| TV apps | the catalogue already has Movistar Plus+, RTVE Play, ATRESplayer and Mitele |
| Glossary | luz, lámpara, escena, rutina, temporizador, alarma, recordatorio, lista de la compra |

---

## Remaining phases

Each phase also fixes the gaps in [ADDING-A-LANGUAGE.md](ADDING-A-LANGUAGE.md) §5 that it runs into, with tests,
keeping English byte-identical.

### Phase 1: Spanish screens and voice

- `values-es/strings_*.xml` (in the debug source set until release, guide §7), following the glossary.
- Language row in Settings and first-run wizard step (`LocaleManager.setApplicationLocales`, `generateLocaleConfig`),
  so screens follow `HomeConfig.language`.
- `es_ES davefx` (and optionally `sharvard`) in `ModelCatalog`, pinned; Android voice fallback filtered by the pack's
  language.
- Spanish screenshots (`app/build/screenshots/es-ES/`) and layout fixes for longer strings.

A milestone, not a release: Spanish screens with an English-only assistant would confuse (decision 4).

### Phase 2: Spanish voice pipeline

- Tablet check: install the `es-ES` recogniser pack (`triggerModelDownload`), recognise Spanish, and check for an
  offline Spanish Android voice.
- Wake word: evaluate Spanish phrases on the Mac (`voice-lab/`, Spanish Piper voices), add Spanish carriers and teach
  texts, fold accents in `WakePhraseTokenizer`, and add a default wake phrase per pack.
- FastConformer `es` as the offline fallback, measured with `SpeechBenchmark` in Spanish.
- `speechcheck` in Spanish and real-kitchen recordings from native speakers.

### Phase 3: Spanish understanding

- Complete `lang/es-ES/` (replies, word tables, prompts) with unit tests for Spanish times, numbers, weekdays and
  measurements ("las cinco y media de la tarde", "treinta y cinco", "en veinte minutos", "una taza y media", "1,5").
- **Spanish blind set** (decision 6): translate and freeze the blind sets *before* writing Spanish training templates or
  phrases, adding native-speaker sentences.
- Command model: Spanish templates (~400), name pools and noise, MASSIVE `es-ES`, language switch in `nlu/train/`, and
  evaluation sets (built-in, hand-written, ask-and-nothing).
- FunctionGemma `es`: `PhrasesEs`, accent-folding held-out matcher, data generation, training, conversion, and `llmeval`
  in Spanish.
- Talker `es`: Spanish reply data, Spanish Wikipedia dump, Spanish stemmer in `LookupGuard`, fixtures, and on-tablet
  latency verification.

### Phase 4: evaluation and release

- Score the frozen Spanish blind set once and record the result in its README.
- Complete the on-tablet walk-through in Spanish ([TESTING.md](TESTING.md)).
- Update docs (README Languages section, model table, Wikipedia edition in privacy text, SHA-256 pins) and move
  `values-es` from the debug to the main source set.

---

## Risks

| Risk | What reduces it |
|---|---|
| The English wake model cannot hear the Spanish phrase ("topo" already failed) | Measure first (2.2); a longer phrase; openWakeWord for a fixed phrase; "hey computer" stays possible |
| The Fire tablet's recogniser fails in Spanish | Check first (2.1); FastConformer es offline |
| The English-vocabulary BERT is too weak for Spanish | Experiment A against B with numbers; B is a known path |
| The talker's Spanish fails the guards | Measure on Spanish fixtures; the extractive fallback is always true |
| Gender agreement with the owner's names ("Lámpara de pie") | Verb-first replies without agreement (guide §2.1) |
| Blind-set contamination | Decision 6: translated and frozen before any Spanish data; the translator writes no templates or phrases |
| Licences | Each model and voice checked against its own card; no NC, research-only or ShareAlike data (guide §6) |

---

## Considered and not planned

- **Bilingual mode** (decision 1). Two designs were considered: two wake phrases each tagged with a language
  (sherpa-onnx keyword lines take a tag, so the phrase said would pick the language), and detecting the language
  from the audio (Android's `EXTRA_ENABLE_LANGUAGE_DETECTION`, API 34, "may have no effect" depending on the
  recogniser; short commands like "luces" are hard to identify). A word-list language detector is ruled out by the
  project rule.
- **One bilingual model per stage** (decision 10). It was the first recommendation, for switching languages between
  requests; with one language per tablet, separate sets are simpler and protect English.
- **A separate translation guide, a per-language licence page, Weblate or Crowdin.** The translation rules and
  licences are in ADDING-A-LANGUAGE.md §2 and §6; a translation platform can come when outside translators do.
- **Translated docs.** Docs stay in English.
