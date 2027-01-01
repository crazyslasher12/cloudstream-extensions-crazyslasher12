package com.crazyslasher.lmanime

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.json.JSONObject
import java.net.URLEncoder

class LMANIMEProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
 ) != null

    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null

    override var mainUrl = "https://lmanime.com"
    private val homeHtmlMutex = Mutex()
    @Volatile private var cachedHomeHtml: Pair<Long, String>? = null

    private suspend fun getCachedHomeHtml(): String = homeHtmlMutex.withLock {
        val now = System.currentTimeMillis()
        cachedHomeHtml?.takeIf { now - it.first < 15_000L }?.let { return@withLock it.second }
        val html = app.get("$mainUrl/", referer = mainUrl, timeout = 15).text
        cachedHomeHtml = System.currentTimeMillis() to html
        html
    }
    override var name = "LMANIME"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    // Shared homepage sections are coalesced and can load concurrently.
    override var sequentialMainPage = false
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)

    override val mainPage = listOf(
        MainPageData("Featured Series", "featured-home", false),
        MainPageData("Latest Release", "latest", false),
        MainPageData("Completed Series", "completed-home", false),
        MainPageData("Recommendation", "recommendation", false),
        MainPageData("Latest Post", "latest-post", false),
        MainPageData("Popular Catalogue", "anime/?status=&type=&order=popular", false),
        MainPageData("Ongoing Catalogue", "ongoing/", false),
        MainPageData("Completed Catalogue", "anime/?status=completed&type=&order=update", false),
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
            else selectFirst("a.tip, a[itemprop=url], a[href]") ?: return null
        val href = fixUrlNull(anchor.attr("href")) ?: return null
        val titleBlock = anchor.selectFirst("div.tt, div.ttl")
        val title = titleBlock?.let { block ->
            block.ownText().trim().ifBlank { block.text().trim() }
        } ?: anchor.attr("title").ifBlank { anchor.attr("oldtitle") }.ifBlank { anchor.text().trim() }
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
        val type = if (typeText.equals("Movie", true)) TvType.AnimeMovie else TvType.Anime
        return newAnimeSearchResponse(displayTitle, href, type) {
            posterUrl = this@toResult.poster()
            addDubStatus(dubExist = false, subExist = true)
        }
    }

    private fun Element.toResults(): List<SearchResponse> {
        val siteCards = select("div.listupd > article a.tip, div.listupd article.bs a[href], .serieslist li a[href], .ongoingseries li a[href]")
        val cards = if (siteCards.isNotEmpty()) siteCards else
            select("div.listupd .bsx a[href], div.listupd .bs a[href], .serieslist li a[href], .ongoingseries li a[href]")
        return cards.mapNotNull { it.toResult() }.distinctBy { it.url }
    }

    private fun featuredResults(document: org.jsoup.nodes.Document): List<SearchResponse> {
        val cards = document.select(
            ".swiper-slide, .owl-carousel .owl-item, #slider .item, .slider .item, " +
                ".featured .item, .featured-item, .hero .item"
        )
        return cards.mapNotNull { card ->
            val anchor = card.selectFirst("a[href]") ?: return@mapNotNull null
            val titleAnchor = card.selectFirst("h2 a[href], h3 a[href], h4 a[href], .title a[href]") ?: anchor
            titleAnchor.toResult()
        }.distinctBy { it.url }.ifEmpty {
            // Some home themes render the hero as paired Watch Now/title links
            // without the usual carousel wrapper classes.
            document.select("a[href]").filter { it.text().trim().equals("Watch Now", true) }
                .mapNotNull { watch ->
                    val card = watch.parents().firstOrNull { parent ->
                        parent.selectFirst("h2 a[href], h3 a[href], h4 a[href]") != null
                    } ?: watch.parent() ?: watch
                    val titleAnchor = card.selectFirst("h2 a[href], h3 a[href], h4 a[href]") ?: watch
                    titleAnchor.toResult()
                }.distinctBy { it.url }
        }
    }

    private fun latestPostResults(document: org.jsoup.nodes.Document): List<SearchResponse> {
        val heading = document.select("h1, h2, h3, h4").firstOrNull {
            it.text().trim().equals("Latest Post", true)
        } ?: return emptyList()
        var node: Element? = heading
        repeat(6) {
            node = node?.parent()
            val links = node?.select("ul li a[href]").orEmpty()
            if (links.isNotEmpty() && links.size <= 20) {
                return links.mapNotNull { it.toResult() }.distinctBy { it.url }
            }
        }
        return emptyList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val homeHeading = when (request.data) {
            "latest" -> "Latest Release"
            "completed-home" -> "Completed Series"
            "recommendation" -> "Recommendation"
            "latest-post" -> "Latest Post"
            else -> null
        }
        val isHomeRow = request.data in setOf("featured-home", "latest", "completed-home", "recommendation", "latest-post")
        val target = when {
            isHomeRow -> "$mainUrl/"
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
        val document = if (isHomeRow && page == 1) {
            Jsoup.parse(getCachedHomeHtml(), "$mainUrl/")
        } else {
            app.get(target, referer = mainUrl).document
        }

        if (isHomeRow && page == 1) {
            val items = when (request.data) {
                "featured-home" -> featuredResults(document)
                "latest-post" -> latestPostResults(document)
                else -> {
                    val section = document.select("div.bixbox, div.section, section, .widget").firstOrNull { box ->
                        box.selectFirst("h2, h3, h4, .section-title, .widget-title")
                            ?.text()?.contains(homeHeading.orEmpty(), true) == true
                    }
                    section?.toResults().orEmpty()
                }
            }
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

    private fun episodeNumber(url: String, label: String): Int? =
        Regex("(?i)(?:episode|ep)[^0-9]*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("(?i)-episode-(\\d+)").find(url)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("^\\s*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()

    private fun parseEpisodes(document: org.jsoup.nodes.Document, seriesUrl: String): List<Episode> {
        val seriesSlug = runCatching {
            java.net.URI(seriesUrl).path.orEmpty().trim('/').substringAfterLast('/')
        }.getOrDefault("")
        fun belongsToSeries(href: String): Boolean {
            if (seriesSlug.isBlank()) return true
            val path = runCatching { java.net.URI(href).path.orEmpty().trim('/') }.getOrDefault("")
            val last = path.substringAfterLast('/')
            return last.startsWith("$seriesSlug-episode-", true) ||
                last.startsWith("$seriesSlug-ep-", true) ||
                path.contains("/anime/$seriesSlug/", true)
        }
        val listLinks = document.select(
            "div.eplister > ul > li > a, #singlepisode .episodelist ul li a, " +
                ".episodelist ul li a, div.bxcl ul li a, .eplister ul li a, " +
                "#episodelist ul li a, #episode-list a[href], .episode-list a[href]"
        )
        val usingFallback = listLinks.isEmpty()
        val links = listLinks.ifEmpty { document.select("a[href*='-episode-']") }
        return links.mapNotNull { anchor ->
            if (anchor.isCommunityElement()) return@mapNotNull null
            val href = fixUrlNull(anchor.attr("href")) ?: return@mapNotNull null
            if (!href.contains("-episode-", true)) return@mapNotNull null
            if (usingFallback && !belongsToSeries(href)) return@mapNotNull null
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
            val numberText = anchor.selectFirst(".epl-num")?.text()?.trim()
            val number = numberText?.substringBefore(" ")?.toIntOrNull()
                ?: episodeNumber(href, label)
            if (number == null || number < 1) return@mapNotNull null
            newEpisode(href) {
                name = "Episode $number"
                episode = number
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }
    }

    private fun pageTitle(document: org.jsoup.nodes.Document): String =
        document.selectFirst("h1.entry-title")?.text()?.trim()
            ?: document.selectFirst("h1")?.text()?.trim()
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: "LMANIME"

    private fun poster(document: org.jsoup.nodes.Document): String? {
        val raw = document.select("div.thumb > img, div.limage > img, .bigcontent .thumb img, .single-info .thumb img")
            .firstOrNull { !it.isCommunityElement() }
            ?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            ?: document.selectFirst("meta[property=og:image]")?.attr("content")
        return raw?.takeIf { it.isNotBlank() }?.let { fixUrlNull(it) }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url, referer = mainUrl).document
        val isEpisode = url.contains("-episode-", true) || document.selectFirst("#singlepisode") != null

        val seriesUrl = if (isEpisode) {
            (document.selectFirst(
                "#singlepisode .headlist .det h2 a, #singlepisode .headlist .det h3 a, " +
                    ".naveps .nvsc a, .navepsx .nvsc a"
            )?.takeUnless { it.isCommunityElement() } ?: document.select("a[href]").firstOrNull {
                !it.isCommunityElement() && it.text().contains("All Episodes", true)
            })?.attr("href")?.let { fixUrl(it) }
                ?.takeIf { it.isNotBlank() && !it.contains("-episode-", true) }
                ?: url.replace(Regex("(?i)-episode-\\d+.*$"), "/")
        } else url

        val seriesDocument = if (seriesUrl != url) {
            com.crazyslasher.common.cancellableRunCatching { app.get(seriesUrl, referer = mainUrl).document }.getOrNull() ?: document
        } else document

        // The series page can lag behind the episode post's own archive.
        // LMANIME's Beyond Time's Gaze page, for example, lists only 39 entries
        // while the Episode 52 post exposes the complete 1–52 archive. Merge both
        // sources so a stale series page cannot truncate the CloudStream season.
        val archiveEpisodes = parseEpisodes(seriesDocument, seriesUrl)
        val postArchiveEpisodes = if (isEpisode && document !== seriesDocument) {
            parseEpisodes(document, url)
        } else emptyList()
        val episodes = (archiveEpisodes + postArchiveEpisodes)
            .distinctBy { it.episode ?: it.data }
            .sortedBy { it.episode ?: Int.MAX_VALUE }
        val title = pageTitle(seriesDocument)
            .replace(Regex("(?i)\\s+Episode\\s+\\d+.*$"), "")
            .trim()
        val image = poster(seriesDocument) ?: poster(document)
        val plot = seriesDocument.selectFirst("div.desc.mindes, .bixbox.synp .entry-content, div.desc p")
            ?.text()?.trim()
        val year = Regex("\\b(?:19|20)\\d{2}\\b")
            .find(seriesDocument.select(".single-info .spe span, .bigcontent .infox .spe span").text())
            ?.value?.toIntOrNull()

        val declaredMovie = Regex("(?i)\\bMovie\\b").containsMatchIn(
            seriesDocument.select(".typez, .type, .anime-type, .single-info .spe span").text()
        ) || url.contains("/movie/", true)
        if (episodes.isNotEmpty() || !declaredMovie) {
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

        // Primary player: LMANIME currently embeds Dailymotion's geo player.
        document.select(
            "#player iframe[src], #player iframe[data-src], .player-embed iframe[src], .player-embed iframe[data-src], " +
                ".video-player iframe[src], .video-player iframe[data-src], iframe[src*='dailymotion'], " +
                "iframe[data-src*='dailymotion']"
        ).filterNot { it.isPlayerNoise() }.forEach { frame ->
            val src = frame.attr("src").ifBlank { frame.attr("data-src") }.trim()
            fixUrlNull(src)?.let { embedUrls.add(it) }
        }

        // Do not treat links under Download headings as streaming players. The site
        // currently labels Vidhide/MP4Upload there as DL-only; actual mirrors are
        // collected from the explicit mirror selector below, while the real player
        // iframe above remains the primary streaming source.

        // LMANIME's mirror menu stores either a URL or Base64-encoded embed HTML.
        // Prefer English and multisub entries so the extension doesn't return unrelated dubs.
        document.select("select.mirror > option[data-index], ul.mirror a[data-em]").filterNot { it.isPlayerNoise() }.forEach { mirror ->
            val language = mirror.text().trim()
            if (!language.contains("English", true) && !language.contains("Multisub", true)) {
                return@forEach
            }
            val encoded = if (mirror.tagName() == "option") mirror.attr("value")
                else mirror.attr("data-em")
            if (encoded.isBlank()) return@forEach

            val embed = com.crazyslasher.common.cancellableRunCatching {
                val mirrorDocument = if (encoded.startsWith("http", true)) {
                    app.get(encoded, referer = data, timeout = 8).document
                } else {
                    val html = String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
                    Jsoup.parse(html, mainUrl)
                }
                val element = mirrorDocument.select(
                    "iframe[src], iframe[data-src], meta[itemprop=embedUrl][content]"
                ).firstOrNull { !it.isPlayerNoise() } ?: return@cancellableRunCatching null
                val raw = if (element.tagName() == "meta") element.attr("content")
                    else element.attr("src").ifBlank { element.attr("data-src") }
                fixUrlNull(raw)
            }.getOrNull()
            if (embed != null) embedUrls.add(embed)
        }

        found = com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
            embedUrls.toList(),
            subtitleCallback,
            callback,
            maxConcurrent = 4
        ) { embed, subtitles, links ->
            val directDailymotion = if (
                embed.contains("dailymotion.com", true) || embed.contains("dai.ly", true)
            ) loadDailymotionLinks(embed, subtitles, links) else false
            directDailymotion || com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorWithEmission(
                embed,
                referer = data,
                subtitleCallback = subtitles,
                callback = links
            )
        }

        document.select("video[src], video source[src]").filterNot { it.isPlayerNoise() }.forEach { element ->
            val src = element.attr("src").trim()
            if (src.isBlank()) return@forEach
            val fixed = fixUrl(src)
            val type = if (fixed.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            callback(newExtractorLink(name, name, fixed, type) { referer = data })
            found = true
        }
        return found || privateIdResolved
    }
}
