package com.crazyslasher.chiaanimee

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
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
            ".anime-list article", ".anime-card", ".items article", "article"
        )
        val cards = selectors.firstNotNullOfOrNull { selector ->
            document.select(selector).takeIf { it.isNotEmpty() }
        } ?: document.select("a[href]").mapNotNull { it.parent() }
        val results = linkedMapOf<String, SearchResponse>()
        for (card in cards) {
            val anchor = card.selectFirst("a[href]") ?: if (card.tagName() == "a") card else continue
            val href = absolute(anchor.attr("href"), base) ?: continue
            if (!href.startsWith(mainUrl, true) || href.contains("/tag/") ||
                href.contains("/genre/") || href.contains("/category/") ||
                href.contains("/author/") || href.contains("/page/")
            ) continue
            val rawTitle = card.cardTitle().ifBlank { anchor.attr("title").ifBlank { anchor.text() } }
            val title = cleanTitle(rawTitle)
            if (title.length < 2 || title.length > 180) continue
            val movie = title.contains("movie", true) ||
                card.text().contains("movie", true)
            results.putIfAbsent(href, newAnimeSearchResponse(
                title, href, if (movie) TvType.AnimeMovie else TvType.Anime
            ) {
                posterUrl = card.poster(base)
                addDubStatus(dubExist = false, subExist = true)
            })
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
        seriesSlug: String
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
            if (seriesSlug.isNotBlank() &&
                !slug.startsWith("$seriesSlug-episode-") &&
                !slug.startsWith("$seriesSlug-ep-")
            ) continue
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
            val number = episodeNumber(href, label) ?: continue
            if (number < 1) continue
            out.putIfAbsent(href, newEpisode(href) {
                name = "Episode $number"
                episode = number
                season = 1
            })
        }
        return out.values.sortedBy { it.episode ?: Int.MAX_VALUE }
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

        // Some long-running shows paginate their archive. Follow only links
        // inside this show's /anime/<slug>/ archive, with a bounded page count.
        if (seriesSlug.isNotBlank()) {
            val archivePath = runCatching { URI(seriesUrl).path.orEmpty().trimEnd('/') }
                .getOrDefault("")
            val seenPages = mutableSetOf(seriesUrl.trimEnd('/'), pageUrl.trimEnd('/'))
            var currentDocument = seriesDocument
            var currentUrl = seriesUrl
            repeat(10) {
                val nextUrl = currentDocument.select("a.next[href],a[rel=next][href],.pagination a[href],.nav-links a[href]")
                    .asSequence()
                    .mapNotNull { absolute(it.attr("href"), currentUrl) }
                    .firstOrNull { candidate ->
                        if (!candidate.startsWith(mainUrl, true)) return@firstOrNull false
                        val uri = runCatching { URI(candidate) }.getOrNull() ?: return@firstOrNull false
                        val path = uri.path.orEmpty().trimEnd('/')
                        path.startsWith("$archivePath/page/") ||
                            (path == archivePath && uri.rawQuery.orEmpty().contains(Regex("(?i)(?:paged|page)=\\d+")))
                    } ?: return@repeat
                if (!seenPages.add(nextUrl.trimEnd('/'))) return@repeat
                val nextDocument = runCatching { app.get(nextUrl, referer = currentUrl).document }.getOrNull()
                    ?: return@repeat
                episodeDocuments.add(nextDocument to nextUrl)
                currentDocument = nextDocument
                currentUrl = nextUrl
            }
        }

        val episodes = episodeDocuments.flatMap { (episodeDocument, sourceUrl) ->
            episodeEntries(episodeDocument, sourceUrl, seriesSlug)
        }.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }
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
            .getOrNull()?.takeIf { it.isNotBlank() }?.let(variants::add)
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
            "gogoanime", "megaplay", "dailymotion", "dai.ly", "rumble", "ok.ru",
            "odnoklassniki", "mp4upload", "streamwish", "vidhide", "streamtape",
            "vidmoly", "filemoon", "dood", "mixdrop", "voe", "streamsb",
            "filelions", "uqload", "vidplay", "gdrive", "googlevideo", "vidguard",
            "streamruby"
        )
        return knownHosts.any { host.contains(it) } ||
            Regex("""(?i)\.(?:m3u8|mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(url) ||
            path.contains("/embed/") || path.contains("/player/") ||
            path.contains("/stream/") || path.contains("/watch/")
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
        if (depth > 3 || !visited.add(url)) return false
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
        val extracted = runCatching {
            loadExtractor(url, referer = referer, subtitleCallback = subtitleCallback) {
                callback(it)
                found = true
            }
        }.getOrDefault(false)
        if (extracted || found) return true

        val host = runCatching { URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        val path = runCatching { URI(url).path.orEmpty().lowercase() }.getOrDefault("")
        val isPlayerWrapper = host.contains("gogoanime") || host.contains("megaplay") ||
            path.contains("/embed/") || path.contains("/player/") || path.contains("/stream/")
        if (!isPlayerWrapper) return false

        val playerDocument = runCatching { app.get(url, referer = referer).document }.getOrNull()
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
                        if (childHost.isNotBlank() && childHost != host && isLikelyPlayerUrl(child)) {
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
