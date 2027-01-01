from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[2]
PROVIDERS = {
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
OPTIMIZED = {
    "Anime4i", "ChineseAnime", "ChineseAnimeTV", "DonghuaWorld",
    "DonghuaZone", "LMAnime", "MisterDonghua", "MyDonghua", "NarulDonghua",
}


class ProviderPerformanceTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.sources = {name: (ROOT / path).read_text(encoding="utf-8")
                       for name, path in PROVIDERS.items()}

    def test_all_fourteen_provider_modules_are_present(self):
        self.assertEqual(len(PROVIDERS), 14)
        self.assertEqual(set(self.sources), set(PROVIDERS))

    def test_all_fourteen_providers_keep_a_link_loading_entrypoint(self):
        for name, source in self.sources.items():
            with self.subTest(provider=name):
                self.assertRegex(source, r"override\\s+suspend\\s+fun\\s+loadLinks\\s*\\(")

    def test_shared_homepage_rows_use_single_flight_cache(self):
        for name in OPTIMIZED:
            source = self.sources[name]
            with self.subTest(provider=name):
                self.assertIn("Mutex()", source)
                self.assertIn("withLock", source)
                self.assertIn("cachedHomeHtml", source)
                self.assertIn("15_000L", source)
                self.assertRegex(source, r"sequentialMainPage\\s*=\\s*false")

    def test_only_distinct_route_provider_remains_sequential(self):
        sequential = {
            name for name, source in self.sources.items()
            if re.search(r"sequentialMainPage\\s*=\\s*true", source)
        }
        self.assertEqual(sequential, {"DonghuaNation"})

    def test_monitor_reports_network_latency_fields(self):
        monitor = (ROOT / ".github/scripts/source_monitor.py").read_text(encoding="utf-8")
        self.assertIn('"home_latency_ms"', monitor)
        self.assertIn('"sample_latency_ms"', monitor)
        self.assertIn("time.perf_counter()", monitor)


if __name__ == "__main__":
    unittest.main()
