package com.crazyslasher.donghuazone

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URI
import java.net.URLEncoder

class DonghuaZoneProvider : MainAPI() {
    override var mainUrl = "https://www.donghuazone.com"
    override var name = "DonghuaZone"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.OVA, TvType.Movie)

    override val mainPage = listOf(
        MainPageData("Latest Episodes", "latest", false)
    )

    private val postPath = Regex("""/20\d{2}/\d{1,2}/[^/?#]+\.html$""", RegexOption.IGNORE_CASE)

    private fun absoluteUrl(raw: String, base: String = mainUrl): String? {
        val value = raw.trim().replace("&amp;", "&")
        if (value.isBlank() || value.startsWith("javascript:", true) ||
            value.startsWith("data:", true) || value.startsWith("#")) return null
        return runCatching { URI(base).resolve(value).toString() }.getOrNull()
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun cleanTitle(value: String): String =
        value.replace(Regex("\\s+"), " ")
            .replace(Regex("(?i)\\s*[-|]\\s*Donghua Zone.*$"), "")
            .trim()

    private fun normalize(value: String): String =
        cleanTitle(value).lowercase()
            .replace("’", "").replace("'", "")
            .replace(Regex("[^a-z0-9]+"), " ").trim()
            .replace(Regex("\\s+"), " ")

    private fun episodeNumber(value: String): Int? =
        Regex("""(?i)(?:episode|eps?\.?|ep\.?)\s*[-:#.]?\s*0*(\d+)""")
            .find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun postUrl(raw: String, base: String): String? {
        val url = absoluteUrl(raw, base)?.substringBefore("#") ?: return null
        return url.takeIf { postPath.containsMatchIn(URI(url).path.orEmpty()) &&
            URI(url).host.orEmpty().endsWith("donghuazone.com", true) }
    }

    private fun Element.cardTitle(): String {
        val imageTitle = selectFirst("img")?.let {
            it.attr("alt").ifBlank { it.attr("title") }
        }.orEmpty()
        return cleanTitle(
            attr("title").ifBlank { imageTitle }.ifBlank { text() }
        )
    }

    private fun Element.posterUrl(base: String): String? {
        val image = selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { key ->
                image.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return absoluteUrl(raw, base)
    }

    private fun parseCards(html: String, pageUrl: String): List<SearchResponse> {
        val doc = Jsoup.parse(html, pageUrl)
        val results = linkedMapOf<String, SearchResponse>()

        for (anchor in doc.select("a[href]")) {
            val href = postUrl(anchor.attr("href"), pageUrl) ?: continue
            val card = anchor.parents().take(5).firstOrNull {
                it.select("img").isNotEmpty() && it.text().length < 900
            } ?: anchor.parent() ?: anchor
            val title = anchor.cardTitle().ifBlank {
                card.selectFirst("h2, h3, h4, .post-title, .entry-title")?.text().orEmpty()
            }.ifBlank {
                card.selectFirst("img")?.attr("alt").orEmpty()
            }
            if (title.isBlank() || title.length > 180) continue
            results.putIfAbsent(href, newAnimeSearchResponse(title, href) {
                posterUrl = anchor.posterUrl(pageUrl) ?: card.posterUrl(pageUrl)
                addDubStatus(dubExist = false, subExist = true)
            })
        }
        return results.values.toList()
    }

    private fun parseFeed(html: String, feedUrl: String): List<SearchResponse> {
        val feed = Jsoup.parse(html, feedUrl, Parser.xmlParser())
        return feed.select("entry").mapNotNull { entry ->
            val href = entry.selectFirst("link[rel=alternate][href]")?.attr("href")
                ?: entry.selectFirst("link[href]")?.attr("href")
                ?: return@mapNotNull null
            val url = postUrl(href, feedUrl) ?: return@mapNotNull null
            val title = cleanTitle(entry.selectFirst("title")?.text().orEmpty())
            if (title.isBlank() || title.length > 180) return@mapNotNull null
            val imageHtml = entry.selectFirst("content")?.text().orEmpty()
            val image = Jsoup.parse(imageHtml, feedUrl).selectFirst("img")
            val poster = image?.let {
                absoluteUrl(it.attr("data-src").ifBlank { it.attr("src") }, feedUrl)
            } ?: entry.selectFirst("media\\:thumbnail")?.attr("url")?.let {
                absoluteUrl(it, feedUrl)
            }
            newAnimeSearchResponse(title, url) {
                posterUrl = poster
                addDubStatus(dubExist = false, subExist = true)
            }
        }.distinctBy { it.url }
    }

    private suspend fun searchFeed(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val feedUrl = "$mainUrl/feeds/posts/default?q=$encoded&alt=atom&max-results=50"
        return runCatching { parseFeed(app.get(feedUrl, referer = mainUrl).text, feedUrl) }
            .getOrDefault(emptyList())
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = if (page <= 1) "$mainUrl/" else "$mainUrl/search?max-results=24"
        val html = app.get(target, referer = mainUrl).text
        var results = parseCards(html, target)
        if (results.isEmpty()) {
            val feedUrl = "$mainUrl/feeds/posts/default?alt=atom&max-results=50"
            results = runCatching {
                parseFeed(app.get(feedUrl, referer = mainUrl).text, feedUrl)
            }.getOrDefault(emptyList())
        }
        return newHomePageResponse(request.name, results, hasNext = results.size >= 20 && page < 5)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val target = "$mainUrl/search?q=$encoded"
        val pageResults = parseCards(app.get(target, referer = mainUrl).text, target)
        return pageResults.ifEmpty { searchFeed(query) }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun seriesTitle(title: String): String =
        cleanTitle(title.replace(
            Regex("""(?i)\s*(?:episode|eps?\.?|ep\.?)\s*[-:#.]?\s*\d+.*$"""), ""
        )).trim()

    private fun isSameSeries(candidate: String, series: String): Boolean {
        val wanted = normalize(series)
        val actual = normalize(candidate)
        if (wanted.isBlank() || actual.isBlank()) return false
        if (actual.contains(wanted) || wanted.contains(actual)) return true
        val terms = wanted.split(" ").filter { it.length > 2 }
        return terms.isNotEmpty() && terms.count { actual.contains(it) } >= minOf(2, terms.size)
    }

    private fun feedPostTitle(entry: Element): String =
        cleanTitle(entry.selectFirst("title")?.text().orEmpty())

    private suspend fun relatedEpisodes(
        doc: org.jsoup.nodes.Document,
        pageUrl: String,
        series: String,
        currentTitle: String
    ): List<Pair<String, String>> {
        val found = linkedMapOf<String, String>()

        fun add(rawUrl: String, rawTitle: String) {
            val url = postUrl(rawUrl, pageUrl) ?: return
            val title = cleanTitle(rawTitle).ifBlank { url.substringAfterLast('/').substringBefore(".html") }
            if (episodeNumber(title).let { it != null } && isSameSeries(title, series)) {
                found[url] = title
            }
        }

        // Use the site's own related-episode and series navigation first.
        val roots = doc.select(
            ".post-body, .entry-content, article, .episode-list, .episodes, " +
                ".related-posts, .blog-pager, #Blog1, #comments"
        )
        val anchors = (roots.flatMap { it.select("a[href]") } + doc.select("a[href]"))
            .distinctBy { absoluteUrl(it.attr("href"), pageUrl).orEmpty() }
        for (anchor in anchors) add(anchor.attr("href"), anchor.cardTitle())

        // Blogger labels are the site's canonical series grouping. Query only the
        // matching label/feed; do not crawl the global archive page by page.
        val seriesTerms = normalize(series).split(" ").filter { it.length > 2 }
        val label = doc.select("a[href*='/search/label/']").firstOrNull { anchor ->
            val labelText = normalize(anchor.text() + " " + anchor.attr("href"))
            seriesTerms.isNotEmpty() &&
                seriesTerms.count { labelText.contains(it) } >= minOf(2, seriesTerms.size)
        }
        val labelPath = label?.attr("href")
            ?.substringAfter("/search/label/", "")
            ?.substringBefore("?")
            ?.takeIf { it.isNotBlank() }
        val encodedSeries = URLEncoder.encode(series, "UTF-8").replace("+", "%20")
        val feedUrl = if (labelPath != null) {
            "$mainUrl/feeds/posts/default/-/$labelPath?alt=atom&max-results=100"
        } else {
            "$mainUrl/feeds/posts/default?q=$encodedSeries&alt=atom&max-results=100"
        }

        if (found.size < 2) {
            runCatching {
                val feed = Jsoup.parse(app.get(feedUrl, referer = pageUrl).text, feedUrl, Parser.xmlParser())
                for (entry in feed.select("entry")) {
                    val title = feedPostTitle(entry)
                    val href = entry.selectFirst("link[rel=alternate][href]")?.attr("href")
                        ?: entry.selectFirst("link[href]")?.attr("href")
                        ?: continue
                    add(href, title)
                }
            }
        }

        // Keep the current post even if the theme omits it from its related list.
        add(pageUrl, currentTitle)
        return found.entries.map { it.key to it.value }
            .sortedBy { episodeNumber(it.second) ?: Int.MAX_VALUE }
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = absoluteUrl(url) ?: return null
        val html = app.get(pageUrl, referer = mainUrl).text
        val doc = Jsoup.parse(html, pageUrl)
        val title = cleanTitle(
            doc.selectFirst("h1.post-title, h1.entry-title, h1")?.text().orEmpty()
                .ifBlank { doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty() }
        )
        if (title.isBlank()) return null

        val series = seriesTitle(title).ifBlank { title }
        val poster = absoluteUrl(
            doc.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(), pageUrl
        ) ?: doc.selectFirst(".post-body img, .entry-content img, article img")?.let {
            absoluteUrl(it.attr("data-src").ifBlank { it.attr("src") }, pageUrl)
        }
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(".post-body, .entry-content")?.text()?.take(500)

        val related = relatedEpisodes(doc, pageUrl, series, title)
        val episodes = related.map { (episodeUrl, episodeTitle) ->
            val number = episodeNumber(episodeTitle) ?: episodeNumber(episodeUrl)
            newEpisode(episodeUrl) {
                name = number?.let { "Episode $it" } ?: episodeTitle
                episode = number
                season = 1
                posterUrl = poster
            }
        }
        val isEpisode = episodeNumber(title) != null
        return if (isEpisode || episodes.size > 1) {
            newAnimeLoadResponse(series, pageUrl, TvType.Anime) {
                posterUrl = poster
                this.plot = plot
                addEpisodes(DubStatus.Subbed, episodes)
            }
        } else {
            newMovieLoadResponse(series, pageUrl, TvType.AnimeMovie, pageUrl) {
                posterUrl = poster
                this.plot = plot
            }
        }
    }

    private fun decodeBase64(value: String): String? {
        val compact = value.trim().replace('-', '+').replace('_', '/')
        if (compact.length < 16 || !compact.matches(Regex("[A-Za-z0-9+/=]+"))) return null
        return runCatching {
            String(Base64.decode(compact, Base64.DEFAULT), Charsets.UTF_8)
                .takeIf { it.isNotBlank() && it != value }
        }.getOrNull()
    }

    private fun extractFrameUrls(raw: String, base: String): List<String> {
        val html = decodeBase64(raw) ?: raw
        val doc = Jsoup.parse(html, base)
        val urls = linkedSetOf<String>()

        // Some Blogger player buttons keep the Rumble embed URL in JavaScript
        // rather than a literal iframe attribute. Recover only Rumble embed URLs.
        val normalizedHtml = html.replace("\\\\/", "/").replace("\\u002F", "/")
        Regex("""https?://[^\\s"'<>]*rumble\\.com/embed/(v[a-z0-9]+)""", RegexOption.IGNORE_CASE)
            .findAll(normalizedHtml).forEach { match ->
                val id = match.groupValues.getOrNull(1).orEmpty()
                if (id.isNotBlank()) urls.add("https://rumble.com/embed/$id")
            }

        for (element in doc.select(
            "iframe[src], iframe[data-src], iframe[data-lazy-src], video[src], " +
                "video source[src], source[src], a[href]"
        )) {
            val candidate = listOf("src", "data-src", "data-lazy-src", "href")
                .firstNotNullOfOrNull { key ->
                    element.attr(key).trim().takeIf { it.isNotBlank() }
                } ?: continue
            absoluteUrl(candidate, base)?.let { urls.add(it) }
        }

        val direct = raw.trim()
        if (direct.startsWith("http://") || direct.startsWith("https://") || direct.startsWith("//")) {
            absoluteUrl(direct, base)?.let { urls.add(it) }
        }
        return urls.toList()
    }

    private fun isEnglishOrMulti(label: String): Boolean {
        val value = label.lowercase()
        return value.contains("english") || value.contains("eng sub") ||
            value.contains("multi sub") || value.contains("multi-sub")
    }

    // Rumble is not consistently handled by CloudStream's generic iframe extractor.
    // Resolve the public embed through Rumble's own embedJS endpoint and expose its
    // advertised HLS variants directly, as done in the working ChineseAnime provider.
    private suspend fun loadRumbleLinks(candidate: String, callback: (ExtractorLink) -> Unit): Boolean {
        val embedId = Regex(
            """rumble\\.com/embed/(v[a-z0-9]+)""",
            RegexOption.IGNORE_CASE
        ).find(candidate)?.groupValues?.getOrNull(1) ?: return false
        val embedUrl = "https://rumble.com/embedJS/u3/?request=video&ver=2&v=" +
            URLEncoder.encode(embedId, "UTF-8")
        val response = runCatching {
            app.get(embedUrl, referer = "https://rumble.com/").text.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() && it != "false" && !it.startsWith("<") }
            ?: return false
        val root = runCatching { JSONObject(response) }.getOrNull() ?: return false
        val streams = linkedMapOf<String, String>()
        val variants = root.optJSONObject("ua")?.optJSONObject("hls")
        if (variants != null) {
            val keys = variants.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val stream = variants.optJSONObject(key)?.optString("url").orEmpty()
                if (stream.startsWith("https://") || stream.startsWith("http://")) {
                    streams.putIfAbsent(key.ifBlank { "Rumble" }, stream)
                }
            }
        }
        val fallback = root.optJSONObject("u")?.optJSONObject("hls")?.optString("url").orEmpty()
        if (fallback.startsWith("https://") || fallback.startsWith("http://")) {
            streams.putIfAbsent("Rumble", fallback)
        }
        var emitted = false
        for ((label, stream) in streams) {
            callback(newExtractorLink(name, "Rumble $label", stream) {
                type = ExtractorLinkType.M3U8
                referer = "https://rumble.com/"
                quality = Qualities.Unknown.value
            })
            emitted = true
        }
        return emitted
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = absoluteUrl(data) ?: return false
        val doc = app.get(pageUrl, referer = mainUrl).document
        val candidates = linkedSetOf<String>()

        // DonghuaZone's Blogger player presents separate Multi Sub, Indo Sub and
        // English Sub controls. Collect only English/Multi choices, preserving
        // each actual embed and leaving stream resolution to CloudStream extractors.
        val optionElements = doc.select(
            ".mobius option, select option, .player-tabs a, .player-tabs button, " +
                ".player-options a, .player-options button, .server-tabs a, .server-tabs button, " +
                ".post-body button, .post-body a[onclick], .entry-content button, " +
                "button, a[onclick], [role=tab]"
        )
        var foundLanguageChoices = false
        for (option in optionElements) {
            val label = option.text().ifBlank {
                option.attr("title").ifBlank { option.attr("aria-label") }
            }.trim()
            if (!isEnglishOrMulti(label)) continue
            foundLanguageChoices = true

            val payloads = listOf(
                "value", "data-src", "data-url", "data-embed", "data-player",
                "data-content", "data-id", "data-target", "data-bs-target", "aria-controls", "href", "onclick"
            ).map { option.attr(it).trim() }.filter { it.isNotBlank() }

            for (payload in payloads) {
                extractFrameUrls(payload, pageUrl).forEach { candidates.add(it) }
            }
        }

        // Some versions store the chosen English/Multi player in a named tab panel.
        if (foundLanguageChoices) {
            for (panel in doc.select(
                "[id*=english i], [class*=english i], [id*=eng i], [class*=eng i], " +
                "[id*=multi i], [class*=multi i]"
            )) {
                panel.select("iframe[src], iframe[data-src], video[src], source[src]").forEach { frame ->
                    val raw = frame.attr("src").ifBlank { frame.attr("data-src") }
                        .ifBlank { frame.attr("data-lazy-src") }
                    absoluteUrl(raw, pageUrl)?.let { candidates.add(it) }
                }
            }
        }

        // If the theme has no language switcher markup, use the visible player
        // embed as the site's default, rather than scanning unrelated page scripts.
        if (!foundLanguageChoices) {
            doc.select(
                "#player iframe[src], #player iframe[data-src], .player iframe[src], " +
                    ".player iframe[data-src], .post-body iframe[src], .post-body iframe[data-src], " +
                    ".entry-content iframe[src], .entry-content iframe[data-src]"
            ).forEach { frame ->
                val raw = frame.attr("src").ifBlank { frame.attr("data-src") }
                absoluteUrl(raw, pageUrl)?.let { candidates.add(it) }
            }
        }

        doc.select(".post-body video[src], .post-body video source[src], track[src], track[data-src]")
            .forEach { element ->
                val raw = element.attr("src").ifBlank { element.attr("data-src") }
                val subtitleUrl = absoluteUrl(raw, pageUrl) ?: return@forEach
                if (element.tagName() == "track") {
                    subtitleCallback(
                        SubtitleFile(
                            element.attr("label").ifBlank { element.attr("srclang").ifBlank { "Subtitle" } },
                            subtitleUrl
                        )
                    )
                } else {
                    val type = if (subtitleUrl.contains(".m3u8", true)) {
                        ExtractorLinkType.M3U8
                    } else {
                        ExtractorLinkType.VIDEO
                    }
                    callback(newExtractorLink(name, "DonghuaZone", subtitleUrl, type) {
                        referer = pageUrl
                    })
                }
            }

        var found = false
        for (embed in candidates) {
            try {
                val lower = embed.lowercase()
                val directType = when {
                    Regex("""\.m3u8(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.M3U8
                    Regex("""\.(?:mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.VIDEO
                    else -> null
                }
                if (directType != null) {
                    callback(newExtractorLink(name, "DonghuaZone", embed, directType) {
                        referer = pageUrl
                    })
                    found = true
                } else if (embed.contains("rumble.com/embed/", true)) {
                    if (loadRumbleLinks(embed, callback)) found = true
                } else if (loadExtractor(embed, referer = pageUrl, subtitleCallback, callback)) {
                    found = true
                }
            } catch (_: Exception) {
                // A failed mirror should not suppress the other advertised choices.
            }
        }
        return found
    }
}
