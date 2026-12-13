package com.crazyslasher.chiaanime

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

class ChiaAnimeProvider : MainAPI() {
    override var mainUrl = "https://chia-anime.in"
    override var name = "ChiaAnime"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.OVA, TvType.Movie)
    override val mainPage = mainPageOf(
        "" to "Latest Releases",
        "anime/list-mode/" to "Anime List"
    )

    private fun abs(value: String, base: String = mainUrl): String? {
        val raw = value.trim().replace("&amp;", "&")
        if (raw.isBlank() || raw.startsWith("#") || raw.startsWith("javascript:", true) || raw.startsWith("data:", true)) return null
        return runCatching { URI(base).resolve(raw).toString() }.getOrNull()?.takeIf { it.startsWith("http") }
    }

    private fun poster(card: Element, base: String): String? {
        val img = card.selectFirst("img") ?: return null
        return abs(listOf("data-src", "data-lazy-src", "data-original", "src").firstNotNullOfOrNull {
            img.attr(it).takeIf(String::isNotBlank)
        } ?: "", base)
    }

    private fun catalogue(html: String, pageUrl: String): List<SearchResponse> {
        val doc = org.jsoup.Jsoup.parse(html, pageUrl)
        val results = linkedMapOf<String, SearchResponse>()
        // Chia Anime uses /anime/<slug>/ for series and episode-specific routes separately.
        for (a in doc.select("a[href*='/anime/'],a[href*='-episode-']")) {
            val href = abs(a.attr("href"), pageUrl) ?: continue
            val path = URI(href).path.orEmpty()
            if (!Regex("""/anime/[^/?#]+/?$""").containsMatchIn(path) && !Regex("""[^/]+-episode-\d+/?$""").containsMatchIn(path)) continue
            val card = a.closest("article,li,.item,.anime-item,.bs,.anime-card,.list-item") ?: a.parent() ?: a
            val rawTitle = a.attr("title").ifBlank {
                card.selectFirst("h2,h3,.title,.name")?.text()?.trim().orEmpty().ifBlank { a.text().trim() }
            }
            var title = rawTitle
                .replace(Regex("""(?i)^(?:(?:tv|ona|completed|movie)\s+)*(?:ep\s*\d+\s+)?(?:sub|dub)\s+"""), "")
                .replace(Regex("""(?i)\s*(?:all episodes online free|watch online free).*$"""), "")
                .replace(Regex("""(?i)\s+episode\s+\d+.*$"""), "").trim()
            val words = title.split(Regex("""\s+"""))
            if (words.size >= 2 && words.size % 2 == 0 && words.take(words.size / 2).map { it.lowercase() } == words.drop(words.size / 2).map { it.lowercase() }) {
                title = words.take(words.size / 2).joinToString(" ")
            }
            if (title.isBlank() || title.length > 180 || results.containsKey(href)) continue
            results[href] = newAnimeSearchResponse(title, href) {
                posterUrl = poster(card, pageUrl)
                addDubStatus(dubExist = false, subExist = true)
            }
        }
        return results.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val route = request.data.trim('/')
        val url = when {
            page <= 1 && route.isBlank() -> "$mainUrl/"
            page <= 1 -> "$mainUrl/$route/"
            route.isBlank() -> "$mainUrl/page/$page/"
            else -> "$mainUrl/$route/page/$page/"
        }
        val doc = app.get(url, referer = mainUrl).document
        val items = catalogue(doc.toString(), url)
        return newHomePageResponse(request.name, items, doc.selectFirst("a.next,a[rel=next],.pagination a") != null || items.size >= 12)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        for (url in listOf("$mainUrl/?s=$q", "$mainUrl/search/$q/")) {
            val found = runCatching { catalogue(app.get(url, referer = mainUrl).text, url) }.getOrDefault(emptyList())
            if (found.isNotEmpty()) return found.distinctBy { it.url }
        }
        return emptyList()
    }

    override suspend fun quickSearch(query: String) = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = abs(url) ?: return null
        val doc = app.get(pageUrl, referer = mainUrl).document
        val heading = doc.selectFirst("h1")?.text()?.trim().orEmpty()
        if (heading.isBlank()) return null
        val seriesLink = doc.select("a[href*='/anime/']").firstOrNull { a ->
            Regex("""/anime/[^/?#]+/?$""").containsMatchIn(URI(abs(a.attr("href"), pageUrl) ?: pageUrl).path.orEmpty())
        }
        val isSeries = URI(pageUrl).path.orEmpty().contains("/anime/")
        val title = if (isSeries) heading else seriesLink?.text()?.trim()?.ifBlank { heading } ?: heading
        val posterUrl = abs(doc.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(), pageUrl)
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")
            ?: doc.selectFirst(".description,.synopsis,.entry-content")?.text()

        val episodeLinks = doc.select("a[href]").mapNotNull { a ->
            val href = abs(a.attr("href"), pageUrl) ?: return@mapNotNull null
            val path = URI(href).path.orEmpty()
            val label = a.text().trim().ifBlank { a.attr("title").trim() }
            val number = Regex("""(?i)(?:episode|ep)\s*[-#:]?\s*(\d+(?:\.\d+)?)""").find(label + " " + path)
                ?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.toInt()
                ?: Regex("""-(\d+)(?:/)?$""").find(path)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (number == null || !path.contains("episode", true) || href == pageUrl) return@mapNotNull null
            newEpisode(href) { name = "Episode $number"; episode = number }
        }.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }

        if (episodeLinks.isNotEmpty()) {
            return newTvSeriesLoadResponse(title, pageUrl, TvType.Anime, episodeLinks) {
                this.posterUrl = posterUrl
                this.plot = plot
            }
        }
        return newMovieLoadResponse(title, pageUrl, TvType.Anime, pageUrl) {
            this.posterUrl = posterUrl
            this.plot = plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val episodeUrl = abs(data) ?: return false
        val doc = app.get(episodeUrl, referer = mainUrl).document
        val candidates = linkedSetOf<String>()
        doc.select("iframe[src],iframe[data-src],video[src],source[src],[data-src],[data-url],[data-embed]").forEach { element ->
            listOf("src", "data-src", "data-url", "data-embed").forEach { key ->
                abs(element.attr(key), episodeUrl)?.let(candidates::add)
            }
        }
        val scriptText = doc.select("script").joinToString("\n") { it.data().ifBlank { it.html() } }.replace("\\/", "/")
        Regex("""https?://[^\s"'<>]+""").findAll(scriptText).forEach { match ->
            abs(match.value.trimEnd(')', ';', ','), episodeUrl)?.let(candidates::add)
        }

        var found = false
        val visited = mutableSetOf<String>()
        suspend fun resolve(candidate: String, depth: Int) {
            if (depth > 2 || !visited.add(candidate)) return
            try {
                if (loadExtractor(candidate, referer = episodeUrl, subtitleCallback, callback)) {
                    found = true
                    return
                }
                // Chia Anime's GogoAnime relay wraps the actual player in another iframe.
                val relay = app.get(candidate, referer = episodeUrl)
                val nested = relay.document.select("iframe[src],iframe[data-src],video[src],source[src]")
                for (node in nested) {
                    val next = abs(node.attr("src").ifBlank { node.attr("data-src") }, candidate) ?: continue
                    resolve(next, depth + 1)
                }
                val direct = relay.document.selectFirst("video source[src],video[src]")?.let {
                    abs(it.attr("src"), candidate)
                }
                if (direct != null && (direct.contains(".m3u8", true) || direct.contains(".mp4", true))) {
                    callback(newExtractorLink(name, name, direct, if (direct.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO) {
                        referer = candidate
                    })
                    found = true
                }
            } catch (_: Exception) { }
        }
        for (candidate in candidates) resolve(candidate, 0)
        return found
    }
}
