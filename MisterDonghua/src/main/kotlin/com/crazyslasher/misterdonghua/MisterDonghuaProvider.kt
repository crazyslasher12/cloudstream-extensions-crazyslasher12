package com.crazyslasher.misterdonghua

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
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
            Regex("""(?i)-episode-\d+""").containsMatchIn(path) -> {
                val slug = path.substringAfterLast("/")
                    .replace(Regex("""(?i)-episode-\d+.*$"""), "")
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
        // Use Mister Donghua's actual episode-list rows first. Some rows carry
        // the current episode without a normal href; selected/playinfo rows
        // should still resolve to the page currently being loaded.
        val episodeRows = document.select(
            "div.eplister ul li, div.episodelist ul li, ul.episodelist li, " +
                "div.ep_list ul li, .bixbox.bxcl ul li"
        )
        val episodes = episodeRows.mapNotNull { row ->
            val anchor = row.selectFirst("a[href]")
            val rawHref = if (anchor != null) anchor.attr("href")
                else if (row.hasClass("selected") || row.hasAttr("selected") ||
                    row.selectFirst("div.playinfo") != null
                ) currentUrl else return@mapNotNull null
            val episodeUrl = fixUrlNull(rawHref) ?: return@mapNotNull null
            val parsedHost = runCatching { java.net.URI(episodeUrl).host.orEmpty() }.getOrDefault("")
            val mainHost = runCatching { java.net.URI(mainUrl).host.orEmpty() }.getOrDefault("")
            if (parsedHost.isNotBlank() && mainHost.isNotBlank() &&
                parsedHost.removePrefix("www.").equals(mainHost.removePrefix("www."), true).not()
            ) return@mapNotNull null

            val label = listOf(
                anchor?.attr("title").orEmpty(),
                anchor?.text().orEmpty(),
                row.text()
            ).firstOrNull { it.isNotBlank() }?.trim().orEmpty()

            val numberText = row.selectFirst(".epl-num")?.text().orEmpty().ifBlank { label }
            val episodeNumber = Regex("""(?i)(?:episode|ep)[^0-9]*(\d+)""")
                .find(numberText)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Regex("""\d+""").find(numberText)?.value?.toIntOrNull()
                ?: Regex("""(?i)(?:-episode-|/episode/)(\d+)""")
                    .find(episodeUrl)?.groupValues?.getOrNull(1)?.toIntOrNull()

            newEpisode(episodeUrl) {
                name = label.ifBlank { "Episode $episodeNumber" }
                episode = episodeNumber
            }
        }

        // Retain a fallback for theme variations that expose episode anchors
        // outside the normal eplister list.
        val fallbackEpisodes = document.select(
            "a[href*='-episode-'], a[href*='/episode/']"
        ).mapNotNull { anchor ->
            val episodeUrl = fixUrlNull(anchor.attr("href")) ?: return@mapNotNull null
            val parsedHost = runCatching { java.net.URI(episodeUrl).host.orEmpty() }.getOrDefault("")
            val mainHost = runCatching { java.net.URI(mainUrl).host.orEmpty() }.getOrDefault("")
            if (parsedHost.isNotBlank() && mainHost.isNotBlank() &&
                parsedHost.removePrefix("www.").equals(mainHost.removePrefix("www."), true).not()
            ) return@mapNotNull null
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
            val numberText = anchor.selectFirst(".epl-num")?.text().orEmpty().ifBlank { label }
            val episodeNumber = Regex("""(?i)(?:episode|ep)[^0-9]*(\d+)""")
                .find(numberText)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: Regex("""\d+""").find(numberText)?.value?.toIntOrNull()
                ?: Regex("""(?i)(?:-episode-|/episode/)(\d+)""")
                    .find(episodeUrl)?.groupValues?.getOrNull(1)?.toIntOrNull()
            newEpisode(episodeUrl) {
                name = label.ifBlank { "Episode $episodeNumber" }
                episode = episodeNumber
            }
        }

        return (episodes + fallbackEpisodes)
            .distinctBy { it.data }
            .sortedWith(compareBy({ it.episode ?: Int.MAX_VALUE }, { it.name ?: "" }))
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = fixUrlNull(url) ?: return null
        val document = app.get(pageUrl, referer = mainUrl).document
        val title = document.selectFirst("h1.entry-title, h1")?.text()?.trim()
            ?.replace(Regex("""(?i)\s*episode\s*\d+.*$"""), "")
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
            this.year = year
            this.duration = duration
            tags = genres
            showStatus = when (siteStatus) {
                "ongoing" -> ShowStatus.Ongoing
                "completed" -> ShowStatus.Completed
                else -> null
            }
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    // Dailymotion compatibility adapter. It mirrors CloudStream's own metadata
    // endpoint and HLS selection, but explicitly carries the embed referer onto
    // the playback link (the built-in extractor currently leaves that field blank).
    private suspend fun loadDailymotionLinks(
        candidate: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val videoId = Regex(
            """(?:[?&]video=|/(?:video|embed/video|crawler/video)/)([kx][A-Za-z0-9]+)""",
            RegexOption.IGNORE_CASE
        ).find(candidate)?.groupValues?.getOrNull(1) ?: return false

        val embedUrl = when {
            candidate.contains("geo.dailymotion.com", true) ->
                "https://www.dailymotion.com/embed/video/$videoId"
            candidate.contains("/crawler/video/", true) ->
                "https://www.dailymotion.com/video/$videoId"
            else -> candidate
        }
        val metadataUrl = "https://www.dailymotion.com/player/metadata/video/$videoId"
        val response = runCatching {
            app.get(metadataUrl, referer = embedUrl).text
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return false
        val metadata = runCatching { JSONObject(response) }.getOrNull() ?: return false

        var found = false
        val qualities = metadata.optJSONObject("qualities")?.optJSONArray("auto")
            ?: return false
        for (index in 0 until qualities.length()) {
            val quality = qualities.optJSONObject(index) ?: continue
            val streamUrl = quality.optString("url").takeIf {
                it.startsWith("https://") || it.startsWith("http://")
            } ?: continue
            if (!streamUrl.contains(".m3u8", true)) continue

            callback(
                newExtractorLink(name, "Dailymotion", streamUrl, ExtractorLinkType.M3U8) {
                    this.referer = embedUrl
                    this.quality = Qualities.Unknown.value
                }
            )
            found = true
        }

        // Keep subtitles from the same metadata response, just like CloudStream's
        // native Dailymotion extractor.
        val subtitleData = metadata.optJSONObject("subtitles")?.optJSONObject("data")
        if (subtitleData != null) {
            val keys = subtitleData.keys()
            while (keys.hasNext()) {
                val language = keys.next()
                val subtitle = subtitleData.optJSONObject(language) ?: continue
                val label = subtitle.optString("label").ifBlank { language }
                val urls = subtitle.optJSONArray("urls") ?: continue
                for (index in 0 until urls.length()) {
                    val subtitleUrl = urls.optString(index)
                    if (subtitleUrl.startsWith("https://") || subtitleUrl.startsWith("http://")) {
                        subtitleCallback(newSubtitleFile(label, subtitleUrl))
                    }
                }
            }
        }
        return found
    }

    // Isolated compatibility adapter for Mister Donghua's original Rumble server.
    // The site supplies the Rumble embed; this asks Rumble for its own HLS variants.
    // All other hosts continue through CloudStream's built-in extractors.
    private suspend fun loadRumbleLinks(
        candidate: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val embedId = Regex(
            """rumble\.com/embed/(v[a-z0-9]+)""",
            RegexOption.IGNORE_CASE
        ).find(candidate)?.groupValues?.getOrNull(1) ?: return false

        val embedUrl = "https://rumble.com/embedJS/u3/?request=video&ver=2&v=" +
            URLEncoder.encode(embedId, "UTF-8")
        val response = runCatching {
            app.get(embedUrl, referer = "https://rumble.com/").text.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() && it != "false" && !it.startsWith("<") }
            ?: return false
        val root = runCatching { JSONObject(response) }.getOrNull() ?: return false

        val streams = linkedMapOf<String, String>()
        val hlsVariants = root.optJSONObject("ua")?.optJSONObject("hls")
        if (hlsVariants != null) {
            val keys = hlsVariants.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val streamUrl = hlsVariants.optJSONObject(key)?.optString("url").orEmpty()
                if (streamUrl.startsWith("https://") || streamUrl.startsWith("http://")) {
                    streams.putIfAbsent(key.ifBlank { "Rumble" }, streamUrl)
                }
            }
        }

        val fallbackUrl = root.optJSONObject("u")?.optJSONObject("hls")?.optString("url").orEmpty()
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

    // Mister Donghua's mirror selector follows the established AnimeStream pattern:
    // each option value can be a URL to a separate /v/<server>/ page, not Base64.
    // Fetch that mirror page, then read the actual player iframe or schema.org embed URL.
    private suspend fun resolveMirrorPage(rawValue: String, episodeUrl: String): List<String> {
        val value = rawValue.trim()
        if (value.isBlank()) return emptyList()

        val mirrorDocument = if (value.startsWith("http://", true) || value.startsWith("https://", true)) {
            runCatching { app.get(value, referer = episodeUrl).document }.getOrNull()
                ?: return emptyList()
        } else {
            val decoded = runCatching { base64Decode(value) }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: return emptyList()
            Jsoup.parse(decoded, episodeUrl)
        }

        val urls = linkedSetOf<String>()
        // Prefer the real player container so unrelated ad iframes are never mistaken for streams.
        mirrorDocument.select(
            "#embed_holder iframe[src], #pembed iframe[src], .player-embed iframe[src], " +
                "#embed_holder video[src], #embed_holder source[src]"
        ).forEach { element ->
            val raw = element.attr("src").ifBlank { element.attr("data-src") }
            fixUrlNull(raw)?.let(urls::add)
        }
        mirrorDocument.select("meta[itemprop=embedUrl], meta[itemprop=contentUrl]").forEach { meta ->
            fixUrlNull(meta.attr("content"))?.let(urls::add)
        }
        return urls.toList()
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
            val url = fixUrlNull(raw.trim().replace("&amp;", "&")) ?: return
            if (url.startsWith("http", true)) candidates.add(url)
        }

        // Read the site's actual server selector. The option value is commonly a
        // /v/1/, /v/2/, etc. mirror-page URL; data-em anchors are also supported
        // by the shared AnimeStream implementation.
        val mirrors = document.select(
            "select.mirror > option[data-index], .mobius select option[data-index], " +
                "ul.mirror a[data-em]"
        )
        for (mirror in mirrors) {
            val value = if (mirror.tagName() == "option") mirror.attr("value") else mirror.attr("data-em")
            if (value.isBlank()) continue
            resolveMirrorPage(value, data).forEach(::addCandidate)
        }

        // Also retain any player already embedded directly in the episode page.
        document.select("meta[itemprop=embedUrl], meta[itemprop=contentUrl]").forEach {
            addCandidate(it.attr("content"))
        }
        document.select(
            "#embed_holder iframe[src], #pembed iframe[src], .player-embed iframe[src], " +
                "#embed_holder video[src], #embed_holder source[src]"
        ).forEach { element ->
            addCandidate(element.attr("src").ifBlank { element.attr("data-src") })
        }

        // Match the established DonghuaStream/Phisher pattern: read the player
        // iframe from the site's selected server, preserve that exact URL, and
        // hand it directly to CloudStream's extractor with the iframe as referer.
        // CloudStream's GeoDailymotion extractor already understands Geo URLs;
        // its Dailymotion extractor also understands /video/ and crawler/video paths.
        document.select("select option[value], [data-default-embed], [data-embed]").forEach { element ->
            val encoded = element.attr("value")
                .ifBlank { element.attr("data-default-embed") }
                .ifBlank { element.attr("data-embed") }
            if (encoded.isBlank()) return@forEach

            addCandidate(encoded)
            val decoded = runCatching { base64Decode(encoded) }.getOrNull().orEmpty()
            if (decoded.isNotBlank()) {
                val decodedDoc = Jsoup.parse(decoded, data)
                decodedDoc.select("iframe[src], iframe[data-src], video[src], source[src]").forEach { frame ->
                    addCandidate(frame.attr("src").ifBlank { frame.attr("data-src") })
                }
                Regex("""https?://[^\s"'<>]+""").findAll(decoded).forEach { match ->
                    addCandidate(match.value)
                }
            }
        }

        document.select(
            "iframe[src], iframe[data-src], iframe[data-lazy-src], " +
                "video[src], video[data-src], source[src], " +
                "[data-embed-url], [data-default-embed]"
        ).forEach { element ->
            listOf("src", "data-src", "data-lazy-src", "data-embed-url", "data-default-embed")
                .map { element.attr(it) }
                .filter { it.isNotBlank() }
                .forEach(::addCandidate)
        }

        var found = false
        for (candidate in candidates) {
            when {
                candidate.contains("rumble.com/embed/", true) -> {
                    found = loadRumbleLinks(candidate, callback) || found
                }
                candidate.contains("dailymotion.com", true) -> {
                    // Try the source's single Dailymotion video through the
                    // CloudStream-compatible metadata endpoint, with playback
                    // referer retained. Fall back to the native extractor only
                    // if the metadata adapter cannot resolve that candidate.
                    val resolved = loadDailymotionLinks(candidate, subtitleCallback, callback)
                    found = resolved || found
                    if (!resolved) {
                        found = loadExtractor(
                            candidate,
                            referer = data,
                            subtitleCallback,
                            callback
                        ) || found
                    }
                }
                else -> {
                    found = loadExtractor(
                        candidate,
                        referer = data,
                        subtitleCallback,
                        callback
                    ) || found
                }
            }
        }
        return found
    }
}
