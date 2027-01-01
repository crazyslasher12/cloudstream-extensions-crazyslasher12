# Provider site-fidelity audit

Snapshot date: 2026-12-21. This is a research baseline, not a pass/fail certification. Homepage observations combine the latest automated homepage snapshot with live indexed source pages. Source sites can change without notice. A row is not considered implemented merely because it appears in this inventory.

## Provider inventory and observed site personality

| Module | Source | Homepage/catalogue structure observed | Current implementation direction / audit focus |
|---|---|---|---|
| Anime4i | https://anime4i.com/ | Popular Today; Latest Release; alphabetic catalogue; live homepage also exposes new/recommended and popularity content. | Current parser has Popular Today, Latest Release, Recommendation, New Series, and weekly/monthly/all-time ranking paths; compare each selector against the actual homepage and keep the A-Z/catalogue route separate. |
| AnimeCube | https://animecube.live/ | Recently Updated; schedule; series/catalogue; season and episode labels, including grouped/ranged releases. | API-backed catalogue plus Recently Updated and schedule. Preserve grouped episodes and season labels; investigate why the monitor sees no direct embeds on its sample page without treating that as proof of no players. |
| ChineseAnime | https://chineseanime.in/ | New Series; Ongoing Series; Popular Today; Latest Release; catalogue filters for status, type, subtitle, ordering and rating; season groupings. | Retain series-vs-movie filters and full catalogue. Verify every homepage row and protect Martial Master and other long-running series from movie misclassification. |
| ChineseAnimeTV | https://chineseanimetv.com/ | A-Z Donghua List; Latest Episodes; Popular This Week; Popular Series; Recently Added; Most Watched Chinese Anime; additional Hindi-story/Chinese-drama sections. | Current implementation exposes several named rows plus A-Z. Keep the donghua-focused catalogue complete; only include other content categories if they are intentionally represented and correctly typed. |
| Donghive | https://donghive.vip/ | Anime Lists with genre, season and studio filters; Donghua Populer weekly/monthly/all-time rankings; featured, popular and latest content; list-mode catalogue. | Current implementation has featured, Popular Today, Latest Release, Recommendation, Donghua Baru and ranking tabs, plus list-mode fallback. Confirm localized heading/selector variants and all catalogue filters. |
| DonghuaFun | https://donghuafun.com/ | Schedule; Last Update; Donghua News; Play History; app update/promotional blocks; ranked Today/Weekly/Monthly/All views. | Current parser supports ranking and Last Update routes. Separate real donghua catalogue content from news, play-history and app-promo blocks; verify the schedule route and page-specific pagination. |
| DonghuaNation | https://donghuanation.com/ | Recently Updated; Completed Donghua; Popular Episode; schedule; multi-page series catalogue. | Current implementation supports recent, new releases, popular episodes, completed and schedule. Verify all tab contents and paging against the site; preserve the existing episode/archive behavior. |
| DonghuaWorld | https://donghuaworld.live/ | Hot Series Update; Latest Release; Recommendation; weekly/monthly/all-time popularity; Series Lists archive with genre filters. | Current implementation has the home rows and archive routes. Verify homepage sections, series archive filters, and that episode rows remain distinct from series cards. |
| DonghuaZone | https://www.donghuazone.com/ | Latest Episode; Movie; Popular Donghua (weekly/monthly/all-time); Latest Blog; Blogger/Atom catalogue feed. | Current code primarily uses the Atom feed for latest episode pagination with homepage fallback. This is a high-priority layout gap to investigate: separate episode feed, movie section, ranking tabs, and blog posts without mixing blog posts into the donghua catalogue. Latest automated probe was HTTP 429 and is inconclusive. |
| LMAnime | https://lmanime.com/ | Featured/Watch Now content; Latest Release; A-Z Anime List; alphabetic pages; broad series and movie catalogue. | Current implementation has Latest Release, Completed Series and Recommendation plus catalogue routes. Verify A-Z list parsing and distinguish series/movie rows. |
| MisterDonghua | https://misterdonghua.com/ | Popular Today; Weekly Schedule; Latest Release; Completed; Recommendation; Popular Animes weekly/monthly/all-time; NEW ANIME; Recent Donghua; extensive type/status/subtitle filters. | Current implementation already models many home rows. Verify every section selector and catalogue filter; preserve joined episode ranges and source ordering. |
| MyDonghua | https://mydonghua.com/ | Hot Anime; Latest Release; New Series; Completed Series; Trending Series; ongoing/completed catalogues and A-Z list. | Current implementation has five home rows plus catalogue routes. Verify the full A-Z and ongoing/completed catalogues and avoid collapsing episode archives into single movies. |
| NarulDonghua | https://naruldonghua.com/ | Featured Watch Now; Popular Today; Latest Release; Comic; Recommendation; Popular Donghua weekly/monthly/all-time; multi-language/multi-sub labels; recommendations. | Current implementation has most named rows. Audit comic vs donghua separation, language labels, featured cards, and every real server/player option. |
| XiaoBhai | https://xiaobhaidonghua.com/ | Weekly Schedule; Popular Today; Latest Release; Recommendation; Ongoing Series; New Movie; New Series; popularity rankings. | Current implementation models these rows. Verify each selector, poster recovery, episode archive ordering, and the distinction between movie and series catalogue entries. |

