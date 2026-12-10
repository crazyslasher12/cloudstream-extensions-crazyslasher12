package com.crazyslasher.misterdonghua

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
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

    // These are the same catalogue sort modes exposed by Mister Donghua.
    override val mainPage = listOf(
        MainPageData("Latest Update", "anime/?order=update&status=&type=", false),
        MainPageData("Latest Added", "anime/?order=added&status=&type=", false),
        MainPageData("Popular", "anime/?order=popular&status=&type=", false),
        MainPageData("Highest Rated", "anime/?order=rating&status=&type=", false),
        MainPageData("Completed", "anime/?status=completed", false)
    )

    private fun Element.posterUrl(): String? {
        val image = selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "data-cfsrc", "src")
            .firstNotNullOfOrNull { key ->
                image.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return fixUrlNull(raw.substringBefore("?"))
    }

    private fun Element.toSearchResult(query: String? = null): SearchResponse? {
        val anchor = selectFirst("a[href*='/anime/']") ?: selectFirst("a[href]") ?: return null
        val rawUrl = fixUrlNull(anchor.attr("href")) ?: return null
        val cleanUrl = rawUrl.substringBefore("?").substringBefore("#").trimEnd('/')
        val path = runCatching { java.net.URI(cleanUrl).path.orEmpty() }.getOrDefault("")
        val seriesUrl = when {
            path.contains("/anime/") -> cleanUrl
            Regex("(?i)-episode-\d+").containsMatchIn(path) -> {
                val slug = path.substringAfterLast("/")
                    .replace(Regex("(?i)-episode-\d+.*$"), "")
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
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val html = app.get("$mainUrl/?s=$encoded", referer = mainUrl).text
        return Jsoup.parse(html, mainUrl)
            .select("article.bs > div.bsx, article.bs .bsx")
            // Trust Mister Donghua's own search results; local title filtering
            // can incorrectly discard alternate-title and acronym matches.
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
    }

    private fun parseEpisodes(document: org.jsoup.nodes.Document, currentUrl: String): List<Episode> {
        // Preserve the site's episode-post structure. If Mister Donghua
        // publishes one grouped post (for example, 684 to 686), CloudStream
        // gets one grouped entry pointing to that post, not fabricated
        // individual entries that all lead to the same page.
        val anchors = linkedMapOf<String, Element>()
        document.select(
            ".episodios a[href], .eplister a[href], .episodelist a[href], " +
                ".episode-list a[href], .bxcl a[href], .bixbox a[href], " +
                "a[href*='-episode-'], a[href*='/episode/']"
        ).forEach { anchor ->
            val href = fixUrlNull(anchor.attr("href")) ?: return@forEach
            val path = runCatching { java.net.URI(href).path.orEmpty() }.getOrDefault("")
            if (!href.contains(mainUrl, true)) return@forEach
            if (!Regex("(?i)(?:-episode-|/episode/)[^/]*\d+").containsMatchIn(path)) return@forEach
            anchors[href.substringBefore("?").substringBefore("#")] = anchor
        }

        return anchors.mapNotNull { (episodeUrl, anchor) ->
            val row = anchor.parent()
            val label = listOf(
                anchor.attr("title"),
                anchor.attr("aria-label"),
                anchor.text(),
                row?.text().orEmpty(),
                episodeUrl.substringAfterLast("/")
            ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()

            // Use the first number only as the sort/index number. Keep the
            // complete visible site label (including any range) as the name.
            val episodeNumber = Regex("(?i)(?:episode|ep)[^0-9]*(\d+)")
                .find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Regex("(?i)(?:-episode-|/episode/)(\d+)")
                    .find(episodeUrl)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Regex("^\s*(\d+)").find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()

            newEpisode(episodeUrl) {
                name = label.ifBlank { "Episode" }
                episode = episodeNumber
            }
        }.distinctBy { it.data }
            .sortedWith(compareBy({ it.episode ?: Int.MAX_VALUE }, { it.name ?: "" }))
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = fixUrlNull(url) ?: return null
        val document = app.get(pageUrl, referer = mainUrl).document
        val title = document.selectFirst("h1.entry-title, h1")?.text()?.trim()
            ?.replace(Regex("(?i)\s*episode\s*\d+.*$"), "")
            ?.takeIf { it.isNotBlank() } ?: return null

        val image = document.selectFirst(
            ".bigcontent .thumb img, .bixbox .thumb img, article .thumb img, .infox .imgbox img, .ts-post-image"
        )
        val poster = image?.let { element ->
            val imageUrl = listOf("data-src", "data-lazy-src", "data-original", "src")
                .firstNotNullOfOrNull { key ->
                    element.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
                }
            fixUrlNull(imageUrl)
        } ?: document.selectFirst("meta[property=og:image]")?.attr("content")?.let(::fixUrlNull)

        // Mister Donghua exposes these fields together in its series information
        // block. Read the visible labels rather than borrowing another provider's
        // metadata assumptions.
        val pageText = document.body()?.text().orEmpty()
        val year = Regex("""(?i)\bReleased:\s*(?:[A-Za-z]+\s+\d{1,2},\s*)?(\d{4})\b""")
            .find(pageText)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val duration = Regex("""(?i)\bDuration:\s*(\d+)\s*min""")
            .find(pageText)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val siteStatus = Regex("""(?i)\bStatus:\s*(Ongoing|Completed)\b""")
            .find(pageText)?.groupValues?.getOrNull(1)?.lowercase()
        val genres = document.select("a[href*='/genres/']")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .takeIf { it.isNotEmpty() }
        val synopsis = document.selectFirst(
            ".synp .entry-content, #synopsis, .entry-content, .desc, .synopsis"
        )?.text()?.trim()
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
            year = year
            duration = duration
            tags = genres
            showStatus = when (siteStatus) {
                "ongoing" -> ShowStatus.Ongoing
                "completed" -> ShowStatus.Completed
                else -> null
            }
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    // Resolve Mister Donghua's optional Rumble server using Rumble's own
    // embedJS metadata endpoint. Keep this isolated from the proven Dailymotion
    // extractor path so a Rumble failure never suppresses working servers.
    private suspend fun loadRumbleLinks(
        candidate: String,
        data: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val embedId = Regex(
            """rumble\\.com/embed/(v[a-z0-9]+)""",
            RegexOption.IGNORE_CASE
        ).find(candidate)?.groupValues?.getOrNull(1) ?: return false

        val embedUrl = "https://rumble.com/embedJS/u3/?request=video&ver=2&v=" +
            URLEncoder.encode(embedId, "UTF-8")
        val response = runCatching {
            app.get(embedUrl, referer = "https://rumble.com/").text.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() && it != "false" && !it.startsWith("<") }
            ?: return false
        val root = runCatching { ObjectMapper().readTree(response) }.getOrNull()
            ?.takeIf { it.isObject } ?: return false

        val streams = linkedMapOf<String, String>()
        fun collectHls(node: JsonNode?, label: String) {
            if (node == null || !node.isObject) return
            val fields = node.fields()
            while (fields.hasNext()) {
                val entry = fields.next()
                val streamUrl = entry.value.path("url").asText("")
                if (streamUrl.startsWith("https://") || streamUrl.startsWith("http://")) {
                    streams.putIfAbsent(entry.key.ifBlank { label }, streamUrl)
                }
            }
        }

        collectHls(root.path("ua").get("hls"), "Rumble")
        val fallback = root.path("u").get("hls")
        val fallbackUrl = fallback?.path("url")?.asText("").orEmpty()
        if (fallbackUrl.startsWith("https://") || fallbackUrl.startsWith("http://")) {
            streams.putIfAbsent("Rumble", fallbackUrl)
        }

        var emitted = false
        for ((label, streamUrl) in streams) {
            callback(
                newExtractorLink(name, "Rumble $label", streamUrl) {
                    this.type = ExtractorLinkType.M3U8
                    this.referer = "https://rumble.com/"
                    this.quality = Qualities.Unknown.value
                }
            )
            emitted = true
        }
        return emitted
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
            // Only route genuine Rumble embed URLs through the dedicated
            // resolver. Other hosts continue through CloudStream's extractors.
            if (candidate.contains("rumble.com/embed/", true)) {
                found = loadRumbleLinks(candidate, data, callback) || found
                continue
            }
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
