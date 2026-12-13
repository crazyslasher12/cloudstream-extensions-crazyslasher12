package com.crazyslasher.chiaanimee

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

class ChiaAnimeeProvider : MainAPI() {
    override var mainUrl = "https://chiaanimee.com"
    override var name = "ChiaAnimee"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
    override val mainPage = listOf(
        MainPageData("Latest Episodes", "latest", false),
        MainPageData("Popular Anime", "popular", false),
        MainPageData("Anime Catalogue", "catalogue", false)
    )

    private fun absolute(raw: String, base: String = mainUrl): String? {
        val value = raw.trim().replace("&amp;", "&").replace("\\/", "/")
        if (value.isBlank() || value.startsWith("#") ||
            value.startsWith("javascript:", true) || value.startsWith("data:", true)
        ) return null
        return runCatching { URI(base).resolve(value).toString() }
            .getOrNull()?.takeIf { it.startsWith("http", true) }
    }

    private fun cleanTitle(raw: String): String = raw
        .replace(Regex("(?i)\\s*(?:[-|:]\\s*)?episode\\s*\\d+(?:\\.\\d+)?(?:\\s*english subtitles?)?\\s*$"), "")
        .replace(Regex("(?i)^\\s*(?:watch\\s*)?"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun Element.cardTitle(): String {
        val image = selectFirst("img")
        return selectFirst(".tt,.title,.entry-title,.post-title,h2,h3,h4")
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: image?.attr("alt")?.takeIf { it.isNotBlank() }
            ?: image?.attr("title")?.takeIf { it.isNotBlank() }
            ?: selectFirst("a[title]")?.attr("title")?.takeIf { it.isNotBlank() }
            ?: selectFirst("a")?.text()?.trim().orEmpty()
    }

    private fun Element.poster(base: String): String? {
        val image = selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "data-lazy-srcset", "src")
            .asSequence().map { image.attr(it).substringBefore(" ") }
            .firstOrNull { it.isNotBlank() && !it.startsWith("data:") } ?: return null
        return absolute(raw, base)
    }

    private fun isEpisodeUrl(url: String): Boolean =
        Regex("(?i)(?:-episode-|/episode/|/ep-)\\d+").containsMatchIn(url)

    private fun catalogue(document: Element, base: String): List<SearchResponse> {
        val selectors = listOf(
            ".listupd article", ".listupd .bs", ".listupd .bsx", ".listupd .item",
            ".anime-list article", ".anime-card", ".items article"
        )
        // ChiaAnimee mixes several card wrappers on the homepage. Choosing the
        // first selector that happens to match drops the other homepage rows.
        // Merge all real card wrappers and deduplicate by canonical page URL.
        val cards = linkedSetOf<Element>()
        selectors.forEach { selector -> cards.addAll(document.select(selector)) }
        if (cards.isEmpty()) cards.addAll(document.select("article"))
        val results = linkedMapOf<String, SearchResponse>()
        for (card in cards) {
            val anchors = if (card.tagName() == "a") listOf(card)
                else card.select("a[href]").toList()
            for (anchor in anchors) {
                val href = absolute(anchor.attr("href"), base) ?: continue
                if (!href.startsWith(mainUrl, true) || href.contains("/tag/") ||
                    href.contains("/genre/") || href.contains("/category/") ||
                    href.contains("/author/") || href.contains("/page/")
                ) continue
                val rawTitle = anchor.attr("title").ifBlank { anchor.text().trim() }
                    .ifBlank { card.cardTitle() }
                val title = cleanTitle(rawTitle)
                if (title.length < 2 || title.length > 180) continue
                val poster = anchor.selectFirst("img")?.let { image ->
                    val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
                        .asSequence().map { image.attr(it).substringBefore(" ") }
                        .firstOrNull { it.isNotBlank() && !it.startsWith("data:") }
                    raw?.let { absolute(it, base) }
                } ?: card.poster(base)
                val movie = title.contains("movie", true) ||
                    card.text().contains("movie", true)
                results.putIfAbsent(href, newAnimeSearchResponse(
                    title, href, if (movie) TvType.AnimeMovie else TvType.Anime
                ) {
                    posterUrl = poster
                    addDubStatus(dubExist = false, subExist = true)
                })
            }
        }
        return results.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = when (request.data) {
            "latest" -> if (page == 1) "$mainUrl/" else "$mainUrl/page/$page/"
            "popular" -> if (page == 1) "$mainUrl/?s=" else "$mainUrl/page/$page/?s="
            else -> if (page == 1) "$mainUrl/anime/" else "$mainUrl/anime/page/$page/"
        }
        val document = app.get(target, referer = mainUrl).document
        val section = when (request.data) {
            "latest" -> listOf("Latest Episodes", "Latest Release", "Recently Updated")
            "popular" -> listOf("Popular Anime", "Most Popular", "Popular")
            else -> emptyList()
        }
        val scoped = if (section.isEmpty()) null else document.select(
            "section,.bixbox,.widget,.home-section,.listupd,.widget-content"
        ).firstOrNull { node ->
            node.selectFirst("h1,h2,h3,h4,.section-title,.widget-title")
                ?.text()?.let { heading -> section.any { heading.contains(it, true) } } == true
        }
        val items = catalogue(scoped ?: document, target)
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty() &&
            (document.selectFirst("a.next,a[rel=next],.pagination a") != null || items.size >= 12))
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val attempts = listOf("$mainUrl/?s=$encoded", "$mainUrl/search/$encoded/")
        for (target in attempts) {
            val results = runCatching {
                catalogue(app.get(target, referer = mainUrl).document, target)
            }.getOrDefault(emptyList())
            if (results.isNotEmpty()) return results.distinctBy { it.url }
        }
        return emptyList()
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun episodeNumber(url: String, label: String): Int? =
        Regex("(?i)(?:episode|ep)[^0-9]*(\\d+)").find("$label $url")
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("(?i)-(?:episode|ep)-(\\d+)").find(url)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun episodeEntries(
        document: org.jsoup.nodes.Document,
        pageUrl: String,
        seriesSlug: String,
        seriesTitle: String = seriesSlug
    ): List<Episode> {
        val candidates = document.select(
            ".episodelist a[href],.eplister a[href],.episode-list a[href]," +
                ".episodes-list a[href],.ep-list a[href],.list-episode a[href]," +
                ".anime-episode a[href],.episodes a[href],a[href*='-episode-'],a[href*='/episode/']"
        )
        val out = linkedMapOf<String, Episode>()
        for (anchor in candidates) {
            val href = absolute(anchor.attr("href"), pageUrl) ?: continue
            if (!href.startsWith(mainUrl, true) || href.trimEnd('/') == pageUrl.trimEnd('/')) continue
            val path = runCatching { URI(href).path.orEmpty() }.getOrDefault("")
            val slug = path.trimEnd('/').substringAfterLast('/').lowercase()
            val titleSlug = seriesTitle.lowercase()
                .replace(Regex("""[^a-z0-9]+"""), "-").trim('-')
            val inEpisodeList = anchor.closest(
                ".episodelist,.eplister,.episode-list,.episodes-list,.ep-list,.list-episode,.anime-episode,.episodes"
            ) != null
            val matchesSeriesSlug = seriesSlug.isNotBlank() && (
                slug.startsWith("$seriesSlug-episode-") ||
                    slug.startsWith("$seriesSlug-ep-") ||
                    (titleSlug.isNotBlank() && (
                        slug.startsWith("$titleSlug-episode-") ||
                            slug.startsWith("$titleSlug-ep-")
                    ))
            )
            // Episode-list containers belong to the current archive even when
            // the site's post slug differs from its catalogue slug (e.g. title
            // aliases, season suffixes, or legacy Beyblade episode permalinks).
            if (seriesSlug.isNotBlank() && !inEpisodeList && !matchesSeriesSlug) continue
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
            val number = episodeNumber(href, label) ?: continue
            if (number < 1) continue
            out.putIfAbsent(href, newEpisode(href) {
                name = "Episode $number"
                episode = number
                season = 1
            })
        }
        return out.values.sortedByDescending { it.episode ?: Int.MIN_VALUE }
    }

    override suspend fun load(url: String): LoadResponse {
        val pageUrl = absolute(url) ?: url
        val document = app.get(pageUrl, referer = mainUrl).document
        val rawTitle = document.selectFirst("h1.entry-title,h1.post-title,h1")
            ?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: pageUrl.substringAfterLast("/").replace("-", " ")
        val pagePath = runCatching { URI(pageUrl).path.orEmpty() }.getOrDefault("")
        val pageSlug = pagePath.trimEnd('/').substringAfterLast('/').lowercase()
        val episodePage = isEpisodeUrl(pageUrl) || episodeNumber(pageUrl, rawTitle) != null
        val derivedSeriesSlug = Regex("""^(.*?)-(?:episode|ep)-\d+(?:\.\d+)?$""")
            .find(pageSlug)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

        // ChiaAnimee separates episode posts from show archives: episode links
        // live at /<show>-episode-N/, while the actual catalogue is /anime/<show>/.
        // Prefer the explicit breadcrumb/show link; never strip the episode slug
        // into a non-existent root-level /<show>/ URL.
        val archiveAnchor = if (episodePage) document.select("a[href*='/anime/']").firstOrNull { anchor ->
            val href = absolute(anchor.attr("href"), pageUrl) ?: return@firstOrNull false
            val slug = runCatching { URI(href).path.orEmpty() }.getOrDefault("")
                .substringAfter("/anime/").trim('/').substringBefore("/")
            val label = cleanTitle(anchor.text())
            (derivedSeriesSlug != null && slug.equals(derivedSeriesSlug, true)) ||
                (label.isNotBlank() && label.equals(cleanTitle(rawTitle), true))
        } else null
        val archiveHref = archiveAnchor?.let { absolute(it.attr("href"), pageUrl) }
        val pageArchiveSlug = pagePath.takeIf { it.contains("/anime/") }
            ?.substringAfter("/anime/")?.trim('/')?.substringBefore("/")
            ?.takeIf { it.isNotBlank() }
        val archiveSlug = archiveHref?.let {
            runCatching { URI(it).path.orEmpty() }.getOrDefault("")
                .substringAfter("/anime/").trim('/').substringBefore("/")
        }?.takeIf { it.isNotBlank() } ?: derivedSeriesSlug ?: pageArchiveSlug
        val seriesUrl = if (episodePage) {
            archiveHref ?: archiveSlug?.let { "$mainUrl/anime/$it/" } ?: pageUrl
        } else pageUrl
        val seriesDocument = if (seriesUrl.trimEnd('/') != pageUrl.trimEnd('/')) {
            runCatching { app.get(seriesUrl, referer = pageUrl).document }.getOrNull() ?: document
        } else document

        val seriesTitle = cleanTitle(
            seriesDocument.selectFirst("h1.entry-title,h1.post-title,h1")
                ?.text()?.trim().orEmpty().ifBlank {
                    archiveAnchor?.text()?.trim().takeUnless { it.isNullOrBlank() } ?: rawTitle
                }
        )
        val seriesSlug = archiveSlug ?: derivedSeriesSlug.orEmpty()
        val episodeDocuments = mutableListOf<Pair<org.jsoup.nodes.Document, String>>()
        episodeDocuments.add(seriesDocument to seriesUrl)
        if (seriesDocument !== document) episodeDocuments.add(document to pageUrl)

        // Some long-running shows paginate their archive. ChiaAnimee does not
        // consistently render a rel=next anchor, so walk the conventional
        // /page/N/ route as a fallback and stop only when a page adds no episodes.
        if (seriesSlug.isNotBlank()) {
            val archivePath = runCatching { URI(seriesUrl).path.orEmpty().trimEnd('/') }
                .getOrDefault("")
            val seenPages = mutableSetOf(seriesUrl.trimEnd('/'), pageUrl.trimEnd('/'))
            val seenEpisodes = episodeDocuments.flatMap { (doc, source) ->
                episodeEntries(doc, source, seriesSlug, seriesTitle).map { it.data }
            }.toMutableSet()
            var currentDocument = seriesDocument
            var currentUrl = seriesUrl
            var consecutiveEmptyPages = 0
            for (pageIndex in 2..100) {
                val explicitNext = currentDocument.select(
                    "a.next[href],a[rel=next][href],.pagination a[href],.nav-links a[href]"
                ).asSequence()
                    .mapNotNull { absolute(it.attr("href"), currentUrl) }
                    .firstOrNull { candidate ->
                        if (!candidate.startsWith(mainUrl, true) ||
                            candidate.trimEnd('/') == currentUrl.trimEnd('/') ||
                            candidate.trimEnd('/') in seenPages
                        ) return@firstOrNull false
                        val uri = runCatching { URI(candidate) }.getOrNull()
                            ?: return@firstOrNull false
                        val path = uri.path.orEmpty().trimEnd('/')
                        path.startsWith("$archivePath/page/") ||
                            (path == archivePath && uri.rawQuery.orEmpty()
                                .contains(Regex("(?i)(?:paged|page)=\\d+")))
                    }
                val nextUrl = explicitNext ?: "$mainUrl$archivePath/page/$pageIndex/"
                if (!seenPages.add(nextUrl.trimEnd('/'))) break
                val nextDocument = runCatching {
                    app.get(nextUrl, referer = currentUrl).document
                }.getOrNull() ?: break
                val newEntries = episodeEntries(nextDocument, nextUrl, seriesSlug, seriesTitle)
                    .filter { seenEpisodes.add(it.data) }
                if (newEntries.isEmpty()) {
                    consecutiveEmptyPages++
                    if (consecutiveEmptyPages >= 2) break
                } else {
                    consecutiveEmptyPages = 0
                }
                // Continue following the archive's pagination even when one
                // page repeats entries or temporarily renders an empty range.
                episodeDocuments.add(nextDocument to nextUrl)
                currentDocument = nextDocument
                currentUrl = nextUrl
            }
        }

        val episodes = episodeDocuments.flatMap { (episodeDocument, sourceUrl) ->
            episodeEntries(episodeDocument, sourceUrl, seriesSlug, seriesTitle)
        }.distinctBy { it.data }.sortedByDescending { it.episode ?: Int.MIN_VALUE }
            .ifEmpty {
                if (episodePage) listOf(newEpisode(pageUrl) {
                    val number = episodeNumber(pageUrl, rawTitle)
                    name = number?.let { "Episode $it" } ?: "Episode"
                    episode = number
                    season = 1
                }) else emptyList()
            }
        val poster = seriesDocument.selectFirst("meta[property=og:image]")?.attr("content")
            ?.let { absolute(it, seriesUrl) }
            ?: seriesDocument.selectFirst(".thumb img,.poster img")?.let {
                absolute(it.attr("data-src").ifBlank { it.attr("src") }, seriesUrl)
            }
        val plot = seriesDocument.selectFirst(".entry-content,.description,.desc,.synopsis")
            ?.text()?.trim()
        if (episodes.isNotEmpty() || episodePage) return newTvSeriesLoadResponse(
            seriesTitle, seriesUrl, TvType.Anime, episodes
        ) {
            posterUrl = poster
            this.plot = plot
        }
        if (seriesDocument.selectFirst(".type,.anime-type")?.text()?.contains("movie", true) == true) {
            return newMovieLoadResponse(seriesTitle, pageUrl, TvType.AnimeMovie, pageUrl) {
                posterUrl = poster
                this.plot = plot
            }
        }
        return newTvSeriesLoadResponse(seriesTitle, seriesUrl, TvType.Anime, emptyList()) {
            posterUrl = poster
            this.plot = plot
        }
    }

    private fun urlsFrom(raw: String, base: String): Set<String> {
        val variants = linkedSetOf<String>()
        val value = raw.trim().replace("&amp;", "&").replace("\\/", "/")
            .replace("\\u0026", "&").replace("\\u003a", ":")
        if (value.isNotBlank()) variants.add(value)
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull()?.let(variants::add)
        runCatching { String(Base64.decode(value, Base64.DEFAULT), Charsets.UTF_8) }
            .getOrElse { runCatching { String(Base64.decode(value, Base64.URL_SAFE or Base64.DEFAULT), Charsets.UTF_8) }.getOrDefault("") }
            .takeIf { it.isNotBlank() }?.let(variants::add)
        val found = linkedSetOf<String>()
        for (variant in variants) {
            absolute(variant.trim().trim('"', '\'', '(', ')', '[', ']'), base)?.let(found::add)
            Regex("""(?i)(?:https?:)?//[^\s"'<>\\]+""").findAll(variant).forEach { match ->
                absolute(match.value.trimEnd(')', ',', ';', '.', '\\'), base)?.let(found::add)
            }
            Regex("""(?i)(?:src|url|file|embed|link)\s*[:=]\s*['"]([^'"]+)['"]""")
                .findAll(variant).forEach { match ->
                    absolute(match.groupValues[1], base)?.let(found::add)
                }
        }
        return found
    }

    private fun isLikelyPlayerUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host.orEmpty().lowercase()
        val path = uri.path.orEmpty().lowercase()
        val knownHosts = listOf(
            "gogoanime", "gogoplay", "gogo", "megaplay", "megacloud", "dailymotion", "dai.ly", "rumble", "ok.ru",
            "odnoklassniki", "mp4upload", "streamwish", "vidhide", "streamtape",
            "vidmoly", "filemoon", "dood", "mixdrop", "voe", "streamsb",
            "filelions", "uqload", "vidplay", "gdrive", "googlevideo", "vidguard",
            "streamruby", "streamup", "streamvid", "upstream"
        )
        val ownHost = runCatching { URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
        val blockedHosts = listOf(
            "doubleclick", "googlesyndication", "google-analytics", "facebook",
            "instagram", "twitter", "disqus", "gravatar", "adservice", "adsystem",
            "googleapis", "gstatic"
        )
        val isSafeExternal = host.isNotBlank() && host != ownHost &&
            blockedHosts.none { host.contains(it) }
        return knownHosts.any { host.contains(it) } || isSafeExternal ||
            Regex("""(?i)\.(?:m3u8|mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(url) ||
            path.contains("/embed/") || path.contains("/player/") ||
            path.contains("/stream/") || path.contains("/watch/")
    }

    private data class MegaPlayCrypto(
        val key: String,
        val iv: String,
        val secret: String,
        val ttl: Long
    )

    private fun decodeMegaPlayJsString(value: String): String =
        runCatching { JSONTokener("\"$value\"").nextValue() as? String }.getOrNull() ?: value

    private fun parseMegaPlayCrypto(script: String): MegaPlayCrypto? {
        val pattern = Regex("""\bconst\s+[\w$]+="((?:\\.|[^"\\])*)",[\w$]+="((?:\\.|[^"\\])*)",[\w$]+="((?:\\.|[^"\\])*)",[\w$]+=(\d+);function\s+[\w$]+\(""")
        val match = pattern.findAll(script).firstOrNull { found ->
            val after = (found.range.last + 1).coerceAtMost(script.length)
            script.substring(after, (after + 2500).coerceAtMost(script.length)).contains("AES-CBC")
        } ?: return null
        return MegaPlayCrypto(
            decodeMegaPlayJsString(match.groupValues[1]),
            decodeMegaPlayJsString(match.groupValues[2]),
            decodeMegaPlayJsString(match.groupValues[3]),
            match.groupValues[4].toLongOrNull() ?: 0L
        )
    }

    private fun decryptMegaPlaySource(encoded: String, key: String, iv: String): JSONObject? {
        return runCatching {
            val normalized = encoded.replace('-', '+').replace('_', '/')
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            val encrypted = Base64.decode(padded, Base64.DEFAULT)
            val keyBytes = ByteArray(32)
            val keySource = key.toByteArray(Charsets.UTF_8)
            keySource.copyInto(keyBytes, 0, 0, minOf(keySource.size, keyBytes.size))
            val ivBytes = ByteArray(16)
            val ivSource = iv.toByteArray(Charsets.UTF_8)
            ivSource.copyInto(ivBytes, 0, 0, minOf(ivSource.size, ivBytes.size))
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
            JSONObject(String(cipher.doFinal(encrypted), Charsets.UTF_8))
        }.getOrNull()
    }

    private fun base64UrlNoPadding(value: ByteArray): String =
        Base64.encodeToString(value, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private fun signMegaPlayUrl(url: String, secret: String?, ttl: Long): String {
        if (secret.isNullOrBlank() || url.contains("token=")) return url
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        val ids = Regex("""(?i)/([a-f0-9]{32})/([a-f0-9]{32})/""").find(path) ?: return url
        return runCatching {
            val expires = System.currentTimeMillis() / 1000L + ttl
            val message = expires.toString() + "|" +
                ids.groupValues[1].lowercase() + "/" + ids.groupValues[2].lowercase()
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val signature = mac.doFinal(message.toByteArray(Charsets.UTF_8))
            val token = base64UrlNoPadding(message.toByteArray(Charsets.UTF_8)) + "." +
                base64UrlNoPadding(signature)
            url + (if (url.contains("?")) "&" else "?") + "token=" + token
        }.getOrDefault(url)
    }

    private fun collectMegaPlaySources(
        value: Any?,
        secret: String?,
        ttl: Long,
        output: MutableList<Pair<String, String>>
    ) {
        when (value) {
            is JSONObject -> {
                val file = listOf("file", "url", "src").firstNotNullOfOrNull { key ->
                    (value.opt(key) as? String)?.takeIf { it.startsWith("http", true) }
                }
                if (file != null) {
                    val label = listOf("label", "quality").firstNotNullOfOrNull { key ->
                        (value.opt(key) as? String)?.takeIf { it.isNotBlank() }
                    } ?: "Auto"
                    output.add(signMegaPlayUrl(file, secret, ttl) to label)
                }
                var traversed = false
                for (key in listOf("sources", "source", "links")) {
                    if (value.has(key)) {
                        collectMegaPlaySources(value.opt(key), secret, ttl, output)
                        traversed = true
                    }
                }
                if (!traversed && file == null) {
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        collectMegaPlaySources(value.opt(keys.next()), secret, ttl, output)
                    }
                }
            }
            is JSONArray -> {
                for (index in 0 until value.length()) {
                    collectMegaPlaySources(value.opt(index), secret, ttl, output)
                }
            }
            is String -> if (value.startsWith("http", true)) {
                output.add(signMegaPlayUrl(value, secret, ttl) to "Auto")
            }
        }
    }

    private suspend fun emitMegaPlaySubtitles(
        payload: JSONObject,
        subtitleCallback: (SubtitleFile) -> Unit
    ) {
        val arrays = listOf("tracks", "captions", "subtitles")
        for (key in arrays) {
            val entries = payload.optJSONArray(key) ?: continue
            for (index in 0 until entries.length()) {
                val track = entries.optJSONObject(index) ?: continue
                val kind = (track.optString("kind") + " " + track.optString("type")).lowercase()
                if (kind.isNotBlank() && !kind.contains("caption") &&
                    !kind.contains("subtitle") && !kind.contains("sub")
                ) continue
                val url = listOf("file", "src", "url").firstNotNullOfOrNull { field ->
                    track.optString(field).takeIf { it.startsWith("http", true) }
                } ?: continue
                val label = track.optString("label").ifBlank {
                    track.optString("title").ifBlank { "English" }
                }
                val subtitle = newSubtitleFile(label, url)
                subtitleCallback(subtitle)
            }
        }
    }

    private suspend fun resolveMegaPlay(
        embedUrl: String,
        parentReferer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val uri = runCatching { URI(embedUrl) }.getOrNull() ?: return false
        val origin = uri.scheme + "://" + uri.host
        val browserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        val pageHeaders = mapOf(
            "User-Agent" to browserAgent,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.9"
        )
        var html = ""
        var dataId: String? = null
        val pageReferers = listOf(parentReferer, origin + "/", "https://anikoto.cz/")
            .filter { it.startsWith("http", true) }.distinct()
        for (pageReferer in pageReferers) {
            html = runCatching {
                app.get(embedUrl, referer = pageReferer, headers = pageHeaders).text
            }.getOrDefault("")
            dataId = Regex("""(?i)\bdata-id=["'](\d+)["']""").find(html)?.groupValues?.get(1)
            if (!dataId.isNullOrBlank()) break
        }
        if (dataId.isNullOrBlank()) return false

        val language = if (uri.path.orEmpty().contains("/dub", true)) "dub" else "sub"
        val queryS = uri.rawQuery.orEmpty().split("&").firstOrNull {
            it.substringBefore("=").equals("s", true)
        }?.substringAfter("=", "")?.let {
            runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it)
        }
        val sourceParams = "id=" + URLEncoder.encode(dataId, "UTF-8") + "&type=" + language +
            (queryS?.takeIf { it.isNotBlank() }?.let { "&s=" + URLEncoder.encode(it, "UTF-8") } ?: "")
        val apiHeaders = mapOf(
            "User-Agent" to browserAgent,
            "Accept" to "application/json, text/javascript, */*; q=0.01",
            "X-Requested-With" to "XMLHttpRequest",
            "Origin" to origin
        )
        val endpoints = listOf(
            origin + "/stream/getSourcesNew?" + sourceParams,
            origin + "/stream/getSources?" + sourceParams,
            origin + "/videojs/stream/getSourcesNew?" + sourceParams,
            origin + "/videojs/stream/getSources?" + sourceParams
        )
        var payload: JSONObject? = null
        for (endpoint in endpoints) {
            val raw = runCatching {
                app.get(endpoint, referer = embedUrl, headers = apiHeaders).text
            }.getOrNull() ?: continue
            val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            if (parsed.has("enc") || parsed.has("sources") || parsed.has("source")) {
                payload = parsed
                if (parsed.has("sources") || parsed.has("source") || parsed.has("enc")) break
            }
        }
        val sourcePayload = payload ?: return false
        emitMegaPlaySubtitles(sourcePayload, subtitleCallback)

        var secret: String? = null
        var ttl = 0L
        var sourceRoot: Any? = sourcePayload.opt("sources") ?: sourcePayload.opt("source")
        val encrypted = sourcePayload.optString("enc").takeIf { it.isNotBlank() && it != "null" }
        if (encrypted != null) {
            val scriptPath = Regex("""(?is)<script[^>]+src=["']([^"']*e1-player[^"']*)["']""")
                .find(html)?.groupValues?.get(1)
            val scriptUrl = scriptPath?.let { absolute(it, embedUrl) }
            val script = scriptUrl?.let {
                runCatching { app.get(it, referer = embedUrl, headers = pageHeaders).text }.getOrNull()
            }.orEmpty()
            val crypto = parseMegaPlayCrypto(script)
            val decrypted = if (crypto != null) {
                secret = crypto.secret
                ttl = crypto.ttl
                decryptMegaPlaySource(encrypted, crypto.key, crypto.iv)
            } else {
                decryptMegaPlaySource(encrypted, "i?LMTAx0Q6,:}50U", "W0;27ToaUpl_P%'c")
            }
            sourceRoot = decrypted?.opt("sources") ?: decrypted?.opt("source") ?: decrypted
        }
        val media = mutableListOf<Pair<String, String>>()
        collectMegaPlaySources(sourceRoot, secret, ttl, media)
        val unique = media.distinctBy { it.first }
        if (unique.isEmpty()) return false

        val streamHeaders = mapOf(
            "User-Agent" to browserAgent,
            "Origin" to origin,
            "Referer" to origin + "/"
        )
        var found = false
        for ((streamUrl, label) in unique) {
            val type = when {
                Regex("""(?i)\.m3u8(?:$|[?#])""").containsMatchIn(streamUrl) -> ExtractorLinkType.M3U8
                Regex("""(?i)\.(?:mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(streamUrl) -> ExtractorLinkType.VIDEO
                else -> ExtractorLinkType.M3U8
            }
            callback(newExtractorLink(name, "MegaPlay · $label", streamUrl, type) {
                referer = origin + "/"
                headers = streamHeaders
            })
            found = true
        }
        return found
    }

    private suspend fun resolvePlayerUrl(
        candidate: String,
        referer: String,
        depth: Int,
        visited: MutableSet<String>,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val url = absolute(candidate, referer) ?: return false
        if (depth > 5 || !visited.add(url)) return false
        val host = runCatching { URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        if (host.contains("megaplay") &&
            resolveMegaPlay(url, referer, subtitleCallback, callback)
        ) return true
        val directType = when {
            Regex("""(?i)\.m3u8(?:$|[?#])""").containsMatchIn(url) -> ExtractorLinkType.M3U8
            Regex("""(?i)\.(?:mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(url) -> ExtractorLinkType.VIDEO
            else -> null
        }
        if (directType != null) {
            callback(newExtractorLink(name, "ChiaAnimee", url, directType) { this.referer = referer })
            return true
        }

        var found = false
        // Some CloudStream extractors return true when they recognize a
        // wrapper even if they emit no ExtractorLink. Treat only an emitted
        // link as resolved; otherwise keep walking the wrapper's nested iframe.
        runCatching {
            loadExtractor(url, referer = referer, subtitleCallback = subtitleCallback) {
                callback(it)
                found = true
            }
        }
        if (found) return true

        val path = runCatching { URI(url).path.orEmpty().lowercase() }.getOrDefault("")
        val isPlayerWrapper = host.contains("gogo") || host.contains("megaplay") || host.contains("megacloud") ||
            path.contains("/embed/") || path.contains("/player/") || path.contains("/stream/")
        if (!isPlayerWrapper) return false

        val playerDocument = runCatching {
            app.get(
                url,
                referer = referer,
                headers = mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "en-US,en;q=0.9"
                )
            ).document
        }.getOrNull()
            ?: return false
        val nested = linkedSetOf<String>()
        val selectors = "iframe,video,source,embed,object,[data-src],[data-lazy-src]," +
            "[data-url],[data-embed],[data-link],[data-video],[data-player],[data-iframe],[onclick]"
        playerDocument.select(selectors).forEach { node ->
            node.attributes().forEach { attribute ->
                val key = attribute.key.lowercase()
                if (key in setOf("src", "href", "value", "onclick") || key.startsWith("data-")) {
                    urlsFrom(attribute.value, url).forEach { child ->
                        val childHost = runCatching { URI(child).host.orEmpty().lowercase() }.getOrDefault("")
                        if (childHost.isNotBlank() && child != url && isLikelyPlayerUrl(child)) {
                            nested.add(child)
                        }
                    }
                }
            }
        }
        playerDocument.select("script").forEach { script ->
            val source = script.data().ifBlank { script.html() }
            urlsFrom(source, url).filterTo(nested) { isLikelyPlayerUrl(it) }
        }
        for (child in nested) {
            found = resolvePlayerUrl(
                child, url, depth + 1, visited, subtitleCallback, callback
            ) || found
        }
        return found
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = absolute(data) ?: return false
        val document = app.get(pageUrl, referer = mainUrl).document
        val candidates = linkedSetOf<String>()
        val playerSelectors = "iframe,video,source,embed,object,select option," +
            "[data-src],[data-lazy-src],[data-url],[data-embed],[data-link],[data-video]," +
            "[data-server],[data-player],[data-iframe],[data-id],[data-type],[data-post]," +
            "[data-nume],[onclick],.player,[id*=player],[class*=player]"
        document.select(playerSelectors).forEach { node ->
            node.attributes().forEach { attribute ->
                val key = attribute.key.lowercase()
                if (key in setOf("src", "href", "value", "onclick") || key.startsWith("data-")) {
                    urlsFrom(attribute.value, pageUrl)
                        .filterTo(candidates) { isLikelyPlayerUrl(it) }
                }
            }
        }
        document.select("script").forEach { script ->
            val source = script.data().ifBlank { script.html() }
                .replace("\\/", "/").replace("&amp;", "&")
            urlsFrom(source, pageUrl).filterTo(candidates) { isLikelyPlayerUrl(it) }
        }
        val visited = mutableSetOf<String>()
        var found = false
        for (embed in candidates) {
            found = resolvePlayerUrl(
                embed, pageUrl, 0, visited, subtitleCallback, callback
            ) || found
        }
        return found
    }
}
