package com.crazyslasher.xiaobhai

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

class XiaoBhaiProvider : MainAPI() {
    override var mainUrl = "https://xiaobhaidonghua.com"
    override var name = "XiaoBhai Donghua"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie, TvType.Movie)

    override val mainPage = listOf(
        MainPageData("Arriving Today", "arriving-today", false),
        MainPageData("Latest Donghua", "latest", false),
        MainPageData("Popular Today", "popular", false),
        MainPageData("Latest Release", "latest-release", false),
        MainPageData("Recommendation", "recommendation", false),
        MainPageData("Ongoing Series", "ongoing", false),
        MainPageData("New Movie", "new-movie", false),
        MainPageData("New Series", "new-series", false),
        MainPageData("Popular Series Weekly", "trending-weekly", false),
        MainPageData("Popular Series Monthly", "trending-monthly", false),
        MainPageData("Popular Series All-Time", "trending-alltime", false),
        MainPageData("Popular Catalogue", "anime/?order=popular&status=&type=", false),
        MainPageData("New Series Catalogue", "anime/?order=added&status=&type=", false),
        MainPageData("Movies Catalogue", "anime/?order=added&status=&type=movie", false)
    )

    private fun absoluteUrl(raw: String, base: String = mainUrl): String? {
        val value = raw.trim().replace("&amp;", "&")
        if (value.isBlank() || value.startsWith("javascript:", true) ||
            value.startsWith("data:", true) || value.startsWith("#")) return null
        return runCatching { URI(base).resolve(value).toString() }.getOrNull()
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    private fun cleanTitle(value: String): String =
        value.replace(Regex("(?i)\\btext\\s*mode\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .replace(Regex("(?i)\\s*[-|]\\s*Xiao\\s*Bhai\\s*Donghua.*$"), "")
            .trim()

    private fun normalize(value: String): String =
        cleanTitle(value).lowercase()
            .replace("’", "").replace("'", "")
            .replace(Regex("[^a-z0-9]+"), " ").trim()
            .replace(Regex("\\s+"), " ")

    private fun episodeNumber(value: String): Int? {
        val number = Regex("""(?i)\bepisode\s*#?\s*0*(\d{1,4})\b""")
            .find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("""(?i)\beps?\.?\s*#?\s*0*(\d{1,4})\b""")
                .find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Regex("""(?i)-episode-(0*\d{1,4})(?:-|/|$)""")
                .find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return number?.takeIf { it in 1..5000 }
    }

    private fun isEpisodeUrl(url: String): Boolean {
        val path = runCatching { URI(url).path.orEmpty().lowercase() }.getOrDefault("")
        return path.contains("episode") && !path.startsWith("/anime/")
    }

    private fun Element.posterUrl(base: String): String? {
        val image = select("img, picture source").firstOrNull { img ->
            val description = listOf("alt", "title", "class", "id")
                .joinToString(" ") { img.attr(it) }.lowercase()
            !listOf("community", "placeholder", "blank", "no-image", "text-only", "avatar")
                .any { description.contains(it) } &&
                listOf("data-src", "data-lazy-src", "data-original", "data-thumb",
                    "data-srcset", "data-lazy-srcset", "srcset", "src")
                    .any { key -> img.attr(key).isNotBlank() }
        } ?: return null
        val keys = listOf("data-src", "data-lazy-src", "data-original", "data-thumb",
            "data-srcset", "data-lazy-srcset", "srcset", "src")
        val raw = keys.firstNotNullOfOrNull { key ->
            image.attr(key).trim().takeIf { it.isNotBlank() }?.substringBefore(",")
                ?.substringBefore(" ")?.takeIf {
                    !it.startsWith("data:") && !it.contains("placeholder", true) &&
                        !it.contains("blank", true) && !it.contains("no-image", true)
                }
        } ?: return null
        val resolved = absoluteUrl(raw, base) ?: return null
        val path = runCatching { URI(resolved).path.orEmpty().lowercase() }.getOrDefault("")
        return resolved.takeIf {
            !path.endsWith(".svg") && !path.contains("spacer") && !path.contains("blank")
        }
    }

    private fun cardTitle(anchor: Element, card: Element): String =
        cleanTitle(
            card.selectFirst("h2, h3, h4, .post-title, .entry-title, .tt")?.text().orEmpty()
                .ifBlank { anchor.attr("title") }
                .ifBlank { anchor.selectFirst("img")?.let { it.attr("alt").ifBlank { it.attr("title") } }.orEmpty() }
                .ifBlank { anchor.text() }
        )

    private fun seriesTitleFromEpisode(title: String): String =
        cleanTitle(title.replace(
            Regex("""(?i)\s*(?:episode|eps?\.?|ep\.?)\s*#?\s*\d+.*$"""), ""
        )).ifBlank { cleanTitle(title) }

    private fun isGenericEpisodeLabel(value: String): Boolean =
        value.trim().matches(Regex("""(?i)(text\s*mode|watch\s*now|play|episode\s*\d*|sub|english\s*subtitles?)"""))

    private fun seriesTitleFromEpisodeUrl(url: String): String {
        val slug = runCatching { URI(url).path.orEmpty().substringAfterLast('/') }
            .getOrDefault("")
            .replace(Regex("""(?i)(?:[-_](?:episode|ep|eps?)[-_]?\d+.*)$"""), "")
            .replace(Regex("""(?i)[-_](?:english[-_]?)?subtitles?.*$"""), "")
            .replace(Regex("""[-_]+"""), " ")
            .trim()
        return cleanTitle(slug.split(" ").joinToString(" ") { word ->
            word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        })
    }

    private fun parseCards(doc: Element, base: String): List<SearchResponse> {
        val results = linkedMapOf<String, SearchResponse>()
        for (anchor in doc.select("a[href]")) {
            val url = absoluteUrl(anchor.attr("href"), base) ?: continue
            val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
            if (!path.contains("/anime/") || path.trimEnd('/') == "/anime") continue
            val card = anchor.parents().firstOrNull {
                it.select("img").isNotEmpty() && it.select("a[href]").size <= 3 && it.text().length in 2..900
            } ?: anchor.parent() ?: anchor
            val title = cardTitle(anchor, card)
            if (title.isBlank() || title.length > 180) continue
            val key = normalize(title)
            if (key.isBlank() || results.containsKey(key)) continue
            val responseType = if (Regex("""(?i)\bmovie\b""").containsMatchIn(title) || path.contains("/movie/", true))
                TvType.AnimeMovie else TvType.Anime
            results[key] = newAnimeSearchResponse(title, url, responseType) {
                posterUrl = anchor.posterUrl(base) ?: card.posterUrl(base)
                addDubStatus(dubExist = false, subExist = true)
            }
        }
        return results.values.toList()
    }

    private fun parseLatestEpisodes(
        doc: org.jsoup.nodes.Document,
        base: String,
        headingText: String = "Latest Donghua"
    ): List<SearchResponse> {
        val heading = doc.select("h1, h2, h3, h4").firstOrNull {
            it.text().trim().equals(headingText, true)
        } ?: doc.select("h1, h2, h3, h4").firstOrNull {
            it.text().contains(headingText, true)
        }
        var section: Element? = null
        var node: Element? = heading
        repeat(7) {
            node = node?.parent()
            if (section == null && node != null) {
                val count = node!!.select("a[href]").count { anchor ->
                    absoluteUrl(anchor.attr("href"), base)?.let(::isEpisodeUrl) == true
                }
                if (count >= 5) section = node
            }
        }
        val root = section ?: doc
        val results = linkedMapOf<String, SearchResponse>()
        for (anchor in root.select("a[href]")) {
            val url = absoluteUrl(anchor.attr("href"), base) ?: continue
            if (!isEpisodeUrl(url)) continue
            val card = anchor.parents().firstOrNull {
                it.select("img").isNotEmpty() && it.select("a[href]").size <= 3 && it.text().length < 700
            } ?: anchor.parent() ?: anchor
            val rawTitle = cardTitle(anchor, card)
            val number = episodeNumber(rawTitle) ?: episodeNumber(url) ?: continue
            val imageTitle = anchor.selectFirst("img[alt]")?.attr("alt")?.trim().orEmpty()
            val cardSeriesTitle = seriesTitleFromEpisode(rawTitle)
            val title = seriesTitleFromEpisode(when {
                imageTitle.isNotBlank() && !isGenericEpisodeLabel(imageTitle) -> cleanTitle(imageTitle)
                rawTitle.isNotBlank() && !isGenericEpisodeLabel(rawTitle) &&
                    !isGenericEpisodeLabel(cardSeriesTitle) -> cardSeriesTitle
                else -> seriesTitleFromEpisodeUrl(url).ifBlank { "Episode $number" }
            })
            if (title.length > 180 || isGenericEpisodeLabel(title)) continue
            val key = "$url|$number"
            results.putIfAbsent(key, newAnimeSearchResponse(title, url, TvType.Anime) {
                posterUrl = anchor.posterUrl(base) ?: card.posterUrl(base)
                addDubStatus(dubExist = false, subExist = true)
            })
        }
        return results.values.toList()
    }

    private suspend fun recoverLatestEpisodePosters(
        doc: org.jsoup.nodes.Document,
        base: String,
        entries: List<SearchResponse>
    ): List<SearchResponse> {
        val posterBySeries = linkedMapOf<String, String>()
        for (image in doc.select("img")) {
            val poster = image.posterUrl(base) ?: continue
            val label = image.attr("alt").ifBlank { image.attr("title") }
                .ifBlank { image.parent()?.text().orEmpty() }
            val key = normalize(label)
            if (key.length >= 3) posterBySeries.putIfAbsent(key, poster)
        }
        val posterLookups = mutableListOf<SearchResponse>()
        for (entry in entries) {
            if (!entry.posterUrl.isNullOrBlank()) continue
            val key = normalize(seriesTitleFromEpisode(entry.name.orEmpty()))
            val matched = posterBySeries.entries.firstOrNull { (candidate, _) ->
                candidate == key || candidate.contains(key) || key.contains(candidate)
            }?.value
            if (!matched.isNullOrBlank()) {
                entry.posterUrl = matched
            } else if (posterLookups.size < 4) {
                posterLookups.add(entry)
            }
        }
        coroutineScope {
            posterLookups.map { entry ->
                async { resolveEpisodePoster(entry.url)?.let { entry.posterUrl = it } }
            }.awaitAll()
        }
        return entries
    }

    private fun parseArrivingToday(
        doc: org.jsoup.nodes.Document,
        base: String
    ): List<SearchResponse> {
        val marker = doc.select("*").firstOrNull {
            it.ownText().contains("ARRIVING TODAY", true)
        } ?: return emptyList()
        var node: Element? = marker
        repeat(7) {
            node = node?.parent()
            val links = node?.select("a[href*='/anime/']").orEmpty()
            if (links.isNotEmpty() && links.size <= 3) {
                return parseCards(node!!, base)
            }
        }
        return emptyList()
    }

    private fun parseSeriesSection(
        doc: org.jsoup.nodes.Document,
        base: String,
        headingText: String
    ): List<SearchResponse> {
        val heading = doc.select("h1,h2,h3,h4").firstOrNull {
            it.text().trim().equals(headingText, true)
        } ?: return emptyList()
        var section: Element? = null
        var node: Element? = heading
        repeat(7) {
            node = node?.parent()
            if (section == null && node != null &&
                node!!.select("a[href*='/anime/']").size >= 2
            ) section = node
        }
        return parseCards(section ?: return emptyList(), base)
    }

    private fun parseSeriesRanking(
        doc: org.jsoup.nodes.Document,
        base: String,
        range: String
    ): List<SearchResponse> {
        val section = doc.selectFirst("#wpop-items .wpop-$range") ?: return emptyList()
        return parseCards(section, base)
    }

    private fun posterFromSeriesPage(doc: org.jsoup.nodes.Document, base: String): String? {
        val raw = doc.selectFirst(
            "meta[property=og:image], meta[name=twitter:image], link[rel=image_src]"
        )?.let { it.attr("content").ifBlank { it.attr("href") } }
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst(
                ".bigcover img, .thumb img, .poster img, .anime-poster img, " +
                    ".wp-post-image, .cover img, .anime-thumb img, article img, picture source"
            )?.let { image ->
                listOf("data-src", "data-lazy-src", "data-original", "data-thumb",
                    "data-srcset", "data-lazy-srcset", "srcset", "src")
                    .firstNotNullOfOrNull { key ->
                        image.attr(key).trim().takeIf { it.isNotBlank() }
                            ?.substringBefore(",")?.substringBefore(" ")
                    }
            }
        return raw?.let { absoluteUrl(it, base) }
            ?.takeIf { candidate ->
                val path = runCatching { URI(candidate).path.orEmpty().lowercase() }.getOrDefault("")
                !path.endsWith(".svg") && !path.contains("placeholder") &&
                    !path.contains("blank") && !path.contains("no-image")
            }
    }

    // Latest Release cards sometimes expose only a "Text Mode" link and omit
    // their thumbnail. Resolve the linked episode's series page to recover its
    // real poster, without changing the episode URL used for playback.
    private suspend fun resolveEpisodePoster(episodeUrl: String): String? = withTimeoutOrNull(8_000L) {
        val episodeDoc = app.get(episodeUrl, referer = mainUrl, timeout = 7).document
        val seriesAnchor = episodeDoc.select("a[href*='/anime/']").firstOrNull { anchor ->
            val target = absoluteUrl(anchor.attr("href"), episodeUrl) ?: return@firstOrNull false
            val path = runCatching { URI(target).path.orEmpty().trim('/') }.getOrDefault("")
            path.isNotBlank() && path != "anime"
        } ?: return@withTimeoutOrNull posterFromSeriesPage(episodeDoc, episodeUrl)

        val seriesUrl = absoluteUrl(seriesAnchor.attr("href"), episodeUrl)
            ?: return@withTimeoutOrNull posterFromSeriesPage(episodeDoc, episodeUrl)
        val seriesDoc = if (seriesUrl == episodeUrl) episodeDoc
            else app.get(seriesUrl, referer = episodeUrl, timeout = 7).document
        posterFromSeriesPage(seriesDoc, seriesUrl)
            ?: posterFromSeriesPage(episodeDoc, episodeUrl)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val data = request.data
        val homeRows = setOf(
            "arriving-today", "latest", "popular", "latest-release", "recommendation", "ongoing",
            "new-movie", "new-series", "trending-weekly", "trending-monthly", "trending-alltime"
        )
        if (data in homeRows && page > 1) return newHomePageResponse(request.name, emptyList(), false)
        val pageUrl = if (data in homeRows) "$mainUrl/" else {
            val separator = if (data.contains("?")) "&" else "?"
            "$mainUrl/$data" + separator + "page=$page"
        }
        val doc = app.get(pageUrl, referer = mainUrl).document
        val results = when (data) {
            "arriving-today" -> parseArrivingToday(doc, pageUrl)
            "latest" -> parseLatestEpisodes(doc, pageUrl, "Latest Donghua")
            "popular" -> parseLatestEpisodes(doc, pageUrl, "Popular Today")
            "latest-release" -> parseLatestEpisodes(doc, pageUrl, "Latest Release")
            "recommendation" -> parseLatestEpisodes(doc, pageUrl, "Recommendation")
            "ongoing" -> parseLatestEpisodes(doc, pageUrl, "Ongoing Series")
            "new-movie" -> parseSeriesSection(doc, pageUrl, "New Movie")
            "new-series" -> parseSeriesSection(doc, pageUrl, "New Series")
            "trending-weekly" -> parseSeriesRanking(doc, pageUrl, "weekly")
            "trending-monthly" -> parseSeriesRanking(doc, pageUrl, "monthly")
            "trending-alltime" -> parseSeriesRanking(doc, pageUrl, "alltime")
            else -> parseCards(doc, pageUrl)
        }
        val finalResults = if (data == "latest") {
            recoverLatestEpisodePosters(doc, pageUrl, results)
        } else results
        val hasNext = data !in homeRows &&
            doc.selectFirst("a.next, a[rel=next], .pagination a.next") != null
        return newHomePageResponse(request.name, finalResults, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val target = "$mainUrl/?s=$encoded"
        val doc = app.get(target, referer = mainUrl).document
        val cards = parseCards(doc, target)
        if (cards.isNotEmpty()) return cards

        return doc.select("a[href]").mapNotNull { anchor ->
            val url = absoluteUrl(anchor.attr("href"), target) ?: return@mapNotNull null
            if (!isEpisodeUrl(url)) return@mapNotNull null
            val title = cardTitle(anchor, anchor.parent() ?: anchor)
            if (title.isBlank()) return@mapNotNull null
            newAnimeSearchResponse(seriesTitleFromEpisode(title), url, TvType.Anime) {
                posterUrl = anchor.posterUrl(target)
                addDubStatus(dubExist = false, subExist = true)
            }
        }.distinctBy { it.url }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun parseSeriesEpisodes(
        doc: org.jsoup.nodes.Document,
        base: String,
        currentEpisodeUrl: String? = null,
        expectedSeriesTitle: String? = null
    ): List<Episode> {
        val heading = doc.select("h1, h2, h3, h4").firstOrNull {
            it.text().startsWith("Watch ", true)
        }
        var section: Element? = null
        var node: Element? = heading
        repeat(7) {
            node = node?.parent()
            if (section == null && node != null) {
                val count = node!!.select("a[href]").count { anchor ->
                    val url = absoluteUrl(anchor.attr("href"), base)
                    url != null && isEpisodeUrl(url) &&
                        (episodeNumber(anchor.attr("title") + " " + anchor.text()) != null ||
                            episodeNumber(url) != null)
                }
                if (count >= 5) section = node
            }
        }

        val root = section ?: doc
        val found = linkedMapOf<Int, Episode>()
        for (anchor in root.select("a[href]")) {
            val url = absoluteUrl(anchor.attr("href"), base) ?: continue
            if (!isEpisodeUrl(url)) continue
            val expected = normalize(expectedSeriesTitle.orEmpty())
            if (expected.isNotBlank()) {
                val candidate = normalize(seriesTitleFromEpisodeUrl(url))
                if (candidate.isNotBlank() && candidate != expected &&
                    !candidate.contains(expected) && !expected.contains(candidate)
                ) continue
            }
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
            val number = episodeNumber(label) ?: episodeNumber(url) ?: continue
            if (number !in 1..5000) continue
            found.putIfAbsent(number, newEpisode(url) {
                name = "Episode $number"
                episode = number
                season = 1
            })
        }

        if (currentEpisodeUrl != null && found.values.none { it.data == currentEpisodeUrl }) {
            val currentDocTitle = doc.selectFirst("h1")?.text().orEmpty()
            val number = episodeNumber(currentDocTitle) ?: episodeNumber(currentEpisodeUrl)
            if (number != null) {
                found[number] = newEpisode(currentEpisodeUrl) {
                    name = "Episode $number"
                    episode = number
                    season = 1
                }
            }
        }
        return found.values.sortedBy { it.episode ?: Int.MAX_VALUE }
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = absoluteUrl(url) ?: return null
        val doc = app.get(pageUrl, referer = mainUrl).document
        val pageTitle = cleanTitle(
            doc.selectFirst("h1.entry-title, h1.post-title, h1")?.text().orEmpty()
                .ifBlank { doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty() }
        )
        if (pageTitle.isBlank()) return null

        val isEpisode = isEpisodeUrl(pageUrl) || episodeNumber(pageTitle) != null
        val seriesAnchor = doc.select("a[href*='/anime/']").firstOrNull { anchor ->
            val target = absoluteUrl(anchor.attr("href"), pageUrl) ?: return@firstOrNull false
            runCatching { URI(target).path.orEmpty().trim('/') }.getOrDefault("").let {
                it.isNotBlank() && it != "anime"
            } && anchor.text().trim().length > 2
        }
        val seriesUrl = if (isEpisode) {
            seriesAnchor?.attr("href")?.let { absoluteUrl(it, pageUrl) } ?: pageUrl
        } else pageUrl
        val seriesDoc = if (isEpisode && seriesUrl != pageUrl) {
            com.crazyslasher.common.cancellableRunCatching { app.get(seriesUrl, referer = pageUrl).document }.getOrNull() ?: doc
        } else doc
        val seriesTitle = cleanTitle(
            seriesDoc.selectFirst("h1.entry-title, h1.post-title, h1")?.text().orEmpty()
                .ifBlank { seriesAnchor?.text().orEmpty() }
                .ifBlank { seriesTitleFromEpisode(pageTitle) }
        )
        // Some XiaoBhai series archives lag behind the newest episode page.
        // Merge the scoped archive and current episode page so the full list stays
        // current; slug matching prevents recommendations from other series leaking in.
        val archiveEpisodes = parseSeriesEpisodes(
            seriesDoc, seriesUrl, if (isEpisode) pageUrl else null, seriesTitle
        )
        val currentPageEpisodes = if (isEpisode) {
            parseSeriesEpisodes(doc, pageUrl, pageUrl, seriesTitle)
        } else emptyList()
        val episodes = (archiveEpisodes + currentPageEpisodes)
            .distinctBy { it.data }
            .sortedBy { it.episode ?: Int.MAX_VALUE }
        val poster = seriesDoc.selectFirst("meta[property=og:image]")?.attr("content")
            ?.let { absoluteUrl(it, seriesUrl) }
            ?: seriesDoc.selectFirst(".bigcover img, .thumb img, .poster img, article img")?.let {
                absoluteUrl(it.attr("data-src").ifBlank { it.attr("src") }, seriesUrl)
            }
        val plot = seriesDoc.selectFirst(".entry-content, .synopsis, .description, .desc")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: seriesDoc.selectFirst("meta[name=description]")?.attr("content")
        val pageText = seriesDoc.body().text()
        val year = Regex("""(?i)\bReleased:\s*(?:[A-Za-z]+\s+\d{1,2},\s*)?(\d{4})\b""")
            .find(pageText)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val genres = seriesDoc.select("a[href*='/genre/'], a[href*='/genres/']")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct()
        val status = if (pageText.contains("Status: Ongoing", true)) ShowStatus.Ongoing
            else if (pageText.contains("Status: Completed", true)) ShowStatus.Completed else null

        return newAnimeLoadResponse(seriesTitle, seriesUrl, TvType.Anime) {
            posterUrl = poster
            this.plot = plot
            this.year = year
            tags = genres
            showStatus = status
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    private fun decodeBase64(value: String): String? {
        val compact = value.trim().replace('-', '+').replace('_', '/')
        if (compact.length < 16 || !compact.matches(Regex("[A-Za-z0-9+/=]+"))) return null
        return runCatching {
            String(Base64.decode(compact, Base64.DEFAULT), Charsets.UTF_8)
                .takeIf { it.isNotBlank() && it != value }
        }.getOrNull()
    }

    private fun extractFrameUrls(raw: String, base: String): List<String> {
        val html = decodeBase64(raw) ?: raw
        val doc = Jsoup.parse(html, base)
        val urls = linkedSetOf<String>()
        doc.select("iframe[src], iframe[data-src], iframe[data-lazy-src], video[src], video source[src], source[src], embed[src]")
            .forEach { element ->
                val value = element.attr("src").ifBlank { element.attr("data-src") }
                    .ifBlank { element.attr("data-lazy-src") }
                absoluteUrl(value, base)?.let { urls.add(it) }
            }
        val normalized = html.replace("\\/", "/").replace("\\u002F", "/")
        Regex("""(?i)(?:https?:)?//[^\s"'<>]+""").findAll(normalized).forEach { match ->
            absoluteUrl(match.value.trimEnd(')', ';', ','), base)?.let { urls.add(it) }
        }
        if (raw.startsWith("http://", true) || raw.startsWith("https://", true) || raw.startsWith("//")) {
            absoluteUrl(raw, base)?.let { urls.add(it) }
        }
        return urls.filterNot { candidate ->
            val host = runCatching { URI(candidate).host.orEmpty().lowercase() }.getOrDefault("")
            listOf("doubleclick", "googlesyndication", "google-analytics", "facebook", "gravatar")
                .any { host.contains(it) }
        }
    }

    private fun isEnglishOrMulti(label: String): Boolean {
        val value = label.lowercase()
        return value.contains("english") || (value.contains("eng") && value.contains("sub")) ||
            value.contains("multi sub") || value.contains("multi-sub") || value.contains("multi-subtitle")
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
        val pageUrl = absoluteUrl(data) ?: return false
        val doc = app.get(pageUrl, referer = mainUrl, timeout = 10).document
        com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(doc.html(), pageUrl, subtitleCallback)

val privateIdResolved = com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(doc.html(), pageUrl, subtitleCallback, callback)
        val candidates = linkedSetOf<String>()
        var hasLanguageControls = false

        val controls = doc.select(
            "select option, .player-tabs a, .player-tabs button, .player-options a, .player-options button, " +
                ".server-tabs a, .server-tabs button, [role=tab], button, a[onclick]"
        )
        hasLanguageControls = controls.any { control ->
            val label = control.text().ifBlank {
                control.attr("title").ifBlank {
                    control.attr("aria-label").ifBlank {
                        control.attr("data-language").ifBlank { control.attr("data-lang") }
                    }
                }
            }.trim()
            label.contains("english", true) || label.contains("indo", true) ||
                label.contains("multi", true) || label.contains("sub", true)
        }
        for (control in controls) {
            val label = control.text().ifBlank {
                control.attr("title").ifBlank {
                    control.attr("aria-label").ifBlank {
                        control.attr("data-language").ifBlank { control.attr("data-lang") }
                    }
                }
            }.trim()
            // Only filter controls that explicitly represent a language choice.
            // Generic player/server tabs (including Dailymotion/Rumble selectors) must
            // remain eligible even when the page also has English/Indonesian language tabs.
            val controlMetadata = (
                control.classNames().joinToString(" ") + " " +
                    control.id() + " " +
                    control.attr("data-language") + " " +
                    control.attr("data-lang") + " " +
                    label
                ).lowercase()
            val explicitLanguageChoice =
                control.hasAttr("data-language") || control.hasAttr("data-lang") ||
                    controlMetadata.contains("language") ||
                    controlMetadata.contains("lang-option") ||
                    controlMetadata.contains("subtitle") ||
                    controlMetadata.contains("english") ||
                    controlMetadata.contains("indo") ||
                    controlMetadata.contains("bahasa") ||
                    controlMetadata.contains("multi sub")
            if (hasLanguageControls && explicitLanguageChoice && !isEnglishOrMulti(label)) continue

            val payloads = (listOf(
                "value", "data-src", "data-url", "data-embed", "data-player", "data-content",
                "data-id", "data-target", "data-bs-target", "aria-controls", "href", "onclick"
            ) + control.attributes().map { it.key }.filter { it.startsWith("data-") })
                .distinct().map { control.attr(it).trim() }.filter { it.isNotBlank() }
            payloads.forEach { payload ->
                extractFrameUrls(payload, pageUrl).forEach { candidates.add(it) }
                val panelId = payload.trim().removePrefix("#").removePrefix(".")
                if (panelId.matches(Regex("[A-Za-z0-9_-]{2,80}"))) {
                    doc.getElementById(panelId)?.select(
                        "iframe[src], iframe[data-src], iframe[data-lazy-src], video[src], video source[src], source[src]"
                    )?.forEach { frame ->
                        val frameUrl = frame.attr("src").ifBlank { frame.attr("data-src") }
                            .ifBlank { frame.attr("data-lazy-src") }
                        absoluteUrl(frameUrl, pageUrl)?.let { candidates.add(it) }
                    }
                }
            }
        }

        if (hasLanguageControls && candidates.isEmpty()) {
            doc.select(
                "[id*=english i], [class*=english i], [id*=multi i], [class*=multi i], " +
                    "[id*=player i], [class*=player i]"
            ).forEach { panel ->
                panel.select("iframe[src], iframe[data-src], iframe[data-lazy-src], video[src], video source[src], source[src]")
                    .forEach { frame ->
                        val raw = frame.attr("src").ifBlank { frame.attr("data-src") }
                            .ifBlank { frame.attr("data-lazy-src") }
                        absoluteUrl(raw, pageUrl)?.let { candidates.add(it) }
                    }
            }
            if (candidates.isEmpty()) {
                extractFrameUrls(doc.html(), pageUrl).forEach { candidates.add(it) }
            }
        }

        if (!hasLanguageControls) {
            doc.select(
                "#player iframe[src], #player iframe[data-src], .player iframe[src], .player iframe[data-src], " +
                    ".post-body iframe[src], .post-body iframe[data-src], .entry-content iframe[src], " +
                    ".entry-content iframe[data-src], iframe[src], iframe[data-src], video[src], video source[src], source[src]"
            ).forEach { element ->
                val raw = element.attr("src").ifBlank { element.attr("data-src") }
                    .ifBlank { element.attr("data-lazy-src") }
                absoluteUrl(raw, pageUrl)?.let { candidates.add(it) }
            }
        }

        // Some pages expose their server tabs as JavaScript controls while the
        // actual iframe is already present in a hidden panel. Collect those real
        // embeds too, excluding panels explicitly marked as Indonesian-only.
        doc.select(
            "iframe[src], iframe[data-src], iframe[data-lazy-src], video[src], " +
                "video source[src], source[src], embed[src], embed[data-src]"
        ).forEach { frame ->
            val panelMetadata = (
                frame.id() + " " + frame.classNames().joinToString(" ") + " " +
                    frame.parent()?.id().orEmpty() + " " +
                    frame.parent()?.classNames()?.joinToString(" ").orEmpty() + " " +
                    frame.parents().take(4).joinToString(" ") { ancestor ->
                        ancestor.id() + " " + ancestor.classNames().joinToString(" ")
                    }
                ).lowercase()
            val explicitlyIndonesianOnly =
                (panelMetadata.contains("indo") || panelMetadata.contains("indonesian") ||
                    panelMetadata.contains("bahasa")) &&
                    !panelMetadata.contains("english") && !panelMetadata.contains("multi")
            if (explicitlyIndonesianOnly) return@forEach
            val raw = frame.attr("src").ifBlank { frame.attr("data-src") }
                .ifBlank { frame.attr("data-lazy-src") }
            absoluteUrl(raw, pageUrl)?.let { candidates.add(it) }
        }

        doc.select("track[src], track[data-src]").forEach { track ->
            val raw = track.attr("src").ifBlank { track.attr("data-src") }
            absoluteUrl(raw, pageUrl)?.let {
                subtitleCallback(newSubtitleFile(
                    cleanSubtitleLabel(track.attr("label").ifBlank { track.attr("srclang").ifBlank { "English" } }), it
                ))
            }
        }

        val orderedCandidates = candidates.sortedWith(compareBy<String> { candidate ->
            when {
                candidate.contains("ok.ru", true) || candidate.contains("odnoklassniki", true) ||
                    candidate.contains("rumble.com", true) || candidate.contains("bysejikuar.com", true) -> 0
                candidate.contains("dailymotion.com", true) || candidate.contains("dai.ly", true) -> 2
                else -> 1
            }
        })
        val found = com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
            orderedCandidates,
            subtitleCallback,
            callback,
            maxConcurrent = 4
        ) { candidate, subtitles, links ->
            val lower = candidate.lowercase()
            val directType = when {
                Regex("""\.m3u8(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.M3U8
                Regex("""\.(?:pmp4|mp4|mkv|webm)(?:$|[?#])""").containsMatchIn(lower) -> ExtractorLinkType.VIDEO
                else -> null
            }
            if (directType != null) {
                links(newExtractorLink(name, "XiaoBhai Donghua", candidate, directType) {
                    referer = pageUrl
                })
                true
            } else {
                com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorWithEmission(
                    candidate,
                    referer = pageUrl,
                    subtitleCallback = subtitles,
                    callback = links
                )
            }
        }

        return found || privateIdResolved
    }
}
