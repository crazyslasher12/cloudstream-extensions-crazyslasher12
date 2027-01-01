# Project handoff — 2026-12-21

Repository: `crazyslasher12/cloudstream-extensions-crazyslasher12`  
Primary branch: `main`  
Published package branch: `builds`  
Scope: all 14 native providers; keep one umbrella repository.

## Durable playback standard

For every genuinely playable source a provider website exposes, exhaust legitimate CloudStream-compatible discovery and extraction paths before classifying it as unavailable. Inspect actual player tabs/buttons/selects, hidden panels, iframes, embeds, HTML, scripts/client bundles, encoded payloads, private/public IDs, APIs, redirects, nested hosts, HLS/DASH manifests, and proven built-in or provider-specific extractors. Preserve original audio, actual English subtitle tracks, required headers, and synchronization where available. Keep every real player; do not invent URLs, IDs, players, subtitle tracks, or fallbacks. Do not bypass DRM, authentication, subscription/paywall restrictions, or other access controls.

Protect working site-faithful catalogs, homepage rows, posters, series/movie classification, episode archives, numbering/order, season/part labels, and lightweight CloudStream behavior. Never remove a working route while adding a fallback.

Acceptance labels: PASS, FAIL, BLOCKED, UNKNOWN. A build, package publication, HTTP 200, or extracted iframe is not proof of CloudStream playback. Link callback, actual in-app playback, audio, English subtitles, and synchronization are separate checks.

The full durable standard is also documented in the README under “Player recovery and playback standard”.

## Changes completed in this work session

- Added the expanded playback/audio/subtitle/fallback standard to `README.md`.
- Fixed AnimeCube's Dailymotion subtitle parser to support both legacy flat subtitle maps and the newer nested `subtitles.data` map, preserving real language labels and request headers.
- Bumped AnimeCube from version 23 to version 24. The version 24 package is published in `builds` and appears in the 14-provider `plugins.json` manifest.
- Added an exact AnimeCube diagnostic for Soul Land 2 episode 178, resolving the current episode code from the live catalogue/context rather than guessing.
- Improved browser audit handling of hidden native player selects by setting the selected value and dispatching bubbling input/change events.
- Extended the player audit to decode the actual `secure.9anime.cx` packed JWPlayer config, probe all eight worker mirrors, and verify the English SRT asset; added a base-62 Packer decoder regression test.
- Improved the AnimeCube browser probe to reuse the preceding focused probe's verified API/GEO evidence instead of repeating a browser-context request that can be blocked by Cloudflare.
- Added `pipefail` to the focused workflow pipelines so Python failures cannot be hidden by `tee`.

## Verified AnimeCube episode 178 evidence

Target page: `https://animecube.live/watch/scnz676`  
Episode code: `scnz676`  
Sources API: HTTP 200; encrypted response successfully decrypted.  
Available source: one Dailymotion source, quality 4K, private ID `k4kDgdy192YZKmMrMkS`.  
Dailymotion GEO metadata: HTTP 200.  
HLS master playlist: HTTP 200; separate original-audio group present with two audio rendition entries.  
Subtitle response: enabled, with ten actual tracks (French, Spanish, Portuguese, Italian, German, Arabic, Hindi, Bengali, Malay, Indonesian). **No English subtitle track is exposed by this episode's current Dailymotion source.** Do not label another language as English or fabricate a track.

AnimeCube v24 emits the actual available subtitle structure and retains the HLS master. In-app CloudStream playback, English subtitles, and audio/subtitle synchronization have not yet been verified. The headless browser did not expose the site's Source button, but the direct public sources API and GEO/HLS path were independently confirmed.

## Audit status

