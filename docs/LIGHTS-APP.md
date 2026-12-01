# Casambi Lights — Android Phone Companion (`:lights`)

A lightweight, standalone Android phone app (`dev.privateassistant.lights`) for fast local control of Casambi Bluetooth
LE lights — built directly on the project's `:casambi` protocol module, with **no voice models, no LLMs, and no GPL
dependencies** (~21 MB release APK, Apache-2.0).

## Why it was created

The official Casambi Android app has **no home-screen widget**, **no Quick Settings shade tiles**, and **no Android
Device Controls** integration. Turning on a single room light from a phone means unlocking, finding the app, waiting
for it to connect, navigating to the network, and tapping the light.

Because PrivateAssistant already implements a clean, local-only Casambi BLE client (`:casambi`), packaging that
protocol into a tiny phone-first companion gives every household member one-tap light control straight from the phone's
home screen, Quick Settings shade, or lock-screen Device Controls — without carrying the tablet app's 400+ MB of
speech and language models.

## Features

- **Compact Material You tile grid:** 2-column rounded-rectangle tiles for rooms and individual lights (Google Home
  style) with a live brightness fill bar, one-tap toggle, and a dimmer bottom sheet (`25% / 50% / 75% / 100%` presets +
  brightness slider + Kelvin warmth gradient slider for tunable-white fixtures).
- **Adaptive home-screen widget (`Casambi Lights`):**
  - **1 launcher row** (default): 3 crisp tiles in a single row (no header).
  - **2 launcher rows:** 6 tiles in 2 rows of 3.
  - **3+ launcher rows:** network header + **All off** button + up to 6 tiles.
  - Pin any combination of rooms, individual lights, or scenes under **Menu → Widget favourites**.
  - Optimistic visual toggle on tap (reverts with a toast only if BLE fails).
- **Quick Settings tiles (swipe-down shade):**
  - **8 configurable light tiles** (`Light 1`–`Light 8`), each assignable to any room, individual light, or scene.
  - **Add-then-configure:** drag any tile into the Quick Settings shade, tap it to pick its light, or long-press later
    to reassign.
  - **10 distinct monochrome icons** (bulb, living room, kitchen, bedroom, lamp, TV, office, bath, hall, scene) with
    automatic name matching and manual override so tiles are recognisable even in compact 1×1 shade layouts.
  - Dedicated **All lights off** one-tap tile and **Lights** summary tile.
- **Android Device Controls (`ControlsProviderService`):** registers rooms, lights, scenes, and All Off in Android's
  native Home/Device Controls panel.
- **On-demand fast-reconnect BLE:**
  - Unlike a wall-mounted tablet that stays connected 24/7, the phone connects only while the app is open, Device
    Controls are streaming, or a widget / Quick Settings command is running.
  - **Direct fast-reconnect:** caches the last reachable Casambi gateway address (`lastGatewayAddress`) and tries a
    direct BLE connect first (skipping the 2.5–3 s discovery scan), falling back to a brief scan + signal-ranked node
    picker only if that node is unreachable.
  - **90-second idle auto-disconnect:** keeps back-to-back adjustments instant while still releasing the Casambi mesh
    gateway and saving phone battery once you put the phone away.
- **Private & offline after one-time setup:**
  - Internet (`api.casambi.com`) is used **once** during network pairing to fetch the household's network configuration
    and keys; all daily control runs locally over Bluetooth LE.
  - `BLUETOOTH_SCAN` uses `neverForLocation` — location permission is never requested.
  - `android:allowBackup="false"` with explicit backup exclusion rules (`backup_rules.xml`, `data_extraction_rules.xml`)
    so Casambi network keys never leave the phone.

## Download, build and install

**Requirements:** Android 13 or later (`minSdk = 33`) with Bluetooth LE.

**Prebuilt APK:** download `privateassistant-lights-v*.apk` (and its `.sha256`) from
[GitHub Releases](https://github.com/feleir/privateassistant/releases/latest) and open it on your phone (enable
*Install unknown apps* if prompted).

**Build from source:**

```sh
export ANDROID_HOME=~/Library/Android/sdk
./gradlew :lights:assembleDebug
adb install -r lights/build/outputs/apk/debug/lights-debug.apk
```

For a release build (signed with your release keystore when `PA_KEYSTORE_*` is configured, or the debug keystore
otherwise):

```sh
./gradlew :lights:assembleRelease
```

Run `:lights` unit and Robolectric UI/widget tests:

```sh
./gradlew :lights:test
```

## First-time setup

1. Open **Lights** and grant **Nearby devices** (Bluetooth) permission.
2. Tap **Scan for networks**, pick your Casambi network, and enter its network password once.
3. Optional:
   - Long-press your home screen → **Widgets** → **Casambi Lights** (choose favourites via **Menu → Widget favourites**).
   - Swipe down twice → tap the pencil (**Edit**) → drag **Light 1–8** and/or **All lights off** into your Quick
     Settings shade, then tap any unassigned tile to bind it to a room, light, or scene and pick its icon.
   - Open Android **Device Controls** → **Add app** → **Lights**.
