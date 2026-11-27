# Private on-device home assistant — investigation and plan

> **Historical.** This is the first investigation and plan (November 2026), kept for the reasoning behind early decisions; much of it has since been
> built, changed or dropped. For the app as it is now, see [README.md](../README.md) and [STATUS.md](STATUS.md).

Status: first implementation written, November 2026. It builds and its unit tests pass, but **nothing has been run on a tablet or against real lights or a real TV yet**. See [STATUS.md](STATUS.md) for what exists and [TESTING.md](TESTING.md) for how to try it.

Decisions since the first draft: Alexa Tablet 11 (8 GB), English, Casambi Evolution **and** Classic, Xiaomi TV Box S 2nd gen, allowlisted internet for weather and news.

Facts marked **[verify]** come from a single source or from memory and still need checking on hardware.

## 1. What we are building

One Android app that turns a wall/desk tablet into the home's control point:

- **Launcher**: replaces the home screen with a dashboard (rooms, lights, scenes, TV remote, clock, weather, app grid).
- **Voice assistant**: wake word → speech-to-text → intent → action → spoken reply, all on the tablet.
- **Device control**: Casambi lights over Bluetooth LE, Xiaomi Mi Box over the local network.
- **Private by construction**: audio, transcripts and the language model never leave the device. Network access is limited to the LAN plus an explicit allowlist (e.g. weather).

## 2. Key findings

### 2.1 The tablet is real Android now, which removes the biggest obstacle

Amazon's October 2026 line is branded **Alexa Tablet**, not Fire, and ships **Android 16 with the Play Store** instead of Fire OS.

| Model | RAM | SoC | Notes |
|---|---|---|---|
| Alexa Tablet 8 | 4 or 8 GB | **[verify]** | ~$230 list |
| Alexa Tablet 11 | 8 GB | MediaTek MT8189 (Kompanio 540) | 90 Hz, up to 128 GB |
| Alexa Tablet 12 Pro | 8 GB | MediaTek Dimensity 8400 | 2.8K 120 Hz, quad speakers |

Consequences:

- A custom launcher is a normal `HOME` activity. On Fire OS this needed fragile ADB hacks that Amazon repeatedly broke; whether Amazon's Alexa launcher can be fully replaced on the new line is **[verify]**, but standard Android allows it.
- Standard BLE, foreground-service and microphone APIs apply, and Google's on-device ML runtimes are supported.
- **SoC matters more than RAM for the language model.** 8 GB is plenty for every model below. The Dimensity 8400 (8× Cortex-A725) is a much stronger chip than the Kompanio 540; if the tablet is not bought yet, the 12 Pro gives the most headroom. The 11 should still be fine for the small-model design in §4.

If the device turns out to be an older Fire OS tablet, the plan still works, but the launcher becomes a workaround (Fire Toolbox / ADB) and Play services are absent.

### 2.2 Casambi: feasible locally, but this is the highest-risk component

Casambi has no official local API. The options:

| Route | Private? | Verdict |
|---|---|---|
| Official Cloud API (REST/WebSocket) | No — every command goes through Casambi's cloud and needs an always-on gateway device plus a developer key that Casambi issues in limited numbers | Rejected |
| **Direct BLE using the reverse-engineered protocol** (`lkempf/casambi-bt`, Apache-2.0) | Yes | **Chosen** |

What the open-source library tells us about a Kotlin port:

- One GATT service (`0000fe4d-…`) and one characteristic carry everything.
- Handshake: ECDH on P-256 → SHA-256 → 16-byte transport key; then authentication with a network key; packets are AES-128 counter-mode encrypted with an AES-CMAC tag. All of this exists in Android's standard crypto APIs. The port is roughly 1,500–2,500 lines.
- Supported: lights, groups, scenes; dimmer, on/off, white, RGB, colour temperature, vertical. State updates arrive as notifications.
- Not supported upstream: **Classic firmware** (Evolution only; separate forks cover Classic), sensors; switches only partially.

Risks to accept:

- The library calls itself alpha quality and was tested on a small network. Several protocol checks are still TODOs upstream.
- A Casambi firmware or protocol update can break it. Protocol versions 10–11 are handled; newer ones only log a warning.
- **Network keys come from Casambi's cloud** using the network password, then are cached **[verify: once at setup vs. periodically]**. So setup needs internet once; daily use does not.
- The tablet needs to be within Bluetooth range of at least one Casambi node, and holds a connection slot on it.
- The network's sharing/security configuration affects whether it works at all — the most common failure reported upstream.