- The public repository contains 14 provider modules and the published manifest contains 14 plugin entries.
- The focused AnimeCube diagnostic workflow passed after reusing the successful API probe evidence.
- The AnimeCube version 24 build/package validation passed.
- The 14-provider audit run `50785388314` completed successfully: all offline player/catalogue regression tests passed; 14 homepage/catalogue probes and 34 episode/player-script samples were inspected; Chromium inspected 24 episode pages and their controls, hidden selects, frames, and network handoffs.
- Audit artifact: `provider-scrape-report-388.zip` (artifact ID `17431537179`, SHA-256 `5d1eac0a7e22c83f0ae430b3144a9a537bbb3bac7a9db392d9133bdfb4b1270c`).
- Reachability: 11 provider home/sample pages responded; DonghuaFun returned 403, DonghuaNation returned no response, and XiaoBhai timed out/no response. These three remain INCONCLUSIVE, not declared offline.
- Observed player families: Anime4i (Dailymotion, OK.ru); ChineseAnime (Dailymotion, Rumble); ChineseAnimeTV (Dailymotion, Rumble, GDrivePlayer); DonghuaWorld (Odysee); DonghuaZone (secure.9anime.cx); LMAnime (MP4Upload, Dailymotion, Rumble, Morencius, OK.ru); MisterDonghua (Dailymotion, Rumble, VidHide, OK.ru, LPlayGo and direct CDN media); MyDonghua (Dailymotion, OK.ru); NarulDonghua (ByseJikuar, Dailymotion, AbyssPlayer). Donghive's selected page returned no player candidates; this is not a site-wide failure. AnimeCube's generic page scrape missed its player, but its exact episode 178 API/GEO route was independently recovered by the focused probe.
- Hidden native player selects were found on Anime4i and MisterDonghua and were successfully exercised by dispatching input/change events. DonghuaZone exposed Multi Sub, Indo Bagus Sub, and Eng Good Sub buttons.
- DonghuaZone's secure.9anime.cx page returned HTTP 200 and exposed a packed JWPlayer configuration, eight worker mirrors, and subtitle config including English. PR #46 routes this real host through the provider's existing bounded JWPlayer/media-pool resolver.
- The PR #46 browser fixture set adds exact Soul Land 2 episode 178 pages from MisterDonghua and Anime4i. The next main-branch audit will run the 14 base provider pages plus these two targeted fallbacks in Chromium; the broader HTTP/script scrape remains broader.
- Earlier probes for DonghuaNation and XiaoBhai were network-inconclusive; do not call those sites or providers broken without a fresh successful page probe.

## Latest post-merge live verification — run 50793141684

- PR #47 merged as commit `b34ff2375c5699b7bbc8c1c6cac13b2332c2be8f`. It adds the dedicated Yurn JWPlayer resolver to MisterDonghua and bumps the provider to v74.
- Main build run `50792176006` completed successfully. A subsequent diagnostic-only build run `50793141641` also passed. Offline player-discovery tests, catalogue tests, native Kotlin build, package/index verification, CloudStream version enforcement, and publication of the `builds` branch all passed.
- The public `builds/plugins.json` contains 14 entries. Published versions: DonghuaZone v81 and MisterDonghua v74.
  - Public CloudStream repository manifest: `https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/repo.json`
  - Public package index: `https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/plugins.json`
  - DonghuaZone package: `https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/DonghuaZone.cs3`
  - MisterDonghua package: `https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/MisterDonghua.cs3`
  - DonghuaZone SHA-256: `195207b810f9f12bc3000970a1df04e4455ce52e3d264f6518cb6cc2e06f69ba`
  - MisterDonghua SHA-256: `45cb1df739828db34a10fe37b93cf58c402e862a8453baf9faa41bb4eddd2cc4`
- Latest post-merge 14-provider/player audit run `50793141684` completed successfully. All 14 provider homepage/sample checks returned HTTP 200 and were classified HEALTHY. Chromium inspected 17 pages, including both exact Soul Land 2 episode 178 fallback pages and the MisterDonghua legacy hash-player candidate.
- Audit artifact: `provider-scrape-report-397.zip` (artifact ID `17435330250`, SHA-256 `b104468da161d9f06b4e0e2aa168d500471b863e05f4a2074598aa4b8f7403be`). The browser probe now captures same-site XHR/fetch responses and small JSON/HLS/VTT body previews so tokenized player APIs can be inspected instead of merely noting HTTP status.
- DonghuaZone `secure.9anime.cx`: eight worker mirrors, all HTTP 206 `video/mp4`; ten subtitle tracks including English; English SRT asset valid; player page 200. The site config advertises a 360p MP4 source. In-app playback remains to be confirmed.
- XiaoBhai: page and Dailymotion GEO metadata returned HTTP 200; HLS was exposed and seven subtitle tracks included English. Its earlier timeout was transient/inconclusive.
- Exact MisterDonghua Soul Land 2 episode 178: Archive.org direct 4K MP4 returned HTTP 206 (filename identifies ENGSUB + MULTI CC); Rumble HLS returned HTTP 206 with eight variants; OK.ru and Yurn pages returned HTTP 200; Dailymotion GEO player and HLS manifest returned HTTP 200. The browser audit exercised Dailymotion, Rumble, and OK.ru frames and captured their network handoffs.
- Yurn's packed JWPlayer config exposes two live HLS mirrors (hls3 HTTP 200; hls2 HTTP 206) and advertises 2160p. The player script includes an English-audio selection routine, but the fetched HLS master exposed one variant and no separate audio group, so actual audio-track selection still needs in-app playback confirmation. It exposes two separate VTT sidecars (Indonesian and Japanese), both HTTP 200; there is no separate English VTT in the current config. The episode/server labels identify the video as ENGSUB + MULTI CC; do not mislabel either sidecar as English. The v74 resolver emits both HLS mirrors and all actual VTT tracks with the Yurn referer.
- Exact Anime4i Soul Land 2 episode 178: Dailymotion GEO player and HLS manifest returned HTTP 200. Its current metadata exposed a Vietnamese autogenerated subtitle track, not a separate English track. The page title says English subtitles, but no English sidecar was independently verified.
- DonghuaNation's `xianxiaplayer.online` is already handled by its custom `loadMyplayer` resolver: it fetches the tokenized config API and emits actual sources/tracks. Do not add a duplicate generic resolver.
- The remaining `misterdonghua.in/#hd9izx` candidate was investigated with Chromium. Its same-origin API request `/api/public/resolve?file1=hd9izx&host=misterdonghua.in` returned HTTP 404 with JSON `{"ok":false,"error":"not found"}`. This is not a playable source; do not add a resolver or fabricate a fallback for it.
- Browser-side site-script errors were observed on some pages (including NarulDonghua `loadMi is not defined`, Donghive stack overflow, and selector errors on a few sites). These did not invalidate the static player candidates or HTTP probes; keep them as site-side/browser diagnostics, not automatic provider failure classifications.

