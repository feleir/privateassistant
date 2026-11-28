# Voice feedback across the room

What the screen shows from the wake phrase to the answer, readable from the hob. There are three full-screen styles and the plain assistant bar, behind one setting, with screenshots of every state. The default is **Full screen** (`VoiceFeedbackStyle.DEFAULT`), the owner's choice after seeing all three; the designer's case for Edge glow is at the end of the page.

- Setting: **Settings → Display → Voice feedback: Edge glow / Full screen / Spotlight / Bar only** (`AppSettings.voiceFeedback`; Bar only keeps just the assistant bar at the bottom). It is chosen by eye, like the theme: each choice is a card with a still picture of the screen while listening, drawn over the household's own Home layout with the same drawing code (`washOrb`, `edgeBand`, `waveform`) and colours as the real feedback ([Midnight](proposed/87-settings-voice-feedback-midnight.png), [Paper](proposed/87-settings-voice-feedback-paper.png), [narrow page](proposed/87-settings-voice-feedback-narrow.png)). The pictures are in `ui/DisplayChoices.kt`.
- Code: `ui/VoiceFeedback.kt` holds the shared state model, text, buttons and motion helpers. Each direction has its own file: `ui/VoiceEdgeGlow.kt`, `ui/VoiceWash.kt` and `ui/VoiceSpotlight.kt`. `voice/VoiceDone.kt` decides when a reply confirms an action. `AppRoot` hosts the overlay.
- Screenshots: `docs/ux/proposed/70-voice-<direction>-<state>-<palette>.png`, with `<direction>` = `edge` | `wash` | `spotlight` and `<palette>` = `paper` (day) | `night`. They are rendered by `VoiceFeedbackScreenshotTest` with the clock paused, so each frame is taken at a known point in its animation.

## One state model, three drawings

All three directions draw the same `VoiceView`, which `voiceViewOf(VoiceUiState)` derives. A direction only decides how each state looks.

| State | When (from `VoiceController`) | Headline (≥ 56 sp) | Under it | Edge glow | Full screen | Spotlight |
|---|---|---|---|---|---|---|
| Wake heard | First 700 ms of `LISTENING` | "Listening…" | — | The band blooms in from the edge (`wake`) | A ring leaves the orb | The card grows out of the mic button (280 ms) |
| Listening | `LISTENING`, `level` 0–1 at 10 Hz | "Listening…" | "Didn't catch that. Say it again." when retrying | The band thickens with the voice (18 → 118 dp), breathes when silent, and a bright patch drifts round it | The orb swells and its outline ripples with the voice; echo rings follow it | A scrolling waveform of the last 2.4 s |
| Heard | `THINKING`, transcript known | The transcript, in quotes (56 → 40 sp to fit) | "Working on it…" | A comet runs round the edge | A still orb with a circling arc | A travelling ripple of dots |
| Working | `THINKING`, recognising, or `slow` (> 3 s) | "One moment…" / "Still working on it…" | The transcript at 40 sp | as Heard | as Heard | as Heard |
| Getting ready | `THINKING` + `preparing` (cold model load) | "Getting ready…" | Transcript at 40 sp, a one-line reason, a progress bar and the seconds so far | The band fills clockwise round the screen | The arc becomes a progress ring | A progress bar |
| Done | Reply with `VoiceDone` (a tool changed something) | The reply ("Kitchen off.") at 112 sp if it fits on one line, else 56 sp | "You said: …" | The band takes the result's colour and swells once | The field takes the result's colour, the orb becomes the room's mark and pops, and one ring goes out | The card edge takes the result's colour, the mark pops, and one ring goes out |
| Answer | Reply without `VoiceDone` | The reply: 56 sp (up to 3 lines), else 40 sp (up to 6), else pages of 6 lines | "You said: …", "1 of 2 · tap for more" | A thin, still blue edge | The orb shrinks to the top | The card grows to 700 dp |
| Didn't catch | A notice with "catch" / "hear anything" | "Didn't catch that" | "Say it again. For example: …" plus Try again | A thin grey edge, ear icon | A neutral field, a grey disc with an ear | A quiet card with an ear |
| Problem | Any other notice | First sentence ("Something went wrong") | What to do next, plus Try again | Thin grey edge, outline "!" | Neutral field | Quiet card |
| Exit | Result put away | — | — | 400 ms fade back to the dashboard. The bar keeps the result until it clears | same | same |

