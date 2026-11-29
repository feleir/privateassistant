# Searching and playing on the TV from the tablet: a proposal

The owner asked: "can we include searching on the TV from the tablet, e.g. search new movies, and it triggers that on
Netflix/Prime Video or where it can, and then gives me the option for playback?"

This was research and a design (no request went to the box, the Samsung or the tablet); what was decided and built
since is in the next section. Everything about this TV below comes from [TV.md](TV.md); everything else is from the pages linked, read on
29 November 2026. **[D]** marks what a vendor documents, **[C]** what a forum or GitHub project reports, **[U]** what
nobody has confirmed. A [U] item must be tried on the real TV before anything relies on it.

## The owner's decisions (29 November 2026)

The plan was approved with three changes. Where the sections below say otherwise, these stand:

1. **No catalogue and no outside service.** Phase 2 is dropped: no Streaming Availability API, no TMDB, no Wikidata, no
   household key, no new host. The TV box's own installed apps and its own search are the source of truth, and results
   and choices appear on the TV's screen. Sections 2 and 3's Watch panel, cards, `find_to_watch` and `watch_on_tv`,
   and open questions 1–5 and 8, are not being built.
2. **No developer tools on the TV for new features.** Only the normal remote protocol: keys, text input (IME) and app
   links. The existing read-only "What's playing" link is kept, and "what's on the TV" may read it.
3. **Phases 1 and 3 are combined.** The tools, the driver and the remote panel's field are built now:
   `search_tv(query, app?)` and `tv_status()` (docs/TV.md, "Search on the TV, and what's on it"). They are taught to
   FunctionGemma in a later round (data v7); until a v7 file ships, the shipped v6 file is never given them.

**Next step:** the probes on the TV, now listed in [TV.md](TV.md) ("Still to probe on the TV"). Their results go into
the per-app table `core/src/main/resources/tv/search.json` (verified or failing links, what SEARCH opens in each app),
which needs no code change. The proposal's probes 4 (Netflix title pages and profiles), 7 (title pages) and 9 (voice)
belong to the dropped parts and are not needed.

## Summary and recommendation

**Yes, in three phases. "Search on the TV" is nearly free and needs no new data source. "What's new on Netflix",
with cards and Play on TV, needs a catalogue that each household signs up for itself.**

1. **Phase 1: "Search on the TV", by touch, no catalogue (about 3 days of work and 1 hour on the TV).**
   - The tablet already speaks the TV remote protocol's text messages. `AndroidTvRemote.sendText` exists and
     `Command.TypeText` reaches it, but nothing in the app sends it yet.
   - Add a "Type on the TV" field and a **Search on the TV** button to the remote panel. The button opens the box's
     own search, waits until the TV reports a focused text field, types the words and presses Enter.
   - Google TV's own search then does the hard part: what is on, on which service, in the household's country, with
     its own "Watch on Netflix" buttons. That covers "find The Bear" for every service the box knows.
   - Where an app has a search link that works on this box (YouTube and Netflix are candidates, both [U]), "Search
     Netflix for …" goes straight to that app.
   - No new internet host. No key. Nothing new leaves the tablet. The TV sends the words to Google, as it would if
     they were typed with its own remote.