## Permanent player extraction and subtitle/audio standard

1. Discover every real server option, hidden selector, iframe, mirror page, network handoff, API/config endpoint, and direct media URL on the source page.
2. Try the applicable CloudStream built-in extractor first, then proven provider-specific handling for direct MP4, HLS/DASH manifests, Dailymotion private IDs/GEO metadata, Rumble, OK.ru, VidHide/MP4Upload, Odysee, ByseJikuar, JWPlayer, packed JavaScript, tokenized JSON APIs, redirects, and alternate/mirror routes.
3. Treat a source as playable only after a real media link or manifest is extracted; an HTTP 200 player shell alone is not success. Keep all genuine server choices and do not invent players or fallback URLs.
4. Preserve HLS master playlists when they carry audio groups or quality variants. Emit every actual subtitle file/track with its true language and required referer/headers. Do not label Vietnamese, Indonesian, Japanese, or another language as English.
5. Keep audio and subtitles associated with the same source. Distinguish hard-subbed video from separate SRT/VTT/ASS tracks. If no separate English subtitle exists, say so rather than fabricating one.
6. When one route fails, try other actual routes from the same page: mirror pages, embedded configs, private IDs, tokenized APIs, packed scripts, direct media, official feeds, and alternate player manifests. A transient 429 from a probe is inconclusive if the episode/player routes still work.
7. Preserve working catalogs, numbering, posters, and playback while fixing extraction. Do not trade away known-good behavior for a speculative extractor.
8. After provider changes, run regression tests, build all modules, bump the changed provider version, verify the published `.cs3` package, `plugins.json` entry and hash, and check CloudStream update recognition.
9. Keep this handoff current with every meaningful audit, fix, test result, version, artifact, regression, and next action so interrupted chats can resume without repeating work.

## Latest 14-provider browser audit — run 50983204294 (2026-12-22)

- Status: CHECKED. The diagnostic rerun completed; all offline player/catalogue regression checks passed.
- Chromium sample-page reachability: 13 of 14 provider pages returned HTTP 200. DonghuaZone returned HTTP 429 with no frames or network requests from the browser probe.
- The DonghuaZone 429 was investigated against the live sample page and the Kotlin provider/plugin request paths. The evidence points to an upstream anti-bot/rate-limit or CI-IP restriction; no provider-code defect was confirmed. Keep this as an external-access diagnostic, not a confirmed playback failure. Do not change working provider code speculatively.
- Targeted MisterDonghua and Anime4i Soul Land 2 episode 178 browser probes returned HTTP 200. Other page probes returned HTTP 200, though a zero-frame result is not proof of playback failure or success.
- Audit artifact: `provider-scrape-report-405` (artifact ID `17515457741`).
- Workflow: `https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/50983204294`.
- Limitation: browser probes observe page status, selectors, frames, and network handoffs; they do not execute Kotlin providers or certify Android playback, audio sync, or subtitle rendering. Those remain separate in-app checks.

## NarulDonghua ByseJikuar repair — PR #48 merged (2026-12-22)

