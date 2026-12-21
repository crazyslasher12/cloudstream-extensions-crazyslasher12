package com.crazyslasher.donghuanation

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.util.Base64
import java.util.Locale

class DonghuaNationProvider : MainAPI() {
    private fun Element.isCommunityElement(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
    ) != null

    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null
    override var mainUrl = "https://donghuanation.com"
    override var name = "DonghuaNation"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override var sequentialMainPage = true
    override var sequentialMainPageDelay = 100L
    override var sequentialMainPageScrollDelay = 100L
    override val supportedTypes = setOf(TvType.Anime, TvType.OVA, TvType.Movie)

    // Mirror DonghuaNation's own homepage sections and their source ordering.
    override val mainPage = listOf(
        MainPageData("Featured Series", "spotlight", false),
        MainPageData("Weekly Schedule", "weekly-schedule", false),
        MainPageData("Recently Updated", "recent", false),
        MainPageData("Popular Episodes", "popular-episodes", false),
        MainPageData("New Donghua", "new-donghua", false),
        MainPageData("Top Trending", "trending", false),
        MainPageData("Completed Donghua", "completed", false),
        MainPageData("Recommendations", "recommendation", false),
        MainPageData("Release Schedule", "schedule", false)
    )

    private val mobileUserAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"

    private fun absoluteUrl(raw: String, base: String = mainUrl): String? {
        val value = raw.trim()
        if (value.isBlank() ||
            value.startsWith("data:", true) ||
            value.startsWith("javascript:", true) ||
            value.startsWith("about:", true)
        ) return null

        return runCatching { URI(base).resolve(value).toString() }.getOrNull()
    }

    private fun normalizeTitle(value: String): String =
        value.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")

