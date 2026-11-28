# Lookup sources: Wikipedia and the alternatives

Research of 28 November 2026, after the owner asked whether sources other than Wikipedia (such as DuckDuckGo) would answer general questions better. Measured from the Mac on `llmeval/tools/general-questions.json` (40 questions). The owner approved "keep Wikipedia" (point 1 of the recommendation), and its changes to how Wikipedia is asked are built ("What was built", at the end). The rest is not built; see "Decisions for the owner".

## Comparison

| Source | Key / account | Cost | Terms for an open-source app | Privacy | Spanish | Fit |
|---|---|---|---|---|---|---|
| **Wikipedia (today)** | none | free; 10/min without contact info, 200/min with it | CC BY-SA; "Wikipedia says:" covers attribution | IP and browser kept up to 90 days, not sold ([policy](https://foundation.wikimedia.org/wiki/Policy:Privacy_policy)) | es.wikipedia, same API | Good for facts and definitions; no cooking times or conversions |
| **DDG Instant Answer** | none | free | Docs page removed (duckduckgo.com/api now opens a search). Last published terms ([2022 archive](https://web.archive.org/web/20220901003930/https://duckduckgo.com/api)): attribution with logo for DDG and the source, non-commercial unless approved by email, a `t=` parameter. | Best: "never log IP addresses to disk" ([privacy, 3 Jun 2026](https://duckduckgo.com/privacy)) | `kl=es-es` returned a Spanish Wikipedia abstract (checked once) | Only exact-title Wikipedia abstracts; nothing Wikipedia doesn't already have |
| DDG HTML scraping | none | – | **Not allowed.** The [acceptable-use policy](https://duckduckgo.com/acceptable-use) bans "frame, inline link, or similarly display any portion of the services"; DDG says it lacks rights to syndicate results ([partnerships](https://duckduckgo.com/duckduckgo-help-pages/company/partnerships/)). | – | – | Not proposed |
| **Wikidata** | none | free; same Wikimedia limits | CC0, no attribution needed (known licence; page not fetched) | Wikimedia's | Labels in every language | Facts only; needs a subject and property extracted from the question |
| **Wiktionary definitions** | none | free | CC BY-SA | Wikimedia's | Endpoint is English-only ([T119235](https://phabricator.wikimedia.org/T119235)) | Cooking terms |
| Brave Search API | key and card | $5 per 1,000; $5 free credit a month ([brave.com/search/api](https://brave.com/search/api/)) | Storing results needs a custom plan | Claims zero data retention, "never shared or trained on" | `search_lang` / `country` | Web snippets; the only realistic source of cooking times |
| Mojeek | account and card | £2–3 per 1,000; free test credit ([web search API](https://www.mojeek.com/services/search/web-search-api/)) | "We don't require attribution"; 1-hour caching on the Startup plan | 90-day retention; zero retention on request | Country/language options | Independent index, UK-leaning |
| Kagi | account | $12 per 1,000, no free tier ([pricing](https://kagi.com/api/pricing)) | Not stated | Not stated for the API | – | Good quality, costly |
| Google Programmable Search | key | – | **Closed to new customers; ends 1 Jan 2027** ([overview](https://developers.google.com/custom-search/v1/overview)) | – | – | Dead end |
| SearXNG, self-hosted | none, but a server | free (AGPL) | It scrapes Google, Bing and others, against their terms, and gets CAPTCHAs or blocks ([limiter docs](https://docs.searxng.org/admin/searx.limiter.html)) | Engines see the server's IP | yes | Possible "your own instance URL" setting for power users only |
| Marginalia | shared `public` key | free | Results CC BY-NC-SA ([API](https://www.marginalia.nu/marginalia-search/api/)) | Not stated | No | Measured: unusable |
| Wolfram\|Alpha Short/Spoken Answers | an ID per app | 2,000 non-commercial calls a month ([api](https://products.wolframalpha.com/api)) | The free tier is non-commercial; a key can't be shared in a distributed app | Queries go to Wolfram | Limited | Best at conversions; would have to be the user's own key |
| Kiwix ZIM (offline) | none | free; `wikipedia_en_top_mini` 283 MB, `es_top_mini` 207 MB ([listing](https://download.kiwix.org/zim/wikipedia/)) | CC BY-SA | **Nothing leaves the tablet** | yes | Article intros, like the summaries today, for the most-read articles only; needs libkiwix |

## Measured answer rates on the 40 questions

I counted a source as answering when its text contains the fixture's key, judged by me.

| Source | Cooking (12) | Conversion (10) | Fact (12) | Definition (6) | Total |
|---|---|---|---|---|---|
| Wikipedia top-1 (the stored fixture, not re-fetched) | 0 | 1 | 5 (6 if "William Shakespeare's tragedy" in the film page counts) | 3 | **9** |
| DDG Instant Answer, question as asked | 0 | 0 | 0 | 2 | **2** |
| DDG Instant Answer, question words removed | 0 | 0 | 0 | 6 | **6** |
| Wikipedia top-1, then DDG with question words removed | 0 | 1 | 5 | 6 | **12** |
| Marginalia | 1 (a content-farm snippet) | 0 | 1 | 0 | **2** (32 of 40 timed out at 15 s) |
| Wikidata (tried 2 before the 429) | – | – | Peru → Lima, right | – | could cover at most 6 of 12 facts |
| Wiktionary (tried 2 before the 429) | – | – | – | sauté, right | covers only the 6 definitions |
| Wikipedia top-3 | not measured here (429); measured later with the talker, see "What was built" | | | | The one question fetched (egg) had Boiled, Poached and Pickled egg in its top 3; none gives a time |

- **DDG Instant Answer** answers about 0.2 s after the request. With the question words removed it is still only Wikipedia's article on the exact title. It found Sautéing, Al dente and Blanching (cooking) where Wikipedia's search on the full question found Chasseur, Spy Hard and Cooking. The gain comes from the shorter query, not from DuckDuckGo, so Wikipedia searched on the same words should get the same three.
- **No key-less source has cooking times, food-safety temperatures, storage times or conversions.**

## Recommendation

1. **Keep Wikipedia as the main source and change how it is asked:**
   - **One request instead of two:** a search request that returns the top 3 hits' intros and their disambiguation flag together (`generator=search&gsrlimit=3&prop=extracts|pageprops&exintro&explaintext`). Today's search plus REST summary costs two requests for one hit. It also avoids `rest_v1`, which is being retired with RESTBase ([deprecation](https://www.mediawiki.org/wiki/RESTBase/deprecation)).
   - **Pick one of the three on the tablet**, by how many of the question's words are in the title and text.
   - **If nothing matches, search again** with the question words removed.
   - **Add a contact URL to the User-Agent**, which moves the app into the 200-a-minute bucket.
2. **Add Wiktionary for cooking terms, and later Wikidata for facts.** Both are Wikimedia, so the privacy policy is the same. Wikidata needs the subject and property out of the question. The project's no-word-lists rule means FunctionGemma would have to supply them, which is model work, so I'd defer it.
3. **Don't add DDG Instant Answer.** It adds nothing Wikipedia doesn't have, and its terms are no longer published.
4. **Kitchen answers should not be lookups:**
   - A converter tool on the tablet answers 9 of the 10 conversions offline. Grams in a cup of flour also needs a density table.
   - Temperatures and storage times could come from a small, cited bundled table: USDA FSIS safe minimum temperatures and FoodKeeper are US public-domain data.
   - Otherwise an opt-in Brave key that each user supplies.

**What the code would change, roughly:**
- **`ArticleSearch`:** keep `find(question): Article?`, or add `candidates(question): List<Article>` with the choosing done on the tablet. A `ChainSearch` would try sources in order within `budgetMillis`.
- **`Article`:** gains `source` (and a URL for attribution).
- **The "Wikipedia says:" prefix becomes per source.** It is hard-coded in `ExtractiveAnswerer`, `ModelLookupAnswerer.SOURCE` and the early "Wikipedia says:" audio in streaming. Wikipedia is also named in `FAILED_REPLY`, `SWITCHED_OFF_REPLY`, `PrivacyPage` and `PRIVACY_STATEMENT`.
- **AppGraph:** the `AllowlistHttp` host set grows.
- **`GeneralQuestions.answer`:** today a decline ends the turn. To try the next candidate while time remains, it needs a loop.
- **The talker:** keep its exact "Question: …\nText: …" format and give it one text at a time. Three texts would triple the reading time against the 3 s budget and look nothing like its training. New text shapes need examples in round 2 of `talker_data.py`, for instance "sauté (verb): To cook…" or "Peru. Capital: Lima.". `LookupGuard` works unchanged because it checks against the text given.

## Decisions for the owner

- **Contact info in the User-Agent:** it identifies the app, not the person, and lifts the Wikimedia limit.
- **New Wikimedia hosts:** the privacy text would change from "only the question goes to Wikipedia" to naming several Wikimedia hosts, all under one policy with IPs kept up to 90 days.
- **Paid search (Brave, Mojeek, Kagi, Wolfram):** a shared key can't ship in an open-source app, so it would be a key each user supplies, opt-in, with its own disclosure. Questions would go to a company; Brave claims zero retention, Mojeek keeps them 90 days, and both need a card.
- **Bundled tables and the converter:** these are cited data and arithmetic, not a model's own knowledge. Does that fit the lookup-or-decline rule?
- **Spanish:** es.wikipedia uses the same API, and Wikidata has es labels. Wiktionary's definition endpoint is English-only. DDG `kl=es-es` worked on one question, and Kiwix has a 207 MB Spanish file.
- **Fully offline:** Kiwix would send nothing at all, at the cost of storage and coverage.

## What was built (28 November 2026)

This is point 1 of the recommendation, without the contact URL, which the owner has not decided. The code:
- `WikipediaSearch` and `GeneralQuestions` (`GeneralQuestions.kt`);
- `LookupRanking` and `LookupLanguage` (`LookupRanking.kt`);
- `ModelLookupAnswerer` (`LookupAnswers.kt`).

**One request.** `action=query&format=json&formatversion=2&generator=search&gsrsearch=<question>&gsrlimit=3&prop=extracts|pageprops&exintro=1&explaintext=1&exlimit=3&ppprop=disambiguation&redirects=1`.
- The parameters were checked against `Special:ApiHelp/query+search` and the TextExtracts page: several extracts need
  `exintro`, and `exlimit` is at most 20.
- Each page has its search rank (`index`), its plain-text intro, and `pageprops.disambiguation` when it is only a
  list of meanings. Those pages are left out.
- It replaces the search plus `rest_v1/page/summary`, so nothing uses RESTBase any more.

**The text the talker reads:** the intro's first paragraph, without brackets (`WikipediaSearch.introText`).
- **Why the first paragraph:** that is how much the REST summary gave. The whole intro is up to 2,900 characters,
  about 3 s of reading on the tablet.
- **Why without brackets:** `exintro` keeps pronunciations and asides that the REST summary dropped ("Pasta (UK: ,
  US: ; Italian: [ˈpasta])", "(approximately 5.3 ounces or 150 grams)").
  - With the asides kept, the talker said "5.3 ounces" to "how many ounces in a pound" 3 times out of 3, from the
    "Third-pound burger" page (Wikipedia's top hit).
  - Without them, the text is the kind the talker was measured and trained on, and the voice drops brackets anyway
    (`SpokenSummary`).
- **Against the REST fixture:** of 34 titles in both, 29 give the same text. In the other 5, the REST summary kept a
  short bracket ("(ACT)", "(SI)"), or the article has changed since.
- **Request size:** a median of 113 tokens (90th percentile 182), against 120 for the REST fixture, so reading time
  is unchanged.
- `SpokenSummary.trim` and the "may refer to" check work on it unchanged (`WikipediaSearchTest`).

**Choosing on the tablet** (`LookupRanking`, retrieval ranking only):
- A question's terms are its words without function words.
  - They are compared without endings and accents: "sauté" and "Sautéing", "baking" and "baked".
  - Longer words are compared on their first five letters: "Australian" and "Australia".
- Each candidate scores the sum of two shares:
  - **coverage:** the share of the question's terms in its title or first paragraph;
  - **title match:** the share of its title's terms that are in the question. Only the title's first word,
    capitalised words and numbers count against it; lower-case words such as "food" in "Eggs as food" don't.
- Equal scores keep Wikipedia's order. A candidate with none of the terms is dropped.
- **The per-language pieces** (function words, endings, the five letters) are English data in one place,
  `LookupLanguage`, read since i18n 0.6a from the language pack (`lang/en/lookup.json` `ranking`; docs/I18N-PLAN.md §2.5). None of them decides intent.
- **The two known failures are fixed:**
  - "how can I buy an egg": "Eggs as food" now comes before "Egg, Inc." (the talker then declines all three);
  - "who wrote don quixote": the novel now comes before the 2018 film.

**A second search when nothing fits.** When no candidate scores at least 1.0, the question is searched again
without its function words, and both lists are ranked together.
- This happened for 9 of the 42 questions:
  - sauté → Sautéing; al dente → Al dente; steak medium rare → Doneness; steam broccoli → Broccoli;
  - 350 Fahrenheit Celsius → Conversion of scales of temperature; kilometres ten miles → 10-mile run;
  - leftovers, baking soda against powder, 180 °C in °F: nothing better.
- **Blanching is not fixed.** The first search's "Cooking" fits perfectly: "cooking" is its title, and "blanching" is
  in its text. So there is no second search, though "blanch cooking" finds "Blanching (cooking)". Lexical ranking
  can't tell the subject from its context here.
- **Requests:** 51 for the 42 questions (33 with one, 9 with two), against 84 before.

**Trying the next candidate after a decline: built and tested, but off** (`ModelLookupAnswerer(readsNext = true)`).
- **How it works:**
  - A next candidate is read only when the time left in the 3 s talker budget covers reading it. The estimate is
    the request at 4.5 characters a token plus 14 template tokens, read at 90 tokens a second, plus 0.5 s for a
    short first sentence.
  - It has no fallback. A late, refused or failed answer from it says nothing; only a checked talker answer is
    spoken.
  - The talker gets one text at a time, in its trained "Question: …\nText: …" format.
- **Does it fit?** Measured at the tablet's speeds (95 tokens a second reading, 20.7 writing; the saved answers
  below):
  - a first-candidate decline leaves a median of 1.4 s;
  - reading the next and starting an answer needs a median of 1.67 s.
- **What it gave:**
  - Within 3 s, it read a second text in 16 of the 126 replays (42 questions, 3 runs). None gave an answer, and
    "Sorry, I couldn't find an answer" came about a second later.
  - With a 9 s budget, it would add one right answer: the Moon's 385,000 km, from "Lunar distance", 3 of 3, at
    5.0–5.4 s.
  - It would also add one wrong answer ("The Indian Ocean is the largest ocean.") and three non-answers about
    biscuits. Lower hits more often hold a related but wrong sentence, and `LookupGuard` passes it.
- **So the app reads only the best candidate.**

**HTTP 429.** `AllowlistHttp` now throws `HttpStatusException(status)`.
- On a 429, the lookup ends with `FAILED_REPLY` ("couldn't reach Wikipedia just now").
- For the next 60 s (`WikipediaSearch.PAUSE_MILLIS`) nothing is sent: every lookup in that time gets the same reply at
  once.
- Nothing is retried. If the second search fails, the first search's hits are kept; it fails only when the first
  found nothing.

**User-Agent.**
- `WikipediaSearch.CONTACT` is `null`, so `userAgent(version)` gives `PrivateAssistant/<version> (Android home
  assistant)`.
- Setting `CONTACT` to the project's URL or address adds it, as the
  [User-Agent policy](https://foundation.wikimedia.org/wiki/Policy:Wikimedia_Foundation_User-Agent_Policy) asks.
- The allowlist is still `en.wikipedia.org` alone, and only the question goes out.

### Measured on the 42 questions

The 40 fixture questions, plus the two known failures.
- **Responses:**
  - Fetched live on 28 November: 51 requests 8 s apart, with no 429. The User-Agent named the app, with no contact.
  - Saved in `llmeval/tools/general-questions-wikipedia-top3.json`. Nine of them are test fixtures in
    `assistant/src/test/resources/lookup/`.
- **Talker answers:**
  - `talker-v1.gguf` in llama.cpp b12756's `llama-server` on the Mac's CPU, with the app's prompt and sampler.
  - 3 runs for every candidate (seeds 0, 1000 and 2000, plus the hit's rank).
- **Replay:** `LookupReplayTest` (`:llmeval`) runs the app's own `WikipediaSearch`, `ModelLookupAnswerer` (streamed)
  and `LookupGuard` on the saved responses and answers, in virtual time at the tablet's speeds. The 3 s budget,
  timeouts and fallbacks behave as on the tablet.
- **Before:** the app as it was. That is the REST summary of the search's top hit, as stored in
  `general-questions-wikipedia.json`, read with the same timing. For the two extra questions, it is today's top hit.
- **Scoring:** "right" means the answer holds the fixture's key, judged by me as patterns. "False" means a wrong fact
  ("Baz Luhrmann wrote Romeo and Juliet.", "Gilliam wrote Don Quixote.").

| Mean of 3 runs, of 42 | Before: Wikipedia's top hit | **Ranked, second search** | + next candidate |
|---|---|---|---|
| Right answers spoken | 8.7 | **11.7** | 11.7 |
| … of the 9 the fixture's summaries answer | 8.3 | 8.3 | 8.3 |
| Other text spoken: a non-answer, the summary read out, or a wrong fact | 7.3 | 9.0 | 9.0 |
| … of it, wrong facts | 1.7 | **1.0** | 1.0 |
| Requests to Wikipedia | 84 | **51** | 51 |

**Gained:**
- sauté and al dente, 3 of 3 each (the second search);
- Don Quixote's author, 3 of 3. It was 1 of 3 on the film's page, and "Gilliam wrote Don Quixote." twice;
- ounces in a pound, 1 of 3 ("16 avoirdupois ounces", from "Pound (mass)");
- the baking soda question no longer reads out a biscuit summary.

**Lost:**
- **"why is the sky blue":** "Sky blue" matches fully, so the talker reads it instead of "Diffuse sky radiation". It
  says what sky blue is, 3 of 3. Before, it said the sky is blue "because diffuse sky radiation is the determinative
  process", which names the page but doesn't explain.
- **Non-answers on pages closer to the subject:** each is a true sentence that `LookupGuard` passes:
  - "how do I cook rice": "KFC rice" ("The dish is prepared in a rice cooker.");
  - "largest ocean": "Ocean" ("covers approximately 70.8% of Earth"), 2 of 3;
  - "ten miles in kilometres": "10-mile run" ("an intermediate distance between the 10K run and the half marathon").
- **Peru's capital comes from "Peru" instead of "Lima".** It is still right 3 of 3, but it reads 195 tokens instead
  of 157, about 0.4 s more.

**Unchanged:**
- the 9 the summaries answer. The misses are the 3 s budget running out on "Cup (unit)" and "Continent" (the
  summary is read instead), as before;
- "who wrote Romeo and Juliet": none of the top three is the play, and "Baz Luhrmann wrote Romeo and Juliet." stays;
- cooking times, temperatures and conversions: no candidate has them, as the research found.

**Re-run:** `LOOKUP_REPLAY=$PWD/llmeval/tools/general-questions-talker-v1-answers.jsonl ./gradlew :llmeval:test --tests '*LookupReplayTest*'`,
which writes `llmeval/build/reports/lookup-replay.md`.
- The saved answers are those measured here: one row per candidate and run, in `finetune/talker_eval.py`'s shape, with
  `request_tokens` and `answer_tokens` in `meta`. `llmeval/tools/lookup_top3.py` fetches the responses (8 s apart,
  stopping at a 429) and makes the answers with a running `llama-server`.
- `theSavedResponsesNeedAtMostTwoRequests` runs with the normal tests.
- **talker-v2** (docs/TALKER.md, "The fine-tune, round 2"): its answers are `llmeval/tools/general-questions-talker-v2-answers.jsonl`.
  On the ranked column it has the same 11.7 right (4 gained, 4 lost), 4.0 other text spoken instead of 9.0, and 0.3 wrong
  facts instead of 1.0. Add `--rerun` when only `LOOKUP_REPLAY` changes, or Gradle reports the previous replay.

**Still to check on the tablet:**
- a lookup's `Voice` line, and `adb logcat` for the one request;
- "what does al dente mean": it should now be answered from "Al dente", after two requests.
