#!/usr/bin/env python3
"""Guard source-faithful homepage rows and prompt AnimeCube catalogue refresh."""
from pathlib import Path
import unittest


class HomepageRowContractTests(unittest.TestCase):
    def test_animecube_catalogue_cache_is_short(self):
        source = (Path(__file__).resolve().parents[2] /
                  "AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubeProvider.kt").read_text()
        self.assertIn("now - catalogCacheAt < 15_000L", source)
        self.assertNotIn("10 * 60 * 1000L", source)

    def test_animecube_home_rows_never_fall_back_to_the_whole_catalogue(self):
        source = (Path(__file__).resolve().parents[2] /
                  "AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubeProvider.kt").read_text()
        self.assertIn("request.name, emptyList(), hasNext = false", source)
        self.assertIn("request.name, scheduled, hasNext = false", source)
        self.assertIn("val items = cards(root, url, entries)", source)
        self.assertNotIn("scheduled.ifEmpty { catalogueResponse(entries)", source)
        self.assertNotIn("parsedItems.ifEmpty { catalogueResponse(entries)", source)

    def test_animecube_search_has_no_arbitrary_sixty_result_cap(self):
        source = (Path(__file__).resolve().parents[2] /
                  "AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubeProvider.kt").read_text()
        self.assertNotIn("}).take(60)", source)

    def test_player_discovery_does_not_truncate_advertised_controls(self):
        root = Path(__file__).resolve().parents[2]
        cases = {
            "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt": [
                "}.distinct()",
                "endpointPattern.findAll(body)",
                "val probedEndpoints = linkedSetOf<String>()",
            ],
            "DonghuaWorld/src/main/kotlin/com/crazyslasher/donghuaworld/DonghuaWorldProvider.kt": [
                "for(node in playerNodes){",
                "for(wrapper in wrapperCandidates){",
                "childFrames.forEach { child ->",
            ],
            "DonghuaZone/src/main/kotlin/com/crazyslasher/donghuazone/DonghuaZoneProvider.kt": [
                "}.distinct()",
                "endpointPattern.findAll(body)",
                "val probedEndpoints = linkedSetOf<String>()",
            ],
        }
        forbidden = ("take(8)", "take(60)", "take(6)", "take(4)",
                     "take(2)", "ajaxProbeCount")
        for relative_path, required in cases.items():
            source = (root / relative_path).read_text(encoding="utf-8")
            for needle in required:
                with self.subTest(provider=relative_path, required=needle):
                    self.assertIn(needle, source)
            for needle in forbidden:
                with self.subTest(provider=relative_path, forbidden=needle):
                    self.assertNotIn(needle, source)

    def test_chineseanime_featured_row_does_not_fall_back_to_catalogue_cards(self):
        source = (Path(__file__).resolve().parents[2] /
                  "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt").read_text()
        self.assertIn("val heroCards = select", source)
        self.assertIn("return heroCards.mapNotNull", source)
        self.assertNotIn('select(".serieslist li").take(8)', source)
        self.assertNotIn("heroCards.ifEmpty", source)


if __name__ == "__main__":
    unittest.main()
