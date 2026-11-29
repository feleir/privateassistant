# Lookup sources: Wikipedia and the alternatives

How general questions are looked up, and the sources compared before choosing. The talker that words the answer is
in [TALKER.md](TALKER.md); the owner's rule (lookup or decline, never a model's own knowledge) is in
[MODEL-PLAN.md](MODEL-PLAN.md), "In the app".

## Current (28 November 2026)

- **Wikipedia is the only source.** One request returns the top three hits with their intros; the tablet picks the
  best (`LookupRanking`) and searches again without function words when none fits. Only the question text is sent,
  to `en.wikipedia.org`, the only host on the allowlist.
- **Kitchen facts are not lookups.** No key-less source has cooking times, food-safety temperatures, storage times or
  conversions, so these are offline tools with cited tables (`convert_units`, `cooking_time`, `food_safety` in
  `core/.../Kitchen.kt`). `food_safety` waits for a FunctionGemma round that ships.
- **Measured** on 42 questions: 11.7 right answers in 3 runs against 8.7 with the old top-hit lookup, wrong facts 1.0
  → 0.3 with `talker-v2`, and 51 requests to Wikipedia instead of 84 ("Measured on the 42 questions" below).
- **Open:** Wiktionary and Wikidata, and any paid or offline source. The User-Agent carries the project's
  repository as its contact (`WikipediaSearch.CONTACT`, since 29 November 2026) ("Decisions for the owner").

## What was built (28 November 2026)

The owner approved "keep Wikipedia and change how it is asked". The code:
- `WikipediaSearch` and `GeneralQuestions` (`GeneralQuestions.kt`);
- `LookupRanking` and `LookupLanguage` (`LookupRanking.kt`);
- `ModelLookupAnswerer` (`LookupAnswers.kt`).

**One request.** `action=query&format=json&formatversion=2&generator=search&gsrsearch=<question>&gsrlimit=3&prop=extracts|pageprops&exintro=1&explaintext=1&exlimit=3&ppprop=disambiguation&redirects=1`.
- Each page has its search rank (`index`), its plain-text intro, and `pageprops.disambiguation` when it is only a
  list of meanings. Those pages are left out.
