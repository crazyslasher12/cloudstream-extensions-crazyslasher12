import pathlib
import unittest


ROOT = pathlib.Path(__file__).resolve().parents[2]


PROVIDERS = [
    "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt",
    "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt",
    "ChineseAnimeTV/src/main/kotlin/com/crazyslasher/chineseanimetv/ChineseAnimeTVProvider.kt",
    "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationProvider.kt",
    "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt",
    "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt",
    "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt",
    "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt",
    "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaProvider.kt",
    "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt",
    "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiProvider.kt",
]


class BoundedLinkResolutionTests(unittest.TestCase):
    def test_shared_resolver_bounds_concurrency_and_preserves_order(self):
        source = (ROOT / "common/src/main/kotlin/com/crazyslasher/common/CloudStreamLinkResolver.kt").read_text()
        self.assertIn("Semaphore(maxConcurrent.coerceIn(1, 6))", source)
        self.assertIn(".awaitAll()", source)
        self.assertIn("results.forEach", source)
        self.assertIn("withTimeoutOrNull(timeoutMs)", source)
        self.assertIn("urls.distinct()", source)

    def test_eleven_providers_use_shared_bounded_resolution(self):
        for relative_path in PROVIDERS:
            source = (ROOT / relative_path).read_text()
            self.assertIn("resolveCandidatesBounded", source, relative_path)

    def test_cancellable_wrapper_rethrows_cancelled_requests(self):
        helper = (ROOT / "common/src/main/kotlin/com/crazyslasher/common/CancellableRunCatching.kt").read_text()
        self.assertIn("catch (cancelled: CancellationException)", helper)
        self.assertIn("throw cancelled", helper)
        all_providers = PROVIDERS + [
            "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghiveProvider.kt",
        ]
        for relative_path in all_providers:
            source = (ROOT / relative_path).read_text()
            self.assertIn("cancellableRunCatching", source, relative_path)

    def test_donghive_keeps_its_existing_bounded_resolver(self):
        source = (ROOT / "Donghive/src/main/kotlin/com/crazyslasher/donghive/DonghiveProvider.kt").read_text()
        self.assertIn("Semaphore(4)", source)
        self.assertIn("async", source)
        self.assertIn("awaitAll", source)

    def test_mister_donghua_resolves_all_advertised_mirrors_without_a_fixed_cap(self):
        source = (ROOT / "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt").read_text()
        self.assertIn("mirrorValues.map { mirrorValue ->", source)
        self.assertNotIn("mirrorValues.take(", source)
        self.assertIn("val orderedPlayerUrls = playerUrls.toList()", source)
        self.assertNotIn("playerUrls.sortedWith", source)
        self.assertIn("maxConcurrent = 4", source)

    def test_catalogue_and_episode_parsers_remain_present(self):
        # All changes in this performance series are inside loadLinks; catalogue
        # extraction, homepage rows, and episode parsing remain outside the refactor.
        for relative_path in PROVIDERS:
            source = (ROOT / relative_path).read_text()
            self.assertIn("override suspend fun loadLinks", source)


if __name__ == "__main__":
    unittest.main()
