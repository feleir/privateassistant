# Status

Everything below compiles into one APK and 203 tests pass. **None of it has run on a real tablet, light or TV.** The tests exercise protocol logic against in-process fakes and published test vectors, which catches encoding mistakes but not wrong assumptions about real devices.

## Modules

| Module | What it is | Tests |
|---|---|---|
| `core` | Device model, home registry, name matching, tools (lights, scenes, TV, timers, time, weather, news), allowlisted HTTP, wake-phrase tokenizer | 11 |
| `assistant` | Rule-based fast path for common commands; tool-calling loop for the language model; evaluation harness | 21 |
| `casambi` | Casambi Bluetooth protocol, Evolution and Classic, pure Kotlin | 98 |
| `androidtv` | Android TV Remote protocol v2: pairing, keys, app launch, state, reconnect | 63 |
| `app` | Launcher, home screen, first-run flow, settings, Bluetooth transport, voice pipeline, LiteRT-LM engine, model downloads | 10 screenshot tests that render every screen |

## What works in principle

- **Launcher**: registers as a home screen; dashboard with clock, weather, lights by room, scenes, TV remote, timers; app drawer for everything else.
- **Lights**: scan for a network, enter its password, then on/off, dimming, colour temperature, colour, groups and scenes, with live state.
- **TV**: discovery on the network, PIN pairing, remote keys, volume, app shortcuts, power and current-app state.
- **Voice**: wake phrase → record until you pause → transcribe → act → speak. Push-to-talk and typed input use the same path.
- **Simple commands without the language model**: lights, scenes, TV, timers, time, weather, news.
- **Language model**: Gemma 4 E2B for everything else, restricted to the same tools.

## Known gaps and risks

Highest risk first.

1. **Casambi against real hardware.** The upstream protocol work is itself reverse-engineered and labelled alpha. Classic support is the least certain part. A wrong network password is detected from the cloud's HTTP status, and what a device does on a bad key is assumed, not known.
2. **TV certificate rejection.** How the Xiaomi box signals "pair again" is inferred. A wrong guess shows up as either endless reconnecting or a false "pair again" message.
3. **TV standby.** Power uses the POWER key as a toggle. If the box drops off Wi-Fi in standby, it cannot be woken from the tablet.
4. **The app's Android layer is untested on a device.** The screens render off-device (see [UX.md](UX.md)), but Bluetooth GATT, the microphone service, audio playback, permissions and location have only been compiled.
5. **Language model download address is unverified.** Hugging Face was unreachable from the build environment. Settings lets you change the address or import the file.
6. **TV app shortcuts are best-effort** deep links from community usage.
7. **Wake phrase accuracy is unmeasured.** Any typed English phrase works without training, but short or common phrases will trigger falsely; a trained model would be more robust.
8. **No barge-in.** The microphone is ignored while the assistant speaks.
8a. **Weather location from the tablet has no town name.** Measured position is deliberately not looked up through Android's place service; the weather shows for "this tablet's location" unless a town is typed.
9. **Language model speed** on the Kompanio 540 is unmeasured.
10. **Voice does not start by itself after a reboot** until the dashboard is on screen; Android forbids starting microphone services from the background. As the home screen this happens anyway.

## Not built

Sensors and switches, routines, per-device rooms and aliases in the UI (the data model supports them), custom wake-word training, FunctionGemma, Matter, multiple tablets.
