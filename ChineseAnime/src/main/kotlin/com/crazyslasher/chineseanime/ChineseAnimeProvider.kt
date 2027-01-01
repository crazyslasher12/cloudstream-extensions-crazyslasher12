package com.crazyslasher.chineseanime

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.json.JSONObject
import java.net.URLEncoder

class ChineseAnimeProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
 ) != null

 private fun Element.isPlayerNoise():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
 ) != null

    override var mainUrl = "https://chineseanime.in"
    override var name = "ChineseAnime"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    // CloudStream can load homepage rows concurrently; coalesce their shared
    // homepage request below instead of serializing every row.
    override var sequentialMainPage = false
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)

    private val homeHtmlMutex = Mutex()
    @Volatile private var cachedHomeHtml: Pair<Long, String>? = null

    /**
     * Homepage rows are separate CloudStream requests but several are sections
     * of the exact same source homepage. A short single-flight cache prevents
     * duplicate downloads when CloudStream loads those rows concurrently.
     */
    private suspend fun getCachedHomeHtml(): String = homeHtmlMutex.withLock {
        val now = System.currentTimeMillis()
        cachedHomeHtml?.takeIf { now - it.first < 15_000L }?.let { return@withLock it.second }
        val html = app.get("$mainUrl/", referer = mainUrl, timeout = 15).text
        cachedHomeHtml = System.currentTimeMillis() to html
        html
    }

    override val mainPage = listOf(
        MainPageData("Featured Series", "featured", false),
        MainPageData("Popular Today", "popular-today", false),
        MainPageData("Latest Release", "latest", false),
        MainPageData("Recommendation", "recommendation", false),
        MainPageData("New Series", "new-series", false),
        MainPageData("Ongoing Series", "ongoing-series", false),
        MainPageData("Popular Catalogue", "anime/?status=&type=&order=popular", false),
        MainPageData("Ongoing", "ongoing/", false),
        MainPageData("Completed Series", "anime/?status=completed&type=&order=update", false),
        MainPageData("Upcoming", "upcoming/", false),
        MainPageData("Schedule", "schedule/", false),
        MainPageData("Anime List", "anime-list/", false)
    )

    private fun Element.poster(): String? {
        val img = select("img").firstOrNull { !it.isCommunityElement() } ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { key ->
                img.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return fixUrlNull(raw)
    }

    private fun Element.toResult(): SearchResponse? {
        if (isCommunityElement()) return null
        val anchor = if (tagName() == "a") this
            else selectFirst(".leftseries h4 a[href], h4 a[href], a.tip, a[itemprop=url], a[title][href], a[href]") ?: return null
        val titleBlock = anchor.selectFirst("div.tt, div.ttl, .tt")
        val title = titleBlock?.let { block ->
            block.ownText().trim().ifBlank { block.text().trim() }
        } ?: anchor.attr("title").ifBlank { anchor.attr("oldtitle") }
            .ifBlank { anchor.text().trim() }
            .ifBlank { selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }.orEmpty() }
        val href = fixUrlNull(anchor.attr("href")) ?: return null
        val cleanTitle = title.replace(Regex("(?i)\\s+Episode\\s+\\d+.*$"), "").trim()
        if (cleanTitle.isBlank()) return null

        val badge = anchor.selectFirst("span.epx")?.text()?.trim()
        val isEpisodeBadge = Regex("""(?i)^(?:(?:episode|ep\.?)\s*)?#?\s*\d+(?:\.\d+)?(?:\s+.*)?$""")
            .matches(badge.orEmpty())
        val displayTitle = if (!badge.isNullOrBlank() &&
            !isEpisodeBadge &&
            !badge.equals("Ongoing", true) &&
            !badge.equals("Completed", true) &&
            !cleanTitle.contains(badge, true)
        ) "$cleanTitle $badge" else cleanTitle

        val typeText = anchor.selectFirst("div.typez")?.text()?.trim()
        val isEpisodePost = href.contains("-episode-", true) ||
            Regex("(?i)\\bEpisode\\s+\\d+\\b").containsMatchIn(title)
        val type = if (typeText.equals("Movie", true) && !isEpisodePost) {
            TvType.AnimeMovie
        } else {
            TvType.Anime
        }
        return newAnimeSearchResponse(displayTitle, href, type) {
            posterUrl = this@toResult.poster()
            addDubStatus(dubExist = false, subExist = true)
        }
    }

    private fun Element.toResults(): List<SearchResponse> {
        val siteCards = select("div.listupd > article a.tip, div.listupd article.bs a[href]")
        val cards = if (siteCards.isNotEmpty()) siteCards else
            select("div.listupd .bsx a[href], div.listupd .bs a[href]")
        return cards.mapNotNull { it.toResult() }.distinctBy { it.url }
    }

    private fun Element.homeSectionResults(): List<SearchResponse> {
        val cards = select(".listupd article.bs, .serieslist li, .ongoingseries li")
        return cards.mapNotNull { it.toResult() }.distinctBy { it.url }
    }

    private fun org.jsoup.nodes.Document.featuredResults(): List<SearchResponse> {
        // Featured must reflect the site's actual hero/featured widget.
        // Falling back to the first catalogue cards fabricates a Featured row.
        val heroCards = select(".swiper-slide, .owl-item, .featured .item, .hero .item")
        return heroCards.mapNotNull { it.toResult() }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (request.data == "featured" && page == 1) {
            val document = Jsoup.parse(getCachedHomeHtml(), "$mainUrl/")
            return newHomePageResponse(request.name, document.featuredResults(), hasNext = false)
        }

        val homeHeading = when (request.data) {
            "latest" -> "Latest Release"
            "popular-today" -> "Popular Today"
            "recommendation" -> "Recommendation"
            "new-series" -> "New Series"
            "ongoing-series" -> "Ongoing Series"
            else -> null
        }
        val target = when {
            homeHeading != null && page == 1 -> "$mainUrl/"
            request.data == "latest" -> "$mainUrl/anime/?order=update&status=&type=&page=$page"
            else -> {
                val path = request.data.trimStart('/')
                if (path.contains("?")) {
                    "$mainUrl/$path" + if (page > 1) "&page=$page" else ""
                } else {
                    "$mainUrl/" + path.trimEnd('/') + "/" + if (page > 1) "page/$page/" else ""
                }
            }
        }
        val isHomepageSection = homeHeading != null && page == 1
        val document = if (isHomepageSection) {
            Jsoup.parse(getCachedHomeHtml(), "$mainUrl/")
        } else {
            app.get(target, referer = mainUrl).document
        }

        if (isHomepageSection) {
            val section = document.select("div.bixbox, div.section").firstOrNull { box ->
                box.selectFirst("h2, h3")?.text()?.contains(homeHeading, true) == true
            }
            val items = section?.homeSectionResults().orEmpty()
            return newHomePageResponse(request.name, items, hasNext = false)
        }

        val items = document.toResults()
        return newHomePageResponse(
            request.name,
            items,
            hasNext = document.selectFirst("a.next, a[rel=next]") != null
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val document = app.get("$mainUrl/page/1/?s=$encoded", referer = mainUrl).document
        return document.toResults()
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    // Preserve the source site's bundled episode ranges in CloudStream's display name.
    // The numeric episode index remains the first episode in the bundle for sorting.
    private fun episodeDisplayName(url: String, label: String): String {
        val rangePattern = Regex(
            "(?i)(?:episode|ep)[^0-9]*(\\d+)\\s*(?:-|–|—|~|to)\\s*(\\d+)"
        )
        val labelRange = rangePattern.find(label)
        val urlRange = Regex("(?i)-episode-(\\d+)(?:-|~|to)(\\d+)").find(url)
        val range = labelRange ?: urlRange
        if (range != null) {
            val start = range.groupValues[1].toIntOrNull()
            val end = range.groupValues[2].toIntOrNull()
            if (start != null && end != null && end >= start) return "Episodes $start–$end"
        }
        val number = episodeNumber(url, label)
        return number?.let { "Episode $it" } ?: "Episode"
    }

    private fun episodeNumber(url: String, label: String): Int? =
        Regex("(?i)(?:episode|ep)[^0-9]*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("(?i)-episode-(\\d+)").find(url)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("^\\s*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()

    private fun belongsToSeries(label: String, href: String, expectedSeriesTitle: String): Boolean {
        val ignored = setOf("a", "an", "and", "of", "the", "episode", "ep", "multiple", "subtitle", "sub", "english", "chinese", "donghua", "anime", "season", "final")
        val titleTokens = Regex("[a-z0-9]+").findAll(expectedSeriesTitle.lowercase())
            .map { it.value }.filter { it !in ignored && it.length > 1 || it.matches(Regex("\\d+")) }
            .distinct().toList()
        if (titleTokens.isEmpty()) return false
        val path = runCatching { java.net.URI(href).path.orEmpty() }.getOrDefault("")
        val haystack = "$label $path".lowercase()
        val matches = titleTokens.count { token ->
            Regex("(^|[^a-z0-9])" + Regex.escape(token) + "s?([^a-z0-9]|$)").containsMatchIn(haystack)
        }
        val required = if (titleTokens.size <= 2) titleTokens.size else
            kotlin.math.ceil(titleTokens.size * 0.6).toInt().coerceAtLeast(2)
        return matches >= required
    }

    private fun parseEpisodes(
        document: org.jsoup.nodes.Document,
        expectedSeriesTitle: String
    ): List<Episode> {
        val listLinks = document.select(
            "div.eplister > ul > li > a, #singlepisode .episodelist ul li a, " +
                ".episodelist ul li a, div.bxcl ul li a, .eplister ul li a, " +
                "#episodelist ul li a, #episode-list a[href], .episode-list a[href], " +
                ".episodes-list a[href], .ep-list a[href]"
        )
        val candidates = listLinks.ifEmpty { document.select("a[href]").filterNot { it.isCommunityElement() } }
        return candidates.mapNotNull { anchor ->
            if (anchor.isCommunityElement()) return@mapNotNull null
            val href = fixUrlNull(anchor.attr("href")) ?: return@mapNotNull null
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
            val looksLikeEpisode = href.contains("-episode-", true) ||
                Regex("(?i)\\b(?:episode|ep)\\s*[-:#]?\\s*\\d+").containsMatchIn(label)
            val isDatePermalink = Regex("/20\\d{2}/\\d{1,2}/\\d{1,2}/").containsMatchIn(href)
            if (!looksLikeEpisode && !(isDatePermalink && label.isNotBlank())) return@mapNotNull null
            // Trust explicit episode labels and episode-style URLs even when the
            // site's post slug omits or abbreviates the series name. The strict
            // identity check is retained for generic dated archive links, where
            // it prevents unrelated posts from being added as episodes.
            val explicitEpisodeLabel = Regex(
                "(?i)\\b(?:episode|ep)\\s*[-:#]?\\s*\\d+"
            ).containsMatchIn(label)
            val explicitEpisodeUrl = href.contains("-episode-", true)
            if (!explicitEpisodeLabel && !explicitEpisodeUrl &&
                !belongsToSeries(label, href, expectedSeriesTitle)
            ) return@mapNotNull null
            if (label.contains("Previous", true) || label.contains("Next", true)) return@mapNotNull null
            val numberText = anchor.selectFirst(".epl-num")?.text()?.trim()
            // The site occasionally mislabels its visible index (for example,
            // "688" beside "Episode 668"). Trust the explicit post URL/title first.
            val number = episodeNumber(href, label)
                ?: numberText?.substringBefore(" ")?.toIntOrNull()
            newEpisode(href) {
                name = episodeDisplayName(href, label)
                episode = number
            }
        }.distinctBy { it.data }
            .sortedBy { it.episode ?: Int.MAX_VALUE }
    }

    private fun pageTitle(document: org.jsoup.nodes.Document): String =
        document.selectFirst("h1.entry-title")?.text()?.trim()
            ?: document.selectFirst("h1")?.text()?.trim()
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: "ChineseAnime"

    private fun poster(document: org.jsoup.nodes.Document): String? {
        val raw = document.selectFirst("div.thumb > img, div.limage > img, .bigcontent .thumb img, .single-info .thumb img")
            ?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            ?: document.selectFirst("meta[property=og:image]")?.attr("content")
        return raw?.takeIf { it.isNotBlank() }?.let { fixUrlNull(it) }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url, referer = mainUrl).document
        val heading = pageTitle(document)
        val isEpisode = url.contains("-episode-", true) ||
            Regex("/20\\d{2}/\\d{1,2}/\\d{1,2}/").containsMatchIn(url) ||
            Regex("(?i)\\bEpisode\\s+\\d+").containsMatchIn(heading) ||
            document.selectFirst("#singlepisode") != null

        val allEpisodesUrl = document.select("a[href]").firstOrNull {
            !it.isCommunityElement() && it.text().contains("All Episodes", true)
        }?.attr("href")
        val navigationSeriesUrl = document.select(
            "#singlepisode .headlist .det h2 a, #singlepisode .headlist .det h3 a, " +
                ".naveps .nvsc a, .navepsx .nvsc a"
        ).firstOrNull { link ->
            val label = link.text().trim()
            val href = link.attr("href")
            !link.isCommunityElement() &&
                !label.contains("Prev", true) &&
                !label.contains("Next", true) &&
                !href.contains("-episode-", true)
        }?.attr("href")

        val seriesUrl = if (isEpisode) {
            (allEpisodesUrl ?: navigationSeriesUrl)?.let { fixUrl(it) }
                ?.takeIf { it.isNotBlank() && !it.contains("-episode-", true) }
                ?: url.replace(Regex("(?i)-episode-\\d+.*$"), "/")
        } else url

        val seriesDocument = if (seriesUrl != url) {
            com.crazyslasher.common.cancellableRunCatching { app.get(seriesUrl, referer = mainUrl).document }.getOrNull() ?: document
        } else document

        val title = pageTitle(seriesDocument)
            .replace(Regex("(?i)\\s+Episode\\s+\\d+.*$"), "")
            .trim()
        // An episode post can expose the full season archive while the series
        // detail page is stale. Merge both sources and deduplicate by episode
        // number so a partial series widget cannot hide later episodes.
        val seriesEpisodes = parseEpisodes(seriesDocument, title)
        val postEpisodes = if (isEpisode && document !== seriesDocument) {
            parseEpisodes(document, title)
        } else emptyList()
        val parsedEpisodes = (seriesEpisodes + postEpisodes)
            .distinctBy { it.episode ?: it.data }
            .sortedBy { it.episode ?: Int.MAX_VALUE }
        val episodes = parsedEpisodes.ifEmpty {
            if (isEpisode) {
                val number = episodeNumber(url, heading)
                listOf(newEpisode(url) {
                    name = episodeDisplayName(url, heading)
                    episode = number
                })
            } else {
                emptyList()
            }
        }
        val image = poster(seriesDocument) ?: poster(document)
        val plot = seriesDocument.selectFirst("div.desc.mindes, .bixbox.synp .entry-content, div.desc p")
            ?.text()?.trim()
        val year = Regex("\\b(?:19|20)\\d{2}\\b")
            .find(seriesDocument.select(".single-info .spe span, .bigcontent .infox .spe span").text())
            ?.value?.toIntOrNull()

        // Some catalogue pages expose the series metadata and episode table in
        // different markup. Do not classify an ongoing TV title as a movie merely
        // because the episode-link parser missed that table.
        val declaredTvSeries = Regex(
            "(?i)\\bType\\s*:\\s*(?:TV|TV Series|OVA|ONA)\\b"
        ).containsMatchIn(seriesDocument.text())
        val declaredMovie = Regex("(?i)\\bMovie\\b").containsMatchIn(
            seriesDocument.select(".typez, .type, .anime-type, .single-info .spe span").text()
        )
        // A missing/changed episode widget is not evidence that a donghua is a
        // movie. Only an explicit movie marker may select the movie response.
        if (isEpisode || episodes.isNotEmpty() || declaredTvSeries || !declaredMovie) {
            return newTvSeriesLoadResponse(title, seriesUrl, TvType.Anime, episodes) {
                posterUrl = image
                this.plot = plot
                if (year != null) this.year = year
            }
        }

        return newMovieLoadResponse(title, url, TvType.AnimeMovie, url) {
            posterUrl = image
            this.plot = plot
            if (year != null) this.year = year
        }
    }


    // Dailymotion compatibility path used by the working MisterDonghua provider.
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

    // Resolve Rumble embeds through Rumble's own endpoint and expose HLS as a
    // dedicated player entry, instead of relying on generic iframe extraction.
    private suspend fun loadRumbleLinks(candidate: String, callback: (ExtractorLink) -> Unit): Boolean {
        val embedId = Regex(
            """rumble\.com/embed/(v[a-z0-9]+)""",
            RegexOption.IGNORE_CASE
        ).find(candidate)?.groupValues?.getOrNull(1) ?: return false
        val embedUrl = "https://rumble.com/embedJS/u3/?request=video&ver=2&v=" +
            URLEncoder.encode(embedId, "UTF-8")
        val response = com.crazyslasher.common.cancellableRunCatching {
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

    private fun cleanSubtitleLabel(raw: String): String = raw
    .replace(Regex("(?i)\\benglish\\s+(?:subtitles?|subs?)\\b"), "English")
    .replace(Regex("(?i)\\beng\\s+sub\\b"), "English")
    .replace(Regex("(?i)\\bmulti\\s+subtitles?\\b"), "Multi")
    .replace(Regex("\\s+"), " ").trim()
    .ifBlank { "English" }

override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data, referer = mainUrl, timeout = 15).document
        com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(document.html(), data, subtitleCallback)

val privateIdResolved = com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(document.html(), data, subtitleCallback, callback)

        var found = false
        val embedUrls = linkedSetOf<String>()

        // Collect every player already present in the page, not only the first Dailymotion iframe.
        document.select("iframe, video[src], video source[src]").filterNot { it.isPlayerNoise() }.forEach { frame ->
            val src = listOf("src", "data-src", "data-lazy-src", "data-embed", "data-url")
                .firstNotNullOfOrNull { frame.attr(it).trim().takeIf(String::isNotBlank) }
            if (!src.isNullOrBlank()) fixUrlNull(src)?.let { embedUrls.add(it) }
        }

        // The site changes mirror-menu markup between episode posts. Read player options and
        // common mirror data attributes while retaining English/multisub streams only.
        val mirrors = document.select(
            "select option, .mirror a, .server a, .servers a, .player-list a, " +
                ".player button, .server button, .servers button, .mirror button, .player-list button, " +
                "a[onclick], button[onclick], [data-em], [data-embed], [data-url], [data-link], " +
                "[data-src], [data-iframe], [data-video], [data-server], [data-player]"
        )
        mirrors.filterNot { it.isPlayerNoise() }.forEach { mirror ->
            // These options are both language tracks and player/server choices.
            // Do not discard entries such as "Rumble" just because the label is not
            // an English-language tag; mirror the source site's complete selector.
            val rawValue = listOf("data-em", "data-embed", "data-url", "data-link", "data-src", "data-iframe", "data-video", "data-server", "data-player", "value", "href", "onclick")
                .firstNotNullOfOrNull { key -> mirror.attr(key).trim().takeIf(String::isNotBlank) }
                ?: return@forEach

            runCatching {
                if (rawValue.startsWith("http", true) || rawValue.startsWith("//") || rawValue.startsWith("/")) {
                    fixUrlNull(rawValue)?.let { embedUrls.add(it) }
                } else {
                    val decoded = runCatching {
                        String(Base64.decode(rawValue, Base64.DEFAULT), Charsets.UTF_8)
                    }.getOrNull()
                    val candidates = listOfNotNull(decoded, rawValue)
                    candidates.forEach { html ->
                        val mirrorDocument = Jsoup.parse(html, mainUrl)
                        mirrorDocument.select("iframe, video[src], video source[src], meta[itemprop=embedUrl][content]")
                            .forEach { element ->
                                val src = if (element.tagName() == "meta") element.attr("content")
                                    else listOf("src", "data-src", "data-embed", "data-url")
                                        .firstNotNullOfOrNull { element.attr(it).trim().takeIf(String::isNotBlank) }
                                if (!src.isNullOrBlank()) fixUrlNull(src)?.let { embedUrls.add(it) }
                            }
                        Regex("""https?://[^\s"'<>]+""").findAll(html).forEach { match ->
                            fixUrlNull(match.value.trimEnd(')', ';', ','))?.let { embedUrls.add(it) }
                        }
                    }
                }
            }
        }

        // Recover known player embeds that are present in inline scripts as well
        // as ordinary iframe attributes. Do not treat unrelated ad URLs as mirrors.
        Regex("""https?://[^\s"'<>]+""").findAll(document.html()).forEach { match ->
            val candidate = match.value.trimEnd(')', ';', ',')
            if (Regex("""(?i)(dailymotion\.com|dai\.ly|rumble\.com|ok\.ru|odnoklassniki|filemoon|streamwish|streamtape|vidhide|vidmoly|filelions|mp4upload|dood|mixdrop|voe\.sx|streamsb|streamhub|gdriveplayer|googlevideo|mega\.nz|uqload|vidplay|mycloud|vidguard|streamruby)""").containsMatchIn(candidate)) {
                fixUrlNull(candidate)?.let { embedUrls.add(it) }
            }
        }

        // Some ChineseAnime catalogue entries (notably multi-part donghua movies)
        // are parent pages with no player of their own. The actual player lives on
        // a dated Part-1/Part-2/Part-3 post. CloudStream's test path can call
        // loadLinks with the parent URL, so follow the site's episode list and
        // resolve the newest available part instead of returning zero links.
        // A series page already has its own episode navigation. Never crawl every
        // dated episode post from that page: doing so aggregates dozens of unrelated
        // players and makes CloudStream appear to load links indefinitely.
        // Keep the dated-post fallback only for parent entries without a recognized
        // episode-list container (for example, multi-part movie landing pages).
        // A catalogue result can be a series page: resolve its newest episode posts.
        if (embedUrls.isEmpty()) {
            val episodePages = document.select("a[href]").mapNotNull { anchor ->
                if (anchor.isCommunityElement()) return@mapNotNull null
                val href = fixUrlNull(anchor.attr("href")) ?: return@mapNotNull null
                val dated = Regex("/20\\d{2}/\\d{1,2}/\\d{1,2}/").containsMatchIn(href)
                if (dated && href.startsWith(mainUrl, true)) href else null
            }.distinct().take(4)

            for (episodePage in episodePages) {
                val episodeDocument = com.crazyslasher.common.cancellableRunCatching {
                    app.get(episodePage, referer = data, timeout = 15).document
                }.getOrNull() ?: continue
                episodeDocument.select("iframe, video[src], video source[src]").filterNot { it.isPlayerNoise() }.forEach { frame ->
                    val src = listOf("src", "data-src", "data-lazy-src", "data-embed", "data-url")
                        .firstNotNullOfOrNull { frame.attr(it).trim().takeIf(String::isNotBlank) }
                    if (!src.isNullOrBlank()) fixUrlNull(src)?.let { embedUrls.add(it) }
                }
                episodeDocument.select(
                    "select option, .mirror a, .server a, .servers a, .player-list a, " +
                        "[data-em], [data-embed], [data-url], [data-link]"
                ).filterNot { it.isPlayerNoise() }.forEach { mirror ->
                    val raw = listOf("data-em", "data-embed", "data-url", "data-link", "data-src", "data-iframe", "data-video", "data-server", "data-player", "value", "href", "onclick")
                        .firstNotNullOfOrNull { mirror.attr(it).trim().takeIf(String::isNotBlank) }
                        ?: return@forEach
                    if (raw.startsWith("http", true) || raw.startsWith("//") || raw.startsWith("/")) {
                        fixUrlNull(raw)?.let { embedUrls.add(it) }
                    } else {
                        val decoded = runCatching {
                            String(Base64.decode(raw, Base64.DEFAULT), Charsets.UTF_8)
                        }.getOrNull().orEmpty()
                        val html = decoded.ifBlank { raw }
                        val mirrorDocument = Jsoup.parse(html, episodePage)
                        mirrorDocument.select("iframe[src], iframe[data-src], video[src], video source[src], meta[itemprop=embedUrl][content]")
                            .forEach { element ->
                                val src = if (element.tagName() == "meta") element.attr("content")
                                    else element.attr("src").ifBlank { element.attr("data-src") }
                                if (src.isNotBlank()) fixUrlNull(src)?.let { embedUrls.add(it) }
                            }
                        Regex("""https?://[^\s"'<>]+""").findAll(html).forEach { match ->
                            val candidate = match.value.trimEnd(')', ';', ',')
                            if (candidate.contains("dailymotion.com", true) ||
                                candidate.contains("rumble.com/embed/", true)) {
                                fixUrlNull(candidate)?.let { embedUrls.add(it) }
                            }
                        }
                    }
                }
                Regex("""https?://[^\s"'<>]+""").findAll(episodeDocument.html()).forEach { match ->
                    val candidate = match.value.trimEnd(')', ';', ',')
                    if (candidate.contains("dailymotion.com", true) ||
                        candidate.contains("rumble.com/embed/", true)) {
                        fixUrlNull(candidate)?.let { embedUrls.add(it) }
                    }
                }
            }
        }

        val orderedEmbeds = embedUrls.sortedWith(compareBy<String> { candidate ->
            when {
                candidate.contains("rumble.com", true) || candidate.contains("ok.ru", true) ||
                    candidate.contains("odnoklassniki", true) -> 0
                candidate.contains("dailymotion.com", true) || candidate.contains("dai.ly", true) -> 2
                else -> 1
            }
        })
        found = com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
            orderedEmbeds,
            subtitleCallback,
            callback,
            maxConcurrent = 4
        ) { embed, subtitles, links ->
            when {
                embed.contains("rumble.com/embed/", true) -> {
                    val direct = loadRumbleLinks(embed, links)
                    direct || loadExtractorWithEmission(embed, data, subtitles) { links(it) }
                }
                embed.contains("dailymotion.com", true) -> {
                    val resolved = loadDailymotionLinks(embed, subtitles, links)
                    resolved || loadExtractorWithEmission(embed, data, subtitles) { links(it) }
                }
                else -> loadExtractorWithEmission(embed, data, subtitles) { links(it) }
            }
        }

        document.select("video[src], video source[src]").forEach { element ->
            val src = element.attr("src").trim()
            if (src.isBlank()) return@forEach
            val fixed = fixUrl(src)
            val type = if (fixed.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            callback(newExtractorLink(name, name, fixed, type) { referer = data })
            found = true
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
