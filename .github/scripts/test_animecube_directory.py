#!/usr/bin/env python3
"""Regression contract for AnimeCube's complete sitemap-backed directory."""
import re
import unittest
from pathlib import Path
from urllib.parse import urlsplit

SOURCE = Path("AnimeCube/src/main/kotlin/com/crazyslasher/animecube/AnimeCubeProvider.kt").read_text()

def sitemap_slugs(xml_documents):
    found = []
    loc = re.compile(r"<loc>\s*(https?://[^<]+)\s*</loc>", re.I)
    for document in xml_documents:
        for match in loc.finditer(document):
            url = match.group(1).strip()
            parsed = urlsplit(url)
            if parsed.hostname not in ("animecube.live", "www.animecube.live"):
                continue
            match_slug = re.fullmatch(r"/anime/([a-z0-9-]+)/?", parsed.path, re.I)
            if match_slug:
                found.append(match_slug.group(1).lower())
    return list(dict.fromkeys(found))

class AnimeCubeDirectoryTests(unittest.TestCase):
    def test_sitemap_index_and_child_sitemaps_cover_full_directory(self):
        index = """<sitemapindex><sitemap><loc>https://animecube.live/anime-sitemap.xml</loc></sitemap></sitemapindex>"""
        child = """<urlset>
          <url><loc>https://animecube.live/anime/swallowed-star</loc></url>
          <url><loc>https://animecube.live/anime/renegade-immortal/</loc></url>
          <url><loc>https://animecube.live/anime/beyond-times-gaze</loc></url>
          <url><loc>https://animecube.live/anime/swallowed-star</loc></url>
          <url><loc>https://evil.example/anime/fake-title</loc></url>
          <url><loc>https://animecube.live/watch/ku4bd3t</loc></url>
        </urlset>"""
        self.assertEqual(
            sitemap_slugs([index, child]),
            ["swallowed-star", "renegade-immortal", "beyond-times-gaze"],
        )

    def test_provider_uses_sitemap_directory_and_real_detail_routes(self):
        self.assertIn('"$mainUrl/sitemap.xml"', SOURCE)
        self.assertIn('"$mainUrl/anime/$slug"', SOURCE)
        self.assertIn('animeCubeCatalogue(d.html(),u)', SOURCE)
        self.assertIn('allDirectory.drop((page-1).coerceAtLeast(0)*24).take(24)', SOURCE)

    def test_watch_routes_are_not_catalogue_entries(self):
        self.assertIn('!slug.contains("episode")', SOURCE)
        self.assertIn('!path.matches(Regex("(?i)^/anime/[^/]+$"))', SOURCE)

if __name__ == "__main__":
    unittest.main()