### 2.3 Xiaomi Mi Box: straightforward

The Mi Box is Android TV / Google TV, so it speaks **Android TV Remote protocol v2**: TLS with a self-generated client certificate, one-time PIN pairing on port 6467, protobuf commands on port 6466.

- Gives: all remote keys, power, volume, text entry, launching apps via deep links, and state feedback (power, current app, volume).
- No Kotlin library exists. References to port from: `tronikos/androidtvremote2` (Python, used by Home Assistant), `drosoCode/atvremote` (Go), and AOSP's Java pairing code. Roughly 800–1,200 lines.
- Known issue: some Mi Box models drop off the network in standby and then cannot be woken over IP **[verify on the actual box]**. Mitigations: a keep-network-in-standby setting where present, or HDMI-CEC from the TV.
- ADB over network is a fallback, not the primary route: it needs developer mode and is reported USB-only on some Mi Box S firmware.

### 2.4 Voice and language stack — all open source

| Stage | Recommendation | Alternative |
|---|---|---|
| Wake word | **openWakeWord** (ONNX; custom words trainable from synthetic speech; a Kotlin Android wrapper exists) | sherpa-onnx open-vocabulary keyword spotting (wake phrase set by text, no training) |
| Voice activity detection | Silero VAD (bundled in sherpa-onnx) | — |
| Speech-to-text | **sherpa-onnx** streaming model (Zipformer / Parakeet / Whisper family, chosen per language) | whisper.cpp |
| Intent / reasoning | Two tiers, see §4.2 | — |
| Text-to-speech | **sherpa-onnx** with Piper or Kokoro voices | Android system TTS |

sherpa-onnx covers VAD, keyword spotting, STT and TTS in one Apache-2.0 library with Android bindings, which keeps the native footprint to one dependency.

Language model candidates, all runnable through Google's **LiteRT-LM** runtime (CPU/GPU, function calling with constrained decoding):

| Model | Size | Role |
|---|---|---|
| **FunctionGemma 270M** | ~0.3 GB | Turns a sentence into a tool call. Measured ~125–140 tokens/s on phone CPUs, ~0.3 s to first token. Designed to be fine-tuned on your own tool set. |
| **Gemma 4 E2B** | ~2.6 GB file, ~1.5 GB RAM | General questions, summaries, multi-step requests. ~50 tokens/s on a flagship GPU; expect less on these tablets **[verify]**. |
| Gemma 4 E4B | ~3.7 GB file | Better answers, slower; realistic only on the 12 Pro. |

`llama.cpp` with Qwen/Phi GGUF models is the fallback runtime if LiteRT-LM misbehaves on MediaTek. No MediaTek NPU build of Gemma 4 was found, so plan on CPU/GPU.

## 3. Alternative considered: Home Assistant

Home Assistant already has integrations for both devices (the same two libraries) plus a voice pipeline. It needs a separate always-on server (Pi or mini-PC); the tablet would only be a screen and microphone. That contradicts "runs on the device", so it is not the plan — but it is the **reference implementation** for Phase 0 and a sensible fallback if the Casambi port proves too brittle.

## 4. Architecture

```
┌──────────────────────────── Tablet (one APK) ────────────────────────────┐
│  Launcher UI (Compose)        Voice service (foreground, microphone)      │
│  rooms · scenes · remote      mic → wake word → VAD → STT ──┐             │
│  clock · weather · apps                                     ▼             │
│        │                                    Intent router                 │
│        │                          fast path (rules)  │  SLM (tool calls)  │
│        ▼                                    ▼                             │
│  ┌──────────────────── Home core: device registry + tools ─────────────┐  │
│  │ lights.set · scene.activate · tv.key · tv.launch · timer · weather  │  │
│  └───────┬──────────────────────┬──────────────────────┬──────────────┘  │
│   Casambi driver (BLE)   Android TV driver (TLS)   Info providers        │
└──────────┼──────────────────────┼──────────────────────┼─────────────────┘
      Casambi mesh            Mi Box (LAN)        allowlisted internet
```

### 4.1 Principles

