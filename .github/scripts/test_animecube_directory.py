#!/usr/bin/env python3
"""Regression contract for AnimeCube's current title/watch API."""
import re
import unittest
from pathlib import Path
from urllib.parse import urlsplit

SOURCE = Path("AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubeProvider.kt").read_text()


def sitemap_title_codes(xml_documents):
    found = []
    loc = re.compile(r"<loc>\s*(https?://[^<]+)\s*</loc>", re.I)
    for document in xml_documents:
        for match in loc.finditer(document):
            parsed = urlsplit(match.group(1).strip())
            if parsed.hostname not in ("animecube.live", "www.animecube.live"):
                continue
            code = re.fullmatch(r"/title/([a-z0-9]+)/?", parsed.path, re.I)
            if code:
                found.append(code.group(1).lower())
    return list(dict.fromkeys(found))


def catalogue_codes(items):
    seen = set()
    result = []
    for item in items:
        code = item.get("animeCode")
        title = item.get("title")
        if not isinstance(code, str) or not code or not isinstance(title, str) or not title:
            continue
        if code not in seen:
            seen.add(code)
            result.append((code, title))
    return result


class AnimeCubeDirectoryTests(unittest.TestCase):
    def test_title_sitemap_routes_are_deduplicated_and_watch_routes_ignored(self):
        xml = """<urlset>
          <url><loc>https://animecube.live/title/2m47gzmafc</loc></url>
          <url><loc>https://animecube.live/title/hhux2rst3a/</loc></url>
          <url><loc>https://animecube.live/title/2m47gzmafc</loc></url>
          <url><loc>https://animecube.live/watch/ku4bd3t</loc></url>
          <url><loc>https://evil.example/title/fakecode</loc></url>
          <url><loc>https://animecube.live/anime/swallowed-star</loc></url>
        </urlset>"""
        self.assertEqual(
            sitemap_title_codes([xml]),
            ["2m47gzmafc", "hhux2rst3a"],
        )

    def test_catalogue_api_records_deduplicate_by_anime_code(self):
        items = [
            {"animeCode": "2m47gzmafc", "title": "Swallowed Star"},
            {"animeCode": "hhux2rst3a", "title": "Huowang"},
            {"animeCode": "2m47gzmafc", "title": "Swallowed Star duplicate"},
            {"animeCode": "", "title": "Invalid"},
            {"animeCode": "missing-title"},
        ]
        self.assertEqual(
            catalogue_codes(items),
            [("2m47gzmafc", "Swallowed Star"), ("hhux2rst3a", "Huowang")],
        )

    def test_provider_uses_current_catalog_and_watch_context_routes(self):
        self.assertIn('mainUrl + "/api/catalog"', SOURCE)
        self.assertIn('mainUrl + "/title/" + entry.code', SOURCE)
        self.assertIn('mainUrl + "/api/watch/" + episodeCode + "/context"', SOURCE)
        self.assertIn('mainUrl + "/watch/" + episodeEntry.code', SOURCE)
        self.assertIn('episodeGroups', SOURCE)
        self.assertNotIn('/anime/$slug', SOURCE)

    def test_player_sources_use_current_encrypted_watch_endpoint(self):
        self.assertIn('mainUrl + "/api/watch/" + episodeCode + "/sources"', SOURCE)
        self.assertIn('"X-Obf" to obf', SOURCE)
        self.assertIn('animeCubeDecrypt(encrypted, obf)', SOURCE)
        self.assertIn('privateId.ifBlank { videoId }', SOURCE)
        self.assertIn('val id = if (platform == "dailymotion" || platform == "dm")', SOURCE)
        self.assertIn('https://www.dailymotion.com/video/', SOURCE)
        self.assertIn('https://rumble.com/embed/', SOURCE)

    def test_homepage_rows_recognize_real_watch_card_routes(self):
        self.assertIn('path.startsWith("/watch/")', SOURCE)
        self.assertIn('entry.latestWatchCode', SOURCE)
        self.assertIn('entry.primaryWatchCode', SOURCE)

    def test_homepage_rows_only_include_real_site_sections(self):
        # CloudStream's optional horizontal-layout flag may be explicit.
        self.assertRegex(SOURCE, r'MainPageData\("Recently Updated", "latest"(?:, false)?\)')
        self.assertRegex(SOURCE, r'MainPageData\("Schedule", "schedule"(?:, false)?\)')
        self.assertRegex(SOURCE, r'MainPageData\("All Donghua", "catalogue"(?:, false)?\)')
        self.assertNotIn('MainPageData("Hot This Week"', SOURCE)
        self.assertNotIn('MainPageData("Top Rated"', SOURCE)

    def test_schedule_rows_are_built_from_real_upcoming_rsc_records(self):
        self.assertIn('private fun upcomingCards(html: String', SOURCE)
        self.assertIn('marker.range.first - 25000', SOURCE)
        self.assertIn('upcomingCards(document.html(), entries)', SOURCE)
        self.assertNotIn('section(document, listOf("Schedule"))', SOURCE)


if __name__ == "__main__":
    unittest.main()
