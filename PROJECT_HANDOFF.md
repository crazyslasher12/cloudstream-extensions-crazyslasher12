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
- The 14-provider audit run `50785388314` completed the fixture checks, offline regression tests, catalogue regression tests, 14 homepage/catalogue probes, and episode-page/player-candidate scrape. Its live Chromium pass over player selectors, frames, and network handoffs was still running at the last check. Retrieve its artifact before changing audit conclusions.
- Earlier player discovery observed genuine host families including Dailymotion, Rumble, Odysee, OK.ru, MP4Upload, LPlayGo, Morencius, ByseJikuar, AbyssPlayer, and secure.9anime.cx. Site observations are not yet proof that every CloudStream provider callback succeeds.
- Earlier probes for DonghuaNation and XiaoBhai were network-inconclusive; do not call those sites or providers broken without a fresh successful page probe.

## Next actions — do not mark the project finished

1. Retrieve and inspect the artifact for run `50785388314`; summarize every provider's player tabs, frames, and network handoffs. Keep app-playback checks UNKNOWN until tested.
2. Fix the confirmed ByseJikuar registration gap in NarulDonghua: **implemented on branch `fix/player-routing-2026-12-21` (pending PR build)**. CloudStream's built-in `ByseSX` extractor does not register `bysejikuar.com` as a `mainUrl` alias. The observed player URL uses `/d/{id}/{slug}`, while upstream ByseSX extracts the final path segment as the ID; normalize to `/d/{id}` before calling the built-in extractor. Keep real subtitle discovery enabled. Bump NarulDonghua's provider version.
3. Fix DonghuaZone's explicit skip of `secure.9anime.cx`: **implemented on branch `fix/player-routing-2026-12-21` (pending PR build)**. The current provider already has a bounded generic `resolveNineAnimeWrapper` routine but skips this actual observed player host before calling it. Route the real candidate through that routine, inspect page subtitles, keep recursion bounded, and bump DonghuaZone's version.
4. Add targeted browser/player probes for the exact English-subbed MisterDonghua and Anime4i Soul Land 2 episode 178 pages; **fixtures implemented on branch `fix/player-routing-2026-12-21` (pending PR build)**. verify its actual player choices and source routes before calling it a working fallback. Anime4i's series listing also identifies episode 178 as English-subbed; test its current `.com` route before relying on it.
5. Continue comparing every observed host with CloudStream built-in extractors and proven third-party implementations. Register custom aliases where upstream matches only a different `mainUrl`; do not assume a similar hostname is automatically recognized.
6. Build all 14 modules after provider code changes, bump each changed provider above its published version, verify `plugins.json` package URLs/hashes, and confirm CloudStream recognizes the update.
7. Perform in-app tests for link callbacks, playback, audio, actual English subtitles, and synchronization. Do not claim full completion without these checks.

## Resume rule

When continuing after an interrupted chat, read this file and the README standard first, inspect the latest `main` and `builds` commits plus current workflow runs/artifacts, then continue the open actions above. Preserve all known-good provider behavior and all prior project decisions.
