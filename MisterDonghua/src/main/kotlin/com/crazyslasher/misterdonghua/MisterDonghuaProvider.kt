package com.crazyslasher.misterdonghua

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder

class MisterDonghuaProvider : MainAPI() {
    private fun Element.isCommunityElement(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,nav,footer"
    ) != null


    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,img.avatar,img[class*='avatar'],img[id*='avatar'],img[class*='profile'],img[class*='author'],img[class*='user'],img[src*='gravatar'],img[data-src*='gravatar'],img[src*='avatar'],img[data-src*='avatar'],.sidebar,.widget_recent_comments,footer"
    ) != null

    override var mainUrl = "https://misterdonghua.com"
    override var name = "Mister Donghua"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override var sequentialMainPage = true
    override var sequentialMainPageDelay = 100L
    override var sequentialMainPageScrollDelay = 100L
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)

    // Mirror the live homepage first; retain the site's sort routes below it.
    override val mainPage = listOf(
        MainPageData("Featured Series", "home-featured", false),
        MainPageData("Popular Today", "home-popular", false),
        MainPageData("Weekly Schedule", "home-schedule", false),
        MainPageData("Latest Release", "home-latest", false),
        MainPageData("Completed", "home-completed", false),
        MainPageData("Recommendation", "home-recommendation", false),
        MainPageData("Popular Animes Weekly", "home-popular-weekly", false),
        MainPageData("Popular Animes Monthly", "home-popular-monthly", false),
        MainPageData("Popular Animes All-Time", "home-popular-alltime", false),
        MainPageData("New Anime", "home-new", false),
        MainPageData("Recent Donghua", "home-recent", false),
        MainPageData("Latest Update Catalogue", "anime/?order=update&status=&type=", false),
        MainPageData("Latest Added Catalogue", "anime/?order=added&status=&type=", false),
        MainPageData("Popular Catalogue", "anime/?order=popular&status=&type=", false),
        MainPageData("Highest Rated Catalogue", "anime/?order=rating&status=&type=", false),
        MainPageData("Completed Catalogue", "anime/?status=completed", false)
    )

    private fun Element.posterUrl(): String? {
        val image = select("img").firstOrNull { !it.isCommunityElement() } ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "data-cfsrc", "src")
            .firstNotNullOfOrNull { key ->
                image.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return fixUrlNull(raw.substringBefore("?"))
    }

    private fun Element.toSearchResult(query: String? = null): SearchResponse? {
        if (isCommunityElement()) return null
        val anchor = (if (tagName() == "a") this else
            selectFirst(".leftseries h4 a[href],h4 a[href],a[href*='/anime/'],a[href]"))
            ?.takeUnless { it.isCommunityElement() } ?: return null
        val rawUrl = fixUrlNull(anchor.attr("href")) ?: return null
        val cleanUrl = rawUrl.substringBefore("?").substringBefore("#").trimEnd('/')
        val path = runCatching { java.net.URI(cleanUrl).path.orEmpty() }.getOrDefault("")
        val rawSlug = path.substringAfterLast("/")
        val numericEpisodePost = Regex("""(?i)-\d{1,4}-(?:mister-donghua|english-sub|multi-sub).*$""")
            .containsMatchIn(rawSlug)
        val seriesUrl = when {
            path.contains("/anime/") -> cleanUrl
            Regex("""(?i)-episode-\d+""").containsMatchIn(path) -> {
                val slug = rawSlug.replace(Regex("""(?i)-episode-\d+.*$"""), "").trim('/')
                if (slug.isBlank()) return null
                "$mainUrl/anime/$slug"
            }
            numericEpisodePost -> {
                val slug = rawSlug.replace(Regex("""(?i)-\d{1,4}-(?:mister-donghua|english-sub|multi-sub).*$"""), "").trim('/')
                if (slug.isBlank()) return null
                "$mainUrl/anime/$slug"
            }
            else -> {
                val slug = rawSlug.trim('/')
                if (slug.isBlank()) return null
                "$mainUrl/anime/$slug"
            }
        }

        val rawTitle = anchor.attr("title").ifBlank {
            selectFirst(".tt h2, .tt, .leftseries h4, h2, h3, h4")?.text().orEmpty()
        }.ifBlank {
            selectFirst("img[alt]")?.attr("alt").orEmpty()
        }.ifBlank { anchor.text() }.trim()
        val title = rawTitle
            .replace(Regex("""(?i)\s*(?:episode|ep\.?)\s*#?\s*\d+.*$"""), "")
            .let { value ->
                if (numericEpisodePost) value.replace(Regex("""(?i)\s+\d{1,4}\s+(?:english|multi|indonesian|sub).*$"""), "")
                else value
            }.trim()
        if (title.isBlank()) return null
        val responseType = if (Regex("""(?i)\bmovie\b""").containsMatchIn(title) || path.contains("/movie/", true))
            TvType.AnimeMovie else TvType.Anime

        return newAnimeSearchResponse(title, "$seriesUrl/", responseType) {
            posterUrl = this@toSearchResult.posterUrl()
            addDubStatus(dubExist = false, subExist = true)
        }
    }

    private fun parseCards(html: String): List<SearchResponse> =
        Jsoup.parse(html, mainUrl)
            .select("article.bs > div.bsx, article.bs .bsx")
            .filterNot { it.isCommunityElement() }
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }

    private fun homeSection(doc: org.jsoup.nodes.Document, heading: String): Element? =
        doc.select(".bixbox,.section").firstOrNull {
            it.selectFirst("h2,h3,h4")?.text()?.contains(heading, true) == true
        }

    private fun homeFeaturedCards(doc: org.jsoup.nodes.Document): List<SearchResponse> {
        // The live homepage hero uses paired "Watch episode" and "Details" links.
        // Resolve the Details link so CloudStream opens the series, not one episode.
        return doc.select("a[href*='/anime/']").filter { anchor ->
            anchor.text().contains("Details", true) ||
                anchor.attr("title").contains("Details", true)
        }.mapNotNull { anchor ->
            val card = anchor.parents().firstOrNull { parent ->
                parent.select("a[href]").any { it.text().contains("Watch episode", true) }
            } ?: anchor.parent()
            (card ?: anchor).toSearchResult()
        }.distinctBy { it.url }
    }

    private fun homeSectionCards(doc: org.jsoup.nodes.Document, heading: String, selector: String): List<SearchResponse> {
        val section = homeSection(doc, heading) ?: return emptyList()
        return section.select(selector).mapNotNull { it.toSearchResult() }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val data = request.data
        val home = data.startsWith("home-")
        val target = if (home) "$mainUrl/" else {
            val separator = if (data.contains("?")) "&" else "?"
            "$mainUrl/$data$separator" + "page=$page"
        }
        val document = app.get(target, referer = mainUrl).document
        val cards = when (data) {
            "home-featured" -> homeFeaturedCards(document)
            "home-popular" -> homeSectionCards(document, "Popular Today", ".listupd .bsx")
            "home-schedule" -> homeSectionCards(document, "Weekly Schedule", ".lucifer-sched-item")
            "home-latest" -> homeSectionCards(document, "Latest Release", ".listupd .bsx")
            "home-completed" -> homeSectionCards(document, "Completed", ".listupd .bsx")
            "home-recommendation" -> homeSectionCards(document, "Recommendation", ".listupd .bsx")
            "home-popular-weekly" -> homeSectionCards(document, "Popular Animes", "#wpop-items .wpop-weekly li")
            "home-popular-monthly" -> homeSectionCards(document, "Popular Animes", "#wpop-items .wpop-monthly li")
            "home-popular-alltime" -> homeSectionCards(document, "Popular Animes", "#wpop-items .wpop-alltime li")
            "home-new" -> homeSectionCards(document, "NEW ANIME", ".serieslist li")
            "home-recent" -> homeSectionCards(document, "Recent Donghua", "ul li")
            else -> parseCards(document.toString())
        }
        return newHomePageResponse(
            request.name,
            cards,
            hasNext = !home && document.selectFirst("a.next, a[rel=next]") != null
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val html = app.get("$mainUrl/?s=$encoded", referer = mainUrl).text
        return Jsoup.parse(html, mainUrl)
            .select("article.bs > div.bsx, article.bs .bsx")
            .filterNot { it.isCommunityElement() }
            // Trust Mister Donghua's own search results; local title filtering
            // can incorrectly discard alternate-title and acronym matches.
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
    }

    private fun parseEpisodeNumber(label: String, episodeUrl: String): Int? {
        // Prefer the explicit episode title. Mister Donghua's rows can also contain
        // production IDs, quality labels and other numbers (for example [129] or 4K).
        val explicit = Regex("""(?i)\bepisode\s*#?\s*0*(\d{1,4})\b""")
            .find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("""(?i)\bep\.?\s*#?\s*0*(\d{1,4})\b""")
                .find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val fromUrl = Regex("""(?i)(?:-episode-|/episode/)(0*\d{1,4})(?:-|/|$)""")
            .find(episodeUrl)?.groupValues?.getOrNull(1)?.toIntOrNull()
        // A bare number is accepted only when the complete visible label is numeric.
        // Never trust the theme's .epl-num badge by itself; it can contain unrelated IDs.
        val numericLabel = Regex("""^\s*0*(\d{1,4})\s*$""")
            .find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return listOfNotNull(explicit, fromUrl, numericLabel)
            .firstOrNull { it in 1..5000 }
    }

    private fun parseEpisodes(document: org.jsoup.nodes.Document, currentUrl: String): List<Episode> {
        val currentSlug = runCatching {
            java.net.URI(currentUrl).path.orEmpty().trim('/').substringAfterLast('/')
        }.getOrDefault("")
        val seriesSlug = currentSlug
            .replace(Regex("""(?i)-(?:episode|ep)-\d+.*$"""), "")
            .removePrefix("anime/")
            .replace(Regex("""-\d{4}$"""), "")
            .trim('/')
        fun belongsToSeries(episodeUrl: String): Boolean {
            if (seriesSlug.isBlank()) return true
            val path = runCatching { java.net.URI(episodeUrl).path.orEmpty().trim('/') }.getOrDefault("")
            val last = path.substringAfterLast('/')
            return last.startsWith("$seriesSlug-episode-", true) ||
                last.startsWith("$seriesSlug-ep-", true) ||
                path.contains("/anime/$seriesSlug/", true) ||
                path.endsWith("/$seriesSlug", true)
        }
        // Use Mister Donghua's actual episode-list rows first. Some rows carry
        // the current episode without a normal href; selected/playinfo rows
        // should still resolve to the page currently being loaded.
        val episodeRows = document.select(
            "div.eplister ul li, div.episodelist ul li, ul.episodelist li, " +
                "div.ep_list ul li, .bixbox.bxcl ul li"
        )
        val episodes = episodeRows.mapNotNull { row ->
            if (row.isCommunityElement()) return@mapNotNull null
            val anchor = row.selectFirst("a[href]")
            if (anchor?.isCommunityElement() == true) return@mapNotNull null
            val rawHref = if (anchor != null) anchor.attr("href")
                else if (row.hasClass("selected") || row.hasAttr("selected") ||
                    row.selectFirst("div.playinfo") != null
                ) currentUrl else return@mapNotNull null
            val episodeUrl = fixUrlNull(rawHref) ?: return@mapNotNull null
            // The dedicated episode-list rows are already scoped by the site's
            // series page. Trust those explicit entries even when their URL slug
            // omits the series name; keep slug matching for the global fallback.
            if (episodeRows.isEmpty() && !belongsToSeries(episodeUrl)) return@mapNotNull null
            val parsedHost = runCatching { java.net.URI(episodeUrl).host.orEmpty() }.getOrDefault("")
            val mainHost = runCatching { java.net.URI(mainUrl).host.orEmpty() }.getOrDefault("")
            if (parsedHost.isNotBlank() && mainHost.isNotBlank() &&
                parsedHost.removePrefix("www.").equals(mainHost.removePrefix("www."), true).not()
            ) return@mapNotNull null

            val label = listOf(
                anchor?.text().orEmpty(),
                row.text(),
                anchor?.attr("title").orEmpty()
            ).filter { it.isNotBlank() }.joinToString(" ").trim()

            val episodeNumber = parseEpisodeNumber(label, episodeUrl)

            if (episodeNumber == null || episodeNumber < 1) return@mapNotNull null
            newEpisode(episodeUrl) {
                name = "Episode $episodeNumber"
                episode = episodeNumber
            }
        }

        // Retain a fallback for theme variations that expose episode anchors
        // outside the normal eplister list.
        val fallbackEpisodes = document.select(
            "a[href*='-episode-'], a[href*='/episode/']"
        ).mapNotNull { anchor ->
            if (anchor.isCommunityElement()) return@mapNotNull null
            val episodeUrl = fixUrlNull(anchor.attr("href")) ?: return@mapNotNull null
            if (!belongsToSeries(episodeUrl)) return@mapNotNull null
            val parsedHost = runCatching { java.net.URI(episodeUrl).host.orEmpty() }.getOrDefault("")
            val mainHost = runCatching { java.net.URI(mainUrl).host.orEmpty() }.getOrDefault("")
            if (parsedHost.isNotBlank() && mainHost.isNotBlank() &&
                parsedHost.removePrefix("www.").equals(mainHost.removePrefix("www."), true).not()
            ) return@mapNotNull null
            val label = listOf(anchor.text(), anchor.attr("title"))
                .filter { it.isNotBlank() }.joinToString(" ").trim()
            val episodeNumber = parseEpisodeNumber(label, episodeUrl)
            if (episodeNumber == null || episodeNumber < 1) return@mapNotNull null
            newEpisode(episodeUrl) {
                name = "Episode $episodeNumber"
                episode = episodeNumber
            }
        }

        return (episodes + fallbackEpisodes)
            .distinctBy { it.data }
            .sortedWith(compareBy<Episode> { it.episode ?: Int.MAX_VALUE }.thenBy { it.name ?: "" })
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
        val pageText = document.body().text()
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

    // Mister Donghua's mirror selector follows the established AnimeStream pattern:
    // each option value can be a URL to a separate /v/<server>/ page, not Base64.
    // Fetch that mirror page, then read the actual player iframe or schema.org embed URL.
    // Mister Donghua mirror values may be a direct URL or Base64 HTML.
    // Some Rumble choices keep their embed URL inside inline JavaScript instead
    // of a player iframe, so inspect both the player container and its page source.
    private suspend fun resolveMirrorPage(rawValue: String, episodeUrl: String): List<String> {
        val value = rawValue.trim()
        if (value.isBlank()) return emptyList()
        val directHost = runCatching { java.net.URI(value).host.orEmpty().lowercase() }.getOrDefault("")
        val directPath = runCatching { java.net.URI(value).path.orEmpty().lowercase() }.getOrDefault("")
        if (value.contains("rumble.com/embed/", true) ||
            value.contains("dailymotion.com", true) || value.contains("dai.ly", true) ||
            directHost == "lplaygo.com" || directHost.endsWith(".lplaygo.com") ||
            (directHost.isNotBlank() && directHost != java.net.URI(mainUrl).host.orEmpty().lowercase() &&
                Regex("""/(?:embed|player|video|watch)(?:/|$)""").containsMatchIn(directPath))
        ) {
            return listOf(value.let { fixUrlNull(it) ?: it })
        }

        val mirrorDocument = if (value.startsWith("http://", true) || value.startsWith("https://", true)) {
            com.crazyslasher.common.cancellableRunCatching { app.get(value, referer = episodeUrl, timeout = 8).document }.getOrNull()
                ?: return emptyList()
        } else {
            val decoded = runCatching { base64Decode(value) }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: return emptyList()
            Jsoup.parse(decoded, episodeUrl)
        }

        val urls = linkedSetOf<String>()
        // Read actual player containers first; ignore unrelated advertising iframes.
        mirrorDocument.select(
            "#embed_holder iframe[src], #embed_holder iframe[data-src], " +
                "#pembed iframe[src], #pembed iframe[data-src], " +
                ".player-embed iframe[src], .player-embed iframe[data-src], " +
                "#embed_holder video[src], #embed_holder video[data-src], " +
                "#embed_holder source[src]"
        ).forEach { element ->
            val raw = element.attr("src").ifBlank { element.attr("data-src") }
            val url = fixUrlNull(raw) ?: return@forEach
            if (url.contains("rumble.com/embed/", true) ||
                element.parents().any { it.id() == "embed_holder" || it.id() == "pembed" }) {
                urls.add(url)
            }
        }
        mirrorDocument.select("meta[itemprop=embedUrl], meta[itemprop=contentUrl]").forEach { meta ->
            fixUrlNull(meta.attr("content"))?.let(urls::add)
        }

        // Newer theme/player wrappers can expose a non-default host directly in
        // the mirror document rather than inside #embed_holder. Preserve every
        // external player iframe/source and player-like URL so CloudStream's
        // extractor registry can resolve hosts this provider does not know yet.
        mirrorDocument.select(
            "iframe[src], iframe[data-src], video[src], video source[src], embed[src], " +
                "source[src], meta[itemprop=embedUrl][content], a[href]"
        ).forEach { element ->
            val raw = if (element.tagName() == "meta") element.attr("content")
                else element.attr("src").ifBlank { element.attr("data-src") }.ifBlank { element.attr("href") }
            val url = fixUrlNull(raw) ?: return@forEach
            val host = runCatching { java.net.URI(url).host.orEmpty().lowercase() }.getOrDefault("")
            val own = runCatching { java.net.URI(mainUrl).host.orEmpty().lowercase() }.getOrDefault("")
            if (host.isNotBlank() && host != own &&
                listOf(
                    "doubleclick", "googlesyndication", "google-analytics",
                    "googletagmanager", "facebook", "instagram", "twitter", "disqus", "gravatar",
                    "adservice", "adsystem", "t.me", "telegram", "whatsapp", "dmca", "histats",
                    "schema.org"
                ).none { host.contains(it) }) {
                urls.add(url)
            }
        }

        // Blogger/WordPress player variants sometimes put the Rumble iframe URL
        // in escaped JavaScript. Normalize escaped slashes before extracting IDs.
        val html = mirrorDocument.html()
            .replace("\\/", "/")
            .replace("\\u002F", "/")
        Regex(
            """(?:https?:)?//(?:www\.)?rumble\.com/embed/(v[a-z0-9]+)""",
            RegexOption.IGNORE_CASE
        ).findAll(html).forEach { match ->
            val id = match.groupValues.getOrNull(1).orEmpty()
            if (id.isNotBlank()) urls.add("https://rumble.com/embed/$id")
        }
        return urls.toList()
    }

    // Yurn is a real JWPlayer host used by Mister Donghua. Its packed config
    // exposes two live HLS mirrors and separate VTT tracks; preserve the master
    // playlists so any embedded audio rendition selection remains available.
    // Fetch the player page on every load so its signed HLS URLs are never cached.
    private suspend fun loadYurnLinks(
        candidate: String,
        episodeUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val html = com.crazyslasher.common.cancellableRunCatching {
            app.get(candidate, referer = episodeUrl, timeout = 12).text
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return false

        val document = Jsoup.parse(html, candidate)
        val decoded = document.select("script")
            .mapNotNull { script ->
                val body = script.data()
                if (body.contains("eval(function(p,a,c,k,e,d)")) {
                    decodePackedPlayerScript(body)
                } else {
                    null
                }
            }
            .firstOrNull {
                it.contains("jwplayer", true) && it.contains("links", true) && it.contains("sources", true)
            }
            ?: html.takeIf { it.contains("eval(function(p,a,c,k,e,d)") }
                ?.let(::decodePackedPlayerScript)
                ?.takeIf { it.contains("jwplayer", true) && it.contains("links", true) && it.contains("sources", true) }
            ?: return false

        val linksBlock = Regex("""(?is)\blinks\s*=\s*\{([^}]+)}""")
            .find(decoded)?.groupValues?.getOrNull(1) ?: return false
        val hlsUrls = Regex("""(?i)["']hls\d+["']\s*:\s*["'](https?://[^"']+)""")
            .findAll(linksBlock)
            .map { it.groupValues[1].replace("\\/", "/") }
            .distinct()
            .sortedBy {
                when {
                    it.contains("/hls3/", true) -> 0
                    it.contains("/hls2/", true) -> 1
                    else -> 2
                }
            }
            .toList()
        if (hlsUrls.isEmpty()) return false

        val streamHeaders = mapOf("Referer" to candidate)
        var emitted = false
        for (streamUrl in hlsUrls) {
            val generated = com.crazyslasher.common.cancellableRunCatching {
                M3u8Helper.generateM3u8(
                    name,
                    streamUrl,
                    candidate,
                    headers = streamHeaders
                )
            }.getOrNull().orEmpty()
            for (link in generated.distinctBy { it.url }) {
                callback(link)
                emitted = true
            }
        }

        val trackBlocks = Regex("""\{[^{}]{0,4096}\}""").findAll(decoded)
        for (match in trackBlocks) {
            val block = match.value
            if (!Regex("""(?i)["']?kind["']?\s*:\s*["']captions["']""").containsMatchIn(block)) {
                continue
            }
            val rawUrl = Regex("""(?i)["']?file["']?\s*:\s*["']([^"']+)""")
                .find(block)?.groupValues?.getOrNull(1)?.replace("\\/", "/")
                ?: continue
            val subtitleUrl = fixUrlNull(rawUrl)?.takeIf {
                it.startsWith("https://") || it.startsWith("http://")
            } ?: continue
            val label = Regex("""(?i)["']?label["']?\s*:\s*["']([^"']+)""")
                .find(block)?.groupValues?.getOrNull(1)?.ifBlank { "Unknown" } ?: "Unknown"
            subtitleCallback(newSubtitleFile(label, subtitleUrl) {
                headers = streamHeaders
            })
        }

        return emitted
    }

    // Bounded Dean Edwards Packer decoder for Yurn's JWPlayer configuration.
    // The token table can be larger than the 9anime variant, so cap it at 10k.
    private fun decodePackedPlayerScript(script: String): String? {
        val start = script.indexOf("eval(function(p,a,c,k,e,d)")
        if (start < 0) return null
        val returnEnd = script.indexOf("return p}", start)
        if (returnEnd < 0) return null
        var cursor = returnEnd + "return p}".length

        fun skipSpaces() {
            while (cursor < script.length && script[cursor].isWhitespace()) cursor++
        }

        fun readJsString(): String? {
            skipSpaces()
            if (cursor >= script.length || script[cursor] != '\'') return null
            cursor++
            val out = StringBuilder()
            while (cursor < script.length) {
                val ch = script[cursor]
                if (ch == '\\' && cursor + 1 < script.length) {
                    out.append(ch).append(script[cursor + 1])
                    cursor += 2
                } else if (ch == '\'') {
                    cursor++
                    return out.toString()
                } else {
                    out.append(ch)
                    cursor++
                }
            }
            return null
        }

        fun readInt(): Int? {
            skipSpaces()
            val begin = cursor
            while (cursor < script.length && script[cursor].isDigit()) cursor++
            return if (cursor > begin) script.substring(begin, cursor).toIntOrNull() else null
        }

        fun consumeComma(): Boolean {
            skipSpaces()
            if (cursor >= script.length || script[cursor] != ',') return false
            cursor++
            return true
        }

        fun unescapeJs(value: String): String {
            val out = StringBuilder()
            var index = 0
            while (index < value.length) {
                if (value[index] != '\\' || index + 1 >= value.length) {
                    out.append(value[index])
                    index++
                    continue
                }
                val next = value[index + 1]
                when (next) {
                    '\\', '/', '\'', '"' -> {
                        out.append(next)
                        index += 2
                    }
                    'n', 'r', 't' -> {
                        out.append(when (next) {
                            'n' -> '\n'
                            'r' -> '\r'
                            else -> '\t'
                        })
                        index += 2
                    }
                    'u' -> {
                        val end = (index + 6).coerceAtMost(value.length)
                        val code = value.substring(index + 2, end)
                        val decoded = code.takeIf { it.length == 4 }?.toIntOrNull(16)
                        if (decoded != null) {
                            out.append(decoded.toChar())
                            index += 6
                        } else {
                            out.append(next)
                            index += 2
                        }
                    }
                    'x' -> {
                        val end = (index + 4).coerceAtMost(value.length)
                        val code = value.substring(index + 2, end)
                        val decoded = code.takeIf { it.length == 2 }?.toIntOrNull(16)
                        if (decoded != null) {
                            out.append(decoded.toChar())
                            index += 4
                        } else {
                            out.append(next)
                            index += 2
                        }
                    }
                    else -> {
                        out.append(next)
                        index += 2
                    }
                }
            }
            return out.toString()
        }

        skipSpaces()
        if (cursor >= script.length || script[cursor] != '(') return null
        cursor++
        val packed = readJsString() ?: return null
        if (!consumeComma()) return null
        val radix = readInt()?.takeIf { it in 2..62 } ?: return null
        if (!consumeComma()) return null
        val count = readInt()?.takeIf { it in 1..10000 } ?: return null
        if (!consumeComma()) return null
        val tokenTable = readJsString() ?: return null

        fun tokenName(value: Int): String {
            if (value >= radix) return tokenName(value / radix) + tokenName(value % radix)
            return if (value > 35) (value + 29).toChar().toString() else value.toString(36)
        }

        val tokens = unescapeJs(tokenTable).split("|")
        var decoded = unescapeJs(packed)
        for (index in count - 1 downTo 0) {
            val token = tokens.getOrNull(index).orEmpty()
            if (token.isNotEmpty()) {
                val key = tokenName(index)
                decoded = decoded.replace(Regex("""\b""" + Regex.escape(key) + """\b""")) { token }
            }
        }
        return decoded
    }

    // Resolve Rumble through its own embedJS endpoint, mirroring the working
    // implementation already used by our ChineseAnime provider.
    private suspend fun loadRumbleLinks(candidate: String, callback: (ExtractorLink) -> Unit): Boolean {
        val embedId = Regex(
            """rumble\.com/embed/(v[a-z0-9]+)""",
            RegexOption.IGNORE_CASE
        ).find(candidate)?.groupValues?.getOrNull(1) ?: return false
        val embedUrl = "https://rumble.com/embedJS/u3/?request=video&ver=2&v=" +
            URLEncoder.encode(embedId, "UTF-8")
        val response = com.crazyslasher.common.cancellableRunCatching {
            app.get(embedUrl, referer = "https://rumble.com/").text.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() && it != "false" && !it.startsWith("<") }
            ?: return false
        val root = runCatching { JSONObject(response) }.getOrNull() ?: return false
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
            callback(newExtractorLink(name, "Rumble $label", stream) {
                type = ExtractorLinkType.M3U8
                referer = "https://rumble.com/"
                quality = Qualities.Unknown.value
            })
            emitted = true
        }
        return emitted
    }

    // Dailymotion's geo player wrapper is not always recognized by the generic
    // CloudStream extractor. Resolve its metadata endpoint directly, including
    // the source's subtitle tracks, then retain the normal extractor as fallback.
    private suspend fun loadDailymotionLinks(
        candidate: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val videoId = Regex(
            """(?i)(?:[?&]video=|/(?:video|embed/video|crawler/video)/)([kx][A-Za-z0-9]+)"""
        ).find(candidate)?.groupValues?.getOrNull(1) ?: return false
        val playerId = Regex(
            """(?i)geo\.dailymotion\.com/player/([^/?#]+)\.html"""
        ).find(candidate)?.groupValues?.getOrNull(1)
        val referer = if (playerId != null) {
            "https://geo.dailymotion.com/player/$playerId.html?video=$videoId"
        } else {
            "https://www.dailymotion.com/embed/video/$videoId"
        }
        val metadataUrl = "https://www.dailymotion.com/player/metadata/video/$videoId"
        val body = com.crazyslasher.common.cancellableRunCatching { app.get(metadataUrl, referer = referer).text }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: return false
        val metadata = runCatching { JSONObject(body) }.getOrNull() ?: return false
        val qualities = metadata.optJSONObject("qualities")?.optJSONArray("auto") ?: return false
        var found = false
        for (index in 0 until qualities.length()) {
            val item = qualities.optJSONObject(index) ?: continue
            val stream = item.optString("url").takeIf {
                it.startsWith("https://") || it.startsWith("http://")
            } ?: continue
            val streamType = when {
                stream.contains(".m3u8", true) -> ExtractorLinkType.M3U8
                Regex("""(?i)\.(?:pmp4|mp4)(?:$|[?#])""").containsMatchIn(stream) -> ExtractorLinkType.VIDEO
                else -> continue
            }
            val streamHeaders = linkedMapOf("Referer" to referer)
            Regex("""[?&]dmV1st=([^&]+)""").find(stream)
                ?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?.let { streamHeaders["Cookie"] = "v1st=$it" }
            callback(newExtractorLink(name, "Dailymotion · Auto", stream, streamType) {
                this.referer = referer
                this.headers = streamHeaders
                quality = Qualities.Unknown.value
            })
            found = true
        }
        val subtitleData = metadata.optJSONObject("subtitles")?.optJSONObject("data")
        if (subtitleData != null) {
            val keys = subtitleData.keys()
            while (keys.hasNext()) {
                val language = keys.next()
                val entry = subtitleData.optJSONObject(language) ?: continue
                val urls = entry.optJSONArray("urls") ?: continue
                for (index in 0 until urls.length()) {
                    val subtitleUrl = urls.optString(index)
                    if (subtitleUrl.startsWith("https://") || subtitleUrl.startsWith("http://")) {
                        subtitleCallback(
                            newSubtitleFile(cleanSubtitleLabel(entry.optString("label").ifBlank { language }), subtitleUrl)
                        )
                    }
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
        val document = app.get(data, referer = mainUrl, timeout = 10).document
   com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(document.html(), data, subtitleCallback)

   val privateIdResolved = com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(document.html(), data, subtitleCallback, callback)

        // Collect every real mirror advertised by Mister Donghua. Put the site's
        // selected server first, then try its remaining server options in page order.
        // This exposes alternatives such as Dailymotion and Rumble without guessing
        // host URLs or reconstructing their streams.
        val mirrorValues = linkedSetOf<String>()
        val optionElements = document.select(
            "select.mirror option, .mobius select option"
        )
        optionElements
            .filter { !it.isPlayerNoise() && it.hasAttr("selected") }
            .forEach { option ->
                option.attr("value").trim().takeIf { it.isNotBlank() && it != "#" }
                    ?.let(mirrorValues::add)
            }
        optionElements.filterNot { it.isPlayerNoise() }.forEach { option ->
            option.attr("value").trim().takeIf {
                it.isNotBlank() && it != "#" && !option.hasAttr("disabled")
            }?.let(mirrorValues::add)
        }

        val mirrorAnchors = document.select(
            "ul.mirror a[data-em], .mobius ul.mirror a[data-em], " +
                ".mirror a[data-em], .mobius a[data-em], a[data-em]"
        )
        mirrorAnchors
            .filter { !it.isPlayerNoise() && (
                it.hasClass("active") || it.attr("aria-selected").equals("true", true))
            }
            .forEach { anchor ->
                anchor.attr("data-em").trim().takeIf { it.isNotBlank() }
                    ?.let(mirrorValues::add)
            }
        mirrorAnchors.filterNot { it.isPlayerNoise() }.forEach { anchor ->
            anchor.attr("data-em").trim().takeIf { it.isNotBlank() }
                ?.let(mirrorValues::add)
        }

        // Resolve each site's own mirror page to its actual player URL. Keep the
        // selected mirror first, but don't stop when one host is unsupported:
        // CloudStream's native extractor gets a chance to handle every mirror.
        val playerUrls = linkedSetOf<String>()
        // Resolve the advertised mirrors concurrently: serial mirror-page requests
        // made a dead first server delay every usable alternative behind it.
        val resolvedMirrors = coroutineScope {
            mirrorValues.take(12).map { mirrorValue ->
                async {
                    withTimeoutOrNull(8_000L) {
                        resolveMirrorPage(mirrorValue, data)
                    }.orEmpty()
                }
            }.awaitAll()
        }
        resolvedMirrors.flatten().forEach(playerUrls::add)

        // Theme variants may render a selected player directly on the episode page.
        // Use it only as a fallback when no mirror option could be resolved.
        if (playerUrls.isEmpty()) {
            val directPlayer = document.selectFirst(
                "#embed_holder iframe[src], #embed_holder iframe[data-src], " +
                    "#pembed iframe[src], #pembed iframe[data-src], " +
                    ".player-embed iframe[src], .player-embed iframe[data-src], " +
                    "#embed_holder video[src], #embed_holder source[src]"
            )
            val directUrl = directPlayer?.let {
                fixUrlNull(it.attr("src").ifBlank { it.attr("data-src") })
            } ?: document.selectFirst(
                "meta[itemprop=embedUrl], meta[itemprop=contentUrl]"
            )?.attr("content")?.let(::fixUrlNull)
            directUrl?.let(playerUrls::add)
        }

        if (playerUrls.isEmpty()) return privateIdResolved

        var loadedAny = false
        val orderedPlayerUrls = playerUrls.sortedWith(compareBy<String> { candidate ->
            when {
                candidate.contains("rumble.com", true) || candidate.contains("ok.ru", true) ||
                    candidate.contains("odnoklassniki", true) -> 0
                candidate.contains("dailymotion.com", true) || candidate.contains("dai.ly", true) -> 2
                else -> 1
            }
        })
        loadedAny = com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
            orderedPlayerUrls,
            subtitleCallback,
            callback,
            maxConcurrent = 4
        ) { playerUrl, subtitles, links ->
            when {
                playerUrl.contains("rumble.com/embed/", true) -> {
                    val direct = loadRumbleLinks(playerUrl, links)
                    direct || loadExtractorWithEmission(
                        playerUrl, referer = data, subtitleCallback = subtitles, callback = links
                    )
                }
                playerUrl.contains("dailymotion.com", true) || playerUrl.contains("dai.ly", true) -> {
                    val resolved = loadDailymotionLinks(playerUrl, subtitles, links)
                    resolved || loadExtractorWithEmission(
                        playerUrl, referer = data, subtitleCallback = subtitles, callback = links
                    )
                }
                playerUrl.contains("yurn.online/embed/", true) -> {
                    val resolved = loadYurnLinks(playerUrl, data, subtitles, links)
                    resolved || loadExtractorWithEmission(
                        playerUrl, referer = data, subtitleCallback = subtitles, callback = links
                    )
                }
                else -> loadExtractorWithEmission(
                    playerUrl, referer = data, subtitleCallback = subtitles, callback = links
                )
            }
        }

        return loadedAny || privateIdResolved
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