- PR #48 was merged to `main` as commit `d76f36d7e79f845a468a04820f771cf2ec91150f`: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/pull/48
- NarulDonghua was bumped from v60 to v61 and is published in `builds/plugins.json`. Published package hash: `sha256-86abfb0a319894736e8ef83f00c32fb6145f5b878575e9325007ec9f75b595d3`.
- Main build run #2224 completed successfully, including all 14 native packages, repository index validation, and CloudStream version-enforcement checks: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/50991690646
- The Byse resolver now iterates every distinct real source URL in the decrypted payload rather than only the first. Subtitle discovery walks nested caption/track metadata, deduplicates URLs, preserves explicit language labels, and no longer invents English when a language is absent.
- Added the live Dao of the Bizarre Immortal episode 1 page to both the player probe and Chromium browser audit. Live page/player probe: HTTP 200; candidates include Byse Jikuar (`/d/nrgjisk9qgc6/...`), GeoDailymotion (two player references), and AbyssPlayer. This establishes reachable site-provided choices, not successful Android playback.
- Full 14-provider browser audit run #406 completed successfully; report artifact: `provider-scrape-report-406` (SHA-256 `500aa8cc8df612a043c2acdec33050a9a2b7ffd0b2f59518b2be1ce408692d76`). Run: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/50991690597.
- Audit coverage: all 14 homepages and sample catalogue/episode pages returned HTTP 200 in the autonomous monitor. Chromium selector/network inspection observed site-provided choices including: AnimeCube Dailymotion private ID; DonghuaFun Dailymotion; Anime4i Dailymotion and OK.ru; ChineseAnime Dailymotion and Rumble; ChineseAnimeTV Dailymotion and Rumble with explicit English/multilingual language choices; DonghuaNation Dailymotion, Rumble and XianxiaPlayer; DonghuaWorld Odysee; Donghive DTube, OK.ru and Morencius; LMAnime Dailymotion, OK.ru, Morencius, MP4Upload and Rumble; MisterDonghua Dailymotion, Rumble, VidHide and OK.ru; MyDonghua Dailymotion and OK.ru; NarulDonghua Byse Jikuar, Dailymotion and AbyssPlayer; XiaoBhai Dailymotion.
- Important audit limitations/findings: DonghuaZone's Chromium request was rate-limited (HTTP 429 / challenge), so its player selector was not independently inspected. NarulDonghua's live page raised the site-side JavaScript error `loadMi is not defined`; the static page probe still identified Byse Jikuar, Dailymotion and AbyssPlayer. AnimeCube's source API returned one Dailymotion private ID but no direct URL; the provider's GEO/private-ID resolver is the intended extraction path and still needs CloudStream in-app playback validation. MisterDonghua's VID HIDE option was present, but its sample did not expose a corresponding browser frame during this run. These are not marked as confirmed playback failures.
- The browser audit and offline regression suite are complete, but the audit is diagnostic—not proof that every server successfully plays in Android or that audio/subtitles synchronize. Keep app-level validation UNKNOWN until tested in CloudStream.
- Android in-app playback, audio, English subtitle rendering, and synchronization remain UNKNOWN until tested in CloudStream.

## Next actions — do not mark the project finished
1. Review live browser audit run #406 and its artifact for NarulDonghua's Byse Jikuar selector, frames, and network/API handoff. Verify that every source and subtitle track observed in the actual decrypted payload is emitted; do not replace this resolver with upstream ByseSX.
2. Run in-app tests for DonghuaZone v81, MisterDonghua v75, and NarulDonghua v61: link callbacks, playback, audio, English subtitles, subtitle synchronization, and every site-provided server choice. Keep app-playback status UNKNOWN until tested in CloudStream.
3. Continue comparing every newly observed host with CloudStream built-in extractors and proven third-party implementations. Register custom aliases where upstream matches only a different `mainUrl`; do not assume similar hostnames are automatically recognized.
4. After any further provider code changes, rebuild all modules, bump versions, verify package hashes and the 14-entry index, and confirm CloudStream recognizes the update.

## Resume rule

When continuing after an interrupted chat, read this file and the README standard first, inspect the latest `main` and `builds` commits plus current workflow runs/artifacts, then continue the open actions above. Preserve all known-good provider behavior and all prior project decisions.


## Provider performance and lightweight-loading pass — 2027-01-01 (merged and published)

