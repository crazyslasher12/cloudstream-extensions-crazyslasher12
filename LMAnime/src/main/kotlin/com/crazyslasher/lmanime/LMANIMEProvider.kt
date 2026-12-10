package com.crazyslasher.lmanime

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URLEncoder

class LMANIMEProvider : MainAPI() {
    override var mainUrl = "https://lmanime.com"
    override var name = "LMANIME"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)

    override val mainPage = listOf(
        MainPageData("Latest Release", "latest", false),
        MainPageData("Popular", "anime/?status=&type=&order=popular", false),
        MainPageData("Ongoing", "ongoing/", false),
        MainPageData("Completed Series", "anime/?status=completed&type=&order=update", false),
        MainPageData("Upcoming", "upcoming/", false),
        MainPageData("Schedule", "schedule/", false),
        MainPageData("Anime List", "anime-list/", false)
    )

    private fun Element.poster(): String? {
        val img = selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { key ->
                img.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return fixUrlNull(raw)
    }

    private fun Element.toResult(): SearchResponse? {
        val anchor = selectFirst("a[itemprop=url]") ?: selectFirst("a[href]") ?: return null
        val href = fixUrlNull(anchor.attr("href")) ?: return null
        val titleBlock = selectFirst("div.tt")
        val title = titleBlock?.selectFirst("h2, h3")?.text()?.trim()
            ?.ifBlank { titleBlock.ownText().trim() }
            ?: anchor.attr("title").ifBlank { anchor.attr("oldtitle") }
        val cleanTitle = title.replace(Regex("(?i)\\s+Episode\\s+\\d+.*$"), "").trim()
        if (cleanTitle.isBlank()) return null

        val badge = selectFirst("span.epx")?.text()?.trim()
        val displayTitle = if (!badge.isNullOrBlank() &&
            !badge.equals("Ongoing", true) &&
            !badge.equals("Completed", true) &&
            !cleanTitle.contains(badge, true)
        ) "$cleanTitle $badge" else cleanTitle

        val typeText = selectFirst("div.typez")?.text()?.trim()
        val type = if (typeText.equals("Movie", true)) TvType.AnimeMovie else TvType.Anime
        return newAnimeSearchResponse(displayTitle, href, type) {
            posterUrl = this@toResult.poster()
            addDubStatus(dubExist = false, subExist = true)
        }
    }

    private fun cards(html: String): List<SearchResponse> =
        org.jsoup.Jsoup.parse(html, mainUrl)
            .select("article.bs")
            .mapNotNull { it.toResult() }
            .distinctBy { it.url }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = when (request.data) {
            "latest" -> if (page == 1) "$mainUrl/" else "$mainUrl/page/$page/"
            else -> {
                val path = request.data.trimStart('/')
                if (path.contains("?")) {
                    "$mainUrl/$path" + if (page > 1) "&page=$page" else ""
                } else {
                    "$mainUrl/" + path.trimEnd('/') + "/" + if (page > 1) "page/$page/" else ""
                }
            }
        }
        val document = app.get(target, referer = mainUrl).document

        if (request.data == "latest" && page == 1) {
            val rows = mutableListOf<HomePageList>()
            document.select("div.bixbox").forEach { section ->
                val heading = section.selectFirst("h2, h3")?.text()?.trim().orEmpty()
                if (heading.isBlank()) return@forEach

                if (heading.contains("Recommendation", true)) {
                    val tabs = section.select("div.tab-pane")
                    if (tabs.isNotEmpty()) {
                        tabs.forEach { tab ->
                            val tabId = tab.id()
                            val genre = document.selectFirst(".nav-tabs a[href='#$tabId']")
                                ?.text()?.trim()?.takeIf { it.isNotBlank() } ?: "Recommendation"
                            val items = tab.select("article.bs").mapNotNull { it.toResult() }
                            if (items.isNotEmpty()) rows.add(HomePageList(genre, items))
                        }
                    } else {
                        val items = section.select("article.bs").mapNotNull { it.toResult() }
                        if (items.isNotEmpty()) rows.add(HomePageList(heading, items))
                    }
                } else {
                    val items = section.select("article.bs").mapNotNull { it.toResult() }
                    if (items.isNotEmpty()) rows.add(HomePageList(heading, items))
                }
            }
            if (rows.isNotEmpty()) return newHomePageResponse(rows, hasNext = true)
        }

        val items = document.select("article.bs").mapNotNull { it.toResult() }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val document = app.get("$mainUrl/?s=$encoded", referer = mainUrl).document
        return document.select("article.bs").mapNotNull { it.toResult() }.distinctBy { it.url }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun episodeNumber(url: String, label: String): Int? =
        Regex("(?i)(?:episode|ep)[^0-9]*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("(?i)-episode-(\\d+)").find(url)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("^\\s*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()

    private fun parseEpisodes(document: org.jsoup.nodes.Document): List<Episode> {
        val links = document.select(
            "#singlepisode .episodelist ul li a, .episodelist ul li a, " +
                "div.bxcl ul li a, .eplister ul li a, #episodelist ul li a, " +
                "#episode-list a[href], .episode-list a[href], " +
                "#singlepisode a[href*='-episode-'], .episodelist a[href*='-episode-'], " +
                ".eplister a[href*='-episode-'], .bxcl a[href*='-episode-'], " +
                "#episodelist a[href*='-episode-']"
        )
        val episodeLinks = links.ifEmpty { document.select("a[href*='-episode-']") }
        return episodeLinks.mapNotNull { anchor ->
            val href = fixUrlNull(anchor.attr("href")) ?: return@mapNotNull null
            if (!href.contains("-episode-", true)) return@mapNotNull null
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
            val number = episodeNumber(href, label)
            newEpisode(href) {
                name = label.ifBlank { "Episode " + (number?.toString() ?: "?") }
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
        val raw = document.selectFirst(".bigcontent .thumb img, .single-info .thumb img")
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
            ) ?: document.select("a[href]").firstOrNull {
                it.text().contains("All Episodes", true)
            })?.attr("href")?.let { fixUrl(it) }
                ?.takeIf { it.isNotBlank() && !it.contains("-episode-", true) }
                ?: url.replace(Regex("(?i)-episode-\\d+.*$"), "/")
        } else url

        val seriesDocument = if (seriesUrl != url) {
            runCatching { app.get(seriesUrl, referer = mainUrl).document }.getOrNull() ?: document
        } else document

        val episodes = parseEpisodes(seriesDocument).ifEmpty { parseEpisodes(document) }
        val title = pageTitle(seriesDocument)
            .replace(Regex("(?i)\\s+Episode\\s+\\d+.*$"), "")
            .trim()
        val image = poster(seriesDocument) ?: poster(document)
        val plot = seriesDocument.selectFirst("div.desc.mindes, .bixbox.synp .entry-content, div.desc p")
            ?.text()?.trim()
        val year = Regex("\\b(?:19|20)\\d{2}\\b")
            .find(seriesDocument.select(".single-info .spe span, .bigcontent .infox .spe span").text())
            ?.value?.toIntOrNull()

        if (episodes.isNotEmpty()) {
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

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data, referer = mainUrl).document
        var found = false

        val frames = document.select(
            "#player iframe[src], .player-embed iframe[src], iframe[src*='dailymotion'], " +
                "iframe[data-src*='dailymotion']"
        )
        for (frame in frames) {
            val src = frame.attr("src").ifBlank { frame.attr("data-src") }.trim()
            if (src.isBlank()) continue
            runCatching {
                loadExtractor(fixUrl(src), data, subtitleCallback, callback)
                found = true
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
        return found
    }
}
