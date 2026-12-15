package com.crazyslasher.animecube

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URI
import java.net.URLEncoder
import okhttp3.Interceptor

/**
 * AnimeCube's catalogue and playback are powered by its Next.js RSC payload
 * and first-party sources API. Adapted with reference to the public AnimeCube CloudStream implementation
 * published by sandeep1027/cloudstream-extend-plugins; see its README for
 * attribution to the original community scraper authors.
 */
class AnimeCubeProvider : MainAPI() {
    override var mainUrl = "https://animecube.live"
    override var name = "AnimeCube"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime)
    override val mainPage = listOf(
        MainPageData("New Episodes", DATA_NEW),
        MainPageData("Top Rated", DATA_RATED),
        MainPageData("All Donghua", DATA_ALL)
    )

    private data class Card(
        val slug: String,
        val title: String,
        val cover: String?,
        val year: Int?,
        val rating: Double,
        val updatedAt: String,
        val primaryWatchEpisodeCode: String = ""
    )

    private data class EpisodeSlug(val slug: String, val season: Int, val episode: Int)

    private fun getField(obj: String, key: String): String? =
        Regex("\"" + Regex.escape(key) + "\":\"((?:\\\\.|[^\"\\\\])*)\"")
            .find(obj)?.groupValues?.getOrNull(1)

    private fun rsc(html: String): String =
        RSC_CHUNK.findAll(html).map { it.groupValues[1] }.joinToString("")
            .replace(UNICODE_ESCAPE) { m -> m.groupValues[1].toInt(16).toChar().toString() }
            .replace("\\/", "/")
            .replace("\\n", "\n")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")

    private fun parseCards(payload: String): List<Card> {
        val result = linkedMapOf<String, Card>()
        for (match in CARD.findAll(payload)) {
            val obj = match.value
            val slug = getField(obj, "slug") ?: continue
            if (slug.isBlank() || result.containsKey(slug)) continue
            if (!obj.contains("coverImage") && !obj.contains("title")) continue
            val cover = getField(obj, "coverImage")
            val year = getField(obj, "year")?.toIntOrNull()
            val rating = RATING.find(obj)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
            val updated = UPDATED.find(obj)?.groupValues?.getOrNull(1).orEmpty()
            result[slug] = Card(
                slug = slug,
                title = getField(obj, "title") ?: titleFromSlug(slug),
                cover = cover,
                year = year,
                rating = rating,
                updatedAt = updated
            )
        }
        return result.values.toList()
    }

    private fun titleFromSlug(slug: String): String =
        slug.replace('-', ' ').split(' ').joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }

    private fun cardResult(card: Card): SearchResponse =
        newAnimeSearchResponse(card.title, contentUrl(card.slug), TvType.Anime, fix = false) {
            posterUrl = card.cover
            addDubStatus(dubExist = false, subExist = true)
        }

    private suspend fun requestText(url: String, referer: String = mainUrl + "/"): String? =
        runCatching {
            app.get(
                url,
                headers = mapOf("User-Agent" to UA, "Referer" to referer)
            ).text
        }.getOrNull()

    private fun parseCardsFromHtml(html: String, pageUrl: String = mainUrl + "/"): List<Card> {
        val out = linkedMapOf<String, Card>()
        val doc = Jsoup.parse(html, pageUrl)
        val cards = doc.select("article.group.relative.min-w-0,article,.anime-card,.card")
        for (card in cards) {
            val anchor = card.selectFirst("a[href*='/watch/'],a[href*='/title/'],a[href*='/anime/']") ?: continue
            val href = anchor.attr("href")
            val watchCode = Regex("""(?i)/watch/([^/?#]+)""").find(href)?.groupValues?.getOrNull(1).orEmpty()
            val image = card.selectFirst("img")
            val coverRaw = image?.let {
                listOf("data-src", "data-lazy-src", "data-original", "src")
                    .firstNotNullOfOrNull { key -> it.attr(key).takeIf(String::isNotBlank) }
            }.orEmpty()
            val seriesCode = Regex("""(?i)/series/([A-Za-z0-9_-]+)/""").find(coverRaw)?.groupValues?.getOrNull(1)
                ?: Regex("""(?i)/title/([^/?#]+)""").find(href)?.groupValues?.getOrNull(1)
                ?: card.attr("data-anime-code").takeIf { it.isNotBlank() }
                ?: watchCode
            if (seriesCode.isBlank() || !CODE.matches(seriesCode) || out.containsKey(seriesCode)) continue
            val title = image?.attr("alt")?.takeIf { it.isNotBlank() }
                ?: card.selectFirst("h2,h3,.title,.name")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: anchor.attr("title").takeIf { it.isNotBlank() }
                ?: anchor.text().trim()
            if (title.isBlank() || title.length > 180) continue
            val cover = coverRaw.takeIf { it.startsWith("http") }
                ?: coverRaw.takeIf { it.isNotBlank() }?.let {
                    runCatching { URI(pageUrl).resolve(it).toString() }.getOrNull()
                }
            out[seriesCode] = Card(
                seriesCode, title, cover, null, 0.0, "", watchCode
            )
        }

        // Legacy layout fallback, retained for old cached pages and mirrors.
        if (out.isEmpty()) {
            for (anchor in doc.select("a[href*='/anime/']")) {
                val url = runCatching { URI(pageUrl).resolve(anchor.attr("href")).toString() }.getOrNull() ?: continue
                val slug = runCatching { URI(url).path.orEmpty().trimEnd('/').substringAfterLast('/') }.getOrDefault("")
                if (!CODE.matches(slug) || slug.equals("anime", true) || slug.contains("episode", true)) continue
                if (out.containsKey(slug)) continue
                val card = anchor.closest("article,li,.anime-card,.card,.item") ?: anchor.parent() ?: anchor
                val image = card.selectFirst("img")
                val title = card.selectFirst(".title,.name,h2,h3")?.text()?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: image?.attr("alt")?.takeIf { it.isNotBlank() }
                    ?: anchor.attr("title").takeIf { it.isNotBlank() }
                    ?: anchor.text().trim()
                if (title.isBlank() || title.length > 180) continue
                val raw = image?.let {
                    listOf("data-src", "data-lazy-src", "data-original", "src")
                        .firstNotNullOfOrNull { key -> it.attr(key).takeIf(String::isNotBlank) }
                }
                val cover = raw?.let { runCatching { URI(pageUrl).resolve(it).toString() }.getOrNull() }
                out[slug] = Card(slug, title, cover, null, 0.0, "")
            }
        }
        return out.values.toList()
    }

    private suspend fun homeCards(): List<Card> {
        val html = requestText(mainUrl + "/", mainUrl + "/").orEmpty()
        return parseCards(rsc(html)).ifEmpty { parseCardsFromHtml(html) }
    }

    private suspend fun apiCards(url: String): List<Card> {
        val body = requestText(url, mainUrl + "/") ?: return emptyList()
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val data = root.optJSONObject("data") ?: root
        val items = data.optJSONArray("items")
            ?: root.optJSONArray("items")
            ?: data.optJSONArray("results")
            ?: return emptyList()
        val result = linkedMapOf<String, Card>()
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            val slug = item.optString("animeCode").ifBlank { item.optString("id") }
            if (slug.isBlank() || slug == "null" || !CODE.matches(slug) || result.containsKey(slug)) continue
            val title = item.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: titleFromSlug(slug)
            val cover = item.optString("coverImage").takeIf { it.startsWith("http") }
            val year = item.optString("year").toIntOrNull()
            val rating = item.optDouble("rating", 0.0)
            val updated = item.optString("lastEpisodeAddedAt").ifBlank {
                item.optString("latestEpisodePublishedAt").ifBlank { item.optString("updatedAt") }
            }
            result[slug] = Card(slug, title, cover, year, rating, updated, item.optString("primaryWatchEpisodeCode"))
        }
        return result.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        // AnimeCube's November 2026 redesign replaced /anime/ pages and the
        // old RSC-only catalogue with the public /api/catalog endpoint.
        val cards = apiCards(mainUrl + "/api/catalog").ifEmpty {
            val html = requestText(mainUrl + "/catalog", mainUrl + "/") ?: return null
            parseCards(rsc(html)).ifEmpty { parseCardsFromHtml(html, mainUrl + "/catalog") }
        }
        if (cards.isEmpty()) return null
        val items = when (request.data) {
            DATA_NEW -> cards.sortedByDescending { it.updatedAt }.take(ROW_SIZE)
            DATA_RATED -> cards.sortedByDescending { it.rating }.take(ROW_SIZE)
            DATA_ALL -> cards
            else -> return null
        }.map { cardResult(it) }
        return if (items.isEmpty()) null else newHomePageResponse(request.name, items)
    }

    private var cachedSlugs: List<String>? = null
    private suspend fun siteSlugs(): List<String> {
        cachedSlugs?.let { return it }
        val slugs = apiCards(mainUrl + "/api/catalog").map { it.slug }
        if (slugs.isNotEmpty()) cachedSlugs = slugs
        return slugs
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val apiResults = apiCards(mainUrl + "/api/search?q=" + encoded)
        val results = apiResults.ifEmpty {
            val tokens = query.lowercase().replace(NON_ALNUM, " ").trim().split(' ').filter { it.isNotBlank() }
            siteSlugs().filter { slug ->
                val haystack = slug.replace('-', ' ').lowercase()
                tokens.all { haystack.contains(it) }
            }.map { slug -> Card(slug, titleFromSlug(slug), null, null, 0.0, "") }
        }
        return results.take(MAX_SEARCH).map { cardResult(it) }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun contentUrl(slug: String): String = mainUrl + "/title/" + slug

    private fun parseSlug(url: String): String? {
        val match = Regex("""(?i)/(?:title|watch|anime)/([^/?#]+)""").find(url)
        return match?.groupValues?.getOrNull(1)?.takeIf { CODE.matches(it) }
    }

    override suspend fun load(url: String): LoadResponse? {
        val code = parseSlug(url) ?: return null
        var episodeCode = code
        var contextText = requestText(mainUrl + "/api/watch/" + URLEncoder.encode(episodeCode, "UTF-8") + "/context")
        var contextRoot = contextText?.let { runCatching { JSONObject(it) }.getOrNull() }
        var contextData = contextRoot?.optJSONObject("data") ?: contextRoot
        var anime = contextData?.optJSONObject("anime")

        // /title/{animeCode} is not itself an episode context. Resolve its
        // primaryWatchEpisodeCode from the public catalogue first.
        if (anime == null) {
            val card = apiCards(mainUrl + "/api/catalog").firstOrNull { it.slug == code } ?: return null
            episodeCode = card.primaryWatchEpisodeCode.takeIf { it.isNotBlank() } ?: return null
            contextText = requestText(mainUrl + "/api/watch/" + URLEncoder.encode(episodeCode, "UTF-8") + "/context") ?: return null
            contextRoot = runCatching { JSONObject(contextText) }.getOrNull() ?: return null
            contextData = contextRoot.optJSONObject("data") ?: contextRoot
            anime = contextData?.optJSONObject("anime") ?: return null
        }
        val details = anime ?: return null
        val title = details.optString("title").ifBlank { titleFromSlug(code) }
        val seriesCode = details.optString("animeCode").ifBlank { details.optString("id") }.ifBlank { code }
        val poster = details.optString("coverImage").takeIf { it.startsWith("http") }
        val year = details.optString("year").toIntOrNull()
        val plot = details.optString("description").takeIf { it.isNotBlank() && it != "null" }
        val tags = mutableListOf<String>()
        val classification = details.optJSONObject("classification")
        listOf("genres", "tags").forEach { key ->
            val array = classification?.optJSONArray(key) ?: return@forEach
            for (i in 0 until array.length()) {
                array.optString(i).takeIf { it.isNotBlank() && it != "null" }?.let(tags::add)
            }
        }
        val episodes = mutableListOf<Episode>()
        val groups = contextData?.optJSONArray("episodeGroups") ?: JSONArray()
        for (groupIndex in 0 until groups.length()) {
            val group = groups.optJSONObject(groupIndex) ?: continue
            val list = group.optJSONArray("episodes") ?: continue
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val epCode = item.optString("episodeCode").takeIf { it.isNotBlank() && it != "null" } ?: continue
                val number = item.optString("number").toIntOrNull()
                    ?: item.optString("numberLabel").filter { it.isDigit() }.toIntOrNull()
                val epName = item.optString("title").takeIf { it.isNotBlank() && it != "null" }
                    ?: "Episode " + (number?.toString() ?: item.optString("numberLabel"))
                episodes.add(newEpisode(WATCH_PREFIX + epCode) {
                    name = epName
                    episode = number
                    season = group.optInt("seasonNumber", groupIndex + 1)
                    posterUrl = poster
                })
            }
        }
        val uniqueEpisodes = episodes.distinctBy { it.data }
            .sortedWith(compareBy<Episode> { it.episode ?: Int.MAX_VALUE }.thenBy { it.name ?: "" })
        if (uniqueEpisodes.isEmpty()) return null
        return newTvSeriesLoadResponse(title, contentUrl(seriesCode), TvType.Anime, uniqueEpisodes) {
            posterUrl = poster
            backgroundPosterUrl = poster
            this.year = year
            this.plot = plot
            this.tags = tags.distinct()
        }
    }

    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor? =
        Interceptor { chain ->
            val request = chain.request().newBuilder()
                .apply {
                    extractorLink.referer.takeIf { it.isNotBlank() }?.let { header("Referer", it) }
                    extractorLink.headers.forEach { (headerName, headerValue) -> header(headerName, headerValue) }
                }
                .build()
            chain.proceed(request)
        }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (!data.startsWith(WATCH_PREFIX)) return false
        val episodeCode = data.removePrefix(WATCH_PREFIX)
        if (!CODE.matches(episodeCode)) return false
        val episodePage = mainUrl + "/watch/" + URLEncoder.encode(episodeCode, "UTF-8")
        val html = requestText(episodePage, mainUrl + "/") ?: return false
        val doc = Jsoup.parse(html, episodePage)
        val candidates = linkedSetOf<String>()
        doc.select("iframe[src],iframe[data-src],iframe[data-lazy-src],video[src],source[src],embed[src]").forEach { node ->
            listOf("src", "data-src", "data-lazy-src").map { node.attr(it) }.filter { it.isNotBlank() }.forEach { raw ->
                runCatching { URI(episodePage).resolve(raw).toString() }.getOrNull()?.let(candidates::add)
            }
        }
        doc.select("script").forEach { script ->
            val body = script.data().ifBlank { script.html() }.replace("\\/", "/").replace("&amp;", "&")
            Regex("""https?://[^\s"'<>]+""").findAll(body).forEach { match ->
                candidates.add(match.value.trimEnd(')', ',', ';'))
            }
        }
        var found = false
        for (candidate in candidates) {
            if (candidate == episodePage || candidate.contains("animecube.live", true)) continue
            val directType = when {
                Regex("""\.m3u8(?:$|[?#])""", RegexOption.IGNORE_CASE).containsMatchIn(candidate) -> ExtractorLinkType.M3U8
                Regex("""\.(?:mp4|mkv|webm)(?:$|[?#])""", RegexOption.IGNORE_CASE).containsMatchIn(candidate) -> ExtractorLinkType.VIDEO
                else -> null
            }
            if (directType != null) {
                callback(newExtractorLink(name, "AnimeCube · Direct", candidate, directType) { referer = episodePage })
                found = true
            } else {
                found = com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorWithEmission(
                    url = candidate,
                    referer = episodePage,
                    subtitleCallback = subtitleCallback,
                    callback = callback
                ) || found
            }
        }
        // The redesigned site's source API is session-gated. Do not call the
        // retired endpoints or fabricate a player when the public watch page
        // exposes no embed. Any public embed remains discoverable above.
        return found
    }

    private suspend fun dailymotionLinks(
        privateId: String,
        quality: String?,
        embedder: String
    ): List<ExtractorLink> {
        val url = "https://geo.dailymotion.com/video/" + URLEncoder.encode(privateId, "UTF-8") +
            ".json?legacy=true&embedder=" + URLEncoder.encode(embedder, "UTF-8")
        val body = requestText(url, DM_REFERER) ?: return emptyList()
        val payload = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        if (payload.has("error") && !payload.isNull("error")) return emptyList()
        val auto = payload.optJSONObject("qualities")?.optJSONArray("auto") ?: return emptyList()
        val master = (0 until auto.length()).firstNotNullOfOrNull { i ->
            auto.optJSONObject(i)?.optString("url")?.takeIf { it.startsWith("http") }
        } ?: return emptyList()
        val headers = mapOf("User-Agent" to UA, "Referer" to DM_REFERER)
        val variants = runCatching {
            M3u8Helper.generateM3u8(
                source = name,
                streamUrl = master,
                referer = DM_REFERER,
                quality = qualityValue(quality),
                headers = headers,
                name = "Dailymotion " + quality.orEmpty()
            )
        }.getOrDefault(emptyList()).filter { it.url != master && it.quality <= MAX_HEIGHT }
        if (variants.isNotEmpty()) return variants.sortedByDescending { it.quality }
        return listOf(newExtractorLink(name, "Dailymotion " + (quality ?: "Auto"), master, ExtractorLinkType.M3U8) {
            referer = DM_REFERER
            this.headers = headers
            this.quality = qualityValue(quality)
        })
    }

    private fun sourceUrlCandidates(source: JSONObject, pageUrl: String): List<String> {
        val candidates = linkedSetOf<String>()
        val keys = source.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!Regex("(?i)(url|src|embed|iframe|link|player|server|video|file)").containsMatchIn(key)) continue
            val raw = source.optString(key).trim()
            if (raw.isBlank() || raw == "null") continue
            val normalized = raw.replace("\\/", "/").replace("&amp;", "&")
            Regex("""https?://[^\s"'<>]+""").findAll(normalized).forEach { match ->
                candidates.add(match.value.trimEnd(')', ',', ';'))
            }
            if (normalized.startsWith("/") || normalized.startsWith("//")) {
                runCatching { URI(pageUrl).resolve(normalized).toString() }
                    .getOrNull()?.let(candidates::add)
            }
        }
        return candidates.filter { candidate ->
            val uri = runCatching { URI(candidate) }.getOrNull() ?: return@filter false
            val host = uri.host.orEmpty().lowercase()
            (uri.scheme == "https" || uri.scheme == "http") &&
                host.isNotBlank() && host != URI(mainUrl).host
        }
    }

    private suspend fun genericSourceLinks(
        source: JSONObject,
        platformLabel: String,
        episodePage: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var found = false
        for (candidate in sourceUrlCandidates(source, episodePage)) {
            val type = when {
                Regex("""\.m3u8(?:$|[?#])""", RegexOption.IGNORE_CASE).containsMatchIn(candidate) -> ExtractorLinkType.M3U8
                Regex("""\.(?:mp4|mkv|webm)(?:$|[?#])""", RegexOption.IGNORE_CASE).containsMatchIn(candidate) -> ExtractorLinkType.VIDEO
                else -> null
            }
            if (type != null) {
                callback(newExtractorLink(name, platformLabel, candidate, type) { referer = episodePage })
                found = true
                continue
            }
            val resolvedLinks = mutableListOf<ExtractorLink>()
            val emitted = com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorWithEmission(
                url = candidate,
                referer = episodePage,
                subtitleCallback = subtitleCallback,
                callback = { link -> resolvedLinks.add(link) }
            )
            for (link in resolvedLinks) {
                callback(newExtractorLink(name, "$platformLabel · ${link.name}", link.url, link.type) {
                    referer = link.referer
                    headers = link.headers
                    quality = link.quality
                })
                found = true
            }
            found = emitted || found
        }
        return found
    }

    private suspend fun rumbleLinks(videoId: String, quality: String?): List<ExtractorLink> {
        val url = "https://rumble.com/embedJS/u3/?request=video&ver=2&v=" +
            URLEncoder.encode(videoId, "UTF-8")
        val body = requestText(url, RUMBLE_REFERER) ?: return emptyList()
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val ua = root.optJSONObject("ua") ?: return emptyList()
        val headers = mapOf("User-Agent" to UA_STRING, "Referer" to RUMBLE_REFERER)
        val out = mutableListOf<ExtractorLink>()
        val master = ua.optJSONObject("hls")?.optJSONObject("auto")?.optString("url")
        if (!master.isNullOrBlank() && master.startsWith("http")) {
            out += runCatching {
                M3u8Helper.generateM3u8(
                    source = name,
                    streamUrl = master,
                    referer = RUMBLE_REFERER,
                    quality = qualityValue(quality),
                    headers = headers,
                    name = "Rumble " + (quality ?: "Auto")
                )
            }.getOrDefault(emptyList())
        }
        val mp4 = ua.optJSONObject("mp4")
        if (mp4 != null) {
            val keys = mp4.keys()
            while (keys.hasNext()) {
                val label = keys.next()
                val mp4Url = mp4.optJSONObject(label)?.optString("url") ?: continue
                if (!mp4Url.startsWith("http")) continue
                out += newExtractorLink(name, "Rumble " + label, mp4Url, ExtractorLinkType.VIDEO) {
                    referer = RUMBLE_REFERER
                    this.headers = headers
                    this.quality = qualityValue(label)
                }
            }
        }
        return out
    }

    private fun qualityValue(label: String?): Int =
        label?.filter { it.isDigit() }?.toIntOrNull() ?: Qualities.Unknown.value

    private companion object {
        const val DATA_NEW = "new-episodes"
        const val DATA_RATED = "top-rated"
        const val DATA_ALL = "all-donghua"
        const val WATCH_PREFIX = "animecube-watch|"
        const val ROW_SIZE = 24
        const val MAX_SEARCH = 30
        const val MAX_HEIGHT = 1080
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
        const val UA_STRING = UA
        const val DM_REFERER = "https://geo.dailymotion.com/"
        const val RUMBLE_REFERER = "https://rumble.com/"
        val RSC_CHUNK = Regex("""self\.__next_f\.push\(\[1,"((?:\\.|[^"\\])*)"\]\)""")
        val UNICODE_ESCAPE = Regex("""\\u([0-9a-fA-F]{4})""")
        val CARD = Regex("""\{[^{}]*?"slug":"[a-z0-9\-]+"[^{}]*?\}""")
        val RATING = Regex(""""rating":\s*([0-9.]+)""")
        val UPDATED = Regex(""""(?:lastEpisodeAddedAt|latestEpisodePublishedAt|updatedAt)":"([^"]+)"""")
        val SITEMAP = Regex("""/anime/([a-z0-9\-]+)""")
        val SLUG = Regex("""[A-Za-z0-9_-]+""")
        val CODE = SLUG
        val NON_ALNUM = Regex("""[^a-z0-9]+""")
        val EPISODE_PATTERN = Regex("""(.*)-tab-(\d+)-ep-(\d+)""")
    }
}
