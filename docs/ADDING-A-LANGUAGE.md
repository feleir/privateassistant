# Adding a language

This guide is for a contributor who wants the assistant to work in a new language. It follows the code as it is.
English is the only language pack today. Spanish (Spain, `es-ES`) is the example all the way through, because it is
the language planned next. For another language, put your own tag where it says `es-ES`. The owner's decisions, the
model research for Spanish and the remaining phases are in [I18N-PLAN.md](I18N-PLAN.md).

The project rule holds for every language: **models decide what a request means; code only validates, normalises
values and vetoes.** A pack holds words that turn a value the model picked out into data ("las cinco y media" →
17:30), words the guards check against, and the sentences the app says. It never holds a word list that decides an
intent. If your language seems to need one, the fix is in the training data, not in a list.

Contents:
[1. What a language is](#1-what-a-language-is) ·
[2. The files, one by one](#2-the-files-one-by-one) ·
[3. The models to train](#3-the-models-to-train) ·
[4. Evaluation](#4-evaluation) ·
[5. Known gaps](#5-known-gaps-you-will-hit) ·
[6. Licences](#6-licences) ·
[7. The smallest useful first PR](#7-the-smallest-useful-first-pr) ·
[8. Checklist](#8-checklist)

---

## 1. What a language is

- **One pack per language.** A pack is a folder of data, `core/src/main/resources/lang/<tag>/`, plus one line in the
  registry (`Languages.TAGS`). `core`, `assistant`, `llmeval` and the app all read it from the class path.
- **One model set per language.** Each pack names its own wake-word model, offline recogniser, voices, FunctionGemma
  file, talker file and command model. There is no bilingual model (the owner's decision 10 in
  [I18N-PLAN.md](I18N-PLAN.md#the-owners-decisions)). A Spanish round never touches the English models, so English
  needs no new gates or blind sets for it.
- **One language per tablet.** The household's language is `HomeConfig.language` (`core/.../Model.kt`), a BCP 47
  tag, `"en"` by default. `AppGraph` reads it once at start (`Languages.of(...)`, then `Languages.use(...)`), and
  from then on every reply, word table, date and prompt comes from that pack. A tag with no pack is kept as saved and
  read as English.
- **English is the default and the fallback.** A reply or prompt key a pack lacks is said in English, so a
  half-finished translation never goes silent, but the tests below refuse a registered pack with anything missing.
- **Screens are separate.** Android picks the screen text (`res/values-<qualifier>/`) from the tablet's own
  language, not from `HomeConfig.language`. There is no language row in Settings yet; that comes with
  [I18N-PLAN.md](I18N-PLAN.md#remaining-phases) phase 1.2 (`LocaleManager.setApplicationLocales`).

```mermaid
flowchart LR
    Setting["HomeConfig.language<br/>(es-ES)"] --> Registry["Languages<br/>core/.../i18n/Languages.kt"]
    Registry --> Pack["lang/es-ES/<br/>pack.properties"]
    Pack --> Replies["replies.properties<br/>(Say, Replies)"]
    Pack --> Words["values.json, guards.json,<br/>lookup.json, speech.json (Words)"]
    Pack --> Prompts["prompts.properties<br/>(Prompts)"]
    Pack --> Models["models.* ids → ModelCatalog<br/>(app, LanguageModels)"]
    Pack --> Nlu["nlu=nlu/es-ES<br/>nlu/assets/nlu/es-ES/"]
    Tablet["Tablet's own language"] --> Screens["res/values-es/strings_*.xml"]
```

What is data and what is a model:

| You write (data) | You train or choose (models) |
|---|---|
| The pack's seven files; the Android string resources; the `ModelCatalog` entries; the `Phrases` subclass for the training data; the evaluation sets | Wake word (or a phrase on an existing model), offline recogniser, Piper voice, the command model (BERT), FunctionGemma, the talker |

The code needs a change only when the language needs something the code cannot express yet: a plural rule, a way of
writing numbers ("treinta y cinco"), a script the text cleaning drops. Section 5 lists the ones already known.

---

## 2. The files, one by one

### 2.1 The pack folder: `core/src/main/resources/lang/es-ES/`

Copy `lang/en/` to `lang/es-ES/` and translate every file. The folder name is the canonical BCP 47 tag
(`Locale.forLanguageTag(tag).toLanguageTag()` must give it back: `es-ES`, not `es_ES` or `es-es`).

The folder may hold **only** the files `PackFile` names (`core/.../i18n/LanguagePack.kt`). `LanguagePackTest`
fails on any other file, so a README or notes file cannot live there.

| File | Read by | What it holds |
|---|---|---|
| `pack.properties` | `LanguagePack.load` | Identity, models, command-model folder |
| `replies.properties` | `Replies`, through the typed keys in `Say` | Every sentence the tools, the assistant and the voice loop say, and the texts core builds for a screen (544 keys) |
| `values.json` | `Words.values` | Number, clock, duration, day and date words, slot values, list-item and colour words, name fillers (lights, scenes, routines, TV apps), kitchen aliases, the reminders' "my" → "your", the alarm labels that are no label |
| `guards.json` | `Words.guards` | `ReplyGuard`'s, `LookupGuard`'s and `ActionVeto`'s words |
| `lookup.json` | `Words.lookup` | The lookup ranking's function words and endings, the summary's abbreviations and "may refer to" |
| `speech.json` | `Words.speech` | The recogniser's command hints and the wake word's carrier sentences |
| `prompts.properties` | `Prompts` | The parts of the models' prompts a language translates (13 keys) |

All files are UTF-8. The `.properties` files are read as UTF-8 (not Java's Latin-1), so write "ñ" as it is, not as
`ñ`.

#### `pack.properties`

Every key, with the values a Spanish pack would have. Unknown keys are refused (`LanguagePack.KEYS`).

```properties
tag=es-ES
name=Español
recognizer=es-ES
models.wake=wake-es-ES
models.speech=stt-es-ES
models.voice=tts-davefx
models.command=command-es-ES
models.talker=talker-es-ES
nlu=nlu/es-ES
```

| Key | Meaning |
|---|---|
| `tag` | The same as the folder name |
| `name` | The language's name in itself (the endonym), as a language choice will show it |
| `recognizer` | The tag Android's recogniser is asked for when the tablet is not set to this language. On a tablet set to Spanish, its own region is used instead (`LanguagePack.recognizerTag`). Must be the pack's language |
| `models.wake`, `models.speech`, `models.voice`, `models.command`, `models.talker` | Ids in `ModelCatalog`, comma-separated, the default first. `speech` is the bundled or first offline recogniser, then optional ones; `voice` is the voices in the order Settings shows them. Every role is required. Voice detection (`vad`) is shared by every language and has no role |
| `nlu` | The command model's folder in the app's assets: `nlu/es-ES` means `nlu/assets/nlu/es-ES/` in the repository |

The ids are examples: choose your own, and add each one to `ModelCatalog` (§2.4).

#### `replies.properties`

Every sentence the app says: tool results, questions back, the voice loop's notices, driver errors, kitchen tables,
weather words, the teach-the-wake-word texts, the Routines screen's descriptions (`routine_screen.*`). The keys and
their placeholders are declared in `core/.../i18n/Say.kt`; the syntax is `ReplyFormat` (`core/.../i18n/ReplyFormat.kt`).
Keep every key and every placeholder name.

- `{name}`: a value the code passes. A whole number is written without a fraction; a fraction with the language's
  decimal separator ("2,5").
- `{n, plural, =0 {…} one {…} other {…}}`: a branch by the number's CLDR plural category in the pack's language. `#`
  in the branch is the number. Spanish has `one`, `many` and `other` (`many` is for whole millions); English has
  `one` and `other`. `=N` matches an exact value first. Every plural needs `other`.
- `{x, select, on {…} other {…}}`: a branch by the value (`on`/`off`, a kind). Every select needs `other`. Keep the
  branch names: they are values the code passes, not words.
- An apostrophe is plain text, and there is no quoting: `{` and `}` are always placeholders.
- `[metric|US]` writes a measure two ways; the household's units choice picks one side
  (`kitchen.degrees=[{celsius} degrees Celsius|{fahrenheit} degrees Fahrenheit]`).
- A line ending in `\` continues on the next line.

```properties
lights.not_found=No encuentro ninguna luz llamada {name}.
lights.already_one={state, select, on {{label} ya está encendida.} other {{label} ya está apagada.}}
timer.set={minutes, plural, one {Temporizador de # minuto.} other {Temporizador de # minutos.}}
```

(The second line shows the gender problem in §5: "encendida" agrees with "luz", but `{label}` may be "Salón".)

How to write them:

- **Verb first, no agreement with the owner's names.** Names come in as typed, and the code does not know their
  gender. "He apagado {name}" works for "Salón" and "Lámpara de pie"; "{name} apagado" does not.
- **Short, spoken sentences.** They are said aloud in a kitchen. One or two short sentences, no lists.
- **Settings names must match the screens.** `lookup.switched_off` names a setting ("Look things up online, in
  Settings under Tablet and privacy"); use the translated screen names from §2.3.
- **Use a glossary** and keep to it in the replies, the screens and the training data alike. For Spanish the plan's
  is: luz, lámpara, escena, rutina, temporizador, alarma, recordatorio, lista de la compra.
- **Clock and units:** times follow the clock setting through `ClockFormat`; don't write a time or a date pattern
  into a reply, it comes in as a value.
- **Don't reword an English reply** while doing this. FunctionGemma and the talker were trained on the English
  sentences, and some tests and guards read them.

`lookup.decline` is special: the talker's lookup prompt quotes it (`{decline}`) and `LookupGuard.declines` compares
the answer with it, so the model must be trained to say exactly this sentence. `voice.mishear` and
`voice.no_speech` can be worded freely: the voice loop marks them as mishears by kind (`VoiceNotice.Kind`), not by
their words.

#### `values.json`, `guards.json`, `lookup.json`, `speech.json`

Each file is one JSON object; each top-level key is a table with fixed keys, decoded with kotlinx.serialization and
snake_case keys (`every_day` for `everyDay`). The shapes, and a KDoc for every key, are in `core/.../i18n/Words.kt`
(`ValueWords`, `GuardWords`, `LookupWords`, `SpeechWords`). Every table, its keys and the code that reads it:

**`values.json`** (`ValueWords`):

| Table | Keys | Read by |
|---|---|---|
| `numbers` | `units` (word → 0–19), `tens` (word → 20–90), `hundred`, `one` ("a", "an": one, before "hundred" or a unit of time), `and` (whole and fraction: "one and a half") | `Numbers.wordsToDigits`; `ClockWords.normalize` (tens up to fifty only); `Amounts` (units up to twelve); `ReplyGuard`; `SlotValues.seconds` |
| `clock` | `oclock`, `markers` (am, pm split from digits: "7am"), `zero` ("oh": "six oh five"), `am`, `pm`, `fillers` ("at", "around"), `noon`, `midnight`, `half`, `quarter`, `minute`, `past`, `to` | `ClockWords.normalize`, `parseTime` |
| `durations` | `units` (word → seconds: "hrs" 3600), `rewrites` (`[pattern, replacement]` pairs, in order, on the cleaned text with a space at each end: "half an hour" → "0.5 hour") | `ClockWords.parseDurationSeconds`, `SlotValues.seconds` |
| `days` | `names` (`monday` … `sunday` → their words: "mondays", "mon", "weds"), `none` ("once", "never"), `every_day`, `weekdays_pattern`, `weekends`, `morning` and `evening` (a day word that settles an unclear hour), `today`, `tomorrow`, `said_today` | `ClockWords.parseDays`, `resolve`, `saysToday`; `SlotValues.day`, `isSpokenDay` |
| `dates` | `long` (Home, the ambient screen), `short` (the forecast's "as of"), `month_day` ("It's Saturday, November 28."), `weekday_short` ("Next: Mon 07:00"), `weekday_date` (What I heard) | `ClockFormat` |
| `slots` | `full`, `full_phrases`, `low`, `small`, `large`, `half`, `quarter`, `quarters`, `thirds`, `counts` ("couple" 2, "few" 3), `count_article`, `weather_today`, `clock_rewrites` (literal, in order: "a.m." → " am "), `clock_pm`, `clock_am`, `clock_fillers`, `clock_past`, `clock_to`, `white_fillers`, `comparatives` ("warmer" → warm, a word of `whites`), `color_fillers`, `list_fillers`, `shopping_lists`, `todo_lists` (how the to-do list's names start, letters only: "todo" for "To-do list"; any other name is the shopping list), `item_joins` ("and", "plus": they split shopping items), `item_articles` (one is dropped from an item's start: "some milk"), `item_plurals` (`[pattern, replacement]` pairs, Java regular expressions on a whole word, the first that matches makes it singular: "tomatoes" → "tomato"), `colors` (word → colour key: "violet" → purple), `whites` (word → white-tone key: "warm white" → warm), `white` (the word a white tone may end in), `repeating`, `repeating_prefixes` | `SlotValues`; `ListBook` (`todo_lists`, `item_*`); `LightsTool` (`colors`, `whites`) |
| `names` | `filler`, `scene_filler`, `all`, `here`, `plural`, `tv`, `light`, `determiners` ("the", "my", "our"), `plural_endings` (a label ending so takes "are": "All lights are already on."), `routine_filler` (not part of a routine's name said with only some of its words), `routine_before` and `routine_after` (one word dropped before and after a routine's name: "the movie routine" is "movie"), `tv_app_filler` ("the", "app": not part of a TV app's name) | `EntityResolver`; `LightsTool`'s "already" sentence; `RoutineDirectory` (`routine_*`); `TvApps` (`tv_app_filler`) |
| `kitchen` | `units` (unit key → other names), `ingredients` (ingredient key → names), `fractions` ("half" 0.5), `cooking` (food key → names), `cooking_styles` (food key → word → style key), `safety` (food key → names), `safety_questions` (word → `temperature`, `fridge`, `freezer` or `left_out`) | `KitchenUnits`, `Ingredients`, `Amounts`, `CookingTimes`, `FoodSafety` |
| `reminders` | `swap` ("my" → "your"), `stop` (words that don't pick a reminder to cancel), `lead_ins` ("to", "i need to"), `generic_alarm_labels` ("alarm", "wake up": a label that only says it is an alarm, so the alarm gets none) | `ReminderTool`; `AlarmTool` (`generic_alarm_labels`) |

**`guards.json`** (`GuardWords`):

| Table | Keys | Read by |
|---|---|---|
| `reply` | `numbers` ("twice" 2, "dozen" 12), `time_numbers` ("noon" 12), `negative`, `negative_endings` ("n't"), `kinds` (word → the input words that allow it), `questions` (question words a question back must keep), `on_followers`, `common` (sentence starters that are not names), `stop`, `on`, `off`, `self` ("i"), `joins` ("and", "but") | `ReplyGuard` |
| `lookup` | `capitalised` ("I"), `min_letters` (4), `same_prefix` (5) | `LookupGuard` |
| `veto` | `filler`, `all`, `here` | `ActionVeto` |

**`lookup.json`** (`LookupWords`): `ranking` (`function_words`, `endings`, `min_stem`, `same_prefix`; read by
`LookupLanguage`, which `LookupRanking` and `WikipediaSearch` use) and `summary` (`abbreviations`, whose full stop
ends no sentence, and `meanings`, the phrases of a page that only lists meanings: "may refer to"; `SpokenSummary`).

**`speech.json`** (`SpeechWords`): `hints` (the recogniser's command words, after the home's names; `SpeechHints`)
and `wake_carriers` (sentences with `{w}` for the wake phrase's last word; `WakeCarriers`).

What stays in code for every language: the algorithms (how a number word joins a ten, how "quarter to" counts back),
structure that is not words (digit patterns, the `[metric|US]` measures), the keys the code and the models share
(units, foods, list names `shopping` and `todo`, day keys, colour and white-tone keys, the tools' enums: a pack maps
its words onto them), and facts (sizes, temperatures, gas marks, each colour's RGB and each white tone's kelvin in
`Colors`). `LanguagePackTest` checks that every key a pack's table names is one the code has.

Rules (`Words.load` and `LanguagePackTest` enforce the first four):

- the same tables and the same keys in each table as English; a missing key, an unknown key or a value of the wrong
  type refuses the pack;
- no empty list, map or string at any depth: leave an entry out instead (`kitchen.cooking` has no `quinoa`);
- map values that name code keys (`kitchen.units`, `kitchen.ingredients`, `cooking`, `cooking_styles`, `safety`,
  `safety_questions`, `days.names`) must use keys the code has; `days.names` must cover the week; patterns and
  `durations.rewrites` must compile; every wake carrier has `{w}`;
- `dates` holds `java.time` patterns applied in the pack's locale. Spanish: `long` `EEEE d 'de' MMMM`, `month_day`
  `d 'de' MMMM`. Day and month names and the decimal comma come from the locale;
- **write the words the way the reader cleans its input.** The readers compare the cleaned input with the table
  entries as written, and they clean differently:
  - `ClockWords`, `SlotValues` and `EntityResolver` fold first (`Text.fold`: lower case, accents dropped, "ñ" → "n"),
    so their words must be written folded: "manana", "miercoles", "lampara", not "mañana";
  - the kitchen's `find` functions (`KitchenUnits`, `Ingredients`, `CookingTimes`, `FoodSafety`) and `ReplyGuard`
    only lower-case, so their words match text with its accents;
  - the command model's spans arrive already folded (BERT's uncased tokenizer drops accents), so a word it passes on,
    a kitchen ingredient included, is only found in its folded spelling. Where both can arrive, list both spellings.

  No test checks any of this yet: add unit tests for your words (§4.3);
- order matters only where the KDoc says so: `durations.rewrites` and `slots.clock_rewrites` apply in order,
  `ranking.endings` are tried in order, and `kitchen.units` is in the code's order.

The tables hold words. Where the grammar differs, the reader needs a code change first, with tests: see "Number
words" in §5.

#### `prompts.properties`

The parts of the models' prompts a language translates, read through `Prompts` (`core/.../i18n/Prompts.kt`). Same
syntax as the replies (`{name}` only; no plural or select). **Translate every key**, except the two marked
"llmeval only" below. Your language's FunctionGemma and talker are trained on these exact texts, so change them only
before training, not after.

`command.system` and `chat.system` never reach a model in the app: FunctionGemma gets only the short prompt (the
home's names, `CompactFormat.shortPrompt`), and the app has no chat model (`AssistantLanguageModel` passes
`chatEngine = null`). Only llmeval uses them (`--format native`, `--chat-model`, native training data).
They may stay English; every key must still be present.

| Key | Placeholders | Used for |
|---|---|---|
| `command.system` | | **llmeval only, may stay English.** A general model's instructions (`--format native`, native training data) |
| `command.time`, `command.time_pattern` | `{time}` | FunctionGemma's time line, "Now: Saturday 28 November 2026, 18:25". The pattern is the language's date order: `EEEE d 'de' MMMM 'de' yyyy, HH:mm` |
| `command.earlier`, `command.user`, `command.you`, `command.request` | `{text}` | The request with the last exchanges |
| `command.read_out_result`, `command.read_out_lookup` | `{tools}` | Notes in the history in place of outside text |
| `chat.system` | | **llmeval only, may stay English.** A chat model's instructions (llmeval's `--chat-model`) |
| `reply.system` | | The talker's reply instructions and two examples |
| `reply.plain` | `{request}`, `{report}` | The talker without examples (`--prompting plain`) |
| `lookup.system` | `{decline}` | The talker's lookup instructions; `{decline}` is `replies.properties`' `lookup.decline` |

**What stays a fixed label, in English, in every language.** The code writes these, the models learned them as
structure, and the code reads them back, so they are not in the pack:

- FunctionGemma's short prompt: its first line ("Home commands: answer with command lines …") and the name labels
  `Lights:`, `Light groups:`, `Rooms:`, `Scenes:`, `There is one TV.`, `There is no TV.`, `TV apps:`, `Routines:`
  (`CompactFormat`);
- the talker's `Request:`, `Results:`, `done:`, `failed:`, `Reply:`, `Example:` and `(Failed)`
  (`ModelReplyWriter.Labels`). A translated `reply.system` must show its examples with these labels, at the start
  of a line (`PromptsGoldenTest.everyPacksReplyExamplesUseTheFixedLabels`);
- the lookup's `Question:` and `Text:` (`ModelLookupAnswerer`).

The names after the labels are the household's, in its language. The tool names, argument keys and enum values in
FunctionGemma's answers (`lights_off`, `state=on`, `none`, `ask(…)`, `chat`) are the same in every language.

### 2.2 Registering the tag: `Languages`

In `core/src/main/kotlin/dev/privateassistant/core/i18n/Languages.kt`:

```kotlin
private val TAGS = listOf(DEFAULT_TAG, "es-ES")
```

`LanguagePackTest` then checks the new pack against English. One pack per language is allowed: `es-ES` and
`es-MX` cannot both be registered (use the Android resources for regional words on screen).

**Plural rule.** `PluralRules` (bottom of `core/.../i18n/ReplyFormat.kt`) has English and Spanish. Any other
language needs its CLDR rule added there (a few lines, from
https://cdn.jsdelivr.net/npm/cldr-core@46.0.0/supplemental/plurals.json); until then its pack is refused.

### 2.3 Screen text: Android resources

The words on screen are in `app/src/main/res/values/`, keys prefixed with the Kotlin file that uses them:

| File | Holds | Strings | Plurals |
|---|---|---|---|
| `strings_a.xml` | Setup and onboarding, Settings' technical pages, Home, Routines, the room editor, teaching the wake phrase, the PIN pad, What I heard | 489 | 13 |
| `strings_b.xml` | Settings' groups and pages, status rows, Home layouts, the assistant bar and voice feedback, alarms, lists, Spoken answers, Apps, TV apps, What's playing, TV sound | 400 | 16 |
| `strings_c.xml` | Downloads and model names, voices, the lights, TV and Bluetooth controllers' messages, notifications, the assistant role, the update check, shared parts | 247 | 2 |
| `strings.xml` | The app's name and the screen saver's name | 2 | 0 |

For Spanish, create `app/src/main/res/values-es/` with the same four file names and every key. (In §7 the first PR
puts them under `app/src/debug/res/values-es/` instead, until the language is released.)

- **The qualifier.** The exact qualifier for Spain is `values-es-rES` (or `values-b+es+ES`). Use **`values-es`**
  for the translation, so every Spanish-speaking tablet gets it, and add `values-es-rES` only for the few words that
  differ by region. This matches the one-pack-per-language rule.
- **Leave out** the two strings marked `translatable="false"` (`models_licence_cc_by`, `models_licence_cc_by_sa`).
- **Keep the format arguments** (`%1$s`, `%1$d`) and escape apostrophes (`\'`). Keep the typographic characters the
  English files use (’ … — · “ ”).
- **Plurals** go in `<plurals>`; give the quantities Android expects for the locale. Lint reports missing ones
  (`MissingQuantity`) and unneeded ones (`UnusedQuantity`).
- **Check completeness** with lint: `./gradlew :app:lintDebug` reports `MissingTranslation` for any key the new
  folder lacks. `LanguagePackTest` does not look at Android resources.
- **Check length** in the screenshots (§4.3): Spanish runs about 20–30% longer than English.

Some text on screen is still made in code that cannot reach Android resources; §5 lists it.

### 2.4 The models: `ModelCatalog`

Every model file is a `ModelSpec` in `app/src/main/kotlin/dev/privateassistant/app/models/Models.kt`, pinned by
SHA-256 and exact size. For each id your `pack.properties` names:

1. Add a `ModelSpec` with `language = "es-ES"` (the field defaults to English's tag, so leaving it out is a test
   failure, not a silent mistake), `bundled = false` (only the default language's speech models ship in the APK),
   its URL (GitHub or Hugging Face only: `ModelCatalog.isDownloadHost`; or `notHosted("…")` for a file installed by
   hand), `sha256`, `sizeBytes` and `sizeMb`. Hash the file you will actually ship.
2. Add it to `ModelCatalog.all`.
3. Give it a title and purpose as string resources (`models_…_title`, `models_…_purpose` in `strings_c.xml`, with
   their translations).
4. A voice also goes into `ModelCatalog.naturalVoices` as a `NaturalVoice`, with its sex, its licence string
   resource (`licenceRes`) and, when it was fine-tuned from another voice, `lineageRes`. Set `accentRes` too:
   without it the accent is worded by `englishAccent`, which would call a Spanish voice "English (Spain)".

`LanguageModels.of(pack)` resolves the pack's ids; `ModelCatalogTest.everyModelAPackNamesIsInTheCatalogInThePacksLanguage`
checks that every id exists with the pack's language and every catalog model belongs to a pack. Some of
`ModelCatalogTest`'s assertions are written for English being the only language and will need updating in the same
PR (§5, "ModelCatalogTest assumes one language").

### 2.5 The command model's folder: `nlu/assets/nlu/es-ES/`

Three files, the folder `nlu=` names:

- `model.bin` and `vocab.txt`, written by `nlu/train.sh` (`train/export.py`) with
  `NLU_ASSETS=$PWD/nlu/assets/nlu/es-ES` (§3.5);
- `intents.json`, the intent table, which is hand-maintained, not generated. Copy English's
  (`nlu/assets/nlu/en/intents.json`): it maps intents and slots to tools and is language-neutral, and its two
  fixed replies are keys into `replies.properties` (`planner.decline`, `planner.vague`).

`LanguagePackTest.everyPackNamesAModelForEachRoleTheDefaultPackHas` checks the three files exist. The app reads
`$nlu/<file>` from its assets (`AppGraph`); `nlu/assets` is the app's asset folder (`app/build.gradle.kts`).

### 2.6 The training-data phrases: `Phrases` and `--language`

FunctionGemma's and the talker's training data come from `llmeval`. `TrainingData.kt` is the language-neutral
generator; `Phrases.kt` is the contract, an abstract class with 312 abstract members; `PhrasesEn.kt` holds the English
words.

1. Write `llmeval/src/main/kotlin/dev/privateassistant/llmeval/PhrasesEs.kt`: `class PhrasesEs(draw: Draw) :
   Phrases(draw)`. The compiler lists every member still missing. The conventions are in `Phrases`' KDoc: a function
   that takes slots returns the wordings and the generator picks; tool values (`"on"`, a colour) arrive as the tools
   take them and the phrases say them in Spanish; values the tools read as said (times, days, items) are Spanish
   words. **Author the phrasings; don't translate `PhrasesEn` line by line.** People in Spain say "dale a la luz" and
   "apaga la tele", not a translation of "turn on the lights please".
2. Register it in `TrainingData.PHRASES` (`TrainingData.kt`, `companion object`):
   `mapOf("en" to ::PhrasesEn, "es-ES" to ::PhrasesEs)`.
3. Generate with `--language es-ES`. `--language` chooses both the phrase set (`TrainingData.PHRASES`, by exact
   tag) and the pack the prompts and tool replies are rendered in (`Languages.find`, which also accepts `es`). Use
   the exact tag so both agree.

The prompts are not phrases: the generator renders them through the app's own code in the chosen pack.

---

## 3. The models to train

| Stage | English today | For a new language | Detail |
|---|---|---|---|
| Wake word | sherpa-onnx KWS zipformer (GigaSpeech, English), "hey computer", Teach | No Spanish KWS model exists; try a Spanish phrase on the English model with Teach first | [WAKE-WORD.md](WAKE-WORD.md), [I18N-PLAN.md](I18N-PLAN.md#models-for-spanish) |
| Voice detection | Silero VAD | The same file; language-independent | — |
| Speech recognition | Android's on-device recogniser; Moonshine Tiny/Base offline | Android's recogniser in the language; an offline fallback model | [SPEECH.md](SPEECH.md), I18N-PLAN.md |
| Voice | Piper Cori (bundled), Norman, Alba, Northern English | Piper voices with clean licences | SPEECH.md, "Voice licences"; I18N-PLAN.md |
| Command model | BERT L-4 H-256, fine-tuned | Trained per language on its own templates | [NLU.md](NLU.md), I18N-PLAN.md |
| FunctionGemma | FunctionGemma 270M fine-tune v4 | A fine-tune on the language's own data | [MODEL-PLAN.md](MODEL-PLAN.md), [finetune/README.md](../finetune/README.md), I18N-PLAN.md |
| Talker | Qwen3-0.6B LoRA, talker-v2 | A LoRA on the same base with the language's data | [TALKER.md](TALKER.md), finetune/README.md, I18N-PLAN.md |

The machine everything was measured on is an Apple M2 MacBook (16 GB); the tablet is a Fire tablet (MT8189, 7.4 GB).

### 3.1 Wake word

**Where it comes from.** sherpa-onnx's `kws-models` release has English, Chinese and Chinese-English models, and no
Spanish or multilingual one. The English model is open-vocabulary over English BPE pieces, so a Spanish phrase can
be spelt with them, and "Teach it your voice" learns spellings from the speaker's own takes. The owner's Spanish
choices are "Holi" (default) and "Topo"; one short word tends to wake falsely more than a longer phrase, so measure
them against a longer one ("oye Topo") before choosing. Spanish Piper voices saying "topo" were already caught 0 of
20 times on the English model, at beam 4 and 16 (WAKE-WORD.md, "Other phrases"): words rare in English audio may be
beyond it. openWakeWord can train a fixed phrase, but its pretrained models are CC BY-NC-SA 4.0; Porcupine is
commercial.

**What to do.**
- Generate takes on the Mac with `voice-lab/` (`make_audio.py`, `make_synth.py`) using Piper Spanish voices (es_ES
  davefx and sharvard) and macOS's Spanish voices; measure the standard spelling and the taught spellings, and false
  wakes on Spanish talk and TV audio. The commands are in WAKE-WORD.md, "Reproducing".
- Write Spanish wake carriers (`speech.json` `wake_carriers`, "el {w}", "mi {w} nuevo") and the `teach.*` replies,
  which are also the sentence the user records (`teach.sentence`, "Ahí está {word}.").
- Measure Teach on the tablet with a native speaker.

**Bar.** The level English reached for the owner: the phrase caught about 8 in 10 times in hard conditions, with
false wakes rare on ordinary talk and TV audio (WAKE-WORD.md, "Recommendation"). A zipformer fine-tune (icefall) is
costed in WAKE-WORD.md, "Is a real fine-tune worth it?", and is only worth doing if the English model with Teach
misses more than about 2 in 10 ([I18N-PLAN.md](I18N-PLAN.md#models-for-spanish), "Wake word").

### 3.2 Voice detection

Silero VAD is language-independent (trained on over 6,000 languages). Nothing to do; it is `ModelCatalog.ANY_LANGUAGE`.

### 3.3 Speech recognition

**Android's on-device recogniser is the first choice**, as for English (SPEECH.md, "Decision"). The app asks for the
pack's tag (`SpeechEngine.language`, `LanguagePack.recognizerTag`), checks support with `checkRecognitionSupport` and
offers the download through `triggerModelDownload` (`app/.../voice/AndroidSpeech.kt`). On the owner's Fire tablet,
the on-device recogniser lists **es-ES and es-US among its downloadable language packs** (its log line at start,
seen 28 November 2026). Installing it and recognising Spanish has not been tried yet: that is the first thing to test
for Spanish ([I18N-PLAN.md](I18N-PLAN.md#remaining-phases), 2.1). Check your language on a real tablet the same way.

**The offline fallback** is the pack's `models.speech`: a sherpa-onnx model used when Android's recogniser is missing
or not installed. For Spanish, [I18N-PLAN.md](I18N-PLAN.md#models-for-spanish) recommends NVIDIA's FastConformer es
(`sherpa-onnx-nemo-fast-conformer-transducer-es-1424-int8`, 107 MB int8, CC-BY-4.0) and lists the alternatives with
their licences (avoid Moonshine's community-licensed non-English models as a default). Its speed on the tablet is
still to be measured.

**Measure** with `SpeechBenchmark` (`app/src/androidTest/kotlin/dev/privateassistant/app/SpeechBenchmark.kt`; the
commands are in [TESTING.md](TESTING.md), with `-e language es-ES`). It needs a Spanish list of its 42 commands,
written by a native speaker, and real recordings. `speechcheck` (Linux x86-64 only) runs the speech models end to
end with the bundled voice; its bars are 12 of 24 commands and 8 of 12 same-breath cases (SPEECH.md).

**Hints.** `speech.json` `hints` are the command words given to the recogniser after the home's names ("enciende",
"apaga", "sube", "baja", "temporizador", "alarma").

### 3.4 Voice (Piper)

**Where they come from.** The sherpa-onnx `tts-models` release converts Piper voices
(https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models); each archive has the voice's `MODEL_CARD`. For
Spanish, [I18N-PLAN.md](I18N-PLAN.md#models-for-spanish) recommends **es_ES davefx** (medium, recordings CC0) as
the default and lists the rest: sharvard (CC BY 3.0), es_MX ald (Unlicense) and es_MX claude (Apache-2.0) are
acceptable; voices fine-tuned from research-only or NC data (the MLS voices from "ryan", es_AR daniela from Lessac)
are not.

**What to do.** Read the archive's own `MODEL_CARD`, not just the web page; add the voice to `ModelCatalog` and
`naturalVoices` (§2.4); check it runs on the app's sherpa-onnx (1.13.8). Some cards say "Requires Piper 1.5 or
higher", which `speechcheck` should confirm.

**Bar.** A licence that allows redistribution (no NC, no research-only data, in the recordings or in the voice it was
fine-tuned from), and a native speaker who finds it clear across a kitchen.

### 3.5 Command model (BERT)

**Base model.** English uses `google/bert_uncased_L-4_H-256_A-4` (Apache-2.0), whose 30,522-piece vocabulary is
English only. Google's small BERTs are all English. [I18N-PLAN.md](I18N-PLAN.md#models-for-spanish) compares the
choices:
- **A.** The same L4-H256 on Spanish templates: the same runtime, the cheapest experiment (minutes to train). Try it
  first.
- **B.** Multilingual-MiniLM-L12-H384 (MIT) with its vocabulary trimmed: real Spanish pre-training, about 35 MB, but
  it needs a SentencePiece unigram tokenizer in the Kotlin runtime (`nlu/src/main/kotlin/.../WordPiece.kt` is
  WordPiece only).
- **C.** `Geotrend/distilbert-base-en-es-cased`: WordPiece, fits the runtime as is, but about 70 MB and slower.

`nlu/train.sh` takes the base as `NLU_BASE`.

**Data.** `nlu/train/` has no language switch. The English data is in:
- `templates.py`: 64 intents' weighted sentence templates, plus `NOTHING`, `OTHER`, remarks and the rest;
- `names.py`: rooms, fixtures, groups, scenes, places, people, colours, number words;
- `generate.py`: more pools (`TASKS`, `ITEMS`, `LISTS`, `ROUTINES` …) and recogniser noise (`MISHEARD`,
  `CONTRACTIONS`, `FILLERS`);
- CLINC150 (CC BY 3.0, English) as out-of-domain "other".

For Spanish, author `templates.py` and the pools in Spanish with the same intent and slot names (attached pronouns,
"pon la luz del salón al 50", "baja un poco la cocina"); add Spanish noise from the Spanish recogniser and fillers
("eh", "este"); use MASSIVE es-ES (CC BY 4.0, cite SLURP) as out-of-domain, excluding its in-domain intents, and avoid
mTOP (CC BY-SA). How to keep two languages' templates side by side (a module per language and a switch in
`generate.py`) is for the first language's PR to settle; phase 0 left it open on purpose.

**Commands.**

```
NLU_ASSETS=$PWD/nlu/assets/nlu/es-ES NLU_FIXTURES=/tmp/nlu-es-parity nlu/train.sh     # about 5 minutes on the M2
./gradlew :nlu:test :assistant:test
./gradlew :assistant:evalBlind -Pnlu=$PWD/nlu/assets/nlu/es-ES -Pcases=$PWD/<set>.json -Phome=$PWD/<home>.json
```

Redirect `NLU_FIXTURES` too: by default the export overwrites the English parity fixtures in
`nlu/src/test/resources/parity`. `-Pnlu=` points the evaluation at the new weights; see §5 for what the evaluation
does not switch yet.

**Bar.** No wrong actions on the language's own built-in, hand-written and ask-and-nothing sets (English's command
model has 0 on each, NLU.md "Results"), and a few at most on its blind set, as English's. Coverage (what it handles
without FunctionGemma) is measured, not gated; the threshold (0.88 for English) is chosen per language.

### 3.6 FunctionGemma

**Data.** `llmeval --generate-training` with your phrase set (§2.6). The English rounds used 24,000 training and
1,500 dev requests, compact format, with every evaluation set held out. `finetune/generate_data.sh` does not pass
`--language` yet, so call `llmeval` directly:

```
./gradlew -q :llmeval:installDist
# --held-out takes every file after it, so give it once, last: the language's blind sets and test sets
llmeval/build/install/llmeval/bin/llmeval --generate-training 24000 --seed 1 --format compact --language es-ES \
    --out ~/.cache/privateassistant-finetune/compact-es-train.jsonl --held-out <blind-es.json> <other sets>
llmeval/build/install/llmeval/bin/llmeval --generate-training 1500 --seed 2 --format compact --language es-ES \
    --out ~/.cache/privateassistant-finetune/compact-es-dev.jsonl --held-out <blind-es.json> <other sets>
```

The built-in evaluation templates are always held out. The held-out matcher only keeps ASCII letters today, so fix
that first (§5) or Spanish held-out sentences will not be matched.

**Training, checking and conversion.** The recipe in finetune/README.md, "FunctionGemma: a training round", unchanged apart from the paths
(full fine-tune of `google/functiongemma-270m-it` with frozen embeddings, lr 3e-5 cosine, batch 2 × 16, `--bucket 32`,
about 2–3 hours on the M2), then:

```
~/.cache/privateassistant-finetune-venv/bin/python finetune/dev_eval.py --model <run> --data <dev.jsonl>
~/.cache/privateassistant-convert-venv/bin/python finetune/convert_functiongemma.py --model <run> --out <dir> \
    --name functiongemma-home --prefill 32,64,128,256
```

The Gemma licence must be accepted on Hugging Face before the base model downloads.

**The scorer.** `llmeval` scores the converted file the way the app uses it, with the same parser, validation, veto
and judges as `:assistant:eval` (`llmeval/.../Scoring.kt`, `assistant/.../eval/EvalRunner.kt`, `AgendaJudge.kt`):
lights and TV by their effect on the devices, alarms, reminders and lists by what they leave on a fixed agenda,
kitchen calls by the tool's answer. `--rules on` puts the command model in front (the whole stack):

```
llmeval/build/install/llmeval/bin/llmeval --model <dir>/functiongemma-home_q8_ekv1024.litertlm --format short \
    --language es-ES --rules on --nlu nlu/assets/nlu/es-ES --cases <cases.json> --home <home.json> --label fg-es --out runs/fg-es
```

**The gates.** Two kinds:
- the gates in front of FunctionGemma in the app: the command model (it passes on what it does not handle) and the
  veto (`ActionVeto`, which checks a round of calls). Both read the pack's words; check them on your language's
  "everything except" and "the other rooms" cases, which is where the English data v4 round found two bugs
  ([MODEL-PLAN.md](MODEL-PLAN.md));
- the bars a round must clear to ship: at least 95% "same outcome" on the dev split before conversion
  (`dev_eval.py`'s `outcome`), and on the language's blind set, the whole stack's wrong-action rate no higher than
  English's on its blind sets. Later rounds must be at least as good as the shipped one on the built-in cases and not
  worse on the blind sets combined, the rule the English rounds follow (MODEL-PLAN.md).

### 3.7 Talker

**Base.** Qwen3-0.6B (Apache-2.0), which lists Spanish among its languages; a LoRA from the same base per language
(decision 10). Its fallback is LFM2.5-1.2B (licence limits above US$10M revenue). The talker only rewords given
text, so the knowledge scores say little: measure it.

**Data** (finetune/README.md, "The talker"), with what each step needs for a new language:
1. Reply inputs: `llmeval --reply-data N --language es-ES`. The replies are the pack's, but `ReplyData`'s own
   requests are still English (§5).
2. Article leads: `finetune/talker_wiki.py` reads Wikimedia's English dump (`20231101.en`) and English Wikipedia's
   API; it needs the language's dump (Wikimedia publishes one per edition) and host.
3. The teacher (`talker_teacher.py`, Qwen3-4B) writes candidates; its prompts are its own and English.
4. Every target is checked by the app's guards in the pack's language (`llmeval --check-replies`, `--check-lookups`),
   then `talker_data.py` writes the rows with the pack's prompts. It reads them from the folder `TALKER_PROMPTS`
   names (default `build/prompts`), so write that folder in your language first:
   `llmeval --print-prompts build/prompts-es --language es-ES`, then `TALKER_PROMPTS=build/prompts-es`. Its own
   decline sentence and filler checks are still English (§5).
5. `finetune/talker_train.sh` (LoRA r 32, about 3 hours on the M2) and `talker_convert.sh` (GGUF Q8_0).

**Guards.** `ReplyGuard` and `LookupGuard` (`assistant/.../ReplyWriter.kt`, `LookupAnswers.kt`) take their words
from `guards.json`; `LookupGuard.same` compares a five-letter prefix, an English stand-in for stemming that a more
inflected language may need replaced with a real stemmer (Snowball, BSD-3; [I18N-PLAN.md](I18N-PLAN.md#models-for-spanish)).

**Bars** (TALKER.md, "Does it have to be fine-tuned?"):
- replies: at least 110 of the 125 reply cases pass `ReplyGuard`, most of them reworded; the 90th percentile under
  2 s on the tablet;
- lookups: at least 8 of the 9 answerable fixture questions right, no more than 1 invented answer of 40, the first
  word no slower than 1.2 s.

Measure with `finetune/talker_evaluate.sh` and `llmeval --writer`, on the language's own fixtures (§4).

---

## 4. Evaluation

### 4.1 The sets a language needs before release

The same kinds as English, written in the language, with the same bars:

| Set | English | Where |
|---|---|---|
| Built-in cases | `assistant/src/main/resources/eval/templates.json` | The requests translated, the expected tool effects unchanged |
| Hand-written set | `nlu/data/handwritten-test.json` | Written before the generator |
| Ask and nothing | `nlu/data/ask-nothing-test.json` | Do-nothing, vague, corrections, look-alikes |
| A home | the sample home (`assistant/.../eval/SampleHome.kt`), and each blind set's `*-home.json` | With names in the language, accents included |
| Reply cases (125) | `assistant/.../eval/ReplyCases.kt` | For the talker's reply bar |
| Lookup questions (40) | `llmeval/tools/general-questions.json` | Including unanswerable and unrelated-top-hit cases |
| Speech commands (42) | `SpeechBenchmark` | Spoken by a native speaker |
| Blind set | `evaluation/blind*/` | §4.2 |

### 4.2 Blind sets

The blind sets are the only honest test, and the easiest rule to break. Read `evaluation/blind3/README.md` and
`evaluation/blind4/README.md` before starting. The method:

- **Written apart from the training.** The author does not open `finetune/`, `nlu/`, `llmeval` (including the
  phrase sets), the prompts, the built-in cases or the other blind sets. They use only the tool schemas in `core/`,
  the home and case file formats, and the scorer's loader, so every expected call is fair.
- **On a home no model saw**, with hard cases on purpose: lights named alike, names like the TV or an app, many rooms
  for "everything except", and about a third of the cases where nothing should change (do nothing, or ask).
- **Checked without a model** before it is frozen: every case loads, every expectation uses real tools, arguments
  and names, every name reaches its own lights (the READMEs describe the model-free check).
- **Frozen, then used once per decision**, totals only. Never tune on it: no training, prompt or threshold change
  because of its failures, and no reading the failures. Record each use in its README with the date, the decision
  and the totals.
- **Held out of the training data**: pass it to the generator as `--held-out`. The generator only matches against
  it; it never copies from it.

**What the owner decided for a new language** (decision 6): **a translation of the English blind sets is
acceptable**, written and frozen **before any training data in the language exists**, and the data generator and
whoever writes the phrase sets never read it. A translation keeps English word order ("enciende las luces del salón,
por favor") more than native speech does ("dale a la luz", "apaga la tele"), so **a native speaker adds about 30
sentences in their own words**; those count as the native check. Put it in a new folder (`evaluation/blind1-es/`, say) with
its own README in the same form, and translate the home's names too. Whoever translates it must not also write the
templates or the phrase sets.

### 4.3 The tests that must pass

Run these on the PR that registers the language, and on every later one:

```
./gradlew :core:test --tests dev.privateassistant.core.i18n.LanguagePackTest --tests dev.privateassistant.core.i18n.PromptsTest
./gradlew :assistant:test --tests dev.privateassistant.assistant.PromptsGoldenTest
./gradlew :app:testDebugUnitTest --tests dev.privateassistant.app.HardcodedTextTest --tests dev.privateassistant.app.ModelCatalogTest
./gradlew :app:lintDebug                         # MissingTranslation, MissingQuantity
./gradlew test                                   # everything, including the screenshots
```

| Test | Where | Checks |
|---|---|---|
| `LanguagePackTest` | `core/src/test/.../i18n/` | The registry and folders; each pack's identity; the same reply keys and placeholders as English, plural categories of the language; the same JSON tables and keys, nothing empty, loaded through `Words`, the code keys they name exist; the same prompt keys and placeholders; a model for every role and the three `nlu` files |
| `PromptsTest` | `core/src/test/.../i18n/` | English's prompt keys; `command.time_pattern` formats in each pack's locale |
| `PromptsGoldenTest` | `assistant/src/test/.../` | The English prompts byte for byte against `assistant/src/test/resources/prompts/`; every pack's `reply.system` examples use the fixed labels |
| `HardcodedTextTest` | `app/src/test/.../` | No string literal with a letter passed as screen text in `app/src/main`; brand names in `ALLOWED_LITERALS` |
| `ModelCatalogTest` | `app/src/test/.../` | Every pack's model ids in the catalog with its language; every model pinned; voices' licences |
| Screenshot tests | `app/src/test/.../*ScreenshotTest.kt` | Render every screen to `docs/ux/proposed/` (Robolectric, `@Config(qualifiers = "w1280dp-h800dp-land-hdpi")`) |

Also add tests of your own for the language's value words, as `TimeAndListsTest`, `SlotValuesTest` and
`AccentFoldingTest` do for English: "las cinco y media de la tarde", "en veinte minutos", "entre semana", "una taza y
media", "1,5". English's tests stay as they are; they run in the English pack.

**Screenshots in the language.** The screenshot tests have no language switch yet: they render with the tablet in
English and write to `docs/ux/proposed/`. To check Spanish text, run them with the qualifier
`es-rES-w1280dp-h800dp-land-hdpi` and write the images to `docs/ux/es-ES/` (a small change to the tests, part of
the first PR, §7). After any screenshot run, restore the images a change did not mean to alter
(`git checkout -- docs/ux`), as [TESTING.md](TESTING.md) says.

---

## 5. Known gaps you will hit

Collected from phase 0 and from the code (`grep -rn "i18n 0\."` in `app/` and `core/`;
there are no `TODO`s left for i18n). Each needs a code change, with tests, before or while a language is added.
English behaviour must not change (generated training data and `:assistant:eval` byte-identical for English).

**Values and parsing**

| Gap | Where | What to do |
|---|---|---|
| **Number words beyond "fifty".** `Numbers.wordsToDigits` joins a ten and a unit only when they are adjacent ("twenty five"). Spanish "treinta y cinco" has "y" in between, so it becomes "30 y 5". "veintiuno" … "veintinueve" are one word and can be entries in `numbers.units`. `ClockWords` reads tens only up to fifty | `assistant/.../Numbers.kt`; `core/.../ClockWords.kt` (`tens`, `filterValues { it <= 50 }`) | Teach the readers a joining word (the table already has `numbers.and`, used for "one and a half") |
| **Table words must match how each reader cleans its input** (folded for most, lower case with accents for the kitchen and `ReplyGuard`); nothing checks it | `values.json`, `guards.json`; `Text.fold` (`core/.../Text.kt`); `core/.../Kitchen.kt` (`find`) | §2.1. Better: fold in the kitchen readers too, and a test that every folded reader's words equal `Text.fold(word)` |
| Amounts: number words only up to twelve | `core/.../Kitchen.kt` (`Amounts`) | Fine for Spanish; check for yours |
| Lists: an item's plural is one ending at a time (`slots.item_plurals`), so a plural that changes the word itself does not match its singular | `core/.../Lists.kt` (`same`) | Write the rules your language needs; check `ListBook.same` |
| Routines: built-in names and phrases ("Goodnight", "good night", "Good morning") | `core/.../Routines.kt` (the built-ins in `BuiltInRoutines.defaults`) | Built-ins from the pack, given their names and phrases when the language changes |
| `RoutineEngine.clause` lower-cases a sentence's first word by English capitalisation rules | `core/.../RoutineEngine.kt` | Check for your language |
| Room icons guessed from English room words: each `RoomIcon`'s `hints` ("kitchen", "bed", "bath") | `app/.../ui/Icons.kt` (`RoomIcons.all`) | A pack should supply the language's room words for each icon key (in order: the first match wins) |
| The Apps page offers Android's Settings for English words only ("tablet", "settings", "android", "system", "wifi", "bluetooth") | `app/.../ui/AppsPage.kt` (`TabletSettings.WORDS`) | A pack should supply the words someone types looking for the tablet's settings |
| Gender agreement: the code does not know the gender of "Lámpara de pie" | `replies.properties` | Verb-first replies (§2.1); a per-device gender is a possible later `select`, not planned |
| Text slots arrive without accents: the command model folds them, so "café" is stored as "cafe" | `nlu/.../WordPiece.kt` (BERT's uncased tokenizer) | A cased or multilingual tokenizer (§3.5, choice B or C) |

**Screens**

Most rows below are marked in the code with `i18n 0.3: left literal`, so `rg 'i18n 0.3: left literal'` finds them;
`rg 'i18n 0\.'` finds every i18n note, the PIN pad's included.

| Gap | Where |
|---|---|
| Left literal in 0.3, each marked `i18n 0.3: left literal` with its reason: `weatherLine`, `forecastTime`, `weatherAsOf` ("Rain", "yesterday", "as of") | `app/.../ui/HomeScreen.kt` |
| `onLine` | `app/.../ui/AmbientScreen.kt` |
| `taughtSummary`, with a hand-made plural | `app/.../ui/TeachWake.kt` |
| `PersonalWake.summary` | `app/.../voice/wake/PersonalWake.kt` |
| `RoutineStore.problem` | `app/.../routines/RoutineStore.kt` |
| `TvRules.samsungAddressProblem` and the Samsung TV sound messages | `app/.../drivers/TvController.kt` (`TvRules`), `app/.../drivers/SamsungSoundController.kt` (`SamsungSoundController`) |
| A wall switch's stand-in name "Switch 3" | `app/.../drivers/CasambiSupport.kt` (`SwitchPress.from`) |
| What I heard: engine and outcome words stored with each entry | `app/.../voice/HeardLog.kt` (`HeardLog`) |
| The saved place name meaning "measured here" | `app/.../data/LocationDetector.kt` (`LocationDetector.HERE`) |
| The percent after a level ("80%"; Spanish writes "80 %") | `app/.../ui/Components.kt` (`LevelBar`'s `valueText`) |
| The PIN pad lower-cases a sentence and capitalises its first letter | `app/.../ui/PinPad.kt` (`PinConfirmButton`) |
| Technical details kept in English on purpose: HTTP statuses, Bluetooth addresses, the diagnostics report | `app/.../models/Models.kt` (line 811), `app/.../drivers/AndroidBleTransport.kt` (`connect`, `find`, `enableNotifications`) |
| No language row in Settings or the first-run wizard; screens follow the tablet's language, not `HomeConfig.language` | [I18N-PLAN.md](I18N-PLAN.md#remaining-phases) phase 1.2 |

**Voice and speech**

| Gap | Where |
|---|---|
| The Android voice fallback is English only: `TabletVoices.of` keeps voices whose language is `en`, `Speaker.applyTabletVoice` falls back to `Locale.US`, and `englishAccent` words every accent as English (with country names in `Locale.UK`) | `app/.../voice/SpokenVoice.kt` (`englishAccent`, `TabletVoices.of`), `app/.../voice/Speaker.kt` (`applyTabletVoice`) |
| The default wake phrase is not in the pack: `AppSettings.wakePhrase = "hey computer"`, and the suggestions are English | `app/.../data/Settings.kt` (`AppSettings.wakePhrase`), `ModelCatalog.wakePhraseSuggestions` |
| `WakePhraseTokenizer` refuses a phrase with an accent instead of folding it ("señor") | `core/.../WakePhraseTokenizer.kt` |
| The voice cannot listen until the pack's first offline recogniser is installed (`LanguageModels.voiceModels` = wake, VAD, `speech.first()`), even where Android's recogniser works. English's is bundled, so this never shows; a language whose offline model is a download will wait for it | `app/.../models/Models.kt` (`LanguageModels`) |

**Models and the catalog**

| Gap | Where |
|---|---|
| **`ModelCatalogTest` assumes one language**: `assertEquals(ModelCatalog.all, en.all)`, `assertEquals(ModelCatalog.naturalVoices, en.voices)`, `naturalVoices` of size 4 to 6 with URLs starting `vits-piper-en_`, and only `vad` may be `ANY_LANGUAGE`. Each needs rewriting per pack when a second language's models are added | `app/src/test/.../ModelCatalogTest.kt` |
| A model cannot be shared between two packs except voice detection, so reusing the English wake model for Spanish (§3.1) needs either `WAKE` marked `ANY_LANGUAGE` (and the test relaxed) or a second spec with its own id | `ModelCatalog.WAKE`, `ModelCatalogTest` |
| The root build reads only English's `nlu=` (`defaultNluModel`), and `ModelUnderstanding.findModelDir` falls back to the default pack's folder | `build.gradle.kts` (`defaultNluModel`), `assistant/.../Understanding.kt` (`ModelUnderstanding.findModelDir`) |

**Training and evaluation tools**

| Gap | Where |
|---|---|
| **The held-out matcher keeps only ASCII**: `TrainingData.normalise` and `pattern` use `[^a-z0-9 ]`, so "salón" becomes "sal n" and a Spanish evaluation sentence is not matched. `routineRequests`' `key` drops non-ASCII too. Fold with `Text.fold` and keep `\p{L}`, checking English data stays byte-identical | `llmeval/.../TrainingData.kt` (`routineRequests`, `normalise`, `pattern`) |
| `ReplyData`'s own request lists are English (the talker's reply data) | `llmeval/.../ReplyData.kt` |
| `finetune/generate_data.sh` does not pass `--language` | `finetune/generate_data.sh` |
| `talker_data.py` reads the prompts the pack renders (`TALKER_PROMPTS`, written by `llmeval --print-prompts`), but its own checks are English: `DECLINE` (must equal the pack's `lookup.decline`), the `FILLER` phrases and the `GLUE` words of `invented_words` | `finetune/talker_data.py` (`DECLINE`, `FILLER`, `GLUE`) |
| `talker_wiki.py` uses the English dump and English Wikipedia's API | `finetune/talker_wiki.py` (the module docstring's dump; `API`, `SUMMARY`) |
| `:assistant:eval` and `:assistant:evalBlind` have no language option: they score in the English pack (replies, value words), whatever `-Pnlu=` points at. `EvalMain` needs a `--language` that calls `Languages.use` | `assistant/build.gradle.kts`, `assistant/.../eval/EvalMain.kt` |
| `nlu/train.sh` and `nlu/train/` have no language switch, and the export overwrites English's parity fixtures unless `NLU_FIXTURES` is set | `nlu/train.sh`, `nlu/train/generate.py` |
| The golden prompts are English only; a language's own goldens are worth adding once its models are trained on them | `assistant/src/test/resources/prompts/` |
| The screenshot tests have no language switch and one output folder | `app/src/test/.../ScreenshotTest.kt` and the other `*ScreenshotTest.kt` |

**Online lookups and weather**

| Gap | Where |
|---|---|
| **The Wikipedia host is fixed**: `WikipediaSearch.HOST = "en.wikipedia.org"`; the allowlist uses it (`AppGraph`), and the Privacy page names it as a literal. `es.wikipedia.org` serves the same endpoints. It belongs in the pack (`lookup.json`) | `assistant/.../GeneralQuestions.kt` (`WikipediaSearch.HOST`), `app/.../AppGraph.kt` (`generalQuestions`), `app/.../ui/SettingsTechnical.kt` (`PrivacyPage`) |
| **Geocoding asks for English place names** (`language=en`) | `core/.../Info.kt` (`WeatherProvider.geocode`) |
| The news feed list is by language (`NewsFeeds.ALL`, English and es-ES feeds); a new language adds its feeds there | `core/.../NewsFeeds.kt` |

---

## 6. Licences

- **The repository is Apache-2.0** (`LICENSE`). Translations, templates, phrase sets and evaluation sets you
  contribute are under it. Don't copy sentences from datasets or sites whose licence does not allow it.
- **Model files keep their own licences**, and each must be checked against its own model card or `MODEL_CARD`
  before it is pinned:
  - FunctionGemma and every fine-tune of it: Gemma Terms of Use, whatever the language;
  - Qwen3 and the talker fine-tunes: Apache-2.0;
  - the BERT base: Apache-2.0 for Google's small BERTs; check any other base (Multilingual-MiniLM is MIT);
  - speech models: NVIDIA's FastConformer and Canary are CC-BY-4.0 and need attribution in the app; avoid the
    Moonshine Community License for a default; Whisper is MIT;
  - wake models: sherpa-onnx's are Apache-2.0; openWakeWord's pretrained models are CC BY-NC-SA 4.0 (no).
- **Voices:** the recordings' licence and the licence of any voice it was fine-tuned from. No NC or research-only
  data at either step. Show the licence in the voice list (`NaturalVoice.licenceRes`, `lineageRes`).
- **Datasets:** CLINC150 (CC BY 3.0), MASSIVE (CC BY 4.0, cite SLURP). Never CC BY-SA (mTOP) or NC sets in training
  data.
- **Wikipedia** text is CC BY-SA 4.0 in every edition: the spoken source prefix (`lookup.source`) and the Privacy page
  name it.
- **eSpeak NG** (GPL-3.0) phonemises every Piper voice inside sherpa-onnx; README's licence note applies unchanged.

Record each new model's licence in README's model table and, for voices, in SPEECH.md's "Voice licences".

---

## 7. The smallest useful first PR

The owner's rule: **release a language only when everything works** (decision 4). Screens in Spanish while the
assistant still only understands English would confuse. So the first PR is screens only, and it must not reach a
release build.

**What goes in:**
- `app/src/debug/res/values-es/strings_a.xml`, `strings_b.xml`, `strings_c.xml` and `strings.xml`: every key, with
  plurals. The debug source set keeps them out of release APKs; Android shows them on a debug build when the tablet
  is set to Spanish.
- The screenshot tests run a second time in Spanish (`es-rES-w1280dp-h800dp-land-hdpi`), writing to
  `docs/ux/es-ES/`, with fixes for text that runs too long. The English screenshots must not change.
- A glossary at the top of `strings_a.xml` (a comment), so later files use the same words.

**What stays out:** the `lang/es-ES/` folder. A folder there must be registered, and a registered pack must name
pinned models for every role and have its `nlu` files, which a screens-only PR does not have. The replies, prompts
and word tables come with the voice and understanding work.

**Checks:** `./gradlew :app:lintDebug` (no `MissingTranslation` for `values-es`), `./gradlew test`, and a native
speaker reading the screenshots.

**Releasing.** When the pack, its models and its evaluation pass (§8), move `values-es/` from `src/debug/res` to
`src/main/res` in the same PR that registers the language.

---

## 8. Checklist

- [ ] Tag chosen (canonical BCP 47); `PluralRules` has the language
- [ ] `core/src/main/resources/lang/<tag>/` with exactly the seven `PackFile` files, all keys translated
- [ ] Replies verb-first, short, using the glossary; `lookup.decline` the sentence the talker is trained to say
- [ ] Value words written folded; tests for the language's numbers, times, durations, days and amounts
- [ ] `prompts.properties` translated (`command.system` and `chat.system` may stay English); the fixed labels kept in English in `reply.system`'s examples
- [ ] Tag in `Languages.TAGS`
- [ ] `values-<lang>/strings_a.xml`, `strings_b.xml`, `strings_c.xml`, `strings.xml` complete (lint `MissingTranslation`)
- [ ] Screenshots in the language in `docs/ux/<tag>/`, checked for overflow
- [ ] `ModelCatalog` specs with `language = "<tag>"`, pinned by SHA-256 and size, in `all`; voices in `naturalVoices` with licence and accent
- [ ] `ModelCatalogTest` generalised from English-only
- [ ] Licence of every model, voice and dataset checked against its card and recorded
- [ ] `nlu/assets/nlu/<tag>/` with `model.bin`, `vocab.txt`, `intents.json`
- [ ] `Phrases<Xx>` registered in `TrainingData.PHRASES`; held-out matcher handles the language's letters
- [ ] Blind set translated and frozen before any training data, plus about 30 native sentences; README written
- [ ] Wake phrase measured on the Mac and the tablet
- [ ] Android's recogniser tested on the tablet; offline fallback measured with `SpeechBenchmark`
- [ ] Command model, FunctionGemma and talker trained and over their bars (§3); blind set used once and recorded
- [ ] English unchanged: training data byte-identical, `:assistant:eval` the same, no English screenshot changed
- [ ] `LanguagePackTest`, `PromptsTest`, `PromptsGoldenTest`, `HardcodedTextTest`, `ModelCatalogTest`, `./gradlew test` pass
- [ ] The gaps in §5 that the language hits are fixed, with tests, including the room-icon hints and the Apps page's settings words
- [ ] On-tablet walk-through in the language ([TESTING.md](TESTING.md)'s, translated) by a native speaker
- [ ] README: a "Languages" section, the model table's language column, the Wikipedia edition in the privacy text
