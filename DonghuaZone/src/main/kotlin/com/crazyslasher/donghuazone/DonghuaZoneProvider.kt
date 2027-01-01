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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DonghuaZoneProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
 ) != null

    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null

    override var mainUrl = "https://www.donghuazone.com"
    private val homeHtmlMutex = Mutex()
    @Volatile private var cachedHomeHtml: Pair<Long, String>? = null

    private suspend fun getCachedHomeHtml(): String = homeHtmlMutex.withLock {
        val cached = cachedHomeHtml
        if (cached != null && System.currentTimeMillis() - cached.first < 15_000L) return@withLock cached.second
        val html = app.get("$mainUrl/", referer = mainUrl, timeout = 15).text
        cachedHomeHtml = System.currentTimeMillis() to html
        html
    }
    override var name = "DonghuaZone"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    // Homepage sections share one cached page; the Atom feed remains its own request.
    override var sequentialMainPage = false
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA, TvType.Movie)

    override val mainPage = listOf(
        MainPageData("Latest Episodes", "latest", false),
        MainPageData("Movies", "movies", false),
        MainPageData("Latest Blog", "latest-blog", false),
        MainPageData("Popular Donghua", "popular", false),
        MainPageData("Donghua List", "catalogue", false)
    )

    private val postPath = Regex("""/20\d{2}/\d{1,2}/[^/?#]+\.html$""", RegexOption.IGNORE_CASE)

    private fun absoluteUrl(raw: String, base: String = mainUrl): String? {
        val value = raw.trim().replace("&amp;", "&")
        if (value.isBlank() || value.startsWith("javascript:", true) ||
            value.startsWith("data:", true) || value.startsWith("#")) return null
        return runCatching { URI(base).resolve(value).toString() }.getOrNull()
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun cleanSubtitleLabel(raw: String): String = raw
        .replace(Regex("(?i)\\benglish\\s+(?:subtitles?|subs?)\\b"), "English")
        .replace(Regex("\\s+"), " ").trim()
        .ifBlank { "English" }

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
        val image = select("img").firstOrNull { !it.isCommunityElement() } ?: return null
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
            if (anchor.isCommunityElement()) continue
            val href = postUrl(anchor.attr("href"), pageUrl) ?: continue
            val card = anchor.parents().take(5).firstOrNull {
                it.select("img").isNotEmpty() && it.text().length < 900
            } ?: anchor.parent() ?: anchor
            val title = seriesTitle(anchor.cardTitle().ifBlank {
                card.selectFirst("h2, h3, h4, .post-title, .entry-title")?.text().orEmpty()
            }.ifBlank {
                card.selectFirst("img")?.attr("alt").orEmpty()
            })
            if (title.isBlank() || title.length > 180) continue
            results.putIfAbsent(normalize(title), newAnimeSearchResponse(title, href) {
                posterUrl = anchor.posterUrl(pageUrl) ?: card.posterUrl(pageUrl)
                addDubStatus(dubExist = false, subExist = true)
            })
        }
        return results.values.toList()
    }


    /**
     * Parse only cards belonging to a named source-site homepage section.
     * This keeps Movies, Latest Blog and Popular Donghua separate from the
     * episode feed instead of flattening the entire Blogger homepage into one row.
     */
    private fun parseHomepageSection(
        html: String,
        pageUrl: String,
        headingText: String,
        moviesOnly: Boolean = false
    ): List<SearchResponse> {
        if (html.isBlank()) return emptyList()
        val doc = Jsoup.parse(html, pageUrl)
        val heading = doc.select("h1,h2,h3,h4").firstOrNull {
            normalize(it.text()) == normalize(headingText) ||
                normalize(it.text()).contains(normalize(headingText))
        } ?: return emptyList()

        var node: Element? = heading
        var section: Element? = null
        repeat(7) {
            node = node?.parent()
            if (section == null && node != null &&
                node!!.select("a[href] img").size >= 2
            ) section = node
        }
        val container = section ?: heading.parent() ?: return emptyList()
        val results = linkedMapOf<String, SearchResponse>()
        for (anchor in container.select("a[href]")) {
            if (anchor.isCommunityElement()) continue
            val href = postUrl(anchor.attr("href"), pageUrl) ?: continue
            val card = anchor.parents().take(5).firstOrNull {
                it.select("img").isNotEmpty() && it.text().length < 900
            } ?: anchor.parent() ?: anchor
            val title = cleanTitle(anchor.cardTitle().ifBlank {
                card.selectFirst("h2,h3,h4,.post-title,.entry-title")?.text().orEmpty()
            }.ifBlank { card.selectFirst("img")?.attr("alt").orEmpty() })
            if (title.isBlank() || title.length > 180) continue
            val type = if (moviesOnly) TvType.AnimeMovie else TvType.Anime
            results.putIfAbsent(normalize(title), newAnimeSearchResponse(title, href, type) {
                posterUrl = anchor.posterUrl(pageUrl) ?: card.posterUrl(pageUrl)
                addDubStatus(dubExist = false, subExist = true)
            })
        }
        return results.values.toList()
    }

    private fun parseFeed(html: String, feedUrl: String, episodesOnly: Boolean = false): List<SearchResponse> {
        val feed = Jsoup.parse(html, feedUrl, Parser.xmlParser())
        val results = linkedMapOf<String, SearchResponse>()
        for (entry in feed.select("entry")) {
            val href = entry.selectFirst("link[rel=alternate][href]")?.attr("href")
                ?: entry.selectFirst("link[href]")?.attr("href")
                ?: continue
            val url = postUrl(href, feedUrl) ?: continue
            val rawTitle = cleanTitle(entry.selectFirst("title")?.text().orEmpty())
            if (episodesOnly && episodeNumber(rawTitle) == null) continue
            val title = seriesTitle(rawTitle)
            if (title.isBlank() || title.length > 180) continue
            val key = normalize(title)
            if (key.isBlank() || results.containsKey(key)) continue
            val imageHtml = entry.selectFirst("content")?.text().orEmpty()
            val image = Jsoup.parse(imageHtml, feedUrl).selectFirst("img")
            val poster = image?.let {
                absoluteUrl(it.attr("data-src").ifBlank { it.attr("src") }, feedUrl)
            } ?: entry.selectFirst("media\\:thumbnail")?.attr("url")?.let {
                absoluteUrl(it, feedUrl)
            }
            results[key] = newAnimeSearchResponse(title, url) {
                posterUrl = poster
                addDubStatus(dubExist = false, subExist = true)
            }
        }
        return results.values.toList()
    }

    private suspend fun searchFeed(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val feedUrl = "$mainUrl/feeds/posts/default?q=$encoded&alt=atom&max-results=50"
        return com.crazyslasher.common.cancellableRunCatching { parseFeed(app.get(feedUrl, referer = mainUrl).text, feedUrl) }
            .getOrDefault(emptyList())
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // The latest episode archive remains Atom-paginated. Other rows are
        // taken from their own named homepage sections so movies/blog/popular
        // cards cannot leak into the episode archive.
        if (request.data != "latest" && page > 1) {
            return newHomePageResponse(request.name, emptyList(), hasNext = false)
        }

        if (request.data != "latest") {
            val homeUrl = "$mainUrl/"
            val homeHtml = com.crazyslasher.common.cancellableRunCatching {
                getCachedHomeHtml()
            }.getOrDefault("")
            val results = when (request.data) {
                "movies" -> parseHomepageSection(homeHtml, homeUrl, "Movie", moviesOnly = true)
                "latest-blog" -> parseHomepageSection(homeHtml, homeUrl, "Latest Blog")
                "popular" -> parseHomepageSection(homeHtml, homeUrl, "Popular Donghua")
                "catalogue" -> {
                    val catalogueUrl = "$mainUrl/p/donghua-list.html"
                    val catalogueHtml = com.crazyslasher.common.cancellableRunCatching {
                        app.get(catalogueUrl, referer = homeUrl, timeout = 20).text
                    }.getOrDefault("")
                    parseCards(catalogueHtml, catalogueUrl)
                }
                else -> emptyList()
            }
            return newHomePageResponse(request.name, results, hasNext = false)
        }

        val pageSize = 50
        val startIndex = ((page - 1).coerceAtLeast(0) * pageSize) + 1
        val feedUrl = "$mainUrl/feeds/posts/default?alt=atom&orderby=published&max-results=$pageSize&start-index=$startIndex"
        val feedHtml = com.crazyslasher.common.cancellableRunCatching {
            app.get(feedUrl, referer = mainUrl).text
        }.getOrDefault("")
        val feedDocument = Jsoup.parse(feedHtml, feedUrl, Parser.xmlParser())
        val feedResults = if (feedHtml.isNotBlank()) {
            parseFeed(feedHtml, feedUrl, episodesOnly = true)
        } else emptyList()

        val results = if (page <= 1 && feedResults.isEmpty()) {
            val homeUrl = "$mainUrl/"
            parseCards(app.get(homeUrl, referer = mainUrl).text, homeUrl)
        } else {
            feedResults
        }
        val totalResults = feedDocument.getElementsByTag("openSearch:totalResults")
            .firstOrNull()?.text()?.toIntOrNull()
        val rawEntryCount = feedDocument.select("entry").size
        val hasNext = totalResults?.let { startIndex - 1 + rawEntryCount < it }
            ?: (rawEntryCount >= pageSize)
        return newHomePageResponse(request.name, results, hasNext = hasNext)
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
        )).replace(Regex("""(?i)\s+(?:donghua|anime)\s*$"""), "").trim()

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
                ".related-posts, .blog-pager, #Blog1"
        )
        val anchors = (roots.flatMap { it.select("a[href]") } + doc.select("a[href]"))
            .distinctBy { absoluteUrl(it.attr("href"), pageUrl).orEmpty() }
        for (anchor in anchors) if (!anchor.isCommunityElement()) add(anchor.attr("href"), anchor.cardTitle())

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

        // The related-post panel is only a short window (often the latest few
        // episodes), so it is never sufficient as the complete episode catalogue.
        // Merge the Blogger Atom feed on every load and page through older entries.
        // This is what lets long-running donghua expose episode 1 as well as latest.
         suspend fun fetchFeedPage(startIndex: Int): List<Pair<String, String>> {
            val pageFeedUrl = feedUrl.substringBefore("&max-results=") +
                "&max-results=100&start-index=$startIndex"
            return com.crazyslasher.common.cancellableRunCatching {
                val feedText = app.get(pageFeedUrl, referer = pageUrl).text
                val feed = Jsoup.parse(feedText, pageFeedUrl, Parser.xmlParser())
                feed.select("entry").mapNotNull { entry ->
                    val title = feedPostTitle(entry)
                    val href = entry.selectFirst("link[rel=alternate][href]")?.attr("href")
                        ?: entry.selectFirst("link[href]")?.attr("href")
                        ?: return@mapNotNull null
                    href to title
                }
            }.getOrDefault(emptyList())
        }

        // Keep complete coverage while fetching older pages in small bounded batches.
        val firstPage = fetchFeedPage(1)
        firstPage.forEach { (href, title) -> add(href, title) }
        if (firstPage.size == 100) {
            var nextStart = 101
            while (nextStart <= 2001) {
                val starts = (nextStart..minOf(nextStart + 200, 2001) step 100).toList()
                val pages = coroutineScope {
                    starts.map { start -> async { fetchFeedPage(start) } }.awaitAll()
                }
                var finished = false
                for (pageEntries in pages) {
                    if (pageEntries.isEmpty()) {
                        finished = true
                        break
                    }
                    pageEntries.forEach { (href, title) -> add(href, title) }
                    if (pageEntries.size < 100) {
                        finished = true
                        break
                    }
                }
                if (finished) break
                nextStart += starts.size * 100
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
                name = number?.let { "Episode $it" } ?: "Episode"
                episode = number
                season = 1
            }
        }
        val isEpisode = episodeNumber(title) != null || episodeNumber(pageUrl) != null
        val declaredMovie = Regex("(?i)\\bMovie\\b").containsMatchIn(
            doc.select(".type, .anime-type, .typez, .post-meta, .info").text()
        ) || pageUrl.contains("/movie/", true)
        return if (isEpisode || episodes.isNotEmpty() || !declaredMovie) {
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

        for (element in doc.select(
            "iframe[src], iframe[data-src], iframe[data-lazy-src], iframe[data-embed], iframe[data-player], video[src], " +
                "video source[src], source[src], a[href]"
        )) {
            val candidate = listOf("src", "data-src", "data-lazy-src", "data-embed", "data-player", "href")
                .firstNotNullOfOrNull { key ->
                    element.attr(key).trim().takeIf { it.isNotBlank() }
                } ?: continue
            absoluteUrl(candidate, base)?.let { urls.add(it) }
        }

        // Blogger controls sometimes keep the player URL inside onclick JavaScript.
        // Normalize escaped slashes and read URLs only from the already-selected
        // English/Multi Sub control payload.
        val normalized = html.replace("\\/", "/").replace("\\u002F", "/")
        Regex("""(?:https?:)?//[^\s"'<>]+""").findAll(normalized).forEach { match ->
            absoluteUrl(match.value.trimEnd(')', ';', ','), base)?.let { urls.add(it) }
        }


        // Decode individual base64 tokens used by Blogger onclick/data payloads.
        Regex("""(?i)(?:atob\s*\(\s*['"])?([A-Za-z0-9+/_=-]{32,})""")
            .findAll(normalized).forEach { encoded ->
                val payload = decodeBase64(encoded.groupValues[1]) ?: return@forEach
                val decodedDoc = Jsoup.parse(payload, base)
                decodedDoc.select("iframe[src],iframe[data-src],video[src],video source[src],source[src],a[href]").forEach { node ->
                    listOf("src", "data-src", "href").map { node.attr(it) }
                        .filter { it.isNotBlank() }.forEach { value ->
                            absoluteUrl(value, base)?.let { urls.add(it) }
                        }
                }
                Regex("""(?:https?:)?//[^\s"'<>]+""").findAll(payload).forEach { match ->
                    absoluteUrl(match.value.trimEnd(')', ';', ','), base)?.let { urls.add(it) }
                }
                absoluteUrl(payload.trim(), base)?.let { urls.add(it) }
            }

        val direct = raw.trim()
        if (direct.startsWith("http://") || direct.startsWith("https://") || direct.startsWith("//")) {
            absoluteUrl(direct, base)?.let { urls.add(it) }
        }
        return urls.toList()
    }

    private fun isEnglishOrMulti(label: String): Boolean {
        val value = label.lowercase()
        return value.contains("english") || (value.contains("eng") && value.contains("sub")) ||
            value.contains("multi")
    }

    private suspend fun loadDailymotionLinks(
        candidate: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val videoId = Regex(
            """(?:[?&]video=|/(?:video|embed/video|crawler/video)/)([kx][A-Za-z0-9]+)""",
            RegexOption.IGNORE_CASE
        ).find(candidate)?.groupValues?.getOrNull(1) ?: return false
        val embedUrl = when {
            candidate.contains("geo.dailymotion.com", true) ->
                "https://www.dailymotion.com/embed/video/$videoId"
            candidate.contains("/crawler/video/", true) ->
                "https://www.dailymotion.com/video/$videoId"
            else -> candidate
        }
        val metadataUrl = "https://www.dailymotion.com/player/metadata/video/$videoId"
        val response = com.crazyslasher.common.cancellableRunCatching { app.get(metadataUrl, referer = embedUrl).text }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: return false
        val metadata = runCatching { JSONObject(response) }.getOrNull() ?: return false
        val qualities = metadata.optJSONObject("qualities")?.optJSONArray("auto") ?: return false
        var found = false
        for (index in 0 until qualities.length()) {
            val qualityItem = qualities.optJSONObject(index) ?: continue
            val streamUrl = qualityItem.optString("url").takeIf {
                it.startsWith("https://") || it.startsWith("http://")
            } ?: continue
            val streamType = when {
                streamUrl.contains(".m3u8", true) -> ExtractorLinkType.M3U8
                Regex("""(?i)\.(?:pmp4|mp4)(?:$|[?#])""").containsMatchIn(streamUrl) -> ExtractorLinkType.VIDEO
                else -> continue
            }
            val streamHeaders = linkedMapOf("Referer" to embedUrl)
            Regex("""[?&]dmV1st=([^&]+)""").find(streamUrl)
                ?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?.let { streamHeaders["Cookie"] = "v1st=$it" }
            callback(newExtractorLink(name, "Dailymotion", streamUrl, streamType) {
                referer = embedUrl
                this.headers = streamHeaders
                quality = Qualities.Unknown.value
            })
            found = true
        }
        val subtitleData = metadata.optJSONObject("subtitles")?.optJSONObject("data")
        if (subtitleData != null) {
            val keys = subtitleData.keys()
            while (keys.hasNext()) {
                val language = keys.next()
                val subtitle = subtitleData.optJSONObject(language) ?: continue
                val label = subtitle.optString("label").ifBlank { language }
                val urls = subtitle.optJSONArray("urls") ?: continue
                for (index in 0 until urls.length()) {
                    val subtitleUrl = urls.optString(index)
                    if (subtitleUrl.startsWith("https://") || subtitleUrl.startsWith("http://")) {
                        subtitleCallback(newSubtitleFile(cleanSubtitleLabel(label), subtitleUrl))
                    }
                }
            }
        }
        return found
    }


    /**
     * The site's Multi Sub button points at a 9anime wrapper, not a media
     * host. Resolve that wrapper one layer deeper and return the actual media
     * URL (or hand a supported nested player to CloudStream's extractor).
     */
    // Decode the common Dean Edwards packer used by the Multi Sub JWPlayer page.
    // This is static string substitution only; no JavaScript from the site is executed.
    // Decode the common Dean Edwards packer used by the Multi Sub JWPlayer page.
    // This is static string substitution only; no JavaScript from the site is executed.
    private fun decodePackedPlayerScript(script: String): String? {
        val functionStart = script.indexOf("eval(function(p,a,c,k,e,d)")
        if (functionStart < 0) return null
        val returnEnd = script.indexOf("return p}", functionStart)
        if (returnEnd < 0) return null

        fun unescapeJs(value: String): String {
            val out = StringBuilder()
            var index = 0
            while (index < value.length) {
                if (value[index] != '\\' || index + 1 >= value.length) {
                    out.append(value[index])
                    index++
                    continue
                }
                when (val next = value[index + 1]) {
                    '\\' -> { out.append('\\'); index += 2 }
                    '/' -> { out.append('/'); index += 2 }
                    '\'' -> { out.append('\''); index += 2 }
                    '"' -> { out.append('"'); index += 2 }
                    'n' -> { out.append('\n'); index += 2 }
                    'r' -> { out.append('\r'); index += 2 }
                    't' -> { out.append('\t'); index += 2 }
                    'u' -> {
                        val code = value.substring(index + 2, (index + 6).coerceAtMost(value.length)).toIntOrNull(16)
                        if (code != null && index + 6 <= value.length) {
                            out.append(code.toChar())
                            index += 6
                        } else {
                            out.append(next)
                            index += 2
                        }
                    }
                    'x' -> {
                        val code = value.substring(index + 2, (index + 4).coerceAtMost(value.length)).toIntOrNull(16)
                        if (code != null && index + 4 <= value.length) {
                            out.append(code.toChar())
                            index += 4
                        } else {
                            out.append(next)
                            index += 2
                        }
                    }
                    else -> { out.append(next); index += 2 }
                }
            }
            return out.toString()
        }

        var cursor = returnEnd + "return p}".length
        fun skipSpaces() {
            while (cursor < script.length && script[cursor].isWhitespace()) cursor++
        }
        fun readJsString(): String? {
            skipSpaces()
            if (cursor >= script.length || script[cursor] != '\'') return null
            cursor++
            val out = StringBuilder()
            while (cursor < script.length) {
                val ch = script[cursor]
                if (ch == '\\' && cursor + 1 < script.length) {
                    out.append(ch).append(script[cursor + 1])
                    cursor += 2
                } else if (ch == '\'') {
                    cursor++
                    return out.toString()
                } else {
                    out.append(ch)
                    cursor++
                }
            }
            return null
        }
        fun readInt(): Int? {
            skipSpaces()
            val startIndex = cursor
            while (cursor < script.length && script[cursor].isDigit()) cursor++
            if (cursor == startIndex) return null
            return script.substring(startIndex, cursor).toIntOrNull()
        }
        fun consumeComma(): Boolean {
            skipSpaces()
            if (cursor >= script.length || script[cursor] != ',') return false
            cursor++
            return true
        }

        skipSpaces()
        if (cursor >= script.length || script[cursor] != '(') return null
        cursor++
        val packedRaw = readJsString() ?: return null
        if (!consumeComma()) return null
        val radix = readInt()?.takeIf { it in 2..62 } ?: return null
        if (!consumeComma()) return null
        val count = readInt()?.takeIf { it in 1..500 } ?: return null
        if (!consumeComma()) return null
        val tokensRaw = readJsString() ?: return null

        val tokens = unescapeJs(tokensRaw).split('|')
        var decoded = unescapeJs(packedRaw)
        fun tokenName(value: Int): String {
            if (value >= radix) return tokenName(value / radix) + tokenName(value % radix)
            return if (value > 35) (value + 29).toChar().toString() else value.toString(36)
        }
        for (index in count - 1 downTo 0) {
            val token = tokens.getOrNull(index).orEmpty()
            if (token.isEmpty()) continue
            val key = tokenName(index)
            decoded = decoded.replace(Regex("""\b""" + Regex.escape(key) + """\b"""), token)
        }
        return decoded
    }

    private suspend fun resolveNineAnimeWrapper(
        wrapperUrl: String,
        episodeUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        depth: Int = 0
    ): Boolean {
        val response = try {
            app.get(wrapperUrl, referer = episodeUrl, timeout = 12)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        }
        val html = response.text
        if (html.isBlank()) return false

        val doc = Jsoup.parse(html, wrapperUrl)
        val candidates = linkedSetOf<String>()
        val playerHosts = listOf(
            "dailymotion.com", "dai.ly", "ok.ru", "odnoklassniki", "rumble.com",
            "9anime.cx", "odysee.com", "lbry.tv", "filemoon", "streamwish", "streamtape",
            "vidhide", "vidmoly", "filelions", "mp4upload", "dood", "mixdrop",
            "voe.sx", "streamsb", "streamhub", "gdriveplayer", "uqload",
            "vidplay", "mycloud", "vidguard", "streamruby", "streamup",
            "streamvid", "upstream", "streamtape", "streamwish", "workers.dev"
        )
        val directMediaPattern = Regex(
            """(?i)(?:https?:)?//[^\s"'<>\\]+?\.(?:m3u8|mp4|m4v|webm|mpd)(?:\?[^\s"'<>\\]*)?"""
        )

        fun addDirectMedia(source: String) {
            val normalized = source.replace("\\/", "/").replace("\\u002F", "/")
            directMediaPattern.findAll(normalized).forEach { match ->
                val raw = match.value.trimEnd(')', ']', '}', ',', ';')
                absoluteUrl(raw, wrapperUrl)?.let { candidates.add(it) }
            }
        }

        doc.select(
            "iframe[src],iframe[data-src],iframe[data-lazy-src],video[src]," +
                "video source[src],source[src],embed[src],object[data]," +
                "meta[property=og:video],meta[name=twitter:player:stream]"
        ).forEach { element ->
            listOf("src", "data-src", "data-lazy-src", "data", "content")
                .map { element.attr(it).trim() }
                .filter { it.isNotBlank() }
                .forEach { raw ->
                    absoluteUrl(raw, wrapperUrl)?.let { candidates.add(it) }
                    addDirectMedia(raw)
                }
        }

        // The wrapper can keep its media manifest in an inline player config.
        doc.select("script").forEach { script ->
            val body = script.data().ifBlank { script.html() }
            addDirectMedia(body)
            extractFrameUrls(body, wrapperUrl).forEach { candidate ->
                val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
                if (playerHosts.any { host == it || host.endsWith(".$it") } ||
                    directMediaPattern.containsMatchIn(candidate)
                ) candidates.add(candidate)
            }
        }

        // A small, bounded set of player scripts is enough to catch configs
        // that are assembled outside the document without crawling the site.
        val scriptUrls = doc.select("script[src]").mapNotNull { script ->
            val scriptUrl = absoluteUrl(script.attr("src"), wrapperUrl) ?: return@mapNotNull null
            val host = runCatching { URI(scriptUrl).host.orEmpty().lowercase() }.getOrDefault("")
            val wrapperHost = runCatching { URI(wrapperUrl).host.orEmpty().lowercase() }.getOrDefault("")
            val trustedWrapperScriptHost = host == wrapperHost ||
                host.endsWith(".9anime.cx") || host.endsWith(".workers.dev")
            if (!trustedWrapperScriptHost ||
                !Regex("(?i)(player|video|embed|source|stream|\\.js)").containsMatchIn(scriptUrl) ||
                host.contains("doubleclick") || host.contains("googlesyndication")
            ) null else scriptUrl
        }.distinct().take(3)

        val wrapperHost = runCatching { URI(wrapperUrl).host.orEmpty().lowercase() }.getOrDefault("")
        val endpointPattern = Regex(
            """(?i)(?:(?:ajaxurl|playerUrl|embedUrl)\s*[:=]\s*|["'](?:url|endpoint)["']\s*:\s*)["']([^"']*(?:admin-ajax\.php|wp-json/|/ajax/|/player/|/embed/)[^"']*)["']"""
        )
        for (scriptUrl in scriptUrls) {
            val body = withTimeoutOrNull(1800L) {
                try {
                    app.get(scriptUrl, referer = wrapperUrl, timeout = 6).text
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            } ?: continue
            addDirectMedia(body)
            extractFrameUrls(body, wrapperUrl).forEach { candidate ->
                val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
                if (playerHosts.any { host == it || host.endsWith(".$it") } ||
                    directMediaPattern.containsMatchIn(candidate)
                ) candidates.add(candidate)
            }
            // Some 9anime wrapper builds keep the actual embed behind a static
            // same-host player/AJAX endpoint referenced by the player script.
            for (match in endpointPattern.findAll(body).take(2)) {
                val endpoint = absoluteUrl(match.groupValues[1], wrapperUrl) ?: continue
                val endpointHost = runCatching { URI(endpoint).host.orEmpty().lowercase() }.getOrDefault("")
                if (endpointHost != wrapperHost && !endpointHost.endsWith(".9anime.cx")) continue
                if (endpoint.contains("{") || endpoint.contains("}") || endpoint.contains(36.toChar())) continue
                val responseBody = withTimeoutOrNull(1800L) {
                    try {
                        app.get(endpoint, referer = wrapperUrl, timeout = 6).text
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                } ?: continue
                addDirectMedia(responseBody)
                extractFrameUrls(responseBody, wrapperUrl).forEach { candidate ->
                    val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
                    if (playerHosts.any { host == it || host.endsWith(".$it") } ||
                        directMediaPattern.containsMatchIn(candidate)
                    ) candidates.add(candidate)
                }
            }
        }

        // The 9anime page packs its JWPlayer setup. Decode the string table,
        // recover its /media/v1.<token> path, then pair that path with the
        // page-advertised workers.dev pool. This preserves all site failover mirrors.
        val decodedPlayer = doc.select("script").mapNotNull { script ->
            decodePackedPlayerScript(script.data().ifBlank { script.html() })
        }.firstOrNull { it.contains("/media/v1.") && it.contains("sources") }
        if (decodedPlayer != null) {
            val mediaPath = Regex("""/media/v1\.[A-Za-z0-9_-]+""")
                .find(decodedPlayer)?.value
            if (!mediaPath.isNullOrBlank()) {
                val poolOrigins = Regex("""https?://[A-Za-z0-9.-]+\.workers\.dev""")
                    .findAll(html).map { it.value.trimEnd('/') }.distinct().toList()
                poolOrigins.forEach { origin -> candidates.add(origin + mediaPath) }
            }

            val trackObjects = Regex("""(?is)\{[^{}]{0,4096}\}""").findAll(decodedPlayer)
            for (track in trackObjects) {
                val trackText = track.value
                if (!Regex("""(?i)['"]?kind['"]?\s*:\s*['"]captions['"]""").containsMatchIn(trackText)) continue
                val subtitlePath = Regex("""(?i)['"]?file['"]?\s*:\s*['"]([^'"]+)['"]""")
                    .find(trackText)?.groupValues?.getOrNull(1)
                    ?.replace("\\/", "/")?.replace(" ", "%20") ?: continue
                val label = Regex("""(?i)['"]?label['"]?\s*:\s*['"]([^'"]+)['"]""")
                    .find(trackText)?.groupValues?.getOrNull(1) ?: "English"
                val subtitleUrl = absoluteUrl(subtitlePath, wrapperUrl) ?: continue
                subtitleCallback(newSubtitleFile(cleanSubtitleLabel(label), subtitleUrl))
            }
        }

        var found = false
        for (candidate in candidates) {
            val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
            if (host.isBlank() || host.contains("9anime") || host.contains("doubleclick") ||
                host.contains("googlesyndication") || host.contains("google-analytics")
            ) continue

            val lower = candidate.lowercase()
            val directType = when {
                Regex("""\.m3u8(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.M3U8
                Regex("""\.(?:pmp4|mp4|m4v|webm)(?:$|[?#])""").containsMatchIn(lower) ||
                    Regex("""/media/v1\.[A-Za-z0-9_-]+(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.VIDEO
                else -> null
            }
            if (host.endsWith(".workers.dev") && directType == null) continue

            if (directType != null) {
                val mirrorLabel = if (host.endsWith(".workers.dev")) {
                    host.substringBefore(".workers.dev").substringBefore(".")
                } else "9anime"
                callback(newExtractorLink(name, "Multi Sub · 360p · $mirrorLabel", candidate, directType) {
                    referer = wrapperUrl
                    headers = mapOf("Referer" to wrapperUrl)
                    quality = Qualities.Unknown.value
                })
                found = true
                continue
            }

            if (host.endsWith(".workers.dev") && depth < 1) {
                val resolved = resolveNineAnimeWrapper(
                    candidate, wrapperUrl, subtitleCallback, callback, depth + 1
                )
                found = resolved || found
                continue
            }

            val supportedPlayer = playerHosts.any { host == it || host.endsWith(".$it") }
            if (!supportedPlayer) continue

            val resolved = if (
                candidate.contains("dailymotion.com", true) || candidate.contains("dai.ly", true)
            ) {
                loadDailymotionLinks(candidate, subtitleCallback, callback)
            } else {
                // Extractor callbacks are synchronous; collect their results first,
                // then wrap them as Multi Sub links from this suspend context.
                val extractedLinks = mutableListOf<ExtractorLink>()
                val emitted = loadExtractorWithEmission(
                    candidate, referer = wrapperUrl, subtitleCallback
                ) { link -> extractedLinks.add(link) }
                extractedLinks.forEach { link ->
                    callback(newExtractorLink(name, "Multi Sub · ${link.name}", link.url, link.type) {
                        referer = wrapperUrl
                        headers = link.headers
                        quality = link.quality
                    })
                }
                emitted
            }
            found = resolved || found
        }
        return found
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = absoluteUrl(data) ?: return false
        val doc = app.get(pageUrl, referer = mainUrl, timeout = 15).document
        com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(doc.html(), pageUrl, subtitleCallback)

val privateIdResolved = com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(doc.html(), pageUrl, subtitleCallback, callback)

        val candidates = linkedSetOf<String>()

        // DonghuaZone's Blogger player presents separate Multi Sub, Indo Sub and
        // English Sub controls. Collect only English/Multi choices, preserving
        // each actual embed and leaving stream resolution to CloudStream extractors.
        // Follow the proven Animexin Mobius pattern explicitly: each server option
        // stores Base64 HTML containing its own iframe. Decode the option itself,
        // then extract the iframe URL before handing it to CloudStream extractors.
        doc.select(".mobius option, select option").forEach { server ->
            val label = server.text().ifBlank { server.attr("label") }.trim()
            val explicitlyIndonesianOnly =
                Regex("""(?i)\b(indo|indonesian|bahasa)\b""").containsMatchIn(label) &&
                    !isEnglishOrMulti(label)
            if (explicitlyIndonesianOnly || !isEnglishOrMulti(label)) return@forEach

            val encoded = server.attr("value").trim()
            val decoded = decodeBase64(encoded) ?: encoded
            extractFrameUrls(decoded, pageUrl).forEach { candidate ->
                candidates.add(candidate)
            }
        }

        val optionElements = doc.select(
            ".mobius option, select option, " +
                ".player-tabs a, .player-tabs button, .player-tabs [onclick], .player-tabs [role=tab], " +
                ".player-tabs [data-language], .player-tabs [data-lang], " +
                ".player-options a, .player-options button, .player-options [onclick], " +
                ".player-options [role=tab], .player-options [data-language], .player-options [data-lang], " +
                ".server-tabs a, .server-tabs button, .server-tabs [onclick], .server-tabs [role=tab], " +
                ".server-tabs [data-language], .server-tabs [data-lang], " +
                ".mobius [onclick], .mobius [data-language], .mobius [data-lang], " +
                ".post-body button, .post-body a[onclick], .entry-content button, " +
                "[data-language], [data-lang], button, a[onclick], [role=tab]"
        )
        var foundLanguageChoices = false
        var hasLanguageControls = false
        for (option in optionElements) {
            if (option.isPlayerNoise()) continue
            val label = option.text().ifBlank {
                option.attr("title").ifBlank {
                    option.attr("aria-label").ifBlank {
                        option.attr("data-language").ifBlank { option.attr("data-lang") }
                    }
                }
            }.trim()
            if (label.contains("english", true) || label.contains("indo", true) ||
                label.contains("multi", true) || label.contains("sub", true)) {
                hasLanguageControls = true
            }
            // Keep English and Multi choices, but do not discard neutral server
            // buttons (for example "Server 2" or "Odyssey") before inspecting
            // their payload. Explicit Indo-only choices remain excluded.
            val explicitlyIndonesianOnly =
                Regex("""(?i)\b(indo|indonesian|bahasa)\b""").containsMatchIn(label) &&
                    !isEnglishOrMulti(label)
            if (explicitlyIndonesianOnly) continue
            if (isEnglishOrMulti(label)) foundLanguageChoices = true

            val payloads = (listOf(
                "value", "data-src", "data-url", "data-embed", "data-player",
                "data-content", "data-id", "data-target", "data-bs-target", "aria-controls", "href", "onclick"
            ) + option.attributes().map { it.key }.filter { it.startsWith("data-") })
                .distinct().map { option.attr(it).trim() }.filter { it.isNotBlank() }

            for (payload in payloads) {
                extractFrameUrls(payload, pageUrl).forEach { candidates.add(it) }
            }
        }

        // Blogger themes can keep the iframe URL in a language-labelled inline player config.
        // Accept recognised video hosts only; never turn unrelated ad URLs into links.
        val supportedPlayerHosts = listOf(
            "dailymotion.com", "dai.ly", "ok.ru", "odnoklassniki", "rumble.com",
            "filemoon", "streamwish", "streamtape", "vidhide", "vidmoly",
            "filelions", "mp4upload", "dood", "mixdrop", "voe.sx", "streamsb",
            "streamhub", "gdriveplayer", "googlevideo", "uqload", "vidplay",
            "mycloud", "vidguard", "streamruby", "streamup", "streamvid", "upstream", "odysee.com", "lbry.tv"
        )
        doc.select("script").forEach { script ->
            val body = script.data().ifBlank { script.html() }
                .replace("\\/", "/").replace("\\u002F", "/")
            val playerConfigScript = Regex(
                "(?i)english|multi|player|server|mirror|embed|iframe|okru|dailymotion|odysee|lbry|atob"
            ).containsMatchIn(body)
            if (playerConfigScript) {
                extractFrameUrls(body, pageUrl).forEach { candidate ->
                    val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
                    if (supportedPlayerHosts.any { host.contains(it) }) candidates.add(candidate)
                }
            }
        }

        // Inspect a bounded set of Blogger/provider player scripts for server targets.
        val allowedScriptHosts = setOf(
            URI(mainUrl).host.lowercase(), "www.blogger.com",
            "blogger.googleusercontent.com", "www.gstatic.com"
        )
        val externalPlayerScripts = doc.select("script[src]").mapNotNull { script ->
            val scriptUrl = absoluteUrl(script.attr("src"), pageUrl) ?: return@mapNotNull null
            val uri = runCatching { URI(scriptUrl) }.getOrNull() ?: return@mapNotNull null
            if (uri.host.orEmpty().lowercase() !in allowedScriptHosts ||
                !Regex("""(?i)(player|video|embed|server|theme|custom|widget|main|ajax)""")
                    .containsMatchIn(uri.path.orEmpty())
            ) return@mapNotNull null
            scriptUrl
        }.distinct().take(4)

        val endpointPattern = Regex(
            """(?i)(?:(?:ajaxurl|playerUrl|embedUrl)\s*[:=]\s*|["'](?:url|endpoint)["']\s*:\s*)["']([^"']*(?:/feeds/|/ajax/|/player/|/embed/|/wp-json/)[^"']*)["']"""
        )
        var ajaxProbeCount = 0

        // Blogger may configure its server endpoint inline rather than in the tab markup.
        for (script in doc.select("script")) {
            val body = script.data().ifBlank { script.html() }
            for (match in endpointPattern.findAll(body).take(2)) {
                if (ajaxProbeCount >= 2) break
                val endpoint = absoluteUrl(match.groupValues[1], pageUrl) ?: continue
                val endpointHost = runCatching { URI(endpoint).host.orEmpty().lowercase() }.getOrDefault("")
                if (endpointHost !in allowedScriptHosts || endpoint.contains("{") ||
                    endpoint.contains("}") || endpoint.contains(36.toChar())
                ) continue
                ajaxProbeCount++
                val responseBody = withTimeoutOrNull(1500L) {
                    com.crazyslasher.common.cancellableRunCatching { app.get(endpoint, referer = pageUrl).text }.getOrNull()
                } ?: continue
                extractFrameUrls(responseBody, pageUrl).forEach { candidate ->
                    val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
                    if (supportedPlayerHosts.any { host.contains(it) }) candidates.add(candidate)
                }
            }
            if (ajaxProbeCount >= 2) break
        }

        for (scriptUrl in externalPlayerScripts) {
            val body = withTimeoutOrNull(1800L) {
                com.crazyslasher.common.cancellableRunCatching { app.get(scriptUrl, referer = pageUrl).text }.getOrNull()
            } ?: continue
            if (Regex("""(?i)(player|server|mirror|embed|iframe|english|multi|dailymotion|ok\.ru|rumble|ajax)""")
                    .containsMatchIn(body)
            ) {
                extractFrameUrls(body, pageUrl).forEach { candidate ->
                    val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
                    if (supportedPlayerHosts.any { host.contains(it) }) candidates.add(candidate)
                }
            }
            for (match in endpointPattern.findAll(body).take(2)) {
                if (ajaxProbeCount >= 2) break
                val endpoint = absoluteUrl(match.groupValues[1], pageUrl) ?: continue
                val endpointHost = runCatching { URI(endpoint).host.orEmpty().lowercase() }.getOrDefault("")
                if (endpointHost !in allowedScriptHosts || endpoint.contains("{") ||
                    endpoint.contains("}") || endpoint.contains(36.toChar())
                ) continue
                ajaxProbeCount++
                val responseBody = withTimeoutOrNull(1500L) {
                    com.crazyslasher.common.cancellableRunCatching { app.get(endpoint, referer = pageUrl).text }.getOrNull()
                } ?: continue
                extractFrameUrls(responseBody, pageUrl).forEach { candidate ->
                    val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
                    if (supportedPlayerHosts.any { host.contains(it) }) candidates.add(candidate)
                }
            }
            if (ajaxProbeCount >= 2) break
        }

        // Some versions store the chosen English/Multi player in a named tab panel.
        if (foundLanguageChoices) {
            for (panel in doc.select(
                "[id*=english i], [class*=english i], [id*=eng i], [class*=eng i], " +
                "[id*=multi i], [class*=multi i]"
            ).filterNot { it.isPlayerNoise() }) {
                panel.select("iframe[src], iframe[data-src], video[src], source[src]").filterNot { it.isPlayerNoise() }.forEach { frame ->
                    val raw = frame.attr("src").ifBlank { frame.attr("data-src") }
                        .ifBlank { frame.attr("data-lazy-src") }
                    absoluteUrl(raw, pageUrl)?.let { candidates.add(it) }
                }
            }
        }

        // Only use the generic player container when the page has no language controls.
        // If language controls exist, never substitute an unidentified default player.
        if (!hasLanguageControls) {
            doc.select(
                "#player iframe[src], #player iframe[data-src], #player iframe[data-lazy-src], " +
                    ".player iframe[src], .player iframe[data-src], .player iframe[data-lazy-src], " +
                    ".post-body iframe[src], .post-body iframe[data-src], .post-body iframe[data-lazy-src], " +
                    ".entry-content iframe[src], .entry-content iframe[data-src], " +
                    ".entry-content iframe[data-lazy-src], .post-body video[src], " +
                    ".post-body video source[src], .entry-content video[src], .entry-content video source[src]"
            ).filterNot { it.isPlayerNoise() }.forEach { frame ->
                val raw = frame.attr("src").ifBlank { frame.attr("data-src") }
                    .ifBlank { frame.attr("data-lazy-src") }
                absoluteUrl(raw, pageUrl)?.let { candidates.add(it) }
            }
        }

        // Always inspect the rendered player iframe, even when the page also
        // has language tabs or server buttons. Some themes expose the alternate
        // servers only after a tab click, while the initial iframe is the only
        // source present in static HTML. A failed/default player must not hide it.
        doc.select(
            "iframe[src], iframe[data-src], iframe[data-lazy-src], " +
                "video[src], video source[src], source[src]"
        ).filterNot { it.isPlayerNoise() }.forEach { frame ->
            val raw = frame.attr("src").ifBlank { frame.attr("data-src") }
                .ifBlank { frame.attr("data-lazy-src") }
            val candidate = absoluteUrl(raw, pageUrl) ?: return@forEach
            val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
            // Blogger layouts may put the active iframe outside the expected
            // player wrapper. Keep the scan host-restricted and independent
            // of language-tab detection so a valid player is not discarded.
            if (supportedPlayerHosts.any { host == it || host.endsWith(".$it") }) {
                candidates.add(candidate)
            }
        }

        // If language-specific controls yielded no usable embed, fall back to the
        // page's own player iframe rather than returning a false zero-link result.
        if (candidates.isEmpty() && !hasLanguageControls) {
            doc.select("iframe[src], iframe[data-src], iframe[data-lazy-src]").filterNot { it.isPlayerNoise() }.forEach { frame ->
                val raw = frame.attr("src").ifBlank { frame.attr("data-src") }
                    .ifBlank { frame.attr("data-lazy-src") }
                val candidate = absoluteUrl(raw, pageUrl) ?: return@forEach
                val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
                val trustedPlayer = supportedPlayerHosts.any { host == it || host.endsWith(".$it") }
                if (host.isNotBlank() && host != URI(mainUrl).host.lowercase() &&
                    trustedPlayer &&
                    !host.contains("doubleclick") && !host.contains("googlesyndication")) {
                    candidates.add(candidate)
                }
            }
        }

        doc.select(".post-body video[src], .post-body video source[src], track[src], track[data-src]")
            .forEach { element ->
                val raw = element.attr("src").ifBlank { element.attr("data-src") }
                val subtitleUrl = absoluteUrl(raw, pageUrl) ?: return@forEach
                if (element.tagName() == "track") {
                    subtitleCallback(
                        newSubtitleFile(
                            cleanSubtitleLabel(element.attr("label").ifBlank { element.attr("srclang").ifBlank { "English" } }),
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

        val found = com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
            candidates.toList(),
            subtitleCallback,
            callback,
            maxConcurrent = 4
        ) { embed, subtitles, links ->
            try {
                val embedHost = runCatching { URI(embed).host.orEmpty().lowercase() }.getOrDefault("")
                if (embedHost.contains("9anime") || embedHost.endsWith(".9animetv.to") ||
                    embedHost == "9animetv.to"
                ) {
                    resolveNineAnimeWrapper(embed, pageUrl, subtitles, links)
                } else {
                    val lower = embed.lowercase()
                    val directType = when {
                        Regex("""\.m3u8(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.M3U8
                        Regex("""\.(?:pmp4|mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.VIDEO
                        else -> null
                    }
                    if (directType != null) {
                        links(newExtractorLink(name, "DonghuaZone", embed, directType) {
                            referer = pageUrl
                        })
                        true
                    } else {
                        val directDailymotion = if (
                            embed.contains("dailymotion.com", true) || embed.contains("dai.ly", true)
                        ) loadDailymotionLinks(embed, subtitles, links) else false
                        directDailymotion || loadExtractorWithEmission(
                            embed, referer = pageUrl, subtitleCallback = subtitles, callback = links
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

        return found || privateIdResolved
    }
    /**
     * CloudStream's loadExtractor() may return true when a host is recognised
     * even if it emits no playable ExtractorLink. Only count actual callbacks.
     */
    private suspend fun loadExtractorWithEmission(
        url: String,
        referer: String? = null,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorWithEmission(
        url, referer, subtitleCallback, callback
    )

}
