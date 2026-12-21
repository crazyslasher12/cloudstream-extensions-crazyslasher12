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

## Latest post-merge live verification — run 50790520625

- DonghuaZone v81 is published on the `builds` branch and appears in the 14-entry `plugins.json` manifest. The package build and CloudStream version checks passed.
- The post-merge 14-provider run completed successfully. All 14 provider home/sample pages returned HTTP 200 and were classified HEALTHY; Chromium inspected 16 pages (14 standard pages plus the two exact Soul Land 2 episode 178 fallback pages).
- Audit artifact: `provider-scrape-report-393.zip` (artifact ID `17432344183`, SHA-256 `5ab123942d2b26d7d407e2c26dadf52923949f1fe64e019f01c0654f67eaffff`).
- DonghuaZone's `secure.9anime.cx` player is now verified end-to-end at source level: the player page returned HTTP 200; all eight worker mirrors returned HTTP 206 with `video/mp4`; the config exposed ten subtitle tracks including English; the English SRT asset returned HTTP 200 and passed SRT-format validation. The site config advertises one 360p MP4 source. CloudStream in-app playback remains a separate check.
- XiaoBhai is responding again: the sample page and Dailymotion GEO metadata returned HTTP 200, HLS was exposed, and seven subtitle tracks included English. Its earlier timeout was transient/inconclusive, not a confirmed provider outage.
- Exact MisterDonghua Soul Land 2 episode 178 page: Archive.org direct 4K MP4 returned HTTP 206 (filename identifies ENGSUB + MULTI CC); Rumble HLS returned HTTP 206 with eight variants; OK.ru and Yurn player pages returned HTTP 200; the Dailymotion GEO player and HLS manifest also returned HTTP 200.
- Yurn's packed JWPlayer config exposes two live HLS mirrors (hls3 HTTP 200; hls2 HTTP 206), 2160p quality. The player script includes an English-audio selection routine, but the fetched HLS master exposed one variant and no separate audio group, so the actual audio track still needs in-app playback confirmation. It exposes two separate VTT sidecars (Indonesian and Japanese), both HTTP 200; it does **not** expose a separate English VTT track. The page/server labels identify the episode as ENGSUB + MULTI CC, so do not mislabel either sidecar as English.
- The MisterDonghua provider now has a dedicated Yurn resolver in branch `fix/misterdonghua-yurn-player-2026-12-21`, bumping MisterDonghua to v74. It decodes the bounded Packer config, emits both HLS mirrors through `M3u8Helper` (retaining the master for audio handling), and emits every actual VTT track with the player referer.
- Exact Anime4i Soul Land 2 episode 178 page: Dailymotion GEO player and HLS manifest returned HTTP 200. Its metadata exposed a Vietnamese autogenerated subtitle track, not a separate English track; do not present that as English. The site's page title says English subtitles, but the current metadata probe does not independently verify an English sidecar.
- The original MisterDonghua page offers Dailymotion, Rumble, VidHide, and OK.ru server choices. The browser audit exercised the hidden selector and recorded the corresponding player frames and network requests.

## Next actions — do not mark the project finished
- Post-merge workflows: build run `50788763197` and 14-provider/player audit run `50788763155` are in progress on merge commit `937dc1a42bcc3ceb66b664ad682e3eff5bda91b3`.

1. Retrieve and inspect the artifact for run `50785388314`; summarize every provider's player tabs, frames, and network handoffs. Keep app-playback checks UNKNOWN until tested.
2. Verify the existing NarulDonghua ByseJikuar custom resolver against the live player page. It already normalizes `/d/{id}/{slug}` to `/d/{id}`, decrypts the AES-GCM playback payload, and generates HLS links; do not replace it with upstream ByseSX, which does not match this host. Check whether the playback payload contains multiple sources or subtitle tracks and preserve all actual results.
3. **Completed in merged PR #46** (merge commit `937dc1a`): DonghuaZone recognizes `secure.9anime.cx` and routes it through the existing bounded JWPlayer/media-pool resolver. DonghuaZone v81 is published; all eight mirrors and the actual English SRT asset are verified.
4. **Completed source-level audit** for the exact MisterDonghua and Anime4i Soul Land 2 episode 178 pages in run `50790520625`. MisterDonghua exposes direct 4K MP4, Rumble, OK.ru, Dailymotion, and Yurn. Anime4i's current Dailymotion metadata does not expose an English sidecar. MisterDonghua's Yurn resolver is prepared in the current branch and needs a passing build before merge.
5. Continue comparing every observed host with CloudStream built-in extractors and proven third-party implementations. Register custom aliases where upstream matches only a different `mainUrl`; do not assume a similar hostname is automatically recognized.
6. Build all 14 modules after provider code changes, bump each changed provider above its published version, verify `plugins.json` package URLs/hashes, and confirm CloudStream recognizes the update.
7. Perform in-app tests for link callbacks, playback, audio, actual English subtitles, and synchronization. Do not claim full completion without these checks.

## Resume rule

When continuing after an interrupted chat, read this file and the README standard first, inspect the latest `main` and `builds` commits plus current workflow runs/artifacts, then continue the open actions above. Preserve all known-good provider behavior and all prior project decisions.