- **One tool layer, two front ends.** Touch UI and voice both call the same typed tools (`lights.set(room, level, colour)`), so everything voice can do is testable without voice.
- **Drivers behind capability interfaces** (`Switchable`, `Dimmable`, `ColorTemp`, `MediaRemote`). Adding Matter, Hue or a second TV later means adding a driver, not changing the assistant.
- **State is observed, not assumed.** Both protocols push state; the UI reflects what the devices report.

### 4.2 Two-tier intent handling

A small model alone is too slow and too unreliable to sit in front of a light switch.

1. **Fast path (no LLM).** Pattern and fuzzy matching against the live device, room and scene names. "Turn off the kitchen", "TV volume down", "dim the living room to 30" resolve in milliseconds, deterministically.
2. **SLM path.** Anything the fast path cannot resolve goes to the model with the tool list and a compact home state. Output is constrained to valid tool calls, validated against the registry, then executed. Start with Gemma 4 E2B alone; add fine-tuned FunctionGemma as a faster first hop only if measured latency demands it.

Target: under 1 s from end of speech to action on the fast path; 2–4 s on the SLM path.

Guardrails: the model can only call registered tools; arguments are validated; nothing destructive is exposed. General-knowledge answers from a 2B model can be wrong, so replies that are not grounded in a tool result are presented as best-effort.

### 4.3 Always-on realities

- The voice pipeline runs as a foreground service with the microphone type, with battery optimisation disabled, restarted on boot.
- Amazon's own hands-free Alexa must be turned off, or two assistants fight over the microphone **[verify it can be disabled]**.
- The model is loaded on demand and released after idle; wake word + VAD + STT stay resident (a few hundred MB).
- A tablet on permanent charge degrades its battery. Use a charge limiter if the device offers one, otherwise a smart plug cycling 40–80 %.
- Tablet microphones are near-field. Expect good wake-word pickup at 2–3 m in a quiet room, worse with the TV on. Echo cancellation is needed so the assistant does not hear itself.

## 5. What was built

The plan's phases 1–5 were implemented in one pass; hardware validation (the old Phase 0) now comes next. Module layout, test coverage and known gaps are in [STATUS.md](STATUS.md); the on-device test procedure is in [TESTING.md](TESTING.md).

Changes from the original design:

- Wake word uses sherpa-onnx open-vocabulary keyword spotting instead of openWakeWord: one speech library, and the phrase is chosen from a list without training a model.
- Speech recognition is Moonshine Base (English), run after voice-activity detection finds the end of the sentence.
- The language model is Gemma 4 E2B with LiteRT-LM's native tool calling. FunctionGemma is not used yet.
- Classic Casambi firmware is supported alongside Evolution, ported from the `casambi-bt-revamped` fork.
- Casambi's cloud is contacted only when a network is added (to fetch keys), not on every connection.

## 6. Next steps

1. Install on the tablet and walk through [TESTING.md](TESTING.md).
2. Fix what real hardware reveals — expect most issues in Casambi authentication and TV certificate handling.
3. Measure latency and wake-word accuracy; decide whether FunctionGemma or a custom wake word is needed.
4. Harden: week-long soak test, battery charge limiting, kiosk behaviour.

## 7. Sources

- Alexa Tablet line: https://9to5google.com/2026/10/08/amazon-alexa-tablets-2026-play-store-support/ · https://9to5google.com/2026/11/18/amazon-alexa-tablet-8-review/
- Casambi BLE: https://github.com/lkempf/casambi-bt · https://github.com/lkempf/casambi-bt-hass · Classic fork https://github.com/hellqvio86/casambi-classic-ble
- Casambi official API: https://developer.casambi.com/ · https://developer.casambi.com/faq
- Android TV Remote v2: https://github.com/tronikos/androidtvremote2 · https://github.com/drosoCode/atvremote · https://www.home-assistant.io/integrations/androidtv
- Speech: https://k2-fsa.github.io/sherpa/onnx/kws · https://github.com/Re-MENTIA/openwakeword-android-kt
- Models: https://ai.google.dev/gemma/docs/functiongemma/model_card · https://developers.google.com/edge/litert-lm/models/gemma-4 · https://developers.googleblog.com/en/blazing-fast-on-device-genai-with-litert-lm/
- Dimensity 8400: https://www.mediatek.com/products/smartphones/mediatek-dimensity-8400
