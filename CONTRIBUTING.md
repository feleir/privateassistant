# Contributing

Thank you for your interest in PrivateAssistant! This project started as a personal kitchen-tablet assistant and is shared openly for anyone who wants to learn from it, adapt it, or build on it.

## Project rules to know first

1. **Models decide what a request means; code only validates, normalises values, and vetoes.**
   Never add hand-written regexes or keyword lists to pick commands or intents. Schema checks, value normalisation (like "half past six" → `06:30`), and vetoes belong in code; understanding belongs in the models ([docs/MODEL-PLAN.md](docs/MODEL-PLAN.md)).
2. **Blind evaluation sets stay blind.**
   Do not train or tune on `evaluation/blind*/` and do not inspect individual blind failures to fix them. Use the readable sets and dev splits for iteration; keep blind sets for final totals only ([evaluation/README.md](evaluation/README.md)).
3. **Privacy by design.**
   Never log user transcripts, search queries, titles, or device names. Keep personal data, keys, and recordings out of the repository and out of cloud backups ([docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#privacy-in-the-code)).
4. **No secret credentials or real home data in commits.**
   Tests use fake homes and fixture files only.

## Good places to contribute

- **A new language pack:** see [docs/ADDING-A-LANGUAGE.md](docs/ADDING-A-LANGUAGE.md) and [docs/I18N-PLAN.md](docs/I18N-PLAN.md).
- **Another light provider (Hue, Shelly, Home Assistant, Matter):** see [docs/LIGHT-PROVIDERS.md](docs/LIGHT-PROVIDERS.md).
- **Streaming app link verification for What to watch:** verified link templates live in `core/src/main/resources/tv/watch-links.json` ([docs/TV.md](docs/TV.md#what-to-watch-watchmode)).
- **UI polish and accessibility:** see the open items in [docs/UX.md](docs/UX.md).
- **Wake-word spotter on permissively licensed audio:** see [docs/WAKE-WORD.md](docs/WAKE-WORD.md).

## Running tests locally

```sh
./gradlew test
./gradlew :assistant:eval
./gradlew :speechcheck:test
```

See [docs/TESTING.md](docs/TESTING.md) for on-device installation and testing. **Never run `connectedAndroidTest` on a tablet you use** — it uninstalls the app afterwards and wipes its setup.

## Pull requests

- Keep changes focused and include unit tests (most modules are plain JVM Kotlin and run in seconds).
- Update relevant docs if you change behaviour, models, or privacy boundaries.
- All contributions are licensed under the project's [Apache License 2.0](LICENSE).