2. **Phase 2: a catalogue on the tablet, with cards and "Play on TV" (about 7 days).**
   - The recommended source is the **[Streaming Availability API](https://www.movieofthenight.com/about/api)**
     (Movie of the Night):
     - per-country availability in 65 countries;
     - direct links to each title on each service;
     - a free plan of 1,000 requests a month, "No payment information required";
     - commercial use allowed and caching "as long as you need".
   - The household registers its own free key. Turning it on is a separate opt-in that names the host.
   - **TMDB is not recommended.** Its API terms forbid use "in connection with … a machine learning (ML) or
     artificial intelligence (AI) based Application", which this app is (§1.C). They also count LLM
     "query-response systems or chatbots" among commercial uses (§2.A). JustWatch has no public API and forbids
     scraping.
   - Its full terms page did not render for us and must be read before building (open question 1).
3. **Phase 3: by voice (about 8–10 days, including one FunctionGemma training round).**
   - Two new tools, `find_to_watch` and `watch_on_tv`, in data v7, judged against the shipped v6 file on the usual
     bar.
   - The command model does not change at first: these requests are `other` and go to FunctionGemma.
   - Results are external text (`untrustedOutput`), so "play it" and "the second one" are resolved by code from the
     cards on screen, never by handing titles back to the model.

**What works reliably, and what doesn't** (details in [Feasibility and risks](#4-feasibility-and-risks)):
- **Reliable:**
  - opening an app;
  - typing into a focused text field;
  - YouTube `watch?v=` playback [D];
  - a Netflix title page with `?source=30` [D].
- **Fragile:**
  - search links into apps [U];
  - Prime Video, Disney+ and HBO Max title links [C/U];
  - starting playback anywhere but YouTube;
  - Netflix's "Who's watching?" screen;
  - the SEARCH key, which newer Google TV builds send to a voice-only Gemini panel [C].
- **Not proposed:**
  - the TV's voice search fed with the household's own voice (it works in a client library [C], but it sends the
    household's voice to Google);
  - launching the Samsung's own apps (that switches the TV away from the box);
  - scraping any service.

## 1. Triggering search and playback on the TV

### 1.1 What the protocol can do, and what our client has

| Message | Protocol (field) | In `androidtv/` now | What it is for here |
|---|---|---|---|
| `remote_app_link_launch_request` | 90, one string `app_link` | `AndroidTvRemote.launchApp` (`RemoteAppLinkLaunchRequest`); used for "open Netflix" | deep links: a title, a search, a video |
| `remote_ime_batch_edit` | 21 | `AndroidTvRemote.sendText` (inserts at the cursor) | typing a query into the TV's or an app's search box |
| `remote_ime_key_inject`, `remote_ime_show_request` | 20, 22, sent by the TV | handled: the current app, and the IME and field counters | knowing that a text field has focus, and in which app |
| `remote_voice_begin` / `_payload` / `_end` | 30–32 | encoded and decoded (`RemoteMessages.kt`); `Feature.VOICE` is defined but never turned on; no voice session | handing audio to the TV's own voice search |
| `remote_key_inject` | 10 | every key, including `SEARCH`, `ENTER`, `DPAD_CENTER` | opening search, submitting, pressing Play |

- **The counters are already right.** Our client takes the IME and field counters from `remote_ime_key_inject` and
  `remote_ime_show_request`, as androidtvremote2 now does. That fix ([issue #51](https://github.com/tronikos/androidtvremote2/issues/51),
  8 November 2026) made typing into the Google search box work on Sony and Sharp TVs [C].
- **What the TV does with `app_link` is not published.** Everything points to a plain `ACTION_VIEW` on the URI,
  resolved by the app that claims it ([HA deep-linking guide](https://community.home-assistant.io/t/android-tv-remote-app-links-deep-linking-guide/567921)) [C].
  - It explains why `market://launch` stopped working: the Play Store resolves it, and the Play Store changed
    ([androidtvremote2 #46](https://github.com/tronikos/androidtvremote2/issues/46): "The change is on the Google
    side") [C]. That matches the box ignoring it (`TvAppCatalog.LAUNCH_ORDER`).
  - `intent:#Intent;…;end` URIs did not work for one reporter, and the maintainer said "You can only send URLs"
    ([#17](https://github.com/tronikos/androidtvremote2/issues/17)) [C/U]. So there is no known way to send
    `ACTION_SEARCH` with a query, or the `START_PLAYBACK` extra.

### 1.2 Per service: links that work over the remote protocol

| Service (package) | Opens the app | Title page | Starts playback | Search with a query |
|---|---|---|---|---|
| **Netflix** (`com.netflix.ninja`) | `https://www.netflix.com/title` (in use; opens Netflix on the box) | `https://www.netflix.com/title/<id>?source=30` **[D]**. "Without it, the app opens, but shows or resumes the last watched title" ([HA](https://www.home-assistant.io/integrations/androidtv_remote/)) | `/watch/<id>` failed over the remote protocol in a 2023 report; it works over ADB with an explicit activity [C] | `https://www.netflix.com/search?q=<q>`: in the app's manifest according to [multistream](https://github.com/Nerwyn/universal-remote-card), not tried on a TV [U] |
| **Prime Video** (`com.amazon.amazonvideo.livingroom`) | `https://app.primevideo.com` [D, HA] | `https://app.primevideo.com/detail?gti=<id>` [C]; one user could not open it on a Google TV Streamer or a Shield [C] | none known [U] | none known [U] |
| **YouTube** (`com.google.android.youtube.tv`) | `https://www.youtube.com`, `vnd.youtube://` [D, HA] | – | `https://www.youtube.com/watch?v=<id>` plays [D, HA] | `https://www.youtube.com/results?search_query=<q>`: not found working on TV [U] |
| **Disney+** (`com.disney.disneyplus`) | `https://www.disneyplus.com` [D, HA] | `https://www.disneyplus.com/browse/entity-<id>` or `disneyplus://<id>` [C]; Plex users report Disney links landing on its home page [C] | none known [U] | none known [U] |
| **HBO Max** (`com.wbd.stream`) | `https://play.hbomax.com` [C] | `https://play.max.com/video/watch/<uuid>` is a web pattern, not shown on TV [U]; links broke at the Max rebrand [C] | profile screen blocks it until OK is pressed [C] | none known [U] |
| **The box's own search** (Google TV) | – | – | – | `android.search.action.GLOBAL_SEARCH` with a `query` extra is Google's documented test command, over ADB ([blog](https://android-developers.googleblog.com/2017/10/video-playback-with-google-assistant-on.html)) [D]. No URL form is known; [universal-remote-card](https://github.com/Nerwyn/universal-remote-card) says the remote protocol "does not work for global search" and uses ADB instead [C] |

- **Playback, as Android defines it.** An app starts playing only when told
  `android.intent.extra.START_PLAYBACK=true` ([Android blog, 2017](https://android-developers.googleblog.com/2017/10/video-playback-with-google-assistant-on.html))
  [D]. A URL cannot carry that extra.
- **Over this protocol, Play on TV means three steps:**
  1. open the title page;
  2. wait for the app to be in front;
  3. press `DPAD_CENTER` on its focused Play button.

  The "What's playing" link (`MediaSessions`), when it is set up, confirms that playback started. Without it, the
  reply says "It's open on the TV" rather than "Playing".
- **Profiles.** A cold Netflix start shows "Who's watching?" when the household has several profiles. HBO Max does
  the same [C]. Whether Netflix goes on to the title after a profile is chosen is not known [U]. Media Actions asks
  partners to keep the deep link through sign-in ([behaviour](https://developers.google.com/actions/media/watch-actions-behavior))
  [D], but says nothing about profile screens.
- **Our ADB link is read-only and stays that way.** `TvReadCommand` allows exactly `dumpsys media_session`
  ([TV.md](TV.md), "The command allowlist"). An `am start` there would make global search and playback easy. It
  would also break the promise that the tablet never runs anything on the box. Not proposed.

### 1.3 Typing into the TV's search box (IME)

- **How it works.** `remote_ime_batch_edit` with `RemoteEditInfo(insert=1, RemoteImeObject(start=len, end=len,
  value=text))` and the two counters. This is what androidtvremote2's `send_text` does, and what ours does
  ([remote.py](https://raw.githubusercontent.com/tronikos/androidtvremote2/main/src/androidtvremote2/remote.py)) [C].
- **It needs a focused text field.** Text "is delivered to whichever input field is currently focused"
  ([HA](https://www.home-assistant.io/integrations/androidtv_remote/)) [D]. An app's own on-screen keyboard can
  conflict with it [D].
- **The global search box appends text** while Spotify's replaces it
  ([#32](https://github.com/tronikos/androidtvremote2/issues/32)) [C]. A second search should first select and
  replace the field's text: a batch edit with `start=0`, `end=<old length>`.
- **Netflix's search has its own letter grid** and may have no IME field at all [U]. YouTube's sent zero counters
  in #51 [C].
- **Knowing the field has focus.** The TV sends `remote_ime_show_request` (or a key inject with a field counter)
  when a field gains focus. Today the client only stores the counters. Phase 1 exposes them as a state, so "Search
  on the TV" types only once a field is focused, and says so if none is.
- **The SEARCH key.** On Android 11 Google TV it opens the search or Assistant. On newer Google TV builds it opens a
  voice-only Gemini panel ([universal-remote-card 4.12.3](https://github.com/Nerwyn/universal-remote-card/releases/tag/4.12.3))
  [C]. If the box does that, the other way in is the Search tab of the Google TV home, reached with keys [U].

### 1.4 Handing the query to the TV's own voice search

- **Implemented in androidtvremote2 0.3.0** ([PR #35](https://github.com/tronikos/androidtvremote2/pull/35), 1 November
  2025) [C]. The flow:
  1. turn the VOICE feature on;
  2. send `KEYCODE_SEARCH`;
  3. the TV answers `remote_voice_begin(session_id)` within 2 s;
  4. echo it back;
  5. stream `remote_voice_payload` chunks;
  6. send `remote_voice_end`.
- **The audio** is 16-bit mono PCM at 8 kHz, in chunks of at most 20 KiB. Smaller chunks are zero-padded to 8 KiB.
- **Caveats.** It was tested only on an Nvidia Shield. Where the audio goes depends on the TV's SEARCH handler:
  Assistant, Google TV search, or Gemini [U].
- **Not proposed for phases 1–3.**
  - It works only as well as the TV's recogniser, and it gives the tablet no result.
  - Sending the household's recorded voice would be a new privacy step: voice to Google, through the TV.
  - If ever tried, the tablet should send its own synthesised speech of the words (Piper, resampled to 8 kHz), not a
    recording. It is about 1 day of work in `androidtv/`, as an experiment behind a developer switch.

### 1.5 The Samsung TV (briefly)

- **Launching an app with a link.** Samsung's remote WebSocket can launch an app with a deep link:
  `{"event":"ed.apps.launch","to":"host","data":{"action_type":"DEEP_LINK","appId":"3201907018807","metaTag":"…"}}`
  ([samsungtvws](https://github.com/xchwarze/samsung-tv-ws-api)) [C]. Without a link, it is
  `POST http://<tv>:8001/api/v2/applications/<appId>`
  ([HA forum](https://community.home-assistant.io/t/control-samsung-tv-application-netflix-youtube/798750)) [C].
- **App ids** [C]: Netflix `3201907018807` (older `11101200001`), YouTube `111299001912`, Prime Video
  `3201910019365`, Disney+ `3201901017640`.
- **Formats.** The `metaTag` formats for a title (Netflix `m=<id>…`, YouTube `v=<id>`) are not confirmed anywhere
  [U].
- **Not proposed.** This household watches through the box. A Samsung app would switch the TV off the box's HDMI
  input, and each Samsung app needs its own sign-in. The `samsungtv/` link is also deliberately volume and mute only
  ([TV.md](TV.md)).

## 2. Finding "new movies" and where to watch them

### 2.1 The sources compared (29 November 2026)

| Source | Key | Cost | Availability per country | Deep links | Terms for this app | Fit |
|---|---|---|---|---|---|---|
| **Streaming Availability API** ([about](https://www.movieofthenight.com/about/api), [pricing](https://www.movieofthenight.com/about/api/pricing)) | the household's own, free sign-up | free: 1,000 requests a month, "No payment information required"; then $49 for 25k | yes, 65 countries | **yes**: "Direct links to the movie, series, season, or episode pages on the streaming service" | FAQ: "all subscription plans, including the free tier, allows commercial usage"; attribution "if the data … is made public"; "you can cache any data … as long as you need". Full T&C ([developers.movieofthenight.com/terms-and-conditions](https://developers.movieofthenight.com/terms-and-conditions)) needs JavaScript and was **not read** | **recommended**, subject to reading the T&C |
| TMDB + JustWatch data ([API terms](https://www.themoviedb.org/api-terms-of-use), updated 20 October 2023) | own, free | free for non-commercial use | yes (JustWatch's), by `watch_region` | **no**: "This is *not* going to return full deep links" ([watch providers](https://developer.themoviedb.org/reference/movie-watch-providers)); its `link` goes through JustWatch's click tracker and affiliate redirects | §1.C forbids use "in connection with, including for training, a machine learning (ML) or artificial intelligence (AI) based Application"; §2.A counts LLM "query-response systems or chatbots" among commercial uses; TMDB logo and notice required; "must attribute the source of the data as JustWatch"; cache at most 6 months | **not recommended** without TMDB's written permission |
| JustWatch | – | data API sold to businesses only ([API](https://www.justwatch.com/us/JustWatch-Streaming-API)) | – | – | §7.1: "users will not engage in or use any data mining, robots, scraping or similar data gathering or extraction methods" ([terms](https://support.justwatch.com/article/just-watchs-terms-of-use)) | out |
| Trakt | own, free | free | `watchnow` is "Limited Access" | some | "personal, non-commercial use" ([terms](https://app.trakt.tv/terms)) | availability not dependable |
| Watchmode ([pricing](https://api.watchmode.com/)) | own | free: 2,500 credits a month, 3 countries | yes | **no** on the free plan | non-commercial, attribution, cache 30 days ([T&C](https://api.watchmode.com/tc)) | weaker than the recommended source |
| **Wikidata** ([licensing](https://www.wikidata.org/wiki/Wikidata:Licensing)) | none | free; 200 requests a minute with a contact User-Agent | **no** | ids only: Netflix P1874, Prime Video P14440 (and P8055, US), Disney+ P7595 and P7596, HBO Max P8298, TMDB P4947 and P4983 | CC0; Wikimedia's privacy policy, as for the lookups | a key-less **fallback** for "find X", not for "what's new" |
| OMDb | own | 1,000 a day | no | no | content CC BY-NC 4.0 | no availability |
| Scraping netflix.com or primevideo.com | – | – | – | – | Netflix §1.8 forbids "any robot, spider, scraper or other automated means" ([terms](https://help.netflix.com/legal/termsofuse)) | out |

### 2.2 The recommendation: Streaming Availability API, with the household's own key

- **What the household does** (once):
  1. sign up at developers.movieofthenight.com (free, no card);
  2. paste the key into Settings → TV → Find films and shows;
  3. choose the country (default: the tablet's region).

  A free shared key cannot ship in an open-source APK. This is the same rule as paid search in
  [LOOKUP-SOURCES.md](LOOKUP-SOURCES.md).
- **Requests.**
  - A title search for "find The Bear".
  - Its changes feed for "what's new on Netflix": new, removed and upcoming titles per service and country, 25 a
    page. Upcoming changes cover only Apple TV, Disney+, Max, Netflix and Prime Video, per its
    [client docs](https://unpkg.com/streaming-availability@4.5.0/docs/classes/ChangesApiExtended.html).
  - 1,000 requests a month is about 33 a day.
  - The "new on" lists are cached for 12 hours and a title's services for 7 days. A kitchen tablet should stay far
    under the limit.
  - A 429 or an exhausted month says so and pauses requests until the next day, as Wikipedia's 429 does.
- **What leaves the house:**
  - the title words or the chosen service;
  - the country code;
  - the household's key, which identifies the household to the provider;
  - the tablet's public IP address.

  Never names, the home's devices or anything else said.
- **Gaps to close.**
  - No privacy policy could be read on its site. The Privacy page has to say exactly what is sent and to whom.
  - The owner should ask Movie of the Night for its policy before turning it on by default anywhere.
- **Hosts.**
  - `api.movieofthenight.com`.
  - Posters, if shown at all: `media.movieofthenight.com`. Image URLs are valid for 6–12 months
    ([images](https://docs.movieofthenight.com/guide/images)).
  - Both are added to `AppGraph.allowedHosts` only while the switch is on and a key is set, and listed on the
    Privacy page.
  - The key goes in an `X-API-Key` header. `AllowlistHttp` sets only the User-Agent today, so it gains a small
    headers parameter.
- **Licence fit.**
  - The client code stays Apache-2.0. The API's terms bind each household's key, not the source.
  - Show "Streaming data: Streaming Availability API by Movie of the Night" under the cards and on the licences
    page. The exact wording is to be confirmed from the T&C.
  - Service names are text badges. **No service logos**, as [LICENSING.md](LICENSING.md) §5 says ("Never add their
    logos"), even though the API serves them.
- **The key-less fallback.**
  - Without a key, "find The Bear" can still look the title up on Wikidata (CC0, Wikimedia like the lookups).
  - That gives its Netflix, Disney+ or Prime Video id, so a title page can open on the TV, but it cannot say
    whether the title is offered in the household's country.
  - The card then says "Listed on Netflix; it may not be available here", and the TV's own search remains the
    honest answer.
  - Optional; it reuses the "Look things up online" switch's host family.
- **If TMDB is wanted later**, for posters or a better "new releases" list: email TMDB and ask in writing whether a
  local, non-commercial voice assistant falls under §1.C or §2.A. Only with a written "no" would it be added, with
  the TMDB logo and notice, "Source: JustWatch", and a 6-month cache limit.

## 3. UX on the tablet

### 3.1 The flows

**"Search on the TV" (phase 1, touch).** Remote panel → a **Type on the TV** field (the tablet's keyboard) with two
buttons, **Search on the TV** and **Send text**.
- **Search on the TV:**
  1. opens the box's search;
  2. waits up to 3 s for a focused field;
  3. replaces the field's text with the words, then presses Enter.
- **Send text** only types into whatever field is focused, for the TV's own sign-in boxes and app searches.
- **Failures are said in words:**
  - "The TV didn't open a search box. Open one with the remote, then press Send text."
  - "The TV isn't connected."

**"What new movies are on Netflix?" (phase 2 by touch, phase 3 by voice).**
- **The Watch panel** (opened from the TV strip's More, or by the answer) shows up to 8 cards:
  - each card: the title (24 sp or more), the year and "Film" or "Series";
  - one text badge per service where it is included ("Netflix", "Disney+"), and "Rent" or "Buy" in a quieter badge;
  - the date it arrived, for "new" lists.
- **Each card's buttons** (56 dp, in words, no icons alone):
  - **Play on TV**: the title's link on the box, then Play once the app is in front.
  - **Show on TV**: the title's page only. This is what the API's links do reliably.
  - **Search on TV**: the phase 1 search with the title, when no link exists for this box.
- **With several services**, Play on TV asks which: "Netflix or Prime Video?"
- **The credit line** sits under the cards. Posters are left out at first (one host fewer; open question 4).

**"Find The Bear", then "play it on the TV" (phase 3).**

| Said | Shown | Spoken (the tool's sentence; the talker may word it when "Word replies with the talker" is on) |
|---|---|---|
| "What new movies are on Netflix?" | the Watch panel with 8 cards | "Here are 8 films new on Netflix this week. The first is Example Film." |
| "Find The Bear" | one card, the series, with "Disney+" | "The Bear is on Disney+. Say play it, or tap Play on TV." |
| "Play it on the TV" | the card shows "Opening on the TV…" | "Opening The Bear on Disney+." Then, with What's playing set up: "It's playing." Otherwise: "It's open on the TV." |
| "Play the second one" | the second card | "Opening Example Film on Netflix." |
| "Search the TV for The Bear" | – | "Searching the TV for The Bear." |
| (no key set) "What's new on Netflix?" | – | "I can list what's new if you add a streaming catalogue in Settings, under TV. For now I can search the TV for a title." |
| (switch off or offline) | – | as the lookups: "I need the internet to look that up." or where to switch it on. Nothing is sent |

### 3.2 How it fits the assistant

- **The rule holds.** Which tool and which words are the title is decided by a model, never by code
  ([MODEL-PLAN.md](MODEL-PLAN.md), "The rule"). "Search Netflix for the bear" must reach a tool as
  `query="the bear", app="Netflix"` from FunctionGemma, not from a pattern.
- **New tools (`core/`), phase 3:**
  - `search_tv(query, app?)`: phase 1's action. With `app`, it tries that app's verified search link, else the
    box's search. No internet from the tablet.
  - `find_to_watch(query?, service?, kind?, new?)`: the catalogue. Marked `untrustedOutput = true`, like the
    weather and news, because titles come from outside the home.
  - `watch_on_tv(which?, service?)`: plays a card from the last results. `which` is a number or empty, meaning the
    only or first card. The results list is app state, so turning "the second one" into a card is looking up the
    app's own data, which the rule allows.
  - The cards stay valid for the follow-up window (90 s). Titles never go back to FunctionGemma in the next
    request's history, the same rule the lookups follow.
- **FunctionGemma: data v7.**
  - Generate requests for the three tools in `llmeval/.../TrainingData.kt`:
    - service names from `TvAppCatalog.spokenNames`;
    - titles from a CC0 list (Wikidata labels), and invented ones;
    - follow-ups ("play it", "the first one", "on Netflix");
    - near misses that must stay `open_tv_app` ("open Netflix") or `control_tv` ("play").
  - A fresh blind set (set 6), written before the data, holds watch requests.
  - v7 ships only on the usual bar: no more wrong actions than v6 on the built-in cases and the blind sets combined.
  - The risk is "play" alone (`control_tv`) against "play it" after results (`watch_on_tv`). The data gives each
    earlier turns.
- **The command model: no change in phase 3.**
  - These requests are `other` today, so FunctionGemma gets them.
  - A later iteration could add `tv_search` with a new `title` slot. The slot tagger would have to learn free-text
    titles, which is a larger change than an intent, and a mistake would fire a request to the internet. Not
    before FunctionGemma's version has run for a while.
- **The talker** needs no new training to word these sentences. Reading a list of titles is the tool's own sentence.
- **Privacy.**
  - The catalogue is a third party with a household key. It gets **its own switch**, "Find films and shows online"
    in Settings → TV, off by default. It is not offered in the first-run wizard, since it needs a key.
  - The Privacy page lists its host and exactly what is sent.
  - Search on the TV sends nothing from the tablet to the internet. The Privacy page's "home network only" section
    gains one line: "Search on the TV types the words on the TV, which searches as its own remote would."

## 4. Feasibility and risks

| Part | Reliability | Why |
|---|---|---|
| Typing into a focused field | **good** | implemented and used by Home Assistant; our client already does the #51 counters |
| Search on the TV (the box's search) | **medium, untested** | depends on what SEARCH opens on this box (search, Assistant or Gemini) and whether a field gets focus |
| Netflix title page (`?source=30`) | **good** [D] | documented by Home Assistant; needs a Netflix id from the catalogue (or Wikidata) |
| YouTube video playback | **good** [D] | `watch?v=` plays |
| Search links into apps (Netflix, YouTube) | **unknown** [U] | from manifests and guesses; try each on the box |
| Prime Video, Disney+, HBO Max title pages | **poor to unknown** [C/U] | mixed reports; links changed with app updates (the Max rebrand) |
| Play once the title page is open | **medium** | a key press on a focused Play button; HA notes keys don't work in Netflix from some remotes, though the box's Netflix pause did work ([TV.md](TV.md)) |
| Netflix and HBO Max profile screens | **poor** | the title can be lost after the profile is chosen [U]; the tablet cannot see the screen |
| Prime Video sign-in, region | out of our hands | a title offered in one country is missing in another; the catalogue is per country, the Wikidata fallback is not |
| Links changing with app updates | ongoing | links are data (`TvAppCatalog`, one row per service), each with the date it was verified on the box; a link that fails twice falls back to Search on the TV |
| The catalogue's terms and limits | to verify | T&C unread; 1,000 a month is a hard ceiling for the free plan |

**How a failed link is noticed.** The protocol never says whether a link worked. As `checkLaunch` does for apps, the
driver watches `currentApp`:
- the app not in front within 4 s means "didn't open", and Search on the TV is offered instead;
- the app in front without the "What's playing" link means "open, not known if playing".

## 5. The phased plan

| Phase | What | Code | Effort | Needs the TV |
|---|---|---|---|---|
| **1** | Type on the TV, Search on the TV, verified search links | `androidtv/`: a focused-field state from `remote_ime_show_request` and key inject, `replaceText`. `TvController`: `Command.SearchTv` (SEARCH key or link → wait for a field → replace → ENTER), the launch check. Remote panel field and buttons; replies in `replies.properties`; `FakeTv` tests; screenshots | **3 days** | yes, 1 hour (below) |
| 1b (optional) | Voice search through the TV with synthesised speech | `androidtv/`: VOICE feature, a voice session, 8 kHz PCM chunks; behind a developer switch | 1 day | yes, 30 min |
| **2** | Catalogue, Watch panel, cards, Play/Show/Search on TV | `core/`: `StreamingCatalog` (search, changes, cache, 429 pause); `AllowlistHttp` headers; Settings → TV → Find films and shows (switch, key, country); Privacy page and licences credit; per-service link builders from the API's links (Netflix id → `?source=30`); the Watch panel; optional Wikidata fallback (+1 day) | **7 days** (+1) | yes, 1 hour |
| **3** | By voice | `search_tv`, `find_to_watch`, `watch_on_tv`; the cards as follow-up state; data v7, blind set 6, train (about 3 h on the Mac), `llmeval` against v6; tablet speed check; docs | **8–10 days** | 30 min, plus the usual tablet check |

### What to try on the TV, with the owner's permission

*(The list to run now is in [TV.md](TV.md), "Still to probe on the TV": items 1–3 and 5 here, plus what the SEARCH
key opens in each app. This is the proposal's list as written.)*

Each probe is one `launchApp` or key from a debug build. The app's own log records `currentApp` before and after.
The owner says what the screen shows, or a laptop runs `adb shell dumpsys activity activities | grep -i resumed`.
That is the owner's laptop, not the app's link, which stays read-only. Record the date and the result in this file.

1. The SEARCH key: what opens (Google TV search, Assistant or Gemini), and whether a `remote_ime_show_request`
   arrives.
2. Type "the bear" into it with `sendText`, then ENTER: does Google TV list it with its services?
3. Type again: is the text replaced or appended?
4. Netflix:
   - `https://www.netflix.com/title/<id>?source=30` for a known title, from a cold start and with Netflix already
     open;
   - what the profile screen does;
   - whether DPAD_CENTER then plays.
5. `https://www.netflix.com/search?q=the%20bear` and `https://www.youtube.com/results?search_query=the+bear`.
6. `https://www.youtube.com/watch?v=<id>`: plays at once?
7. Prime Video `https://app.primevideo.com/detail?gti=<id>`; Disney+ `https://www.disneyplus.com/browse/entity-<id>`;
   HBO Max `https://play.hbomax.com`.
8. `intent:#Intent;action=android.search.action.GLOBAL_SEARCH;S.query=the%20bear;end`: expected to fail ([#17](https://github.com/tronikos/androidtvremote2/issues/17)),
   but one probe settles it.
9. Phase 1b only: a voice session (does `remote_voice_begin` come back after SEARCH with VOICE on?).

## 6. Open questions for the owner

1. **The catalogue's terms.**
   - Will you read the Streaming Availability T&C in a browser (it needs JavaScript), or let us ask Movie of the
     Night by email?
   - The same applies to its privacy policy. Phase 2 waits for both.
2. **Your own key.** Are you willing to register a free key for the household? Without one, phase 2 is the Wikidata
   fallback only (no "what's new", no per-country availability).
3. **A separate switch.** Should "Find films and shows online" be its own switch (proposed), or fall under "Look
   things up online"?
4. **Posters.** Do you want posters on the cards (one more host, `media.movieofthenight.com`), or text only?
5. **The country** for availability: the tablet's region, or chosen in Settings?
6. **On-device tests.** May we run the probes above on the box (about an hour, with you watching the screen)?
7. **Voice through the TV.** Is phase 1b worth trying, given that the words would reach Google's recogniser as
   synthesised speech?
8. **TMDB.** Should we ask TMDB in writing about §1.C, for posters and release lists? It is only worth it if phase 2
   feels thin without them.
