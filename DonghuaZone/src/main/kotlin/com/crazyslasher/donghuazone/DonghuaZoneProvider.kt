package com.crazyslasher.donghuazone

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URL
import java.net.URLEncoder

class DonghuaZoneProvider : MainAPI() {
    override var mainUrl = "https://www.donghuazone.com"
    override var name = "DonghuaZone"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.OVA, TvType.Movie)

    override val mainPage = listOf(
        MainPageData("Latest Episodes", "latest", false)
    )

    private val postPath = Regex(""".*/20\d{2}/\d{2}/[^/?#]+\.html(?:[?#].*)?$""", RegexOption.IGNORE_CASE)

    private fun absoluteUrl(raw: String, base: String = mainUrl): String? {
        val value = raw.trim()
        if (value.isBlank() || value.startsWith("javascript:", true) ||
            value.startsWith("data:", true) || value.startsWith("#")) return null
        return runCatching { URL(URL(base), value).toString() }.getOrNull()
    }

    private fun Element.imageUrl(base: String): String? {
        val image = select("img").firstOrNull() ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { key ->
                image.attr(key).takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return absoluteUrl(raw, base)
    }

    private fun cleanTitle(value: String): String =
        value.replace(Regex("\\s+"), " ")
            .replace(Regex("(?i)\\s*[-|]\\s*Donghua Zone.*$"), "")
            .trim()

    private fun postNumber(value: String): Double? =
        Regex("""(?i)(?:episode|eps?\.?|ep\.?)[\s.:-]*0*(\d+(?:\.\d+)?)""")
            .find(value)?.groupValues?.getOrNull(1)?.toDoubleOrNull()

    private fun Element.postTitle(): String {
        val heading = parents().take(6)
            .firstOrNull { it.select("h2, h3, h4, .post-title, .entry-title").isNotEmpty() }
            ?.select("h2, h3, h4, .post-title, .entry-title")?.firstOrNull()?.text().orEmpty()
        return cleanTitle(
            attr("title").ifBlank { text() }.ifBlank { heading }
        )
    }

    private fun postLinks(doc: org.jsoup.nodes.Document): List<Element> {
        val found = linkedMapOf<String, Element>()
        for (anchor in doc.select("a[href]")) {
            val href = anchor.absUrl("href").ifBlank { continue }
            if (!postPath.matches(href)) continue
            if (!href.contains("donghuazone.com", true)) continue
            found[href.substringBefore("#")] = anchor
        }
        return found.values.toList()
    }

    private suspend fun relatedEpisodeLinks(
        doc: org.jsoup.nodes.Document,
        pageUrl: String,
        seriesTitle: String
    ): List<Element> {
        val onPage = postLinks(doc).filter { anchor ->
            val candidate = anchor.postTitle()
            candidate.contains(seriesTitle, ignoreCase = true) &&
                postNumber(candidate.ifBlank { anchor.attr("href") }) != null
        }.toMutableList()

        // Blogger series pages often render the episode index through a theme widget,
        // not as ordinary post cards. Query Blogger's own search page as a fallback.
        if (onPage.size < 2) {
            val query = URLEncoder.encode(seriesTitle, "UTF-8")
            val searchUrl = "$mainUrl/search?q=$query"
            val searchHtml = app.get(searchUrl, referer = pageUrl).text
            val searchDoc = Jsoup.parse(searchHtml, searchUrl)
            for (anchor in postLinks(searchDoc)) {
                val candidate = anchor.postTitle()
                if (candidate.contains(seriesTitle, ignoreCase = true) &&
                    postNumber(candidate.ifBlank { anchor.attr("href") }) != null) {
                    onPage.add(anchor)
                }
            }
        }
        return onPage.distinctBy { it.absUrl("href").substringBefore("#") }
    }

    private fun parseCards(html: String, pageUrl: String): List<SearchResponse> {
        val doc = Jsoup.parse(html, pageUrl)
        val results = linkedMapOf<String, SearchResponse>()
        for (anchor in postLinks(doc)) {
            val href = anchor.absUrl("href").substringBefore("#")
            val card = anchor.parents().take(5).firstOrNull {
                it.select("img").isNotEmpty() && it.text().length < 700
            } ?: anchor.parent() ?: anchor
            val title = cleanTitle(
                anchor.attr("title").takeIf { it.isNotBlank() }
                    ?: anchor.text().takeIf { it.isNotBlank() }
                    ?: card.select("h2, h3, h4, .post-title, .entry-title").firstOrNull()?.text().orEmpty()
            )
            if (title.isBlank() || title.length > 180) continue
            val poster = card.imageUrl(pageUrl) ?: anchor.imageUrl(pageUrl)
            results[href] = newAnimeSearchResponse(title, href) {
                posterUrl = poster
                addDubStatus(dubExist = false, subExist = true)
            }
        }
        return results.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val target = if (page <= 1) "$mainUrl/" else "$mainUrl/search?max-results=24"
        val html = app.get(target, referer = mainUrl).text
        val results = parseCards(html, target)
        return newHomePageResponse(request.name, results, hasNext = results.size >= 20 && page < 5)
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val target = "$mainUrl/search?q=$encoded"
        val html = app.get(target, referer = mainUrl).text
        return parseCards(html, target)
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = absoluteUrl(url) ?: return null
        val html = app.get(pageUrl, referer = mainUrl).text
        val doc = Jsoup.parse(html, pageUrl)
        val title = cleanTitle(
            doc.select("h1.post-title, h1.entry-title, h1").firstOrNull()?.text()?.trim()
                ?: doc.select("meta[property=og:title]").firstOrNull()?.attr("content")?.trim()
                ?: return null
        )
        if (title.isBlank()) return null

        val metadataPoster: String = doc.select("meta[property=og:image]").firstOrNull()?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.select("meta[name=twitter:image]").firstOrNull()?.attr("content").orEmpty()
        val bodyPoster: String? = doc.select(".post-body img, .entry-content img, article img").firstOrNull()
            ?.let { image -> absoluteUrl(image.attr("data-src").ifBlank { image.attr("src") }, pageUrl) }
        val poster: String? = absoluteUrl(metadataPoster, pageUrl) ?: bodyPoster

        val plot = doc.select("meta[name=description]").firstOrNull()?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.select(".post-body, .entry-content").firstOrNull()?.text()?.take(500)

        val seriesTitle = title.replace(
            Regex("(?i)\\s*(?:episode|eps?\\.?|ep\\.?)\\s*\\d+.*$"), ""
        ).trim().ifBlank { title }

        val related = relatedEpisodeLinks(doc, pageUrl, seriesTitle).toMutableList()
        val currentIsEpisode = postNumber(title) != null
        if (currentIsEpisode && related.none {
                it.absUrl("href").substringBefore("#") == pageUrl.substringBefore("#")
            }) {
            related.add(org.jsoup.nodes.Element("a").attr("href", pageUrl).text(title))
        }

        val episodes = related.distinctBy { it.absUrl("href").substringBefore("#") }
            .mapIndexed { index, anchor ->
                val episodeUrl = anchor.absUrl("href").ifBlank { pageUrl }
                val episodeTitle = anchor.postTitle().ifBlank { title }
                val number = postNumber(episodeTitle) ?: postNumber(episodeUrl)
                val episodeNumber = number?.toInt() ?: (index + 1)
                newEpisode(episodeUrl) {
                    name = episodeTitle
                    episode = episodeNumber
                    season = 1
                    posterUrl = anchor.imageUrl(pageUrl) ?: poster
                }
            }
            .sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: Int.MAX_VALUE }))

        return newAnimeLoadResponse(seriesTitle, pageUrl, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = absoluteUrl(data) ?: return false
        val html = app.get(pageUrl, referer = mainUrl).text
        val doc = Jsoup.parse(html, pageUrl)
        val candidates = linkedSetOf<String>()

        val playerSelectors = listOf(
            "iframe[src]", "iframe[data-src]", "video source[src]", "video source[data-src]",
            "[data-embed]", "[data-player-url]", ".player [data-src]", "#player [data-src]",
            ".video-player [data-src]", ".server-list [data-src]", ".player-option[data-src]"
        )
        for (element in doc.select(playerSelectors.joinToString(","))) {
            for (attribute in listOf("src", "data-src", "data-embed", "data-player-url", "data-url")) {
                val resolved = absoluteUrl(element.attr(attribute), pageUrl) ?: continue
                if (resolved != pageUrl && !resolved.contains("blogger.com", true) &&
                    !resolved.contains("googleusercontent.com", true)) {
                    candidates.add(resolved)
                }
            }
        }

        for (anchor in doc.select(".player a[href], #player a[href], .video-player a[href], .server-list a[href], .post-body a[href], .entry-content a[href]")) {
            val label = anchor.text().trim()
            val raw = anchor.absUrl("href")
            if (raw.isBlank() || label.contains("download", true)) continue
            val host = runCatching { URL(raw).host }.getOrNull().orEmpty()
            if (host.isNotBlank() && !host.contains("donghuazone.com", true) &&
                !host.contains("blogger.com", true) && !host.contains("googleusercontent.com", true)) {
                candidates.add(raw)
            }
        }

        var found = false
        for (embed in candidates) {
            try {
                if (loadExtractor(embed, referer = pageUrl, subtitleCallback, callback)) {
                    found = true
                }
            } catch (_: Exception) {
                // A blocked mirror should not prevent trying the remaining advertised players.
            }
        }

        for (track in doc.select("track[src], track[data-src]")) {
            val raw = track.attr("src").ifBlank { track.attr("data-src") }
            val subtitleUrl = absoluteUrl(raw, pageUrl) ?: continue
            val label = track.attr("label").ifBlank { track.attr("srclang").ifBlank { "Subtitle" } }
            subtitleCallback(SubtitleFile(label, subtitleUrl))
        }
        return found
    }
}
