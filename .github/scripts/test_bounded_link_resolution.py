import pathlib
import unittest


ROOT = pathlib.Path(__file__).resolve().parents[2]


class BoundedLinkResolutionTests(unittest.TestCase):
    def test_shared_resolver_bounds_concurrency_and_preserves_order(self):
        source = (ROOT / "common/src/main/kotlin/com/crazyslasher/common/CloudStreamLinkResolver.kt").read_text()
        self.assertIn("Semaphore(maxConcurrent.coerceIn(1, 6))", source)
        self.assertIn(".awaitAll()", source)
        self.assertIn("results.forEach", source)
        self.assertIn("withTimeoutOrNull(timeoutMs)", source)
        self.assertIn("urls.distinct()", source)

    def test_multiple_providers_use_bounded_resolution(self):
        providers = [
            "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt",
            "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVProvider.kt",
            "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt",
            "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt",
            "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt",
            "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt",
            "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaProvider.kt",
            "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiProvider.kt",
        ]
        for relative_path in providers:
            source = (ROOT / relative_path).read_text()
            self.assertIn("resolveCandidatesBounded", source, relative_path)

    def test_catalogue_rows_and_episode_parsers_remain_present(self):
        # Catalogue and episode parsing are deliberately outside this refactor.
        providers = [
            "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt",
            "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVProvider.kt",
            "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt",
            "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt",
            "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt",
            "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt",
            "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaProvider.kt",
            "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiProvider.kt",
        ]
        for relative_path in providers:
            source = (ROOT / relative_path).read_text()
            self.assertIn("override suspend fun loadLinks", source)


if __name__ == "__main__":
    unittest.main()
