# privateassistant

A private, on-device home assistant and launcher for an Android tablet: voice and touch control of Casambi lights and an Android TV box, with speech recognition and the language model running locally.

- [docs/PLAN.md](docs/PLAN.md) — investigation, architecture and decisions
- [docs/STATUS.md](docs/STATUS.md) — what is built, what is tested, known gaps
- [docs/UX.md](docs/UX.md) — the UX review, the redesign and screenshots of every screen
- [docs/ROADMAP.md](docs/ROADMAP.md) — what to do next, from five investigations
- [docs/MODEL-PLAN.md](docs/MODEL-PLAN.md) — language understanding: measured results and the MacBook plan
- [docs/NLU.md](docs/NLU.md), [docs/LLM-EVAL.md](docs/LLM-EVAL.md) — the command model and the language model evaluation
- [docs/SPEECH.md](docs/SPEECH.md): speech recognition, Android on-device against Moonshine, as measured on the tablet
- [docs/WAKE-WORD.md](docs/WAKE-WORD.md): the wake word and teaching it a voice (accents), as measured on the Mac
- [docs/TESTING.md](docs/TESTING.md) — installing and trying it on the tablet
- [docs/TV.md](docs/TV.md) — the TV's two links: what each can know, the debugging link's command allowlist, setup and failures

Build: `./gradlew test :app:assembleDebug` (JDK 21, Android SDK 36).

The Casambi and Android TV modules are Kotlin ports of Apache-2.0 projects; see `casambi/NOTICE` and `androidtv/NOTICE`.
