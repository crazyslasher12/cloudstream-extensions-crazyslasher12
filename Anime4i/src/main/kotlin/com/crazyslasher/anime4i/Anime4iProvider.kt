package com.crazyslasher.anime4i

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.json.JSONObject
import java.net.URLEncoder

class Anime4iProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
 ) != null

    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null

    override var mainUrl = "https://anime4i.com"
    override var name = "Anime4i"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override var sequentialMainPage = true
    override var sequentialMainPageDelay = 100L
    override var sequentialMainPageScrollDelay = 100L
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
    override val mainPage = listOf(
        MainPageData("Latest Episodes", "latest", false),
        MainPageData("Popular Today", "popular", false),
        MainPageData("Full Catalogue (A–Z)", "catalogue", false)
    )

    private fun Element.imageUrl(): String? {
        val img = select("img").firstOrNull { !it.isCommunityElement() } ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { key ->
                img.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return fixUrlNull(raw)
    }

    private fun Element.toAnimeResult(): SearchResponse? {
        if (isCommunityElement()) return null
        val anchor = if (tagName() == "a") this else selectFirst("a[href]") ?: return null
        val href = fixUrlNull(anchor.attr("href")) ?: return null
        if (!href.startsWith(mainUrl, true) || href.contains("/genre/") || href.contains("/tag/")) return null
        val title = anchor.attr("title").ifBlank { anchor.text() }.replace(Regex("\\s+"), " ").trim()
        if (title.isBlank() || title.length < 2) return null
        val cleanTitle = title
            .replace(Regex("(?i)^((ONA|OVA|Completed)\\s+)?Ep\\s+\\d+\\s+"), "")
            .replace(Regex("(?i)\\s+Episode\\s+\\d+\\s+English Subtitles$"), "").trim()
        if (cleanTitle.isBlank()) return null
        val isMovie = title.contains("Movie", true) ||
            anchor.closest("article")?.text()?.contains("Movie", true) == true
        return newAnimeSearchResponse(cleanTitle, href, if (isMovie) TvType.AnimeMovie else TvType.Anime) {
            posterUrl = this@toAnimeResult.imageUrl()
            addDubStatus(dubExist = false, subExist = true)
        }
    }

    private fun Element.catalogueCards(): List<SearchResponse> {
        val selectors = listOf(".listupd article", ".listupd .bs", ".listupd .bsx", ".anime-list article")
        val cards = selectors.firstNotNullOfOrNull { select(it).takeIf { found -> found.isNotEmpty() } } ?: emptyList()
        return cards.mapNotNull { it.toAnimeResult() }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = when (request.data) {
            "latest" -> if (page == 1) "$mainUrl/" else "$mainUrl/anime?order=update&page=$page&status=&type="
            "popular" -> "$mainUrl/anime?order=popular" + if (page > 1) "&page=$page" else ""
            else -> if (page == 1) "$mainUrl/az-lists" else "$mainUrl/az-lists/page/$page"
        }
        val document = app.get(target, referer = mainUrl).document
        if (request.data == "latest" || request.data == "popular") {
            val needle = if (request.data == "latest") "Latest Release" else "Popular Today"
            val section = document.select("section, .bixbox, .widget, .home-section")
                .firstOrNull { it.selectFirst("h2,h3,h4")?.text()?.contains(needle, true) == true }
            val items = (section ?: document).catalogueCards()
            if (items.isNotEmpty()) return newHomePageResponse(request.name, items, hasNext = (section ?: document).selectFirst("a.next, a[rel=next]") != null)
        }
        val items = document.catalogueCards()
        return newHomePageResponse(request.name, items, hasNext = document.selectFirst("a.next, a[rel=next]") != null)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        return app.get("$mainUrl/?s=$encoded", referer = mainUrl).document.catalogueCards()
    }
    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun cleanSubtitleLabel(raw: String): String = raw
        .replace(Regex("(?i)\\benglish\\s+(?:subtitles?|subs?)\\b"), "English")
        .replace(Regex("\\s+"), " ").trim()
        .ifBlank { "English" }

    private fun title(document: Document): String =
        document.selectFirst("h1.entry-title, h1")?.text()?.trim()
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: "Anime4i"

    private fun poster(document: Document): String? {
        val node = document.selectFirst(".thumb img, .bigcontent img, .anime-poster img, meta[property=og:image]") ?: return null
        val raw = if (node.tagName() == "meta") node.attr("content")
            else node.attr("data-src").ifBlank { node.attr("src") }
        return raw.takeIf { it.isNotBlank() }?.let { fixUrlNull(it) }
    }

    private fun episodeNumber(url: String, label: String): Int? =
        Regex("(?i)(?:episode|ep)[-\\s/]*(\\d+)").find("$url $label")?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("(?i)(?:^|\\s)Ep\\s*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("^\\s*(\\d+)\\s*$").find(label)?.groupValues?.get(1)?.toIntOrNull()

    private fun parseEpisodes(document: Document, seriesUrl: String): List<Episode> {
        val seriesSlug = runCatching {
            java.net.URI(seriesUrl).path.orEmpty().trim('/').substringAfterLast('/')
        }.getOrDefault("")
        fun belongsToSeries(href: String): Boolean {
            if (seriesSlug.isBlank()) return true
            val path = runCatching { java.net.URI(href).path.orEmpty().trim('/') }.getOrDefault("")
            val last = path.substringAfterLast('/')
            return last.startsWith("$seriesSlug-episode-", true) ||
                last.startsWith("$seriesSlug-ep-", true) ||
                path.contains("/anime/$seriesSlug/", true)
        }
        val selectors = ".episodelist a[href], .eplister a[href], .episode-list a[href], " +
            ".episodes-list a[href], .ep-list a[href], .list-episode a[href], .anime-episode a[href], table a[href]"
        val scoped = document.select(selectors)
        val usingFallback = scoped.isEmpty()
        val candidates = scoped.ifEmpty { document.select("a[href]").filterNot { it.isCommunityElement() } }
        return candidates.mapNotNull { a ->
            if (a.isCommunityElement()) return@mapNotNull null
            val href = fixUrlNull(a.attr("href")) ?: return@mapNotNull null
            if (!href.startsWith(mainUrl, true)) return@mapNotNull null
            if (usingFallback && !belongsToSeries(href)) return@mapNotNull null
            val label = a.attr("title").ifBlank { a.text() }.replace(Regex("\\s+"), " ").trim()
            val number = episodeNumber(href, label) ?: return@mapNotNull null
            if (!href.contains("episode", true) && !label.contains("episode", true) &&
                !label.startsWith("Ep ", true) && !Regex("^\\s*\\d+\\s*$").matches(label)
            ) return@mapNotNull null
            newEpisode(href) {
                name = "Episode $number"
                episode = number
            }
        }.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }
    }

    private fun findSeriesUrl(document: Document, currentUrl: String): String {
        val explicit = document.select("a[href]").firstOrNull {
            !it.isCommunityElement() && (it.text().trim().equals("All Episodes", true) ||
                (it.closest(".breadcrumb") != null && it.attr("href").contains("/anime/")))
        }?.attr("href")?.let { fixUrlNull(it) }
        if (!explicit.isNullOrBlank() && explicit.contains("/anime/")) return explicit
        val slug = currentUrl.substringAfter(mainUrl).substringBefore("?")
            .replace(Regex("(?i)-episode-\\d+.*$"), "").trimEnd('/')
        return if (slug.startsWith("/anime/")) "$mainUrl$slug" else "$mainUrl/anime/" + slug.substringAfterLast('/')
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url, referer = mainUrl).document
        val episodePost = Regex("(?i)-episode-\\d+").containsMatchIn(url) ||
            Regex("(?i)Episode\\s+\\d+").containsMatchIn(title(document))
        val seriesUrl = if (episodePost) findSeriesUrl(document, url) else url
        val seriesDocument = if (seriesUrl != url)
            runCatching { app.get(seriesUrl, referer = url).document }.getOrNull() ?: document
        else document
        val seriesTitle = title(seriesDocument).replace(Regex("(?i)\\s+Episode\\s+\\d+.*$"), "").trim()
        val episodes = parseEpisodes(seriesDocument, seriesUrl).ifEmpty {
            if (episodePost) {
                val number = episodeNumber(url, title(document))
                listOf(newEpisode(url) {
                    name = number?.let { "Episode $it" } ?: "Episode"
                    episode = number
                })
            } else emptyList()
        }
        val image = poster(seriesDocument) ?: poster(document)
        val plot = seriesDocument.selectFirst(".entry-content, .synopsis, .description, .desc")?.text()?.trim()
        val declaredMovie = Regex("(?i)\\bMovie\\b").containsMatchIn(
            seriesDocument.select(".typez, .type, .anime-type, .infox .spe span").text()
        ) || url.contains("/movie/", true)
        if (episodes.isNotEmpty() || !declaredMovie) return newTvSeriesLoadResponse(
            seriesTitle, seriesUrl, TvType.Anime, episodes
        ) {
            posterUrl = image
            this.plot = plot
        }
        return newMovieLoadResponse(seriesTitle, url, TvType.AnimeMovie, url) {
            posterUrl = image
            this.plot = plot
        }
    }

    private suspend fun loadOkRuLinks(
        candidate: String,
        pageUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val videoId = Regex(
            """(?i)(?:ok\.ru|odnoklassniki\.ru)/(?:video|videoembed)/(\d+)"""
        ).find(candidate)?.groupValues?.getOrNull(1)
        val attempts = linkedSetOf(candidate)
        if (!videoId.isNullOrBlank()) {
            // OK.ru exposes both watch-page and embed-page forms. Try both
            // explicitly so a site-side player wrapper cannot hide the mirror.
            attempts.add("https://ok.ru/videoembed/$videoId")
            attempts.add("https://ok.ru/video/$videoId")
        }
        var emitted = false
        for (url in attempts) {
            if (loadExtractorWithEmission(
                    url,
                    referer = pageUrl,
                    subtitleCallback = subtitleCallback
                ) { callback(it) }) {
                emitted = true
                break
            }
        }
        return emitted
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = fixUrlNull(data) ?: return false
        val document = app.get(pageUrl, referer = mainUrl).document
        val candidates = linkedSetOf<String>()
        val playerHosts = listOf(
            "dailymotion.com", "dai.ly", "ok.ru", "odnoklassniki", "rumble.com",
            "filemoon", "streamwish", "streamtape", "vidhide", "vidmoly", "filelions",
            "mp4upload", "dood", "mixdrop", "voe.sx", "streamsb", "streamhub",
            "gdriveplayer", "googlevideo", "uqload", "vidplay", "mycloud", "vidguard",
            "streamruby", "streamup", "streamvid", "upstream"
        )
        fun isPlayer(value: String): Boolean {
            val host = runCatching { java.net.URI(value).host.orEmpty().lowercase() }.getOrDefault("")
            return value.contains(".m3u8", true) || value.contains(".mp4", true) ||
                playerHosts.any { host.contains(it) || value.contains(it, true) }
        }
        fun isSafeExternalPlayer(value: String): Boolean {
            val host = runCatching { java.net.URI(value).host.orEmpty().lowercase() }.getOrDefault("")
            val own = runCatching { java.net.URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
            return host.isNotBlank() && host != own &&
                listOf("doubleclick", "googlesyndication", "google-analytics", "facebook", "instagram",
                    "twitter", "disqus", "gravatar", "adservice", "adsystem", "googleapis", "gstatic")
                    .none { host.contains(it) }
        }
        fun collect(raw: String, base: String, allowExternal: Boolean = false) {
            if (raw.isBlank()) return
            val decoded = runCatching {
                String(Base64.decode(raw, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrElse {
                runCatching { String(Base64.decode(raw, Base64.URL_SAFE or Base64.DEFAULT), Charsets.UTF_8) }
                    .getOrDefault("")
            }
            for (value in listOf(raw, decoded).filter { it.isNotBlank() }) {
                val cleaned = value.trim().replace("\\/", "/").replace("&amp;", "&")
                fixUrlNull(cleaned)?.takeIf { isPlayer(it) || (allowExternal && isSafeExternalPlayer(it)) }?.let(candidates::add)
                val parsed = Jsoup.parse(cleaned, base)
                parsed.select("iframe,video,source,embed,object,meta[itemprop=embedUrl]").forEach { node ->
                    listOf("src", "data-src", "data-lazy-src", "data-url", "data-embed", "content", "value")
                        .map { node.attr(it) }.filter { it.isNotBlank() }
                        .mapNotNull { fixUrlNull(it) }.filter { isPlayer(it) || (allowExternal && isSafeExternalPlayer(it)) }.forEach(candidates::add)
                }
                Regex("""(?i)(?:https?:)?//[^\s"'<>]+""").findAll(cleaned).forEach { match ->
                    fixUrlNull(match.value.trimEnd(')', ',', ';', '\\'))
                        ?.takeIf { isPlayer(it) || (allowExternal && isSafeExternalPlayer(it)) }?.let(candidates::add)
                }
                // Side-by-side server tabs can store an encoded URL in an
                // onclick/data payload instead of exposing it as a plain URL.
                Regex("""(?i)(?:atob\s*\(\s*['"])?([A-Za-z0-9+/_=-]{32,})""")
                    .findAll(cleaned).forEach { encoded ->
                        val token = encoded.groupValues[1]
                        val payload = runCatching {
                            String(Base64.decode(token, Base64.URL_SAFE or Base64.DEFAULT), Charsets.UTF_8)
                        }.getOrNull()?.takeIf { it.isNotBlank() && it != token } ?: return@forEach
                        fixUrlNull(payload.trim())?.takeIf {
                            isPlayer(it) || (allowExternal && isSafeExternalPlayer(it))
                        }?.let(candidates::add)
                        val decodedDoc = Jsoup.parse(payload, base)
                        decodedDoc.select("iframe[src],iframe[data-src],video[src],source[src],a[href]").forEach { node ->
                            listOf("src", "data-src", "href").map { node.attr(it) }.filter { it.isNotBlank() }
                                .mapNotNull { fixUrlNull(it) }
                                .filter { isPlayer(it) || (allowExternal && isSafeExternalPlayer(it)) }
                                .forEach(candidates::add)
                        }
                        Regex("""(?i)(?:https?:)?//[^\s"'<>]+""").findAll(payload).forEach { match ->
                            fixUrlNull(match.value.trimEnd(')', ',', ';'))
                                ?.takeIf { isPlayer(it) || (allowExternal && isSafeExternalPlayer(it)) }
                                ?.let(candidates::add)
                        }
                    }
            }
        }
        val selectors = "iframe,video,source,embed,object,select option,a[href],button," +
            "[data-em],[data-embed],[data-url],[data-link],[data-server],[data-player]," +
            "[data-iframe],[data-video],[onclick]"
        document.select(selectors).filterNot { it.isPlayerNoise() }.forEach { element ->
            val inPlayer = (listOf(element) + element.parents()).any { parent ->
                parent.id().lowercase() in setOf("player", "embed", "embed_holder", "pembed") ||
                    parent.classNames().any { it.lowercase() in setOf(
                        "player", "player-embed", "video-player", "server", "servers",
                        "mirror", "player-list", "player-options", "server-tabs", "embed"
                    ) }
            }
            val isFrame = element.tagName() in setOf("iframe", "video", "source", "embed", "object")
            val controlLabel = element.text().ifBlank {
                element.attr("title").ifBlank { element.attr("aria-label") }
            }.trim()
            // Anime4i exposes Dailymotion and Okru as side-by-side server buttons,
            // not a select menu. Their controls may sit outside the usual player wrapper.
            val isNamedServerChoice = element.tagName() in setOf("a", "button") &&
                Regex("(?i)\\b(dailymotion|ok\\.ru|okru|odnoklassniki|rumble)\\b")
                    .containsMatchIn(controlLabel)
            val isServerChoice = element.tagName() == "option" ||
                (element.tagName() == "a" && inPlayer) || isNamedServerChoice
            if (isFrame || isServerChoice || inPlayer || isNamedServerChoice) {
                (listOf("src", "data-src", "data-lazy-src", "data-url", "data-embed", "data-em",
                    "data-link", "data-iframe", "data-video", "data-server", "data-player",
                    "data-id", "data-post", "data-nume", "data-type", "data-host",
                    "value", "href", "onclick", "content") +
                    element.attributes().map { it.key }.filter { it.startsWith("data-") }).distinct().forEach { key ->
                    collect(element.attr(key), pageUrl, allowExternal = true)
                }
            }
        }
        // Include explicit streaming anchors even when they are outside player-class wrappers.
        document.select("a[href]").filterNot { it.isPlayerNoise() }.forEach { anchor ->
            val href = fixUrlNull(anchor.attr("href")) ?: return@forEach
            if (isPlayer(href)) candidates.add(href)
        }
        document.select("script").forEach { script ->
            val body = script.data().ifBlank { script.html() }.replace("\\/", "/")
            // Some server selectors keep the alternate host inside inline JS
            // or AJAX configuration rather than a visible option value.
            val playerScript = Regex("""(?i)(player|server|mirror|embed|okru|ok\.ru)""").containsMatchIn(body)
            collect(body, pageUrl, allowExternal = playerScript)
        }
        Regex("""(?i)https?://[^\s"'<>]+""").findAll(document.html()).forEach { match ->
            val candidate = match.value.trimEnd(')', ',', ';')
            if (isPlayer(candidate)) fixUrlNull(candidate)?.let(candidates::add)
        }

        // Player tabs are sometimes wired from a separate theme/player script.
        // Inspect a small, same-origin allowlisted set rather than assuming the
        // initially rendered iframe is the complete server list.
        val providerHost = runCatching { java.net.URI(mainUrl).host.orEmpty() }.getOrDefault("")
        val externalPlayerScripts = document.select("script[src]").mapNotNull { script ->
            val scriptUrl = fixUrlNull(script.attr("src")) ?: return@mapNotNull null
            val uri = runCatching { java.net.URI(scriptUrl) }.getOrNull() ?: return@mapNotNull null
            val path = uri.path.orEmpty()
            if (!uri.host.equals(providerHost, true) ||
                !Regex("""(?i)(player|video|embed|server|theme|custom|main|ajax)""").containsMatchIn(path)
            ) return@mapNotNull null
            scriptUrl
        }.distinct().take(6)

        var ajaxProbeCount = 0
        val inlineEndpointPattern = Regex(
            """(?i)(?:(?:ajaxurl|playerUrl|embedUrl)\s*[:=]\s*|["'](?:url|endpoint)["']\s*:\s*)["']([^"']*(?:admin-ajax\.php|wp-json/|/ajax/|/player/|/embed/)[^"']*)["']"""
        )
        for (script in document.select("script")) {
            val inlineBody = script.data().ifBlank { script.html() }
            for (match in inlineEndpointPattern.findAll(inlineBody).take(2)) {
                if (ajaxProbeCount >= 3) break
                val endpoint = fixUrlNull(match.groupValues[1]) ?: continue
                val endpointUri = runCatching { java.net.URI(endpoint) }.getOrNull() ?: continue
                if (!endpointUri.host.equals(providerHost, true) ||
                    endpoint.contains("{") || endpoint.contains("}") ||
                    endpoint.contains(36.toChar())
                ) continue
                ajaxProbeCount++
                val responseBody = withTimeoutOrNull(1800L) {
                    runCatching { app.get(endpoint, referer = pageUrl).text }.getOrNull()
                } ?: continue
                collect(responseBody, pageUrl, allowExternal = false)
            }
            if (ajaxProbeCount >= 3) break
        }

        for (scriptUrl in externalPlayerScripts) {
            if (ajaxProbeCount >= 3) break
            val body = withTimeoutOrNull(2500L) {
                runCatching { app.get(scriptUrl, referer = pageUrl).text }.getOrNull()
            } ?: continue
            if (Regex("""(?i)(player|server|mirror|embed|iframe|dailymotion|ok\.ru|rumble|ajax|admin-ajax|wp-json)""")
                    .containsMatchIn(body)
            ) {
                collect(body, pageUrl, allowExternal = false)
            }

            // Only probe explicit, static same-origin GET endpoints found in
            // player configuration. Dynamic templates and POST-only AJAX calls
            // are deliberately not guessed or executed.
            val endpointPattern = Regex(
                """(?i)(?:(?:ajaxurl|playerUrl|embedUrl)\s*[:=]\s*|["'](?:url|endpoint)["']\s*:\s*)["']([^"']*(?:admin-ajax\.php|wp-json/|/ajax/|/player/|/embed/)[^"']*)["']"""
            )
            for (match in endpointPattern.findAll(body).take(3)) {
                if (ajaxProbeCount >= 3) break
                val endpoint = fixUrlNull(match.groupValues[1]) ?: continue
                val endpointUri = runCatching { java.net.URI(endpoint) }.getOrNull() ?: continue
                if (!endpointUri.host.equals(providerHost, true) ||
                    endpoint.contains("{") || endpoint.contains("}") ||
                    endpoint.contains(36.toChar())
                ) continue
                ajaxProbeCount++
                val responseBody = withTimeoutOrNull(1800L) {
                    runCatching { app.get(endpoint, referer = pageUrl).text }.getOrNull()
                } ?: continue
                collect(responseBody, pageUrl, allowExternal = false)
            }
            if (ajaxProbeCount >= 3) break
        }

        var found = false
        for (embed in candidates) runCatching {
            val lowerEmbed = embed.lowercase()
            if (lowerEmbed.contains("ok.ru") || lowerEmbed.contains("odnoklassniki")) {
                found = loadOkRuLinks(
                    embed, pageUrl, subtitleCallback, callback
                ) || found
                return@runCatching
            }
            // Anime4i's current player uses geo.dailymotion.com/player/<id>.html
            // with the actual video ID in the query string. CloudStream extractors
            // do not consistently recognise this player-wrapper URL, so resolve
            // its metadata endpoint directly before falling back to the extractor.
            val playerId = Regex(
                """(?i)geo\.dailymotion\.com/player/([^/?#]+)\.html"""
            ).find(embed)?.groupValues?.getOrNull(1)
            val videoId = Regex(
                """(?i)[?&]video=([^&]+)"""
            ).find(embed)?.groupValues?.getOrNull(1)
            if (playerId != null && videoId != null) {
                val playerReferer = "https://geo.dailymotion.com/player/$playerId.html?video=$videoId"
                val canonicalUrl = "https://www.dailymotion.com/video/$videoId"
                val metadataLoaded = runCatching {
                    val response = app.get(
                        "https://www.dailymotion.com/player/metadata/video/$videoId",
                        headers = mapOf(
                            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
                            "Accept" to "application/json, text/plain, */*",
                            "Accept-Language" to "en-US,en;q=0.9",
                            "Origin" to "https://geo.dailymotion.com"
                        ),
                        // Geo players validate the embedding page as the referrer.
                        // Sending the provider homepage here can return empty/blocked
                        // metadata even though the episode page exposes a valid player.
                        referer = playerReferer
                    )
                    val metadata = JSONObject(response.text)
                    val qualities = metadata.optJSONObject("qualities")
                    val qualityNames = linkedSetOf("auto", "1080", "720", "480", "380", "240")
                    qualities?.keys()?.let { keys ->
                        while (keys.hasNext()) qualityNames.add(keys.next())
                    }
                    val autoUrl = qualityNames.firstNotNullOfOrNull { quality ->
                        val streams = qualities?.optJSONArray(quality) ?: return@firstNotNullOfOrNull null
                        (0 until streams.length()).firstNotNullOfOrNull { index ->
                            streams.optJSONObject(index)?.optString("url")
                                ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                                ?.takeIf { it.contains(".m3u8", true) }
                        }
                    }.orEmpty()
                    val subtitles = metadata.optJSONObject("subtitles")?.optJSONObject("data")
                    if (subtitles != null) {
                        val keys = subtitles.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            val entry = subtitles.optJSONObject(key) ?: continue
                            val urls = entry.optJSONArray("urls") ?: continue
                            val subtitleUrl = urls.optString(0)
                            if (subtitleUrl.isNotBlank()) {
                                subtitleCallback(newSubtitleFile(
                                    cleanSubtitleLabel(entry.optString("label").ifBlank { key }), subtitleUrl
                                ))
                            }
                        }
                    }
                    if (autoUrl.isNotBlank()) {
                        val metadataId = metadata.optString("id").ifBlank { videoId }
                        val resolvedReferer = "https://geo.dailymotion.com/player/$playerId.html?video=$metadataId"
                        val headers = linkedMapOf("Referer" to resolvedReferer)
                        Regex("""[?&]dmV1st=([^&]+)""").find(autoUrl)
                            ?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                            ?.let { headers["Cookie"] = "v1st=$it" }
                        callback(newExtractorLink(
                            source = name,
                            name = "Dailymotion · Auto",
                            url = autoUrl,
                            type = ExtractorLinkType.M3U8
                        ) {
                            referer = resolvedReferer
                            this.headers = headers
                        })
                        true
                    } else false
                }.getOrDefault(false)
                if (metadataLoaded) found = true
                if (!metadataLoaded) {
                    // Try the canonical video URL and the original Geo player URL.
                    // A mirror may expose one form to extractors while rejecting the other.
                    for (fallbackUrl in linkedSetOf(canonicalUrl, embed)) {
                        if (loadExtractorWithEmission(
                                fallbackUrl, referer = pageUrl,
                                subtitleCallback = subtitleCallback
                            ) { callback(it) }) {
                            found = true
                            break
                        }
                    }
                }
                return@runCatching
            }
            val directType = when {
                Regex("""(?i)\.m3u8(?:$|[?#])""").containsMatchIn(embed) -> ExtractorLinkType.M3U8
                Regex("""(?i)\.(?:mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(embed) -> ExtractorLinkType.VIDEO
                else -> null
            }
            if (directType != null) {
                callback(newExtractorLink(name, name, embed, directType) { referer = pageUrl })
                found = true
            } else {
                found = loadExtractorWithEmission(embed, referer = pageUrl, subtitleCallback = subtitleCallback) {
                    found = true
                    callback(it)
                } || found
            }
        }
        return found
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
    ): Boolean {
        var emitted = false
        withTimeoutOrNull(10_000L) {
            loadExtractor(
                url = url,
                referer = referer,
                subtitleCallback = subtitleCallback
            ) {
                emitted = true
                callback(it)
            }
        }
        return emitted
    }

}
)
                ) continue
                ajaxProbeCount++
                val responseBody = withTimeoutOrNull(1800L) {
                    runCatching { app.get(endpoint, referer = pageUrl).text }.getOrNull()
                } ?: continue
                collect(responseBody, pageUrl, allowExternal = true)
            }
            if (ajaxProbeCount >= 3) break
        }

        var found = false
        for (embed in candidates) runCatching {
            val lowerEmbed = embed.lowercase()
            if (lowerEmbed.contains("ok.ru") || lowerEmbed.contains("odnoklassniki")) {
                found = loadOkRuLinks(
                    embed, pageUrl, subtitleCallback, callback
                ) || found
                return@runCatching
            }
            // Anime4i's current player uses geo.dailymotion.com/player/<id>.html
            // with the actual video ID in the query string. CloudStream extractors
            // do not consistently recognise this player-wrapper URL, so resolve
            // its metadata endpoint directly before falling back to the extractor.
            val playerId = Regex(
                """(?i)geo\.dailymotion\.com/player/([^/?#]+)\.html"""
            ).find(embed)?.groupValues?.getOrNull(1)
            val videoId = Regex(
                """(?i)[?&]video=([^&]+)"""
            ).find(embed)?.groupValues?.getOrNull(1)
            if (playerId != null && videoId != null) {
                val playerReferer = "https://geo.dailymotion.com/player/$playerId.html?video=$videoId"
                val canonicalUrl = "https://www.dailymotion.com/video/$videoId"
                val metadataLoaded = runCatching {
                    val response = app.get(
                        "https://www.dailymotion.com/player/metadata/video/$videoId",
                        headers = mapOf(
                            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
                            "Accept" to "application/json, text/plain, */*",
                            "Accept-Language" to "en-US,en;q=0.9",
                            "Origin" to "https://geo.dailymotion.com"
                        ),
                        // Geo players validate the embedding page as the referrer.
                        // Sending the provider homepage here can return empty/blocked
                        // metadata even though the episode page exposes a valid player.
                        referer = playerReferer
                    )
                    val metadata = JSONObject(response.text)
                    val qualities = metadata.optJSONObject("qualities")
                    val qualityNames = linkedSetOf("auto", "1080", "720", "480", "380", "240")
                    qualities?.keys()?.let { keys ->
                        while (keys.hasNext()) qualityNames.add(keys.next())
                    }
                    val autoUrl = qualityNames.firstNotNullOfOrNull { quality ->
                        val streams = qualities?.optJSONArray(quality) ?: return@firstNotNullOfOrNull null
                        (0 until streams.length()).firstNotNullOfOrNull { index ->
                            streams.optJSONObject(index)?.optString("url")
                                ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                                ?.takeIf { it.contains(".m3u8", true) }
                        }
                    }.orEmpty()
                    val subtitles = metadata.optJSONObject("subtitles")?.optJSONObject("data")
                    if (subtitles != null) {
                        val keys = subtitles.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            val entry = subtitles.optJSONObject(key) ?: continue
                            val urls = entry.optJSONArray("urls") ?: continue
                            val subtitleUrl = urls.optString(0)
                            if (subtitleUrl.isNotBlank()) {
                                subtitleCallback(newSubtitleFile(
                                    cleanSubtitleLabel(entry.optString("label").ifBlank { key }), subtitleUrl
                                ))
                            }
                        }
                    }
                    if (autoUrl.isNotBlank()) {
                        val metadataId = metadata.optString("id").ifBlank { videoId }
                        val resolvedReferer = "https://geo.dailymotion.com/player/$playerId.html?video=$metadataId"
                        val headers = linkedMapOf("Referer" to resolvedReferer)
                        Regex("""[?&]dmV1st=([^&]+)""").find(autoUrl)
                            ?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                            ?.let { headers["Cookie"] = "v1st=$it" }
                        callback(newExtractorLink(
                            source = name,
                            name = "Dailymotion · Auto",
                            url = autoUrl,
                            type = ExtractorLinkType.M3U8
                        ) {
                            referer = resolvedReferer
                            this.headers = headers
                        })
                        true
                    } else false
                }.getOrDefault(false)
                if (metadataLoaded) found = true
                if (!metadataLoaded) {
                    // Try the canonical video URL and the original Geo player URL.
                    // A mirror may expose one form to extractors while rejecting the other.
                    for (fallbackUrl in linkedSetOf(canonicalUrl, embed)) {
                        if (loadExtractorWithEmission(
                                fallbackUrl, referer = pageUrl,
                                subtitleCallback = subtitleCallback
                            ) { callback(it) }) {
                            found = true
                            break
                        }
                    }
                }
                return@runCatching
            }
            val directType = when {
                Regex("""(?i)\.m3u8(?:$|[?#])""").containsMatchIn(embed) -> ExtractorLinkType.M3U8
                Regex("""(?i)\.(?:mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(embed) -> ExtractorLinkType.VIDEO
                else -> null
            }
            if (directType != null) {
                callback(newExtractorLink(name, name, embed, directType) { referer = pageUrl })
                found = true
            } else {
                found = loadExtractorWithEmission(embed, referer = pageUrl, subtitleCallback = subtitleCallback) {
                    found = true
                    callback(it)
                } || found
            }
        }
        return found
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
    ): Boolean {
        var emitted = false
        withTimeoutOrNull(10_000L) {
            loadExtractor(
                url = url,
                referer = referer,
                subtitleCallback = subtitleCallback
            ) {
                emitted = true
                callback(it)
            }
        }
        return emitted
    }

}
