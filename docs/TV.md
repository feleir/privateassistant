# The TV

The tablet talks to the household's Android TV box (a Xiaomi TV Box, "MiTV-AFKR0", Android 11) over two links on the home network, and, for volume and mute, to the Samsung TV the box is plugged into (a Q60AA 85", QE85Q60AAUXXN, Tizen 2021), which passes its sound to a soundbar on ARC. None of it uses the internet.

| | Remote protocol (always) | Debugging link ("What's playing", optional) | Samsung TV ("TV sound", optional) |
|---|---|---|---|
| Code | `androidtv/` (`AndroidTvRemote`), `app/.../drivers/TvController.kt` | `androidtv/.../playback/` (`TvShell`, `MediaSessions`, `PlaybackLink`) | `samsungtv/` (`SamsungTvRemote`, `RenderingControl`, `SamsungSound`), `app/.../drivers/SamsungSoundController.kt` |
| Protocol | Android TV Remote v2, TLS, port 6466, paired with the code the TV shows | Classic ADB over TCP, port 5555, an RSA key the TV allows once, through [dadb](https://github.com/mobile-dev-inc/dadb) 2.0.0 | Samsung's remote WebSocket, TLS, port 8002, a token the TV hands out once Allow is chosen; UPnP RenderingControl, plain HTTP, port 9197, no pairing |
| Knows | power, the app in front, the box's own volume and mute | whether the app plays, is paused, stopped or loading; the position; sometimes the title | the TV's volume (0..100) and mute, if they follow its keys (below) |
| Does | every key, app launch, the box's volume, text, power | nothing: one read-only command (below) | volume up, volume down, mute; an exact volume over UPnP |
| Can't know | whether anything is playing | anything the app does not put in its media session | what the soundbar does, if UPnP reports the TV's own speaker |

Control goes over the remote protocol, except volume and mute, which go to the Samsung while it is paired and answering. The debugging link exists only because the remote protocol never reports playback.

## The debugging link: the command allowlist

The debugging link has shell rights on the TV, so what it may run is fixed in code: `TvReadCommand` in `androidtv/.../playback/TvShell.kt` has one entry, and `DadbTvShell` checks the text again before it goes out.

| Command | Why |
|---|---|
| `dumpsys media_session` | Lists each media session: its app, `active`, `PlaybackState {state=…, position=…, updated=…}` and metadata |

Nothing else is ever sent: no key events, installs, file copies, settings or other shells. Tests pin this (`TvShellTest`): the allowlist is exactly that line, the real dadb client opens nothing but `shell,v2,raw:dumpsys media_session` against a fake adbd, and only `TvShell.kt` imports dadb and calls nothing on it but `shell()`. dadb is an `implementation` dependency of `androidtv`, so the app module cannot reach it at all. Mute is not read here: the remote protocol's mute flag matches the TV's own (`dumpsys audio`, checked on the box).

## What the app does with it

- **Home** (every layout's TV card, Clock first's TV line, the remote panel): playing or loading shows **Pause** and sends the PAUSE key; paused, stopped or nothing playing shows **Play** and sends PLAY. Only when the state is not known (the link is off or not set up) is it the combined **Play/pause** sending the toggle. After a tap the button shows the expected state at once; the next reading confirms it, and if the TV never follows the key the real state is back after 4 s. The line reads "TV · Netflix · paused", "· playing" or "· loading", and "· muted" when the TV is muted; Mute becomes **Unmute** while muted.
- **Assistant** (`control_tv` in `core/.../HomeTools.kt`): with the state known, "pause" on a paused TV answers "It's already paused." without sending anything ("It's already playing.", "Nothing is playing on the TV." likewise); otherwise the discrete key is sent and the reply waits up to 3 s for the TV to report the change: "Paused." only if it did, else "I pressed pause, but the TV is still playing." The toggle becomes the key that is needed. With the state unknown, keys and replies are as before. `home_status` says "Netflix is paused on the TV.", "The TV is playing The Crown on Netflix.", "… Nothing is playing.", "It's muted." Which tool to call stays with the models; only the tool's execution uses the state.
- **Stop on apps that can't stop**: each session advertises its actions (`actions=` in the dump, PlaybackState.ACTION_*). YouTube (382) and Netflix (1049468) don't offer stop and ignore the key; Prime Video does. When the app in front offers no stop, "stop the TV" pauses it instead: "Paused. YouTube can only pause, not stop." This is read from the TV, not a list of apps. Fixtures: `androidtv/src/test/resources/media_session/android11-{netflix,youtube}-{playing,paused}.txt` (27 November, the household's box; YouTube's title replaced).
- **The session that matters** (`MediaSessions.nowPlaying`): the TV's current app's session (an active one with a state first); else the most recently updated playing one (music behind the home screen). State 0 on the app in front reads as stopped: after Stop, Prime Video stays in front with state 0 (seen on the box). Titles that only name the app ("PrimeVideo") are dropped.

## Switching the TV off with the box (HDMI-CEC)

"Turn off the TV" sends the box's power key over the remote protocol, so only the box sleeps unless the box is set to switch the TV off with it. On the household's Xiaomi box (Android 11) that setting was off (`hdmi_control_auto_device_off_enabled=0`): the physical remote switches the Samsung off (by IR) and the TV then puts the box to sleep over CEC, which is why the remote turned both off and the app only the box. Turning on works without it: the box wakes the TV with `<Text View On>` (one-touch play is on).

The box ignores `KEYCODE_TV_POWER` (tried 27 November: no CEC message, box stayed awake), so the fix is the box's own setting, turned on 27 November from the laptop:

```
adb -s <box>:5555 shell settings put global hdmi_control_auto_device_off_enabled 1
```

(or on the box: Settings → Device preferences → Inputs → HDMI-CEC → "Device auto power off", wording varies). After it, "turn off the TV" from the tablet sent the box to sleep and the box sent `<Standby>` to the TV: both went off. Side effect: whenever the box sleeps on its own (its idle timer), the TV goes off too. Set it back to 0 to undo. A reset box needs this again; the app cannot set it (its link to the box is read-only, `dumpsys media_session` only).

## Polling

Only while the remote protocol is connected and says the TV is on; stopped as soon as it is off. Every 2.5 s while the app is in front or the assistant is listening, every 15 s otherwise, every 0.5 s for 4 s after a play, pause, stop, next or previous key. One connection is kept open between reads.

## Setup (Settings → TV → What's playing)

Off until set up. The steps, as the app shows them:

1. On the TV, open Settings → Device Preferences → About, and press Build 7 times until it says you are a developer.
2. Go back to Device Preferences → Developer options. Turn on USB debugging, and Network debugging (it may be called ADB debugging).
3. Press Connect here. On the TV, tick "Always allow from this computer" and choose Allow.

The tablet's key is generated once and kept in the app's private storage (`files/drivers/tv-link/adbkey`). "Disconnect and forget the key" turns the link off and deletes it; Developer options → "Revoke USB debugging authorizations" removes it from the TV too.

Android 11's pairing-code **Wireless debugging** (TLS, `_adb-tls-pairing._tcp`) is not supported: dadb has no TLS transport. The household's box offers classic network debugging on port 5555 (seen on 26 November 2026), which is what this uses. A TLS transport would be another `TvShell`.

## Failure modes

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

## Ducking: the box's own volume while listening

While the assistant listens, the box's own music volume (STREAM_MUSIC, 0..15) is lowered and then put back. It used to send the mute key. The box's volume is what the room hears through the TV and the soundbar: on 26 November 2026, with Netflix playing, 15 → 9 for 3 s was clearly quieter, the owner said. The box reports its level, maximum and mute over the remote protocol (`remote_set_volume_level`, `AndroidTvRemote.volumeInfo`, which matched `dumpsys audio` on the box), and its volume keys change STREAM_MUSIC (`adjustSuggestedStreamVolume` in its `dumpsys audio`). So this needs nothing from the Samsung and is exact.

- **How far:** to 60 % of the level (`TvRules.DUCK_FRACTION`), and at least 2 steps down (`DUCK_MIN_STEPS`): 15 → 9, 10 → 6, 5 → 3, 3 → 1. A share rather than a fixed number of steps keeps a quiet TV from going silent and a loud one from staying loud. 15 → 9 is the step the owner tried.
- **How:** volume keys, one at a time, each waiting for the box to report the new level (`AndroidTvRemote.setVolume`). Lowering from 15 takes about six key presses; the box shows its volume bar meanwhile.
- **Restore:** to exactly the level from before, but only if the level is still where ducking left it. If someone changed the volume while the assistant listened (the remote, or "volume up" going to the box), theirs stands.
- **Kept across a crash:** the level from before is written to settings (`AppSettings.tvDuck`) before the first key. After a crash or restart mid-duck, the next time the box is connected, on and reports its volume, the level is put back (`TvDuck.resume`). A crash part-way down restores from anywhere on the way down.
- **Mute as the fallback:** only when the box reports mute but no usable level, or when its keys do not move the level (a fixed-volume output). As before, it then mutes only a box that is on and not muted, and unmutes only if it is still muted.
- **Left alone:** a box that is off, not reported, muted by someone, or at level 0.
- **Only the latest call counts:** listening stopping half-way through the lowering stops it there and restores from there; listening starting again half-way through a restore stays where it got to. Everything runs under one lock (`TvDuck`), and the box's own volume commands wait for it, so "volume up" said right after listening applies after the restore, from the household's level.

Unit tests: `TvSoundTest` (app; ducking against a fake box), `DriverRulesTest` (the rules), `AndroidTvRemoteEndToEndTest.setVolumeStopsWhenToldTo`.

## The Samsung: volume and mute

**Why.** "Turn the TV volume up", "mute the TV" should change what the room hears. Volume keys sent to the box change only the box's own volume (`adjustSuggestedStreamVolume` in its `dumpsys audio`), and nothing goes out over HDMI-CEC: the box's CEC history showed no `<User Control Pressed>` (tested 26 November 2026). So the box cannot reach the soundbar. The Samsung can: its remote's volume keys go to the soundbar over ARC.

**Routing** (`TvSoundRouter`, `TvRules.soundOp`). The TV's commands that are volume or mute (`AdjustVolume`, `SetVolume`, the `VOLUME_UP`, `VOLUME_DOWN` and `MUTE` keys from Home and the remote panel) go to the Samsung while it is paired, answering and still allows the tablet. Otherwise, or if it stops answering before anything was sent, they go to the box as before. Routing is by command, never by words: which tool and arguments stays with the models. Ducking stays on the box (above).

**Pairing** (Settings → TV → TV sound). There is no discovery: the box is found by mDNS (`_androidtvremote2._tcp`), but the app has no SSDP, and Samsung's mDNS names vary by year, so the TV's address is a setting next to the box's. Type it (the TV shows it in Settings → General → Network → Network Status → IP Settings), press **Connect the Samsung TV**, and choose **Allow** on the TV with its remote. The app first reads `http://<tv>:8001/api/v2/` to check that a Samsung answers there (its name, model and `TokenAuthSupport`), then opens `wss://<tv>:8002/api/v2/channels/samsung.remote.control?name=<base64 "Home tablet">`. The TV shows its prompt; Allow answers `ms.channel.connect` with a token, Deny answers `ms.channel.unauthorized`. The token is kept the way the box's pairing is: a file in the app's private storage (`files/drivers/samsung/token`, beside `files/drivers/tv/`), written to the disk and then renamed over the old one. The address, the TV's name and "paired" are in settings. **Forget the Samsung TV** deletes the token; the TV's own list of devices (Settings → General → External Device Manager → Device Connection Manager → Device List) removes it there too. A token belongs to one TV: connecting to another address deletes it first. If the TV gets a new address, type the new one and connect again (a DHCP reservation in the router avoids that).

**Keys.** One connection per burst: connect with the token, wait for `ms.channel.connect`, send `{"method":"ms.remote.control","params":{"Cmd":"Click","DataOfCmd":"KEY_VOLUP","Option":"false","TypeOfRemote":"SendRemoteKey"}}` per key 250 ms apart, close. With a token the TV knows, it answers at once; silence for 4 s means it is asking on screen again, and the key is not sent (Settings says to connect again). KEY_POWER is not used: power stays with the box, whose HDMI-CEC already switches the TV.

**State.** UPnP RenderingControl at `http://<tv>:9197/upnp/control/RenderingControl1`, `GetVolume` and `GetMute` (InstanceID 0, Channel Master), read every 2.5 s while the app is in front or the assistant listens (at once when listening starts), every 30 s otherwise, and again after each key. Home and the assistant use this mute state, so "mute" on a muted TV answers "The TV is already muted." and mute and unmute are not blind toggles.

**Which level UPnP reports is not known yet.** On 26 November 2026 `GetVolume` returned 32 and `GetMute` 0, but whether that is the soundbar's level over ARC or the TV's own speaker's was not checked. The app works either way. After each burst of keys it reads UPnP again: if the reading moved with the keys, it follows them (`SoundTracking`, kept in settings as `samsungVolumeFollowsKeys` and `samsungMuteFollowsKeys`). If it did not move (read twice, 0.7 s apart), the reading is the TV's unused speaker. Then Home and the assistant show the volume and mute as unknown rather than wrong: "mute" sends the key and says "I've pressed mute on the TV." The keys still work, because they go where the TV's remote sends them.

**"Set the TV volume to 20"** (`set_volume`, percent) becomes UPnP `SetVolume` with the same number, since the TV's scale is 0..100. It is used unless UPnP was seen not to follow the keys. Then it answers "The TV can only turn the sound up or down, not to a number." **Needs the device check:** whether `SetVolume` changes the soundbar or only the TV's speaker.

**Steps.** "Turn it up" is 3 key presses (the tool's default), as on the box. On the TV's 0..100 scale that is a smaller change than 3 of the box's 15 steps. If it is too small in the room, change the default in the tool rather than add rules.

**No libraries.** The WebSocket (RFC 6455) and HTTP are small and spoken over plain sockets. The TV's certificate is self-signed and accepted as the box's is (the household's LAN; what goes over it is a token and volume keys). Android's cleartext-HTTP policy covers its HTTP clients, not sockets. Tests run against a fake TV (`FakeSamsungTv`), over plain sockets and TLS with a self-signed certificate, with SOAP answers in the TV's format (`samsungtv/src/test/resources/samsung/`).

### Failure modes

| Settings says | When | What volume does |
|---|---|---|
| Not connected: volume changes the box's own volume | never paired | goes to the box |
| Looking for the TV… | Connect the Samsung TV pressed, or the app just started | goes to the box until the first reading |
| On the TV, choose Allow with its remote | the prompt is on the TV | goes to the box; waits 45 s for Allow |
| Connected — volume and mute go to the TV | paired and UPnP answers | goes to the Samsung |
| The TV isn't answering. Volume goes to the box until it does. | the TV is off, in standby, or has a new address | goes to the box; read again every 2.5 s or 30 s |
| The TV no longer allows this tablet. Press Connect the Samsung TV and choose Allow. | the TV forgot the token (silence or `ms.channel.unauthorized` on connect) | goes to the box |
| Not allowed on the TV / Nobody answered on the TV | Deny chosen, or no answer to the prompt | goes to the box |
| No Samsung TV answered at that address | nothing, or not a Samsung, at the address | goes to the box |

A key burst that breaks after the first key has gone out is not repeated on the box: the reply says "The TV didn't respond."

## On-device test: ducking and TV sound

With the owner, the box and the Samsung on, the soundbar on, and Netflix playing. A laptop with `adb logcat -s TvController SamsungSound` helps but is not needed.

1. **Ducking.** Note the box's volume (its volume bar; `adb shell dumpsys audio | grep -A3 "STREAM_MUSIC"` on the box should say 15). Say the wake phrase and a request. While the assistant listens the sound drops audibly and the box's bar goes down to 9, not to mute. When the answer is spoken it is back at 15 exactly. Repeat with the box at 10 (expect 6 while listening).
2. **Someone changes it while ducked.** Say the wake phrase, and while it listens press volume up twice on the box's remote (9 → 11). After the answer, the volume stays at 11, not 15.
3. **Crash mid-duck.** Say the wake phrase, and while it listens run `adb shell am force-stop --user 10 dev.privateassistant.app`. The box stays at 9. Open the app again: once the TV shows Connected, the box goes back to 15 by itself.
4. **Pair the Samsung.** Settings → TV → TV sound: type 192.168.68.54, press Connect the Samsung TV, choose Allow on the TV. Settings shows "Samsung Q60AA 85" and "Connected — volume and mute go to the TV".
5. **Volume.** Say "turn the TV volume up". The soundbar's level goes up (the TV shows the soundbar's volume), and the box's own bar does not move. Then "turn the TV volume down". Note how big 3 steps feels (the default amount).
6. **Which level UPnP reports.** After step 5, `adb shell run-as dev.privateassistant.app --user 10 cat files/settings.json | grep samsung` shows `"samsungVolumeFollowsKeys": true` or `false` (the log says `Learnt: UPnP volume follows the keys=…` under the tag SamsungSound; Settings → Tablet & privacy → Share diagnostics has it too, on the "tv sound (samsung)" line). Write down which, and whether Home's TV volume follows the soundbar. With `false`, Home shows no volume level; that is expected.
7. **Mute.** Say "mute the TV": the soundbar goes quiet. Say "mute the TV" again: "The TV is already muted." if mute follows the keys (`mute=true`), else "I've pressed mute on the TV." and it unmutes (record which). "Unmute the TV" brings the sound back. Tap Mute on Home's TV card: same.
8. **An exact level (needs this check).** Say "set the TV volume to 20". Note whether the soundbar changes to 20, only the TV's own speaker level changes (nothing audible), or the reply says it can only turn up or down (with `volume=false`).
9. **Fallback.** Switch the Samsung off at the wall, or unplug its network, and wait 30 s. Settings says "The TV isn't answering…". "Turn the TV volume up" then moves the box's own bar. Back on, it goes to the Samsung again within 30 s (2.5 s with the app in front).
10. **Ducking with the Samsung paired.** Repeat step 1: ducking still moves the box's bar, not the soundbar's level.
11. **Forget.** Settings → TV → TV sound → Forget the Samsung TV: volume goes to the box again.

Write the answers to 6, 7 and 8 here, with the date.

## Privacy

The link stays on the home network and reads only playback state; what it reads stays on the tablet. The Privacy page says so. The Samsung link stays on the home network too: it sends volume and mute keys and reads the volume, and the token stays in the app's private storage. The diagnostics report leaves out the TV's name and address.
