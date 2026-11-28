# Lookup sources: Wikipedia and the alternatives

Research of 28 November 2026, after the owner asked whether sources other than Wikipedia (such as DuckDuckGo) would answer general questions better. Measured from the Mac on `llmeval/tools/general-questions.json` (40 questions). Nothing here is built yet; see "Decisions for the owner" at the end.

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
| Wikipedia top-3 | not measured (429) | | | | The one question fetched (egg) had Boiled, Poached and Pickled egg in its top 3; none gives a time |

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

