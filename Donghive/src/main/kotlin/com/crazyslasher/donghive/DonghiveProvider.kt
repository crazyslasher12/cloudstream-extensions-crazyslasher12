package com.crazyslasher.donghive

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

class DonghiveProvider : MainAPI() {
    override var mainUrl = "https://donghive.vip"
    override var name = "Donghive"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
    override val mainPage = listOf(
        MainPageData("Latest Episodes", "latest", true),
        MainPageData("Popular Today", "popular", true),
        MainPageData("Donghua Catalogue", "catalogue", true)
    )

    private fun abs(raw: String, base: String = mainUrl): String? {
        val value = raw.trim().replace("&amp;", "&")
        if (value.isBlank() || value.startsWith("#") || value.startsWith("javascript:", true) || value.startsWith("data:", true)) return null
        return runCatching { URI(base).resolve(value).toString() }.getOrNull()
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    private fun Element.poster(base: String): String? {
        val img = selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { img.attr(it).takeIf { v -> v.isNotBlank() } } ?: return null
        return abs(raw, base)
    }

    private fun clean(raw: String): String = raw
        .replace(Regex("(?i)^\\s*(?:ONA|OVA|Movie)\\s*"), "")
        .replace(Regex("(?i)\\s*(?:Episode|Ep)\\s*#?\\s*\\d+.*$"), "")
        .replace(Regex("(?i)\\s*Subtitle\\s+(?:Indonesia|Indo|English).*$"), "")
        .replace(Regex("\\s+"), " ").trim()

    private fun epNo(raw: String): Int? =
        Regex("(?i)(?:episode|ep)[- _#]*0*(\\d{1,4})").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("^\\s*0*(\\d{1,4})\\s*$").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun isEnglish(raw: String): Boolean = Regex("(?i)\\b(english\\s+sub|eng\\s+sub|multi\\s+sub)\\b").containsMatchIn(raw)

    private fun cards(doc: org.jsoup.nodes.Document, base: String, episodesOnly: Boolean = false): List<SearchResponse> {
        val out = linkedMapOf<String, SearchResponse>()
        val selectors = listOf(".listupd article", ".listupd .bs", ".listupd .bsx", ".anime-list article", "article")
        val nodes = selectors.firstNotNullOfOrNull { doc.select(it).takeIf { found -> found.isNotEmpty() } } ?: doc.select("a[href]")
        for (node in nodes) {
            val a = if (node.tagName() == "a") node else node.selectFirst("a[href]") ?: continue
            val url = abs(a.attr("href"), base) ?: continue
            if (URI(url).host != URI(mainUrl).host) continue
            val path = URI(url).path.orEmpty()
            if (path.contains("/category/") || path.contains("/tag/") || path.contains("/page/") || path.contains("/author/")) continue
            val raw = node.selectFirst(".tt,.entry-title,.post-title,h2,h3,h4")?.text().orEmpty()
                .ifBlank { a.attr("title") }.ifBlank { a.selectFirst("img")?.attr("alt").orEmpty() }.ifBlank { a.text() }
            val number = epNo(raw + " " + url)
            val episode = path.contains("episode", true) || number != null
            if (episodesOnly != episode) continue
            val title = clean(raw)
            if (title.isBlank() || title.length > 180) continue
            val resultTitle = if (episodesOnly && number != null) title + " - Episode " + number else title
            out.putIfAbsent(url, newAnimeSearchResponse(resultTitle, url, TvType.Anime) {
                posterUrl = node.poster(base)
                addDubStatus(dubExist = false, subExist = isEnglish(raw))
            })
        }
        return out.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = when (request.data) {
            "latest" -> if (page == 1) mainUrl + "/" else mainUrl + "/anime/?order=update&status=&type=&page=" + page
            "popular" -> if (page == 1) mainUrl + "/" else mainUrl + "/anime/?order=popular&status=&type=&page=" + page
            else -> mainUrl + "/anime/?order=update&status=&type=" + if (page > 1) "&page=" + page else ""
        }
        val doc = app.get(url, referer = mainUrl).document
        val heading = doc.select("h1,h2,h3,h4").firstOrNull {
            it.text().contains(if (request.data == "popular") "Popular Today" else "Latest Release", true)
        }
        val section = heading?.parents()?.firstOrNull { it.select("a[href*='episode']").size > 2 } ?: doc
        val items = when (request.data) {
            "latest", "popular" -> cards(section, url, episodesOnly = true)
            else -> cards(doc, url)
        }
        return newHomePageResponse(request.name, items, hasNext = doc.selectFirst("a.next,a[rel=next],.pagination a") != null)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val url = mainUrl + "/?s=" + URLEncoder.encode(query.trim(), "UTF-8")
        return cards(app.get(url, referer = mainUrl).document, url)
    }
    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val page = abs(url) ?: return null
        val doc = app.get(page, referer = mainUrl).document
        val rawTitle = doc.selectFirst("h1.entry-title,h1.post-title,h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim() ?: return null
        val number = epNo(rawTitle + " " + page)
        val seriesLink = doc.select("a[href]").firstOrNull { a ->
            val target = abs(a.attr("href"), page) ?: return@firstOrNull false
            target != page && !target.contains("-episode-") && clean(a.text()).isNotBlank() &&
                (rawTitle.contains(clean(a.text()), true) || a.text().contains("series", true))
        }
        val derived = if (number != null && page.contains("-episode-")) page.substringBeforeLast("-episode-").trimEnd('/') else page
        val seriesUrl = if (number == null) page else abs(seriesLink?.attr("href").orEmpty(), page) ?: derived
        val seriesDoc = if (seriesUrl == page) doc else runCatching { app.get(seriesUrl, referer = page).document }.getOrDefault(doc)
        val title = clean(seriesDoc.selectFirst("h1.entry-title,h1")?.text().orEmpty().ifBlank { rawTitle })
        val poster = seriesDoc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() } ?: seriesDoc.selectFirst(".thumb img,.poster img,.bigcover img,article img")?.attr("src")
        val plot = seriesDoc.selectFirst(".entry-content p,.synp p,.description p")?.text()
        val episodeNodes = seriesDoc.select(".eplister a[href],.episodelist a[href],.episode-list a[href],.episodes-list a[href],.list-episode a[href],a[href*='-episode-']")
        val eps = episodeNodes.mapNotNull { a ->
            val href = abs(a.attr("href"), seriesUrl) ?: return@mapNotNull null
            val n = epNo(a.attr("title") + " " + a.text() + " " + href) ?: return@mapNotNull null
            newEpisode(href) { name = "Episode " + n; episode = n }
        }.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }
        val english = isEnglish(rawTitle)
        val all = if (eps.isNotEmpty()) eps else if (number != null) listOf(newEpisode(page) { name = "Episode " + number; episode = number }) else emptyList()
        return newTvSeriesLoadResponse(title, seriesUrl, TvType.Anime, all) {
            posterUrl = abs(poster.orEmpty(), seriesUrl)
            this.plot = plot
            addDubStatus(dubExist = false, subExist = english)
        }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val page = abs(data) ?: return false
        val doc = app.get(page, referer = mainUrl).document
        val urls = linkedSetOf<String>()
        val selector = "iframe[src],iframe[data-src],video[src],source[src],embed[src],a[href],button,[data-src],[data-url],[data-embed],[data-em],[data-link],[data-iframe],[data-player],[data-server],[onclick]"
        doc.select(selector).forEach { node ->
            val context = (listOf(node) + node.parents()).any { p ->
                Regex("(?i)(player|server|mirror|embed|video)").containsMatchIn(p.id() + " " + p.className())
            }
            if (node.tagName() !in setOf("iframe", "video", "source", "embed") && !context) return@forEach
            for (key in listOf("src", "data-src", "data-url", "data-embed", "data-em", "data-link", "data-iframe", "data-player", "data-server", "href", "onclick")) {
                val raw = node.attr(key)
                abs(raw, page)?.let { if (it != page && !it.contains("donghive.vip/")) urls.add(it) }
                Regex("""https?://[^\s"'<>]+""").findAll(raw).forEach { m -> abs(m.value, page)?.let { urls.add(it) } }
            }
        }
        doc.select("script").forEach { script ->
            val body = script.data().ifBlank { script.html() }.replace("\\/", "/").replace("&amp;", "&")
            Regex("""https?://[^\s"'<>]+""").findAll(body).forEach { m ->
                abs(m.value, page)?.let { if (!it.contains("donghive.vip/")) urls.add(it) }
            }
        }
        var found = false
        for (candidate in urls) {
            try {
                val type = when {
                    candidate.contains(".m3u8", true) -> ExtractorLinkType.M3U8
                    candidate.contains(".mp4", true) -> ExtractorLinkType.VIDEO
                    else -> null
                }
                if (type != null) {
                    callback(newExtractorLink(name, name, candidate, type) { referer = page })
                    found = true
                } else {
                    com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorWithEmission(candidate, page, subtitleCallback) { found = true; callback(it) }
                }
            } catch (_: Exception) { }
        }
        return found
    }
}
