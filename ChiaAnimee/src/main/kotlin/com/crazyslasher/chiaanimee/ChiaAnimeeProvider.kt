package com.crazyslasher.chiaanimee

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

class ChiaAnimeeProvider : MainAPI() {
    override var mainUrl = "https://chiaanimee.com"
    override var name = "ChiaAnimee"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
    override val mainPage = listOf(
        MainPageData("Latest Episodes", "latest", false),
        MainPageData("Popular Anime", "popular", false),
        MainPageData("Anime Catalogue", "catalogue", false)
    )

    private fun absolute(raw: String, base: String = mainUrl): String? {
        val value = raw.trim().replace("&amp;", "&").replace("\\/", "/")
        if (value.isBlank() || value.startsWith("#") ||
            value.startsWith("javascript:", true) || value.startsWith("data:", true)
        ) return null
        return runCatching { URI(base).resolve(value).toString() }
            .getOrNull()?.takeIf { it.startsWith("http", true) }
    }

    private fun cleanTitle(raw: String): String = raw
        .replace(Regex("(?i)\\s*(?:[-|:]\\s*)?episode\\s*\\d+(?:\\.\\d+)?(?:\\s*english subtitles?)?\\s*$"), "")
        .replace(Regex("(?i)^\\s*(?:watch\\s*)?"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun Element.cardTitle(): String {
        val image = selectFirst("img")
        return selectFirst(".tt,.title,.entry-title,.post-title,h2,h3,h4")
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: image?.attr("alt")?.takeIf { it.isNotBlank() }
            ?: image?.attr("title")?.takeIf { it.isNotBlank() }
            ?: selectFirst("a[title]")?.attr("title")?.takeIf { it.isNotBlank() }
            ?: selectFirst("a")?.text()?.trim().orEmpty()
    }

    private fun Element.poster(base: String): String? {
        val image = selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "data-lazy-srcset", "src")
            .asSequence().map { image.attr(it).substringBefore(" ") }
            .firstOrNull { it.isNotBlank() && !it.startsWith("data:") } ?: return null
        return absolute(raw, base)
    }

    private fun isEpisodeUrl(url: String): Boolean =
        Regex("(?i)(?:-episode-|/episode/|/ep-)\\d+").containsMatchIn(url)

    private fun catalogue(document: org.jsoup.nodes.Document, base: String): List<SearchResponse> {
        val selectors = listOf(
            ".listupd article", ".listupd .bs", ".listupd .bsx", ".listupd .item",
            ".anime-list article", ".anime-card", ".items article", "article"
        )
        val cards = selectors.firstNotNullOfOrNull { selector ->
            document.select(selector).takeIf { it.isNotEmpty() }
        } ?: document.select("a[href]").mapNotNull { it.parent() }
        val results = linkedMapOf<String, SearchResponse>()
        for (card in cards) {
            val anchor = card.selectFirst("a[href]") ?: if (card.tagName() == "a") card else continue
            val href = absolute(anchor.attr("href"), base) ?: continue
            if (!href.startsWith(mainUrl, true) || href.contains("/tag/") ||
                href.contains("/genre/") || href.contains("/category/") ||
                href.contains("/author/") || href.contains("/page/")
            ) continue
            val rawTitle = card.cardTitle().ifBlank { anchor.attr("title").ifBlank { anchor.text() } }
            val title = cleanTitle(rawTitle)
            if (title.length < 2 || title.length > 180) continue
            val movie = title.contains("movie", true) ||
                card.text().contains("movie", true)
            results.putIfAbsent(href, newAnimeSearchResponse(
                title, href, if (movie) TvType.AnimeMovie else TvType.Anime
            ) {
                posterUrl = card.poster(base)
                addDubStatus(dubExist = false, subExist = true)
            })
        }
        return results.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = when (request.data) {
            "latest" -> if (page == 1) "$mainUrl/" else "$mainUrl/page/$page/"
            "popular" -> if (page == 1) "$mainUrl/?s=" else "$mainUrl/page/$page/?s="
            else -> if (page == 1) "$mainUrl/anime/" else "$mainUrl/anime/page/$page/"
        }
        val document = app.get(target, referer = mainUrl).document
        val section = when (request.data) {
            "latest" -> listOf("Latest Episodes", "Latest Release", "Recently Updated")
            "popular" -> listOf("Popular Anime", "Most Popular", "Popular")
            else -> emptyList()
        }
        val scoped = if (section.isEmpty()) null else document.select(
            "section,.bixbox,.widget,.home-section,.listupd,.widget-content"
        ).firstOrNull { node ->
            node.selectFirst("h1,h2,h3,h4,.section-title,.widget-title")
                ?.text()?.let { heading -> section.any { heading.contains(it, true) } } == true
        }
        val items = catalogue(scoped ?: document, target)
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty() &&
            (document.selectFirst("a.next,a[rel=next],.pagination a") != null || items.size >= 12))
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val attempts = listOf("$mainUrl/?s=$encoded", "$mainUrl/search/$encoded/")
        for (target in attempts) {
            val results = runCatching {
                catalogue(app.get(target, referer = mainUrl).document, target)
            }.getOrDefault(emptyList())
            if (results.isNotEmpty()) return results.distinctBy { it.url }
        }
        return emptyList()
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun episodeNumber(url: String, label: String): Int? =
        Regex("(?i)(?:episode|ep)[^0-9]*(\\d+)").find("$label $url")
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("(?i)-(?:episode|ep)-(\\d+)").find(url)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun episodeEntries(document: org.jsoup.nodes.Document, pageUrl: String): List<Episode> {
        val candidates = document.select(
            ".episodelist a[href],.eplister a[href],.episode-list a[href]," +
                ".episodes-list a[href],.ep-list a[href],.list-episode a[href]," +
                ".anime-episode a[href],.episodes a[href],a[href*='-episode-'],a[href*='/episode/']"
        ).ifEmpty { document.select("a[href]") }
        val out = linkedMapOf<String, Episode>()
        for (anchor in candidates) {
            val href = absolute(anchor.attr("href"), pageUrl) ?: continue
            if (!href.startsWith(mainUrl, true) || href == pageUrl) continue
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
            val number = episodeNumber(href, label) ?: continue
            if (number < 1) continue
            out.putIfAbsent(href, newEpisode(href) {
                name = "Episode $number"
                episode = number
                season = 1
            })
        }
        return out.values.sortedBy { it.episode ?: Int.MAX_VALUE }
    }

    override suspend fun load(url: String): LoadResponse {
        val pageUrl = absolute(url) ?: url
        val document = app.get(pageUrl, referer = mainUrl).document
        val rawTitle = document.selectFirst("h1.entry-title,h1.post-title,h1")
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: pageUrl.substringAfterLast("/").replace("-", " ")
        val episodePage = isEpisodeUrl(pageUrl) || episodeNumber(pageUrl, rawTitle) != null
        val seriesUrl = if (episodePage) {
            val stripped = pageUrl.replace(Regex("(?i)-episode-\\d+.*?(?=/|$)"), "")
                .replace(Regex("(?i)-ep-\\d+.*?(?=/|$)"), "").trimEnd('/')
            stripped.takeIf { it != pageUrl && it.startsWith(mainUrl) } ?: pageUrl
        } else pageUrl
        val seriesDocument = if (seriesUrl != pageUrl) {
            runCatching { app.get(seriesUrl, referer = pageUrl).document }.getOrNull() ?: document
        } else document
        val seriesTitle = cleanTitle(
            seriesDocument.selectFirst("h1.entry-title,h1.post-title,h1")
                ?.text()?.trim().orEmpty().ifBlank { rawTitle }
        )
        val episodes = (episodeEntries(seriesDocument, seriesUrl) +
            if (seriesDocument !== document) episodeEntries(document, pageUrl) else emptyList())
            .distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }
            .ifEmpty {
                if (episodePage) listOf(newEpisode(pageUrl) {
                    val number = episodeNumber(pageUrl, rawTitle)
                    name = number?.let { "Episode $it" } ?: "Episode"
                    episode = number
                    season = 1
                }) else emptyList()
            }
        val poster = seriesDocument.selectFirst("meta[property=og:image]")?.attr("content")
            ?.let { absolute(it, seriesUrl) }
            ?: seriesDocument.selectFirst(".thumb img,.poster img")?.let {
                absolute(it.attr("data-src").ifBlank { it.attr("src") }, seriesUrl)
            }
        val plot = seriesDocument.selectFirst(".entry-content,.description,.desc,.synopsis")
            ?.text()?.trim()
        if (episodes.isNotEmpty()) return newTvSeriesLoadResponse(
            seriesTitle, seriesUrl, TvType.Anime, episodes
        ) {
            posterUrl = poster
            this.plot = plot
        }
        return newMovieLoadResponse(seriesTitle, pageUrl, TvType.AnimeMovie, pageUrl) {
            posterUrl = poster
            this.plot = plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = absolute(data) ?: return false
        val document = app.get(pageUrl, referer = mainUrl).document
        val candidates = linkedSetOf<String>()
        val playerSelectors = "iframe,video,source,embed,object,select option," +
            "[data-src],[data-url],[data-embed],[data-link],[data-video],[data-server]," +
            "[data-player],[data-iframe],[onclick]"
        document.select(playerSelectors).forEach { node ->
            listOf(
                "src", "data-src", "data-lazy-src", "data-url", "data-embed",
                "data-link", "data-video", "data-server", "data-player",
                "data-iframe", "value", "href", "onclick"
            ).forEach { key ->
                absolute(node.attr(key), pageUrl)?.let(candidates::add)
            }
        }
        document.select("script").forEach { script ->
            val source = script.data().ifBlank { script.html() }
                .replace("\\/", "/").replace("&amp;", "&")
            Regex("""(?i)(?:https?:)?//[^\s"'<>]+""").findAll(source).forEach { match ->
                absolute(match.value.trimEnd(')', ',', ';'), pageUrl)?.let(candidates::add)
            }
        }
        var found = false
        for (embed in candidates) {
            val host = runCatching { URI(embed).host.orEmpty().lowercase() }.getOrDefault("")
            if (host.isBlank() || host.contains("chiaanimee.com")) continue
            val directType = when {
                Regex("""(?i)\.m3u8(?:$|[?#])""").containsMatchIn(embed) -> ExtractorLinkType.M3U8
                Regex("""(?i)\.(?:mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(embed) -> ExtractorLinkType.VIDEO
                else -> null
            }
            if (directType != null) {
                callback(newExtractorLink(name, name, embed, directType) { referer = pageUrl })
                found = true
            } else {
                found = runCatching {
                    loadExtractor(embed, referer = pageUrl, subtitleCallback = subtitleCallback) {
                        callback(it)
                        found = true
                    }
                }.getOrDefault(false) || found
            }
        }
        return found
    }
}
