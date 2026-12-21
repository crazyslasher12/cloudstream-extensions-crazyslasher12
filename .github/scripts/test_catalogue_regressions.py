#!/usr/bin/env python3
"""Fixture-based catalogue contract tests shared by the 14-provider collection.

These tests deliberately exercise episode extraction, normalization, ordering,
duplicate suppression, gap reporting, and movie/series classification using
representative site markup. They do not claim to live-test remote websites.
"""
from html.parser import HTMLParser
from pathlib import Path
import re
import unittest
from urllib.parse import urljoin, urlsplit, urlunsplit


EPISODE_RE = re.compile(
    r"(?:episode|ep|第)\s*[-_.:# ]*([0-9]+(?:\.[0-9]+)?)",
    re.IGNORECASE,
)


def normalize_repeated_title(value):
    """Collapse duplicated multi-word title prefixes without dropping suffixes."""
    words = (value or "").split()
    for size in range(len(words) // 2, 1, -1):
        if [word.casefold() for word in words[:size]] == [
            word.casefold() for word in words[size:size * 2]
        ]:
            return " ".join(words[:size] + words[size * 2:])
    return " ".join(words)


def episode_number(label, href=""):
    """Return a numeric episode key, preferring visible labels over URL slugs."""
    for value in (label or "", href or ""):
        match = EPISODE_RE.search(value.replace("%20", " "))
        if match:
            try:
                return float(match.group(1))
            except ValueError:
                pass
    return None


def canonical_url(url, base_url):
    """Normalize relative URLs and remove fragments without changing query tokens."""
    absolute = urljoin(base_url, url.strip())
    parts = urlsplit(absolute)
    path = re.sub(r"/{2,}", "/", parts.path)
    if path != "/":
        path = path.rstrip("/")
    return urlunsplit((parts.scheme.lower(), parts.netloc.lower(), path, parts.query, ""))


class EpisodeAnchorParser(HTMLParser):
    def __init__(self, base_url):
        super().__init__(convert_charrefs=True)
        self.base_url = base_url
        self._href = None
        self._text = []
        self.items = []

    def handle_starttag(self, tag, attrs):
        if tag.lower() == "a":
            self._href = dict(attrs).get("href")
            self._text = []

    def handle_data(self, data):
        if self._href is not None:
            self._text.append(data)

    def handle_endtag(self, tag):
        if tag.lower() != "a" or self._href is None:
            return
        label = " ".join(" ".join(self._text).split())
        number = episode_number(label, self._href)
        if number is not None:
            self.items.append({
                "number": number,
                "title": label,
                "url": canonical_url(self._href, self.base_url),
            })
        self._href = None
        self._text = []


def normalize_catalogue(items):
    """Deduplicate by canonical URL, then sort numerically and stably."""
    unique = {}
    for item in items:
        key = item["url"]
        unique.setdefault(key, item)
    return sorted(unique.values(), key=lambda item: (item["number"], item["url"]))


def merge_episode_archives(*archives):
    """Merge a stale series index with a richer episode-post archive by number."""
    by_number = {}
    for archive in archives:
        for item in archive:
            by_number.setdefault(item["number"], item)
    return sorted(by_number.values(), key=lambda item: item["number"])


def missing_episode_numbers(items):
    numbers = sorted({int(item["number"]) for item in items
                      if float(item["number"]).is_integer()})
    if len(numbers) < 2:
        return []
    return [number for number in range(numbers[0], numbers[-1] + 1)
            if number not in numbers]


def classify_detail(*, explicit_movie=False, episode_page=False,
                    episode_count=0, declared_series=False):
    """Episode evidence takes precedence over a misleading movie label."""
    if episode_page or episode_count > 0 or declared_series:
        return "series"
    return "movie" if explicit_movie else "series"


class CatalogueRegressionTests(unittest.TestCase):
    BASE = "https://example-donghua.test/show/"

    def test_title_normalization_removes_repeated_prefixes(self):
        self.assertEqual(normalize_repeated_title("Martial Master Martial Master"), "Martial Master")
        self.assertEqual(
            normalize_repeated_title("Beyond Times Gaze Beyond Times Gaze Season 2"),
            "Beyond Times Gaze Season 2",
        )
        self.assertEqual(
            normalize_repeated_title("Battle Through the Heavens Season 5"),
            "Battle Through the Heavens Season 5",
        )

    def test_extracts_episode_numbers_from_labels_and_slugs(self):
        self.assertEqual(episode_number("Episode 12 English Sub"), 12.0)
        self.assertEqual(episode_number("EP-3.5"), 3.5)
        self.assertEqual(episode_number("", "episode-27/"), 27.0)
        self.assertIsNone(episode_number("Watch now", "/show/"))

    def test_parses_representative_site_markup_and_relative_links(self):
        html = """
        <div class="episodes">
          <a href="/show/episode-3/">Episode 3</a>
          <a href="episode-1/">Episode 1</a>
          <a href="/show/episode-2/">EP 2 English Sub</a>
        </div>
        """
        parser = EpisodeAnchorParser(self.BASE)
        parser.feed(html)
        ordered = normalize_catalogue(parser.items)
        self.assertEqual([item["number"] for item in ordered], [1.0, 2.0, 3.0])
        self.assertTrue(all(item["url"].startswith("https://example-donghua.test/") for item in ordered))

    def test_suppresses_duplicate_episode_urls_and_fragments(self):
        html = """
        <a href="/show/episode-1/#player">Episode 1</a>
        <a href="https://EXAMPLE-DONGHUA.TEST/show/episode-1">Episode 1 Mirror</a>
        <a href="/show/episode-2/">Episode 2</a>
        """
        parser = EpisodeAnchorParser(self.BASE)
        parser.feed(html)
        self.assertEqual(len(normalize_catalogue(parser.items)), 2)

    def test_sorts_episode_numbers_numerically_not_lexically(self):
        html = "".join(
            f'<a href="/show/episode-{n}/">Episode {n}</a>'
            for n in (10, 2, 1, 11, 3)
        )
        parser = EpisodeAnchorParser(self.BASE)
        parser.feed(html)
        self.assertEqual(
            [item["number"] for item in normalize_catalogue(parser.items)],
            [1.0, 2.0, 3.0, 10.0, 11.0],
        )

    def test_reports_missing_episode_numbers_without_inventing_entries(self):
        items = [
            {"number": 1.0, "url": "/1"},
            {"number": 2.0, "url": "/2"},
            {"number": 4.0, "url": "/4"},
        ]
        self.assertEqual(missing_episode_numbers(items), [3])
        self.assertEqual(len(items), 3)

    def test_merges_episode_post_archive_when_series_index_is_stale(self):
        # Synthetic stale-index fixture: a post-level archive may be richer
        # than a series widget, so both sources must be merged without gaps.
        series_index = [
            {"number": float(n), "url": f"/beyond-times-gaze-episode-{n}/"}
            for n in range(1, 52)
        ]
        episode_post_archive = [
            {"number": float(n), "url": f"/beyond-times-gaze-episode-{n}/"}
            for n in range(1, 54)
        ]
        merged = merge_episode_archives(series_index, episode_post_archive)
        self.assertEqual(len(merged), 53)
        self.assertEqual([int(item["number"]) for item in merged], list(range(1, 54)))
        self.assertEqual(missing_episode_numbers(merged), [])

    def test_explicit_episode_title_wins_over_bad_secondary_number(self):
        # ChineseAnime currently labels Episode 32 correctly in its title but
        # appends a malformed "Eps 132" tag; the title number must win.
        self.assertEqual(
            episode_number("Beyond Time's Gaze Episode 32 Multiple Subtitle Eps 132"),
            32.0,
        )

    def test_provider_homepage_rows_and_archive_merges_are_wired(self):
        root = Path(__file__).resolve().parents[2]
        checks = {
            "LMAnime/src/main/kotlin/com/crazyslasher/lmanime/LMANIMEProvider.kt": [
                'MainPageData("Featured Series", "featured-home", false)',
                'MainPageData("Recommendation", "recommendation", false)',
                'MainPageData("Latest Post", "latest-post", false)',
                'latestPostResults(document)',
                'parseEpisodes(document, url)',
                '.distinctBy { it.episode ?: it.data }',
            ],
            "Anime4i/src/main/kotlin/com/crazyslasher/anime4i/Anime4iProvider.kt": [
                'val postEpisodes = if (episodePost && document !== seriesDocument)',
                'parseEpisodes(document, url)',
                '.distinctBy { it.episode ?: it.data }',
            ],
            "ChineseAnime/src/main/kotlin/com/crazyslasher/chineseanime/ChineseAnimeProvider.kt": [
                'MainPageData("Featured Series", "featured", false)',
                'document.featuredResults()',
                'val postEpisodes = if (isEpisode && document !== seriesDocument)',
                '.distinctBy { it.episode ?: it.data }',
                'find(label)?.groupValues?.get(1)?.toIntOrNull()',
            ],
            "DonghuaNation/src/main/kotlin/com/crazyslasher/donghuanation/DonghuaNationProvider.kt": [
                'MainPageData("Weekly Schedule", "weekly-schedule", false)',
                '.wsch-mode-panel a[href*=',
                'MainPageData("Recently Updated", "recent", false)',
                'slug.startsWith("$seriesSlug-episode-", true)',
                'distinctBy { it.attr("href") }',
            ],
            "MisterDonghua/src/main/kotlin/com/crazyslasher/misterdonghua/MisterDonghuaProvider.kt": [
                'MainPageData("Featured Series", "home-featured", false)',
                'home-featured" -> homeFeaturedCards(document)',
            ],
            "NarulDonghua/src/main/kotlin/com/crazyslasher/naruldonghua/NarulDonghuaProvider.kt": [
                '"featured" to "Featured Series"',
                'if(p=="featured")',
            ],
            "XiaoBhai/src/main/kotlin/com/crazyslasher/xiaobhai/XiaoBhaiProvider.kt": [
                'MainPageData("Popular Series Weekly", "trending-weekly", false)',
                'MainPageData("New Movie", "new-movie", false)',
            ],
            "MyDonghua/src/main/kotlin/com/crazyslasher/mydonghua/MyDonghuaProvider.kt": [
                "coerceAtMost(100)",
                "if(nextDoc==null || nextDoc.select",
                "continue",
                "episodeDocs.add(nextDoc)",
                "sortedWith(compareBy<Episode>",
            ],
            "DonghuaFun/src/main/kotlin/com/crazyslasher/donghuafun/DonghuaFunProvider.kt": [
                'MainPageData("Trending Donghua","trending-home")',
                'trendingHomeCards(d,u)',
                'Trending Donghua",true)',
            ],
        }
        for relative_path, needles in checks.items():
            source = (root / relative_path).read_text(encoding="utf-8")
            for needle in needles:
                with self.subTest(provider=relative_path, needle=needle):
                    self.assertIn(needle, source)

    def test_episode_evidence_prevents_movie_misclassification(self):
        self.assertEqual(
            classify_detail(explicit_movie=True, episode_page=True),
            "series",
        )
        self.assertEqual(
            classify_detail(explicit_movie=True, episode_count=24),
            "series",
        )
        self.assertEqual(
            classify_detail(explicit_movie=True, declared_series=True),
            "series",
        )
        self.assertEqual(classify_detail(explicit_movie=True), "movie")
        self.assertEqual(classify_detail(), "series")


if __name__ == "__main__":
    unittest.main()
