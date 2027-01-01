from __future__ import annotations

import pathlib
import re
import unittest


ROOT = pathlib.Path(__file__).parents[2]
KOTLIN_HELPER = ROOT / "common/src/main/kotlin/com/crazyslasher/common/SiteSubtitleDiscovery.kt"


class SiteSubtitleDiscoveryRegressionTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = KOTLIN_HELPER.read_text(encoding="utf-8")

    def test_kotlin_extension_pattern_matches_real_subtitle_extensions(self):
        self.assertIn(r'Regex("""(?i)\.(?:vtt|srt|ass|ssa|sub|ttml)(?:$|[?#])""")', self.source)
        self.assertNotIn(r'Regex("""(?i)\\.', self.source)

    def test_kotlin_script_url_pattern_handles_spaces_and_query_strings(self):
        self.assertIn(r'''//[^\s"'<>]+?\.(?:vtt|srt|ass|ssa|sub|ttml)(?:\?[^\s"'<>]*)?''', self.source)
        pattern = re.compile(r"""(?i)(?:https?:)?//[^\s"'<>]+?\.(?:vtt|srt|ass|ssa|sub|ttml)(?:\?[^\s"'<>]*)?""")
        self.assertEqual(
            pattern.findall('''tracks:[{file:"https://cdn.example/en.vtt?token=abc"},{file:"https://cdn.example/zh.srt"}]'''),
            ["https://cdn.example/en.vtt?token=abc", "https://cdn.example/zh.srt"],
        )

    def test_kotlin_language_label_normalization_uses_whitespace_regex(self):
        self.assertIn(r'Regex("""\s+""")', self.source)
        self.assertIn("val languageToken = label.substringBefore('?')", self.source)
        self.assertIn("val lower = label.lowercase()", self.source)
        self.assertIn("rawValues.forEach { raw -> add(raw, label) }", self.source)
        self.assertIn('lower.startsWith("en_")', self.source)
        self.assertIn('lower.contains("chinese")', self.source)

    def test_all_applicable_provider_modules_keep_shared_subtitle_discovery(self):
        providers = [
            "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt",
            "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt",
            "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVProvider.kt",
            "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghiveProvider.kt",
            "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationProvider.kt",
            "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt",
            "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt",
            "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt",
            "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt",
            "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaProvider.kt",
            "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt",
            "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiProvider.kt",
        ]
        for relative_path in providers:
            with self.subTest(provider=relative_path.split("/")[0]):
                source = (ROOT / relative_path).read_text(encoding="utf-8")
                self.assertIn("SiteSubtitleDiscovery.emitFromHtml", source)


class ProviderSubtitleCompletenessTests(unittest.TestCase):
    def test_dailymotion_providers_emit_every_metadata_subtitle_url(self):
        providers = {
            "Anime4i": ROOT / "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt",
            "DonghuaNation": ROOT / "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationProvider.kt",
        }
        for name, path in providers.items():
            source = path.read_text(encoding="utf-8")
            with self.subTest(provider=name):
                self.assertRegex(source, r"for \(index in 0 until urls\.length\(\)\)")
                self.assertNotRegex(source, r"val subtitleUrl = urls\.optString\(0\)")

    def test_narul_does_not_truncate_discovered_player_candidates(self):
        source = (ROOT / "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt").read_text(encoding="utf-8")
        self.assertNotIn("}).take(12)", source)


class PlayerDiscoveryCompletenessTests(unittest.TestCase):
    def test_anime4i_inspects_all_same_origin_player_scripts_and_endpoints(self):
        source = (ROOT / "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt").read_text(encoding="utf-8")
        self.assertIn("}.distinct()", source)
        self.assertIn("endpointPattern.findAll(body)", source)
        self.assertIn("val probedEndpoints = linkedSetOf<String>()", source)
        self.assertNotIn("ajaxProbeCount", source)
        self.assertNotIn(".distinct().take(8)", source)

    def test_chineseanime_checks_more_than_two_dated_parts_without_full_crawl(self):
        source = (ROOT / "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt").read_text(encoding="utf-8")
        self.assertIn(".distinct().take(4)", source)

    def test_donghuaworld_inspects_all_advertised_player_controls_and_wrappers(self):
        source = (ROOT / "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt").read_text(encoding="utf-8")
        self.assertIn("maxDepth:Int=8", source)
        self.assertIn("!visited.add(current)", source)
        self.assertIn("childFrames.forEach { child ->", source)
        self.assertIn("for(node in playerNodes){", source)
        self.assertIn("for(wrapper in wrapperCandidates){", source)
        self.assertNotIn("childFrames.take(6)", source)
        self.assertNotIn("playerNodes.take(60)", source)
        self.assertNotIn("}.take(6)\\n  for(wrapper in wrapperCandidates)", source)

    def test_donghuazone_inspects_all_allowed_player_scripts_and_endpoints(self):
        source = (ROOT / "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt").read_text(encoding="utf-8")
        self.assertIn("}.distinct()", source)
        self.assertIn("endpointPattern.findAll(body)", source)
        self.assertIn("val probedEndpoints = linkedSetOf<String>()", source)
        self.assertNotIn("ajaxProbeCount", source)
        self.assertNotIn(".distinct().take(4)", source)


if __name__ == "__main__":
    unittest.main()
