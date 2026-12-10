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

    private fun normalizeTitle(value: String): String =
        value.lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")

    private fun matchesSearch(title: String, query: String): Boolean {
        val queryWords = normalizeTitle(query).split(" ").filter { it.isNotBlank() }
        val titleWords = normalizeTitle(title).split(" ").filter { it.isNotBlank() }
        if (queryWords.isEmpty() || titleWords.isEmpty()) return false

        val allWordsMatch = queryWords.all { queryWord ->
            titleWords.any { titleWord ->
                titleWord == queryWord ||
                    (queryWord.length >= 3 && titleWord.startsWith(queryWord))
            }
        }
        if (allWordsMatch) return true

        // Preserve common initialism searches such as BTTH.
        val acronym = titleWords.joinToString("") { it.take(1) }
        return queryWords.size == 1 && queryWords[0].length >= 2 &&
            acronym.startsWith(queryWords[0])
    }

    private fun Element.toSearchResult(query: String? = null): SearchResponse? {
        val anchor = selectFirst("a[href]") ?: return null
        val rawUrl = fixUrlNull(anchor.attr("href")) ?: return null
        val cleanUrl = rawUrl.substringBefore("?").substringBefore("#").trimEnd('/')
        val path = runCatching { java.net.URI(cleanUrl).path.orEmpty() }.getOrDefault("")
        val seriesUrl = when {
            path.contains("/anime/") -> cleanUrl
            Regex("(?i)-episode-\\d+").containsMatchIn(path) -> {
                val slug = path.substringAfterLast("/")
                    .replace(Regex("(?i)-episode-\\d+.*$"), "")
                    .trim('/')
                if (slug.isBlank()) return null
                "$mainUrl/anime/$slug"
            }
            else -> {
                val slug = path.substringAfterLast("/").trim('/')
                if (slug.isBlank()) return null
                "$mainUrl/anime/$slug"
            }
        }

        val title = anchor.attr("title").ifBlank {
            selectFirst(".tt h2, .tt, h2, h3")?.text().orEmpty()
        }.ifBlank {
            selectFirst("img[alt]")?.attr("alt").orEmpty()
        }.trim()
        if (title.isBlank() || (query != null && !matchesSearch(title, query))) return null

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
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val html = app.get("$mainUrl/?s=$encoded", referer = mainUrl).text
        return Jsoup.parse(html, mainUrl)
            .select("article.bs > div.bsx, article.bs .bsx")
            .mapNotNull { it.toSearchResult(query.trim()) }
            .distinctBy { it.url }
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

        return anchors.flatMap { (episodeUrl, anchor) ->
            val row = anchor.parent()
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
                .ifBlank { row?.text()?.trim().orEmpty() }
            val numberText = row?.selectFirst(".epl-num")?.text().orEmpty().ifBlank { label }
            val rangeText = "$numberText $episodeUrl"
            val range = Regex(
                "(?i)(?:episode[-\\s]*)?(\\d+)\\s*(?:to|[-–—]|&|and)\\s*(?:episode[-\\s]*)?(\\d+)"
            ).find(rangeText)
            val numbers = if (range != null) {
                val first = range.groupValues[1].toIntOrNull()
                val last = range.groupValues[2].toIntOrNull()
                if (first != null && last != null && last >= first && last - first <= 20) {
                    (first..last).toList()
                } else emptyList()
            } else {
                val single = Regex("(?i)(?:episode|ep)[^0-9]*(\\d+)")
                    .find(numberText)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: Regex("(?i)(?:-episode-|/episode/)(\\d+)")
                        .find(episodeUrl)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: Regex("\\d+").find(numberText)?.value?.toIntOrNull()
                listOfNotNull(single)
            }

            if (numbers.isEmpty()) {
                listOf(newEpisode(episodeUrl) {
                    name = label.ifBlank { "Episode" }
                })
            } else {
                numbers.map { number ->
                    newEpisode(episodeUrl) {
                        name = "Episode $number"
                        episode = number
                    }
                }
            }
        }.distinctBy { it.episode ?: it.data }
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
            val value = raw.trim().replace("&amp;", "&")
            val url = fixUrlNull(value) ?: return
            if (url.startsWith("http", true)) candidates.add(url)
        }

        document.select("meta[itemprop=embedUrl], meta[itemprop=contentUrl]").forEach {
            addCandidate(it.attr("content"))
        }

        document.select("select option[value], [data-default-embed], [data-embed]").forEach { element ->
            val encoded = element.attr("value")
                .ifBlank { element.attr("data-default-embed") }
                .ifBlank { element.attr("data-embed") }
            if (encoded.isBlank()) return@forEach

            addCandidate(encoded)
            val decoded = runCatching { base64Decode(encoded) }.getOrNull().orEmpty()
            if (decoded.isNotBlank()) {
                val decodedDoc = Jsoup.parse(decoded, data)
                decodedDoc.select("iframe[src], video[src], source[src]").forEach { frame ->
                    addCandidate(frame.attr("src"))
                }
                Regex("""https?://[^\s"'<>]+""").findAll(decoded).forEach { match ->
                    addCandidate(match.value)
                }
            }
        }

        // Some Mister Donghua player templates lazy-load the selected server.
        // Read the common lazy/embed attributes as well as ordinary src values.
        document.select(
            "iframe[src], iframe[data-src], iframe[data-lazy-src], " +
                "video[src], video[data-src], source[src], " +
                "[data-embed], [data-embed-url], [data-default-embed]"
        ).forEach { element ->
            listOf("src", "data-src", "data-lazy-src", "data-embed-url", "data-embed", "data-default-embed")
                .map { element.attr(it) }
                .filter { it.isNotBlank() }
                .forEach(::addCandidate)
        }

        var found = false
        for (candidate in candidates) {
            val finalUrl = when {
                candidate.contains("geo.dailymotion.com", true) -> {
                    val id = Regex("video=([A-Za-z0-9]+)").find(candidate)?.groupValues?.get(1)
                    id?.let { "https://www.dailymotion.com/video/$it" } ?: candidate
                }
                candidate.contains("dailymotion.com/crawler/video/", true) ->
                    "https://www.dailymotion.com/video/${candidate.substringAfterLast("/")}"
                else -> candidate
            }
            found = loadExtractor(finalUrl, referer = data, subtitleCallback, callback) || found
        }
        return found
    }
}
