# Light providers

Casambi is the only light system today. This page has two parts:

- **[§1, adding a provider today](#1-adding-a-provider-today)**: how a new system (Hue, Shelly, Home Assistant, …)
  is added with the code as it is. There is no provider registry yet, so Casambi is wired into `AppGraph` and a few
  screens by name, and the guide lists those places.
- **§2 onwards, a design proposal that is not built**: a provider registry, so that a new system is "implement one
  interface, register it in one place", and **several Casambi networks** (for households with more than one). The user would pick
  their systems in the first-run flow and in Settings.

## 1. Adding a provider today

### How a driver fits in

```mermaid
flowchart LR
    Sys["Light system<br/>bridge, mesh or hub"] <--> Client["Protocol client<br/>own JVM module, e.g. casambi/"]
    Client <--> Driver["Driver: DeviceDriver<br/>app/.../drivers/"]
    Driver -- "devices and status<br/>as StateFlows" --> Home["core Home<br/>merges drivers,<br/>applies custom rooms"]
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
  stable, lower-case id (`hue`, `shelly`). Custom rooms, aliases, hidden lights and routines are keyed by device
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
  through `Assistant.systemPrompt`, and the command model's slots are matched to them by `EntityResolver`.

### A minimal driver

`core/src/test/kotlin/dev/privateassistant/core/ExampleLightDriverTest.kt` is a complete skeleton driver,
`ExampleLightDriver`, over a stand-in for the system's own client (`ExampleBridge`, which belongs in its own JVM
module). Copy it as the starting point. It shows the reconnect loop with backoff, how a bridge's lights and scenes
become `Device`s, and how each `Command` maps to a bridge call, with the failures as speakable sentences. The test
drives it through `Home`, `LightsTool` and `SceneTool` exactly as voice and the touch UI do: "office to 40 percent"
reaches the bridge as `setBrightness("7", 40)`, a pushed change shows in `Home.devices`, and a command while
disconnected fails with a speakable message. `./gradlew :core:test` runs it, so it always matches the interfaces.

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
   `forget()`, `reconnect()`). No I/O in the constructor: `AppGraph` builds every driver at start.
3. **Store secrets in the driver store, not in settings.** `AppGraph` has `driverStore`, a `FileKeyValueStore` over
   `files/drivers/` with crash-safe writes. Namespace your keys (`hue/<bridge id>/app-key`), as Casambi uses
   `casambi/<network uuid>/…`. Put only non-secret pairing data (an address, a display name) in `AppSettings`
   (`app/.../data/Settings.kt`), as new fields with defaults, so older settings files still load. The app is excluded
   from backups and device transfer, so neither leaves the tablet.
4. **Register it in `AppGraph`** (`app/src/main/kotlin/dev/privateassistant/app/AppGraph.kt`): construct it next to
   `casambi`, and in `init` call `home.addDriver(yourDriver)` and `yourDriver.start()` beside the Casambi lines.
5. **Keep the network policy.** Local only by default: talk to the device on the LAN. If setup needs the vendor's
   cloud, give the client one fixed host (as `CasambiHttp`) or an `AllowlistHttp` limited to that host, use it only
   when needed, and add the host to the Privacy page's list (`ui/SettingsTechnical.kt`, `PrivacyPage`) and to the
   welcome screen's list of what uses the internet (`R.string.onboarding_internet_casambi` is Casambi's line).
6. **Setup UI.** Write a composable like `LightsSetup` (`ui/Setup.kt`): explain, ask for permissions with
   `rememberPermissionRequest`, search or ask for an address, take a password, PIN or link-button press, show plain
   errors. Show it in the first-run "Lights" step (`ui/Onboarding.kt`, where `LIGHTS` is done only when
   `casambiAddress != null`: extend that) and in Settings → Lights (`ui/SettingsScreen.kt`). Put "Remove" behind
   `PinConfirmButton`, as Casambi's.
7. **Health, Home and diagnostics.** `ui/Health.kt` builds one "Lights" row from Casambi's status and error;
   `ui/HomeScreen.kt` and `ui/HomeLayouts.kt` use Casambi's found networks for the empty state
   (`LightsSetupPrompt`); `diag/DiagnosticsReport.kt` has a `lights (casambi)` line and a `secrets` list that the
   redactor removes. Add your driver to each, and add every name, address or bridge id it knows to `secrets`.
8. **Small Casambi-only spots.** `AppGraph.act` clears the remembered scene only for `casambi:` ids; add your prefix.
   Wall-switch routines read `graph.casambi.switchPresses`, and `RoutineTrigger.WallSwitch` has a Casambi unit id; a
   provider with buttons needs the `ButtonEvent` change in §5 first.
9. **Test.** The driver against a fake client (no Android types needed if the driver takes the client as a
   parameter, as the skeleton does); `Home` plus the tools with it (see `ExampleLightDriverTest`); the assistant with
   your devices through a `FakeDriver` (`assistant/src/test/.../Fakes.kt`), including two lights with the same name
   in different systems (`EntityResolver` takes the first match today). Run `./gradlew test`; the screenshots should
   not change unless the UI did. On the tablet, install by hand; never `connectedAndroidTest`.
10. **Document it.** A short page in `docs/` for the protocol, its failure modes and what it sends where (like
    [TV.md](TV.md)), a line here, and the hosts in the README's privacy table.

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
- [ ] Hosts it reaches listed on the Privacy page and the welcome screen; local only unless setup needs the cloud
- [ ] `AppGraph.act` scene-memory prefix
- [ ] Unit tests; `./gradlew test` passes; nothing in `nlu/` or `finetune/` changed (no retraining needed)
- [ ] Docs page; this page updated

### Already provider-neutral

| Piece | Where | Why it is already fine |
|---|---|---|
| `Device`, `DeviceKind`, `Capability`, `Command`, `DeviceState` | `core/.../Model.kt` | No Casambi types. Capabilities are set per device (`ON_OFF`, `DIM`, `COLOR_TEMP`, `COLOR`, `ACTIVATE`). |
| `DeviceDriver` | `core/.../Home.kt` | `id`, `devices`, `status`, `execute`. Any system fits. |
| `Home` | `core/.../Home.kt` | Merges every driver's devices and applies `HomeConfig` (`applyTo`: rooms, hidden). Sends a command to the driver whose `id + ":"` starts the device id. |
| `HomeConfig` rooms, aliases, hidden, icons | `core/.../Model.kt` | Keyed by **device id** and room **name**, so a room can mix systems already. |
| Tools (`LightsTool`, `SceneTool`, `StatusTool`) | `core/.../HomeTools.kt` | Work only through `Home`, `EntityResolver` and `Capability`. |
| `EntityResolver`, assistant, command model | `core/.../EntityResolver.kt`, `assistant/` | Match by device name, room and alias; the command model outputs text slots that the resolver maps to devices. No provider ids. |
| Room cards | `app/.../ui/Rooms.kt` (`Room.targets`) | A room uses its group only when the group is exactly the room's lights; otherwise one command per light. Mixed rooms work. |
| "All lights off" and undo | `AppGraph.allOff()`, `restore()` | Iterate over all `LIGHT` devices. |
| Touch commands from the cards | `AppGraph.sendToLights` | Clears the remembered scene for any light, not only Casambi's. |
| Routine steps | `core/.../Routines.kt` (`RoutineSteps`) | Tool calls by name, not by device id. |

### Where Casambi is hard-wired

| Concern | Location | What is assumed |
|---|---|---|
| Persisted pairing | `app/.../data/Settings.kt` | One network: `casambiAddress`, `casambiName`. |
| Construction | `AppGraph.casambi` | One `CasambiController` field, used by the UI directly. |
| Registration | `AppGraph` `init` | `home.addDriver(casambi)`; `casambi.start()`. There is no `Home.removeDriver`. |
| Scene memory | `AppGraph.act` | `deviceId.startsWith("casambi:")` clears the active scene for a touch command sent through `act`. |
| Driver id | `drivers/CasambiController.kt` | `id = "casambi"`, so device ids are `casambi:unit:N`, `casambi:group:N`, `casambi:scene:N`. |
| Reads and writes settings | `CasambiController` | Reads `settings.casambiAddress` and writes it on setup and forget. |
| One BLE scanner per controller | `CasambiController` (`ScanStartLimiter`) | The scan callback and limiter belong to the controller. Android's limit of 5 scan starts in 30 s is **per app**, so two controllers would starve each other. |
| One network per client | `casambi/.../CasambiClient.kt` (`setup`, `install`) | `install()` refuses to switch networks while connected, so each network needs its own client. Key storage is already per network (`casambi/<uuid>/…`, `NetworkRepository`), so keys need no migration. |
| Groups become rooms | `CasambiController` | A light's room is its first group; a group device's `room` is its own name. |
| Scenes | `CasambiController` | Scenes apply to the whole network, have no room, and Casambi does not report which one is active. |
| Switch events | `drivers/CasambiSupport.kt` (`SwitchPress`), `CasambiController.switchPresses` | `SwitchPress(unitId: Int, …)`, with no network identity. |
| Routine trigger | `core/.../Routines.kt` | `WallSwitch(unitId: Int, unitName, button, action)`, with no source system. The action names are Casambi's. |
| Routines wiring | `app/.../routines/RoutinesFeature.kt` | Collects `graph.casambi.switchPresses` and waits for `graph.casambi.status`. |
| Setup screen | `ui/Setup.kt` (`LightsSetup`) | A Casambi-only UI: BLE permission, scan, choose, password. |
| First-run flow | `ui/Onboarding.kt` | The "Lights" step is done when `casambiAddress != null`; the welcome screen lists "Casambi, once, to fetch your lights' keys". |
| Settings | `ui/SettingsScreen.kt`; `ui/SettingsTechnical.kt` | The Lights page is `LightsSetup`; the privacy list hard-codes `api.casambi.com`. |
| Health | `ui/Health.kt` | One "Lights" row built from `graph.casambi` status, error and BLE permission. |
| Home | `ui/HomeScreen.kt`, `ui/HomeLayouts.kt` | The empty state uses `graph.casambi.found` and the text "Casambi networks". |
| Diagnostics | `diag/DiagnosticsReport.kt` | One "lights (casambi)" line; secrets come from `casambiName` and `casambiAddress`. |
| Wording | `RoutinesScreen.kt`, `Rooms.kt`, `RoomEditor.kt` | "Casambi app", "Casambi group" (text only). |
| Eval fixtures | `assistant/.../eval/SampleHome.kt` | `casambi:*` ids. These are harmless and stay as they are. |

---

## 2. Proposed abstraction (not built)

Two levels:

- A **provider**: a kind of system, such as Casambi or Hue. It is stateless metadata plus factories.
- A **light system**: one configured instance, such as "Downstairs" (Casambi) or "Upstairs" (Casambi). It is a `DeviceDriver` with a few extras.

The contract lives in `core` (`dev.privateassistant.core.lights`) as pure Kotlin, so a provider in its own JVM module (for example a future `hue`) can be tested off-device. Android specifics (BLE, permissions, multicast lock) are reached through `ProviderEnv`, which `app` implements.

```kotlin
/** A kind of light system. One object per provider; register it in LightProviders.all. */
interface LightProvider {
    /** Stable, `[a-z0-9]+`, never changes: "casambi", "hue". Prefix of every instance id. */
    val id: String
    /** Plain name shown to people: "Casambi", "Philips Hue". */
    val displayName: String
    /** One sentence for the chooser: "Lights you set up in the Casambi app. Bluetooth." */
    val description: String
    /** Key into the app's icon set ("bluetooth", "bridge", …); never a brand logo. */
    val icon: String
    /** How the tablet reaches it. Drives the privacy text and which radios setup checks. */
    val transports: Set<Transport>            // BLUETOOTH, LAN, CLOUD
    /** Internet use, if any. Null means local only. Shown on Welcome and Privacy, enforced by env.http. */
    val cloud: CloudUse?
    /** Android runtime permissions setup and use need, e.g. BLUETOOTH_SCAN/CONNECT. */
    val permissions: List<String>
    /** What its systems can do beyond per-device capabilities. */
    val features: Set<LightFeature>           // GROUPS, SCENES, BUTTON_EVENTS, ROOMS_FROM_SYSTEM, ACTIVE_SCENE
    /** False for a provider that can exist only once (e.g. a single local hub). */
    val allowsMultiple: Boolean get() = true
    /** Version of this provider's [LightSystemConfig.data] layout. */
    val configVersion: Int

    /** A fresh setup conversation. [existing] lets it hide networks already added. */
    fun startSetup(env: ProviderEnv, existing: List<LightSystemConfig>): SetupFlow
    /** Builds the running system from saved config. Must not do I/O here; [LightSystem.start] does. */
    fun create(env: ProviderEnv, config: LightSystemConfig): LightSystem
    /** Upgrades config saved by an older app version. Default: unchanged. */
    fun migrate(config: LightSystemConfig): LightSystemConfig = config
}

data class CloudUse(val hosts: Set<String>, val `when`: CloudWhen, val plainText: String)
enum class CloudWhen { SETUP_ONLY, ALWAYS }

/** One configured instance. Its [id] is its instanceId and the prefix of its device ids. */
interface LightSystem : DeviceDriver {
    val config: LightSystemConfig
    /** Plain-language problem for Health ("Bluetooth is turned off"), or null. */
    val problem: StateFlow<String?>
    /** Wall-switch/button events; empty for systems without BUTTON_EVENTS. */
    val buttonEvents: Flow<ButtonEvent> get() = emptyFlow()
    fun start()
    fun reconnect()
    suspend fun stop()
    /** Forget keys/tokens held for this instance (not the shared settings entry). */
    suspend fun remove()
    /** One line for the diagnostics report, without names or addresses. */
    fun diagnostics(): String
    /** Strings the diagnostics redactor must remove (network names, addresses, bridge ids). */
    fun secrets(): List<String>
}

/** Persisted in AppSettings.lightSystems. No secrets: keys/tokens go to env.secrets. */
@Serializable
data class LightSystemConfig(
    val instanceId: String,        // "casambi" (migrated), "casambi-3f2a", "hue-8c1d"
    val providerId: String,        // "casambi"
    val name: String,              // "Downstairs"; editable
    val version: Int,              // provider.configVersion when written
    val data: JsonObject,          // opaque to the app, e.g. {"address":"AA:…"}
    val enabled: Boolean = true,
    /** Stable native identity (Casambi network uuid, Hue bridge id) so re-adding reuses instanceId. */
    val nativeKey: String,
)

/** Provider-neutral button event; replaces SwitchPress outside the Casambi driver. */
data class ButtonEvent(
    val systemId: String,          // instanceId
    val deviceKey: String,         // "12" for Casambi unit 12, a uuid for Hue
    val deviceName: String,
    val button: Int,
    val action: String,            // press | release | hold | release_after_hold | input
    val atMillis: Long,
)
```

### What the app gives providers

```kotlin
interface ProviderEnv {
    val scope: CoroutineScope
    /** Key/value store namespaced to the provider ("casambi/…" stays as it is today). */
    val secrets: SecretStore
    /** HTTPS limited to provider.cloud.hosts; refuses everything else, and refuses after setup when SETUP_ONLY. */
    fun cloudHttp(): HttpFetcher
    /** LAN-only access: private/link-local addresses only, optional certificate pinning, mDNS, UDP broadcast. */
    val lan: LanAccess
    /** Shared BLE: one app-wide scanner with fan-out and one limiter, plus a GATT transport per caller. */
    val ble: BleAccess
    fun hasPermissions(perms: List<String>): Boolean
    fun log(tag: String, message: String)
}
```

This puts the network policy into code. `cloudHttp()` builds an `AllowlistHttp` over `cloud.hosts`, so Casambi's `CasambiHttp` seam (`casambi/.../Http.kt`) gets an adapter and no other change. `LanAccess` refuses public addresses, so a "local" provider cannot quietly reach the internet.

### Setup as a small state machine

The generic wizard renders steps. Providers never draw UI.

```kotlin
interface SetupFlow {
    val step: StateFlow<SetupStep>
    fun choose(optionId: String)
    fun submit(text: String)
    fun retry()
    fun cancel()
}

sealed interface SetupStep {
    data class Explain(val text: String) : SetupStep                       // "The tablet talks to your lights over Bluetooth…"
    data class NeedPermission(val permissions: List<String>, val why: String) : SetupStep
    data class NeedRadio(val radio: Radio, val why: String) : SetupStep   // BLUETOOTH or WIFI is off
    /** Still searching while options keep arriving; the user may choose at any time. */
    data class Search(val prompt: String, val options: List<Option>, val searching: Boolean,
                      val manualEntry: TextField? = null) : SetupStep
    data class AskText(val prompt: String, val field: TextField) : SetupStep  // password, PIN, token, address
    data class PressButton(val instruction: String, val secondsLeft: Int) : SetupStep // Hue link button, Nanoleaf hold
    data class Working(val message: String) : SetupStep
    data class Failed(val message: String, val canRetry: Boolean) : SetupStep
    data class Done(val config: LightSystemConfig) : SetupStep
}
data class Option(val id: String, val label: String, val detail: String? = null)
data class TextField(val label: String, val kind: TextKind, val minLength: Int = 1) // PASSWORD, PIN, CODE, ADDRESS, TOKEN
```

The flows for each provider:

| Provider | Steps |
|---|---|
| Casambi | Explain → NeedPermission(BLE) → NeedRadio? → Search("Casambi lights nearby", options = `FoundNetwork.label`) → AskText(PASSWORD "Network password (from the Casambi app)") → Working("Fetching the keys from Casambi…") → Done |
| Hue | Explain → Search(bridges via mDNS `_hue._tcp`, manual address) → PressButton("Press the round button on the bridge", 30 s, polling) → Done |
| WiZ / LIFX | Explain → Search(UDP broadcast) → Done (adds every bulb found) |
| Home Assistant | AskText(ADDRESS) → AskText(TOKEN) → Done |

When the wizard receives `Done`, it saves the config, then `LightSystems.add(config)` creates the system, registers it with `Home` and starts it.

### Registry and runtime

```kotlin
// app/.../lights/LightProviders.kt — the one place a provider is added.
object LightProviders {
    val all: List<LightProvider> = listOf(CasambiProvider)
    fun byId(id: String) = all.firstOrNull { it.id == id }
}

// app/.../lights/LightSystems.kt — replaces graph.casambi everywhere.
class LightSystems(env: ProviderEnv, settings: SettingsStore, home: Home) {
    val systems: StateFlow<List<LightSystem>>
    val buttonEvents: Flow<ButtonEvent>          // merged across systems
    val overallStatus: StateFlow<DriverStatus>   // worst of all systems
    fun add(config: LightSystemConfig)
    suspend fun remove(instanceId: String)       // stop, remove(), Home.removeDriver, drop config
    fun rename(instanceId: String, name: String)
}
```

`Home` gets `removeDriver(id)`. Its dispatch changes from `startsWith(id + ":")` to `deviceId.substringBefore(':') == id`, which is exact and safe with ids like `casambi-3f2a`.

### Casambi with minimal change

- `CasambiProvider` (new, about 80 lines in `app/drivers/`) holds the metadata, the setup flow and `create()`.
- `CasambiController` becomes the `LightSystem`. The constructor takes `config: LightSystemConfig` and `env` instead of `SettingsStore`. `id = config.instanceId`. `start()` reads `config.data["address"]`; `setup()` moves into `CasambiSetupFlow`; `forget()` becomes `remove()` and no longer touches settings. Model mapping and `execute` stay as they are.
- Scanning moves into an app-wide `BleScanHub` (used by `env.ble`). It owns the only LE scan and the only `ScanStartLimiter`, and gives each subscriber the scan results it filters for. Both Casambi instances and the setup flow subscribe with the Casambi manufacturer filter.
- `switchPresses` maps to `ButtonEvent(systemId = id, deviceKey = unitId.toString(), …)`.
- `casambi` module: no change.

### Multiple instances (two Casambi networks)

| Question | Answer |
|---|---|
| Ids | The network migrated from today's settings keeps `instanceId = "casambi"`, so `casambi:unit:N` stays valid and every room, alias, `hiddenOnHome` entry and routine keyed by it survives. Networks added later get `casambi-<first 4 hex of network uuid>` (with a longer suffix on a collision). |
| Re-adding the same network | `nativeKey` is the network uuid. On remove, `AppSettings.retiredInstanceIds[nativeKey] = instanceId` is kept, so adding the same network again gets the same id back, and its rooms and routines come back too. |
| Radio | One `CasambiClient` and one `AndroidBleTransport` per network means two GATT links at once. Android allows several, but the tablet's real limit is **[verify on device]**. Each link takes a connection slot on a node of its own network only. |
| Scanning | One shared scan (above). Each instance picks the nodes of its own network from it (`CasambiNodePicker.networkAddresses`). Setup hides nodes that already belong to an added network. |
| Store | Already per network (`casambi/<uuid>/…`). |
| Same names in both networks | See §5. |

### Capabilities mapping

| Feature | Model today | Needed |
|---|---|---|
| on/off, dim, colour temperature, colour | `Capability` per device | Nothing. |
| Colour temperature range | `Device.colorTempRangeK` | Nothing. |
| Groups | `LIGHT_GROUP` + `memberIds` | Nothing. A Hue `grouped_light` maps here. |
| Rooms from the system | `Device.room` | Nothing. Hue rooms, Casambi groups and HA areas fill it; `HomeConfig.rooms` overrides it. |
| Scenes | `SCENE` + `ACTIVATE` | Scenes from Hue and HA belong to a room. Set `Device.room` on scenes and let the resolver prefer the named room or the default room (§5). |
| Active scene | App-side guess (`AppGraph.act`) | Systems with `ACTIVE_SCENE` report it in `DeviceState.on` of the scene device. Otherwise keep the guess, cleared by a change to any light device, not only `casambi:` ones. |
| Buttons | Casambi only | `ButtonEvent`. Hue (dimmer switch, tap dial), Shelly (inputs) and HA (events) can feed it. |
| Transitions, effects | None | Out of scope. |

### Health and status

- `LightSystem.status` + `problem` + `provider.permissions` drive the rows.
- The Status page shows one row per system ("Downstairs · Casambi · 12 lights connected").
- The Home fault line keeps a single "Lights" summary: the worst system wins, and "Lights unreachable" appears only when **all** systems are down. Today's `linkDown` logic (`HomeScreen.kt`) applies per system.
- Diagnostics: one line per system (`instanceId: diagnostics()`). Secrets are the union of `secrets()`.

### Removal

`LightSystems.remove(id)` stops the system, calls `remove()` (which deletes keys or tokens), unregisters it from `Home`, drops its config and records `retiredInstanceIds`. `HomeConfig` entries for its devices stay (they are harmless, and come back to life on re-add). Routines whose triggers point at the removed system are shown as "Switch no longer available".

---
---

## 3. First run and Settings

These keep today's style: one thing per screen, 56 dp targets, plain words.

### First-run "Lights" step

With **one** provider registered (today), there is no chooser and the step looks as it does now, plus "Add another network":

```
Step 1 of 5 · Lights
Find your lights
The tablet talks to your lights directly over Bluetooth. The internet is used once, to fetch the network's keys from Casambi.

Found 3 Casambi lights nearby. Choose one and enter its network's password.
( Casambi network · strong signal · 4F1A )  ( Casambi network · weak signal · 09C2 )
[ Network password (from the Casambi app) ________ ]   [ Add network ]
                                                        [Back]   [Skip for now]
```

After a network is added:

```
✓ Downstairs · Connected · 12 lights
[ Add another Casambi network ]
                                                        [Back]   [Next]
```

With **two or more** providers registered, a chooser comes first:

```
Step 1 of 5 · Lights
Which lights do you have?
Choose all that apply. You can add more later in Settings.

[✓] Casambi        Lights set up in the Casambi app. Bluetooth.
[ ] Philips Hue    A Hue Bridge on your Wi-Fi. No internet needed.
[ ] None of these
                                                        [Back]   [Continue]
```

Then one sub-screen per chosen provider ("Lights · Casambi (1 of 2)"), each rendered from its `SetupFlow`. The step counts as done when at least one system is added. "Skip for now" works as it does today.

How each step type is drawn:

| Step | Rendered as |
|---|---|
| `NeedPermission` | Existing `rememberPermissionRequest` + `BigButton("Allow Bluetooth to find lights")` / `PermissionBlocked` |
| `NeedRadio` | `Problem(...)` + `BigButton("Open Bluetooth settings")` |
| `Search` | Status line + `ChoiceChip` per option + "Search again"; optional "Enter its address instead" |
| `AskText` | `OutlinedTextField` (masked for PASSWORD/TOKEN) + `BigButton` |
| `PressButton` | Large instruction + countdown "Waiting for the button… 24 s" + Cancel |
| `Working` | Text + indeterminate `LinearProgressIndicator` |
| `Failed` | `Problem(message)` + "Try again" |

### Settings → Lights

```
Lights

Downstairs                         Casambi · Bluetooth
Connected · 12 lights                         [ Open ]

Upstairs                           Casambi · Bluetooth
Connecting…                                   [ Open ]

[ + Add lights ]
Rooms are edited under Rooms and can mix lights from any system.
```

"Open" shows today's connected view for that one system: status, "No signal from: …", Reconnect, Rename, and "Remove this network", which stays behind the PIN as today. "+ Add lights" opens the chooser when several providers exist; otherwise it goes straight to the Casambi flow.

Privacy page and Welcome: the lines come from `provider.cloud` of **added** systems (and from all providers on Welcome). This replaces the hard-coded lines in `SettingsTechnical.kt` and `Onboarding.kt`.

---

## 4. Candidate next providers

Checked on 24 November 2026 by web search; not re-checked since. Items marked **[unverified]** come from community sources only.

| Provider | Local or cloud | Auth / pairing | Kotlin/JVM feasibility | Licence / terms | Effort | Privacy fit |
|---|---|---|---|---|---|---|
| **Philips Hue** (bridge, CLIP API v2) | Local: HTTPS to the bridge on the LAN (self-signed certificate; firmware dropped plain HTTP). Discover by mDNS; avoid the cloud discovery endpoint. | Press the link button, then register (≈30 s window); the app key goes in the `hue-application-key` header and does not expire. | Easy: JSON over HTTPS plus the `/eventstream/clip/v2` server-sent events for live state and button presses. | Hue developer terms (updated 4 September 2025) apply: register as a Hue developer; "Hue" in plain text only, no logos. Whether control needs the "Developer Purpose" registration is **[unverified]**. | 3–5 days | Excellent |
| **Matter** | Local (Wi-Fi or Thread). Two routes: (a) Google Home APIs, which need a Google account, a home in the Google Home app, Play services, OAuth consent and a Google hub for Matter control; (b) own controller from `connectedhomeip` (Android CHIPTool libraries / Kotlin controller example, Apache-2.0). | Setup code / QR + BLE commissioning; Thread devices also need a border router. | (a) SDK in beta, Google dependence. (b) Native libraries, fabric and certificate management, large. | (a) Google terms. (b) Apache-2.0. | (a) 5–8 days, (b) 15–25 days | (a) poor, (b) good |
| **Zigbee via a bridge** (Zigbee2MQTT) | Local; needs a separate always-on box with a Zigbee stick. | MQTT user/password, or the frontend `auth_token` on its WebSocket `/api` (format **[unverified]**, not official). | MQTT client (Eclipse Paho, EPL/EDL) or WebSocket JSON. | Z2M is GPL-3.0; we only talk to it over the network. | 3–4 days | Good, but not "on this tablet" |
| **IKEA Dirigera** | Local REST on port 8443 + WebSocket (self-signed certificate), **unofficial** (reverse-engineered). It has also been a Matter bridge since 2024. | Press the hub's action button during token exchange. | Easy (JSON/HTTPS). | No official API; may break with firmware. Button events through the API are **[unverified]**. | 3–4 days | Good |
| **WiZ** | Local UDP JSON on port 38899 (`getPilot`/`setPilot`), broadcast discovery. | None. | Trivial. | Unofficial protocol; local control may need enabling in the WiZ app **[unverified]**. | 2 days | Good (no auth on the LAN) |
| **LIFX** | Local UDP binary on port 56700, broadcast `GetService`; documented publicly by LIFX. | None. | Easy (small binary codec; Rust `lifx-core` and Go `lifxlan` as references). | Public docs; no terms found. | 2–3 days | Good |
| **Tuya / Smart Life** | LAN at runtime, but the per-device `local_key` comes from Tuya's cloud developer platform; protocols 3.1–3.5 (3.5 uses AES-GCM). | Cloud developer account; the key changes on re-pairing. | Feasible, fiddly. | Users report that the IoT platform trial lasts about a month and must be renewed **[unverified]**. | 5–8 days | Poor; skip |
| **Nanoleaf** | Local REST (OpenAPI) on port 16021, mDNS. | Hold the power button 5–7 s, then `POST /api/v1/new` within about 30 s. | Easy. | Official OpenAPI; firmware ≥ 1.5.0. | 2 days | Good |
| **Shelly** (Gen2+) | Local RPC over HTTP/WebSocket (`Light.Set`, `Switch.Set`), mDNS; input events over WebSocket. | Optional digest auth (SHA-256, RFC 7616). | Easy; documented. | Official docs. Gen3 behaviour assumed equal to Gen2 **[unverified]**. | 2–3 days | Excellent; also a source of wall-button events |
| **Home Assistant** | Local REST/WebSocket to the user's own server. | Long-lived access token, created in the HA profile and typed or pasted. | Easy: `auth`, `subscribe_events`, `call_service light.turn_on`. | Apache-2.0 server; no terms issue. | 3 days | Good, but needs a server. **Covers the long tail** (Zigbee, Matter, Tuya, Dirigera) behind one provider. |

Sources: Hue [terms](https://developers.meethue.com/?p=820), [developer news](https://developers.meethue.com/), [openHAB Hue v2](https://www.openhab.org/addons/bindings/hue/doc/readme_v2), [Q42.HueApi](https://github.com/Q42/Q42.HueApi); Matter [Google Home APIs](https://developers.home.google.com/apis), [Home APIs connectivity](https://developers.home.google.com/apis/android/connectivity), [Home APIs SDK](https://developers.home.google.com/apis/android/sdk), [release notes](https://developers.home.google.com/apis/android/release-notes), [connectedhomeip Android](https://project-chip.github.io/connectedhomeip-doc/platforms/android/android_building.html), [Kotlin controller](https://pigweed.googlesource.com/third_party/github/project-chip/connectedhomeip/+/HEAD/examples/kotlin-matter-controller); Z2M [frontend](https://www.zigbee2mqtt.io/guide/configuration/frontend.html); Dirigera [lpgera/dirigera](https://github.com/lpgera/dirigera), [Leggin/dirigera](https://www.github.com/Leggin/dirigera), [IKEA Matter bridge](https://www.ikea.com/global/en/newsroom/innovation/ikea-dirigera-matter-bridge-240911); WiZ [pywizlight](https://github.com/sbidy/pywizlight); LIFX [LAN docs](https://lan.developer.lifx.com/); Tuya [tinytuya](https://pypi.org/project/tinytuya), [make-all/tuya-local](https://raw.githubusercontent.com/make-all/tuya-local/main/README.md); Nanoleaf [openHAB binding](https://www.openhab.org/addons/bindings/nanoleaf), [TapHome guide](https://taphome.com/en/compatibility/nanoleaf-rgb-light/); Shelly [auth](https://shelly-api-docs.shelly.cloud/gen2/General/Authentication/), [Light](https://shelly-api-docs.shelly.cloud/gen2/ComponentsAndServices/Light/); HA [WebSocket API](https://developers.home-assistant.io/docs/api/websocket).

Fit notes:
- The tablet has no Thread radio, so Thread-based Matter lights need a border router in the home anyway.
- Hue and Dirigera both act as Matter bridges, so a future own-controller Matter provider would cover them too. Native providers still give scenes and buttons.

---

## 5. Assistant and command model

| Topic | Today | With several systems | Change needed |
|---|---|---|---|
| Device ids | `casambi:unit:N` | `<instanceId>:<kind>:<native>`; the first Casambi network keeps `casambi`. | Exact-prefix dispatch in `Home` (§2). No change in tools or the assistant: they never parse ids (only `AppGraph.act` does). |
| Same light name in two systems ("Ceiling" downstairs and upstairs) | `EntityResolver.best` returns the first match. | Wrong light, silently. | When several lights tie on the same exact name: if they are in different rooms, prefer the default room, otherwise answer "Which ceiling light: Kitchen or Hall?" (a not-found reply with options). If they are in the same room, switch them all. Unit tests in `CoreTest`. Rooms editor: show "· Upstairs" after duplicate names so the user can rename or alias them. |
| Same group name | Group "Kitchen" in both networks | Two `LIGHT_GROUP`s, one room "Kitchen" (room names merge by text). | `Rooms.kt` `targets` already falls back to per-light commands when no single group matches. The resolver's group preference (`EntityResolver`) should yield to the room when two groups share the name. One small change plus a test. |
| Scenes | Network-wide, one name each | "Relax" may exist in Casambi and in a Hue room. | Scene devices may carry `room`. `resolveScene` prefers the scene in the named room, then the default room; if two remain, it activates all scenes of that name (one per system), which matches what people mean by "Relax". The `SceneTool` schema stays the same. |
| System prompt | `Assistant.systemPrompt` lists names | Duplicates are listed twice. | Show each name once (`distinct()`). |
| Groups vs rooms | Casambi groups become rooms | Hue rooms, HA areas | All map to `Device.room`; `HomeConfig.rooms` wins. Rooms stay provider-independent, as the rooms work already assumes. |
| Command model (`nlu/`) | Intent + slot text; device names are resolved after the model | Same | **No retraining.** The model never sees ids or providers. |
| Veto / undo / follow-ups | Device lists from `Home` | Same | No change. Undo restores per device id. |
| Wall-switch routines | `WallSwitch(unitId: Int, …)` | Needs the source system | Add `system: String = "casambi"` and `deviceKey: String? = null` (`null` means `unitId.toString()`). Saved routines decode with the defaults (`RoutineStore` uses `ignoreUnknownKeys`, and missing fields take their defaults). `matches()` compares system + key + button + action. |

---

## 6. Migration plan

Each step ships on its own, preserves existing pairings, and comes with tests.

| # | Step | Touches | Tests | Effort |
|---|---|---|---|---|
| 1 | **Data and dispatch.** Add `LightSystemConfig`, `AppSettings.lightSystems`, `retiredInstanceIds`. Migrate on load. Add `Home.removeDriver` and exact-prefix dispatch. | `Settings.kt`, `Model.kt`/`Home.kt`, `core/lights` | Old `settings.json` fixture migrates to one config with `instanceId = "casambi"`; migration is idempotent; `casambi-2:…` is not dispatched to `casambi`; remove/add driver. | 0.5 day |
| 2 | **`LightSystem` + `LightSystems`.** `CasambiController` implements `LightSystem` and takes its config; `CasambiProvider`; registry; `AppGraph` builds systems from config; replace `graph.casambi` at every site in §1 (Health, Home, Diagnostics, Routines, Onboarding `done`). | `app/drivers`, `app/lights`, `AppGraph.kt`, UI files | Screenshot tests unchanged (same look); `LightSystems` add/remove/rename with a fake provider; diagnostics redaction covers `secrets()`. | 1–1.5 days |
| 3 | **Generic setup.** `SetupFlow`/`SetupStep`; `CasambiSetupFlow` (logic moved from `LightsSetup` and `CasambiController.setup`); `SetupFlowView` composable; Settings → Lights list; first-run step; privacy/welcome lines from `CloudUse`. | `Setup.kt`, `Onboarding.kt`, `SettingsScreen.kt` | `CasambiSetupFlow` state sequence against a fake `CasambiClient`/scanner (wrong password → `Failed`, retry); screenshots of each step type and of the list. | 1.5–2 days |
| 4 | **Second Casambi network.** `BleScanHub` with an app-wide limiter; setup hides added networks; `ButtonEvent` with `systemId`; `WallSwitch.system`/`deviceKey`; Routines collect `lights.buttonEvents`. | `app/drivers`, `routines/`, `Routines.kt` | Two fake systems share one scanner within the limit; a routine bound to `casambi` unit 12 does not fire for `casambi-3f2a` unit 12; old routines JSON decodes. **On-device:** both networks connected at once. | 1.5 days + device time |
| 5 | **Resolver for many systems.** Duplicate names, same-named groups, scenes by room, deduplicated prompt lists. | `EntityResolver.kt`, `HomeTools.kt`, `Assistant.kt` | `CoreTest`/`AssistantTest` cases with two systems; eval suite unchanged. | 1 day |
| 6 | **First new provider** (Hue suggested) in its own module `hue/` (pure JVM) + app glue. | new module, registry line | Fake bridge (HTTP + SSE) end-to-end, as `casambi/EndToEndTest`. | 3–5 days |

### Settings persistence, in detail

- In `SettingsStore.load()`: if `lightSystems` is empty and `casambiAddress != null`, add `LightSystemConfig(instanceId = "casambi", providerId = "casambi", name = casambiName ?: "Casambi network", version = 1, data = {"address": casambiAddress}, nativeKey = <network uuid from the address>)`, then write the file once.
- Keep `casambiAddress`/`casambiName` in `AppSettings` (deprecated, no longer read) for one release, so a downgrade still finds the pairing. Drop them later.
- Keys, session and the cached configuration in `files/drivers/casambi/<uuid>/…` stay where they are: no cloud call and no new password.
- Device ids stay `casambi:*`, so rooms, aliases, `hiddenOnHome`, `roomIcons` and routines from the rooms work carry over unchanged.

### Risks

| Risk | Mitigation |
|---|---|
| Two GATT links at once fail or are unstable on this tablet | Step 4 is separate; until it is proven, allow one connected Casambi system at a time and show the second as "Waiting" (a fallback, not the goal). |
| Scan throttling with several BLE subscribers | One `BleScanHub`; a test with a fake clock. |
| Migration bug loses the pairing | Old fields kept; `.bak` already written by `DurableFiles`; fixture tests; keys untouched. |
| Clash with the rooms work | Ids unchanged; only the wording "Casambi group" becomes "its group" in `RoomEditor.kt`/`Rooms.kt`. Coordinate merge order: rooms first. |
| Provider UI needs beyond the step types | Add a step type when a real provider needs one; no free-form provider UI. |
| Cloud creep through new providers | `cloudHttp()` restricted to declared hosts, `LanAccess` refuses public addresses, and Privacy text is generated from the same declarations. |

---

## 7. Recommendation

**Do now** (steps 1–4, about 5 days plus device testing):
1. `LightSystemConfig` + migration + exact dispatch (step 1).
2. `LightSystem`/`LightProvider`/registry, with Casambi as the only provider and `graph.casambi` gone (step 2).
3. The generic setup flow and the Settings → Lights list, which look like today's screen while only Casambi exists (step 3).
4. The second Casambi network: shared scanner, button events with a system id (step 4) — useful for multi-network homes.

Do step 5 (resolver) along with step 4, since two Casambi networks are the first time duplicate names can occur.

**Defer:**
- Any new provider until there is hardware to test with. When there is, choose **Philips Hue** (local, official, link-button pairing, button events) or **Home Assistant** (one provider for the long tail).
- Matter, until there is a clear need. The Google Home APIs route conflicts with the privacy stance; an own controller is a large native integration.
- Tuya: it needs the cloud for keys.
- Moving the TV onto the same setup flow: it would fit (PIN pairing is `AskText(PIN)`), but nothing requires it.
