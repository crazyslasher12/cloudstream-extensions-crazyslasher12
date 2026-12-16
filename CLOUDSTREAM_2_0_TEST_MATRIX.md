# CloudStream 2.0 regression matrix

One row is required per provider and per observed player choice. English-language server choices and subtitle/audio tracks must be recorded separately from generic multi-sub labels. Unknown means not tested, not failed and not passed.

| Provider | Home/search | Series vs movie | Episode order | All player options | English choices | Link callbacks | English subtitles | Other subtitles | Audio sync | CloudStream update |
|---|---|---|---|---|---|---|---|---|---|---|
| Anime4i | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| ChineseAnime | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| ChineseAnimeTV | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| Donghive | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| DonghuaNation | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| DonghuaWorld | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| DonghuaZone | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| LMAnime | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| MisterDonghua | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| MyDonghua | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| NarulDonghua | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| XiaoBhai | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |

## Required fixture cases

- Series page containing a complete episode list and a current-episode fallback.
- Episode page whose URL and heading both identify the episode number.
- Movie page with no fabricated episode list.
- Player options represented by iframe, select/option, tabs, buttons, data attributes, onclick handlers, hidden panels, and dynamically populated controls.
- English-only, English-sub, English-audio, and multi-sub options; record the exact visible label and actual subtitle/audio tracks rather than inferring English from the page title.
- Every observed server/player option must be probed; do not silently truncate candidates. If a diagnostic run cannot complete, report the remaining candidates as unverified.
- A blocked or unavailable first player followed by a second real player.
- Direct MP4/HLS, standard extractor host, and host-specific extractor cases.
- Empty, malformed, duplicated, ad-only, and timed-out player responses.

## Result semantics

- **PASS:** expected behavior asserted by automated test or verified in the app.
- **FAIL:** reproducible mismatch with evidence.
- **BLOCKED:** source/host unavailable or access restricted.
- **UNKNOWN:** not yet tested.

A successful Gradle build only proves that the package compiled. It does not prove that a player emits a playable link or that audio/subtitles work.
