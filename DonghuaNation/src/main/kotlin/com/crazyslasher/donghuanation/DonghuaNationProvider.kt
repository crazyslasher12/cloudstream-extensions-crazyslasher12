package com.crazyslasher.donghuanation

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.util.Locale

class DonghuaNationProvider : MainAPI() {
    override var mainUrl = "https://donghuanation.com"
    override var name = "DonghuaNation"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.OVA, TvType.Movie)

    // Keep the two proven homepage rows: newest episodes first, then popular titles.
    // Each row requests its matching server-rendered panel rather than mixing catalogues.
    override val mainPage = listOf(
        MainPageData("Latest Episodes", "latest", false),
        MainPageData("Popular", "popular", false)
    )

    private fun absoluteUrl(raw: String, baseUrl: String = mainUrl): String? {
        val value = raw.trim()
        if (value.isBlank() || value.startsWith("data:", true) || value.startsWith("javascript:", true)) return null

        if (value.startsWith("http://", true) || value.startsWith("https://", true)) return value
        val base = baseUrl.substringBefore('#').substringBefore('?')
        val origin = Regex("""^(https?://[^/]+)""", RegexOption.IGNORE_CASE).find(base)?.value
            ?: return null
        if (value.startsWith("//")) {
            val scheme = origin.substringBefore("://")
            return "$scheme:$value"
        }

        val rawPath = value.substringBefore('#').substringBefore('?')
        val query = value.substringAfter('?', "").substringBefore('#')
        val fragment = value.substringAfter('#', "")
        val basePath = base.removePrefix(origin)
        val combinedPath = when {
            rawPath.isEmpty() -> basePath
            rawPath.startsWith("/") -> rawPath
            else -> basePath.substringBeforeLast('/', "").let { directory ->
                if (directory.isEmpty()) "/$rawPath" else "$directory/$rawPath"
            }
        }

        val segments = mutableListOf<String>()
        combinedPath.split('/').forEach { segment ->
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                else -> segments.add(segment)
            }
        }
        val normalizedPath = "/" + segments.joinToString("/")
        return origin + normalizedPath +
            (if (value.contains('?')) "?$query" else "") +
            (if (value.contains('#')) "#$fragment" else "")
    }
    private fun Element.imageUrl(): String? {
        val img = selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "data-original-src", "src")
            .firstNotNullOfOrNull { key -> img.attr(key).takeIf { it.isNotBlank() && !it.startsWith("data:") } }
            ?: return null
        return absoluteUrl(raw)
    }

    private fun Element.cardTitle(): String =
        selectFirst("[title]")?.attr("title")?.trim()?.takeIf { it.isNotBlank() }
            ?: selectFirst("img[alt]")?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
            ?: selectFirst("h2, h3, h4, .title, .film-name, .name")?.text()?.trim()
            ?: text().trim().lineSequence().firstOrNull().orEmpty()

    private fun cleanTitle(value: String): String =
        value.replace(Regex("\\s+"), " ")
            .replace(Regex("(?i)\\s*[-|]\\s*watch.*$"), "")
            .trim()

    private fun parseCards(html: String, pageUrl: String, panel: String? = null): List<SearchResponse> {
        // The default "All" view under Recently Updated is the site's actual
        // newest-episode order. Do not use the narrower "New Release" filter:
        // it can surface completed/catalogue entries instead of recent episodes.
        val doc = Jsoup.parse(html, pageUrl)
        val root = when (panel) {
            "latest" -> {
                val heading = doc.select("h1, h2, h3, h4").firstOrNull {
                    cleanTitle(it.text()).equals("Recently Updated", ignoreCase = true)
                }
                heading?.parents()?.firstOrNull { section ->
                    section.select("a[href*='/anime/'], a[href*='/watch/']").size >= 5
                }
            }
            "popular" -> doc.selectFirst(".home-tab-panel[data-tab='popular']")
            else -> doc
        } ?: if (panel == null) doc else return emptyList()

        // Key by normalized series title as well as resolving watch links to the
        // anime page. This prevents nested image/title links from duplicating a row.
        val results = linkedMapOf<String, SearchResponse>()
        for (a in root.select("a[href*='/anime/'], a[href*='/watch/']")) {
            val card = a.parents().firstOrNull { it.selectFirst("img") != null } ?: a
            val rawHref = a.absUrl("href").ifBlank { absoluteUrl(a.attr("href"), pageUrl) ?: continue }
            val href = if (rawHref.contains("/anime/")) rawHref.substringBefore("?") else {
                val slug = Regex("""/watch/([a-z0-9-]+?)-episode-\d+""", RegexOption.IGNORE_CASE)
                    .find(rawHref)?.groupValues?.getOrNull(1)
                if (slug.isNullOrBlank()) continue else "$mainUrl/anime/$slug"
            }
            // Homepage links can be image-only: the series name may live on a
            // sibling element or be absent from the anchor entirely. Try the
            // surrounding card first, then derive a readable fallback from its URL.
            val titleCandidates = listOf(
                card.selectFirst("h2, h3, h4, .title, .film-name, .name")?.text().orEmpty(),
                card.selectFirst("img[alt]")?.attr("alt").orEmpty(),
                card.attr("title"),
                card.attr("aria-label"),
                a.attr("title"),
                a.attr("aria-label"),
                card.text(),
                a.cardTitle(),
                a.text()
            )
            val slug = Regex("""/(?:anime/([a-z0-9-]+)|watch/([a-z0-9-]+?)-episode-\d+)""", RegexOption.IGNORE_CASE)
                .find(rawHref)?.let { it.groupValues[1].ifBlank { it.groupValues[2] } }.orEmpty()
            val slugTitle = slug.replace('-', ' ')
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .joinToString(" ") { it.replaceFirstChar { ch -> ch.uppercase() } }
            val title = (titleCandidates.asSequence()
                .map { cleanTitle(it) }
                .firstOrNull { it.isNotBlank() && it.length <= 140 }
                ?: cleanTitle(slugTitle))
            if (title.isBlank() || title.length > 140) continue
            val poster = card.imageUrl() ?: a.imageUrl()
            val titleKey = title.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "")
            if (titleKey !in results) {
                results[titleKey] = newAnimeSearchResponse(title, href) {
                    posterUrl = poster
                    addDubStatus(dubExist = false, subExist = true)
                }
            }
        }
        return results.values.toList()
    }

    private fun pageUrl(data: String, page: Int): String {
        if (page <= 1) return data
        val separator = if (data.contains("?")) "&" else "?"
        return "$data${separator}page=$page"
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val panel = request.data.takeIf { it == "latest" || it == "popular" }
        val target = when (panel) {
            "latest" -> mainUrl
            "popular" -> {
                val pageParam = if (page > 1) "&pop_pg=$page" else ""
                "$mainUrl/?ru_tab=popular$pageParam"
            }
            else -> pageUrl(mainUrl, page)
        }
        val html = app.get(target, referer = mainUrl).text
        val results = parseCards(html, target, panel)
        return newHomePageResponse(request.name, results, hasNext = results.isNotEmpty() && page < 10)
    }
    override suspend fun search(query: String): List<SearchResponse>? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val candidates = listOf(
            "$mainUrl/search?keyword=$encoded",
            "$mainUrl/search?q=$encoded",
            "$mainUrl/?s=$encoded"
        )
        for (url in candidates) {
            val html = app.get(url, referer = mainUrl).text
            val results = parseCards(html, url)
            if (results.isNotEmpty()) return results
        }
        return emptyList()
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = absoluteUrl(url) ?: return null
        val html = app.get(pageUrl, referer = mainUrl).text
        val doc = Jsoup.parse(html, pageUrl)
        val title = cleanTitle(
            doc.selectFirst("h1")?.text()?.trim()
                ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                ?: return null
        )
        val poster = absoluteUrl(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?.takeIf { it.isNotBlank() }
                ?: doc.selectFirst("meta[name=twitter:image]")?.attr("content").orEmpty()
        )
        val firstImage: Element? = doc.selectFirst("img")
        val fallbackPoster: String? = poster ?: if (firstImage != null) {
            absoluteUrl(firstImage.attr("data-src").ifBlank {
                firstImage.attr("data-lazy-src").ifBlank { firstImage.attr("src") }
            })
        } else {
            null
        }
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(".description, .film-description, .content, .summary")?.text()?.trim()

        val episodeLinks = linkedMapOf<String, Element>()
        // The site currently uses /watch/ links; include common episode-list
        // containers as a fallback when its markup changes.
        for (a in doc.select("a[href*=/watch/], .episodes a[href], .episode-list a[href], a[href*='episode']")) {
            val href = a.attr("abs:href")
            if (href.isNotBlank() && (href.contains("/watch/") || a.parents().any {
                    it.classNames().any { cls -> cls.contains("episode") }
                })) {
                episodeLinks[href] = a
            }
        }

        val parsedEpisodes = episodeLinks.entries.mapIndexed { index, entry ->
            val anchor = entry.value
            val rawName = anchor.text().trim().ifBlank {
                anchor.selectFirst("[title]")?.attr("title")?.trim().orEmpty()
            }
            val number = Regex(
                """(?i)(?:episode|ep)\s*[-:# ]*([0-9]+(?:\.[0-9]+)?)"""
            ).find(rawName.ifBlank { entry.key })?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                ?: Regex("""-episode-(\d+)""", RegexOption.IGNORE_CASE)
                    .find(entry.key)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            val episodeNumber = number?.toInt() ?: (index + 1)
            val episodeName = when {
                rawName.isBlank() -> "Episode $episodeNumber"
                rawName.length > 100 -> "Episode $episodeNumber"
                else -> cleanTitle(rawName)
            }
            newEpisode(entry.key) {
                name = episodeName
                episode = episodeNumber
                season = 1
                posterUrl = anchor.imageUrl() ?: fallbackPoster
                description = rawName.takeIf { it.isNotBlank() && it != episodeName }
            }
        }
        val episodes = parsedEpisodes.toMutableList()

        // Long series can expose only the newest episode batch in their initial
        // HTML. If episode 1 resolves to this same series, restore the missing
        // leading numbers while preserving all episodes already parsed.
        val watchBases = episodeLinks.keys.mapNotNull { href ->
            val cleanHref = href.substringBefore("?").trimEnd('/')
            Regex("""^(https?://[^/]+/watch/.+)-episode-\d+$""", RegexOption.IGNORE_CASE)
                .find(cleanHref)?.groupValues?.getOrNull(1)
        }.distinct()
        val hasSeasonNavigation = doc.select(
            "a[href*='season'], .season-list, .seasons, [data-season]"
        ).isNotEmpty()
        val knownNumbers = episodes.mapNotNull { it.episode }.toSet()
        val firstKnownEpisode = knownNumbers.minOrNull() ?: 1

        if (watchBases.size == 1 && firstKnownEpisode > 1 && !hasSeasonNavigation) {
            val base = watchBases.single()
            val firstEpisodeExists = runCatching {
                val firstEpisodeDoc = app.get("$base-episode-1", referer = pageUrl).document
                val firstEpisodeTitle = cleanTitle(firstEpisodeDoc.selectFirst("h1")?.text().orEmpty())
                firstEpisodeTitle.startsWith(title, ignoreCase = true)
            }.getOrDefault(false)

            if (firstEpisodeExists) {
                for (number in 1 until firstKnownEpisode) {
                    if (number !in knownNumbers) {
                        episodes.add(newEpisode("$base-episode-$number") {
                            name = "Episode $number"
                            episode = number
                            season = 1
                            posterUrl = fallbackPoster
                        })
                    }
                }
            }
        }
        val sortedEpisodes = episodes.distinctBy { it.data }
            .sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: Int.MAX_VALUE }))

        return newAnimeLoadResponse(title, pageUrl, TvType.Anime) {
            posterUrl = fallbackPoster
            this.plot = plot
            addEpisodes(DubStatus.Subbed, sortedEpisodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val watchUrl = absoluteUrl(data) ?: return false
        val html = app.get(watchUrl, referer = mainUrl).text
        val doc = Jsoup.parse(html, watchUrl)
        // Current DonghuaNation player flow is API-driven. The server buttons
        // expose data-player-config-url; resolve the config API before generic scraping.
        var apiLinksFound = false
        val serverButtons = doc.select("[data-player-config-url]")
        val visitedPlayers = linkedSetOf<String>()

        suspend fun emitHls(streamUrl: String, label: String, streamReferer: String, headers: Map<String, String>) {
            val url = absoluteUrl(streamUrl, streamReferer) ?: return
            if (!url.contains(".m3u8", true)) return
            callback(newExtractorLink(source = name, name = label, url = url, type = ExtractorLinkType.M3U8) {
                referer = streamReferer
                this.headers = headers
            })
            apiLinksFound = true
        }

        suspend fun emitPlaylist(masterUrl: String, label: String, streamReferer: String, headers: Map<String, String>) {
            val master = absoluteUrl(masterUrl, streamReferer) ?: return
            emitHls(master, "$label · Auto", streamReferer, headers)
            try {
                val playlist = app.get(master, headers = headers, referer = streamReferer).text
                val lines = playlist.lines()
                for (i in lines.indices) {
                    if (!lines[i].contains("#EXT-X-STREAM-INF", true)) continue
                    val resolution = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE)
                        .find(lines[i])?.groupValues?.getOrNull(1)
                    val variantRaw = lines.getOrNull(i + 1)?.trim().orEmpty()
                    if (variantRaw.isBlank() || variantRaw.startsWith("#")) continue
                    val variant = absoluteUrl(variantRaw, master) ?: continue
                    val quality = resolution?.let { it + "p" } ?: "Variant"
                    emitHls(variant, "$label · $quality", streamReferer, headers)
                }
            } catch (_: Exception) {
                // Keep the master link if variant discovery is blocked.
            }
        }

        for (button in serverButtons) {
            val configPath = button.attr("data-player-config-url").trim()
            if (configPath.isBlank()) continue
            val serverName = button.text().trim().ifBlank { "DonghuaNation Server" }
            try {
                val configUrl = absoluteUrl(configPath, watchUrl) ?: continue
                val configText = app.get(configUrl, referer = watchUrl).text
                val config = org.json.JSONObject(configText)

                if (config.optString("provider") == "dailymotion") {
                    val videoId = config.optString("video_id")
                    if (videoId.isBlank()) continue
                    val playerId = config.optString("player_id").ifBlank { "x1j18a" }
                    if (!visitedPlayers.add("dm:$videoId")) continue
                    val metadataUrl = "https://www.dailymotion.com/player/metadata/video/$videoId"
                    val metadataResponse = app.get(
                        metadataUrl,
                        headers = mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"),
                        referer = mainUrl
                    )
                    val metadata = org.json.JSONObject(metadataResponse.text)
                    val metadataCookie = metadataResponse.headers["Set-Cookie"].orEmpty()
                    val qualities = metadata.optJSONObject("qualities") ?: continue
                    val autoEntries = qualities.optJSONArray("auto")
                    val autoUrl = autoEntries?.optJSONObject(0)?.optString("url").orEmpty()
                    val metadataId = metadata.optString("id").ifBlank { videoId }
                    val streamHeaders = linkedMapOf(
                        "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
                        "Referer" to "https://geo.dailymotion.com/player/$playerId.html?video=$metadataId"
                    )
                    val cookiePairs = linkedMapOf<String, String>()
                    val cookieMatches = Regex("""(?:^|[,;])\s*([A-Za-z0-9_]+)=([^;,\s]+)""").findAll(metadataCookie)
                    for (match in cookieMatches) {
                        val cookieName = match.groupValues[1]
                        if (cookieName == "v1st" || cookieName == "dmvk" || cookieName == "ts") {
                            cookiePairs[cookieName] = match.groupValues[2]
                        }
                    }
                    if (!cookiePairs.containsKey("v1st")) {
                        val visitor = Regex("""[?&]dmV1st=([A-Za-z0-9]+)""")
                            .find(autoUrl)?.groupValues?.getOrNull(1)
                        if (!visitor.isNullOrBlank()) cookiePairs["v1st"] = visitor
                    }
                    if (cookiePairs.isNotEmpty()) {
                        streamHeaders["Cookie"] = cookiePairs.entries.joinToString("; ") { it.key + "=" + it.value }
                    }

                    val subtitles = metadata.optJSONObject("subtitles")?.optJSONObject("data")
                    if (subtitles != null) {
                        val keys = subtitles.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            val entry = subtitles.optJSONObject(key) ?: continue
                            val urls = entry.optJSONArray("urls") ?: continue
                            val subtitleUrl = urls.optString(0)
                            if (subtitleUrl.isNotBlank()) {
                                subtitleCallback(SubtitleFile(entry.optString("label").ifBlank { key }, subtitleUrl))
                            }
                        }
                    }
                    // Keep Dailymotion's signed HLS master as one adaptive link.
                    // Child quality playlists may be video-only; the master preserves
                    // its AUDIO renditions so ExoPlayer can pair audio and video.
                    if (autoUrl.isNotBlank()) {
                        emitHls(autoUrl, "$serverName · Auto", streamHeaders["Referer"]!!, streamHeaders)
                    }
                    continue
                }

                var embedUrl = config.optString("embed_url")
                if (embedUrl.isBlank()) continue
                if (embedUrl.contains("/stream/embed/")) {
                    val encoded = embedUrl.substringAfterLast('/').substringBefore('?')
                    val decoded = runCatching { base64Decode(encoded) }.getOrNull().orEmpty()
                    embedUrl = runCatching { org.json.JSONObject(decoded).optString("u") }.getOrDefault("")
                }
                embedUrl = absoluteUrl(embedUrl, configUrl) ?: continue
                if (!embedUrl.contains("xianxiaplayer.online", true)) {
                    // Let CloudStream's registered extractors try every external mirror,
                    // including Rumble; unsupported hosts simply return no links.
                    if (loadExtractor(embedUrl, referer = watchUrl, subtitleCallback, callback)) {
                        apiLinksFound = true
                    }
                    continue
                }
                if (!visitedPlayers.add(embedUrl)) continue

                val embedHtml = app.get(embedUrl, referer = watchUrl).text
                val configEndpoint = Regex(
                    """https://xianxiaplayer\.online/api/v1/embed/[A-Za-z0-9-]+/config\?token=[^"'<>\s]+"""
                ).find(embedHtml)?.value ?: continue
                val playerConfigUrl = absoluteUrl(configEndpoint, embedUrl) ?: continue
                val playerConfigText = app.get(playerConfigUrl, referer = embedUrl).text
                val playerConfig = org.json.JSONObject(playerConfigText).optJSONObject("data") ?: continue
                val sourcesArray = playerConfig.optJSONArray("sources") ?: continue
                var masterUrl = ""
                for (i in 0 until sourcesArray.length()) {
                    val candidate = sourcesArray.optJSONObject(i)?.optString("src").orEmpty()
                    if (candidate.isNotBlank()) { masterUrl = candidate; break }
                }
                if (masterUrl.isBlank()) continue

                val tracks = playerConfig.optJSONArray("tracks")
                if (tracks != null) {
                    for (i in 0 until tracks.length()) {
                        val track = tracks.optJSONObject(i) ?: continue
                        val subtitleUrl = track.optString("src")
                        val language = track.optString("label").ifBlank { track.optString("srclang") }
                        if (subtitleUrl.isNotBlank() && language.isNotBlank()) {
                            subtitleCallback(SubtitleFile(language, subtitleUrl))
                        }
                    }
                }
                val playerHeaders = mapOf(
                    "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
                    "Referer" to "https://xianxiaplayer.online/"
                )
                emitPlaylist(masterUrl, serverName, embedUrl, playerHeaders)
            } catch (_: Exception) {
                // A failed mirror must not block the other server buttons.
            }
        }

        if (apiLinksFound) return true

        val sources = linkedSetOf<String>()

        fun addCandidate(rawValue: String?, baseUrl: String = watchUrl) {
            if (rawValue.isNullOrBlank()) return
            var value = rawValue.trim().trim('"', '\'')
                .replace("\\/", "/")
                .replace("&amp;", "&")
                .replace("\\u0026", "&")
                .replace("\\u003d", "=")
                .replace("\\u002f", "/")
            value = absoluteUrl(value, baseUrl) ?: return
            value = value.trimEnd('.', ',', ';', ')', ']', '}')
            if ((value.startsWith("http://") || value.startsWith("https://")) &&
                !value.contains("javascript:", true) && !value.startsWith("data:")) {
                sources.add(value)
            }
        }

        // Standard and lazy-loaded player elements, including alternate data attributes.
        doc.select("iframe, video, source, a[href], button, [role=button], [onclick], [data-src], [data-url], [data-link], [data-embed], [data-iframe], [data-href], [data-server], [data-player], [data-player-config-url]").forEach { el ->
            listOf("src", "data-src", "data-lazy-src", "data-url", "data-link", "data-embed", "data-iframe", "data-href", "data-server", "data-player", "data-player-config-url", "data-id", "data-index", "data-source", "data-value", "value", "href", "content").forEach { key ->
                val value = el.absUrl(key).ifBlank { el.attr(key) }
                if (value.isNotBlank()) addCandidate(value)
            }
            val onclick = el.attr("onclick")
            if (onclick.isNotBlank()) Regex("""https?://[^\s"'<>]+""").findAll(onclick).forEach { addCandidate(it.value) }
        }

        // DonghuaNation's player can store each server as a Base64-encoded HTML
        // fragment inside an option value (the Mobius/AnimeX-style player pattern).
        // Decode those values before searching for iframe/video URLs; scanning the
        // raw option value alone only sees opaque Base64 and returns no links.
        val serverOptions = doc.select(
            ".mobius option, option[data-index], select option[value], [data-server], [data-player], [data-index], [data-source], [data-embed-id]"
        )
        for (option in serverOptions) {
            val encoded = listOf(
                "value", "data-src", "data-url", "data-link", "data-embed", "data-content", "data-server", "data-player", "data-index", "data-id", "data-source", "data-embed-id"
            ).firstNotNullOfOrNull { key ->
                option.attr(key).trim().takeIf { it.isNotBlank() }
            } ?: continue

            addCandidate(encoded)
            val decoded = runCatching { base64Decode(encoded) }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() && it != encoded }
                ?: continue

            // Some providers encode a complete iframe fragment, others encode
            // only the final URL. Handle both without assuming a particular host.
            addCandidate(decoded)
            val decodedDoc = Jsoup.parse(decoded, watchUrl)
            decodedDoc.select(
                "iframe[src], video[src], video source[src], source[src], a[href], [data-src], [data-url], [data-link], [data-embed]"
            ).forEach { decodedEl ->
                listOf("src", "data-src", "data-url", "data-link", "data-embed", "href").forEach { key ->
                    val nestedValue = decodedEl.attr("abs:$key").ifBlank { decodedEl.attr(key) }
                    if (nestedValue.isNotBlank()) addCandidate(nestedValue)
                }
            }
            Regex("""https?://[^\s"'<>\\]+""").findAll(decoded)
                .forEach { addCandidate(it.value) }
        }

        // Some player scripts keep Base64-encoded server payloads outside <option>.
        // Only inspect long Base64-looking literals to avoid decoding ordinary text.
        doc.select("script:not([src])").forEach { script ->
            val scriptText = script.data().ifBlank { script.html() }
            Regex("""["']([A-Za-z0-9_+/=-]{48,})["']""").findAll(scriptText).forEach literalLoop@ { match ->
                val encoded = match.groupValues[1]
                val decoded = runCatching { base64Decode(encoded) }.getOrNull()
                    ?.takeIf { it.contains("iframe", true) || it.contains("http", true) || it.contains("video", true) }
                    ?: return@forEach
                addCandidate(decoded)
                val decodedDoc = Jsoup.parse(decoded, watchUrl)
                decodedDoc.select("iframe[src], video[src], source[src], a[href]").forEach { decodedEl ->
                    listOf("src", "href").forEach { key ->
                        val nestedValue = decodedEl.attr("abs:$key").ifBlank { decodedEl.attr(key) }
                        if (nestedValue.isNotBlank()) addCandidate(nestedValue)
                    }
                }
            }
        }

        // Dailymotion's current embed format carries the video ID on the script tag.
        doc.select("script[data-video]").forEach { script ->
            val videoId = script.attr("data-video").trim()
            if (videoId.matches(Regex("""[A-Za-z0-9]+"""))) addCandidate("https://www.dailymotion.com/video/$videoId")
        }

        // Player configuration is often embedded in inline JSON/JavaScript or srcdoc.
        doc.select("script:not([src]), iframe[srcdoc]").forEach { el ->
            val text = if (el.tagName() == "iframe") el.attr("srcdoc") else el.data().ifBlank { el.html() }
            val normalized = text.replace("\\/", "/").replace("\\u002F", "/", true)
                .replace("\\u003A", ":", true).replace("&amp;", "&")
            Regex("""https?://[^\s"'<>\\]+""").findAll(normalized).forEach { addCandidate(it.value) }
            // Player configs often store relative file/embed paths rather than absolute URLs.
            Regex("""["']((?:\.\.?/|/)[^"'<>\s]+)["']""")
                .findAll(normalized).forEach { match -> addCandidate(match.groupValues[1]) }
            if (el.tagName() == "iframe" && text.isNotBlank()) {
                val nested = Jsoup.parse(text, watchUrl)
                nested.select("[src], [data-src], [data-url], a[href]").forEach { nestedEl ->
                    listOf("src", "data-src", "data-url", "href").forEach { key -> addCandidate(nestedEl.attr(key)) }
                }
            }
        }

        // Some providers expose a same-site embed page before the actual player.
        // Follow one same-site level, as common CloudStream providers do, then
        // send external hosts to the registered extractor implementations.
        fun isSameSite(url: String): Boolean {
            val root = mainUrl.trimEnd('/')
            val wwwRoot = root.replace("://", "://www.")
            return url.equals(root, true) || url.startsWith("$root/", true) ||
                url.equals(wwwRoot, true) || url.startsWith("$wwwRoot/", true)
        }
        val sameSitePages = sources.filter { candidate ->
            isSameSite(candidate) &&
                !candidate.equals(mainUrl, true) &&
                !candidate.contains("/watch/", true) &&
                !candidate.contains("/anime/", true) &&
                !candidate.contains("/search", true)
        }.toList()
        for (embedPage in sameSitePages) {
            if (embedPage == watchUrl) continue
            try {
                val nestedHtml = app.get(embedPage, referer = watchUrl).text
                val nestedDoc = Jsoup.parse(nestedHtml, embedPage)
                nestedDoc.select("iframe, video, source, a[href], [data-src], [data-url], [data-link], [data-embed], [data-iframe], [data-href]").forEach { nestedEl ->
                    listOf("src", "data-src", "data-lazy-src", "data-url", "data-link", "data-embed", "data-iframe", "data-href", "href", "content").forEach { key ->
                        val nestedValue = nestedEl.absUrl(key).ifBlank { nestedEl.attr(key) }
                        if (nestedValue.isNotBlank()) addCandidate(nestedValue, embedPage)
                    }
                    val onclick = nestedEl.attr("onclick")
                    if (onclick.isNotBlank()) {
                        Regex("""https?://[^\s"'<>]+""").findAll(onclick).forEach { addCandidate(it.value, embedPage) }
                    }
                }
                nestedDoc.select("script:not([src]), iframe[srcdoc]").forEach { nestedScript ->
                    val scriptText = if (nestedScript.tagName() == "iframe") nestedScript.attr("srcdoc")
                        else nestedScript.data().ifBlank { nestedScript.html() }
                    val normalizedScript = scriptText.replace("\\/", "/")
                        .replace("\\u002F", "/", true)
                        .replace("\\u003A", ":", true)
                        .replace("&amp;", "&")
                    Regex("""https?://[^\s"'<>\\]+""").findAll(normalizedScript)
                        .forEach { addCandidate(it.value, embedPage) }
                    Regex("""["']((?:\.\.?/|/)[^"'<>\s]+)["']""").findAll(normalizedScript)
                        .forEach { match -> addCandidate(match.groupValues[1], embedPage) }
                }
            } catch (_: Exception) {
                // A dead or protected mirror must not prevent other servers from loading.
            }
        }

        // Decode URL-encoded embed addresses once, without altering normal URLs.
        sources.toList().forEach { candidate ->
            if (candidate.contains("%3A%2F%2F", true)) {
                try { addCandidate(java.net.URLDecoder.decode(candidate, "UTF-8")) } catch (_: Exception) { }
            }
        }

        var found = false
        for (source in sources) {
            try {
                val lower = source.lowercase(Locale.ROOT)
                val directType = when {
                    Regex("""\.m3u8(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.M3U8
                    Regex("""\.(?:mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.VIDEO
                    Regex("""\.mpd(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.DASH
                    else -> null
                }
                if (directType != null) {
                    callback(newExtractorLink(source = name, name = "DonghuaNation", url = source, type = directType) {
                        referer = watchUrl
                    })
                    found = true
                } else if (
                    !isSameSite(source) && loadExtractor(source, referer = watchUrl, subtitleCallback, callback)
                ) {
                    found = true
                }
            } catch (_: Exception) {
                // Continue to other servers if one host is unavailable or unsupported.
            }
        }
        return found
    }
}
