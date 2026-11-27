# The TV

The tablet talks to the household's Android TV box (a Xiaomi TV Box, "MiTV-AFKR0", Android 11) over two links on the home network. Neither uses the internet.

| | Remote protocol (always) | Debugging link ("What's playing", optional) |
|---|---|---|
| Code | `androidtv/` (`AndroidTvRemote`), `app/.../drivers/TvController.kt` | `androidtv/.../playback/` (`TvShell`, `MediaSessions`, `PlaybackLink`) |
| Protocol | Android TV Remote v2, TLS, port 6466, paired with the code the TV shows | Classic ADB over TCP, port 5555, an RSA key the TV allows once, through [dadb](https://github.com/mobile-dev-inc/dadb) 2.0.0 |
| Knows | power, the app in front, volume, mute | whether the app plays, is paused, stopped or loading; the position; sometimes the title |
| Does | every key, app launch, volume, text, power | nothing: one read-only command (below) |
| Can't know | whether anything is playing | anything the app does not put in its media session |

Control always goes over the remote protocol. The debugging link exists only because the remote protocol never reports playback.

## The command allowlist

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

## Privacy

The link stays on the home network and reads only playback state; what it reads stays on the tablet. The Privacy page says so.