The **done** colour follows the app's colour rules. Amber means a light came on, using the warm night edge at night. Green means a timer. Blue means the assistant did something else, including turning a light off. A grey or black "peak" would read as a failure. The mark is the room's own icon (`RoomIcons`) on a disc drawn like that room's card: an amber disc when the light is on, an outline when it is off. A small tick on the disc says the request is done.

`VoiceDone` is taken from the tool calls the assistant made, so nothing is guessed from the spoken words. A failed call, a question back ("which one?"), or a status or read request ("is there a timer?", "read the list") counts as an answer.

**Endings.** A confirmation stays full screen for 1.5 s after the tablet stops talking, or 3 s for a typed request, which is read rather than heard. Then it gives the screen back. With Edge glow, the card that changed is already visible under the overlay, and it pulses once (`Motion.kt`). A mishear or problem stays 5 s, then hands over to the bar. An answer stays until the controller clears it, at the bar's reading pace of 400 ms a word. Long answers turn their pages at that pace too, and a tap turns a page sooner. All of these times go through Android's accessibility "time to take action" (`recommendedTimeout`).

## Interrupting it while it talks

**Settings → Voice → Speech → Let me interrupt it** (under Speaking speed; the Voice page has no room left, and its Speech row says "interrupting it"), on by default: "While it talks, say the wake phrase or tap the screen to stop it and ask something else." (`AppSettings.interruptEnabled`; the listening side is in docs/SPEECH.md, "Interrupting the tablet").

- **While it talks**, the full-screen styles show **Stop and listen** (microphone icon) first and **Stop** beside it. A tap anywhere on the answer does what Stop and listen does: speech stops mid-word and the listening screen comes at once, with its tone. Stop only stops and puts the answer away, as before. A long answer's pages turn by themselves while it talks, and the count under it says only "1 of 2"; a tap no longer turns them then, and does ("tap for more") once it has finished.
- **In the bar**, the round button shows a microphone while it talks ("Stop the assistant and listen" to TalkBack); the **Stop** button beside it only stops.
- **By voice**, the wake phrase said over the answer stops it and listens as after any wake phrase, so "hey computer, what time is it" in one breath works, and the tone is left out while you are still talking.
- **Switch off**: only Stop, and a tap stops, as before this setting existed. The microphone stays shut while it talks.

Screenshots: `70-voice-wash-interrupt-paper.png`, `70-voice-interrupt-setting-paper.png`, and every `…-answer…`/`…-done…` frame taken while it talks, which now show Stop and listen.

## Listening for a follow-up

Once a spoken answer has been said, the microphone opens again without the wake phrase while the answer is still on screen. This is **Settings → Voice → Listen for a follow-up**, on by default: "After an answer, keeps listening a few seconds so you can ask more without the wake phrase." (`AppSettings.followUpEnabled`). The logic is in `voice/FollowUp.kt`. `VoiceController` opens the window, and `VoiceUiState.followUp` is true while it is open.