- PR #49 merged to `main` as squash commit `f8e50d826c8d93d755ec1fb465767adf3d2a7a27`: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/pull/49
- PR build run #2227 passed all offline player-discovery tests, catalogue regression tests, Python validation and the complete native build/package/index/version checks.
- Main build run #2228 initially hit a transient JitPack resolution failure for `com.github.recloudstream:gradle:-SNAPSHOT`; retry attempt 2 passed. This was dependency resolution, not a Kotlin/provider compilation error.
- Main build run #2228 attempt 2 passed: all 14 native packages built; package/index validation passed; all changed versions were confirmed higher than the published index; the `builds` branch was published. Run: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53117374377
- Published `builds/plugins.json` still contains exactly 14 entries. Updated versions: Anime4i v76, ChineseAnime v68, ChineseAnimeTV v62, DonghuaWorld v91, DonghuaZone v82, LMAnime v55, MisterDonghua v76, MyDonghua v60, NarulDonghua v62. Unchanged versions remain AnimeCube v24, Donghive v33, DonghuaFun v12, DonghuaNation v69 and XiaoBhai v40.
- Nine providers now use a 15-second single-flight homepage HTML cache guarded by a coroutine Mutex and concurrent homepage-row loading: Anime4i, ChineseAnime, ChineseAnimeTV, DonghuaWorld, DonghuaZone, LMAnime, MisterDonghua, MyDonghua and NarulDonghua.
- DonghuaNation deliberately remains sequential because its home rows use distinct `?ru_tab` routes and a separate schedule/recent route. AnimeCube retains its API-backed cache. Donghive, DonghuaFun and XiaoBhai already use the default concurrent homepage behavior.
- No `loadLinks`, extractor, player, audio, subtitle, referer, episode parser, catalogue selector or poster parser was changed. The optimization only coalesces duplicate homepage downloads and avoids serial delays where the same homepage is shared.
- `PROVIDER_PERFORMANCE_AUDIT.md` documents each provider's decision. `.github/scripts/test_provider_performance.py` now checks all 14 provider modules, all 14 link-loading entrypoints, the nine single-flight caches, the one intentionally sequential provider, and latency instrumentation.
- The autonomous source monitor now records home and sample-episode network response latency. Run #115 succeeded; all 14 homepage and sample routes returned HTTP 200. Example one-shot CI timings included ChineseAnime homepage 1,183 ms and episode sample 1,896 ms. These are origin/runner network timings, not CloudStream end-to-end UI measurements. Artifact: `cloudstream-source-health-115`. Run: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53117374437
- Post-merge player scrape/browser audit run #408 succeeded. All 14 base provider home/sample pages returned HTTP 200; Chromium inspected 14 base pages plus four targeted pages (18 pages total). Artifact: `provider-scrape-report-408`. Run: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53117374419
- Current observed player families in the sample audit: AnimeCube Dailymotion private-ID source API; DonghuaFun Dailymotion; Anime4i Dailymotion and OK.ru; ChineseAnime Dailymotion and Rumble; ChineseAnimeTV Dailymotion, Rumble and GDrivePlayer/partner API choices; DonghuaNation Dailymotion, Rumble and XianxiaPlayer; DonghuaWorld Odysee; Donghive DTube, OK.ru and Morencius; DonghuaZone secure.9anime/JWPlayer; LMAnime MP4Upload, Dailymotion, Rumble, Morencius and OK.ru; MisterDonghua Dailymotion, Rumble, VidHide, OK.ru, LPlayGo, Yurn and direct Archive.org media on targeted episode probes; MyDonghua Dailymotion and OK.ru; NarulDonghua ByseJikuar, Dailymotion and AbyssPlayer; XiaoBhai Dailymotion.
- Player audit caveats: AnimeCube's page probe did not expose an iframe/select, but the episode sources API returned a Dailymotion private ID; the existing private-ID/GEO route remains the intended path. Some sites still throw site-side JavaScript/selector errors during Chromium interaction (notably Donghive stack overflow and NarulDonghua `loadMi is not defined`); static player candidates remain separately recorded. DonghuaZone's current browser sample produced one player frame. These diagnostics do not establish Android playback failure or success.
- Focused DonghuaWorld Odysee diagnostic run #23 also succeeded: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53117374432
- Remaining acceptance check: in-app CloudStream verification of playback, audio selection, English subtitle rendering and synchronization. Do not claim those are proven by CI, source-page probes or browser frames. Compare repeated monitor timings after future weekly runs before claiming measured device-level speedup.

## Next actions

1. Ask the user to refresh the repository in CloudStream and verify the nine bumped versions are offered/installed.
2. Compare ChineseAnime cold/warm homepage load against the previous behavior on the user's device; use logs to check duplicate homepage requests are reduced.
3. Test actual playback, audio and English subtitles on representative providers and all discovered player options, prioritizing the known multi-server providers and the previous problem episodes.
4. Continue the six-hour source monitor and weekly 14-provider player/browser audit. Fix confirmed regressions while preserving all known-good routes.

## Resume rule

When continuing, read this file and `PROVIDER_PERFORMANCE_AUDIT.md`, inspect the latest `main` and `builds` commits plus current workflow runs/artifacts, and continue from the remaining in-app validation. Preserve every real source/player, English subtitle and audio path; never treat a successful build or HTTP 200 as proof of playback.

## Latest title and duplicate-card repair — 2027-01-01

