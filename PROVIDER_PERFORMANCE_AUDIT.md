# Provider performance audit

Audit branch: `perf/provider-lightweight-2027-01`
Scope: all 14 native providers in the `crazyslasher12` umbrella.

## Engineering basis

The official CloudStream provider guide defines homepage loading as independently requested sections with page-based continuation. CloudStream's current homepage implementation runs sections concurrently by default; setting `sequentialMainPage=true` adds serial waits. The optimization here removes unnecessary serialization only where several rows read the same homepage and adds a short single-flight cache so concurrent row requests share one source-site download.

Reference: https://recloudstream.github.io/csdocs/devs/create-your-own-providers/

## Provider review and changes

| Provider | Homepage strategy | Decision |
|---|---|---|
| Anime4i | Multiple homepage rows share the root homepage; cached for 15 seconds with a mutex. | Concurrent rows enabled; duplicate root downloads coalesced. |
| AnimeCube | API-backed catalogue cache is now 15 seconds; homepage rows use the source page/API strategy. | Shortened stale-catalogue window; empty/failed homepage sections no longer fall back to the full catalogue. |
| ChineseAnime | Featured, popular, latest, recommendation and new/ongoing homepage rows share the root document. | Added 15-second single-flight root-page cache; concurrent rows enabled. |
| ChineseAnimeTV | Multiple homepage sections share the root document. | Existing cache made single-flight; concurrent rows enabled. |
| Donghive | Already uses default concurrent homepage loading. | No change. |
| DonghuaFun | Already uses default concurrent loading and distinct source routes. | No change. |
| DonghuaNation | Rows use distinct source routes/tabs and a separately paginated recent route. | Keep sequential loading to avoid an uncontrolled burst across different endpoints. |
| DonghuaWorld | Home rows share the root document; catalogue route is separate. | Existing cache made single-flight; concurrent rows enabled. |
| DonghuaZone | Movies/blog/popular rows share the root document; latest episodes use Atom pagination and catalogue is separate. | Added single-flight cache for root-page rows; concurrent rows enabled. Feed and catalogue requests remain independent. |
| LMAnime | Featured/latest/completed/recommendation/latest-post rows share the root document. | Added 15-second single-flight cache; concurrent rows enabled. |
| MisterDonghua | All `home-*` rows share the root document. | Added 15-second single-flight cache; concurrent rows enabled. |
| MyDonghua | Five homepage sections share the root document; catalogue routes are separate. | Existing cache made single-flight; concurrent rows enabled. |
| NarulDonghua | Featured/popular/latest/comic/recommendation/ranking rows share the root document. | Added 15-second single-flight cache; concurrent rows enabled. |
| XiaoBhai | Already uses default concurrent homepage loading. | No speculative change. |

Nine providers received a targeted shared-homepage cache/concurrency improvement. DonghuaNation remains sequential because its homepage rows use distinct routes; this is intentional, not an unfinished optimization. The other four providers already use CloudStream's concurrent default or have an existing API/cache strategy.

## Performance instrumentation

The autonomous source monitor now records:
- homepage HTTP response latency;
- representative episode-page HTTP response latency;
- existing status, response size, catalogue-link count and embed count.

These are source-network timings from GitHub Actions, not end-to-end CloudStream UI timings. They are diagnostic only: a single slow CDN response must not fail a build. Compare multiple weekly runs and status codes before deciding whether a provider is slow.

A true on-device benchmark still needs cold/warm homepage timing in CloudStream itself, since CI cannot measure the user's device, network, app cache or rendering time.

## Playback/provider preservation

This change set does not modify any provider's `loadLinks`, host resolver, subtitle callback, audio handling, referer logic, episode parser, catalogue selector or poster parser. All existing player routes are retained. The normal build and regression workflow continues to run offline player-discovery and catalogue tests; the weekly workflow continues the 14-provider live page/player-script audit.

Latest completed pre-change diagnostics:
- Weekly 14-provider health check: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/52304761938
- Provider scrape/player diagnostics: https://github.com/crazyslasher12/cloudstream-extensions-crazyslasher12/actions/runs/52265209475

These diagnostics establish that the audit workflows completed successfully; they do not certify Android in-app playback, audio selection, subtitle rendering or synchronization.

## CloudStream package versions

Every provider changed in this optimization has a higher package version:

| Provider | Previous | Candidate |
|---|---:|---:|
| Anime4i | 75 | 76 |
| ChineseAnime | 67 | 68 |
| ChineseAnimeTV | 61 | 62 |
| DonghuaWorld | 90 | 91 |
| DonghuaZone | 81 | 82 |
| LMAnime | 54 | 55 |
| MisterDonghua | 75 | 76 |
| MyDonghua | 59 | 60 |
| NarulDonghua | 61 | 62 |

No published package is changed until the full 14-plugin build, manifest/hash comparison and CI checks pass.
