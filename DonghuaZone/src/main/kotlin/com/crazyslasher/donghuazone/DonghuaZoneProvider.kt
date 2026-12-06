package com.crazyslasher.donghuazone

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URL
import java.net.URLEncoder
import java.net.URLDecoder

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

    private val postPath = Regex(""".*/20\d{2}/\d{2}/[^/?#]+\.html(?:[?#].*)?$""", RegexOption.IGNORE_CASE)

    private fun absoluteUrl(raw: String, base: String = mainUrl): String? {
        val value = raw.trim()
        if (value.isBlank() || value.startsWith("javascript:", true) ||
            value.startsWith("data:", true) || value.startsWith("#")) return null
        return runCatching { URL(URL(base), value).toString() }.getOrNull()
    }

    private fun Element.imageUrl(base: String): String? {
        val image = select("img").firstOrNull() ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "data-original-src", "src", "srcset")
            .firstNotNullOfOrNull { key ->
                image.attr(key).substringBefore(",").substringBefore(" ")
                    .takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return absoluteUrl(raw, base)
    }

    private fun feedImage(entry: Element, base: String): String? {
        val content = entry.selectFirst("content")?.text().orEmpty()
        val image = Jsoup.parse(content, base).selectFirst("img")
        val raw = listOf("data-src", "data-original", "src")
            .firstNotNullOfOrNull { key -> image?.attr(key)?.takeIf { it.isNotBlank() } }
            ?: entry.getElementsByTag("media:thumbnail").firstOrNull()?.attr("url")
            ?: return null
        return absoluteUrl(raw, base)
    }

    private fun cleanTitle(value: String): String =
        value.replace(Regex("\\s+"), " ")
            .replace(Regex("(?i)\\s*[-|]\\s*Donghua Zone.*$"), "")
            .trim()

    private fun postNumber(value: String): Double? =
        Regex("""(?i)(?:episode|eps?\.?|ep\.?)[\s.:-]*0*(\d+(?:\.\d+)?)""")
            .find(value)?.groupValues?.getOrNull(1)?.toDoubleOrNull()

    private fun Element.postTitle(): String {
        // Blogger themes frequently make the entire episode card an image link.
        // In that case anchor.text() is empty and the episode name lives in the
        // neighbouring card heading or image alt attribute.
        val heading = parents().take(6)
            .firstOrNull { it.select("h2, h3, h4, .post-title, .entry-title").isNotEmpty() }
            ?.select("h2, h3, h4, .post-title, .entry-title")?.firstOrNull()?.text().orEmpty()
        val imageAlt = selectFirst("img")?.attr("alt").orEmpty()
        val ownText = listOf(
            attr("title"), attr("aria-label"), imageAlt, text()
        ).firstOrNull { it.isNotBlank() }.orEmpty()
        val combined = if (heading.isNotBlank() &&
            !ownText.contains(heading, ignoreCase = true)) "$heading $ownText" else ownText
        return cleanTitle(combined.ifBlank { heading })
    }

    private fun normalizeSeries(value: String): String =
        cleanTitle(value).lowercase()
            .replace("’", "").replace("'", "")
            .replace(Regex("\\bheavens?\\b"), "heaven")
            .replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun postLinks(doc: org.jsoup.nodes.Document): List<Element> {
        val found = linkedMapOf<String, Element>()
        for (anchor in doc.select("a[href]")) {
            val href = anchor.absUrl("href").ifBlank { continue }
            if (!postPath.matches(href)) continue
            if (!href.contains("donghuazone.com", true)) continue
            found[href.substringBefore("#")] = anchor
        }
        return found.values.toList()
    }

    private suspend fun relatedEpisodeLinks(
        doc: org.jsoup.nodes.Document,
        pageUrl: String,
        seriesTitle: String
    ): List<Element> {
        val normalizedSeries = normalizeSeries(seriesTitle)
        val seriesTerms = normalizedSeries.split(" ").filter { it.length > 2 }
        val seriesSlug = normalizedSeries.replace(" ", "-")
        val found = linkedMapOf<String, Element>()

        fun addIfEpisode(anchor: Element) {
            val href = absoluteUrl(anchor.attr("href"), pageUrl)?.substringBefore("#") ?: return
            if (!postPath.matches(href) || !href.contains("donghuazone.com", true)) return

            val titleText = anchor.postTitle()
            val combined = "$titleText $href"
            val number = postNumber(combined) ?: return
            val normalizedTitle = normalizeSeries(titleText)
            val slug = normalizeSeries(href.substringAfterLast('/').substringBefore(".html"))
                .replace(" ", "-")
            val sameSeries = normalizedTitle.contains(normalizedSeries) ||
                slug.contains(seriesSlug) ||
                seriesTerms.count { normalizedTitle.contains(it) || slug.contains(it) } >= minOf(2, seriesTerms.size)
            if (sameSeries) {
                if (anchor.text().isBlank() && titleText.isNotBlank()) anchor.text(titleText)
                found[href] = anchor
            }
        }

        // First use episode links already embedded in the post. DonghuaZone
        // publishes an "Episode Lainnya" / series list on many episode pages.
        val roots = doc.select(
            ".post-body, .entry-content, article, .episode-list, .episodes, " +
                ".comments, #comments, .comment-content, .comment-body, #Blog1"
        )
        val embedded = (roots.flatMap { it.select("a[href]") } + doc.select("a[href]"))
            .distinctBy { absoluteUrl(it.attr("href"), pageUrl).orEmpty() }
        embedded.forEach(::addIfEpisode)

        // If the page supplied a useful episode list, avoid extra requests.
        // Otherwise ask Blogger for the matching label once.
        if (found.size < 2) {
            val labelAnchor = doc.select("a[href*=/search/label/]").firstOrNull { anchor ->
                val label = normalizeSeries(anchor.text() + " " + anchor.attr("href"))
                seriesTerms.count { label.contains(it) } >= minOf(2, seriesTerms.size)
            }
            val encodedLabel = URLEncoder.encode(seriesTitle, "UTF-8").replace("+", "%20")
            val labelPath = labelAnchor?.attr("href")
                ?.substringAfter("/search/label/", "")
                ?.substringBefore("?")
                ?.takeIf { it.isNotBlank() }
            val labelFeed = "$mainUrl/feeds/posts/default/-/${labelPath ?: encodedLabel}?alt=atom&max-results=50"
            try {
                val feedHtml = app.get(labelFeed, referer = pageUrl).text
                val feedDoc = Jsoup.parse(feedHtml, labelFeed, org.jsoup.parser.Parser.xmlParser())
                for (entry in feedDoc.select("entry")) {
                    val title = entry.selectFirst("title")?.text().orEmpty()
                    val href = entry.selectFirst("link[rel=alternate][href]")?.attr("href")
                        ?: entry.selectFirst("link[href]")?.attr("href")
                        ?: continue
                    val feedAnchor = org.jsoup.nodes.Element("a").attr("href", href).text(title)
                    feedImage(entry, labelFeed)?.let { feedAnchor.appendElement("img").attr("src", it) }
                    addIfEpisode(feedAnchor)
                }
            } catch (_: Exception) {
                // Keep embedded links already discovered.
            }
        }

        // One bounded HTML label-page fallback; do not crawl twenty pages.
        if (found.size < 2) {
            val labelAnchor = doc.select("a[href*=/search/label/]").firstOrNull { anchor ->
                val label = normalizeSeries(anchor.text() + " " + anchor.attr("href"))
                seriesTerms.count { label.contains(it) } >= minOf(2, seriesTerms.size)
            }
            val encodedLabel = URLEncoder.encode(seriesTitle, "UTF-8").replace("+", "%20")
            val labelPage = labelAnchor?.let { absoluteUrl(it.attr("href"), pageUrl) }
                ?: "$mainUrl/search/label/$encodedLabel"
            try {
                val labelHtml = app.get(labelPage, referer = pageUrl).text
                postLinks(Jsoup.parse(labelHtml, labelPage)).forEach(::addIfEpisode)
            } catch (_: Exception) {
                // Keep any results already discovered.
            }
        }

        // Last resort: one small search feed request instead of a 20-page
        // global Atom crawl, keeping title discovery responsive.
        if (found.size < 2) {
            val query = URLEncoder.encode(seriesTitle, "UTF-8")
            val feedUrl = "$mainUrl/feeds/posts/default?q=$query&alt=atom&max-results=50"
            try {
                val feedHtml = app.get(feedUrl, referer = pageUrl).text
                val feedDoc = Jsoup.parse(feedHtml, feedUrl, org.jsoup.parser.Parser.xmlParser())
                for (entry in feedDoc.select("entry")) {
                    val title = entry.selectFirst("title")?.text().orEmpty()
                    val href = entry.selectFirst("link[rel=alternate][href]")?.attr("href")
                        ?: entry.selectFirst("link[href]")?.attr("href")
                        ?: continue
                    val feedAnchor = org.jsoup.nodes.Element("a").attr("href", href).text(title)
                    feedImage(entry, feedUrl)?.let { feedAnchor.appendElement("img").attr("src", it) }
                    addIfEpisode(feedAnchor)
                }
            } catch (_: Exception) {
                // Keep any results already discovered.
            }
        }

        return found.values.sortedByDescending { postNumber(it.text()) ?: Double.MIN_VALUE }
    }

    // Blogger's Atom feed is a reliable fallback when a theme hides its
    // post cards behind scripts or lazy-loaded markup that Jsoup cannot see.
    private fun parseFeedCards(feedHtml: String, feedUrl: String): List<SearchResponse> {
        val feed = Jsoup.parse(feedHtml, feedUrl, org.jsoup.parser.Parser.xmlParser())
        return feed.select("entry").mapNotNull { entry ->
            val href = entry.selectFirst("link[rel=alternate][href]")?.attr("href")
                ?: entry.selectFirst("link[href]")?.attr("href")
                ?: return@mapNotNull null
            val absolute = absoluteUrl(href, feedUrl)?.substringBefore("#") ?: return@mapNotNull null
            if (!postPath.matches(absolute)) return@mapNotNull null
            val title = cleanTitle(entry.selectFirst("title")?.text().orEmpty())
            if (title.isBlank() || title.length > 180) return@mapNotNull null
            val poster = feedImage(entry, feedUrl)
            newAnimeSearchResponse(title, absolute) {
                posterUrl = poster
                addDubStatus(dubExist = false, subExist = true)
            }
        }.distinctBy { it.url }
    }

    private fun parseCards(html: String, pageUrl: String): List<SearchResponse> {
        val doc = Jsoup.parse(html, pageUrl)
        val results = linkedMapOf<String, SearchResponse>()
        for (anchor in postLinks(doc)) {
            val href = anchor.absUrl("href").substringBefore("#")
            val card = anchor.parents().take(5).firstOrNull {
                it.select("img").isNotEmpty() && it.text().length < 700
            } ?: anchor.parent() ?: anchor
            val title = cleanTitle(
                anchor.postTitle().ifBlank {
                    card.select("h2, h3, h4, .post-title, .entry-title").firstOrNull()?.text().orEmpty()
                }
            )
            if (title.isBlank() || title.length > 180) continue
            val poster = card.imageUrl(pageUrl) ?: anchor.imageUrl(pageUrl)
            results[href] = newAnimeSearchResponse(title, href) {
                posterUrl = poster
                addDubStatus(dubExist = false, subExist = true)
            }
        }
        return results.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val target = if (page <= 1) "$mainUrl/" else "$mainUrl/search?max-results=24"
        val html = app.get(target, referer = mainUrl).text
        var results = parseCards(html, target)
        if (results.isEmpty()) {
            val feedUrl = "$mainUrl/feeds/posts/default?alt=atom&max-results=50"
            results = runCatching {
                parseFeedCards(app.get(feedUrl, referer = mainUrl).text, feedUrl)
            }.getOrDefault(emptyList())
        }
        return newHomePageResponse(request.name, results, hasNext = results.size >= 20 && page < 5)
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val target = "$mainUrl/search?q=$encoded"
        val html = app.get(target, referer = mainUrl).text
        val pageResults = parseCards(html, target)
        if (pageResults.isNotEmpty()) return pageResults

        // Search-index pages can return an empty card shell on Blogger themes.
        // Query the native Atom search feed before reporting no results.
        val feedUrl = "$mainUrl/feeds/posts/default?q=$encoded&alt=atom&max-results=50"
        return runCatching {
            parseFeedCards(app.get(feedUrl, referer = mainUrl).text, feedUrl)
        }.getOrDefault(emptyList())
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = absoluteUrl(url) ?: return null
        val html = app.get(pageUrl, referer = mainUrl).text
        val doc = Jsoup.parse(html, pageUrl)
        val title = cleanTitle(
            doc.select("h1.post-title, h1.entry-title, h1").firstOrNull()?.text()?.trim()
                ?: doc.select("meta[property=og:title]").firstOrNull()?.attr("content")?.trim()
                ?: return null
        )
        if (title.isBlank()) return null

        val metadataPoster: String = doc.select("meta[property=og:image]").firstOrNull()?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.select("meta[name=twitter:image]").firstOrNull()?.attr("content").orEmpty()
        val bodyPoster: String? = doc.select(".post-body img, .entry-content img, article img").firstOrNull()
            ?.let { image -> absoluteUrl(image.attr("data-src").ifBlank { image.attr("src") }, pageUrl) }
        val poster: String? = absoluteUrl(metadataPoster, pageUrl) ?: bodyPoster

        val plot = doc.select("meta[name=description]").firstOrNull()?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.select(".post-body, .entry-content").firstOrNull()?.text()?.take(500)

        val seriesTitle = title.replace(
            Regex("(?i)\\s*(?:episode|eps?\\.?|ep\\.?)\\s*\\d+.*$"), ""
        ).trim().ifBlank { title }

        val related = relatedEpisodeLinks(doc, pageUrl, seriesTitle).toMutableList()
        val currentIsEpisode = postNumber(title) != null
        if (currentIsEpisode && related.none {
                absoluteUrl(it.attr("href"), pageUrl)?.substringBefore("#") == pageUrl.substringBefore("#")
            }) {
            related.add(org.jsoup.nodes.Element("a").attr("href", pageUrl).text(title))
        }

        val episodes = related.distinctBy { absoluteUrl(it.attr("href"), pageUrl)?.substringBefore("#") }
            .mapIndexed { index, anchor ->
                val episodeUrl = absoluteUrl(anchor.attr("href"), pageUrl) ?: pageUrl
                val episodeTitle = cleanTitle(anchor.text()).ifBlank { title }
                val number = postNumber(episodeTitle) ?: postNumber(episodeUrl)
                val episodeNumber = number?.toInt() ?: (index + 1)
                newEpisode(episodeUrl) {
                    name = if (number != null) "Episode $episodeNumber" else episodeTitle
                    episode = episodeNumber
                    season = 1
                    posterUrl = anchor.imageUrl(pageUrl) ?: poster
                }
            }
            .sortedWith(compareByDescending<org.jsoup.nodes.Element> { postNumber(it.text()) ?: Double.MIN_VALUE })

        return newAnimeLoadResponse(seriesTitle, pageUrl, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val requestedUrl = absoluteUrl(data) ?: return false

        suspend fun tryEpisodePage(episodeUrl: String): Boolean {
            val html = app.get(episodeUrl, referer = mainUrl).text
            val doc = Jsoup.parse(html, episodeUrl)

            // Fast path copied from the proven AnimeXin/DonghuaStream player pattern:
            // decode server option payloads first, and avoid scanning every DOM
            // attribute and script when the page already exposes iframe options.
            var quickOptionFound = false
            for (option in doc.select(".mobius option, option[data-index]")) {
                val encoded = option.attr("value").trim()
                if (encoded.isBlank()) continue
                val decoded = runCatching { base64Decode(encoded) }.getOrNull()
                    ?.takeIf { it.isNotBlank() && it != encoded } ?: continue
                val iframeUrl = Jsoup.parse(decoded, episodeUrl)
                    .selectFirst("iframe[src], iframe[data-src]")?.let { frame ->
                        frame.attr("src").ifBlank { frame.attr("data-src") }
                    }?.let { absoluteUrl(it, episodeUrl) } ?: continue
                try {
                    if (loadExtractor(iframeUrl, referer = episodeUrl, subtitleCallback, callback)) {
                        quickOptionFound = true
                    }
                } catch (_: Exception) {
                    // Try the other advertised server options.
                }
            }
            if (quickOptionFound) return true

            val candidates = linkedSetOf<String>()

            val selectors = listOf(
                "iframe[src]", "iframe[data-src]", "iframe[data-lazy-src]",
                "video[src]", "video source[src]", "video source[data-src]",
                "source[src]", "source[data-src]", "[data-embed]", "[data-player-url]",
                "[data-video]", "[data-video-url]", "[data-link]", "[data-href]",
                ".player [data-src]", "#player [data-src]", ".video-player [data-src]",
                ".server-list [data-src]", ".player-option[data-src]"
            )
            for (element in doc.select(selectors.joinToString(","))) {
                for (attribute in listOf(
                    "src", "data-src", "data-lazy-src", "data-embed", "data-player-url",
                    "data-video", "data-video-url", "data-link", "data-href", "data-url"
                )) {
                    val resolved = absoluteUrl(element.attr(attribute), episodeUrl) ?: continue
                    if (resolved != episodeUrl) candidates.add(resolved)
                }
            }

            // Some Blogger themes store the active server URL on a tab/button rather
            // than in an iframe until the viewer clicks it.
            for (element in doc.select("*")) {
                for (attribute in element.attributes()) {
                    val key = attribute.key.lowercase()
                    if (listOf("src", "url", "embed", "video", "player", "link", "iframe")
                            .none { key.contains(it) }) continue
                    val raw = attribute.value
                    if (!raw.contains("http", true) && !raw.startsWith("//")) continue
                    val resolved = absoluteUrl(raw, episodeUrl) ?: continue
                    if (resolved != episodeUrl) candidates.add(resolved)
                }
            }

            // Read player configuration embedded in inline scripts and button
            // handlers. Some Blogger themes only reveal the selected server after
            // JavaScript decodes an encoded payload or assigns an iframe on click.
            val urlPattern = Regex("""(?i)(?:https?:)?//[^"'\s<>\\]+""")
            val payloads = mutableListOf<String>()
            fun collectUrls(rawValue: String) {
                val normalized = rawValue
                    .replace("\\/", "/")
                    .replace("\\u0026", "&")
                    .replace("&amp;", "&")
                val decodedUrl = runCatching { URLDecoder.decode(normalized, "UTF-8") }.getOrDefault(normalized)
                for (candidate in listOf(normalized, decodedUrl)) {
                    for (match in urlPattern.findAll(candidate)) {
                        val resolved = absoluteUrl(match.value, episodeUrl) ?: continue
                        val host = runCatching { URL(resolved).host.lowercase() }.getOrNull().orEmpty()
                        if (host.isBlank() || host.contains("donghuazone.com") ||
                            host.contains("facebook.com") || host.contains("whatsapp.com") ||
                            host.contains("telegram.me") || host.contains("google-analytics") ||
                            host.contains("doubleclick")) continue
                        if (resolved.substringBefore("?").matches(Regex("(?i).+\\.(png|jpe?g|gif|webp|svg|css|js)$"))) continue
                        candidates.add(resolved)
                    }
                }
                val encodedPattern = Regex("""(?i)(?:atob\s*\(\s*|base64(?:_decode)?\s*\(\s*|data-encoded\s*=\s*["'])["']?([A-Za-z0-9+/=_-]{24,})""")
                encodedPattern.findAll(rawValue).forEach { payloads.add(it.groupValues[1]) }
            }

            for (script in doc.select("script")) {
                val source = script.data().ifBlank { script.html() }
                if (!Regex("(?i)(player|video|embed|episode|server|source|iframe)").containsMatchIn(source)) continue
                collectUrls(source)
            }
            for (element in doc.select("*")) {
                for (attribute in element.attributes()) {
                    val key = attribute.key.lowercase()
                    if (key.contains("click") || key.contains("player") || key.contains("video") ||
                        key.contains("embed") || key.contains("server") || key.contains("url") ||
                        key.contains("data-encoded")) {
                        collectUrls(attribute.value)
                    }
                }
            }

            // Decode Base64 payloads referenced by JavaScript server buttons,
            // then inspect the decoded HTML/JSON for iframe and stream URLs.
            val broadBase64 = Regex("""(?<![A-Za-z0-9+/])([A-Za-z0-9+/]{40,}={0,2})(?![A-Za-z0-9+/])""")
            for (script in doc.select("script")) {
                val source = script.data().ifBlank { script.html() }
                broadBase64.findAll(source).forEach { payloads.add(it.groupValues[1]) }
            }
            for (payload in payloads.distinct()) {
                val decoded = runCatching { base64Decode(payload) }.getOrNull()
                    ?.takeIf { it.isNotBlank() && it != payload } ?: continue
                val decodedDoc = Jsoup.parse(decoded, episodeUrl)
                for (frame in decodedDoc.select("iframe[src], iframe[data-src], video[src], source[src], a[href]")) {
                    val raw = listOf("src", "data-src", "href")
                        .firstNotNullOfOrNull { key -> frame.attr(key).takeIf { it.isNotBlank() } }
                        ?: continue
                    absoluteUrl(raw, episodeUrl)?.let(candidates::add)
                }
                collectUrls(decoded)
            }

            // AnimeXin and DonghuaStream providers use this same player pattern:
            // each server option stores an encoded iframe fragment rather than a
            // readable URL. Decode the payload before generic URL extraction.
            for (option in doc.select(".mobius option, option[data-index], select option[value]")) {
                val encoded = option.attr("value").trim()
                if (encoded.isBlank()) continue
                val decoded = runCatching { base64Decode(encoded) }.getOrNull()
                    ?.takeIf { it.isNotBlank() && it != encoded } ?: continue
                val decodedDoc = Jsoup.parse(decoded, episodeUrl)
                for (frame in decodedDoc.select("iframe[src], iframe[data-src], video[src], source[src], a[href]")) {
                    val raw = listOf("src", "data-src", "href")
                        .firstNotNullOfOrNull { key -> frame.attr(key).takeIf { it.isNotBlank() } }
                        ?: continue
                    val resolved = absoluteUrl(raw, episodeUrl) ?: continue
                    if (resolved != episodeUrl) candidates.add(resolved)
                }
                val rawUrl = decoded.trim().takeIf {
                    it.startsWith("https://", true) || it.startsWith("http://", true) || it.startsWith("//")
                }
                rawUrl?.let { absoluteUrl(it, episodeUrl) }?.let(candidates::add)
            }

            for (anchor in doc.select(
                ".player a[href], #player a[href], .video-player a[href], .server-list a[href], " +
                    ".post-body a[href], .entry-content a[href]"
            )) {
                val label = anchor.text().trim()
                val raw = anchor.absUrl("href")
                if (raw.isBlank() || label.contains("download", true)) continue
                val host = runCatching { URL(raw).host }.getOrNull().orEmpty()
                if (host.isNotBlank() && !host.contains("donghuazone.com", true)) {
                    candidates.add(raw)
                }
            }

            for (track in doc.select("track[src], track[data-src]")) {
                val raw = track.attr("src").ifBlank { track.attr("data-src") }
                val subtitleUrl = absoluteUrl(raw, episodeUrl) ?: continue
                val label = track.attr("label").ifBlank {
                    track.attr("srclang").ifBlank { "Subtitle" }
                }
                subtitleCallback(SubtitleFile(label, subtitleUrl))
            }

            var foundLink = false
            for (embed in candidates) {
                try {
                    val lower = embed.lowercase()
                    val directType = when {
                        Regex("""\.m3u8(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.M3U8
                        Regex("""\.(?:mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.VIDEO
                        Regex("""\.mpd(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.DASH
                        else -> null
                    }
                    if (directType != null) {
                        callback(newExtractorLink(source = name, name = "DonghuaZone", url = embed, type = directType) {
                            referer = episodeUrl
                        })
                        foundLink = true
                    } else if (loadExtractor(embed, referer = episodeUrl, subtitleCallback, callback)) {
                        foundLink = true
                    }
                } catch (_: Exception) {
                    // Continue to the next advertised server if one mirror is blocked.
                }
            }
            return foundLink
        }

        if (tryEpisodePage(requestedUrl)) return true

        // The CloudStream provider test can hand loadLinks the series result directly.
        // A series page has no video itself; resolve its episode posts and test those.
        val seriesHtml = app.get(requestedUrl, referer = mainUrl).text
        val seriesDoc = Jsoup.parse(seriesHtml, requestedUrl)
        val title = cleanTitle(
            seriesDoc.select("h1.post-title, h1.entry-title, h1").firstOrNull()?.text().orEmpty()
        )
        if (title.isBlank() || postNumber(title) != null) return false

        val episodes = relatedEpisodeLinks(seriesDoc, requestedUrl, title)
        for (episode in episodes.take(30)) {
            val episodeUrl = absoluteUrl(episode.attr("href"), requestedUrl) ?: continue
            if (episodeUrl != requestedUrl && tryEpisodePage(episodeUrl)) return true
        }
        return false
    }
}