- PR #50 merged as commit `7d1450a56a51072bafd4ed1b405806f2e7b533d1` after its isolated native build, offline player-discovery regression tests, episode/catalogue regression tests, package/index verification, and CloudStream version-enforcement checks passed (workflow run `53119109139`).
- ChineseAnime homepage sections now deduplicate repeated source cards by result URL; DonghuaWorld homepage sections deduplicate repeated card URLs while preserving distinct episode URLs and site rows.
- MisterDonghua no longer treats the global logo heading/SEO slogan as a series title. Detail pages prefer real content headings and use a sanitized Open Graph title fallback, excluding the site's “Available Ads Free” branding.
- Package versions raised: ChineseAnime 69, DonghuaWorld 92, MisterDonghua 77. The merge-commit main build and published `builds/plugins.json` verification are still required before telling the user to refresh.
- Current public manifest audit: exactly 14 entries, no duplicate plugin names, and no “Ad Free”/ “Ads Free” phrase in plugin names or descriptions.
- Static source audit confirms all 14 provider implementations include the shared Dailymotion private-ID resolver, site subtitle discovery, and CloudStream built-in/custom extractor dispatch. This is source-code coverage, not proof of every individual in-app stream.
- Latest 14-provider live source/player audit: all 14 home/sample pages returned HTTP 200. Browser inspection exercised real player controls and network handoffs; pages without candidates were catalogue/series pages or pages where no player is currently exposed. AnimeCube watch samples require the API/private-ID recovery path. NarulDonghua's live episode HTML exposed a lazy-loaded Dailymotion iframe and a ByseJikuar route despite a site-side `loadMi is not defined` script error; provider-side extraction already scans lazy data attributes and both host routes.

## Latest January 1 live audit and published build — 2027-01-01

- PR #50 is merged to `main` as `7d1450a56a51072bafd4ed1b405806f2e7b533d1`; the final handoff update is recorded on `main` at `f7dfe72292fb47ba8184fe61512168b32d234848`.
- Final main build run #2232 succeeded: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53119256561. All offline player-discovery tests, catalogue/episode regression tests, native Gradle build, package/index validation, CloudStream version enforcement and `builds` branch publication passed.
- Published `builds/plugins.json` was re-read after publication: exactly 14 entries, 14 unique internal names, and no "Ad Free"/"Ads Free" wording in plugin names or descriptions. Current versions: Anime4i 76, AnimeCube 24, ChineseAnime 69, ChineseAnimeTV 62, Donghive 33, DonghuaFun 12, DonghuaNation 69, DonghuaWorld 92, DonghuaZone 82, LMAnime 55, MisterDonghua 77, MyDonghua 60, NarulDonghua 62, XiaoBhai 40. Only the three packages changed by PR #50 were bumped in this pass.
- The post-merge 14-provider player/browser audit run #409 completed successfully: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53119241490. Artifact `provider-scrape-report-409`, ID `18393771240`, SHA-256 `b76766f2bb398cad58626d7228c5ee96de3576753f604b0c1a66b9d0a2e04fd8`.
- All 14 homepage and sample episode routes returned HTTP 200 in the source monitor. Chromium inspected 14 provider samples plus targeted Soul Land 2 episode 178 pages on MisterDonghua and Anime4i, and a NarulDonghua ByseJikuar sample. The report recorded site-provided player families and network handoffs; no existing provider route was removed by this title/deduplication repair.
- Diagnostic caveats: AnimeCube's generic watch sample exposed no player in the headless browser because its API requests were challenged (HTTP 403); retain the exact AnimeCube episode 178 API/private-ID/GEO recovery evidence documented above and do not treat this generic sample as a regression. DonghuaZone's Chromium request was redirected to a Google challenge (HTTP 429), so that browser interaction was inconclusive; retain the already verified secure.9anime/JWPlayer path. NarulDonghua's site script still reports `loadMi is not defined`, while the page exposes lazy-loaded Dailymotion and ByseJikuar paths. Some Dailymotion/host probes return access restrictions from the CI network despite metadata being reachable; do not label these dead without testing the provider's actual request context.
- This audit, like earlier audits, cannot prove Android CloudStream playback or subtitle synchronization. Keep those statuses UNKNOWN until in-app tests are performed. Do not claim English subtitles where the actual source does not expose English; AnimeCube episode 178's currently verified Dailymotion source exposes non-English tracks only.
- No further source changes were justified by the live report: observed blocked/challenged probes were environmental or site-side, while the provider code already retains the relevant lazy, private-ID and multi-host extraction paths. Re-open a specific route only if CloudStream logs show a reproducible failure.

## CloudStream upstream extractor-database cross-check — 2027-01-01

