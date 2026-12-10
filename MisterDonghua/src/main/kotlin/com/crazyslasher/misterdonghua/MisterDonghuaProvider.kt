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
        // Parse the actual Mister Donghua episode index. Its listing mixes
        // single episodes with grouped posts such as "684 to 686" and
        // "710 AND 711"; each grouped post must become separate CloudStream
        // episodes while retaining the same source page URL.
        val anchors = linkedMapOf<String, Element>()
        document.select(
            ".episodios a[href], .episodios ul li a[href], .episodios table a[href], " +
                ".eplister a[href], .episodelist a[href], .episode-list a[href], " +
                ".bxcl a[href], .bixbox a[href], a[href*='-episode-'], a[href*='/episode/']"
        ).forEach { anchor ->
            val href = fixUrlNull(anchor.attr("href")) ?: return@forEach
            val path = runCatching { java.net.URI(href).path.orEmpty() }.getOrDefault("")
            if (!href.contains(mainUrl, true)) return@forEach
            if (!Regex("(?i)(?:-episode-|/episode/)[^/]*\\d+").containsMatchIn(path)) return@forEach
            anchors[href.substringBefore("?").substringBefore("#")] = anchor
        }

        fun episodeNumbers(label: String, url: String): List<Int> {
            // Prefer a range explicitly printed in the episode title or URL.
            val sources = listOf(label, url.substringAfterLast("/"))
            val rangePattern = Regex(
                "(?i)(?:episode[-\\s]*)?(\\d+)\\s*(?:to|[-–—]|&|and)\\s*(?:episode[-\\s]*)?(\\d+)"
            )
            for (source in sources) {
                val range = rangePattern.find(source) ?: continue
                val first = range.groupValues[1].toIntOrNull() ?: continue
                val last = range.groupValues[2].toIntOrNull() ?: continue
                if (last >= first && last - first <= 30) return (first..last).toList()
            }

            // Single-episode titles use several site-specific wordings.
            val titleNumber = Regex("(?i)episode\\s*(\\d+)").find(label)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
            val slugNumber = Regex("(?i)(?:-episode-|/episode/)(\\d+)").find(url)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
            val leadingNumber = Regex("^\\s*(\\d+)").find(label)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
            return listOfNotNull(titleNumber, slugNumber, leadingNumber).distinct().take(1)
        }

        return anchors.mapNotNull { (episodeUrl, anchor) ->
            val row = anchor.parent()
            val label = listOf(
                anchor.attr("title"),
                anchor.attr("aria-label"),
                anchor.text(),
                row?.text().orEmpty()
            ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val numbers = episodeNumbers(label, episodeUrl)
            if (numbers.isEmpty()) {
                // Keep unusual but valid episode posts visible instead of
                // silently dropping them because their title format changed.
                newEpisode(episodeUrl) {
                    name = label.ifBlank { "Episode" }
                }
            } else {
                numbers.map { number ->
                    newEpisode(episodeUrl) {
                        name = "Episode $number"
                        episode = number
                    }
                }
            }
        }.flatten()
            .distinctBy { it.episode ?: it.data }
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
