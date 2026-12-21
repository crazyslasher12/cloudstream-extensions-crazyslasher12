# crazyslasher12 CloudStream Extensions

A single CloudStream repository for donghua providers maintained by **crazyslasher12**.

## Add this repository to CloudStream

`https://raw.githubusercontent.com/crazyslasher12/cloudstream-extensions-crazyslasher12/builds/repo.json`

## Native plugins

Anime4i · AnimeCube · ChineseAnime · ChineseAnimeTV · Donghive · DonghuaFun · DonghuaNation · DonghuaWorld · DonghuaZone · LMAnime · MisterDonghua · MyDonghua · NarulDonghua · XiaoBhai.

## Provider quality and site fidelity

See [PROVIDER_SITE_FIDELITY_AUDIT.md](PROVIDER_SITE_FIDELITY_AUDIT.md) for the 14-site homepage/catalogue baseline and audit priorities, [CLOUDSTREAM_2_0_PLAN.md](CLOUDSTREAM_2_0_PLAN.md) for the engineering sequence, and [CLOUDSTREAM_2_0_TEST_MATRIX.md](CLOUDSTREAM_2_0_TEST_MATRIX.md) for acceptance status.

## Player recovery and playback standard
**Interrupted-chat handoff:** see [PROJECT_HANDOFF.md](PROJECT_HANDOFF.md) for current verified findings, workflow runs, open fixes, and resume instructions.


For every genuinely playable source exposed by a provider website, exhaust legitimate CloudStream-compatible discovery and extraction paths before classifying it as unavailable. A changed site layout, player selector, embed host, or encoding is an investigation trigger—not a reason to drop a real player.

Required discovery and fallback coverage:
- Inspect every actual player tab, button, dropdown/select option, hidden panel, iframe, embed, object, video/source element, and player configuration.
- Inspect server-rendered HTML, inline scripts, loaded client bundles, encoded/Base64 payloads, embedded configuration, documented/public APIs, redirects, and network handoffs.
- Handle public IDs and private/embed-authorized IDs distinctly; preserve the exact episode page as the embedder/referer when required.
- Follow real nested player pages and use CloudStream's built-in extractors plus proven provider-specific resolvers where appropriate.
- Recognize direct MP4 and HLS/DASH manifests, signed media URLs, playlist variants, and separate audio renditions. Preserve master manifests when child variants would discard audio groups or required metadata.
- Continue through every genuine alternative when one player is unavailable, malformed, or times out. Bound concurrency/timeouts and keep callback ordering deterministic.
- Discover subtitles from site HTML, player metadata, APIs, and host responses. Preserve actual English subtitle tracks and their required headers; keep audio and subtitles associated with the same episode/source and verify synchronization when device testing permits.
- Preserve every real player and its language/quality choices. Do not invent URLs, IDs, player names, subtitle tracks, or unsupported fallbacks.

Access boundary: use public, legitimately exposed player/source data and normal authorized access. Do not bypass DRM, authentication, subscription restrictions, signed-access controls, or other access controls. If the source is protected or unavailable to the authorized client, report that accurately rather than claiming a playable route.

Regression protection:
- Keep the site's genuine homepage sections, catalogue, posters, series/movie classification, complete episode archive, numbering, season/range semantics, and ascending episode order.
- Keep providers lightweight and faithful to the site; avoid duplicate entries, invented rows, and unwanted page artifacts.
- Never remove a working player/catalogue path while adding a fallback.
- Test each provider's real sample episode and every observed player choice. Record evidence and distinguish PASS, FAIL, BLOCKED, and UNKNOWN.
- A successful Gradle build, published package, HTTP 200 page, or extracted iframe is not proof of CloudStream playback. Verify link callbacks, actual playback, audio, English subtitles, and synchronization in the app before marking those checks PASS.
- Bump provider versions and verify the published manifest/package hashes whenever a provider changes, then confirm CloudStream recognizes the update.

This standard applies to all 14 native providers and every future provider added under this umbrella.
## Upstream attributions

See [UPSTREAM_ATTRIBUTIONS.md](UPSTREAM_ATTRIBUTIONS.md) for upstream attribution notices.
