package com.crazyslasher.animecube

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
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
        val updatedAt: String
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
        for (anchor in doc.select("a[href*='/anime/']")) {
            val url = runCatching { URI(pageUrl).resolve(anchor.attr("href")).toString() }.getOrNull() ?: continue
            val slug = runCatching { URI(url).path.orEmpty().trimEnd('/').substringAfterLast('/') }.getOrDefault("")
            if (!SLUG.matches(slug) || slug.equals("anime", true) || slug.contains("episode", true)) continue
            if (out.containsKey(slug)) continue
            val card = anchor.closest("article,li,.anime-card,.card,.item") ?: anchor.parent() ?: anchor
            val image = card.selectFirst("img")
            val title = card.selectFirst(".title,.name,h2,h3")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: image?.attr("alt")?.takeIf { it.isNotBlank() }
                ?: anchor.attr("title").takeIf { it.isNotBlank() }
                ?: anchor.text().trim()
            if (title.isBlank() || title.length > 180) continue
            val coverRaw = image?.let {
                listOf("data-src", "data-lazy-src", "data-original", "src")
                    .firstNotNullOfOrNull { key -> it.attr(key).takeIf(String::isNotBlank) }
            }
            val cover = coverRaw?.let { runCatching { URI(pageUrl).resolve(it).toString() }.getOrNull() }
            out[slug] = Card(slug, title, cover, null, 0.0, "")
        }
        return out.values.toList()
    }

    private suspend fun homeCards(): List<Card> {
        val html = requestText(mainUrl + "/", mainUrl + "/").orEmpty()
        return parseCards(rsc(html)).ifEmpty { parseCardsFromHtml(html) }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val homepage = homeCards()
        val cards = if (request.data == DATA_ALL) {
            val bySlug = homepage.associateBy { it.slug }
            val slugs = siteSlugs()
            if (slugs.isNotEmpty()) {
                slugs.map { slug ->
                    bySlug[slug] ?: Card(slug, titleFromSlug(slug), null, null, 0.0, "")
                }
            } else homepage
        } else homepage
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
        val xml = requestText(mainUrl + "/sitemap.xml").orEmpty()
        val sitemapUrls = Regex("""<loc>\s*(https?://[^<]+)\s*</loc>""", RegexOption.IGNORE_CASE)
            .findAll(xml).map { it.groupValues[1].trim() }
            .filter { it.endsWith(".xml", true) && it.contains("anime", true) }
            .take(8).toList()
        val sitemapBodies = sitemapUrls.mapNotNull { requestText(it, mainUrl + "/") }
        val combined = (listOf(xml) + sitemapBodies).joinToString("\n")
        val slugs = SITEMAP.findAll(combined).map { it.groupValues[1] }
            .filter { SLUG.matches(it) && !it.equals("anime", true) }
            .distinct().toList()
            .ifEmpty { parseCardsFromHtml(requestText(mainUrl + "/", mainUrl + "/").orEmpty()).map { it.slug } }
        if (slugs.isNotEmpty()) cachedSlugs = slugs
        return slugs
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val tokens = query.lowercase().replace(NON_ALNUM, " ").trim()
            .split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        return siteSlugs().filter { slug ->
            val haystack = slug.replace('-', ' ')
            tokens.all { haystack.contains(it) }
        }.take(MAX_SEARCH).map { slug ->
            newAnimeSearchResponse(titleFromSlug(slug), contentUrl(slug), TvType.Anime, fix = false) {
                addDubStatus(dubExist = false, subExist = true)
            }
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun contentUrl(slug: String): String = mainUrl + "/anime/" + slug

    private fun parseSlug(url: String): String? {
        val prefix = mainUrl + "/anime/"
        if (!url.startsWith(prefix, true)) return null
        val slug = url.removePrefix(prefix).substringBefore('?').trim('/')
        return slug.takeIf { SLUG.matches(it) }
    }

    private fun parseEpisodeSlugs(payload: String, slug: String): List<EpisodeSlug> {
        val pattern = Regex(Regex.escape(slug) + "-tab-(\\d+)-ep-(\\d+)")
        val seen = linkedSetOf<String>()
        val result = mutableListOf<EpisodeSlug>()
        for (match in pattern.findAll(payload)) {
            val epSlug = match.value
            if (!seen.add(epSlug)) continue
            result.add(
                EpisodeSlug(
                    slug = epSlug,
                    season = match.groupValues[1].toInt(),
                    episode = match.groupValues[2].toInt()
                )
            )
        }
        return result.sortedWith(compareBy({ it.season }, { it.episode }))
    }

    override suspend fun load(url: String): LoadResponse? {
        val slug = parseSlug(url) ?: return null
        val html = requestText(contentUrl(slug), mainUrl + "/") ?: return null
        val payload = rsc(html)
        val card = parseCards(payload).firstOrNull { it.slug == slug }
            ?: parseCardsFromHtml(html, contentUrl(slug)).firstOrNull { it.slug == slug }
        val parsed = parseEpisodeSlugs(payload + "\n" + html, slug)
        if (parsed.isEmpty()) return null

        val episodes = parsed.map { ep ->
            newEpisode(EPISODE_PREFIX + ep.slug) {
                name = "Episode " + ep.episode
                season = ep.season
                episode = ep.episode
                posterUrl = card?.cover
            }
        }
        return newTvSeriesLoadResponse(
            card?.title ?: titleFromSlug(slug),
            contentUrl(slug),
            TvType.Anime,
            episodes
        ) {
            posterUrl = card?.cover
            backgroundPosterUrl = card?.cover
            year = card?.year
            plot = "Donghua (Chinese animation) — subtitled."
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
        if (!data.startsWith(EPISODE_PREFIX)) return false
        val epSlug = data.removePrefix(EPISODE_PREFIX)
        val match = EPISODE_PATTERN.matchEntire(epSlug) ?: return false
        val slug = match.groupValues[1]
        val seasonId = "tab-" + match.groupValues[2]
        val episodePage = contentUrl(slug)

        val versionsText = requestText(mainUrl + "/api/anime-sources-versions", episodePage) ?: return false
        val registry = runCatching { JSONObject(versionsText) }.getOrNull() ?: return false
        val bySeason = registry.optJSONObject("bySeason")?.optJSONObject(slug) ?: return false
        var primaryId = ""
        var token = ""
        val keys = bySeason.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val seasonMap = bySeason.optJSONObject(key) ?: continue
            val value = seasonMap.optString(seasonId).takeIf { it.isNotBlank() && it != "null" } ?: continue
            primaryId = key
            token = value
            break
        }
        if (token.isBlank()) return false

        val sourcesUrl = mainUrl + "/api/anime/" + slug + "/episode/" + epSlug + "/sources" +
            "?v=" + URLEncoder.encode(token, "UTF-8") +
            "&primaryTabId=" + URLEncoder.encode(primaryId, "UTF-8") +
            "&seasonId=" + URLEncoder.encode(seasonId, "UTF-8")
        val sourceText = requestText(sourcesUrl, episodePage) ?: return false
        val sources = runCatching { JSONObject(sourceText).optJSONArray("sources") }.getOrNull() ?: return false

        var emitted = 0
        for (index in 0 until sources.length()) {
            val source = sources.optJSONObject(index) ?: continue
            val platform = source.optString("platform")
            val quality = source.optString("quality").takeIf { it.isNotBlank() && it != "null" }
            val platformLabel = source.optString("label").ifBlank {
                source.optString("name").ifBlank { platform.ifBlank { "Player" } }
            }
            val links = when (platform.lowercase()) {
                "dailymotion" -> {
                    val id = source.optString("privateId").ifBlank { source.optString("videoId") }
                    if (id.isBlank()) emptyList() else dailymotionLinks(id, quality, episodePage)
                }
                "rumble" -> {
                    val id = source.optString("videoId")
                    if (id.isBlank()) emptyList() else rumbleLinks(id, quality)
                }
                else -> emptyList()
            }
            links.forEach { callback(it); emitted++ }
            if (links.isEmpty()) {
                if (genericSourceLinks(source, platformLabel, episodePage, subtitleCallback, callback)) {
                    emitted++
                }
            }

            val subtitles = source.optJSONArray("subtitles") ?: continue
            for (subIndex in 0 until subtitles.length()) {
                val sub = subtitles.optJSONObject(subIndex) ?: continue
                val subUrl = sub.optString("url").takeIf { it.startsWith("http") } ?: continue
                val language = sub.optString("lang").ifBlank { "zh" }
                subtitleCallback(newSubtitleFile(language, subUrl))
            }
        }
        return emitted > 0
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
            resolvedLinks.forEach { link ->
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
        const val EPISODE_PREFIX = "animecube|"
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
        val SLUG = Regex("""[a-z0-9\-]+""")
        val NON_ALNUM = Regex("""[^a-z0-9]+""")
        val EPISODE_PATTERN = Regex("""(.*)-tab-(\d+)-ep-(\d+)""")
    }
}
