package com.crazyslasher.anime4i

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

class Anime4iProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
 ) != null

    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null

    override var mainUrl = "https://anime4i.com"
    override var name = "Anime4i"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override var sequentialMainPage = true
    override var sequentialMainPageDelay = 250L
    override var sequentialMainPageScrollDelay = 200L
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
    override val mainPage = listOf(
        MainPageData("Latest Episodes", "latest", false),
        MainPageData("Popular Today", "popular", false),
        MainPageData("Full Catalogue (A–Z)", "catalogue", false)
    )

    private fun Element.imageUrl(): String? {
        val img = select("img").firstOrNull { !it.isCommunityElement() } ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { key ->
                img.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return fixUrlNull(raw)
    }

    private fun Element.toAnimeResult(): SearchResponse? {
        if (isCommunityElement()) return null
        val anchor = if (tagName() == "a") this else selectFirst("a[href]") ?: return null
        val href = fixUrlNull(anchor.attr("href")) ?: return null
        if (!href.startsWith(mainUrl, true) || href.contains("/genre/") || href.contains("/tag/")) return null
        val title = anchor.attr("title").ifBlank { anchor.text() }.replace(Regex("\\s+"), " ").trim()
        if (title.isBlank() || title.length < 2) return null
        val cleanTitle = title
            .replace(Regex("(?i)^((ONA|OVA|Completed)\\s+)?Ep\\s+\\d+\\s+"), "")
            .replace(Regex("(?i)\\s+Episode\\s+\\d+\\s+English Subtitles$"), "").trim()
        if (cleanTitle.isBlank()) return null
        val isMovie = title.contains("Movie", true) ||
            anchor.closest("article")?.text()?.contains("Movie", true) == true
        return newAnimeSearchResponse(cleanTitle, href, if (isMovie) TvType.AnimeMovie else TvType.Anime) {
            posterUrl = this@toAnimeResult.imageUrl()
            addDubStatus(dubExist = false, subExist = true)
        }
    }

    private fun Element.catalogueCards(): List<SearchResponse> {
        val selectors = listOf(".listupd article", ".listupd .bs", ".listupd .bsx", ".anime-list article")
        val cards = selectors.firstNotNullOfOrNull { select(it).takeIf { found -> found.isNotEmpty() } } ?: emptyList()
        return cards.mapNotNull { it.toAnimeResult() }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = when (request.data) {
            "latest" -> if (page == 1) "$mainUrl/" else "$mainUrl/anime?order=update&page=$page&status=&type="
            "popular" -> "$mainUrl/anime?order=popular" + if (page > 1) "&page=$page" else ""
            else -> if (page == 1) "$mainUrl/az-lists" else "$mainUrl/az-lists/page/$page"
        }
        val document = app.get(target, referer = mainUrl).document
        if (request.data == "latest" || request.data == "popular") {
            val needle = if (request.data == "latest") "Latest Release" else "Popular Today"
            val section = document.select("section, .bixbox, .widget, .home-section")
                .firstOrNull { it.selectFirst("h2,h3,h4")?.text()?.contains(needle, true) == true }
            val items = (section ?: document).catalogueCards()
            if (items.isNotEmpty()) return newHomePageResponse(request.name, items, hasNext = (section ?: document).selectFirst("a.next, a[rel=next]") != null)
        }
        val items = document.catalogueCards()
        return newHomePageResponse(request.name, items, hasNext = document.selectFirst("a.next, a[rel=next]") != null)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return app.get("$mainUrl/?s=$encoded", referer = mainUrl).document.catalogueCards()
    }
    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun title(document: Document): String =
        document.selectFirst("h1.entry-title, h1")?.text()?.trim()
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: "Anime4i"

    private fun poster(document: Document): String? {
        val node = document.selectFirst(".thumb img, .bigcontent img, .anime-poster img, meta[property=og:image]") ?: return null
        val raw = if (node.tagName() == "meta") node.attr("content")
            else node.attr("data-src").ifBlank { node.attr("src") }
        return raw.takeIf { it.isNotBlank() }?.let { fixUrlNull(it) }
    }

    private fun episodeNumber(url: String, label: String): Int? =
        Regex("(?i)episode[-\\s]*(\\d+)").find("$url $label")?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("(?i)(?:^|\\s)Ep\\s*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()

    private fun parseEpisodes(document: Document, seriesUrl: String): List<Episode> {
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
        val selectors = ".episodelist a[href], .eplister a[href], .episode-list a[href], " +
            ".episodes-list a[href], .ep-list a[href], .list-episode a[href], .anime-episode a[href], table a[href]"
        val scoped = document.select(selectors)
        val usingFallback = scoped.isEmpty()
        val candidates = scoped.ifEmpty { document.select("a[href]").filterNot { it.isCommunityElement() } }
        return candidates.mapNotNull { a ->
            if (a.isCommunityElement()) return@mapNotNull null
            val href = fixUrlNull(a.attr("href")) ?: return@mapNotNull null
            if (!href.startsWith(mainUrl, true)) return@mapNotNull null
            if (usingFallback && !belongsToSeries(href)) return@mapNotNull null
            val label = a.attr("title").ifBlank { a.text() }.replace(Regex("\\s+"), " ").trim()
            val number = episodeNumber(href, label) ?: return@mapNotNull null
            if (!href.contains("episode", true) && !label.contains("episode", true) && !label.startsWith("Ep ", true)) return@mapNotNull null
            newEpisode(href) {
                name = "Episode $number"
                episode = number
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }
    }

    private fun findSeriesUrl(document: Document, currentUrl: String): String {
        val explicit = document.select("a[href]").firstOrNull {
            !it.isCommunityElement() && (it.text().trim().equals("All Episodes", true) ||
                (it.closest(".breadcrumb") != null && it.attr("href").contains("/anime/")))
        }?.attr("href")?.let { fixUrlNull(it) }
        if (!explicit.isNullOrBlank() && explicit.contains("/anime/")) return explicit
        val slug = currentUrl.substringAfter(mainUrl).substringBefore("?")
            .replace(Regex("(?i)-episode-\\d+.*$"), "").trimEnd('/')
        return if (slug.startsWith("/anime/")) "$mainUrl$slug" else "$mainUrl/anime/" + slug.substringAfterLast('/')
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url, referer = mainUrl).document
        val episodePost = Regex("(?i)-episode-\\d+").containsMatchIn(url) ||
            Regex("(?i)Episode\\s+\\d+").containsMatchIn(title(document))
        val seriesUrl = if (episodePost) findSeriesUrl(document, url) else url
        val seriesDocument = if (seriesUrl != url)
            runCatching { app.get(seriesUrl, referer = url).document }.getOrNull() ?: document
        else document
        val seriesTitle = title(seriesDocument).replace(Regex("(?i)\\s+Episode\\s+\\d+.*$"), "").trim()
        val episodes = parseEpisodes(seriesDocument, seriesUrl).ifEmpty {
            if (episodePost) {
                val number = episodeNumber(url, title(document))
                listOf(newEpisode(url) {
                    name = if (number != null) "Episode $number" else title(document)
                    episode = number
                })
            } else emptyList()
        }
        val image = poster(seriesDocument) ?: poster(document)
        val plot = seriesDocument.selectFirst(".entry-content, .synopsis, .description, .desc")?.text()?.trim()
        if (episodes.isNotEmpty()) return newTvSeriesLoadResponse(seriesTitle, seriesUrl, TvType.Anime, episodes) {
            posterUrl = image
            this.plot = plot
        }
        return newMovieLoadResponse(seriesTitle, url, TvType.AnimeMovie, url) {
            posterUrl = image
            this.plot = plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data, referer = mainUrl).document
        val embeds = linkedSetOf<String>()
        document.select(
            "iframe[src], iframe[data-src], video[src], video source[src], select option, " +
                ".server a, .servers a, .mirror a, .player-list a, .player button, .server button, " +
                ".servers button, .mirror button, .player-list button, .player-options button, " +
                "[data-em], [data-embed], [data-url], [data-link], [data-src], " +
                "[data-iframe], [data-video], [data-server], [data-player], [onclick]"
        ).filterNot { it.isPlayerNoise() }.forEach { element ->
            val raw = listOf("src", "data-src", "data-em", "data-embed", "data-url", "data-link", "data-iframe", "data-video", "data-server", "data-player", "value", "href", "onclick")
                .firstNotNullOfOrNull { element.attr(it).trim().takeIf(String::isNotBlank) } ?: return@forEach
            if (raw.startsWith("http", true) || raw.startsWith("//") || raw.startsWith("/")) {
                fixUrlNull(raw)?.let { embeds.add(it) }
            } else {
                val decoded = runCatching { String(Base64.decode(raw, Base64.DEFAULT), Charsets.UTF_8) }.getOrNull().orEmpty()
                listOf(decoded, raw).filter(String::isNotBlank).forEach { payload ->
                    val parsed = Jsoup.parse(payload, data)
                    parsed.select("iframe[src], iframe[data-src], video[src], video source[src]").forEach { frame ->
                        val src = frame.attr("src").ifBlank { frame.attr("data-src") }
                        if (src.isNotBlank()) fixUrlNull(src)?.let { embeds.add(it) }
                    }
                    Regex("""https?://[^\s"'<>]+""").findAll(payload).forEach { match ->
                        val candidate = match.value.trimEnd(')', ';', ',')
                        if (Regex("""(?i)(dailymotion\.com|dai\.ly|rumble\.com|ok\.ru|odnoklassniki|filemoon|streamwish|streamtape|vidhide|vidmoly|filelions|mp4upload|dood|mixdrop|voe\.sx|streamsb|streamhub|gdriveplayer|googlevideo|mega\.nz|uqload|vidplay|mycloud|vidguard|streamruby)""").containsMatchIn(candidate))
                            fixUrlNull(candidate)?.let { embeds.add(it) }
                    }
                }
            }
        }
        Regex("""https?://[^\s"'<>]+""").findAll(document.html()).forEach { match ->
            val candidate = match.value.trimEnd(')', ';', ',')
            if (candidate.contains("dailymotion.com", true) || candidate.contains("geo.dailymotion.com", true) ||
                candidate.contains("ok.ru", true) || candidate.contains("odnoklassniki.ru", true))
                fixUrlNull(candidate)?.let { embeds.add(it) }
        }
        var found = false
        for (embed in embeds) runCatching {
            found = loadExtractor(embed, data, subtitleCallback) { link ->
                found = true
                callback(link)
            } || found
        }
        return found
    }
}
