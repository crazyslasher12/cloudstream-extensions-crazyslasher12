# CloudStream 2.0 regression matrix

One row is required per provider and per observed player choice. Unknown means not tested, not failed and not passed.

| Provider | Home/search | Series vs movie | Episode order | Player options | Link callbacks | Subtitles | Audio sync | CloudStream update |
|---|---|---|---|---|---|---|---|---|
| Anime4i | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| ChineseAnime | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| ChineseAnimeTV | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| DonghuaNation | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| DonghuaWorld | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| DonghuaZone | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| LMAnime | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| MisterDonghua | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| MyDonghua | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| NarulDonghua | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| XiaoBhai | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |

## Required fixture cases

- Series page containing a complete episode list and a current-episode fallback.
- Episode page whose URL and heading both identify the episode number.
- Movie page with no fabricated episode list.
- Player options represented by iframe, select/option, tabs, buttons, data attributes, onclick handlers, and hidden panels.
- A blocked or unavailable first player followed by a second real player.
- Direct MP4/HLS, standard extractor host, and host-specific extractor cases.
- English, multi-subtitle, and non-English subtitle labels.
- Empty, malformed, duplicated, ad-only, and timed-out player responses.

## Result semantics

- **PASS:** expected behavior asserted by automated test or verified in the app.
- **FAIL:** reproducible mismatch with evidence.
- **BLOCKED:** source/host unavailable or access restricted.
- **UNKNOWN:** not yet tested.

A successful Gradle build only proves that the package compiled. It does not prove that a player emits a playable link or that audio/subtitles work.
