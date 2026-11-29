# The TV

The tablet talks to the household's Android TV box (a Xiaomi TV Box, "MiTV-AFKR0", Android 11) over two links on the home network, and, for volume and mute, to the Samsung TV the box is plugged into (a Q60AA 85", QE85Q60AAUXXN, Tizen 2021), which passes its sound to a soundbar on ARC. None of it uses the internet.

| | Remote protocol (always) | Debugging link ("What's playing", optional) | Samsung TV ("TV sound", optional) |
|---|---|---|---|
| Code | `androidtv/` (`AndroidTvRemote`), `app/.../drivers/TvController.kt` | `androidtv/.../playback/` (`TvShell`, `MediaSessions`, `PlaybackLink`) | `samsungtv/` (`SamsungTvRemote`, `RenderingControl`, `SamsungSound`), `app/.../drivers/SamsungSoundController.kt` |
| Protocol | Android TV Remote v2, TLS, port 6466, paired with the code the TV shows | Classic ADB over TCP, port 5555, an RSA key the TV allows once, through [dadb](https://github.com/mobile-dev-inc/dadb) 2.0.0 | Samsung's remote WebSocket, TLS, port 8002, a token the TV hands out once Allow is chosen; UPnP RenderingControl, plain HTTP, port 9197, no pairing |
| Knows | power, the app in front, the box's own volume and mute | whether the app plays, is paused, stopped or loading; the position; sometimes the title | the TV's volume (0..100) and mute, if they follow its keys (below) |
| Does | every key, app launch, the box's volume, text, power | nothing: one read-only command (below) | volume up, volume down, mute; an exact volume over UPnP |
| Can't know | whether anything is playing | anything the app does not put in its media session | what the soundbar does, if UPnP reports the TV's own speaker |

Control goes over the remote protocol, except volume and mute, which go to the Samsung while it is paired and answering. The debugging link exists only because the remote protocol never reports playback. Where each part is checked on the tablet, and what was found, is at the end: [On-device test](#on-device-test-ducking-and-tv-sound) and [Results for this TV](#results-for-this-tv).

## Switching the TV off with the box (HDMI-CEC)

"Turn off the TV" sends the box's power key over the remote protocol, so only the box sleeps unless the box is set to switch the TV off with it. On the household's Xiaomi box (Android 11) that setting was off (`hdmi_control_auto_device_off_enabled=0`): the physical remote switches the Samsung off (by IR) and the TV then puts the box to sleep over CEC, which is why the remote turned both off and the app only the box. Turning on works without it: the box wakes the TV with `<Text View On>` (one-touch play is on).

The box ignores `KEYCODE_TV_POWER` (tried 27 November: no CEC message, box stayed awake), so the fix is the box's own setting, turned on 27 November from the laptop:

```
adb -s <box>:5555 shell settings put global hdmi_control_auto_device_off_enabled 1
```

(or on the box: Settings → Device preferences → Inputs → HDMI-CEC → "Device auto power off", wording varies). After it, "turn off the TV" from the tablet sent the box to sleep and the box sent `<Standby>` to the TV: both went off. Side effect: whenever the box sleeps on its own (its idle timer), the TV goes off too. Set it back to 0 to undo. A reset box needs this again; the app cannot set it (its link to the box is read-only, `dumpsys media_session` only).

## The debugging link ("What's playing")

### The command allowlist

The debugging link has shell rights on the TV, so what it may run is fixed in code: `TvReadCommand` in `androidtv/.../playback/TvShell.kt` has one entry, and `DadbTvShell` checks the text again before it goes out.

| Command | Why |
|---|---|
| `dumpsys media_session` | Lists each media session: its app, `active`, `PlaybackState {state=…, position=…, updated=…}` and metadata |

Nothing else is ever sent: no key events, installs, file copies, settings or other shells. Tests pin this (`TvShellTest`): the allowlist is exactly that line, the real dadb client opens nothing but `shell,v2,raw:dumpsys media_session` against a fake adbd, and only `TvShell.kt` imports dadb and calls nothing on it but `shell()`. dadb is an `implementation` dependency of `androidtv`, so the app module cannot reach it at all. Mute is not read here: the remote protocol's mute flag matches the TV's own (`dumpsys audio`, checked on the box).

### What the app does with it

- **Home** (every layout's TV card, Clock first's TV line, the remote panel): playing or loading shows **Pause** and sends the PAUSE key; paused, stopped or nothing playing shows **Play** and sends PLAY. Only when the state is not known (the link is off or not set up) is it the combined **Play/pause** sending the toggle. After a tap the button shows the expected state at once; the next reading confirms it, and if the TV never follows the key the real state is back after 4 s. The line reads "TV · Netflix · paused", "· playing" or "· loading", and "· muted" when the TV is muted; Mute becomes **Unmute** while muted.
- **Assistant** (`control_tv` in `core/.../HomeTools.kt`): with the state known, "pause" on a paused TV answers "It's already paused." without sending anything ("It's already playing.", "Nothing is playing on the TV." likewise); otherwise the discrete key is sent and the reply waits up to 3 s for the TV to report the change: "Paused." only if it did, else "I pressed pause, but the TV is still playing." The toggle becomes the key that is needed. With the state unknown, keys and replies are as before. `home_status` says "Netflix is paused on the TV.", "The TV is playing The Crown on Netflix.", "… Nothing is playing.", "It's muted." Which tool to call stays with the models; only the tool's execution uses the state.
- **Stop on apps that can't stop**: each session advertises its actions (`actions=` in the dump, PlaybackState.ACTION_*). YouTube (382) and Netflix (1049468) don't offer stop and ignore the key; Prime Video does. When the app in front offers no stop, "stop the TV" pauses it instead: "Paused. YouTube can only pause, not stop." This is read from the TV, not a list of apps. Fixtures: `androidtv/src/test/resources/media_session/android11-{netflix,youtube}-{playing,paused}.txt` (27 November, the household's box; YouTube's title replaced).
- **The session that matters** (`MediaSessions.nowPlaying`): the TV's current app's session (an active one with a state first); else the most recently updated playing one (music behind the home screen). State 0 on the app in front reads as stopped: after Stop, Prime Video stays in front with state 0 (seen on the box). Titles that only name the app ("PrimeVideo") are dropped.

### Polling

Only while the remote protocol is connected and says the TV is on; stopped as soon as it is off. Every 2.5 s while the app is in front or the assistant is listening, every 15 s otherwise, every 0.5 s for 4 s after a play, pause, stop, next or previous key. One connection is kept open between reads.

### Setup (Settings → TV → What's playing)

Off until set up. The steps, as the app shows them:

1. On the TV, open Settings → Device Preferences → About, and press Build 7 times until it says you are a developer.
2. Go back to Device Preferences → Developer options. Turn on USB debugging, and Network debugging (it may be called ADB debugging).
3. Press Connect here. On the TV, tick "Always allow from this computer" and choose Allow.

The tablet's key is generated once and kept in the app's private storage (`files/drivers/tv-link/adbkey`). "Disconnect and forget the key" turns the link off and deletes it; Developer options → "Revoke USB debugging authorizations" removes it from the TV too.

Android 11's pairing-code **Wireless debugging** (TLS, `_adb-tls-pairing._tcp`) is not supported: dadb has no TLS transport. The household's box offers classic network debugging on port 5555, which is what this uses. A TLS transport would be another `TvShell`.

### Failure modes

All quiet: playback goes back to "not known" (the plain Play/pause button and today's replies), and Settings says why.

| Settings says | When | What the link does |
|---|---|---|
| Waiting for the TV to be on | TV off or the remote not connected | nothing |
| Not connected yet: follow the steps, then press Connect | switched on, never allowed | nothing: it never opens a connection with an unknown key by itself, so the TV never asks by surprise |
| Waiting for you to allow it on the TV | Connect pressed, the TV is asking | waits up to 2 minutes |
| Connected — reading what's playing | reading | polls as above |
| Not available: turn on network debugging on the TV | nothing answers on port 5555 | tries again every minute (after Connect, waits for the next Connect) |
| Not allowed on the TV. Press Connect and choose Allow | denied, not answered in time, or the TV no longer allows the key | waits for Connect |
| Lost the connection. Trying again… | a working connection stopped answering (a hung read is cut after 8 s) | reconnects after 2 s, doubling to a minute |

The dump is a debugging format, not an API; the parser (`MediaSessions`) reads the lines every version prints (`ownerPid=`, `package=`, `active=`, `state=`, `metadata:`), with fixtures from the household's box (Prime Video idle, playing, paused) and from AOSP's format for Android 9 (`metadata:` without a space) and 14 (`state=PAUSED(2)`, a session id in the header).

## Search on the TV, and what's on it

"Search the TV for The Bear", "search Netflix for The Bear" and the remote panel's **Search on the TV** field send the words to the box, which searches and shows the results and choices on its own screen. The box's installed apps and its own search are the source of truth: the tablet looks nothing up on the internet, uses no catalogue or other service, and nothing new leaves the house (the box sends the words to Google as it would if they were typed with its own remote). Only the normal remote protocol is used: keys, text input and app links. No developer tool on the TV is used for this; the read-only "What's playing" link above is only read by "what's on the TV". The decisions of 29 November 2026 and the research behind them are below, in "What the remote protocol can and cannot do".

**The tools** (`core/.../HomeTools.kt`; their sentences are `tv_search.*` in `replies.properties`):
- `search_tv(query, app?)`: "Search on the TV for a film, series, person or topic, in one TV app or across the whole TV." `query` is the user's words (one line, at most 100 characters); `app` is resolved against the household's TV apps exactly as `open_tv_app` resolves it (`TvApps.resolve`: the household's names and the catalog's aliases, a near miss of a household app, never a guess), and an app that is not found is said, not searched.
- `tv_status()`: "Say what the TV is doing: whether it is on, which app is showing and what is playing." Off, not reachable, on and the app in front (the remote protocol's current app), and with the "What's playing" link set up and reading a session, the title and playing, paused or loading, and muted. The sentences are `home_status`'s ("The TV is playing The Crown on Netflix."). It never sends a key. A title is whatever an app put in its media session, so the answer is spoken and never handed back to the language model (`untrustedOutput`).

**How a search goes** (`TvSearch.plan`, then the driver):
- **The whole TV** (no app, or the panel's field): `Command.SearchTv` → `TvController` → `AndroidTvRemote.typeIntoSearch`: press SEARCH; wait up to 3 s until the TV reports a text field taking focus (`textFieldsFocused`: a `remote_ime_show_request`, or a `remote_ime_key_inject` naming a new field); wait 0.3 s; type the words (`remote_ime_batch_edit`, the field's counters); wait 0.3 s; press Enter. No field in time: nothing is typed and the reply is "I couldn't type on the TV: no search box opened. Open one with the TV's remote, then try again." A TV that is off: "The TV is off. Turn it on, then ask again."
- **An app with a usable search link** (below): the link goes as an app link, which opens the app on its results; once the TV reports the app in front (within 8 s): "Searching YouTube for the bear." If it never comes to the front: the whole TV's search instead, "YouTube didn't open, so I searched the whole TV for the bear."
- **An app without one**: the app is opened the usual way (as "open Netflix", with its second way after 5 s) unless it is already in front, and once it is in front SEARCH, type, Enter: with an app in front, SEARCH may open the app's own search, else the TV's. "Opening Netflix and searching for the bear." (or "Searching Netflix for …" once a probe found that the key opens its own search). An app that does not open: the whole TV's search.
- **An app whose SEARCH key opens the TV's search anyway** (`search_key: global`): the TV's search at once, "Netflix has no search I can open, so I searched the whole TV for the bear."

**The per-app table** is data, `core/src/main/resources/tv/search.json`, so a probe's result changes it without code. `link_status`: `verified` (probed on this TV, with the date in `checked`) and `documented` (the service documents the address) are used; `unverified` (from a manifest or a forum), `fails` and `none` are not. `search_key`: `app`, `global` or `unknown`. An app missing from the table counts as no link and `unknown`.

| App (package) | Search link | link_status | search_key | Checked |
|---|---|---|---|---|
| YouTube (`com.google.android.youtube.tv`) | `https://www.youtube.com/results?search_query={query}` | documented (used) | unknown | – |
| Netflix (`com.netflix.ninja`) | `https://www.netflix.com/search?q={query}` | unverified (not used) | unknown | – |
| Prime Video (`com.amazon.amazonvideo.livingroom`) | – | none | unknown | – |
| Disney+ (`com.disney.disneyplus`) | – | none | unknown | – |
| HBO Max (`com.wbd.stream`) | – | none | unknown | – |

**Who calls them.** The remote panel's field calls `search_tv` through the tool registry, as the assistant does, and shows its sentence under the field (read out by TalkBack); it is there for a TV that takes text (`Capability.TEXT_INPUT`). By voice, which tool and which words are FunctionGemma's choice, never a word list. Both tools are first taught in data v7 (`ToolSpec.firstCommandData = 7`), and the shipped FunctionGemma v6 file never sees them: the app gives the command tier only `ToolRegistry.specsFor(ModelSpec.commandData)` (6 for the shipped file), its answers are parsed against that list only (so `search_tv …` from v6 would be "not understood"), and its short prompt names no tools, so it is byte for byte what v6 was trained on (`PromptsGoldenTest`, `CommandTierToolsTest`, `TvSearchCommandTierTest`). A v7 file ships with its hash and `commandData = 7` in `ModelCatalog.COMMAND_TIER`, which turns them on.

**The command model today** (the shipped `nlu/assets/nlu/en`, 29 November 2026; `TvSearchCommandTierTest`). Most search and "what's playing" requests are `other` and reach FunctionGemma ("search the tv for the bear", "search netflix for the bear", "find the bear on netflix", "what's playing on the tv", "what is the tv showing", "what's on netflix"). Three it grabs, left for its next training round rather than patched with words:
- "search for the bear on the tv" → `tv_open_app` (0.94, app "bear"): "I don't see bear on the TV…";
- "search on the tv" → `tv_on` (0.90);
- "what's on the tv", "what's on tv" → `list_show` (0.96, 0.91): it reads the shopping list.

Iteration 14 (29 November 2026) tried to teach these with training data and was not shipped: its one variant that kept
every test set's total also stopped asking which lamp for "dim the lamp" ([NLU.md](NLU.md), iteration 14). "Search disney
plus for frozen" opens Disney+ without searching, the same kind of grab (`EvalTest.KNOWN_GAPS`).

**Still to probe on the TV** (with the owner's permission; the app's log has the remote protocol's messages under `TvController`). Write the date and the result in `tv/search.json` and here.
1. SEARCH from the TV's home screen: what opens (Google TV's search, the Assistant, or a voice-only panel), and whether `remote_ime_show_request` or a `remote_ime_key_inject` with a new field arrives, and how soon. The panel's field is the probe: "Searching the TV for …" means a field was reported.
2. Does the typed text land in the box, and does Enter run the search (or is `DPAD_CENTER` or the keyboard's own search key needed)?
3. A second search: is the text replaced or appended (the global search box appended in a client library's report)?
4. YouTube's link (`…/results?search_query=the+bear`) and Netflix's (`…/search?q=the+bear`): do they open the app's results? Set `link_status` to `verified` or `fails`.
5. SEARCH with YouTube, Netflix, Prime Video, Disney+ and HBO Max in front: the app's own search box or the TV's? Set `search_key`.
6. Does the current app follow a launch by link within 8 s (the tool's wait)?
7. "What's on the TV" with the "What's playing" link on and off, once a v7 file ships.

Probes 4–6 need `search_tv` with an app, which only a v7 file or a debug build calls.

### Search probe

`app/src/androidTest/.../TvSearchProbe.kt` answers probes 1, 2, 4, 5 (YouTube) and 6 in one run, while someone
watches the TV. It runs in the app's process and uses the app's own paired session (`TvController`; it never pairs,
and fails with a message if the app has no paired TV) and only the remote protocol: keys, `remote_ime_batch_edit`
and app-link launches. No adb to the box; no POWER, no volume key; it ends on HOME. It reconnects once so the
handshake (`remote_configure` features, IME bit included, `remote_set_active`, `remote_start`, volume) is logged, then
logs every message the box sends with its time (`AndroidTvRemote.inboundListener`, debug only, null in the app; pings
only counted) and every message sent. Steps: 2 SEARCH from home; 3 type `probe`, ENTER, DPAD_CENTER; 4 BACK, BACK,
HOME; 5 long SEARCH, `KEYCODE_ASSIST`, `KEYCODE_VOICE_ASSIST`; 6 YouTube's results link, Netflix's search and title
links, the app's own "open Netflix"/"open YouTube" (catalog link, then `market://launch` after 5 s) and both
`market://launch` links, each timed until the box reports an app in front (only `remote_ime_key_inject` names it);
7 SEARCH, text and ENTER inside YouTube; 8 a table of step → messages → current app. Each step prints
`STEP n: <what to look at>`.

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r -d --user 10 app/build/outputs/apk/debug/app-debug.apk
adb install -r -d --user 10 app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w --user 10 -e class dev.privateassistant.app.TvSearchProbe -e pause 6000 \
  dev.privateassistant.app.test/androidx.test.runner.AndroidJUnitRunner
```

`-e pause` (ms between steps, default 6000), `-e capture` (ms listened to after each key, 6000), `-e poll` (ms waited
for the app in front after a launch, 12000). The lines print as they come, are logged under `TvProbe`
(`adb logcat -s TvProbe`) and are kept in the app's `files/probe/tv-search.txt`. About four minutes with the defaults.

### What the remote protocol can and cannot do

From the research behind these tools (29 November 2026). **[D]** marks what a vendor documents, **[C]** what a forum
or GitHub project reports; anything else is unconfirmed and must be tried on the TV first.

- **App links.** `remote_app_link_launch_request` looks like a plain `ACTION_VIEW` on the URI, resolved by the app
  that claims it [C]. That is why `market://launch` stopped working: the Play Store resolves it, and the change was on
  Google's side ([androidtvremote2 #46](https://github.com/tronikos/androidtvremote2/issues/46)) [C]. `intent:` URIs
  are not accepted ("You can only send URLs", [#17](https://github.com/tronikos/androidtvremote2/issues/17)) [C], so
  there is no known way to send `ACTION_SEARCH` with a query, or `START_PLAYBACK`.
- **Playback.** An app starts playing only when told `android.intent.extra.START_PLAYBACK=true`
  ([Android blog, 2017](https://android-developers.googleblog.com/2017/10/video-playback-with-google-assistant-on.html))
  [D], which a URL cannot carry. Over this protocol "play" means: open the title page, wait for the app to be in
  front, press `DPAD_CENTER`. YouTube `watch?v=` links play [D]; a Netflix title page needs `?source=30` [D]; Prime
  Video, Disney+ and HBO Max title links are unreliable [C]; a "Who's watching?" profile screen can stop any of them.
- **Typing.** `remote_ime_batch_edit` types into whichever field has focus [D], with the IME and field counters taken
  from `remote_ime_key_inject` and `remote_ime_show_request`, as androidtvremote2 does since its fix for
  [#51](https://github.com/tronikos/androidtvremote2/issues/51) [C]. The global search box appends text while some
  apps replace it ([#32](https://github.com/tronikos/androidtvremote2/issues/32)) [C]; Netflix's search may have no IME
  field at all.
- **The SEARCH key** opens search or the Assistant on Android 11 Google TV; newer Google TV builds open a voice-only
  Gemini panel ([universal-remote-card 4.12.3](https://github.com/Nerwyn/universal-remote-card/releases/tag/4.12.3)) [C].
- **The box's own global search** has no known URL form; `android.search.action.GLOBAL_SEARCH` with a query is an ADB
  command [D], and the tablet runs nothing on the box.

**Considered and not built** (decided 29 November 2026):
- **A catalogue of what to watch** (cards on the tablet, "play it"). The TV's own search and apps are the source of
  truth instead. Of the sources compared, TMDB's terms forbid use "in connection with … a machine learning (ML) or
  artificial intelligence (AI) based Application"; JustWatch sells its API to businesses only and forbids scraping;
  Trakt's availability data is limited; the Streaming Availability API (a free key per household) was the candidate.
- **The TV's own voice search fed with audio** (`remote_voice_*`, implemented in androidtvremote2 0.3.0): it would send
  the household's voice to Google through the TV, and gives the tablet no result.
- **Launching the Samsung TV's own apps**: it switches the TV away from the box's input. `samsungtv/` stays volume and
  mute only.
- **Developer tools on the box for new features.** Only keys, text input and app links; the read-only "What's
  playing" link is the one exception, and "what's on the TV" may read it.

## Ducking: the box's own volume while listening

While the assistant listens, the box's own music volume (STREAM_MUSIC, 0..15) is lowered and then put back. The box's volume is what the room hears through the TV and the soundbar: on 26 November 2026, with Netflix playing, 15 → 9 for 3 s was clearly quieter, the owner said. The box reports its level, maximum and mute over the remote protocol (`remote_set_volume_level`, `AndroidTvRemote.volumeInfo`, which matched `dumpsys audio` on the box), and its volume keys change STREAM_MUSIC (`adjustSuggestedStreamVolume` in its `dumpsys audio`). So this needs nothing from the Samsung and is exact.

- **How far:** to 60 % of the level (`TvRules.DUCK_FRACTION`), and at least 2 steps down (`DUCK_MIN_STEPS`): 15 → 9, 10 → 6, 5 → 3, 3 → 1. A share rather than a fixed number of steps keeps a quiet TV from going silent and a loud one from staying loud. 15 → 9 is the step the owner tried.
- **How:** volume keys, one at a time, each waiting for the box to report the new level (`AndroidTvRemote.setVolume`). Lowering from 15 takes about six key presses; the box shows its volume bar meanwhile.
- **Restore:** to exactly the level from before, but only if the level is still where ducking left it (or where a volume command below left it). The box's volume is read before restoring, and compared with the level ducking reached, as the box reported it after the last key; so the duck itself never reads as someone else's change. If the level moved for another reason (the TV's own remote), theirs stands.
- **Volume commands while it is lowered** (`TvDuck.command`; the assistant's "volume up", "set the volume to …", "mute", and the remote panel's volume and mute keys, whenever they go to the box): they count from the level from before, so the restore does not undo them. With "Listen for a follow-up" on, listening (and so the duck) lasts through the answer, which is when this matters; without it the restore starts as soon as the request is heard, and the command waits for it and applies from the household's level.
  - **Up or down** moves the box from where ducking left it at once (heard, and the box shows its bar), and the restore goes to the level from before plus the same steps, within 0..15: from 12, lowered to 7, "volume up" (3 steps) is 10 while listening and 15 afterwards; the panel's key one step at a time the same way. Before 29 November 2026 this ended at 10, below where it started: the restore saw a level it had not left and stood aside.
  - **An exact level** ("set the TV volume to 33") is set at once and ends the duck: nothing is restored afterwards.
  - **Mute** stays muted after listening: the restore's volume keys would unmute the box, so the level from before is kept, and put back when it is unmuted, by "unmute the TV", the panel, or the TV's own remote (the box reports it, `TvDuck.resume`). Mute and unmute within one turn: the level from before comes back as usual.
  - What is kept (`TvDuckStore`) changes with the command, before the first key and again once the box reports where it got to, so a crash after "volume up" puts back the new level, and after an exact level nothing.
  - **The Samsung** is never ducked: when it is the route, its volume and mute commands go to it, the box's duck and restore go on unchanged, and nothing undoes the Samsung's change. A requested step counts on the box's 15-step scale, so on the Samsung each one is 3 key presses (`TvRules.SAMSUNG_PRESSES_PER_REQUESTED_STEP`): a default "volume up" (3 steps) is 9 of its 100, where it was 3 of 100 and could not be heard against the box coming back up by 6 of 15. A remote-panel tap stays one press, like the TV's own remote.
- **Limits.** A change on the TV's own remote while lowered cannot be told from one that is: the remote protocol reports the new level, not who pressed. So it stands as it is (lowered + their steps), not counted from the level from before. While the box is ducked with the mute key (the fallback below), "mute the TV" answers "already muted" (the box reports itself muted) and listening's end unmutes it. Home's volume shows the lowered level while listening.
- **Kept across a crash:** the level from before is written to the drivers' store (`files/drivers/tv-duck`, `TvDuckStore`) before the first key, not to the settings, so ducking does not rewrite them. A duck an older version kept in settings (`AppSettings.tvDuck`) is moved there once. After a crash or restart mid-duck, the next time the box is connected, on and reports its volume, the level is put back (`TvDuck.resume`). A crash part-way down restores from anywhere on the way down.
- **Mute as the fallback:** only when the box reports mute but no usable level, or when its keys do not move the level (a fixed-volume output). As before, it then mutes only a box that is on and not muted, and unmutes only if it is still muted.
- **Left alone:** a box that is off, not reported, muted by someone, or at level 0.
- **Only the latest call counts:** listening stopping half-way through the lowering stops it there and restores from there; listening starting again half-way through a restore stays where it got to. Listening again while still lowered (a follow-up) does not lower it again. Everything runs under one lock (`TvDuck`), and the box's own volume commands wait for it, so "volume up" said right after listening applies after the restore, from the household's level. One restore per turn: once it is done nothing is kept, and the next turn lowers from the new level.

Unit tests: `TvSoundTest` (app; ducking against a fake box), `DriverRulesTest` (the rules), `AndroidTvRemoteEndToEndTest.setVolumeStopsWhenToldTo`.

## The Samsung: volume and mute

**Why.** "Turn the TV volume up", "mute the TV" should change what the room hears. Volume keys sent to the box change only the box's own volume (`adjustSuggestedStreamVolume` in its `dumpsys audio`), and nothing goes out over HDMI-CEC: the box's CEC history showed no `<User Control Pressed>` (tested 26 November 2026). So the box cannot reach the soundbar. The Samsung can: its remote's volume keys go to the soundbar over ARC.

**Routing** (`TvSoundRouter`, `TvRules.soundOp`). The TV's commands that are volume or mute (`AdjustVolume`, `SetVolume`, the `VOLUME_UP`, `VOLUME_DOWN` and `MUTE` keys from Home and the remote panel) go to the Samsung while it is paired, answering and still allows the tablet. Otherwise, or if it stops answering before anything was sent, they go to the box as before. Routing is by command, never by words: which tool and arguments stays with the models. Ducking stays on the box (above).

**Pairing** (Settings → TV → TV sound). Opening the section searches the network once (below, "Finding the Samsung") and lists the Samsung TVs that answered, by name and model ("Samsung Q60AA 85 · QE85Q60AAUXXN"). Choose one, or, if none is listed, type its address under **Enter its address** (the TV shows it in Settings → General → Network → Network Status → IP Settings) and press **Connect the Samsung TV**; **Look again** searches again. A typed address must be on the home network (10.x, 172.16–31.x, 192.168.x or 169.254.x); anything else is refused before anything is sent. Then choose **Allow** on the TV with its remote. The app first reads `http://<tv>:8001/api/v2/` to check that a Samsung answers there (its name, model, id and `TokenAuthSupport`), then opens `wss://<tv>:8002/api/v2/channels/samsung.remote.control?name=<base64 "Home tablet">`. The TV shows its prompt; Allow answers `ms.channel.connect` with a token, Deny answers `ms.channel.unauthorized`. The token is kept the way the box's pairing is: a file in the app's private storage (`files/drivers/samsung/token`, beside `files/drivers/tv/`), written to the disk and then renamed over the old one. The address, the TV's name, model and id, and "paired" are in settings. **Forget the Samsung TV** deletes the token; the TV's own list of devices (Settings → General → External Device Manager → Device Connection Manager → Device List) removes it there too. A token belongs to one TV: connecting to another TV deletes it first; connecting to the same TV (same id) at another address keeps it.

### Finding the Samsung

**The search** (`SamsungTvFinder`, `UdpSsdp`, `AndroidSamsungNetwork`). The box is found by mDNS (`_androidtvremote2._tcp`, NsdManager). Samsung TVs answer SSDP, so the app sends one M-SEARCH (`239.255.255.250:1900`, MX 3) for each of `urn:samsung.com:device:RemoteControlReceiver:1`, `urn:dial-multiscreen-org:service:dial:1` and `urn:schemas-upnp-org:device:MediaRenderer:1`, twice in case UDP loses one, and listens for 3 s. At the same time it browses mDNS for `_samsungmsf._tcp` (Samsung's multiscreen service; cheap, since NsdManager is already used for the box). Each address that answered is asked `/api/v2/` (1.5 s timeout); only what answers as a Samsung TV is listed, once per TV id. The box answers DIAL too, and is dropped there.

**Network rules.**
- A `WifiManager.MulticastLock` is held for the 3 s of a search only, and released in a `finally`.
- The search goes out from the tablet's Wi-Fi (or Ethernet) IPv4 address, on that interface, with a multicast TTL of 2. Without a home-network address on Wi-Fi or Ethernet, nothing is sent at all.
- Only answers from home-network addresses are contacted, and only by their source address: the `LOCATION` URLs in answers are never fetched. Nothing goes off the local network.
- No addresses are written in the code; the household's TV is only ever an address from a search, the settings, or what the owner typed.

**Its id.** `/api/v2/` gives the TV's uuid as `device.duid`, `device.id` and the top-level `id` (on this TV the same value), and the UPnP `device.udn`. The first of them (`duid`) is kept at pairing as `samsungId`, and a device is the paired TV if any of its uuids matches (case and the `uuid:` prefix ignored). The SSDP `USN` uuids are not relied on: the media renderer's can differ from the TV's id.

**Following the paired TV** (`SamsungTvFollower`). Keys go to the Samsung only while the device at the saved address is confirmed to be the paired TV, besides being paired, answering and allowing the tablet (`TvRules.samsungIsTheRoute`). A check first asks the saved address `/api/v2/` (one HTTP request):
- **The same id there:** nothing else is done.
- **Nothing, or another device there** (another id, or not a Samsung): no keys go there, and the network is searched. The TV with the same id, found at another address, becomes the address, kept in settings without asking (the log says "The Samsung TV moved to a new address; kept"). Volume goes to the box until then.
- **The token at the new address.** Samsung tokens belong to the client (the name "Home tablet" and its token), not to the address, so the token is kept. It is checked once there by opening the remote channel with it and closing it (`SamsungTvRemote.check`, nothing sent). If the TV refuses it, or starts asking on screen, Settings says "The TV no longer allows this tablet. Press Connect the Samsung TV and choose Allow." and volume goes to the box.
- **A pairing from before ids were kept** takes the id of the Samsung of that name at its saved address, at the first check after the update. If that address does not answer, it takes the one TV of that name (and model, if known) found; two of them, and neither is taken.

**When it checks.** On start (and after pairing); when a reading or a key fails at the address (UPnP stops answering); when UPnP answers again after a failure (to confirm it is still the TV); when a volume request comes while the TV is away; and when Settings → TV opens. A check searches only if the saved address did not confirm the TV. Searches are short (3 s) and rare: at most one a minute (Settings: one per 10 s), and while the TV is not found, again after 2, 4, 8 and 16 minutes, then every 30 minutes. A TV off for the night means about 20 searches of 3 s in 8 hours, and none once it answers again. There is no other polling for discovery; the UPnP reading (every 2.5 s or 30 s) is what notices a failure.

Tests: `SsdpTest` (the M-SEARCH, answers in the shape Samsung TVs give them in `samsungtv/src/test/resources/samsung/ssdp-*.txt` with fake uuids, home-network addresses, and one search over UDP against a responder on localhost), `DiscoveryTest` (a fake network: the list by name and model, an IP change, another device on the old IP, a token rejected at the new address, a TV off for the night, pairings without an id, the schedule), `SamsungTvRemoteTest.checkingTheTokenOpensAndClosesWithoutSendingAKey`, and `DriverRulesTest` (the route, the status, keeping the token, typed addresses). The SSDP answers are written in the documented shape, not recorded from this TV; the log line `Search: n SSDP answer(s) (…)` on the tablet shows what it really answers.

**Keys.** One connection per burst: connect with the token, wait for `ms.channel.connect`, send `{"method":"ms.remote.control","params":{"Cmd":"Click","DataOfCmd":"KEY_VOLUP","Option":"false","TypeOfRemote":"SendRemoteKey"}}` per key 250 ms apart, close. With a token the TV knows, it answers at once; silence for 4 s means it is asking on screen again, and the key is not sent (Settings says to connect again). KEY_POWER is not used: power stays with the box, whose HDMI-CEC already switches the TV.

**State.** UPnP RenderingControl at `http://<tv>:9197/upnp/control/RenderingControl1`, `GetVolume` and `GetMute` (InstanceID 0, Channel Master), read every 2.5 s while the app is in front or the assistant listens (at once when listening starts), every 30 s otherwise, and again after each key. Home and the assistant use this mute state, so "mute" on a muted TV answers "The TV is already muted." and mute and unmute are not blind toggles.

**Which level UPnP reports.** On 26 November 2026 `GetVolume` returned 32 and `GetMute` 0. On this TV (Q60AA, with the soundbar on ARC) it is the TV's own speaker's level, not the soundbar's: see "Results for this TV" below. The app works either way. After each burst of keys it reads UPnP again: if the reading moved with the keys, it follows them (`SoundTracking`, kept in settings as `samsungVolumeFollowsKeys` and `samsungMuteFollowsKeys`). If it did not move (read twice, 0.7 s apart), the reading is the TV's unused speaker. Then Home and the assistant show the volume and mute as unknown rather than wrong: "mute" sends the key and says "I've pressed mute on the TV." The keys still work, because they go where the TV's remote sends them.

**"Set the TV volume to 20"** (`set_volume`, percent) becomes UPnP `SetVolume` with the same number, since the TV's scale is 0..100. It is used unless UPnP was seen not to follow the keys. Then it answers "The TV can only turn the sound up or down, not to a number." On this TV UPnP does not follow the keys, so it is refused, as designed (results below).

**Steps.** "Turn it up" is 3 key presses (the tool's default), as on the box. On the TV's 0..100 scale that is a smaller change than 3 of the box's 15 steps. If it is too small in the room, change the default in the tool rather than add rules.

**No libraries.** The WebSocket (RFC 6455) and HTTP are small and spoken over plain sockets. The TV's certificate is self-signed and accepted as the box's is (the household's LAN; what goes over it is a token and volume keys). Android's cleartext-HTTP policy covers its HTTP clients, not sockets. Tests run against a fake TV (`FakeSamsungTv`), over plain sockets and TLS with a self-signed certificate, with SOAP answers in the TV's format (`samsungtv/src/test/resources/samsung/`).

### Failure modes

| Settings says | When | What volume does |
|---|---|---|
| Not connected: volume changes the box's own volume | never paired | goes to the box |
| Looking for the TV… | Connect the Samsung TV pressed, the app just started, or a search for the paired TV is under way | goes to the box until the TV is confirmed and read |
| On the TV, choose Allow with its remote | the prompt is on the TV | goes to the box; waits 45 s for Allow |
| Connected — volume and mute go to the TV | paired, confirmed by its id, and UPnP answers | goes to the Samsung |
| The TV isn't answering. Volume goes to the box until it does. | the TV is off or in standby and not found elsewhere, or another device has its address | goes to the box; read again every 2.5 s or 30 s, searched for as above |
| The TV no longer allows this tablet. Press Connect the Samsung TV and choose Allow. | the TV forgot the token (silence or `ms.channel.unauthorized` on connect), or refused it at a new address | goes to the box |
| Not allowed on the TV / Nobody answered on the TV | Deny chosen, or no answer to the prompt | goes to the box |
| No Samsung TV answered at that address | nothing, or not a Samsung, at the address | goes to the box |
| No Samsung TV found on the network. | the search found none (TV off, another Wi-Fi, multicast blocked by the router) | enter its address instead |

A key burst that breaks after the first key has gone out is not repeated on the box: the reply says "The TV didn't respond."

## Privacy

The link stays on the home network and reads only playback state; what it reads stays on the tablet. The Privacy page says so. Search on the TV types the words on the TV, which searches as its own remote would; the tablet sends them nowhere else. The Samsung link stays on the home network too: it sends volume and mute keys and reads the volume, and the token stays in the app's private storage. Finding it is an SSDP search on the Wi-Fi (TTL 2) and `/api/v2/` at home-network addresses that answered, nothing else. The diagnostics report leaves out the TV's name, address and id.

## On-device test: ducking and TV sound

With the owner, the box and the Samsung on, the soundbar on, and Netflix playing. A laptop with `adb logcat -s TvController SamsungSound` helps but is not needed.

1. **Ducking.** Note the box's volume (its volume bar; `adb shell dumpsys audio | grep -A3 "STREAM_MUSIC"` on the box should say 15). Say the wake phrase and a request. While the assistant listens the sound drops audibly and the box's bar goes down to 9, not to mute. When the answer is spoken it is back at 15 exactly. Repeat with the box at 10 (expect 6 while listening).
2. **Someone changes it while ducked.** Say the wake phrase, and while it listens press volume up twice on the box's remote (9 → 11). After the answer, the volume stays at 11, not 15.
2b. **Volume commands while ducked** (box route: forget the Samsung, or with it unplugged; "Listen for a follow-up" on). Box at 12. Wake phrase, "turn the TV volume up": the bar goes 7 → 10 while it answers, and to 15 when it stops listening, and stays. Again from 12 with "turn the TV volume down": 4, then 9. "Set the TV volume to 33": 5, and still 5 afterwards. "Mute the TV": stays muted after listening; "unmute the TV" (or the remote's mute key) brings back 12, not 7. The remote panel's volume up, tapped twice while it listens: 12 → 14 afterwards.
3. **Crash mid-duck.** Say the wake phrase, and while it listens run `adb shell am force-stop --user 10 dev.privateassistant.app`. The box stays at 9. Open the app again: once the TV shows Connected, the box goes back to 15 by itself.
4. **Pair the Samsung.** Settings → TV → TV sound: within about 3 s it lists "Samsung Q60AA 85 · QE85Q60AAUXXN". Choose it, and choose Allow on the TV. Settings shows "Samsung Q60AA 85" and "Connected — volume and mute go to the TV". (If nothing is listed: Enter its address, type the address the TV shows, press Connect the Samsung TV.)
5. **Volume.** Say "turn the TV volume up". The soundbar's level goes up (the TV shows the soundbar's volume), and the box's own bar does not move. Then "turn the TV volume down". Note how big 3 steps feels (the default amount).
6. **Which level UPnP reports.** After step 5, `adb shell run-as dev.privateassistant.app --user 10 cat files/settings.json | grep samsung` shows `"samsungVolumeFollowsKeys": true` or `false` (the log says `Learnt: UPnP volume follows the keys=…` under the tag SamsungSound; Settings → Tablet & privacy → Share diagnostics has it too, on the "tv sound (samsung)" line). Write down which, and whether Home's TV volume follows the soundbar. With `false`, Home shows no volume level; that is expected.
7. **Mute.** Say "mute the TV": the soundbar goes quiet. Say "mute the TV" again: "The TV is already muted." if mute follows the keys (`mute=true`), else "I've pressed mute on the TV." and it unmutes (record which). "Unmute the TV" brings the sound back. Tap Mute on Home's TV card: same.
8. **An exact level.** Say "set the TV volume to 20". On this TV (`volume=false`, results below) the reply is "The TV can only turn the sound up or down, not to a number." and nothing changes.
9. **Fallback.** Switch the Samsung off at the wall, or unplug its network, and wait 30 s. Settings says "The TV isn't answering…". "Turn the TV volume up" then moves the box's own bar. Back on, it goes to the Samsung again within 30 s (2.5 s with the app in front).
10. **Ducking with the Samsung paired.** Repeat step 1: ducking still moves the box's bar, not the soundbar's level. Then wake phrase, "turn the TV volume up": the soundbar goes up 3 and stays up, and the box's bar goes back to its level from before. If 3 is too little to hear, note it (the tool's default amount).
11. **Forget.** Settings → TV → TV sound → Forget the Samsung TV: volume goes to the box again.

## On-device test: finding the Samsung

With the TV on, and `adb logcat -s SamsungSound` if a laptop is at hand. The router's DHCP client list (or the TV's Network Status) shows the TV's address; the steps never need it typed.

1. **An update keeps the pairing.** Install over a build that was paired before ids were kept (before 27 November 2026) and open the app. Within a few seconds "Connected — volume and mute go to the TV" as before, with no search (the log has no `Search:` line), and `adb shell run-as dev.privateassistant.app --user 10 cat files/settings.json | grep samsung` now has `"samsungId": "uuid:…"` and `"samsungModel": "QE85Q60AAUXXN"`.
2. **The list.** Forget the Samsung TV, then leave Settings → TV and open it again. "Samsung Q60AA 85 · QE85Q60AAUXXN" is listed within about 3 s (log: `Search: n SSDP answer(s) (urn:…)`; write down which targets it answered and whether mDNS found it). Choose it, Allow on the TV: Connected. "Look again" searches again; "Enter its address" shows the address field.
3. **A new address.** In the router, give the TV another address (change its DHCP reservation, or remove it and restart the TV so it takes a new lease). The next reading at the old address fails, which starts a search (log: `The TV moved to a new address (FAILURE); the token works` and `The Samsung TV moved to a new address; kept`); a volume request meanwhile goes to the box. Within a minute (30 s readings with the app in the background), "Connected" again without asking, `samsungHost` in settings is the new address, and "turn the TV volume up" moves the soundbar. Opening Settings → TV also finds it at once.
4. **The token there.** If, after step 3, Settings says "The TV no longer allows this tablet…", the TV did not take the token at the new address: write that down here (it would mean this TV ties tokens to the address after all). Connect the Samsung TV, Allow, and it works again.
5. **Another device at the old address.** If something else can be given the TV's old address (a laptop or phone with a fixed address), do so after step 3 with the TV off at the wall, then restart the app. Settings says "The TV isn't answering…" and volume goes to the box: no keys go to the other device (`adb logcat` shows `another device has its address`). Switch the TV on: it is found at its address again.
6. **Off for the night.** Switch the TV off with its remote and leave it for 10 minutes: the log shows one search when it stops answering, then one about 2 minutes later and one about 4 minutes after that (the gaps double, up to 30 minutes), not more. Switch it on: Connected within 30 s (2.5 s with the app in front), with no search.

Write the answers to 2, 3 and 4 in "Results for this TV", with the date.

## Results for this TV

Samsung Q60AA 85" (QE85Q60AAUXXN, Tizen 2021), soundbar on ARC.

- **26 November 2026:** paired over `wss://…:8002` with `TokenAuthSupport`; volume and mute keys work. `GetVolume` 32, `GetMute` 0.
- **27 November 2026:** the app learnt `SamsungSound: Learnt: UPnP volume follows the keys=false, mute=null`. The TV's UPnP volume is the TV speakers', not the soundbar's: the keys change the soundbar and UPnP's reading stays where it was. So Home and the assistant show the Samsung's volume as unknown, and "set the TV volume to 20" is refused ("The TV can only turn the sound up or down, not to a number."), as designed. Whether mute follows its key is not known yet (`mute=null`: learnt only from a mute key press with a reading before and after; on-device test step 7). The owner had to type the TV's address, which can change on this network; finding it by SSDP and following it by id (above) is the answer to that, pending the on-device test.
