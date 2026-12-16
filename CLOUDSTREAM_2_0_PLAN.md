# CrazySlasher12 CloudStream 2.0

## Purpose

Rebuild the twelve existing donghua providers around verified CloudStream behavior. This is a new engineering line, not a deletion or replacement of the existing repository history.

## Protected invariants

- Keep the twelve existing Gradle modules and their internal plugin identities.
- Keep the umbrella repository name and the existing repository URL stable.
- Do not publish experimental builds from this branch to the production `builds` branch.
- Do not fabricate player URLs, subtitles, audio tracks, episode numbers, posters, or homepage rows.
- Do not claim playback success from compilation or from a resolver returning a non-empty list.
- Do not bypass DRM, authentication, paywalls, or other access controls. Only process content and player endpoints the source site makes available to an ordinary visitor.

## Engineering sequence

1. **API baseline:** pin the CloudStream API and Gradle/plugin-template assumptions used by the build; audit every call against upstream source and stable compatibility.
2. **Provider baseline:** document each site's current page structure, catalog routes, episode routes, player controls, iframe/payload sources, subtitle tracks, and expected metadata. Include dedicated English-subtitle/English-audio sample episodes wherever the site advertises them, plus multi-subtitle pages where English is one of the selectable tracks.
3. **Extractor model:** discover every real player option independently of the website's selected/default player; resolve each through CloudStream's supported extractor APIs or a provider-owned extractor where required. Do not cap the discovered player list at an arbitrary small number; if a safety limit is ever necessary, report every omitted candidate and leave the provider unverified.
4. **Playback correctness:** verify callback emission, not just resolver return values; preserve referer/headers, stream type, quality, audio variants and subtitle metadata where the host exposes them.
5. **Site fidelity:** keep each provider's homepage sections and detail/episode structure faithful to the live site; filter ads/comments/profile widgets without dropping legitimate site content.
6. **Regression tests:** add fixture-driven tests for episode ordering, title/type classification, player option discovery, language filtering, subtitles, and link callback behavior.
7. **CI/release integrity:** build all twelve .cs3 packages; validate manifest identities, versions, hashes, sizes and URLs; compare the candidate index with the currently published index; publish only after all checks pass.
8. **Device verification:** test install/update recognition and actual playback in CloudStream. Device playback and audio synchronization remain a separate acceptance gate from CI.

## Research sources

- Official CloudStream source and API: https://github.com/recloudstream/cloudstream
- Official extension documentation: https://recloudstream.github.io/csdocs/devs/gettingstarted/
- Official provider guide: https://recloudstream.github.io/csdocs/devs/create-your-own-providers/
- Phisher's public repository and independently located public StreamPlay implementations.
- Hexated's multi-provider and extractor implementations.
- CakesTwix's provider, subtitle and host-specific extractor implementations.
- Cinephile provider implementations.
- CNCVerse/DonghuaStream implementations.
- Adam Knight's package-integrity, provenance and release-verification tooling.

Research is comparative, not a claim to have audited every CloudStream developer or every extension ever published. Upstream code and current site behavior take precedence over copied implementations.

## Acceptance gates

A provider is not marked ready until it passes:
- compilation and plugin manifest checks;
- fixture tests for search, home page, details, and episodes;
- player-control discovery tests for all observed control types;
- extractor callback tests for each discovered player type;
- subtitle callback tests when the site exposes subtitle tracks;
- live source-page smoke tests;
- CloudStream install/update recognition;
- actual in-app playback and audio/subtitle checks.

If a site or host is unavailable, report that result explicitly and keep the provider's status unverified rather than inventing success.