- **When it opens.** After the reply has been said and 300 ms of quiet for the room's echo (`FollowUp.ECHO_MS`). It never opens while the tablet is talking: then the microphone, if it records at all ("Let me interrupt it"), only listens for someone talking over it ("By speaking") and the wake phrase at a stricter bar. Talking over it stops it and opens the same kind of window at once, seeded with what was said from its start (docs/SPEECH.md, "Interrupting the tablet"). It opens only for a spoken request (wake phrase or tap), never for a typed one, and never after "Something went wrong".
- **How long.** Someone has 7 s to start speaking (`FollowUp.WINDOW_MS`). The usual voice detection then decides when they have finished, as for any request. The follow-up's answer opens the window again, up to 4 follow-ups in one conversation (`MAX_FOLLOW_UPS`). The wake phrase or a tap starts a new conversation.
- **Ending quietly.** If nobody speaks, or the recogniser makes nothing of it, the window closes. There is no notice and no tone. The answer stays or clears exactly as it would have (the clear timer waits for the window). If the models say that what was said was not a request, the conversation ends with nothing said, nothing done and nothing left on screen. That means the command model's or FunctionGemma's "nothing" (`Outcome.DECLINED`), no model to hand it to (`Route.UNAVAILABLE`), or a model answer that made no sense (`Assistant.DIDNT_UNDERSTAND`). This covers "thanks" and talk not meant for the tablet. There is no phrase list. A question back ("which one do you mean?") is a request, and it opens the window for the reply.
- **The wake phrase in the window** is removed from the transcript (`WakeSeed.strip`). Said with a request, the request counts as addressed to the tablet, so a decline is spoken. Said on its own, it starts an ordinary request with its tone.
- **Looks.** The answer or confirmation stays exactly as it was laid out. Beside **Close** at the bottom, a small five-bar meter moves with the voice next to "Listening for a follow-up…" (24 sp, secondary text). Full screen's small orb and Edge glow's thin band also respond a little to the voice. A confirmation is not put away while the window is open; its 1.5 s starts when the window closes. In the bar, the answer stays at full size with a small meter and the same words in blue under it, and the button reads **Close**. Tapping anywhere or Close ends listening and puts the answer away. On a long answer with pages, a tap turns the page first. The bar's round button only ends listening. TalkBack hears "Listening for a follow-up" once, and the answer is not read again. Screenshots: `70-voice-<direction>-followup{,-speaking,-done}-<palette>.png` for `edge`, `wash`, `spotlight` and `bar`, and `70-voice-wash-still-followup-paper.png`.
- **TV.** With the setting on, a TV with sound stays muted for the whole conversation: from the wake phrase, through working and speaking, and through every window. That way the TV is never taken as a follow-up and is not unmuted and muted again between turns. It is unmuted when the conversation goes back to waiting for the wake phrase, whatever the reason: silence, a non-request, Close, Stop, a typed request, an error, or voice stopping. With the setting off, the TV is muted only while listening, as before.
- **Privacy.** Nothing changes: the audio stays in memory on the tablet, and "Mic on" and the Android microphone indicator are on exactly while the window is open.

## Every state can be stopped

- A large **Stop** button (72 dp tall, at least 200 dp wide) is on screen in every busy state. It cancels and dismisses.
- **Tapping anywhere** does the obvious thing. It stops the assistant while it listens or works, turns an answer's page, or closes a result. The overlay also keeps a tap meant for the assistant from switching a light underneath.
- After a mishear, **Try again** reopens the microphone. **Close** is always there once the assistant has finished.

## Readable from 3 m

The overlay uses sizes from `TypeScale`. On this panel 112 sp is about 16.9 arcmin at 3 m; a 20/20 letter is about 5 arcmin.

| Text | Size | At 3 m | Compared with a 20/20 letter |
|---|---|---|---|
| Confirmation peak ("Kitchen off.") | 112 sp (`Clock`) | 16.9′ | 3.4× |
| Status words, short answers | 56 sp (`BigNumber`) | 8.4′ | 1.7× |
| Transcript, long answers | 40 sp (`Heading`) | 6.0′ | 1.2× |
| Hints, "You said", buttons | 24 sp (`State`) | 3.6′ | Below it: read up close, never needed from across the room |

The glow, orb and card each change visibly between voice levels 0, 0.4 and 0.9 (`70-voice-*-listening-level-{00,40,90}-*`), so people can see they are being heard before they can read anything.

## Night

Late in the evening (the `Night` palette at 22:00–07:00 and the dimmed window), nothing flashes:

- **Edge glow** draws the band at 70 % opacity and 75 % depth. The done swell is a third of the daytime one. Behind it, the dashboard dims to 90 %.
- **Full screen** uses the palette's own deep navy (`listeningFill` 0E2236), not a bright field. Done fields are only a 16 % tint, the halo is at 45 %, and the burst ring is faint.
- **Spotlight** dims the page to 84 % black. The card is the night card colour, and its edge is at 60 %.
- Highlights are only 10 % lighter than the base colour at night, against 30–35 % by day. A light that came on shows as the warm night edge (B8793A), never as a bright amber disc.

The window brightness stays as `ScreenBrightness` sets it for night. The overlay never raises it.

## Remove animations

With Android's "Remove animations" on (`Motion.enabled` false), there is no bloom, swell, drift, ripple, comet, crossfade or card growth. Each state is a still frame, and the states still look different: different headlines, icons and colours, an empty or filled progress bar, and a different edge depth or field colour. The voice level still shows, as five stepped bars in place of the moving glow, orb or waveform, because it is information rather than decoration. The "Getting ready" progress moves once a second. See `70-voice-<direction>-still-{listening,done}-paper.png`, plus `still-working` for `edge` and `spotlight` and `still-followup` for `wash`.

## TalkBack, lock screen, screen saver, alarms