- Cross-referenced the provider host families observed in the January 1 live audit against the official CloudStream core source at `recloudstream/cloudstream`, commit `f2ffe6a21b62d1e79ae0db31db7fe5cfa4eef57c`.
- The current upstream extractor registry/source contains built-in handlers or registered aliases for Dailymotion and GeoDailymotion, OK.ru HTTP/HTTPS/mobile, ByseSX and its named Byse variants, MP4Upload, VidHide/VidHidePro and FileLions variants, Internet Archive, Google Drive Player variants, and JWPlayer. Keep passing these URLs through CloudStream's normal `loadExtractor` dispatch where applicable; avoid maintaining redundant copies of upstream implementations unless a verified host-specific mismatch requires one.
- The exact host names Rumble, Odysee, ByseJikuar, AbyssPlayer, Morencius and DTube were not found as matching named extractors in the official core source search. Do not assume they are automatically supported by a similarly named alias. Retain the repository's explicit Rumble, Odysee, ByseJikuar/site-specific, AbyssPlayer and other custom extraction paths; test each on its real source URL and preserve its referer, headers, media variants and subtitle callbacks.
- Reviewed the Phisher community repository `phisher98/cloudstream-extensions-phisher` as an additional reference. Its public docs index lists AnimeXin and DonghuaStream, but the targeted source search did not expose directly reusable implementations for our audited Dailymotion, MultiSub, Odysee or Byse routes. Treat its index/provider conventions as a secondary reference, not evidence that a host is supported by CloudStream core.
- This is a source-database compatibility audit, not a runtime playback test. It provides a reliable way to distinguish upstream built-ins from custom handlers, but it cannot bypass device-side Cloudflare/login challenges or prove an episode's audio/subtitle sync.
- The repository's shared Dailymotion private-ID resolver, shared Odysee SDK/CDN resolver, DonghuaNation Rumble resolver, NarulDonghua AbyssPlayer resolver, and per-provider site parsers remain in place. No code changes were justified solely by a host-name search; avoid adding duplicate extractors without a reproducible failed resolution.


## Exhaustive MisterDonghua mirror resolution and server-order preservation — 2027-01-01 (published)

- Live player diagnostics found the MisterDonghua Soul Land 2 episode 178 page advertising Dailymotion, Rumble, VidHide and OK.ru options. The wider MisterDonghua sample also exposed LPlayGo and Yurn routes. These are site-provided choices; do not synthesize extra server entries.
- Removed the arbitrary `mirrorValues.take(12)` limit. All distinct, non-empty, enabled mirror options are now considered, rather than silently omitting a genuine player after option twelve.
- Preserved the source site's server order instead of sorting Rumble/OK.ru ahead of the selected server. The selected server remains first; the shared bounded resolver runs candidates concurrently but emits callbacks in input order. This avoids reordering site options that may represent different audio/subtitle variants.
- Added offline regression assertions for no fixed mirror cap, source-order preservation and bounded player resolution. MisterDonghua is v80.
- Final native build run #2245 succeeded: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53122090217. Native packages, repository index and CloudStream version enforcement passed; the `builds` branch was published.
- Re-read public `builds/plugins.json`: exactly 14 entries and 14 unique internal names. MisterDonghua v80 package hash: `sha256-6f750a122dd8f678aad40037afc71a4d6070ce61ca91425e1a367ae6e2b44d46`; package size 91,068 bytes.
- The fresh 14-provider diagnostic run #411 is in progress: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53122083167. All 14 homepage/catalogue route checks and all 14 episode-page scrape steps passed; Chromium selector/network inspection is still running. Do not mark the 14-provider audit complete until that final browser step and artifact review finish.
- CloudStream in-app playback, audio selection and English subtitle rendering/synchronization remain UNKNOWN until tested on device. The published build and live page probes do not prove those outcomes.


## January 1, 2027 — all-provider source-row and player-cap follow-up

