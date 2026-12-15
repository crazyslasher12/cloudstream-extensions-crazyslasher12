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
    def test_all_thirteen_provider_routes_are_monitored(self):
        self.assertEqual(len(PROBE.SOURCES), 13)
        self.assertEqual(len({name for name, _ in PROBE.SOURCES}), 13)

    def test_anime4i_has_signed_odysee_resolution_with_generic_fallback(self):
        root = pathlib.Path(__file__).parents[2]
        source = (
            root / "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("private suspend fun loadOdyseeLinks", source)
        self.assertIn("api.na-backend.odysee.com/api/v1/proxy?m=get", source)
        self.assertIn('queryParams[key]', source)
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

    def test_all_eleven_legacy_plugins_register_shared_odysee_extractors(self):
        root = pathlib.Path(__file__).parents[2]
        plugin_paths = [
            "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iPlugin.kt",
            "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimePlugin.kt",
            "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVPlugin.kt",
            "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationPlugin.kt",
            "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldPlugin.kt",
            "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZonePlugin.kt",
            "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEPlugin.kt",
            "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaPlugin.kt",
            "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaPlugin.kt",
            "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaPlugin.kt",
            "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiPlugin.kt",
        ]
        self.assertEqual(len(plugin_paths), 11)
        for relative in plugin_paths:
            source = (root / relative).read_text(encoding="utf-8")
            with self.subTest(plugin=relative):
                if relative.startswith("DonghuaWorld/"):
                    self.assertNotIn("import com.crazyslasher.common.OdyseeExtractor", source)
                    local = (root / "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/OdyseeExtractor.kt").read_text(encoding="utf-8")
                    self.assertIn("class OdyseeExtractor", local)
                    self.assertIn("registerExtractorAPI(OdyseeExtractor())", source)
                    self.assertIn('registerExtractorAPI(OdyseeExtractor("https://lbry.tv"))', source)
                else:
                    self.assertIn("import com.crazyslasher.common.OdyseeExtractor", source)
                    self.assertIn("registerExtractorAPI(OdyseeExtractor())", source)
                    self.assertIn('registerExtractorAPI(OdyseeExtractor("https://lbry.tv"))', source)

    def test_animecube_catalogue_probe_checks_homepage_and_sitemaps(self):
        root = pathlib.Path(__file__).parents[2]
        probe = (root / ".github/scripts/player_script_probe.py").read_text(encoding="utf-8")
        self.assertIn('result["content_routes"]', probe)
        self.assertIn('result["sitemap_checks"]', probe)
        self.assertIn('result["animecube_title_probes"]', probe)
        self.assertIn('result["animecube_catalog_probe"]', probe)
        self.assertIn("def decode_rsc(body)", probe)
        self.assertIn("def probe_next_chunks(origin, body, referer)", probe)
        self.assertIn('result["animecube_watch_chunks"]', probe)
        self.assertIn('https://animecube.live/watch/7bmpver', probe)
        self.assertIn('"/sitemap_index.xml"', probe)
        self.assertIn('"/sitemap-index.xml"', probe)

    def test_narul_uses_stable_byse_jikuar_resolver(self):
        root = pathlib.Path(__file__).parents[2]
        provider = (root / "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt").read_text(encoding="utf-8")
        self.assertIn("private suspend fun loadByseJikuar", provider)
        self.assertIn("loadByseJikuar(byseUrl, start, callback)", provider)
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
        for extractor in ("Odnoklassniki()", "OdyseeExtractor()", "MorenciusExtractor()"):
            with self.subTest(extractor=extractor):
                self.assertIn(extractor, plugin)
        # The live episode page advertises Dtube, Dailymotion, Odysee and OK.ru;
        # the extractor path also supports Morencius and direct HLS.
        for host in ('host == "ok.ru"', 'host == "odysee.com"', 'host == "morencius.com"'):
            self.assertIn(host, provider)
        self.assertIn('select.mirror option,select option', provider)
        self.assertIn("val candidateLabels = linkedMapOf<String, String>()", provider)
        self.assertIn("candidateLabels.putIfAbsent(candidate, siteLabel)", provider)
        self.assertIn('host == "play.d.tube"', provider)
        self.assertIn('"https://api.d.tube/videos/$videoId"', provider)
        self.assertIn('M3u8Helper.generateM3u8', provider)
        self.assertIn('"$deliveryHost/videos/$storedId/master.m3u8"', provider)
        self.assertIn("CloudStreamLinkResolver.loadExtractorWithEmission", provider)
        self.assertIn("val resolvedLinks = mutableListOf<ExtractorLink>()", provider)
        self.assertIn("for (link in resolvedLinks)", provider)
        self.assertIn("ExtractorLinkType.M3U8", provider)
        # Do not drop the Indonesian episode page or its player choices before
        # CloudStream gets a chance to resolve them.
        self.assertNotIn("isIndonesian", provider)
        self.assertNotIn("isEnglish", provider)
        self.assertNotIn("if (!isEnglish", provider)

    def test_all_provider_modules_use_shared_emission_resolver(self):
        root = pathlib.Path(__file__).parents[2]
        modules = {
            "Anime4i": "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt",
            "AnimeCube": "AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubeProvider.kt",
            "ChineseAnime": "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt",
            "ChineseAnimeTV": "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVProvider.kt",
            "DonghuaNation": "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationProvider.kt",
            "DonghuaWorld": "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt",
            "Donghive": "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghiveProvider.kt",
            "DonghuaZone": "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt",
            "LMAnime": "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt",
            "MisterDonghua": "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt",
            "MyDonghua": "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaProvider.kt",
            "NarulDonghua": "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt",
            "XiaoBhai": "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiProvider.kt",
        }
        self.assertEqual(set(modules), {name for name, _ in PROBE.SOURCES})
        for name, relative in modules.items():
            source = (root / relative).read_text(encoding="utf-8")
            with self.subTest(provider=name):
                self.assertIn("override suspend fun loadLinks", source)
                if name == "AnimeCube":
                    # Current AnimeCube is the redesigned Next.js site: public
                    # catalogue + watch-context API, not the retired AES source API.
                    self.assertIn('mainUrl + "/api/catalog"', source)
                    self.assertIn('mainUrl + "/api/watch/"', source)
                    self.assertIn('mainUrl + "/title/"', source)
                    self.assertIn('primaryWatchEpisodeCode', source)
                    self.assertIn('episodeGroups', source)
                    self.assertIn("article.group.relative.min-w-0", source)
                    self.assertNotIn("/api/anime-sources-versions", source)
                    self.assertIn("CloudStreamLinkResolver.loadExtractorWithEmission", source)
                else:
                    self.assertIn("CloudStreamLinkResolver.loadExtractorWithEmission", source)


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
            ]},
            "subtitles": {"data": {
                "en": {"label": "English", "urls": ["https://cdn.example/en.vtt"]},
                "multi": {"label": "Multi", "urls": ["https://cdn.example/multi.vtt"]},
                "empty": {"label": "Empty", "urls": []},
            }},
        }))
        self.assertEqual(summary, {
            "hls_auto_count": 2,
            "subtitle_count": 2,
            "subtitle_labels": ["English", "Multi"],
        })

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

    def test_donghuaworld_and_shared_extractor_use_lbry_claim_separators(self):
        root = pathlib.Path(__file__).parents[2]
        common = (root / "common/src/main/kotlin/com/crazyslasher/common/OdyseeExtractor.kt").read_text(encoding="utf-8")
        donghuaworld = (root / "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt").read_text(encoding="utf-8")
        local = (root / "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/OdyseeExtractor.kt").read_text(encoding="utf-8")
        self.assertIn('"lbry://$claimPath"', common)
        self.assertIn('put("save_file", false)', common)
        self.assertIn('val claimUri = "lbry://" + toSdkClaimPath(parsed.first)', local)
        self.assertIn("private fun toSdkClaimPath", local)
        self.assertIn("segment.replace(':', '#')", local)
        self.assertIn('put("uri", claimUri)', local)
        self.assertIn('sdkCall("get", params)', local)
        self.assertIn('findString(result, "streaming_url", "streamingUrl")', local)
        self.assertNotIn("/api/v3/streams/free/", local)
        self.assertNotIn("/api/v4/streams/free/", local)
        self.assertIn('newExtractorLink(name, "Odysee", stream, type)', local)
        self.assertIn('isOdysee -> loadOdyseeLinks(m,u,mirrorLabels[m] ?: "Odysee",subtitleCallback,callback)', donghuaworld)
        self.assertIn("mirrorLabels.putIfAbsent(candidate,playerLabel)", donghuaworld)
        self.assertIn("linkLabel:String", donghuaworld)
        self.assertIn("newExtractorLink(name,displayLabel,link.url,link.type)", donghuaworld)
        self.assertIn("private suspend fun loadOdyseeLinks", donghuaworld)
        self.assertIn("private suspend fun loadDonghuaWorldDarkPlayer", donghuaworld)
        self.assertIn('host=="playing.donghuaworld.in"', donghuaworld)
        self.assertIn('isDarkPlayer -> darkResolved', donghuaworld)
        self.assertIn("M3u8Helper.generateM3u8", donghuaworld)
        self.assertIn("for (link in variants)", donghuaworld)
        self.assertNotIn("variants.forEach", donghuaworld)
        self.assertIn("val resolvedLinks = mutableListOf<ExtractorLink>()", donghuaworld)
        self.assertIn("fun collectResolvedLink(link: ExtractorLink)", donghuaworld)
        self.assertIn("extractor.getUrl(candidate,pageUrl,subtitleCallback,::collectResolvedLink)", donghuaworld)
        self.assertIn("resolvedLinks.add(link)", donghuaworld)
        self.assertIn("for (link in resolvedLinks)", donghuaworld)
        self.assertIn('"$linkLabel · ${link.name}"', donghuaworld)
        self.assertIn("return found", donghuaworld)
        self.assertNotIn("api.na-backend.odysee.com/api/v1/proxy?m=get", donghuaworld)
        self.assertNotIn("if(!resolved && isOdysee && loadExtractorWithEmission", donghuaworld)
        self.assertIn("org.jsoup.Jsoup.parse(cleaned,b)", donghuaworld)
        self.assertIn('[value],[data-value],[data-em]', donghuaworld)

    def test_extracts_signed_odysee_embed_from_base64_html_entity_payload(self):
        iframe = (
            '<iframe src="https://odysee.com/%24/embed/%40channel%3A9%2Fvideo%3A1'
            '?r=region&#038;signature=signed-value&#038;signature_ts=123"></iframe>'
        )
        payload = base64.b64encode(iframe.encode("utf-8")).decode("ascii")
        urls = PROBE.extract_urls(payload, "https://donghuaworld.live/episode/", allow_unknown=True)
        signed = next((url for url in urls if "odysee.com" in url and "signature=signed-value" in url), "")
        self.assertTrue(signed)
        self.assertIn("signature_ts=123", signed)

    def test_donghuaworld_unescapes_signed_player_query_entities(self):
        root = pathlib.Path(__file__).parents[2]
        source = (root / "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt").read_text(encoding="utf-8")
        self.assertIn("Parser.unescapeEntities(raw.trim(), false)", source)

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
        self.assertEqual(PROBE.extract_urls(url, "https://donghuaworld.live/watch"), [])
        self.assertEqual(
            PROBE.extract_urls(url, "https://donghuaworld.live/watch", allow_unknown=True),
            [url],
        )
        self.assertEqual(
            PROBE.extract_urls("https://$", "https://donghuaworld.live/watch", allow_unknown=True),
            [],
        )
        self.assertEqual(
            PROBE.extract_urls("https://s.w.org/wp-includes/image.png", "https://donghuaworld.live/watch", allow_unknown=True),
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
            PROBE.extract_urls(ad, "https://donghuaworld.live/watch", allow_unknown=True),
            [],
        )

    def test_missing_control_attribute_values_are_ignored(self):
        controls = [
            {"label": "Dark Server", "attrs": {"value": None, "data-src": None}},
            {"label": "Rumble", "attrs": {"href": None, "data-embed": None}},
        ]
        self.assertEqual(
            PROBE.control_player_candidates(controls, "https://donghuaworld.live/watch"),
            set(),
        )
        self.assertEqual(PROBE.extract_urls(None, "https://donghuaworld.live/watch"), [])

    def test_ignores_unrecognized_and_ad_hosts(self):
        html = '<iframe src="https://ads.example.invalid/track"></iframe>'
        page = PROBE.PageProbe()
        page.feed(html)
        found = set()
        for payload in page.payloads:
            found.update(PROBE.extract_urls(payload, "https://example.invalid/watch"))
        self.assertEqual(found, set())


if __name__ == "__main__":
    unittest.main()