## Current automated source snapshot

The latest source-monitor run on 2026-12-21 reported 13 sites responding with HTTP 200 and DonghuaZone inconclusive at HTTP 429. The report checks reachability, redirects, catalogue-link volume, and sample-page embeds; it does not prove CloudStream playback or audio.

| Provider | Home | Sample route | Catalogue links | Direct embeds | Monitor state |
|---|---:|---:|---:|---:|---|
| AnimeCube | 200 | 200 | 8 | 0 | HEALTHY |
| DonghuaFun | 200 | 200 | 175 | 1 | HEALTHY |
| Anime4i | 200 | 200 | 95 | 3 | HEALTHY |
| ChineseAnime | 200 | 200 | 62 | 2 | HEALTHY |
| ChineseAnimeTV | 200 | 200 | 135 | 6 | HEALTHY |
| DonghuaNation | 200 | 200 | 142 | 1 | HEALTHY |
| DonghuaWorld | 200 | 200 | 94 | 2 | HEALTHY |
| Donghive | 200 | 200 | 44 | 4 | HEALTHY |
| DonghuaZone | 429 | 429 | 0 | 0 | INCONCLUSIVE |
| LMAnime | 200 | 200 | 45 | 2 | HEALTHY |
| MisterDonghua | 200 | 200 | 129 | 0 | HEALTHY |
| MyDonghua | 200 | 200 | 120 | 2 | HEALTHY |
| NarulDonghua | 200 | 200 | 62 | 3 | HEALTHY |
| XiaoBhai | 200 | 200 | 185 | 1 | HEALTHY |

The direct-embed count only measures the sampled episode page itself. Nested mirror pages and player controls need separate inspection.

## Required next audit passes

1. For every provider, choose representative ordinary episode, long-running series, multi-episode/range entry, movie, and special pages where available.
2. Record every server/player control exactly as the source labels it, the destination URL or payload, required referer/headers, host, subtitle/language label, and whether CloudStream's callback actually emits a link.
3. Compare the full source episode archive against CloudStream output, including the first episode, latest episode, gaps, seasons, and source-defined ordering.
4. Compare every homepage row and catalogue route against source headings, cards, counts, pagination, and filters. Exclude ads/comments/profile widgets but retain genuine content sections.
5. Add reproducible fixtures and mark PASS/FAIL/BLOCKED/UNKNOWN only when supported by evidence.

## Safety and preservation

Do not replace a working extraction path simply because another implementation looks cleaner. Add fallbacks around known-good routes, not over them. Do not label a player as working based only on an iframe URL or non-empty resolver result. Do not change production package versions until a provider's source change is ready for a complete build and manifest comparison.


## January 1, 2027 follow-up — fabricated homepage row prevention

AnimeCube's Schedule and Recently Updated homepage sections now remain separate from its All Donghua catalogue. If a source section is empty or its homepage request fails, the provider no longer substitutes the entire catalogue into that section. This avoids displaying unrelated catalogue cards as if they were part of the site's Schedule or Recently Updated rows. The dedicated All Donghua catalogue retains its source-backed catalogue fallback. Other providers' homepage fallbacks were reviewed separately: selector-level alternatives that still parse real cards are retained; a catalogue-wide fallback must not be used to populate an unrelated homepage row.


ChineseAnime's Featured Series row now uses only the site's actual hero/featured widget. The previous fallback that populated it with the first eight generic catalogue cards has been removed; an absent featured widget now yields no featured cards instead of a fabricated row.