- User requested that every plugin be checked for arbitrary player limits, that catalogues reflect source-site updates quickly, and that fabricated/duplicate/advertising/profile rows and one-item placeholder rows be removed.
- Confirmed AnimeCube had an explicit homepage fallback bug: a failed/empty Recently Updated or Schedule parse could be replaced by the full catalogue, making unrelated titles appear in the wrong row. These rows now return only the cards actually parsed from that source section; a failed homepage fetch returns an empty row. The catalogue fallback remains only for the dedicated All Donghua catalogue route.
- AnimeCube catalogue cache shortened from 10 minutes to 15 seconds; search no longer truncates at 60 results. AnimeCube package version is 25.
- Audited all 14 provider `loadLinks` implementations for truncation of discovered player candidates. No other `take(12)` mirror cap was found. Three providers did have independent player-discovery truncation: Anime4i limited same-origin player scripts and configured endpoints; DonghuaWorld limited player-control nodes to 60, wrapper candidates to six, and nested iframe branches to six; DonghuaZone limited player scripts to four and same-origin configured endpoints to two. Those caps have been removed. Endpoint requests remain restricted to explicitly configured, allowed same-origin hosts and are deduplicated; ordinary media resolution remains bounded-concurrent and deterministic.
- DonghuaWorld nested iframe traversal now follows every discovered iframe branch with cycle detection and a depth guard of eight, rather than truncating the branch list. This is not a mirror-count cap.
- ChineseAnime's separate four-page dated-post fallback remains intentionally scoped: it applies only when no player is exposed on a parent page and prevents crawling an entire unrelated series archive. It is not a cap on server/player options for one episode; revise only if live source evidence shows those dated links are genuine parts of the same parent item.
- Package versions bumped for changed providers: Anime4i 77, AnimeCube 25, ChineseAnime 70, DonghuaWorld 93, DonghuaZone 83. Other providers were not version-bumped because this pass did not change their source code.
- Regression coverage updated to reject the removed discovery caps and protect AnimeCube against catalogue-as-row fallbacks. Build workflow run #2263 is the first full build for the combined changes; do not tell the user to refresh until its native build, tests, package/index/version checks, and builds-branch publication pass.
- A successful build still does not establish in-app playback, audio selection, English subtitle rendering, or synchronization. Keep those statuses UNKNOWN until CloudStream device testing.

- Additional homepage-row audit: ChineseAnime's Featured Series parser previously filled an unrecognized/empty hero widget with the first eight generic catalogue cards. Removed that fallback so the row now contains only cards in the site's actual hero/featured widget; if the source widget is absent, it stays empty. ChineseAnime package version is 70. Regression coverage protects this behavior.


## January 1, 2027 — final publication for homepage/player-cap corrections

- Final native build run #2271 succeeded: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53123228293
- All offline player-discovery, homepage-row and catalogue regression tests passed. Native Gradle build, package/index verification, CloudStream version-enforcement checks, and builds branch publication all passed.
- Re-read published builds/plugins.json: exactly 14 entries, 14 unique internal names, no duplicate plugin names, and no "Ad Free"/"Ads Free" wording in names or descriptions.
- Published package versions: Anime4i 77, AnimeCube 25, ChineseAnime 70, ChineseAnimeTV 62, Donghive 33, DonghuaFun 12, DonghuaNation 69, DonghuaWorld 93, DonghuaZone 83, LMAnime 55, MisterDonghua 80, MyDonghua 60, NarulDonghua 62, XiaoBhai 40.
- The published manifest includes updated package hashes for the five changed providers; CloudStream version enforcement passed. The published repository URL remains https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/repo.json.
- Live 14-provider browser/player-selector audit run #419 is still running after the homepage/catalogue and player-page scrape steps passed. Await its final browser artifact before claiming the browser audit is complete.
- In-app CloudStream playback, actual audio selection, English subtitle rendering and synchronization remain UNKNOWN until the user tests on device.

## MisterDonghua catalogue cleanup — 2027-01-01 (published)

- Fixed the Kotlin triple-quoted title-cleanup regexes so SEO wording such as "Available Ads Free" is actually removed from series/card titles; corrected episode suffix stripping at the same time.
- Removed the text-only Weekly Schedule widget from CloudStream's poster-card homepage rows. The source site still retains its schedule on the website; it is not misrepresented as a CloudStream catalogue row without poster artwork.
- Kept the genuine Featured, Popular Today, Latest Release, Completed, Recommendation, Popular Animes rankings, New Anime, and Recent Donghua rows. Removed extra catalogue sort rows that duplicated the source's own catalogue navigation.
- Home section and featured cards now discard entries without a real poster, preventing blank image tiles. Existing search, episode parsing, Dailymotion/Rumble/OK.ru/VidHide/Yurn and subtitle/audio extraction code was left intact.
- Added/updated a regression test for the title-cleanup and posterless-row behavior.
- MisterDonghua package bumped from v81 to v82.
- Native 14-provider build run #2280 passed, including offline player/catalogue tests, native Kotlin compilation, package/index validation, version enforcement, and builds publication.
- Verified public builds/plugins.json contains 14 entries and MisterDonghua v82 with package URL https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/MisterDonghua.cs3 and SHA-256 ac8362d057a1bee29a3fed38ff6104890246a13753aa50167491925d176c81c9.
- Provider diagnostics run #425 passed offline player/catalogue regression tests, all 14 homepage/catalogue checks, and all episode-page/player-script scrape checks; its Chromium selector audit was still running at the time of this handoff update.
- Live source status: Mister Donghua currently shows Martial Master episode 722 as the latest release and episode 723 as expected Tuesday. No genuine episode-723 player page/link was exposed as published; do not fabricate a CloudStream link. Recheck the live site after its scheduled release.
- Build/diagnostic runs: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53125183756 and https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/53125183735.
