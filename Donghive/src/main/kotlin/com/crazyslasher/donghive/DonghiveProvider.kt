package com.crazyslasher.donghive

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Donghive uses a WordPress anime catalogue and episode posts. The episode
 * archive is resolved through the site's category REST endpoint; player
 * choices are read from the embed frame and encoded mirror selector. The
 * discovery approach is adapted with reference to the MIT-licensed Donghub
 * provider from ExtremeBoyGG/nonton-indo; see UPSTREAM_ATTRIBUTIONS.md.
 */
class DonghiveProvider : MainAPI() {
    override var mainUrl = "https://donghive.vip"
    override var name = "Donghive"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.TvSeries)
    override val mainPage = listOf(
        // Mirror the live homepage's own sections rather than inventing generic rows.
        MainPageData("Featured Series", "featured"),
        MainPageData("Popular Today", "popular"),
        MainPageData("Latest Release", "latest"),
        MainPageData("Recommendation", "recommendation"),
        MainPageData("Donghua Baru", "new"),
        MainPageData("Donghua Populer Weekly", "trending-weekly"),
        MainPageData("Donghua Populer Monthly", "trending-monthly"),
        MainPageData("Donghua Populer All-Time", "trending-alltime"),
        MainPageData("Donghua Catalogue", "catalogue")
    )

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        "Referer" to "$mainUrl/"
    )

    private fun abs(raw: String, base: String = mainUrl): String? {
        val value = raw.trim().replace("&amp;", "&")
        if (value.isBlank() || value.startsWith("#") || value.startsWith("javascript:", true) || value.startsWith("data:", true)) return null
        return runCatching { URI(base).resolve(value).toString() }.getOrNull()
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    private fun Element.poster(base: String): String? {
        // Themes may store posters on the image, its wrapper, a <source>, or a
        // CSS background. Inspect the whole card and prefer explicit image fields.
        val images = (listOf(this).filter { it.tagName() == "img" } + select("img"))
            .distinct()
        val imageAttributes = listOf(
            "data-src", "data-lazy-src", "data-original", "data-original-src",
            "data-lazy", "data-cfsrc", "data-echo", "data-image", "data-image-url",
            "data-thumb", "data-thumb-url", "data-thumb-src", "data-poster", "data-poster-url",
            "data-poster-src", "data-cover", "data-cover-url", "data-fallback-src",
            "data-lazyload", "data-lazy-load", "data-lazy-url", "data-img", "data-img-src",
            "data-bg", "data-bg-src", "data-bgset", "data-background", "data-background-image",
            "data-lazy-background", "data-image-src", "data-original-url", "src"
        )
        val candidates = buildList {
            images.forEach { image ->
                imageAttributes.forEach { key ->
                    image.attr(key).takeIf { it.isNotBlank() }?.let(::add)
                }
                listOf("data-lazy-srcset", "data-srcset", "data-lazyload-srcset", "srcset").forEach { key ->
                    image.attr(key).split(",").forEach { entry ->
                        entry.trim().substringBefore(" ").takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }
            select("picture source,source[srcset]").forEach { source ->
                listOf("srcset", "data-srcset", "data-lazy-srcset").forEach { key ->
                    source.attr(key).split(",").forEach { entry ->
                        entry.trim().substringBefore(" ").takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
                imageAttributes.forEach { key ->
                    source.attr(key).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
            (listOf(this@poster) + this@poster.select("*")).forEach { node ->
                // Some theme builds put lazy poster URLs on the card wrapper
                // or anchor instead of the nested img element.
                imageAttributes.forEach { key ->
                    node.attr(key).takeIf { it.isNotBlank() }?.let(::add)
                }
                listOf("data-srcset", "data-lazy-srcset", "data-lazyload-srcset", "data-bgset", "srcset").forEach { key ->
                    node.attr(key).split(",").forEach { entry ->
                        entry.trim().substringBefore(" ").takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
                Regex("""url\((?:['"])?(.*?)(?:['"])?\)""", RegexOption.IGNORE_CASE)
                    .find(node.attr("style"))?.groupValues?.getOrNull(1)?.let(::add)
            }
        }
        return candidates.asSequence()
            .mapNotNull { raw ->
                val value = raw.trim().trim('"', '\'')
                val decoded = if (Regex("(?i)^(?:https?%3a|%2f%2f)").containsMatchIn(value)) {
                    runCatching { java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)
                } else value
                if (decoded.startsWith("data:image", true) ||
                    Regex("(?i)(placeholder|blank\\.gif|loading\\.gif|spacer\\.gif)").containsMatchIn(decoded)
                ) null else abs(decoded, base)
            }
            .firstOrNull()
    }

    private fun normalizeTitle(raw: String): String {
        var value = raw.replace(Regex("\\s+"), " ").trim()
        // Some theme cards repeat the title in both nested heading and link text.
        val words = value.split(" ")
        for (size in (words.size / 2).coerceAtLeast(1) downTo 2) {
            if (words.size >= size * 2 &&
                words.take(size).map { it.lowercase() } ==
                words.subList(size, size * 2).map { it.lowercase() }) {
                value = (words.take(size) + words.drop(size * 2)).joinToString(" ")
                break
            }
        }
        return value.trim()
    }

    private fun episodeNumber(raw: String): Int? {
        val match = Regex("(?i)(?:episode|ep)[- _#]*0*(\\d{1,4})|\\bE[- _#]*0*(\\d{1,4})\\b").find(raw)
        val number = match?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.toIntOrNull()
        return number ?: Regex("^\\s*0*(\\d{1,4})\\s*$").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun parseItems(doc: Element, selector: String, base: String, episodesOnly: Boolean): List<SearchResponse> {
        val result = linkedMapOf<String, SearchResponse>()
        val fallbackSelector =
            ".listupd article.bs,.listupd article,.listupd .bs,.listupd .bsx,.listupd .item," +
            ".swiper-wrapper .swiper-slide,.serieslist li,.ongoingseries li,article.bs,.bs,.bsx"
        val roots = doc.select(selector).ifEmpty { doc.select(fallbackSelector) }
        // Some Donghive sections select a wrapper (for example .stylefiv), not
        // individual cards. Expand wrappers into their actual cards so each
        // CloudStream result receives its own title, URL and poster.
        val selected = roots.flatMap { root ->
            val isCard = root.tagName() == "article" || root.hasClass("bs") ||
                root.hasClass("bsx") || root.hasClass("item") || root.hasClass("swiper-slide")
            if (isCard) listOf(root) else {
                val nested = root.select("article.bs,article,.bs,.bsx,.item,.swiper-slide")
                if (nested.isEmpty()) listOf(root) else nested
            }
        }.distinct()
        for (item in selected) {
            val anchor = item.selectFirst(".info h2 a[href],.leftseries h4 a[href],h4 a[href],.bsx > a[href],a[href]") ?: continue
            val url = abs(anchor.attr("href"), base) ?: continue
            if (URI(url).host != URI(mainUrl).host) continue
            val path = URI(url).path.orEmpty()
            if (path.contains("/category/") || path.contains("/tag/") || path.contains("/page/") || path.contains("/author/")) continue
            val rawTitle = item.selectFirst(".info h2,.leftseries h4,.eggtitle,.tt h2,.tt,h2,h3,h4")?.text()?.trim().orEmpty()
                .ifBlank { anchor.attr("title") }
                .ifBlank { anchor.selectFirst("img")?.attr("alt").orEmpty() }
                .ifBlank { anchor.text() }
            val isEpisode = path.contains("episode", true) || episodeNumber(rawTitle + " " + path) != null
            if (episodesOnly != isEpisode) continue
            val cleanTitle = normalizeTitle(rawTitle
                .replace(Regex("(?i)^\\s*(?:ONA|OVA|Movie)\\s*"), "")
                .replace(Regex("(?i)\\s*(?:Episode|Ep)\\s*#?\\s*\\d+.*$"), "")
                .replace(Regex("(?i)\\s*(?:English|Eng|Multi)\\s+Sub(?:bed|title)?s?.*$"), "")
                .replace(Regex("(?i)\\s*(?:Subtitle\\s+Indonesia|Sub\\s+Indo|Indo\\s+Sub|Bahasa\\s+Indonesia).*$"), ""))
            if (cleanTitle.isBlank() || cleanTitle.length > 180) continue
            val typeText = item.selectFirst(".eggtype,.typez")?.text()?.trim()
            val type = if (typeText.equals("Movie", true)) TvType.AnimeMovie else TvType.Anime
            val canonicalUrl = url.substringBefore("#").trimEnd('/')
            val key = if (episodesOnly) canonicalUrl else cleanTitle.lowercase()
            result.putIfAbsent(key, newAnimeSearchResponse(cleanTitle, url, type) {
                posterUrl = item.poster(base)
                // Donghive is an English-sub source; do not mark it as an English dub.
                addDubStatus(dubExist = false, subExist = true)
            })
        }
        return result.values.toList()
    }


    /**
     * Donghive's List Mode is the site's alphabetical title index. It is not
     * rendered as the normal .listupd article.bs cards, so parse its title
     * anchors directly instead of returning an empty catalogue.
     */
    private fun parseListModeItems(doc: Document, base: String): List<SearchResponse> {
        val result = linkedMapOf<String, SearchResponse>()
        val ownHost = runCatching { URI(mainUrl).host.orEmpty() }.getOrDefault("")
        val ignored = setOf("home", "schedule", "list mode", "image mode", "anime", "search", "next", "previous")
        for (anchor in doc.select("a[href]")) {
            val url = abs(anchor.attr("href"), base) ?: continue
            val uri = runCatching { URI(url) }.getOrNull() ?: continue
            if (!uri.host.equals(ownHost, true)) continue
            val path = uri.path.orEmpty().trimEnd('/')
            if (path.isBlank() || path.contains("/anime/list-mode") || path.contains("/page/") ||
                path.contains("/category/") || path.contains("/tag/") || path.contains("/schedule") ||
                path.contains("-episode-", true) || path.contains("/episode/", true)) continue
            val label = normalizeTitle(anchor.text().trim().ifBlank { anchor.attr("title").trim() }
                .ifBlank { anchor.selectFirst("img")?.attr("alt").orEmpty().trim() })
            if (label.length < 2 || label.length > 180 || label.lowercase() in ignored) continue
            if (episodeNumber(label) != null) continue
            val slug = path.substringAfterLast('/')
            if (slug.isBlank() || slug in ignored) continue
            val card = anchor.closest("article,li,.bs,.bsx,.item,.list-item") ?: anchor.parent() ?: anchor
            val poster = card.poster(base)
            val type = if (Regex("(?i)\\bmovie\\b").containsMatchIn(label)) TvType.AnimeMovie else TvType.Anime
            result.putIfAbsent(url, newAnimeSearchResponse(label, url, type) {
                posterUrl = poster
                addDubStatus(dubExist = false, subExist = true)
            })
        }
        return result.values.toList()
    }

    private fun sectionForHeading(doc: Document, headingText: String): Element? {
        val heading = doc.select("h1,h2,h3,h4").firstOrNull {
            normalizeTitle(it.text()).equals(headingText, ignoreCase = true)
        } ?: return null
        val ancestors = listOf(heading) + heading.parents()
        return ancestors.firstOrNull { it.hasClass("bixbox") }
            ?: ancestors.firstOrNull {
                it.select("article.bs,article,.bs,.bsx,.item,.swiper-slide,.serieslist li,.ongoingseries li").isNotEmpty()
            }
            ?: heading.parent()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // Use the sections actually rendered by Donghive. The former
        // "popularslider"/"normal" selectors do not exist on the live theme,
        // so CloudStream received empty rows and therefore no poster cards.
        val url = if (request.data == "catalogue") {
            "$mainUrl/anime/?status=&type=&order=update" + if (page > 1) "&page=$page" else ""
        } else if (page > 1) "$mainUrl/page/$page/" else "$mainUrl/"
        val doc = app.get(url, headers = headers, timeout = 15).document
        val items = when (request.data) {
            "featured" -> {
                val hero = doc.selectFirst(".postbody .swiper-container") ?: doc.selectFirst(".swiper-container")
                hero?.let { parseItems(it, ".swiper-slide", url, episodesOnly = false) }.orEmpty()
            }
            "popular" -> sectionForHeading(doc, "Popular Today")?.let {
                parseItems(it, ".listupd,.stylefiv,.swiper-wrapper", url, episodesOnly = true)
            }.orEmpty()
            "latest" -> sectionForHeading(doc, "Latest Release")?.let {
                parseItems(it, ".listupd,.stylefiv,.swiper-wrapper", url, episodesOnly = true)
            }.orEmpty()
            "recommendation" -> sectionForHeading(doc, "Recommendation")?.let {
                parseItems(it, ".listupd,.stylefiv,.swiper-wrapper", url, episodesOnly = false)
            }.orEmpty()
            "new" -> sectionForHeading(doc, "Donghua Baru")?.let {
                parseItems(it, ".ongoingseries li", url, episodesOnly = true)
            }.orEmpty()
            "trending-weekly" -> sectionForHeading(doc, "Donghua Populer")?.let {
                parseItems(it, "#wpop-items .wpop-weekly li", url, episodesOnly = false)
            }.orEmpty()
            "trending-monthly" -> sectionForHeading(doc, "Donghua Populer")?.let {
                parseItems(it, "#wpop-items .wpop-monthly li", url, episodesOnly = false)
            }.orEmpty()
            "trending-alltime" -> sectionForHeading(doc, "Donghua Populer")?.let {
                parseItems(it, "#wpop-items .wpop-alltime li", url, episodesOnly = false)
            }.orEmpty()
            "catalogue" -> {
                val parsed = parseItems(doc, ".listupd article.bs,.listupd .bs,.listupd .bsx,article.bs", url, episodesOnly = false)
                if (parsed.isNotEmpty()) parsed else parseListModeItems(
                    app.get("$mainUrl/anime/list-mode/", headers = headers, timeout = 15).document,
                    "$mainUrl/anime/list-mode/"
                )
            }
            else -> emptyList()
        }
        val hasNext = request.data == "catalogue" && (
            doc.selectFirst("a.next,a[rel=next],.pagination a.next") != null ||
                doc.select("a[href*='/page/']").any { it.text().trim().equals("Next", true) }
        )
        return newHomePageResponse(request.name, items, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val url = mainUrl + "/?s=" + URLEncoder.encode(query.trim(), "UTF-8")
        val doc = app.get(url, headers = headers, timeout = 15).document
        return parseItems(doc, ".listupd article.bs", url, episodesOnly = false)
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun seriesUrlFromEpisode(url: String): String? {
        val slug = runCatching { URI(url).path.orEmpty().trimEnd('/').substringAfterLast('/') }.getOrDefault("")
        val seriesSlug = Regex("-episode-\\d+.*$", RegexOption.IGNORE_CASE).replace(slug, "")
        if (seriesSlug == slug || seriesSlug.isBlank()) return null
        return "$mainUrl/$seriesSlug/"
    }

    private suspend fun resolveSeriesUrl(url: String): String {
        if (!url.contains("-episode-", true)) return url
        val breadcrumb = com.crazyslasher.common.cancellableRunCatching {
            app.get(url, headers = headers, timeout = 15).document.select(".ts-breadcrumb a[itemprop=item],.breadcrumb a")
                .map { it.attr("href") }
                .firstOrNull { it.isNotBlank() && it != "$mainUrl/" && it != url }
        }.getOrNull()
        return abs(breadcrumb.orEmpty(), url) ?: seriesUrlFromEpisode(url) ?: url
    }

    private suspend fun categoryId(slug: String): Int? {
        val url = mainUrl + "/wp-json/wp/v2/categories?slug=" +
            URLEncoder.encode(slug, "UTF-8") + "&per_page=1&_fields=id"
        val body = com.crazyslasher.common.cancellableRunCatching { app.get(url, headers = headers, timeout = 15).text }.getOrNull() ?: return null
        val array = runCatching { JSONArray(body) }.getOrNull() ?: return null
        return array.optJSONObject(0)?.optInt("id")?.takeIf { it > 0 }
    }

    private suspend fun episodePosts(category: Int, poster: String?): List<Episode> {
        val result = linkedMapOf<String, Episode>()
        for (page in 1..20) {
            val url = mainUrl + "/wp-json/wp/v2/posts?categories=" + category +
                "&per_page=100&page=" + page + "&_fields=id,title,link"
            val body = com.crazyslasher.common.cancellableRunCatching { app.get(url, headers = headers, timeout = 15).text }.getOrNull() ?: break
            val posts = runCatching { JSONArray(body) }.getOrNull() ?: break
            if (posts.length() == 0) break
            for (i in 0 until posts.length()) {
                val post = posts.optJSONObject(i) ?: continue
                val title = post.optJSONObject("title")?.optString("rendered").orEmpty()
                val link = post.optString("link").takeIf { it.startsWith("http") } ?: continue
                val number = episodeNumber(title + " " + link)
                val clean = Jsoup.parse(title).text().trim()
                if (clean.isBlank()) continue
                result.putIfAbsent(link, newEpisode(link) {
                    name = clean
                    episode = number
                    posterUrl = poster
                })
            }
            if (posts.length() < 100) break
        }
        return result.values.sortedWith(compareBy<Episode> { it.episode ?: Int.MAX_VALUE }.thenBy { it.name ?: "" })
    }

    override suspend fun load(url: String): LoadResponse? {
        val page = abs(url) ?: return null
        val seriesUrl = resolveSeriesUrl(page)
        val doc = com.crazyslasher.common.cancellableRunCatching { app.get(seriesUrl, headers = headers, timeout = 15).document }.getOrNull() ?: return null
        val title = doc.selectFirst("h1.entry-title")?.text()?.trim()
            ?: doc.selectFirst(".infolimit h2")?.text()?.trim()
            ?: return null
        val poster = doc.selectFirst(".single-info .thumb,.thumb,.poster")?.poster(seriesUrl)
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")?.let { abs(it, seriesUrl) }
        val plot = doc.select(".desc p,.entry-content p").text().trim().ifBlank { null }
        val tags = doc.select(".genxed a").map { it.text().trim() }.filter { it.isNotBlank() }
        val slug = runCatching { URI(seriesUrl).path.orEmpty().trimEnd('/').substringAfterLast('/') }.getOrDefault("")
        val catId = categoryId(slug)
        var episodes = if (catId != null) episodePosts(catId, abs(poster.orEmpty(), seriesUrl)) else emptyList()

        if (episodes.isEmpty()) {
            val fromDom = doc.select(".eplister ul li a,.episodelist a,.episode-list a").mapNotNull { a ->
                val href = abs(a.attr("href"), seriesUrl) ?: return@mapNotNull null
                val label = a.selectFirst(".epl-title")?.text()?.trim().orEmpty().ifBlank { a.text().trim() }
                val number = episodeNumber(label + " " + href)
                newEpisode(href) {
                    name = label
                    episode = number
                    posterUrl = abs(poster.orEmpty(), seriesUrl)
                }
            }
            episodes = fromDom.distinctBy { it.data }.sortedBy { it.episode ?: Int.MAX_VALUE }
        }

        val pageTitle = doc.selectFirst("h1.entry-title")?.text().orEmpty()
        val currentNumber = episodeNumber(pageTitle + " " + page)
        if (episodes.isEmpty() && currentNumber != null) {
            episodes = listOf(newEpisode(page) {
                name = "Episode " + currentNumber
                episode = currentNumber
                posterUrl = abs(poster.orEmpty(), seriesUrl)
            })
        }

        val isMovie = page.contains("/movie/", true) || Regex("(?i)\\bmovie\\b").containsMatchIn(title)
        if (isMovie && episodes.isEmpty()) {
            return newMovieLoadResponse(title, page, TvType.AnimeMovie, page) {
                posterUrl = abs(poster.orEmpty(), seriesUrl)
                this.plot = plot
                this.tags = tags
            }
        }
        return newTvSeriesLoadResponse(title, seriesUrl, TvType.Anime, episodes) {
            posterUrl = abs(poster.orEmpty(), seriesUrl)
            this.plot = plot
            this.tags = tags
        }
    }

    private fun urlsFrom(raw: String, base: String): Set<String> {
        val result = linkedSetOf<String>()
        val cleaned = raw.replace("\\/", "/").replace("&amp;", "&")
        abs(cleaned, base)?.let { result.add(it) }
        val decoded = runCatching { String(Base64.decode(cleaned, Base64.DEFAULT)) }
            .getOrDefault("")
        if (decoded.isNotBlank()) {
            val parsed = Jsoup.parse(decoded, base)
            parsed.select("iframe[src],embed[src],video[src],source[src]").forEach { element ->
                abs(element.attr("src"), base)?.let { result.add(it) }
            }
            Regex("""https?://[^\s"'<>]+""").findAll(decoded).forEach { match ->
                abs(match.value.trimEnd(')', ',', ';'), base)?.let { result.add(it) }
            }
        }
        Regex("""https?://[^\s"'<>]+""").findAll(cleaned).forEach { match ->
            abs(match.value.trimEnd(')', ',', ';'), base)?.let { result.add(it) }
        }
        return result
    }


    private suspend fun extractDTube(
        url: String,
        siteLabel: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val videoId = Regex("""[?&]v=([\w-]+)""").find(url)?.groupValues?.getOrNull(1) ?: return false
        val userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        val storedId = com.crazyslasher.common.cancellableRunCatching {
            val body = app.get(
                "https://api.d.tube/videos/$videoId",
                referer = "https://play.d.tube/",
                headers = mapOf("User-Agent" to userAgent),
                timeout = 15
            ).text
            JSONObject(body).optString("id").ifBlank { videoId }
        }.getOrDefault(videoId)
        val playbackHeaders = mapOf(
            "User-Agent" to userAgent,
            "Origin" to "https://play.d.tube",
            "Referer" to "https://play.d.tube/"
        )
        for (deliveryHost in listOf("https://nas1.d.tube", "https://nas2.d.tube")) {
            val master = "$deliveryHost/videos/$storedId/master.m3u8"
            val links = runCatching {
                M3u8Helper.generateM3u8(
                    source = "DTube",
                    streamUrl = master,
                    referer = "https://play.d.tube/",
                    headers = playbackHeaders
                )
            }.getOrDefault(emptyList())
            if (links.isNotEmpty()) {
                for (link in links) {
                    val displayLabel = if (siteLabel.equals("DTube", ignoreCase = true) ||
                        siteLabel.equals("Dtube", ignoreCase = true)
                    ) siteLabel else "$siteLabel · DTube"
                    callback(newExtractorLink(name, displayLabel, link.url, link.type) {
                        referer = "https://play.d.tube/"
                        headers = playbackHeaders
                        quality = link.quality
                    })
                }
                return true
            }
        }
        val fallbackMaster = "https://nas1.d.tube/videos/$storedId/master.m3u8"
        callback(newExtractorLink(name, siteLabel, fallbackMaster, ExtractorLinkType.M3U8) {
            referer = "https://play.d.tube/"
            headers = playbackHeaders
        })
        return true
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val page = abs(data) ?: return false
        val doc = app.get(page, headers = headers, timeout = 15).document
        com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(doc.html(), page, subtitleCallback)

val privateIdResolved = com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(doc.html(), page, subtitleCallback, callback)

com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(doc.html(), page, subtitleCallback, callback)
        val candidates = linkedSetOf<String>()
        val candidateLabels = linkedMapOf<String, String>()

        doc.select("#pembed iframe[src],iframe[src],iframe[data-src],video[src],source[src],embed[src]").forEach { node ->
            val raw = node.attr("src").ifBlank { node.attr("data-src") }
            abs(raw, page)?.let { candidates.add(it) }
        }

        doc.select("select.mirror option,select option").forEach { option ->
            val value = option.attr("value").trim()
            if (value.length < 10) return@forEach
            val siteLabel = option.text().trim()
            for (candidate in urlsFrom(value, page)) {
                candidates.add(candidate)
                if (siteLabel.isNotBlank()) candidateLabels.putIfAbsent(candidate, siteLabel)
            }
        }

        doc.select("[data-em],[data-embed],[data-url],[data-link],[data-iframe],[data-player],[data-server],a[href],button[onclick]").forEach { node ->
            val context = (listOf(node) + node.parents()).any { parent ->
                Regex("(?i)(player|server|mirror|embed)").containsMatchIn(parent.id() + " " + parent.className())
            }
            if (!context) return@forEach
            for (key in listOf("data-em", "data-embed", "data-url", "data-link", "data-iframe", "data-player", "data-server", "href", "onclick")) {
                if (node.hasAttr(key)) candidates.addAll(urlsFrom(node.attr(key), page))
            }
        }

        doc.select("script").forEach { script ->
            val body = script.data().ifBlank { script.html() }.replace("\\/", "/")
            if (Regex("(?i)(dailymotion|rumble|ok\\.ru|odnoklassniki|odysee|player|mirror|server)").containsMatchIn(body)) {
                candidates.addAll(urlsFrom(body, page))
            }
        }

        var found = false
        val extractorCandidates = mutableListOf<Pair<String, String?>>()
        for (candidate in candidates) {
            if (candidate == page || candidate.contains("donghive.vip/") ||
                candidate.contains("google-analytics", true) || candidate.contains("googletag", true)) continue
            val candidateUri = runCatching { URI(candidate) }.getOrNull() ?: continue
            val host = candidateUri.host.orEmpty().lowercase()
            val path = candidateUri.path.orEmpty()
            val isOkRu = host == "ok.ru" || host.endsWith(".ok.ru") ||
                host == "odnoklassniki.ru" || host.endsWith(".odnoklassniki.ru")
            if (isOkRu && !Regex("""^/video(?:embed)?/[0-9]+/?$""").matches(path)) continue
            if ((host == "odysee.com" || host == "www.odysee.com") &&
                !path.contains("/embed/") && !Regex("""/@[^/]+/[^/]+""").containsMatchIn(path)) continue
            if (host == "morencius.com" && !path.startsWith("/embed/")) continue
            if (host.endsWith("okcdn.ru") && !path.endsWith(".m3u8", true) && !path.endsWith(".mp4", true)) continue
            try {
                val type = when {
                    Regex("""\.m3u8(?:$|[?#])""", RegexOption.IGNORE_CASE).containsMatchIn(candidate) -> ExtractorLinkType.M3U8
                    Regex("""\.(?:pmp4|mp4|mkv|webm)(?:$|[?#])""", RegexOption.IGNORE_CASE).containsMatchIn(candidate) -> ExtractorLinkType.VIDEO
                    else -> null
                }
                val siteLabel = candidateLabels[candidate]
                if (host == "play.d.tube") {
                    found = extractDTube(candidate, siteLabel ?: "DTube", callback) || found
                } else if (type != null) {
                    val displayLabel = siteLabel?.let { "$it · $host" } ?: name
                    callback(newExtractorLink(name, displayLabel, candidate, type) { referer = page })
                    found = true
                } else {
                    extractorCandidates.add(candidate to siteLabel)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) { }
        }

        // Extract independent embed hosts concurrently (bounded to four at once).
        // Results are emitted in page order after resolution so CloudStream callbacks
        // remain serialized and no provider/player is dropped for speed.
        val resolved = coroutineScope {
            val semaphore = kotlinx.coroutines.sync.Semaphore(4)
            val tasks = extractorCandidates.map { (candidate, siteLabel) ->
                async {
                    semaphore.acquire()
                    try {
                        val links = mutableListOf<ExtractorLink>()
                        val subtitles = mutableListOf<SubtitleFile>()
                        val candidateHost = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
                        val emitted = if (candidateHost == "odysee.com" || candidateHost == "www.odysee.com" ||
                            candidateHost == "lbry.tv" || candidateHost == "www.lbry.tv") {
                            // MegaPlayer's Odysee option is a signed embed, not a
                            // normal CloudStream-recognised extractor URL. Resolve it
                            // with the same SDK/CDN path used by DonghuaWorld and keep
                            // the signature query intact.
                            com.crazyslasher.common.cancellableRunCatching {
                                com.crazyslasher.common.OdyseeExtractor(
                                    if (candidateHost.contains("lbry.tv")) "https://lbry.tv" else "https://odysee.com"
                                ).getUrl(candidate, page, { subtitles.add(it) }) { links.add(it) }
                            }
                            links.isNotEmpty()
                        } else {
                            com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorWithEmission(
                                url = candidate,
                                referer = page,
                                subtitleCallback = { subtitles.add(it) },
                                callback = { links.add(it) }
                            )
                        }
                        val labeledLinks = links.map { link ->
                            val displayLabel = if (siteLabel.isNullOrBlank()) null
                                else if (siteLabel.equals(link.name, ignoreCase = true)) siteLabel
                                else siteLabel + " · " + link.name
                            if (displayLabel.isNullOrBlank()) link else newExtractorLink(name, displayLabel, link.url, link.type) {
                                referer = link.referer
                                headers = link.headers
                                quality = link.quality
                            }
                        }
                        Triple(emitted, labeledLinks, subtitles)
                    } finally {
                        semaphore.release()
                    }
                }
            }
            tasks.awaitAll()
        }
        for ((emitted, links, subtitles) in resolved) {
            subtitles.forEach(subtitleCallback)
            links.forEach(callback)
            found = emitted || found
        }
        return found || privateIdResolved
    }
}
