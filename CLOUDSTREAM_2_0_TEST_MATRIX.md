# CloudStream umbrella regression matrix

All **14** native provider modules are in scope. One row is required per provider and per observed player choice. Unknown means not tested, not failed and not passed. The live homepage inventory is tracked separately in `PROVIDER_SITE_FIDELITY_AUDIT.md`.

| Provider | Home rows/catalogue | Search | Series/movie | Episode order | Player choices | Link callbacks | Subtitles | Audio sync | CloudStream update |
|---|---|---|---|---|---|---|---|---|---|
| Anime4i | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| AnimeCube | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| ChineseAnime | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| ChineseAnimeTV | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| Donghive | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| DonghuaFun | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| DonghuaNation | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| DonghuaWorld | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| DonghuaZone | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| LMAnime | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| MisterDonghua | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| MyDonghua | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| NarulDonghua | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |
| XiaoBhai | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown | Unknown |

## Required fixture cases

- Homepage with multiple named sections, hero/featured content, mixed series and episode cards, and a paginated catalogue.
- Search results that distinguish series, episodes, comics, movies, and specials where the site does.
- Series page containing a complete archive and a current-episode fallback.
- Episode page whose URL, title, and source metadata may each identify its episode number.
- Movies, specials, multi-episode ranges, season numbering, and non-numeric episode labels.
- Player options represented by iframe, select/option, tabs, buttons, data attributes, onclick handlers, hidden panels, and encoded payloads.
- An unavailable first player followed by another genuine player.
- Direct MP4/HLS, standard extractor host, and host-specific extractor cases.
- English, multi-subtitle, and non-English subtitle labels.
- Empty, malformed, duplicated, ad-only, and timed-out player responses.
- Homepage section paging, catalogue pagination, and filters without duplicate/repeated entries.

## Result semantics

- **PASS:** expected behavior asserted by automated test or verified in the app.
- **FAIL:** reproducible mismatch with evidence.
- **BLOCKED:** source/host unavailable or access restricted.
- **UNKNOWN:** not yet tested.

A successful Gradle build only proves that the package compiled. It does not prove that a player emits a playable link, that audio/subtitles work, or that the app recognizes an update.
