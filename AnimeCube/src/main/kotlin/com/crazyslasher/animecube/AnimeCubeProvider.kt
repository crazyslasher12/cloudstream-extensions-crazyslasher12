package com.crazyslasher.animecube

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

class AnimeCubeProvider : MainAPI() {
    override var mainUrl = "https://animecube.live"
    override var name = "AnimeCube"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
    override val mainPage = listOf(
        MainPageData("Latest Donghua", "latest", true),
        MainPageData("Popular", "popular", true),
        MainPageData("All Donghua", "catalogue", true)
    )

    private fun abs(raw: String, base: String = mainUrl): String? {
        val value = raw.trim().replace("&amp;", "&")
        if (value.isBlank() || value.startsWith("#") || value.startsWith("javascript:", true) || value.startsWith("data:", true)) return null
        return runCatching { URI(base).resolve(value).toString() }.getOrNull()
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    private fun clean(raw: String): String = raw
        .replace(Regex("(?i)\\s*[-|:]\\s*(?:EP|Episode)\\s*#?\\d+.*$"), "")
        .replace(Regex("(?i)\\s*[-|:]\\s*Watch Online\\s*\\|\\s*Anime Cube.*$"), "")
        .replace(Regex("\\s+"), " ").trim()

    private fun Element.poster(base: String): String? {
        val img = selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "src", "srcset")
            .firstNotNullOfOrNull { img.attr(it).substringBefore(",").substringBefore(" ").takeIf { v -> v.isNotBlank() } }
            ?: return null
        return abs(raw, base)
    }

    private fun cards(doc: org.jsoup.nodes.Document, base: String): List<SearchResponse> {
        val out = linkedMapOf<String, SearchResponse>()
        for (a in doc.select("a[href^=/anime/],a[href*='animecube.live/anime/']")) {
            val url = abs(a.attr("href"), base) ?: continue
            val path = runCatching { URI(url).path.orEmpty().trimEnd('/') }.getOrDefault("")
            if (!path.startsWith("/anime/") || path.count { it == '/' } != 2) continue
            val card = a.parents().firstOrNull { it.select("img").isNotEmpty() && it.text().length < 1200 } ?: a
            val raw = a.attr("title").ifBlank { card.selectFirst("h2,h3,h4")?.text().orEmpty() }
                .ifBlank { a.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }.orEmpty() }
                .ifBlank { a.text() }
            val title = clean(raw)
            if (title.isBlank() || title.length > 160 || title.equals("Anime Cube", true)) continue
            out.putIfAbsent(url, newAnimeSearchResponse(title, url, TvType.Anime) {
                posterUrl = card.poster(base)
                addDubStatus(dubExist = false, subExist = true)
            })
        }
        return out.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = when (request.data) {
            "latest" -> if (page == 1) mainUrl + "/" else mainUrl + "/?page=" + page + "&sort=latest"
            "popular" -> mainUrl + "/?sort=popular&page=" + page
            else -> mainUrl + "/anime?page=" + page
        }
        val doc = app.get(url, referer = mainUrl).document
        val items = cards(doc, url)
        return newHomePageResponse(request.name, items, hasNext = doc.selectFirst("a[rel=next],a.next,button[aria-label*=Next]") != null)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        for (url in listOf(mainUrl + "/?s=" + q, mainUrl + "/search?q=" + q, mainUrl + "/anime?search=" + q)) {
            val found = runCatching { cards(app.get(url, referer = mainUrl).document, url) }.getOrDefault(emptyList())
            if (found.isNotEmpty()) return found.distinctBy { it.url }
        }
        return emptyList()
    }
    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun epNo(raw: String): Int? =
        Regex("(?i)(?:episode|ep)[- _#]*(\\d{1,4})").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("^\\s*(\\d{1,4})\\s*$").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun episodes(doc: org.jsoup.nodes.Document, page: String): List<Episode> {
        val found = linkedMapOf<String, Int>()
        doc.select("a[href],button[data-href],button[data-url],a[data-href],a[data-url]").forEach { node ->
            val raw = listOf("href", "data-href", "data-url").firstNotNullOfOrNull { node.attr(it).takeIf { v -> v.isNotBlank() } } ?: return@forEach
            val url = abs(raw, page) ?: return@forEach
            val label = listOf(node.text(), node.attr("aria-label"), node.attr("title"), node.attr("data-episode"), url).joinToString(" ")
            val n = epNo(label) ?: return@forEach
            val host = runCatching { URI(url).host }.getOrNull()
            if (host == URI(mainUrl).host && URI(url).path.orEmpty().startsWith("/anime/")) found[url] = n
        }
        return found.entries.sortedBy { it.value }.map { (url, n) ->
            newEpisode(url) { name = "Episode " + n; episode = n }
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val page = abs(url) ?: return null
        val doc = app.get(page, referer = mainUrl).document
        val rawTitle = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim() ?: return null
        val title = clean(rawTitle).ifBlank { rawTitle }
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.isNotBlank() } ?: doc.selectFirst("img")?.attr("src")
        val plot = doc.selectFirst("meta[name=description]")?.attr("content") ?: doc.selectFirst("main p,article p")?.text()
        val eps = episodes(doc, page)
        val number = epNo(rawTitle) ?: epNo(page)
        val list = if (eps.isNotEmpty()) eps else if (number != null) listOf(newEpisode(page) { name = "Episode " + number; episode = number }) else emptyList()
        return newTvSeriesLoadResponse(title, page, TvType.Anime, list) {
            posterUrl = abs(poster.orEmpty(), page)
            this.plot = plot
        }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val page = abs(data) ?: return false
        val doc = app.get(page, referer = mainUrl).document
        val urls = linkedSetOf<String>()
        doc.select("iframe[src],iframe[data-src],video[src],source[src],embed[src],a[href],button,[data-src],[data-url],[data-embed],[data-player]").forEach { node ->
            val context = (listOf(node) + node.parents()).any { p ->
                Regex("(?i)(player|server|embed|video)").containsMatchIn(p.id() + " " + p.className())
            }
            if (node.tagName() !in setOf("iframe", "video", "source", "embed") && !context) return@forEach
            for (key in listOf("src", "data-src", "data-url", "data-embed", "data-player", "href")) {
                abs(node.attr(key), page)?.let { if (it != page && !it.contains("animecube.live/anime/")) urls.add(it) }
            }
        }
        doc.select("script").forEach { script ->
            val body = script.data().ifBlank { script.html() }.replace("\\/", "/")
            Regex("""(?i)(?:https?:)?//[^\s"'<>]+""").findAll(body).forEach { match ->
                abs(match.value, page)?.let { if (!it.contains("animecube.live/anime/") && !it.contains("google-analytics")) urls.add(it) }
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
