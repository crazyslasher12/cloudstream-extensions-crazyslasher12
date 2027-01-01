#!/usr/bin/env python3
"""Offline regression tests for the player diagnostic parser."""
import base64
import json
import importlib.util
from http.client import IncompleteRead
from unittest.mock import patch
import pathlib
import unittest

SCRIPT = pathlib.Path(__file__).with_name("player_script_probe.py")
SPEC = importlib.util.spec_from_file_location("player_script_probe", SCRIPT)
PROBE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PROBE)


class PlayerScriptProbeTests(unittest.TestCase):
    def test_all_fourteen_provider_routes_are_monitored(self):
        self.assertEqual(len(PROBE.SOURCES), 14)
        self.assertEqual(len({name for name, _ in PROBE.SOURCES}), 14)
        self.assertIn("DonghuaWorld", {name for name, _ in PROBE.SOURCES})
        self.assertIn("DonghuaFun", {name for name, _ in PROBE.SOURCES})
        self.assertIn("AnimeCube", {name for name, _ in PROBE.SOURCES})

    def test_anime4i_uses_shared_signed_odysee_resolution_with_generic_fallback(self):
        root = pathlib.Path(__file__).parents[2]
        source = (
            root / "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("private suspend fun loadOdyseeLinks", source)
        self.assertIn('com.crazyslasher.common.OdyseeExtractor("https://odysee.com")', source)
        self.assertIn("extractor.getUrl(candidate, candidate, {}, { resolvedLinks.add(it) })", source)
        self.assertIn('lowerEmbed.contains("odysee.com")', source)
        self.assertIn("loadExtractorWithEmission(", source)

    def test_chineseanime_episode_posts_resolve_to_series_and_never_movie(self):
        root = pathlib.Path(__file__).parents[2]
        source = (
            root / "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("val allEpisodesUrl", source)
        self.assertIn("val isEpisodePost", source)
        self.assertIn("typeText.equals(\"Movie\", true) && !isEpisodePost", source)
        self.assertIn("if (isEpisode || episodes.isNotEmpty() || declaredTvSeries || !declaredMovie)", source)
        self.assertIn("listOf(newEpisode(url)", source)
        self.assertIn("val number = episodeNumber(href, label)", source)
        self.assertIn("numberText?.substringBefore(\" \")?.toIntOrNull()", source)
        self.assertLess(
            source.index("val number = episodeNumber(href, label)"),
            source.index("numberText?.substringBefore(\" \")?.toIntOrNull()"),
        )

    def test_all_current_plugin_entrypoints_are_registered(self):
        root = pathlib.Path(__file__).parents[2]
        plugin_paths = [
            "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iPlugin.kt",
            "AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubePlugin.kt",
            "DonghuaFun/src/main/kotlin/com/crazyslasher/donghuafun/DonghuaFunPlugin.kt",
            "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimePlugin.kt",
            "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVPlugin.kt",
            "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghivePlugin.kt",
            "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationPlugin.kt",
            "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldPlugin.kt",
            "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZonePlugin.kt",
            "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEPlugin.kt",
            "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaPlugin.kt",
            "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaPlugin.kt",
            "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaPlugin.kt",
            "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiPlugin.kt",
        ]
        self.assertEqual(len(plugin_paths), 14)
        for relative in plugin_paths:
            source = (root / relative).read_text(encoding="utf-8")
            with self.subTest(plugin=relative):
                self.assertIn("registerMainAPI(", source)
                self.assertIn("override fun load()", source)

    def test_narul_uses_stable_byse_jikuar_resolver(self):
        root = pathlib.Path(__file__).parents[2]
        provider = (root / "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt").read_text(encoding="utf-8")
        self.assertIn("private suspend fun loadByseJikuar", provider)
        self.assertRegex(provider, r"loadByseJikuar\(byseUrl, start, subtitles, links\)")
        self.assertIn("subtitleCallback: (SubtitleFile) -> Unit", provider)
        self.assertIn("collectSubtitleTracks(media)", provider)
        self.assertIn("val sourceEntries = (0 until sourceArray.length()).mapNotNull", provider)
        self.assertIn(".distinctBy { it.first }", provider)
        self.assertIn("for ((streamUrl, sourceLabel) in sourceEntries)", provider)
        self.assertNotIn('inheritedLabel: String = "English"', provider)
        self.assertIn('label.lowercase() in languageKeys', provider)
        self.assertIn('newSubtitleFile(label.ifBlank { "Subtitles" }, candidate)', provider)
        self.assertIn(r'(?i)\.(?:vtt|srt|ass|ssa|ttml)', provider)
        self.assertNotIn(r'(?i)\\.(?:vtt|srt|ass|ssa|ttml)', provider)
        self.assertIn('Cipher.getInstance("AES/GCM/NoPadding")', provider)
        self.assertIn("M3u8Helper.generateM3u8", provider)
        self.assertNotIn("ByseSX()", provider)

    def test_dtube_live_probe_checks_api_and_hls_delivery(self):
        root = pathlib.Path(__file__).parents[2]
        probe = (root / ".github/scripts/player_script_probe.py").read_text(encoding="utf-8")
        self.assertIn('"d.tube"', probe)
        self.assertIn('https://api.d.tube/videos/{video_id}', probe)
        self.assertIn("dtube_delivery_results", probe)
        self.assertIn("https://nas1.d.tube", probe)
        self.assertIn("https://nas2.d.tube", probe)

    def test_donghive_preserves_all_languages_and_site_player_choices(self):
        root = pathlib.Path(__file__).parents[2]
        plugin = (root / "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghivePlugin.kt").read_text(encoding="utf-8")
        provider = (root / "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghiveProvider.kt").read_text(encoding="utf-8")
        for extractor in ("Odnoklassniki()", "OkRuExtractor()", "OdyseeExtractor()", "MorenciusExtractor()"):
            with self.subTest(extractor=extractor):
                self.assertIn(extractor, plugin)
        self.assertIn("class OkRuExtractor : Odnoklassniki()", plugin)
        # The live episode page advertises Dtube, Dailymotion, Odysee and OK.ru;
        # the extractor path also supports Morencius and direct HLS.
        for host in ('host == "ok.ru"', 'host == "odnoklassniki.ru"', 'host == "odysee.com"', 'host == "morencius.com"'):
            self.assertIn(host, provider)
        self.assertIn("val isOkRu =", provider)
        self.assertIn('path.contains("/embed/")', provider)
        self.assertIn("odysee|player", provider)
        self.assertIn('select.mirror option,select option', provider)
        self.assertIn("val candidateLabels = linkedMapOf<String, String>()", provider)
        self.assertIn("candidateLabels.putIfAbsent(candidate, siteLabel)", provider)
        self.assertIn('host == "play.d.tube"', provider)
        self.assertIn('"https://api.d.tube/videos/$videoId"', provider)
        self.assertIn('M3u8Helper.generateM3u8', provider)
        self.assertIn('"$deliveryHost/videos/$storedId/master.m3u8"', provider)
        self.assertIn("CloudStreamLinkResolver.loadExtractorWithEmission", provider)
        self.assertIn("val extractorCandidates = mutableListOf<Pair<String, String?>>()", provider)
        self.assertIn("val semaphore = kotlinx.coroutines.sync.Semaphore(4)", provider)
        self.assertIn("tasks.awaitAll()", provider)
        self.assertIn("val links = mutableListOf<ExtractorLink>()", provider)
        self.assertIn("links.forEach(callback)", provider)
        self.assertIn("ExtractorLinkType.M3U8", provider)
        # Do not drop the Indonesian episode page or its player choices before
        # CloudStream gets a chance to resolve them.
        self.assertNotIn("isIndonesian", provider)
        self.assertNotIn("isEnglish", provider)
        self.assertNotIn("if (!isEnglish", provider)

    def test_shared_site_subtitle_discovery_is_used_by_eligible_providers(self):
        root = pathlib.Path(__file__).parents[2]
        modules = {
            "Anime4i": "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt",
            "AnimeCube": "AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubeProvider.kt",
            "DonghuaFun": "DonghuaFun/src/main/kotlin/com/crazyslasher/donghuafun/DonghuaFunProvider.kt",
            "ChineseAnime": "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt",
            "ChineseAnimeTV": "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVProvider.kt",
            "Donghive": "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghiveProvider.kt",
            "DonghuaNation": "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationProvider.kt",
            "DonghuaWorld": "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt",
            "DonghuaZone": "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt",
            "LMAnime": "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt",
            "MisterDonghua": "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt",
            "MyDonghua": "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaProvider.kt",
            "NarulDonghua": "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt",
            "XiaoBhai": "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiProvider.kt",
        }
        self.assertTrue(set(modules).issubset({name for name, _ in PROBE.SOURCES}))
        helper = (root / "common/src/main/kotlin/com/crazyslasher/common/SiteSubtitleDiscovery.kt").read_text(encoding="utf-8")
        self.assertIn("newSubtitleFile(label, url)", helper)
        self.assertIn('headers = mapOf("Referer" to pageUrl)', helper)
        for name, relative in modules.items():
            source = (root / relative).read_text(encoding="utf-8")
            with self.subTest(provider=name):
                self.assertIn("override suspend fun loadLinks", source)
                self.assertIn("SiteSubtitleDiscovery.emitFromHtml", source)


    def test_catalogue_route_detection_handles_each_site_url_style(self):
        routes = (
            "https://donghive.vip/beyond-times-gaze-episode-52-subtitle-indonesia/",
            "https://lmanime.com/jade-dynasty-episode-96/",
            "https://naruldonghua.com/the-demon-hunter-chang-yuan-tu-episode-107-multi-sub/",
            "https://www.donghuazone.com/2026/12/beyond-times-gaze-episode-52-4k-indo.html",
            "https://chineseanime.in/2026/12/13/martial-master-episode-717-multiple-subtitles/",
            "https://donghuanation.com/anime/martial-universe-season-7",
        )
        self.assertTrue(PROBE.is_player("https://player.abyssplayer.com/0bLyc1UB-"))
        self.assertTrue(PROBE.is_player("https://lplaygo.com/embed-123456.html"))
        for route in routes:
            with self.subTest(route=route):
                self.assertTrue(PROBE.is_content_route(route))
        self.assertEqual(
            PROBE.normalize_internal_link(r'\"/anime/martial-universe-season-7\"', "https://donghuanation.com/watch/episode"),
            "https://donghuanation.com/anime/martial-universe-season-7",
        )

    def test_geo_dailymotion_dynamic_config_is_not_a_missing_hls_failure(self):
        self.assertFalse(PROBE.should_warn_player({
            "host": "geo.dailymotion.com",
            "http_status": 200,
            "dead_player_message": False,
            "hls_auto_count": 0,
        }))
        self.assertTrue(PROBE.should_warn_player({
            "host": "www.dailymotion.com",
            "dead_player_message": False,
            "metadata_status": 200,
            "hls_auto_count": 0,
            "progressive_auto_count": 0,
        }))
        self.assertTrue(PROBE.should_warn_player({
            "host": "geo.dailymotion.com",
            "dead_player_message": True,
            "hls_auto_count": 0,
        }))

    def test_dead_player_detection_ignores_script_localization_strings(self):
        self.assertFalse(PROBE.has_dead_player_message(
            '<html><script>translations.videoUnavailable = "Video unavailable"</script><body><div>Player</div></body></html>'
        ))
        self.assertTrue(PROBE.has_dead_player_message(
            '<html><body><div class="error">Video unavailable in your region</div></body></html>'
        ))

    def test_skips_admin_ajax_probe_without_action_parameter(self):
        self.assertFalse(PROBE.should_probe_ajax_endpoint("https://naruldonghua.com/wp-admin/admin-ajax.php"))
        self.assertTrue(PROBE.should_probe_ajax_endpoint(
            "https://naruldonghua.com/wp-admin/admin-ajax.php?action=player"
        ))

    def test_decodes_abyssplayer_base64_stream_payload(self):
        payload = json.dumps({"sources": [{"file": "https://cdn.example/video.m3u8"}]})
        token = base64.b64encode(payload.encode()).decode()
        urls, summaries = PROBE.abyssplayer_payload_urls(
            f'<script>var datas = "{token}"; abyssplayer.stream({{...JSON.parse(atob(datas))}});</script>',
            "https://player.abyssplayer.com/abc",
        )
        self.assertEqual(urls, ["https://cdn.example/video.m3u8"])
        self.assertEqual(summaries[0]["candidate_hosts"], ["cdn.example"])

    def test_sample_cache_path_is_stable_for_all_provider_names(self):
        self.assertEqual(
            str(PROBE.sample_cache_path("DonghuaZone")),
            "monitor-output/pages/donghuazone.html",
        )
        self.assertEqual(
            str(PROBE.sample_cache_path("MisterDonghua")),
            "monitor-output/pages/misterdonghua.html",
        )

    def test_player_host_matching_rejects_static_and_non_player_routes(self):
        self.assertFalse(PROBE.is_player("https://ok.ru/cookiepolicy"))
        self.assertFalse(PROBE.is_player("https://st.okcdn.ru/static/MegaPlayer/player.js"))
        self.assertTrue(PROBE.is_player("https://ok.ru/videoembed/17189115791925"))
        self.assertTrue(PROBE.is_player("https://lplaygo.com/e/lyrlqvhp8fh6"))
        self.assertTrue(PROBE.is_player("https://player.abyssplayer.com/0bLyc1UB-"))
        self.assertFalse(PROBE.is_player("https://a.workers.dev/"))
        self.assertFalse(PROBE.is_player("https://dry-leaf-da96.sadbai161728.workers.dev/"))
        self.assertTrue(PROBE.is_player("https://odysee.com/@channel/title/claim-id"))
        self.assertTrue(PROBE.is_player("https://vidhide.com/v/abc123"))
        self.assertTrue(PROBE.is_player("https://streamwish.to/e/abc123"))
        self.assertTrue(PROBE.is_player("https://player.odycdn.com/api/v3/streams/free/claim/hash.mp4"))
        self.assertTrue(PROBE.is_player("https://player.odycdn.com/v6/streams/claim-id/sd-hash.mp4"))
        self.assertTrue(PROBE.is_player("https://hugh.cdn.rumble.cloud/hls-vod/playlist.m3u8"))
        self.assertTrue(PROBE.is_player("https://www.mp4upload.com/embed-abc123.html"))

    def test_host_matching_rejects_suffix_spoofing(self):
        self.assertTrue(PROBE.is_player("https://geo.dailymotion.com/player/x.html"))
        self.assertTrue(PROBE.is_player("https://bysejikuar.com/d/abc"))
        self.assertTrue(PROBE.is_player("https://odysee.com/@channel/video"))
        self.assertTrue(PROBE.is_player("https://player.abyssplayer.com/embed/abc"))
        self.assertTrue(PROBE.is_player("https://www.dailymotion.com/video/k123abc"))
        self.assertFalse(PROBE.is_player("https://api.dailymotion.com/v1/graphql"))
        self.assertFalse(PROBE.is_player("https://geo.dailymotion.com/libs/player/x123.js"))
        self.assertFalse(PROBE.is_player("https://dailymotion.com.attacker.invalid/video"))
        self.assertFalse(PROBE.is_player("https://notrumble.com/embed/abc"))

    def test_discovers_iframe_dropdown_and_side_by_side_controls(self):
        html = """
        <div id="player">
          <iframe src="https://geo.dailymotion.com/player/x123"></iframe>
          <select><option value="https://ok.ru/videoembed/123">OK.ru</option></select>
          <button role="tab" data-embed="https://rumble.com/embed/vabc/">Rumble</button>
          <a onclick="setPlayer('https://dark-player.example/embed/abc')">Dark Server</a>
        </div>
        """
        page = PROBE.PageProbe()
        page.feed(html)
        self.assertTrue(any("dailymotion.com" in item for item in page.payloads))
        self.assertTrue(any("dailymotion.com" in item for item in page.media_payloads))
        self.assertFalse(any("rumble.com" in item for item in page.media_payloads))
        self.assertTrue(any("ok.ru" in item for item in page.payloads))
        self.assertTrue(any("rumble.com" in item for item in page.payloads))
        self.assertTrue(any(item["label"] == "Rumble" for item in page.controls))
        self.assertTrue(any(item["label"] == "Dark Server" for item in page.controls))

    def test_follows_same_site_player_config_endpoints(self):
        controls = [
            {"attrs": {"data-player-config-url": "\\\"/api/player-config?episode_id=772&server_id=4498\\\""}},
            {"attrs": {"data-player-config-url": "https://donghuanation.com/api/player-config?server_id=2"}},
            {"attrs": {"data-player-config-url": "https://evil.example/player-config"}},
            {"attrs": {"data-player-config-url": "/wp-admin/admin-ajax.php"}},
        ]
        self.assertEqual(
            PROBE.player_config_routes(controls, "https://donghuanation.com/watch/episode"),
            [
                "https://donghuanation.com/api/player-config?episode_id=772&server_id=4498",
                "https://donghuanation.com/api/player-config?server_id=2",
            ],
        )

    def test_follows_only_advertised_same_site_mirror_routes(self):
        controls = [
            {"attrs": {"value": "/episode/v/1/"}},
            {"attrs": {"href": "https://misterdonghua.com/episode/v/2/"}},
            {"attrs": {"value": "/watch/other-title/"}},
            {"attrs": {"value": "https://evil.example/v/3/"}},
        ]
        self.assertEqual(
            PROBE.mirror_page_routes(controls, "https://misterdonghua.com/episode/"),
            [
                "https://misterdonghua.com/episode/v/1/",
                "https://misterdonghua.com/episode/v/2/",
            ],
        )

    def test_incomplete_http_reads_do_not_crash_live_probe(self):
        with patch.object(PROBE, "urlopen", side_effect=IncompleteRead(b"partial", 10)):
            self.assertEqual(PROBE.get("https://example.invalid/watch")["status"], 0)
            self.assertEqual(
                PROBE.post_json("https://example.invalid/api", {}, "https://example.invalid/")["status"],
                0,
            )

    def test_empty_player_attributes_are_ignored(self):
        self.assertEqual(PROBE.extract_urls(None, "https://example.invalid/watch"), [])
        self.assertEqual(PROBE.extract_urls("", "https://example.invalid/watch"), [])

    def test_decodes_base64_player_payload(self):
        embedded = '<iframe src="https://bysejikuar.com/d/abc123"></iframe>'
        token = base64.b64encode(embedded.encode()).decode()
        found = PROBE.extract_urls(token, "https://example.invalid/watch")
        self.assertIn("https://bysejikuar.com/d/abc123", found)

    def test_resolves_donghuanation_player_config_payloads(self):
        self.assertEqual(
            PROBE.player_config_candidates(
                '{"provider":"dailymotion","video_id":"k123abc","player_id":"xplayer"}',
                "https://donghuanation.com/watch/episode",
            ),
            ["https://geo.dailymotion.com/player/xplayer.html?video=k123abc"],
        )
        payload = base64.urlsafe_b64encode(
            b'{"u":"https://xianxiaplayer.online/embed/abc"}'
        ).decode().rstrip("=")
        found = PROBE.player_config_candidates(
            json.dumps({"embed_url": f"/stream/embed/{payload}"}),
            "https://donghuanation.com/watch/episode",
        )
        self.assertEqual(found, ["https://xianxiaplayer.online/embed/abc"])

    def test_counts_dailymotion_hls_and_subtitle_tracks(self):
        summary = PROBE.dailymotion_metadata_summary(json.dumps({
            "qualities": {"auto": [
                {"url": "https://cdn.example/master.m3u8"},
                {"url": "https://cdn.example/backup.m3u8"},
                {"url": "https://cdn.example/progressive.pmp4"},
            ]},
            "subtitles": {"data": {
                "en": {"label": "English", "urls": ["https://cdn.example/en.vtt"]},
                "multi": {"label": "Multi", "urls": ["https://cdn.example/multi.vtt"]},
                "empty": {"label": "Empty", "urls": []},
            }},
        }))
        self.assertEqual(summary, {
            "hls_auto_count": 2,
            "progressive_auto_count": 1,
            "subtitle_count": 2,
            "subtitle_labels": ["English", "Multi"],
        })

    def test_xianxia_post_only_session_refresh_is_not_a_get_player(self):
        refresh = "https://xianxiaplayer.online/api/v1/embed/a37163da-07a7-4a88-ac66-63b713627e7f/session/refresh"
        config = "https://xianxiaplayer.online/api/v1/embed/a37163da-07a7-4a88-ac66-63b713627e7f/config?token=abc"
        self.assertTrue(PROBE.is_xianxia_post_endpoint(refresh))
        self.assertFalse(PROBE.is_player(refresh))
        self.assertTrue(PROBE.is_player(config))

    def test_rumble_filter_keeps_embeds_and_hls_but_not_video_pages(self):
        self.assertTrue(PROBE.is_player("https://rumble.com/embed/v7hngcm/"))
        self.assertTrue(PROBE.is_player("https://e.rumble.com/~tokenized-player"))
        self.assertTrue(PROBE.is_player("https://rumble.com/hls-vod/abc123/playlist.m3u8"))
        self.assertFalse(PROBE.is_player("https://rumble.com/v7jtta4-episode.html"))
        self.assertFalse(PROBE.is_player("https://rumble.com/share/v7jtta4"))
        self.assertFalse(PROBE.is_player("https://rumble.com/user/channel"))

    def test_worker_pool_origins_are_not_misreported_as_player_pages(self):
        self.assertFalse(PROBE.is_player("https://dry-leaf-da96.sadbai161728.workers.dev/"))
        self.assertTrue(PROBE.is_player("https://dry-leaf-da96.sadbai161728.workers.dev/media/v1.abc123"))

    def test_signed_dailymotion_media_is_not_probed_without_player_session(self):
        url = "https://www.dailymotion.com/cdn/H264-848x480/video/xc4tktu.pmp4?sec=temporary&preview=1"
        self.assertTrue(PROBE.is_signed_dailymotion_media(url))
        self.assertFalse(PROBE.should_warn_player({
            "url": url,
            "host": "www.dailymotion.com",
            "kind": "signed_media",
            "http_status": None,
        }))

    def test_odysee_v3_progressive_stream_is_direct_media_but_okru_command_is_not(self):
        odysee_v3 = "https://player.odycdn.com/api/v3/streams/free/claim/hash.mp4"
        okru_command = "https://ok6-1.vkuser.net/video.m3u8?cmd=videoPlayerCdn"
        self.assertTrue(PROBE.is_direct_media_url(odysee_v3))
        self.assertTrue(PROBE.is_player(odysee_v3))
        self.assertFalse(PROBE.is_direct_media_url(okru_command))
        self.assertFalse(PROBE.is_player(okru_command))

    def test_pmp4_is_direct_media_and_not_a_broken_dailymotion_player(self):
        url = "https://www.dailymotion.com/cdn/H264-848x480/video/xc4tktu.pmp4"
        self.assertTrue(PROBE.is_direct_media_url(url))
        self.assertTrue(PROBE.is_player(url))
        self.assertFalse(PROBE.should_warn_player({
            "url": url,
            "host": "www.dailymotion.com",
            "kind": "direct_media",
            "http_status": 403,
            "hls_auto_count": 0,
            "progressive_auto_count": 0,
        }))

    def test_dailymotion_progressive_streams_prevent_missing_hls_warning(self):
        self.assertFalse(PROBE.should_warn_player({
            "host": "www.dailymotion.com",
            "metadata_status": 200,
            "hls_auto_count": 0,
            "progressive_auto_count": 1,
        }))

    def test_all_fourteen_plugins_accept_progressive_pmp4_media(self):
        root = pathlib.Path(__file__).parents[2]
        providers = {
            "Anime4i": "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt",
            "AnimeCube": "AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubeProvider.kt",
            "DonghuaFun": "DonghuaFun/src/main/kotlin/com/crazyslasher/donghuafun/DonghuaFunProvider.kt",
            "ChineseAnime": "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt",
            "ChineseAnimeTV": "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVProvider.kt",
            "Donghive": "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghiveProvider.kt",
            "DonghuaNation": "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationProvider.kt",
            "DonghuaWorld": "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt",
            "DonghuaZone": "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt",
            "LMAnime": "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt",
            "MisterDonghua": "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt",
            "MyDonghua": "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaProvider.kt",
            "NarulDonghua": "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt",
            "XiaoBhai": "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiProvider.kt",
        }
        self.assertEqual(len(providers), 14)
        for name, relative_path in providers.items():
            source = (root / relative_path).read_text()
            self.assertIn("pmp4", source, name)
            self.assertIn("ExtractorLinkType.VIDEO", source, name)

    def test_discovers_tokenized_xianxia_config_and_media_sources(self):
        html = (
            '<script>const cfg = "https://xianxiaplayer.online/api/v1/embed/abc-123/'
            'config?token=secret123";</script>'
        )
        self.assertEqual(
            PROBE.xianxia_config_urls(html),
            ["https://xianxiaplayer.online/api/v1/embed/abc-123/config?token=secret123"],
        )
        summary = PROBE.xianxia_config_summary(json.dumps({
            "data": {
                "sources": [
                    {"src": "https://cdn.example/video.m3u8", "type": "application/x-mpegURL"},
                    {"src": "https://cdn.example/video.mp4", "type": "video/mp4"},
                ],
                "tracks": [{"src": "https://cdn.example/en.vtt", "label": "English"}],
            }
        }))
        self.assertEqual(summary["source_count"], 2)
        self.assertEqual(summary["track_count"], 1)
        self.assertEqual(summary["stream_hosts"], ["cdn.example"])
        self.assertEqual(
            PROBE.xianxia_stream_urls(json.dumps({
                "data": {"sources": [
                    {"src": "https://cdn.example/video.m3u8"},
                    {"src": "https://cdn.example/video.m3u8"},
                    {"src": "/relative/stream.m3u8"},
                ]}
            })),
            ["https://cdn.example/video.m3u8"],
        )

    def test_anime4i_keeps_okru_metadata_and_extractor_fallbacks(self):
        root = pathlib.Path(__file__).parents[2]
        provider = (root / "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt").read_text(encoding="utf-8")
        plugin = (root / "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iPlugin.kt").read_text(encoding="utf-8")
        self.assertIn("registerExtractorAPI(OkRuSSL())", plugin)
        self.assertIn("loadOkRuMetadataLinks(videoId, pageUrl, callback)", provider)
        self.assertIn('attempts.add("https://ok.ru/videoembed/$videoId")', provider)
        self.assertIn('attempts.add("https://ok.ru/video/$videoId")', provider)
        self.assertIn("loadExtractorWithEmission(", provider)
        self.assertIn("var emitted = !videoId.isNullOrBlank()", provider)

    def test_donghuaworld_uses_shared_odysee_resolver(self):
        root = pathlib.Path(__file__).parents[2]
        extractor = (root / "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/OdyseeExtractor.kt").read_text(encoding="utf-8")
        provider = (root / "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt").read_text(encoding="utf-8")
        self.assertIn("com.crazyslasher.common.OdyseeExtractor(mainUrl).getUrl(", extractor)
        self.assertIn('candidate.contains("odysee.com",true)', provider)
        self.assertIn('candidate.contains("lbry.tv",true)', provider)
        self.assertIn("val extractorUrl=candidate", provider)
        self.assertNotIn('candidate.replace(Regex("""(?i)/(?:\\$|%24)/embed/""")', provider)
        self.assertIn('loadOdyseeLinks(m,u,mirrorLabels[m] ?: "Odysee"', provider)

    def test_donghuaworld_homepage_preserves_site_sections_and_ranking_tabs(self):
        root = pathlib.Path(__file__).parents[2]
        provider = (root / "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt").read_text(encoding="utf-8")
        for key in ("__home_hot", "__home_latest", "__home_recommendation",
                    "__home_weekly", "__home_monthly", "__home_alltime"):
            self.assertIn(key, provider)
        self.assertIn('#wpop-items .wpop-$range li', provider)
        self.assertIn('java.util.IdentityHashMap<Element,Boolean>()', provider)
        self.assertIn('data-srcset', provider)

    def test_narul_registers_local_abyssplayer_resolver(self):
        root = pathlib.Path(__file__).parents[2]
        plugin = (root / "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaPlugin.kt").read_text(encoding="utf-8")
        extractor = (root / "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/AbyssPlayerExtractor.kt").read_text(encoding="utf-8")
        self.assertIn("registerExtractorAPI(AbyssPlayerExtractor())", plugin)
        self.assertIn("AES/CTR/NoPadding", extractor)
        self.assertIn("/sora/", extractor)
        self.assertIn('Regex("""datas\\s*=\\s*"([^"]+)"""")', extractor)
        self.assertNotIn("enc-dec.app", extractor)

    def test_donghuazone_parses_caption_tracks_independent_of_property_order(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt").read_text(encoding="utf-8")
        self.assertIn("val trackObjects = Regex", source)
        self.assertIn("kind", source)
        self.assertIn("val subtitlePath = Regex", source)
        self.assertIn("val label = Regex", source)

    def test_misterdonghua_registers_site_lplaygo_xfs_resolver(self):
        root = pathlib.Path(__file__).parents[2]
        plugin = (root / "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaPlugin.kt").read_text(encoding="utf-8")
        extractor = (root / "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/LPlayGoExtractor.kt").read_text(encoding="utf-8")
        self.assertIn("registerExtractorAPI(LPlayGoExtractor())", plugin)
        self.assertIn('fields["op"] = "embed"', extractor)
        self.assertIn('fields["file_code"] = code', extractor)
        self.assertIn('"/dl"', extractor)
        self.assertIn("packedPlayerCode.findAll(body)", extractor)
        self.assertIn("JsUnpacker(packed.value).unpack()", extractor)
        self.assertIn('Regex("""(?i)\\b4k\\b""")', extractor)
        self.assertIn('Regex("""(?i)\\b(2160|1440|1080|720|480|360|240)p\\b""")', extractor)
        self.assertIn("parsed.userInfo != null || parsed.host.isNullOrBlank()", extractor)

    def test_misterdonghua_routes_yurn_through_native_cloudstream_extractor(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt").read_text(encoding="utf-8")
        # Yurn is an ordinary advertised mirror now: preserve its URL and let
        # CloudStream's native extractor handle it instead of maintaining a
        # provider-specific HLS/subtitle implementation.
        self.assertIn("resolveMirrorPage(mirrorValue, data)", source)
        self.assertIn("else -> loadExtractorWithEmission(", source)
        self.assertIn("private suspend fun loadExtractorWithEmission(", source)
        self.assertNotIn("loadYurnLinks", source)
        self.assertNotIn('playerUrl.contains("yurn.online/embed/"', source)

    def test_browser_probe_captures_legacy_hash_player_api_payloads(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / ".github/scripts/provider_browser_probe.py").read_text(encoding="utf-8")
        self.assertIn("MisterDonghua legacy hash player", source)
        self.assertIn("https://misterdonghua.in/#hd9izx", source)
        self.assertIn("same_site_api", source)
        self.assertIn('{"xhr", "fetch"}', source)
        self.assertIn("body_preview", source)

    def test_common_odysee_resolver_emits_signed_embed_sdk_and_v6_routes(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "common/src/main/kotlin/com/crazyslasher/common/OdyseeExtractor.kt").read_text(encoding="utf-8")
        self.assertIn("private fun toSdkClaimPath", source)
        self.assertIn("segment.replace(':', '#')", source)
        self.assertIn('val claimUri = "lbry://" + toSdkClaimPath(claimPath)', source)
        self.assertIn("/v6/streams/", source)
        self.assertIn("private suspend fun embedContentUrl", source)
        self.assertIn("/api/v3/streams/free/", source)
        self.assertIn("val embedStream = embedContentUrl(url)", source)
        self.assertIn('streams["Odysee SDK (signed)"] = it', source)
        self.assertIn('streams["Odysee Site (v3)"] = it', source)
        self.assertIn('streams["Odysee CDN (v6 MP4)"] = it', source)
        self.assertIn("streams.forEach { (label, stream) ->", source)
        self.assertIn('findString(getResult, "sd_hash", "sdHash")', source)
        self.assertIn("catch (cancelled: CancellationException)", source)
        self.assertIn('val getResult = sdkCall("get", getParams)', source)
        self.assertIn('val metadata = sdkCall("resolve", JSONObject().put("urls", JSONArray().put(claimUri)))', source)
        self.assertIn("M3u8Helper.generateM3u8", source)
        self.assertIn('"Odysee direct fallback"', source)
        self.assertIn("val directFallback = sdkStream ?: validUrl(cdnStream) ?: embedStream", source)
        self.assertIn("/v6/streams/${encodeSegment(claimId)}/${encodeSegment(sdHash)}/master.m3u8", source)
        self.assertIn("/api/v4/streams/tc/", source)
        self.assertIn("/api/v4/streams/free/", source)
        self.assertIn("hasPositiveFee(metadata)", source)
        self.assertIn("hasRestrictedTag(metadata", source)
        self.assertIn("claimNameFromPath(claimPath)", source)
        self.assertIn('val siteReferer = "https://odysee.com/"', source)

    def test_preserves_signed_odysee_embed_parameters(self):
        candidate = (
            "https://odysee.com/$/embed/%40channel%3A9/video"
            "?signature=signed-value&signature_ts=12345&r=region"
        )
        self.assertEqual(
            PROBE.odysee_request_params(candidate),
            {
                "uri": "lbry://@channel:9/video",
                "signature": "signed-value",
                "signature_ts": "12345",
                "r": "region",
                "save_file": False,
            },
        )

    def test_extracts_signed_odysee_embed_from_base64_html_entity_payload(self):
        iframe = (
            '<iframe src="https://odysee.com/%24/embed/%40channel%3A9%2Fvideo%3A1'
            '?r=region&#038;signature=signed-value&#038;signature_ts=123"></iframe>'
        )
        payload = base64.b64encode(iframe.encode("utf-8")).decode("ascii")
        urls = PROBE.extract_urls(payload, "https://example.invalid/episode/", allow_unknown=True)
        signed = next((url for url in urls if "odysee.com" in url and "signature=signed-value" in url), "")
        self.assertTrue(signed)
        self.assertIn("signature_ts=123", signed)

    def test_odysee_v6_direct_url_uses_official_player_cdn_route(self):
        payload = {
            "result": {
                "streaming_url": (
                    "https://secure.odycdn.com/token/1797492209/v6/streams/"
                    "claim-id/sd-hash.mp4?hash77=signed"
                )
            }
        }
        self.assertEqual(
            PROBE.odysee_v6_direct_url(payload),
            "https://player.odycdn.com/v6/streams/claim-id/sd-has.mp4",
        )

    def test_normalizes_nested_odysee_stream_responses(self):
        self.assertEqual(
            PROBE.odysee_stream_url({
                "result": {"streaming_url": "https://player.odycdn.com/master.m3u8"}
            }),
            "https://player.odycdn.com/master.m3u8",
        )
        self.assertEqual(
            PROBE.odysee_stream_url({
                "result": {"outputs": [{
                    "value": {"streaming_url": "https://player.odycdn.com/stream.mp4"}
                }]}
            }),
            "https://player.odycdn.com/stream.mp4",
        )
        self.assertEqual(PROBE.odysee_stream_url({"error": "not found"}), "")

    def test_mirrors_site_rumble_media_and_subtitle_extraction(self):
        body = '''
        {"file":"https://cdn.example/video.m3u8","label":"Auto"}
        {"file":"https://cdn.example/video.mp4","label":"MP4"}
        {"file":"https://cdn.example/en.vtt","label":"English"}
        '''
        self.assertEqual(
            PROBE.rumble_embed_summary(body),
            {"rumble_file_count": 2, "rumble_subtitle_labels": ["English"]},
        )

    def test_counts_rumble_hls_variants_from_embed_metadata(self):
        body = """{
          "ua": {"hls": {
            "high": {"url": "https://cdn.example/high.m3u8"},
            "low": {"url": "https://cdn.example/low.m3u8"}
          }},
          "u": {"hls": {"url": "https://cdn.example/fallback.m3u8"}}
        }"""
        self.assertEqual(PROBE.rumble_hls_count(body), 3)
        self.assertEqual(PROBE.rumble_hls_count("not-json"), 0)

    def test_unknown_hosts_require_an_explicit_player_control_label(self):
        controls = [
            {"label": "AB-ADS", "attrs": {"value": "https://player.abyssplayer.com/embed/abc"}},
            {"label": "login", "attrs": {"href": "https://random.example.invalid/login"}},
        ]
        self.assertEqual(
            PROBE.control_player_candidates(controls, "https://naruldonghua.com/watch"),
            {"https://player.abyssplayer.com/embed/abc"},
        )

    def test_unknown_hosts_are_only_retained_for_labelled_player_controls(self):
        url = "https://dark-player.example/embed/abc"
        self.assertEqual(PROBE.extract_urls(url, "https://example.invalid/watch"), [])
        self.assertEqual(
            PROBE.extract_urls(url, "https://example.invalid/watch", allow_unknown=True),
            [url],
        )
        self.assertEqual(
            PROBE.extract_urls("https://$", "https://example.invalid/watch", allow_unknown=True),
            [],
        )
        self.assertEqual(
            PROBE.extract_urls("https://s.w.org/wp-includes/image.png", "https://example.invalid/watch", allow_unknown=True),
            [],
        )
        for blocked in (
            "https://t.me/share",
            "https://telegram.im/share",
            "https://www.whatsapp.com/",
            "https://www.dmca.com/Protection/",
            "https://www.googletagmanager.com/gtm.js",
        ):
            with self.subTest(blocked=blocked):
                self.assertEqual(
                    PROBE.extract_urls(blocked, "https://misterdonghua.com/watch", allow_unknown=True),
                    [],
                )
        ad = "https://ads.example.invalid/tracker"
        self.assertEqual(
            PROBE.extract_urls(ad, "https://example.invalid/watch", allow_unknown=True),
            [],
        )

    def test_missing_control_attribute_values_are_ignored(self):
        controls = [
            {"label": "Dark Server", "attrs": {"value": None, "data-src": None}},
            {"label": "Rumble", "attrs": {"href": None, "data-embed": None}},
        ]
        self.assertEqual(
            PROBE.control_player_candidates(controls, "https://example.invalid/watch"),
            set(),
        )
        self.assertEqual(PROBE.extract_urls(None, "https://example.invalid/watch"), [])

    def test_ignores_unrecognized_and_ad_hosts(self):
        html = '<iframe src="https://ads.example.invalid/track"></iframe>'
        page = PROBE.PageProbe()
        page.feed(html)
        found = set()
        for payload in page.payloads:
            found.update(PROBE.extract_urls(payload, "https://example.invalid/watch"))
        self.assertEqual(found, set())


    def test_wordpress_homepage_rows_match_live_anime4i_and_chineseanime_sections(self):
        root = pathlib.Path(__file__).parents[2]
        anime4i = (root / "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt").read_text(encoding="utf-8")
        for value in ('"recommendation"', '"new-series"', '"trending-weekly"', '"trending-monthly"', '"trending-alltime"'):
            self.assertIn(value, anime4i)
        self.assertIn('#wpop-items .wpop-$range li', anime4i)
        self.assertIn('MainPageData("Popular Today", "popular", false)', anime4i)

        chinese = (root / "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt").read_text(encoding="utf-8")
        for value in ('"popular-today"', '"recommendation"', '"new-series"'):
            self.assertIn(value, chinese)
        self.assertIn('private fun Element.homeSectionResults()', chinese)
        self.assertIn('select(".listupd article.bs, .serieslist li, .ongoingseries li")', chinese)
        self.assertIn('"ongoing-series"', chinese)

    def test_lmanime_homepage_rows_include_completed_and_recommendation(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt").read_text(encoding="utf-8")
        self.assertIn('MainPageData("Completed Series", "completed-home", false)', source)
        self.assertIn('MainPageData("Recommendation", "recommendation", false)', source)
        self.assertIn('"completed-home" -> "Completed Series"', source)


    def test_chineseanimetv_featured_carousel_is_scraped(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVProvider.kt").read_text(encoding="utf-8")
        self.assertIn('"featured" to "Featured Series"', source)
        self.assertIn('"recently-added-hindi-stories" to "Recently Added Hindi Stories"', source)
        self.assertIn('"completed-chinese-drama" to "Completed Chinese Drama"', source)
        self.assertIn('"recently-added-hindi-stories" -> sectionCards', source)
        self.assertIn('"completed-chinese-drama" -> sectionCards', source)
        self.assertIn('private fun featuredCards(html:String,page:String)', source)
        self.assertIn('d.select(".hero__content")', source)

    def test_donghuanation_spotlight_and_weekly_schedule_are_scraped(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationProvider.kt").read_text(encoding="utf-8")
        self.assertIn('MainPageData("Featured Series", "spotlight", false)', source)
        self.assertIn('MainPageData("Weekly Schedule", "weekly-schedule", false)', source)
        self.assertIn('.dn-spotlight__content a[href*=', source)
        self.assertIn('.wsch-mode-panel a[href*=', source)
        self.assertNotIn('.wsch-mode-panel.is-active a[href*=', source)

    def test_donghive_scrapes_hero_and_all_popular_ranking_tabs(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghiveProvider.kt").read_text(encoding="utf-8")
        self.assertIn('MainPageData("Featured Series", "featured")', source)
        for key in ("trending-weekly", "trending-monthly", "trending-alltime"):
            self.assertIn(key, source)
        self.assertIn('#wpop-items .wpop-weekly li', source)
        self.assertIn('#wpop-items .wpop-monthly li', source)
        self.assertIn('#wpop-items .wpop-alltime li', source)
        self.assertIn('.ongoingseries li', source)

    def test_narul_homepage_sections_and_popular_ranking_tabs(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt").read_text(encoding="utf-8")
        for key in ("popular-today", "latest-release", "comic", "recommendation",
                    "popular-donghua-weekly", "popular-donghua-monthly", "popular-donghua-alltime"):
            self.assertIn(key, source)
        self.assertIn('#wpop-items .wpop-$range li', source)

    def test_mydonghua_homepage_includes_completed_and_trending_widgets(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaProvider.kt").read_text(encoding="utf-8")
        for key in ("completed-series", "trending-series"):
            self.assertIn(key, source)
        self.assertIn("a[href*='/anime/']", source)
        self.assertIn('sectionCards(html,"$mainUrl/",heading)', source)
        self.assertIn('else->"Trending Series"', source)

    def test_misterdonghua_homepage_rows_are_site_faithful_and_never_emit_posterless_cards(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt").read_text(encoding="utf-8")
        for key in ("home-popular", "home-latest", "home-completed",
                    "home-recommendation", "home-popular-weekly", "home-popular-monthly",
                    "home-popular-alltime", "home-new", "home-recent"):
            self.assertIn(key, source)
        self.assertNotIn("home-schedule", source)
        self.assertIn(".filter { it.posterUrl != null }", source)
        self.assertIn('Regex("""(?i)\\b(?:available\\s+)?ads?\\s*[- ]?\\s*free\\b""")', source)
        self.assertIn('TvType.AnimeMovie else TvType.Anime', source)
        self.assertIn('numericEpisodePost', source)

    def test_episode_numbers_are_removed_from_series_titles(self):
        root = pathlib.Path(__file__).parents[2]
        anime4i = (root / "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt").read_text(encoding="utf-8")
        chinese_tv = (root / "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVProvider.kt").read_text(encoding="utf-8")
        donghua_nation = (root / "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationProvider.kt").read_text(encoding="utf-8")
        chinese = (root / "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt").read_text(encoding="utf-8")
        lmanime = (root / "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt").read_text(encoding="utf-8")
        for source in (anime4i, chinese_tv, donghua_nation):
            self.assertIn("Episode|Ep", source)
        self.assertIn("Double.POSITIVE_INFINITY", chinese_tv)
        self.assertNotIn("Double.NEGATIVE_INFINITY", chinese_tv)
        self.assertIn("isEpisodeBadge", chinese)
        self.assertIn("isEpisodeBadge", lmanime)

    def test_xiaobhai_homepage_scrapes_episode_sections_and_movie_rows(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiProvider.kt").read_text(encoding="utf-8")
        for key in ("latest-release", "recommendation", "ongoing", "new-movie",
                    "new-series", "trending-weekly", "trending-monthly", "trending-alltime"):
            self.assertIn(key, source)
        self.assertIn('headingText: String = "Latest Donghua"', source)
        self.assertIn('parseLatestEpisodes(doc, pageUrl, "Latest Release")', source)
        self.assertIn('TvType.AnimeMovie else TvType.Anime', source)
        self.assertIn('recoverLatestEpisodePosters(doc, pageUrl, results)', source)

    def test_http_probe_statuses_distinguish_rate_limits_from_dead_routes(self):
        classify = PROBE.classify_http_probe
        self.assertEqual(classify(200), "reachable")
        self.assertEqual(classify(206), "reachable")
        self.assertEqual(classify(400), "request_rejected_or_signed_url")
        self.assertEqual(classify(401), "access_restricted_from_probe")
        self.assertEqual(classify(403), "access_restricted_from_probe")
        self.assertEqual(classify(429), "rate_limited")
        self.assertEqual(classify(0), "network_inconclusive")

    def test_donghuazone_rate_limit_does_not_remove_or_rewrite_source_route(self):
        self.assertIn((
            "DonghuaZone",
            "https://www.donghuazone.com/2026/12/beyond-times-gaze-episode-52-4k-indo.html",
        ), PROBE.SOURCES)
        source = PROBE.SOURCES
        self.assertEqual(
            next(url for name, url in source if name == "DonghuaZone"),
            "https://www.donghuazone.com/2026/12/beyond-times-gaze-episode-52-4k-indo.html",
        )

    def test_donghuafun_maccms_player_config_resolves_dailymotion_embed(self):
        body = (
            'var player_aaaa={"flag":"play","encrypt":0,"vod_data":{"vod_name":"Renegade Immortal"},'
            '"url":"k6rMRqUbQ05FEmNFR2S","from":"dailymotion"} </script>'
        )
        self.assertEqual(
            PROBE.maccms_player_candidates(body, "https://donghuafun.com/index.php/vod/play/id/25/sid/1/nid/1.html"),
            ["https://www.dailymotion.com/embed/video/k6rMRqUbQ05FEmNFR2S"],
        )
        self.assertEqual(
            PROBE.maccms_player_candidates(
                'var player_aaaa={"encrypt":0,"url":"","from":""};',
                "https://donghuafun.com/",
            ),
            [],
        )

    def test_animecube_provider_uses_live_watch_context_and_sources(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubeProvider.kt").read_text(encoding="utf-8")
        self.assertIn('mainUrl + "/api/catalog"', source)
        self.assertIn('private suspend fun animeCubeContext(episodeCode: String)', source)
        self.assertIn('path("episodeGroups")', source)
        self.assertIn('mainUrl + "/watch/" + episodeEntry.code', source)
        self.assertIn('mainUrl + "/api/watch/" + episodeCode + "/sources"', source)
        self.assertIn('animeCubeDecrypt(encrypted, obf)', source)
        self.assertIn('privateId.ifBlank { videoId }', source)
        self.assertIn('val id = if (platform == "dailymotion" || platform == "dm")', source)
        self.assertIn("episode = episodeEntry.number", source)
        self.assertIn("season = episodeEntry.season", source)
        self.assertIn("AES/GCM/NoPadding", source)
        self.assertIn("CloudStreamLinkResolver.resolveCandidatesBounded", source)


    def test_shared_private_dailymotion_resolver_covers_all_fourteen_plugins(self):
        root = pathlib.Path(__file__).parents[2]
        helper = (root / "common/src/main/kotlin/com/crazyslasher/common/DailymotionPrivateIdResolver.kt").read_text(encoding="utf-8")
        self.assertIn("privateId", helper)
        self.assertIn("private[_-]?id", helper)
        self.assertIn("video[_-]?id", helper)
        self.assertIn("geo.dailymotion.com/video/$encodedId.json", helper)
        self.assertIn("embedder=$encodedEmbedder", helper)
        self.assertIn('qualities.opt("auto")', helper)
        self.assertIn("ExtractorLinkType.M3U8", helper)
        self.assertIn("this.headers = headers", helper)
        modules = {
            "Anime4i": "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt",
            "AnimeCube": "AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubeProvider.kt",
            "ChineseAnime": "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt",
            "ChineseAnimeTV": "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVProvider.kt",
            "Donghive": "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghiveProvider.kt",
            "DonghuaFun": "DonghuaFun/src/main/kotlin/com/crazyslasher/donghuafun/DonghuaFunProvider.kt",
            "DonghuaNation": "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationProvider.kt",
            "DonghuaWorld": "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt",
            "DonghuaZone": "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt",
            "LMAnime": "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt",
            "MisterDonghua": "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt",
            "MyDonghua": "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaProvider.kt",
            "NarulDonghua": "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt",
            "XiaoBhai": "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiProvider.kt",
        }
        self.assertEqual(len(modules), 14)
        for provider, relative in modules.items():
            source = (root / relative).read_text(encoding="utf-8")
            with self.subTest(provider=provider):
                self.assertIn("DailymotionPrivateIdResolver.resolveFromHtml", source)

    def test_private_dailymotion_ids_are_not_treated_as_public_ids(self):
        root = pathlib.Path(__file__).parents[2]
        helper = (root / "common/src/main/kotlin/com/crazyslasher/common/DailymotionPrivateIdResolver.kt").read_text(encoding="utf-8")
        self.assertIn('private[_-]?id', helper)
        self.assertIn('video[_-]?id', helper)
        self.assertIn('providerConfigId', helper)
        self.assertIn('privateUrl', helper)
        # Private IDs are resolved with the exact source-page embedder, not
        # rewritten to a public video URL or handed to a generic extractor first.
        self.assertIn('URLEncoder.encode(embedderUrl, "UTF-8")', helper)
        self.assertIn('URLEncoder.encode(privateId, "UTF-8")', helper)


    def test_packed_player_decoder_accepts_larger_base36_dictionaries(self):
        tokens = "|".join(["hello"] + [""] * 500)
        script = f"eval(function(p,a,c,k,e,d){{return p}}('0',36,501,'{tokens}'.split('|'),0,{{}}))"
        self.assertEqual(PROBE.decode_packed_player_script(script), "hello")

    def test_packed_player_decoder_unpacks_base36_tokens(self):
        script = "eval(function(p,a,c,k,e,d){return p}('0 1',36,2,'hello|world'.split('|'),0,{}))"
        self.assertEqual(PROBE.decode_packed_player_script(script), "hello world")

    def test_hls_manifest_summary_preserves_audio_and_subtitle_groups(self):
        manifest = """#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="audio-en.m3u8"
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="Japanese",LANGUAGE="ja",DEFAULT=NO,AUTOSELECT=YES,URI="audio-ja.m3u8"
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="subs-en.vtt"
#EXT-X-STREAM-INF:BANDWIDTH=2500000,AUDIO="audio",SUBTITLES="subs"
video-1080p.m3u8
"""
        summary = PROBE.hls_manifest_summary(manifest)
        self.assertEqual(summary["variant_count"], 1)
        self.assertEqual([track["name"] for track in summary["audio_tracks"]], ["English", "Japanese"])
        self.assertEqual([track["name"] for track in summary["subtitle_tracks"]], ["English"])
        self.assertTrue(summary["audio_tracks"][0]["default"])

    def test_packed_player_decoder_unpacks_base62_tokens(self):
        script = "eval(function(p,a,c,k,e,d){return p}('0 1',62,2,'hello|world'.split('|'),0,{}))"
        self.assertEqual(PROBE.decode_packed_player_script(script), "hello world")

    def test_donghuazone_routes_secure_9anime_through_existing_wrapper_resolver(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt").read_text(encoding="utf-8")
        self.assertIn('"9anime.cx"', source)
        self.assertIn('embedHost.contains("9anime")', source)
        self.assertIn("resolveNineAnimeWrapper(embed, pageUrl, subtitles, links)", source)
        self.assertNotIn('trustedPlayer && !host.contains("9anime")', source)

    def test_exact_soul_land_2_episode_178_fallback_pages_are_in_probe_set(self):
        targeted = {name: url for name, url in PROBE.TARGETED_EPISODE_SAMPLES}
        self.assertIn("MisterDonghua target Soul Land 2 episode 178", targeted)
        self.assertIn("Anime4i target Soul Land 2 episode 178", targeted)
        self.assertIn("soul-land-2-the-peerless-tang-sect-episode-178", targeted["MisterDonghua target Soul Land 2 episode 178"])
        self.assertIn("episode-178-english-subtitles", targeted["Anime4i target Soul Land 2 episode 178"])
        self.assertIn("NarulDonghua target Byse Jikuar episode 1", targeted)
        self.assertIn("dao-of-the-bizarre-immortal-episode-1-english-sub", targeted["NarulDonghua target Byse Jikuar episode 1"])
        browser_probe = (pathlib.Path(__file__).parents[2] / ".github/scripts/provider_browser_probe.py").read_text(encoding="utf-8")
        self.assertIn('or "target " in sample[0]', browser_probe)

    def test_donghuazone_homepage_keeps_site_sections_separate(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt").read_text(encoding="utf-8")
        for section in ("Latest Episodes", "Movies", "Latest Blog", "Popular Donghua", "Donghua List"):
            self.assertIn('MainPageData("' + section + '"', source)
        self.assertIn('parseHomepageSection(homeHtml, homeUrl, "Movie", moviesOnly = true)', source)
        self.assertIn('parseHomepageSection(homeHtml, homeUrl, "Latest Blog")', source)
        self.assertIn('parseHomepageSection(homeHtml, homeUrl, "Popular Donghua")', source)
        self.assertIn('"$mainUrl/p/donghua-list.html"', source)
        self.assertIn("TvType.AnimeMovie", source)
        self.assertIn('if (request.data != "latest" && page > 1)', source)

if __name__ == "__main__":
    unittest.main()