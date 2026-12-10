package com.crazyslasher.topdonghua

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URLEncoder

class TopDonghuaProvider : MainAPI() {
    override var mainUrl = "https://topdonghua.com"
    override var name = "TopDonghua"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
    override val mainPage = listOf(
        MainPageData("Hot Series", "hot", false),
        MainPageData("Recently Updated", "recent", false),
        MainPageData("Ongoing", "ongoing", false),
        MainPageData("Upcoming", "upcoming", false),
        MainPageData("Completed", "completed", false),
        MainPageData("Popular Anime", "popular", false)
    )

    private fun Element.toCard(): SearchResponse? {
        val a = if (tagName() == "a" && attr("href").contains("/anime/")) this
            else selectFirst("a[href*='/anime/'], a[href*='/watch/']") ?: return null
        val href = fixUrlNull(a.attr("href")) ?: return null
        val title = (selectFirst(".film-name, .dynamic-name, .name, h3, h2")?.text()
            ?: a.attr("title").ifBlank { a.text() }).trim()
            .replace(Regex("(?i)\\s+episode\\s+\\d+.*$"), "")
        if (title.isBlank()) return null
        val img = selectFirst("img")
        val raw = img?.attr("data-src")?.takeIf { it.isNotBlank() }
            ?: img?.attr("data-lazy-src")?.takeIf { it.isNotBlank() }
            ?: img?.attr("src")
        val movie = title.contains("movie", true) || a.text().contains("MOVIE", true)
        return newAnimeSearchResponse(title, href, if (movie) TvType.AnimeMovie else TvType.Anime) {
            posterUrl = raw?.let { fixUrlNull(it) }
            addDubStatus(dubExist = false, subExist = true)
        }
    }

    private fun org.jsoup.nodes.Document.results(): List<SearchResponse> {
        val cards = select(".flw-item, .film_list-wrap .item, .film-item, .anime-card, article")
        val items = if (cards.isNotEmpty()) cards.mapNotNull { it.toCard() }
            else select("a[href*='/anime/']").mapNotNull { it.toCard() }
        return items.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val path = when (request.data) {
            "ongoing" -> "/ongoing"
            "upcoming" -> "/upcoming"
            "completed" -> "/completed"
            "popular" -> "/popular"
            else -> "/"
        }
        val target = if (page == 1) mainUrl + path else mainUrl + path + "?page=" + page
        val doc = app.get(target, referer = mainUrl).document
        val rows = mutableListOf<HomePageList>()
        if (request.data == "hot" || request.data == "recent") {
            doc.select("section, .block_area, .block, .tab-content").forEach { section ->
                val heading = section.selectFirst("h2, h3, .cat-heading")?.text()?.trim().orEmpty()
                val items = section.select(".flw-item, .item, article").mapNotNull { it.toCard() }.distinctBy { it.url }
                if (heading.isNotBlank() && items.isNotEmpty()) rows.add(HomePageList(heading, items))
            }
        }
        if (rows.isNotEmpty()) return newHomePageResponse(rows, hasNext = page < 5)
        val items = doc.results()
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        for (target in listOf("$mainUrl/search?keyword=$q", "$mainUrl/?s=$q")) {
            val doc = runCatching { app.get(target, referer = mainUrl).document }.getOrNull() ?: continue
            val found = doc.results()
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }
    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun org.jsoup.nodes.Document.episodes(): List<Episode> =
        select("a[href*='/watch/'], a[href*='-episode-']").mapNotNull { a ->
            val href = fixUrlNull(a.attr("href")) ?: return@mapNotNull null
            val label = a.text().trim().ifBlank { a.attr("title").trim() }
            val number = Regex("(?i)episode[- /]*(\\d+)").find(href)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("(?i)episode\\s*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()
            newEpisode(href) { name = label.ifBlank { number?.let { "Episode $it" } ?: "Episode" }; episode = number }
        }.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url, referer = mainUrl).document
        val episodePage = url.contains("/watch/") || url.contains("-episode-")
        val rawTitle = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim() ?: "TopDonghua"
        val title = rawTitle.replace(Regex("(?i)\\s+episode\\s+\\d+.*$"), "").trim()
        val seriesLink = doc.selectFirst("a[href*='/anime/']")?.attr("href")?.let { fixUrl(it) }
        val seriesUrl = if (episodePage && seriesLink != null) seriesLink else url
        val seriesDoc = if (episodePage && seriesUrl != url) runCatching { app.get(seriesUrl, referer = mainUrl).document }.getOrNull() ?: doc else doc
        val eps = seriesDoc.episodes().ifEmpty { doc.episodes() }
        val rawImage = seriesDoc.selectFirst("meta[property=og:image]")?.attr("content")
            ?: seriesDoc.selectFirst(".film-poster img, .detail-poster img")?.let { it.attr("data-src").ifBlank { it.attr("src") } }
        val image = rawImage?.let { fixUrlNull(it) }
        val plot = seriesDoc.selectFirst(".description, .film-description, .detail-content")?.text()?.trim()
        if (eps.isNotEmpty()) return newTvSeriesLoadResponse(title, seriesUrl, TvType.Anime, eps) { posterUrl = image; this.plot = plot }
        return newMovieLoadResponse(title, url, TvType.AnimeMovie, url) { posterUrl = image; this.plot = plot }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val doc = app.get(data, referer = mainUrl).document
        val embeds = linkedSetOf<String>()
        doc.select("iframe[src], iframe[data-src], iframe[data-lazy-src], video[src], video source[src]").forEach { el ->
            val raw = el.attr("src").ifBlank { el.attr("data-src") }.ifBlank { el.attr("data-lazy-src") }
            fixUrlNull(raw)?.let { embeds.add(it) }
        }
        doc.select("[data-src], [data-embed], [data-video], [data-url]").forEach { el ->
            listOf("data-src", "data-embed", "data-video", "data-url").forEach { key ->
                val raw = el.attr(key).trim()
                if (raw.startsWith("http", true)) fixUrlNull(raw)?.let { embeds.add(it) }
            }
        }
        var found = false
        embeds.forEach { embed -> runCatching { loadExtractor(embed, data, subtitleCallback) { link -> found = true; callback(link) } } }
        return found
    }
}