- The overlay is a pane titled "Assistant". The headline block is a polite live region whose description announces each new state once: "Listening", "Heard: … Working on it.", the reply, or the notice. Stop, Try again and Close are real buttons. The tap-anywhere layer is invisible to TalkBack.
- The overlay sits in `AppRoot`, outside onboarding. It therefore shows over the lock screen like the dashboard it covers. When the wake phrase ends the screen saver, `ClockDream` ends on `LISTENING` and the dashboard comes forward already listening, so the overlay is there in the first frame with its wake bloom.
- A ringing timer, alarm or reminder always wins. The overlay hides while anything rings, so the ringing screen and its Stop button are never covered.
- The wake acknowledgement takes one frame. The overlay has no enter fade, and the edge, field or card is drawn on the first frame after `phase` becomes `LISTENING`. That is usually under 50 ms after the wake detector fires, and the chime plays at the same time.

## The three directions

**A. Edge glow.** The dashboard stays, dimmed to a backdrop with a clear area in the middle for the words. A soft band of blue light runs round the whole edge of the screen. It grows with the voice, carries a comet while the assistant works, fills round the screen while the model loads, and turns amber, green or blue for one swell when something is done. *Strengths:* the edge is visible from anywhere in the kitchen, even out of the corner of an eye. The dashboard keeps its place, so you see the Kitchen card go off behind "Kitchen off." It is the least light at night. *Weaknesses:* the dimmed dashboard is still faintly there behind the words. By day on Paper, a blue band on cream is softer than a full field.

**B. Full screen.** A full-bleed field in the state's colour, with one large orb whose outline ripples with the voice. The field turns warm for a light that came on and green for a timer. *Strengths:* the strongest signal and the cleanest page for the words. *Weaknesses:* every "kitchen off" becomes a change of mode that hides the dashboard, including the card that changed. At night a whole screen of navy is the most light of the three. On Paper the "off" field is plain white.

**C. Spotlight.** The page darkens and a large card grows out of the microphone button. Inside it are a waveform of the voice, then the transcript, then the answer. *Strengths:* it is clear where the card came from and where it goes back to. The waveform is the most literal "it hears me". *Weaknesses:* a modal card in the middle limits the room for long answers. By day on Paper, the dark page turns a bright kitchen screen dark for every request. The card's edge is the only state colour, which is weaker from 3 m than an edge or a field.

## The case for Edge glow

The designer recommended Edge glow; the owner chose Full screen. The case, kept for the next time the default is weighed:

1. **It works from across the room without taking over.** The whole perimeter, about 6,000 dp of edge, moves with the voice. That shows in peripheral vision from the hob, while the big words in the middle carry the meaning.
2. **The peak lands where the change is.** With the dashboard still under the overlay, "Kitchen off." appears over the Kitchen card as it turns off, and the existing card pulse finishes the story. In Full screen the card that changed is hidden. In Spotlight it is under a dark page.
3. **It is calm at night.** It emits light only at the edges, never a full field, and it dims further on the night palette.
4. **It keeps one meaning per colour.** The band's colour is the state's colour (blue for the assistant, amber for a light that came on, green for a timer), as everywhere else in the app.

Full screen is the better choice for anyone who is far away or has poor sight. Spotlight suits people who want voice to feel like a dialog. Both are one tap away in Settings.

## Tried on the tablet (25 November 2026, Edge glow, Midnight after 22:00)

Three typed requests were sent through the bar's Type path: "what time is it", "set a timer for ten minutes" and "cancel the timer". No speech, light or TV commands were used.

- The overlay was on screen in the first captured frame after Enter, with the fast path answering in about 150 ms.
- The answer "It's 10:27 PM." showed at 56 sp over the dimmed dashboard with a thin blue edge. From across the room it was the only thing to read.
- "Timer set for 10 minutes." showed with the green timer disc and a green edge. The timer card was already visible on the dimmed dashboard behind it, and was still there once the overlay faded.
- "Timer cancelled." came out at the 112 sp peak size on one line, with a blue disc. The timer card had gone when the dashboard came back.
- While the keyboard was closing, one frame laid the overlay out above it; the next frame was centred.
- A typed confirmation went away after 1.5 s, which was too soon for something that is only read. Typed confirmations now stay 3 s.
- An answer that was not being spoken offered **Stop**. It now offers **Close**, and Stop appears only while the tablet is talking.
- Not tried live: the wake phrase and listening by voice (no speaking near the tablet). Those states are covered by the screenshots and by the `level` flow, which the microphone loop already updates every 100 ms.
