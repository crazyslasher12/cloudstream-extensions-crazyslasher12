package com.crazyslasher.misterdonghua

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder

class MisterDonghuaProvider : MainAPI() {
    override var mainUrl = "https://misterdonghua.com"
    override var name = "Mister Donghua"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)

    override val mainPage = listOf(
        MainPageData("Latest Releases", "anime/?status=&type=&order=update", false),
        MainPageData("Popular", "anime/?status=&type=&order=popular", false),
        MainPageData("Completed", "anime/?status=completed&type=&order=update", false)
    )

    private fun Element.posterUrl(): String? {
        val image = selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { key ->
                image.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return fixUrlNull(raw.substringBefore("?"))
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val anchor = selectFirst("a[href]") ?: return null
        val rawUrl = fixUrlNull(anchor.attr("href")) ?: return null
        val seriesUrl = rawUrl
            .replace(Regex("(?i)-episode-\\d+[^/]*$"), "")
            .let { if (it.contains("/anime/")) it else "$mainUrl/anime/${it.substringAfterLast("/")}" }
            .trimEnd('/')

        val title = anchor.attr("title").ifBlank {
            selectFirst(".tt h2, .tt, h2, h3")?.text().orEmpty()
        }.ifBlank {
            selectFirst("img[alt]")?.attr("alt").orEmpty()
        }.trim()
        if (title.isBlank()) return null

        return newAnimeSearchResponse(title, "$seriesUrl/", TvType.Anime) {
            posterUrl = this@toSearchResult.posterUrl()
            addDubStatus(dubExist = false, subExist = true)
        }
    }

    private fun parseCards(html: String): List<SearchResponse> =
        Jsoup.parse(html, mainUrl)
            .select("article.bs > div.bsx, article.bs .bsx")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val separator = if (request.data.contains("?")) "&" else "?"
        val target = "$mainUrl/${request.data}$separator" + "page=$page"
        val results = parseCards(app.get(target, referer = mainUrl).text)
        return newHomePageResponse(request.name, results, hasNext = results.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val html = app.get("$mainUrl/?s=$encoded", referer = mainUrl).text
        return parseCards(html)
    }

    private fun parseEpisodes(document: org.jsoup.nodes.Document, currentUrl: String): List<Episode> {
        // Mister Donghua has used several episode-list layouts. The current
        // theme also renders episode anchors outside the older .eplister/.bxcl
        // wrappers, so collect both known list rows and direct episode links.
        val anchors = linkedMapOf<String, Element>()
        document.select(
            "div.eplister ul li a[href], div.episodelist ul li a[href], ul.episodelist li a[href], " +
                "div.ep_list ul li a[href], .bixbox.bxcl ul li a[href], " +
                "a[href*='-episode-'], a[href*='/episode/']"
        ).forEach { anchor ->
            val href = fixUrlNull(anchor.attr("href")) ?: return@forEach
            if (!href.contains(mainUrl, true)) return@forEach
            if (!Regex("(?i)(?:-episode-|/episode/)\\d+").containsMatchIn(href)) return@forEach
            anchors[href] = anchor
        }

        return anchors.map { (episodeUrl, anchor) ->
            val row = anchor.parent()
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
                .ifBlank { row?.text()?.trim().orEmpty() }
            val numberText = row?.selectFirst(".epl-num")?.text().orEmpty().ifBlank { label }
            val number = Regex("(?i)(?:episode|ep)[^0-9]*(\\d+)")
                .find(numberText)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Regex("(?i)(?:-episode-|/episode/)(\\d+)")
                    .find(episodeUrl)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Regex("\\d+").find(numberText)?.value?.toIntOrNull()

            newEpisode(episodeUrl) {
                name = number?.let { "Episode $it" } ?: label.ifBlank { "Episode" }
                episode = number
            }
        }.distinctBy { it.data }
            .sortedWith(compareBy({ it.episode ?: Int.MAX_VALUE }, { it.name ?: "" }))
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = fixUrlNull(url) ?: return null
        val document = app.get(pageUrl, referer = mainUrl).document
        val title = document.selectFirst("h1.entry-title, h1")?.text()?.trim()
            ?.replace(Regex("(?i)\\s*episode\\s*\\d+.*$"), "")
            ?.takeIf { it.isNotBlank() } ?: return null

        val image = document.selectFirst(
            ".bigcontent .thumb img, .bixbox .thumb img, article .thumb img, .infox .imgbox img, .ts-post-image"
        )
        val poster = image?.let { element ->
            fixUrlNull(element.attr("data-src").ifBlank { element.attr("src") })
        } ?: document.selectFirst("meta[property=og:image]")?.attr("content")?.let(::fixUrlNull)

        val synopsis = document.selectFirst(".entry-content, .synp .entry-content, #synopsis, .desc")
            ?.text()?.trim()
        val episodes = parseEpisodes(document, pageUrl).ifEmpty {
            val firstEpisode = document.selectFirst(
                ".epcurfirst a[href], .epcurlast a[href], .inepcx a[href], .bxcl a[href], a[href*='-episode-']"
            )?.attr("href")?.let(::fixUrlNull)
            if (firstEpisode == null) emptyList()
            else parseEpisodes(app.get(firstEpisode, referer = pageUrl).document, firstEpisode)
        }

        return newAnimeLoadResponse(title, pageUrl, TvType.Anime) {
            posterUrl = poster
            plot = synopsis
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data, referer = mainUrl).document
        val candidates = linkedSetOf<String>()

        fun addCandidate(raw: String?) {
            if (raw.isNullOrBlank()) return
            val value = raw.trim()
                .replace("&amp;", "&")
                .replace("\\/", "/")
                .replace("\\u002F", "/", true)
            val url = fixUrlNull(value) ?: return
            if (url.startsWith("http", true)) candidates.add(url)
        }

        fun scanEmbeddedText(raw: String) {
            if (raw.isBlank()) return
            val normalized = raw.replace("\\/", "/")
                .replace("\\u002F", "/", true)
                .replace("\\u003A", ":", true)
                .replace("&amp;", "&")
            val embedded = Jsoup.parse(normalized, data)
            embedded.select("iframe[src], video[src], source[src], [data-src], [data-url], [data-embed], [data-iframe], a[href]").forEach { element ->
                listOf("src", "data-src", "data-lazy-src", "data-url", "data-embed", "data-iframe", "href", "content").forEach { key ->
                    addCandidate(element.attr(key))
                }
            }
            Regex("""https?://[^\s"'<>\\]+""").findAll(normalized).forEach { addCandidate(it.value) }
            Regex("""["']((?:\.\.?/|/)[^"'<>\\\s]+)["']""").findAll(normalized).forEach {
                addCandidate(it.groupValues[1])
            }
        }

        document.select("meta[itemprop=embedUrl], meta[itemprop=contentUrl]").forEach {
            addCandidate(it.attr("content"))
        }

        // Some server selectors keep the embed in a data-* attribute rather
        // than in the option value or a rendered iframe.
        val playerElements = document.select(
            "select option, iframe, video, source, [data-default-embed], [data-embed], " +
                "[data-src], [data-lazy-src], [data-url], [data-link], [data-iframe], " +
                "[data-href], [data-player], [data-embed-url], [data-video]"
        )
        for (element in playerElements) {
            for (key in listOf(
                "value", "src", "data-default-embed", "data-embed", "data-src",
                "data-lazy-src", "data-url", "data-link", "data-iframe", "data-href",
                "data-player", "data-embed-url", "data-video", "href", "content"
            )) {
                val raw = element.attr(key)
                if (raw.isBlank()) continue
                addCandidate(raw)
                val decoded = runCatching { base64Decode(raw.trim()) }.getOrNull().orEmpty()
                if (decoded.isNotBlank() && decoded != raw) scanEmbeddedText(decoded)
                val urlDecoded = runCatching {
                    java.net.URLDecoder.decode(raw.trim(), "UTF-8")
                }.getOrNull().orEmpty()
                if (urlDecoded.isNotBlank() && urlDecoded != raw) scanEmbeddedText(urlDecoded)
            }
        }

        document.select("script:not([src])").forEach { script ->
            val scriptText = script.data().ifBlank { script.html() }
            scanEmbeddedText(scriptText)
        }

        var found = false
        for (candidate in candidates) {
            val finalUrl = when {
                candidate.contains("geo.dailymotion.com", true) -> {
                    val id = Regex("video=([A-Za-z0-9]+)").find(candidate)?.groupValues?.get(1)
                    id?.let { "https://www.dailymotion.com/video/$it" } ?: candidate
                }
                candidate.contains("dailymotion.com/crawler/video/", true) ->
                    "https://www.dailymotion.com/video/\${candidate.substringAfterLast("/")}"
                else -> candidate
            }
            found = loadExtractor(finalUrl, referer = data, subtitleCallback, callback) || found
        }
        return found
    }
}