    private fun imageUrl(element: Element?, base: String): String? {
        val image = element?.selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { key ->
                image.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return absoluteUrl(raw, base)
    }

    private fun seriesUrl(raw: String, base: String): String? {
        val resolved = absoluteUrl(raw, base) ?: return null
        val path = runCatching { URI(resolved).path.orEmpty() }.getOrDefault("")
        if (path.startsWith("/anime/")) {
            return resolved.substringBefore("?").substringBefore("#")
        }

        val slug = Regex(
            """^/watch/([a-z0-9-]+?)-episode-\d+/?$""",
            RegexOption.IGNORE_CASE
        ).find(path)?.groupValues?.getOrNull(1) ?: return null

        return "$mainUrl/anime/$slug"
    }

    private fun homeCards(html: String, pageUrl: String, panel: String): List<SearchResponse> {
        val doc = Jsoup.parse(html, pageUrl)

        // Keep the site's known tab panels as the first choice for the two existing rows.
        val tabCards = when (panel) {
            "recent" -> doc.select("#recentSection .home-tab-panel[data-tab='all'] .anime-card").toList()
            "completed" -> doc.select("#recentSection .home-tab-panel[data-tab='completed'] .anime-card").toList()
            "popular-episodes" -> {
                var cards = doc.select("#recentSection .home-tab-panel[data-tab='popular'] .anime-card").toList()
                if (cards.isEmpty()) {
                    val template = doc.selectFirst(
                        "#recentSection .home-tab-panel[data-tab='popular'] template.dn-defer"
                    )
                    if (template != null) {
                        cards = Jsoup.parseBodyFragment(template.html(), pageUrl)
                            .select(".anime-card").toList()
                    }
                }
                cards
            }
            else -> emptyList()
        }

        val headingAliases = when (panel) {
            "recent" -> setOf("recently updated")
            "new-donghua" -> setOf("new donghua")
            "future-releases" -> setOf("future releases")
            "trending" -> setOf("top trending donghua", "top trending")
            "completed" -> setOf("completed donghua")
            "recommendation" -> setOf("recommendation")
            "schedule" -> emptySet()
            else -> emptySet()
        }

        val anchors: List<Element> = when {
            tabCards.isNotEmpty() -> tabCards.mapNotNull {
                it.selectFirst("a[href*='/watch/'], a[href*='/anime/']")
            }
            panel == "spotlight" -> doc.select(".dn-spotlight__content a[href*='/watch/'], .dn-spotlight__content a[href*='/anime/']").toList()
            panel == "weekly-schedule" -> doc.select(".wsch-mode-panel a[href*='/watch/'], .wsch-mode-panel a[href*='/anime/']").toList()
            panel == "schedule" -> doc.select("a[href*='/watch/'], a[href*='/anime/']").toList()
            else -> {
                val heading = doc.select("h1, h2, h3, h4").firstOrNull {
                    normalizeTitle(it.text()) in headingAliases
                }

                var container: Element? = heading
                var section: Element? = null
                while (container != null) {
                    val candidates = container.select("a[href*='/watch/'], a[href*='/anime/']")
                    val nestedSectionHeadings = container.select("h1, h2, h3, h4").count {
                        normalizeTitle(it.text()) in setOf(
                            "recently updated", "new donghua", "top trending donghua",
                            "top trending", "completed donghua", "recommendation"
                        )
                    }
                    if (candidates.isNotEmpty() && candidates.size <= 40 && nestedSectionHeadings <= 1) {
                        section = container
                        break
                    }
                    container = container.parent()
                }
                section?.select("a[href*='/watch/'], a[href*='/anime/']")?.toList().orEmpty()
            }
        }

        val results = linkedMapOf<String, SearchResponse>()
        for (anchor in anchors) {
            val href = seriesUrl(anchor.attr("href"), pageUrl) ?: continue
            val image = anchor.selectFirst("img")
            val title = anchor.attr("title").trim()
                .ifBlank { image?.attr("alt")?.trim().orEmpty() }
                .ifBlank { anchor.selectFirst(".card-title, .title, h2, h3, h4")?.text()?.trim().orEmpty() }
                .ifBlank { anchor.text().trim() }
                .replace(Regex("""(?i)^\s*(?:ONA|TV|Special|Movie)?\s*(?:Ep(?:isode)?\s*\d+)?\s*(?:4K|HD)?\s*"""), "")
                .replace(Regex("""^\s*\d+\s+"""), "")
                .replace(Regex("""(?i)\s*[-|:]?\s*(?:Episode|Ep\.?)\s*#?\s*\d+(?:\.\d+)?(?:\s*(?:\[[^]]*]|\([^)]*\)|4K|HD|SUB.*))?$"""), "")
                .replace(Regex("""(?i)\s+\d{1,4}(?:\.\d+)?\s*(?:\[[^]]*]|\([^)]*\)|4K|HD|SUB.*)$"""), "")
                .replace(Regex("""\s*[•·]\s*★.*$"""), "")
                .trim()
            if (title.isBlank()) continue

            if (!results.containsKey(href)) {
                results[href] = newAnimeSearchResponse(title, href) {
                    posterUrl = imageUrl(anchor, pageUrl)
                        ?: imageUrl(anchor.parent(), pageUrl)
                    addDubStatus(dubExist = false, subExist = true)
                }
            }
        }
        return results.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        // DonghuaNation paginates the Recently Updated catalogue at /page/N.
        // Other homepage tabs are finite site sections and should not be
        // repeatedly scraped as if they had additional pages.
        if (page > 1 && request.data != "recent") {
            return newHomePageResponse(request.name, emptyList(), hasNext = false)
        }

        val pageUrl = when (request.data) {
            "recent" -> if (page == 1) "$mainUrl/" else "$mainUrl/page/$page"
            "new-donghua" -> "$mainUrl/?ru_tab=new-release"
            "popular-episodes" -> "$mainUrl/?ru_tab=popular"
            "completed" -> "$mainUrl/?ru_tab=completed"
            "schedule" -> "$mainUrl/schedule"
            else -> "$mainUrl/"
        }
        val html = app.get(pageUrl, referer = mainUrl).text
        val results = homeCards(html, pageUrl, request.data)
        val pageText = Jsoup.parse(html).text()
        val totalPages = Regex("""(?i)Page\s+\d+\s+of\s+(\d+)""")
            .find(pageText)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val hasNext = request.data == "recent" && totalPages != null && page < totalPages
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    private fun matchesSearch(title: String, query: String): Boolean {
        val terms = normalizeTitle(query).split(" ").filter { it.isNotBlank() }
        if (terms.isEmpty()) return false

        val titleWords = normalizeTitle(title).split(" ").filter { it.isNotBlank() }
        return terms.all { term ->
            titleWords.any { word ->
                word == term || (term.length >= 3 && word.startsWith(term))
            }
        }
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        if (query.isBlank()) return emptyList()

        // This is the site's real search route. The old keyword fallback returned
        // generic catalogue cards and made unrelated titles look like search hits.
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val pageUrl = "$mainUrl/search?q=$encoded"
        val doc = app.get(pageUrl, referer = mainUrl).document

        val cards = doc.select(".re-card-grid .re-card-item").toList()
            .ifEmpty { doc.select("a.re-card-link").toList() }

        val results = linkedMapOf<String, SearchResponse>()
        for (card in cards) {
            val anchor = card.selectFirst("a.re-card-link[href]")
                ?: if (card.tagName() == "a") card else card.selectFirst("a[href]")
                ?: continue

            val title = card.selectFirst("img.re-card-img[alt]")?.attr("alt")?.trim()
                .orEmpty()
                .ifBlank { card.selectFirst(".re-card-title, h3, h2")?.text()?.trim().orEmpty() }
            if (title.isBlank() || !matchesSearch(title, query)) continue

            val href = seriesUrl(anchor.attr("href"), pageUrl) ?: continue
            if (!results.containsKey(href)) {
                results[href] = newAnimeSearchResponse(title, href) {
                    posterUrl = imageUrl(card, pageUrl) ?: imageUrl(anchor, pageUrl)
                    addDubStatus(dubExist = false, subExist = true)
                }
            }
        }
        return results.values.toList()
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = absoluteUrl(url) ?: return null
        val doc = app.get(pageUrl, referer = mainUrl).document

        val title = doc.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: return null

        val poster = absoluteUrl(
            doc.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(),
            pageUrl
        ) ?: imageUrl(doc.selectFirst(".series-poster, .anime-poster, .poster"), pageUrl)

        val plot = doc.selectFirst("meta[name=description]")?.attr("content")
            ?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(".series-description, .description, .synopsis")?.text()?.trim()

        // The public detail page styles the current range as .ep-pill, but
        // older ranges can also remain in other hidden episode-list containers.
        // Merge every same-series watch anchor found in the document; do not let
        // the presence of the first visible range suppress the remaining archive.
        val rawSlug = runCatching {
            URI(pageUrl).path.orEmpty().trimEnd('/').substringAfterLast('/')
        }.getOrDefault("")
        val seriesSlug = rawSlug.replace(
            Regex("""(?i)-episode-\d+(?:\.\d+)?$"""), ""
        )
        val episodeAnchors = (
            doc.select(".ep-pill[href*='/watch/']") +
                doc.select("a[href*='/watch/']").filter { anchor ->
                    val href = absoluteUrl(anchor.attr("href"), pageUrl) ?: return@filter false
                    val slug = runCatching {
                        URI(href).path.orEmpty().trimEnd('/').substringAfterLast('/')
                    }.getOrDefault("")
                    slug.startsWith("$seriesSlug-episode-", true)
                }
            ).filterNot { it.isCommunityElement() }.distinctBy { it.attr("href") }

        val episodes = episodeAnchors.mapNotNull { anchor ->
            val episodeUrl = absoluteUrl(anchor.attr("href"), pageUrl) ?: return@mapNotNull null
            val number = anchor.attr("data-ep").toIntOrNull()
                ?: Regex("""-episode-(\d+)""", RegexOption.IGNORE_CASE)
                    .find(episodeUrl)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: return@mapNotNull null
            if (number < 1) return@mapNotNull null

            newEpisode(episodeUrl) {
                name = "Episode $number"
                episode = number
                season = 1
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }

        return newAnimeLoadResponse(title, pageUrl, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    private fun decodeEmbedUrl(raw: String, base: String): String? {
        val resolved = absoluteUrl(raw, base) ?: return null
        if (!resolved.contains("/stream/embed/")) return resolved

        val token = resolved.substringAfter("/stream/embed/")
            .substringBefore("?")
            .trimEnd('/')
        if (token.isBlank()) return null

        return runCatching {
            val normalized = token.replace('-', '+').replace('_', '/')
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            val decoded = String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
            val target = JSONObject(decoded).optString("u")
            absoluteUrl(target, resolved)
        }.getOrNull()
    }

    private suspend fun loadRumbleLinks(
        candidate: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val embedId = Regex("""rumble\.com/embed/(v[a-z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(candidate)?.groupValues?.getOrNull(1) ?: return false
        val requestUrl = "https://rumble.com/embedJS/u3/?request=video&ver=2&v=" +
            java.net.URLEncoder.encode(embedId, "UTF-8")
        val body = com.crazyslasher.common.cancellableRunCatching {
            app.get(requestUrl, referer = "https://rumble.com/").text.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() && it != "false" && !it.startsWith("<") }
            ?: return false
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return false
        val streams = linkedMapOf<String, String>()
        val variants = root.optJSONObject("ua")?.optJSONObject("hls")
        if (variants != null) {
            val keys = variants.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val stream = variants.optJSONObject(key)?.optString("url").orEmpty()
                if (stream.startsWith("https://") || stream.startsWith("http://")) {
                    streams.putIfAbsent(key.ifBlank { "Rumble" }, stream)
                }
            }
        }
        val fallback = root.optJSONObject("u")?.optJSONObject("hls")?.optString("url").orEmpty()
        if (fallback.startsWith("https://") || fallback.startsWith("http://")) {
            streams.putIfAbsent("Rumble", fallback)
        }
        var emitted = false
        for ((label, stream) in streams) {
            callback(newExtractorLink(name, "Rumble · $label", stream, ExtractorLinkType.M3U8) {
                referer = "https://rumble.com/"
                quality = Qualities.Unknown.value
            })
            emitted = true
        }
        return emitted
    }

    private suspend fun loadDailymotion(
        config: JSONObject,
        serverName: String,
        watchUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val videoId = config.optString("video_id").trim()
        if (videoId.isBlank()) return false

        val playerId = config.optString("player_id").ifBlank { "x1j18a" }
        val metadataUrl = "https://www.dailymotion.com/player/metadata/video/$videoId"

        return try {
            val metadataResponse = app.get(
                metadataUrl,
                headers = mapOf(
                    "User-Agent" to mobileUserAgent,
                    "Accept" to "application/json",
                    "Accept-Language" to "en-US,en;q=0.9",
                    "Origin" to "https://geo.dailymotion.com"
                ),
                referer = "https://geo.dailymotion.com/player/$playerId.html?video=$videoId"
            )
            val metadata = JSONObject(metadataResponse.text)
            val qualities = metadata.optJSONObject("qualities")
            val autoUrl = qualities?.optJSONArray("auto")?.let { streams ->
                (0 until streams.length()).firstNotNullOfOrNull { index ->
                    streams.optJSONObject(index)?.optString("url")
                        ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                        ?.takeIf {
                            it.contains(".m3u8", true) ||
                                Regex("""(?i)\.(?:pmp4|mp4)(?:$|[?#])""").containsMatchIn(it)
                        }
                }
            }.orEmpty()

            val subtitleData = metadata.optJSONObject("subtitles")?.optJSONObject("data")
            if (subtitleData != null) {
                val keys = subtitleData.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val entry = subtitleData.optJSONObject(key) ?: continue
                    val urls = entry.optJSONArray("urls") ?: continue
                    for (index in 0 until urls.length()) {
                        val subtitleUrl = urls.optString(index)
                        if (subtitleUrl.startsWith("https://") || subtitleUrl.startsWith("http://")) {
                            subtitleCallback(
                                newSubtitleFile(cleanSubtitleLabel(entry.optString("label").ifBlank { key }), subtitleUrl)
                            )
                        }
                    }
                }
            }

            var emitted = false
            if (autoUrl.isNotBlank()) {
                val metadataId = metadata.optString("id").ifBlank { videoId }
                val playerReferer =
                    "https://geo.dailymotion.com/player/$playerId.html?video=$metadataId"
                val headers = linkedMapOf(
                    "User-Agent" to mobileUserAgent,
                    "Referer" to playerReferer
                )
                val visitor = Regex("""[?&]dmV1st=([^&]+)""")
                    .find(autoUrl)?.groupValues?.getOrNull(1)
                if (!visitor.isNullOrBlank()) headers["Cookie"] = "v1st=$visitor"

                callback(
                    newExtractorLink(
                        source = name,
                        name = "$serverName · Auto",
                        url = autoUrl,
                        type = if (autoUrl.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) {
                        referer = playerReferer
                        this.headers = headers
                    }
                )
                emitted = true
            }
            val native = loadExtractorWithEmission(
                "https://www.dailymotion.com/video/$videoId",
                referer = watchUrl,
                subtitleCallback,
                callback
            )
            emitted || native
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadExtractorWithEmission(
                "https://www.dailymotion.com/video/$videoId",
                referer = watchUrl,
                subtitleCallback,
                callback
            )
        }
    }

    private suspend fun loadMyplayer(
        embedUrl: String,
        serverName: String,
        watchUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val embedHtml = app.get(embedUrl, referer = watchUrl).text
        val configUrl = Regex(
            """https://xianxiaplayer\.online/api/v1/embed/[A-Za-z0-9-]+/config\?token=[^"'<>\s]+"""
        ).find(embedHtml)?.value ?: return false

        val configText = app.get(configUrl, referer = embedUrl).text
        val data = JSONObject(configText).optJSONObject("data") ?: return false
        val headers = mapOf(
            "User-Agent" to mobileUserAgent,
            "Referer" to "https://xianxiaplayer.online/"
        )

        var found = false
        val sources = data.optJSONArray("sources")
        if (sources != null) {
            for (i in 0 until sources.length()) {
                val source = sources.optJSONObject(i) ?: continue
                val streamUrl = source.optString("src").trim()
                val streamType = source.optString("type")
                val directType = when {
                    streamType.contains("hls", true) || streamUrl.contains(".m3u8", true) ||
                        streamUrl.contains("kind=manifest", true) -> ExtractorLinkType.M3U8
                    streamType.contains("mp4", true) || streamUrl.contains(".mp4", true) || streamUrl.contains(".pmp4", true) -> ExtractorLinkType.VIDEO
                    else -> null
                }
                if (streamUrl.isBlank() || directType == null) continue

                val qualityLabel = source.optString("label").ifBlank { "Auto" }
                val displayName = if (qualityLabel.equals("Original", true)) {
                    "$serverName · Auto"
                } else {
                    "$serverName · $qualityLabel"
                }

                callback(
                    newExtractorLink(
                        source = name,
                        name = displayName,
                        url = streamUrl,
                        type = directType
                    ) {
                        referer = embedUrl
                        this.headers = headers
                        quality = getQualityFromName(qualityLabel)
                    }
                )
                found = true
            }
        }

        val tracks = data.optJSONArray("tracks")
        if (tracks != null) {
            for (i in 0 until tracks.length()) {
                val track = tracks.optJSONObject(i) ?: continue
                val subtitleUrl = track.optString("src").trim()
                val label = track.optString("label").ifBlank { track.optString("srclang") }
                if (subtitleUrl.isNotBlank() && label.isNotBlank()) {
                    subtitleCallback(newSubtitleFile(cleanSubtitleLabel(label), subtitleUrl))
                }
            }
        }
        return found
    }

    private fun cleanSubtitleLabel(raw: String): String = raw
    .replace(Regex("(?i)\\benglish\\s+(?:subtitles?|subs?)\\b"), "English")
    .replace(Regex("(?i)\\beng\\s+sub\\b"), "English")
    .replace(Regex("(?i)\\bmulti\\s+subtitles?\\b"), "Multi")
    .replace(Regex("\\s+"), " ").trim()
    .ifBlank { "English" }

override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val watchUrl = absoluteUrl(data) ?: return false
        val doc = app.get(watchUrl, referer = mainUrl, timeout = 15).document
        com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(doc.html(), watchUrl, subtitleCallback)

val privateIdResolved = com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(doc.html(), watchUrl, subtitleCallback, callback)

        // Only use actual visible player buttons. Ignore hidden/config wrapper elements
        // that have no server label; they can create a misleading generic "Auto" entry.
        val buttons = doc.select("button[data-player-config-url], a[data-player-config-url]")
            .filter { !it.isPlayerNoise() && it.text().trim().isNotBlank() }
            .distinctBy { it.attr("data-player-config-url") }

        val orderedButtons = buttons.sortedBy { button ->
            if (button.text().contains("dailymotion", true)) 2 else 0
        }
        val serverEntries = orderedButtons.mapNotNull { button ->
            val configUrl = absoluteUrl(button.attr("data-player-config-url"), watchUrl) ?: return@mapNotNull null
            val serverName = button.text().trim()
            if (serverName.isBlank()) null else configUrl to serverName
        }
        val serverNames = serverEntries.toMap()
        val found = com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
            serverEntries.map { it.first },
            subtitleCallback,
            callback,
            maxConcurrent = 4
        ) { configUrl, subtitles, links ->
            try {
                val serverName = serverNames[configUrl].orEmpty()
                val configText = app.get(
                    configUrl,
                    headers = mapOf("Accept" to "application/json"),
                    referer = watchUrl,
                    timeout = 15
                ).text
                val config = JSONObject(configText)
                if (!config.optBoolean("ok", true)) {
                    false
                } else when (config.optString("provider")) {
                    "dailymotion" -> loadDailymotion(config, serverName, watchUrl, subtitles, links)
                    else -> {
                        val rawEmbed = config.optString("embed_url").trim()
                        val embedUrl = if (rawEmbed.isBlank()) null else decodeEmbedUrl(rawEmbed, configUrl)
                        if (embedUrl.isNullOrBlank()) {
                            false
                        } else when {
                            embedUrl.contains("xianxiaplayer.online", true) -> {
                                val direct = loadMyplayer(
                                    embedUrl, serverName, watchUrl, subtitles, links
                                )
                                direct || loadExtractorWithEmission(
                                    embedUrl,
                                    referer = watchUrl,
                                    subtitleCallback = subtitles,
                                    callback = links
                                )
                            }
                            embedUrl.contains("rumble.com/embed/", true) -> {
                                val direct = loadRumbleLinks(embedUrl, links)
                                direct || loadExtractorWithEmission(
                                    embedUrl,
                                    referer = watchUrl,
                                    subtitleCallback = subtitles,
                                    callback = links
                                )
                            }
                            else -> loadExtractorWithEmission(
                                embedUrl,
                                referer = watchUrl,
                                subtitleCallback = subtitles,
                                callback = links
                            )
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // One unavailable config or mirror must not block the remaining server buttons.
                false
            }
        }
        return found || privateIdResolved
    }
    /**
     * CloudStream's loadExtractor() may return true when a host is recognised
     * even if it emits no playable ExtractorLink. Only count actual callbacks.
     */
    private suspend fun loadExtractorWithEmission(
        url: String,
        referer: String? = null,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorWithEmission(
        url, referer, subtitleCallback, callback
    )

}