- It replaced the search plus `rest_v1/page/summary` (two requests for one hit), so nothing uses RESTBase, which is
  being retired ([deprecation](https://www.mediawiki.org/wiki/RESTBase/deprecation)).

**The text the talker reads:** the intro's first paragraph, without brackets (`WikipediaSearch.introText`).
- The first paragraph is how much the REST summary gave. The whole intro is up to 2,900 characters, about 3 s of
  reading on the tablet.
- `exintro` keeps pronunciations and asides that the REST summary dropped. With them kept, the talker said "5.3
  ounces" to "how many ounces in a pound" 3 times out of 3, from a burger page's "(approximately 5.3 ounces or 150
  grams)".
- A median request of 113 tokens (90th percentile 182), against 120 for the REST text, so reading time is unchanged.

**Choosing on the tablet** (`LookupRanking`, retrieval ranking only):
- A question's terms are its words without function words, compared without endings and accents ("sauté" and
  "Sautéing"), and on their first five letters when longer ("Australian" and "Australia").
- Each candidate scores the sum of two shares: **coverage** (the share of the question's terms in its title or first
  paragraph) and **title match** (the share of its title's terms that are in the question; only the title's first
  word, capitalised words and numbers count against it).
- Equal scores keep Wikipedia's order. A candidate with none of the terms is dropped.
- The per-language pieces (function words, endings, the five letters) are data in the language pack
  (`lang/en/lookup.json`, `ranking`), read through `LookupLanguage` ([ADDING-A-LANGUAGE.md](ADDING-A-LANGUAGE.md),
  §2.1). None of them decides intent.

**A second search when nothing fits.** When no candidate scores at least 1.0, the question is searched again without
its function words, and both lists are ranked together. This happened for 9 of the 42 questions (sauté → Sautéing; al
dente → Al dente; steak medium rare → Doneness). Blanching is not fixed: the first search's "Cooking" fits perfectly
("blanching" is in its text), so there is no second search.

**Trying the next candidate after a decline: built, tested, off** (`ModelLookupAnswerer(readsNext = true)`). A next
candidate is read only when the time left in the 3 s budget covers reading it, and it has no fallback. After a decline
a median of 1.4 s is left, and reading the next text needs 1.67 s. Within 3 s it read a second text in 16 of 126
replays and found no answer; with a 9 s budget it would add one right answer (the Moon's distance) and one wrong one
("The Indian Ocean is the largest ocean."). So the app reads only the best candidate.

**HTTP 429.** `AllowlistHttp` throws `HttpStatusException(status)`. On a 429 the lookup ends with "Sorry, I couldn't
reach Wikipedia just now. Please try again in a moment.", and for the next 60 s (`WikipediaSearch.PAUSE_MILLIS`)
nothing is sent. Nothing is retried. If the second search fails, the first search's hits are kept.

**User-Agent.** `PrivateAssistant/<version> (Android home assistant; https://github.com/feleir/privateassistant)`: `WikipediaSearch.CONTACT` is the
project's repository (`Project.REPOSITORY_URL`), as the [User-Agent policy](https://foundation.wikimedia.org/wiki/Policy:Wikimedia_Foundation_User-Agent_Policy)
asks, which moves the app from the 10-a-minute to the 200-a-minute limit. It names the project, never a person.

### Measured on the 42 questions

The 40 fixture questions (`llmeval/tools/general-questions.json`), plus two known failures ("how can I buy an egg",
"who wrote don quixote").
- **Responses** were fetched live on 28 November (51 requests 8 s apart, no 429) and saved in
  `llmeval/tools/general-questions-wikipedia-top3.json`. Nine of them are test fixtures in
  `assistant/src/test/resources/lookup/`.
- **Talker answers** for every candidate, 3 runs each, are saved for `talker-v1` and `talker-v2`
  (`llmeval/tools/general-questions-talker-v1-answers.jsonl`, `…-talker-v2-answers.jsonl`).
- **Replay:** `LookupReplayTest` (`:llmeval`) runs the app's own `WikipediaSearch`, `ModelLookupAnswerer` (streamed)
  and `LookupGuard` on the saved responses and answers, in virtual time at the tablet's speeds.
- **Before** is the app as it was: the REST summary of the search's top hit (`general-questions-wikipedia.json`).
- **"Right"** means the answer holds the question's key; a "wrong fact" is a false statement ("Baz Luhrmann wrote
  Romeo and Juliet.").

| Mean of 3 runs, of 42 | Before (talker-v1) | **Ranked, second search (talker-v1)** | Ranked, second search (talker-v2) |
|---|---|---|---|
| Right answers spoken | 8.7 | **11.7** | **11.7** |
| Other text spoken: a non-answer, the text read out, or a wrong fact | 7.3 | 9.0 | **4.0** |
| … of it, wrong facts | 1.7 | 1.0 | **0.3** |
| Requests to Wikipedia | 84 | **51** | 51 |

- **Gained by the ranking:** sauté and al dente (the second search), Don Quixote's author (the novel now ranks above
  the 2018 film), ounces in a pound once ("16 avoirdupois ounces").
- **Lost:** "why is the sky blue" now reads "Sky blue", which matches fully; some questions now meet a page closer to
  the subject that holds a true non-answer ("KFC rice" for "how do I cook rice").
- **Unchanged:** cooking times, temperatures and conversions; no candidate has them.

**Re-run:** `LOOKUP_REPLAY=$PWD/llmeval/tools/general-questions-talker-v2-answers.jsonl ./gradlew :llmeval:test --tests '*LookupReplayTest*' --rerun`,
which writes `llmeval/build/reports/lookup-replay.md`. `--rerun` is needed when only `LOOKUP_REPLAY` changes, or
Gradle reports the previous replay. `llmeval/tools/lookup_top3.py` fetches the responses again (8 s apart, stopping at
a 429) and makes the answers with a running `llama-server`.

**Still to check on the tablet:** a lookup's `Voice` log line and its one request in `adb logcat`; "what does al
dente mean" should be answered from "Al dente", after two requests.

## The research: sources compared (28 November 2026)

The owner asked whether sources other than Wikipedia, such as DuckDuckGo, would answer general questions better.

| Source | Key / account | Cost | Terms for an open-source app | Privacy | Fit |
|---|---|---|---|---|---|
| **Wikipedia** | none | free; 10/min without contact info, 200/min with it | CC BY-SA; "Wikipedia says:" covers attribution | IP and browser kept up to 90 days, not sold ([policy](https://foundation.wikimedia.org/wiki/Policy:Privacy_policy)) | facts and definitions; no cooking times or conversions |
| DDG Instant Answer | none | free | docs page removed; last published terms ([2022 archive](https://web.archive.org/web/20220901003930/https://duckduckgo.com/api)) require attribution and approval for commercial use | "never log IP addresses to disk" ([privacy](https://duckduckgo.com/privacy)) | only exact-title Wikipedia abstracts |
| DDG HTML scraping | none | – | **not allowed** ([acceptable use](https://duckduckgo.com/acceptable-use)) | – | not proposed |
| Wikidata | none | free | CC0 | Wikimedia's | facts only; needs a subject and property from the question |
| Wiktionary definitions | none | free | CC BY-SA | Wikimedia's | cooking terms; the endpoint is English-only ([T119235](https://phabricator.wikimedia.org/T119235)) |
| Brave Search API | key and card | $5 per 1,000, $5 free credit a month ([api](https://brave.com/search/api/)) | storing results needs a custom plan | claims zero retention | web snippets; the only realistic source of cooking times |
| Mojeek | account and card | £2–3 per 1,000 ([api](https://www.mojeek.com/services/search/web-search-api/)) | no attribution required | 90-day retention, zero on request | independent index |
| Kagi | account | $12 per 1,000 ([pricing](https://kagi.com/api/pricing)) | not stated | not stated | costly |
| Google Programmable Search | key | – | **closed to new customers; ends 1 January 2027** ([overview](https://developers.google.com/custom-search/v1/overview)) | – | dead end |
| SearXNG, self-hosted | a server | free (AGPL) | scrapes other engines against their terms ([limiter](https://docs.searxng.org/admin/searx.limiter.html)) | engines see the server's IP | power users only |
| Marginalia | shared key | free | results CC BY-NC-SA ([api](https://www.marginalia.nu/marginalia-search/api/)) | not stated | measured: unusable |
| Wolfram\|Alpha | an ID per app | 2,000 non-commercial calls a month ([api](https://products.wolframalpha.com/api)) | non-commercial; a key can't be shared in a distributed app | queries go to Wolfram | best at conversions; the user's own key only |
| Kiwix ZIM (offline) | none | free; `wikipedia_en_top_mini` 283 MB ([listing](https://download.kiwix.org/zim/wikipedia/)) | CC BY-SA | **nothing leaves the tablet** | intros of the most-read articles; needs libkiwix |

**Answer rates on the 40 questions** (a source answers when its text holds the question's key):

| Source | Cooking (12) | Conversion (10) | Fact (12) | Definition (6) | Total |
|---|---|---|---|---|---|
| Wikipedia top hit (the saved fixture) | 0 | 1 | 5 | 3 | **9** |
| DDG Instant Answer, question as asked | 0 | 0 | 0 | 2 | 2 |
| DDG Instant Answer, question words removed | 0 | 0 | 0 | 6 | 6 |
| Marginalia | 1 | 0 | 1 | 0 | 2 (32 of 40 timed out at 15 s) |

DDG's gain with the question words removed came from the shorter query, not from DuckDuckGo: it returned Wikipedia's
article on the exact title. Wikipedia searched on the same words finds the same pages, which is the second search
above. Wikidata and Wiktionary answered the two questions tried each before a 429.

**Recommendation, and what became of it:**
1. **Keep Wikipedia and change how it is asked:** built, without the contact URL.
2. **Add Wiktionary for cooking terms, later Wikidata for facts:** not built. Wikidata needs the subject and property
   out of the question, which under the no-word-lists rule would be model work.
3. **Don't add DDG Instant Answer:** it adds nothing Wikipedia doesn't have, and its terms are no longer published.
4. **Kitchen answers as tools, not lookups:** built (`convert_units`, `cooking_time`, `food_safety` from USDA FSIS and
   FoodKeeper tables).

**Adding another source** would touch: `ArticleSearch` (a `ChainSearch` that tries sources in order within the
budget), `Article` (a `source` and a URL for attribution), the "Wikipedia says:" prefix (in `ModelLookupAnswerer`,
`ExtractiveAnswerer`, the early streamed audio, and the failure, privacy and switched-off texts), and the
`AllowlistHttp` host set. The talker keeps its "Question: …\nText: …" format and one text at a time; a new text
shape ("Peru. Capital: Lima.") needs training examples first.

## Decisions for the owner

- **Contact info in the User-Agent:** decided on 29 November 2026: the repository URL. It identifies the app, not
  the person, and lifts the Wikimedia limit.
- **More Wikimedia hosts:** the privacy text would change from "only the question goes to Wikipedia" to naming
  several Wikimedia hosts, all under one policy.
- **Paid search (Brave, Mojeek, Kagi, Wolfram):** a shared key can't ship in an open-source app, so it would be a
  key each user supplies, opt-in, with its own disclosure.
- **Spanish:** es.wikipedia uses the same API and Wikidata has Spanish labels; Wiktionary's definition endpoint is
  English-only; Kiwix has a 207 MB Spanish file.
- **Fully offline:** Kiwix would send nothing at all, at the cost of storage and coverage.
