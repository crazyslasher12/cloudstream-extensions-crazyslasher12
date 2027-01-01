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


if __name__ == "__main__":
    unittest.main()
