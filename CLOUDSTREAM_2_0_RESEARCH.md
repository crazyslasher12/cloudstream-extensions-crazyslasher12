# CloudStream 2.0 API and implementation research

Research date: 2026-12-14

## Official API findings

Inspected upstream `recloudstream/cloudstream`:
- `library/src/commonMain/kotlin/com/lagradost/cloudstream3/utils/ExtractorApi.kt`
- `library/src/commonMain/kotlin/com/lagradost/cloudstream3/plugins/BasePlugin.kt`
- `library/src/commonMain/kotlin/com/lagradost/cloudstream3/MainAPI.kt`

Important behavior confirmed in the current upstream source:
- `BasePlugin.registerMainAPI` assigns the source plugin and registers the provider in CloudStream's provider collections.
- `BasePlugin.registerExtractorAPI` assigns the source plugin and appends the extractor to the global extractor registry.
- `loadExtractor` tries registered extractors in reverse registration order, so the most recently registered matching extractor takes priority.
- `loadExtractor` returns true when an extractor host is recognized and its `getUrl` routine is invoked. It does **not** prove that an `ExtractorLink` callback was emitted. A provider's success result must therefore be based on observed link emission, not just the Boolean returned by `loadExtractor`.
- Extractor errors are logged and non-cancellation exceptions are caught by the dispatcher. Timeouts/cancellation must still propagate correctly.

These semantics explain why "recognized host" and "playable link returned" must be measured separately.

## Official developer guidance

The official provider guide divides a provider into search, homepage, result/detail loading, and video-link loading. It explicitly identifies link extraction as the most difficult part and notes that video hosts require host-specific handling. The official template and repository guide document the `.cs3` package plus generated `plugins.json` workflow.

## Comparative public implementations inspected

### DonghuaStream / Makairamei REPO
Inspected the public DonghuaStream module's provider registration and extractor code. Its plugin registers its provider(s) and host-specific extractors independently, including Dailymotion, GeoDailymotion, Rumble, and a StreamPlay player. This is a useful reference for explicit extractor registration and keeping player implementations host-specific. Its code is not copied wholesale: individual implementations must be checked for current host behavior, stable API compatibility, and source authorization.

### Hexated
Inspected the multi-module extension repository and Anichi provider/extractor layout. Useful patterns include separating provider parsing from extractor implementations and keeping host-specific logic in dedicated source files. The repository contains many providers; not every module or host is relevant to donghua.

### CakesTwix
Inspected provider-specific extraction and subtitle parsing. The Fenix implementation demonstrates that subtitle tracks may be part of a structured playlist/configuration object and can require the same ordinary request context as the media stream. Subtitle discovery must therefore be host-specific and must preserve language labels, forced/signs metadata where exposed, and referer/token context.

### Cinephile
Inspected provider modules as additional comparisons for MainAPI implementations and link loading. Use as corroboration, not as a blanket quality certification.

### Adam Knight MegaRepo
Inspected package integrity tooling. Valuable release practices include checking actual downloaded package size and SHA-256 against the manifest, retaining provenance for the selected source, and separating package integrity from functional source health. These practices are relevant to the umbrella repository's release pipeline.

### Phisher / StreamPlay
The current public Phisher repository landing page is primarily a plugin-server/README surface; its source is not directly present in that repository tree. StreamPlay source copies are discoverable in third-party repositories and decoded mirrors, but those are not equivalent to a verified current upstream checkout. They are treated as secondary evidence only. The useful architectural idea is explicit host-specific extractor registration and an orchestrator that dispatches by actual host—not copying an unverified binary or mirror.

## 2.0 implementation rules

1. Discover all actual player controls on the episode page: selected iframe, hidden panels, select options, side-by-side tabs/buttons, data attributes, onclick payloads, and script-defined options.
2. Associate URLs with a real player/server/language control or a media/embed context. Do not accept arbitrary page URLs or ad/tracker URLs as players.
3. Preserve source-site ordering and labels, but continue after a failed first choice so later real options remain available.
4. Resolve each candidate with the most specific supported CloudStream extractor. Use generic `loadExtractor` only as a fallback where appropriate.
5. Count success only when a playable `ExtractorLink` callback is emitted. Record subtitle callbacks separately.
6. Keep English and genuine multi-subtitle options when exposed; do not relabel an unknown language as English.
7. Preserve required referer, user-agent, cookies and request headers only where the source/host requires them and where ordinary access is allowed.
8. Keep audio variants and quality streams distinct when the host exposes them. Do not claim an audio fix without playback verification.
9. Avoid DRM circumvention, authentication bypass, paywall bypass, and fabricated or guessed media URLs.
10. Test all 11 provider modules independently. A shared helper must not erase source-specific page structure or host-specific behavior.
