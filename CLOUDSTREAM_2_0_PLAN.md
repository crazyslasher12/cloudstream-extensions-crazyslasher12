# CrazySlasher12 CloudStream 2.0

## Purpose

Improve all **14 existing native provider modules** in the single `crazyslasher12` umbrella repository. The work covers complete source-site player discovery, site-faithful series/episode metadata, site-specific home/catalogue layouts, and CloudStream-recognized package updates. This is an engineering line, not a deletion or replacement of repository history.

## Protected invariants

- Keep all 14 Gradle modules and their internal plugin identities.
- Keep the umbrella repository name, repository URL, and published `builds` branch stable.
- Preserve working audio, subtitle handling, player routes, and catalogs unless a reproducible test proves a defect.
- Do not fabricate player URLs, subtitles, audio tracks, episode numbers, posters, catalogue rows, or site sections.
- Do not claim playback success from compilation or from a resolver returning a non-empty list.
- Do not bypass DRM, authentication, paywalls, or other access controls. Only process content and player endpoints the source site makes available to an ordinary visitor.

## Engineering sequence

1. **Inventory:** enumerate all 14 modules, live source domains, current home-page rows, catalogue routes, series/detail routes, episode routes, and player controls. Keep a dated site-fidelity audit.
2. **Player coverage:** inspect each representative episode page for all genuine server tabs, buttons, dropdowns, iframes, hidden panels, and encoded player payloads. Resolve every real option independently; never stop at the first failed player and never invent one.
3. **Episode correctness:** compare series archives and episode pages against the source site. Preserve source-defined numbering, season/part/range labels, order, movies, specials, and current-episode fallback. Default to ascending episode order only when the source does not specify another order.
4. **Homepage/catalogue fidelity:** reproduce genuine homepage rows and site-specific catalogues. Keep CloudStream cards lightweight and clean while preserving each site's distinct sections, paging, filters, schedule, rankings, and catalog depth where available.
5. **Playback correctness:** verify callback emission, referer/headers, stream type, quality, audio variants and subtitle metadata where exposed. Protect known-good playback paths.
6. **Regression tests:** add fixture-driven tests for episode ordering, title/type classification, player option discovery, language filtering, subtitles, homepage sections, pagination, and link callback behavior.
7. **CI/release integrity:** build all 14 .cs3 packages; validate manifest identities, versions, hashes, sizes and URLs; compare the candidate index with the published index; publish only after all checks pass. Every changed plugin must receive a higher version than the published package.
8. **Device verification:** verify CloudStream install/update recognition and actual playback in the app. Device playback and audio synchronization remain separate acceptance gates from CI.

## Current module inventory

Anime4i, AnimeCube, ChineseAnime, ChineseAnimeTV, Donghive, DonghuaFun, DonghuaNation, DonghuaWorld, DonghuaZone, LMAnime, MisterDonghua, MyDonghua, NarulDonghua, XiaoBhai.

## Research sources

- Official CloudStream source and API: https://github.com/recloudstream/cloudstream
- Official extension documentation: https://recloudstream.github.io/csdocs/devs/gettingstarted/
- Official provider guide: https://recloudstream.github.io/csdocs/devs/create-your-own-providers/
- Public CloudStream provider and extractor implementations are comparative references only; upstream code and current source-site behavior take precedence over copied implementations.

Research is comparative, not a claim to have audited every CloudStream developer or every extension ever published.

## Acceptance gates

A provider is not marked ready until it passes:
- compilation and plugin manifest checks;
- fixture tests for homepage, catalogue/search, details, and episodes;
- player-control discovery tests for all observed control types;
- extractor callback tests for each discovered player type;
- subtitle callback tests when the site exposes subtitle tracks;
- live source-page smoke tests;
- CloudStream install/update recognition;
- actual in-app playback and audio/subtitle checks.

If a site or host is unavailable or rate-limited, report that result explicitly and keep the affected behavior unverified rather than inventing success.
