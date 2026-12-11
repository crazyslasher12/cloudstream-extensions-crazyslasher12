package com.crazyslasher.donghuanation

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

private fun extAbsolute(base: String, raw: String): String {
    return try { URI(base).resolve(raw.trim()).toString() } catch (_: Exception) { raw }
}

private fun extText(el: Element?, selector: String): String =
    el?.selectFirst(selector)?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()

private fun extPoster(el: Element?, base: String): String? {
    val img = el?.selectFirst("img") ?: return null
    val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
        .firstNotNullOfOrNull { img.attr(it).takeIf { v -> v.isNotBlank() && !v.startsWith("data:") } }
        ?: return null
    return extAbsolute(base, raw)
}

private fun extNumber(text: String, fallback: Int): Int =
    Regex("""(?:episode|ep)[^0-9]*([0-9]+)""", RegexOption.IGNORE_CASE)
        .find(text)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: fallback

/**
 * Shared HTML provider contract for the four server-rendered sites. Each adapter supplies its own
 * stable selectors and URL shapes; no source is represented by a metadata-only placeholder.
 */
abstract class HtmlAnimePort : MainAPI() {
    abstract override var mainUrl: String
    abstract override var name: String
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.OVA, TvType.Movie)
    override val mainPage = listOf(
        MainPageData("Recently Updated", "/", false),
        MainPageData("Popular", "/anime/", false)
    )

    abstract fun cards(doc: org.jsoup.nodes.Document): List<SearchResponse>
    abstract fun detailTitle(doc: org.jsoup.nodes.Document): String
    abstract fun episodeElements(doc: org.jsoup.nodes.Document): List<Element>
    open fun episodeHref(el: Element): String = el.attr("abs:href").ifBlank { extAbsolute(mainUrl, el.attr("href")) }
    open fun episodeLabel(el: Element, index: Int): String = el.text().trim().ifBlank { "Episode ${index + 1}" }
    open fun detailPoster(doc: org.jsoup.nodes.Document): String? =
        doc.selectFirst("meta[property=og:image]")?.attr("content")?.takeIf { it.isNotBlank() }?.let { extAbsolute(mainUrl, it) }
    open fun detailDescription(doc: org.jsoup.nodes.Document): String? =
        doc.selectFirst("meta[name=description]")?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
    open fun searchUrl(query: String): String = "$mainUrl/?s=${URLEncoder.encode(query, "UTF-8")}"
    open fun mainUrlFor(request: MainPageRequest, page: Int): String {
        val base = extAbsolute(mainUrl, request.data)
        return if (page <= 1) base else base.trimEnd('/') + "/page/$page/"
    }
    open suspend fun extractEpisode(url: String, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val response = app.get(url, referer = mainUrl)
        val doc = Jsoup.parse(response.text, url)
        var found = false
        for (frame in doc.select("iframe[src], video source[src], video[src], source[src]")) {
            val src = frame.attr("abs:src").ifBlank { extAbsolute(url, frame.attr("src")) }
            if (src.startsWith("http")) {
                if (Regex("""\.(m3u8|mp4|mpd)(?:$|[?#])""", RegexOption.IGNORE_CASE).containsMatchIn(src)) {
                    val type = when {
                        src.contains(".m3u8", true) -> ExtractorLinkType.M3U8
                        src.contains(".mpd", true) -> ExtractorLinkType.DASH
                        else -> ExtractorLinkType.VIDEO
                    }
                    callback(newExtractorLink(source = name, name = name, url = src, type = type) { referer = url })
                    found = true
                } else if (loadExtractor(src, referer = url, subtitleCallback, callback)) found = true
            }
        }
        for (script in doc.select("script[data-video]")) {
            val id = script.attr("data-video").trim()
            if (id.matches(Regex("[A-Za-z0-9]+")) &&
                loadExtractor("https://www.dailymotion.com/video/$id", referer = mainUrl, subtitleCallback, callback)
            ) found = true
        }
        return found
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val url = mainUrlFor(request, page)
        val doc = Jsoup.parse(app.get(url, referer = mainUrl).text, url)
        val results = cards(doc)
        return newHomePageResponse(request.name, results, hasNext = results.isNotEmpty() && page < 30)
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        val url = searchUrl(query.trim())
        val doc = Jsoup.parse(app.get(url, referer = mainUrl).text, url)
        return cards(doc)
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = extAbsolute(mainUrl, url)
        val doc = Jsoup.parse(app.get(pageUrl, referer = mainUrl).text, pageUrl)
        val title = detailTitle(doc).replace(Regex("\\s+"), " ").trim()
        if (title.isBlank()) return null
        val episodes = episodeElements(doc).mapIndexedNotNull { index, el ->
            val href = episodeHref(el)
            if (href.isBlank()) null else newEpisode(href) {
                name = episodeLabel(el, index)
                episode = extNumber(episodeLabel(el, index), index + 1)
                season = 1
                posterUrl = extPoster(el, pageUrl) ?: detailPoster(doc)
            }
        }.distinctBy { it.data }
        return newAnimeLoadResponse(title, pageUrl, TvType.Anime) {
            posterUrl = detailPoster(doc)
            this.plot = detailDescription(doc)
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = extractEpisode(data.substringBefore('#'), subtitleCallback, callback)
}

class AnimeGGPort : HtmlAnimePort() {
    override var mainUrl = "https://www.animegg.org"
    override var name = "AnimeGG"
    override fun searchUrl(query: String) = "$mainUrl/search/?q=${URLEncoder.encode(query, "UTF-8")}"
    override fun mainUrlFor(request: MainPageRequest, page: Int): String {
        val size = if (request.name.contains("Recently", true)) 10 else 25
        val offset = (page - 1).coerceAtLeast(0) * size
        return if (request.name.contains("Popular", true)) "$mainUrl/popular-series?limit=25&ongoing=&sortBy=hits&sortDirection=DESC&start=$offset" else "$mainUrl/releases?start=$offset"
    }
    override fun cards(doc: org.jsoup.nodes.Document): List<SearchResponse> {
        val out = linkedMapOf<String, SearchResponse>()
        for (a in doc.select("a.mse")) {
            val href = a.attr("abs:href").ifBlank { extAbsolute(mainUrl, a.attr("href")) }
            val title = extText(a, "h2").ifBlank { a.attr("title") }.trim()
            if (href.contains("/series/") && title.isNotBlank()) out[href] = newAnimeSearchResponse(title, href) {
                posterUrl = extPoster(a, mainUrl)
                addDubStatus(dubExist = true, subExist = true)
            }
        }
        for (card in doc.select("li.fea")) {
            val a = card.selectFirst("a.releaseLink, .rightpop a, a.fealink") ?: continue
            val href = a.attr("abs:href").ifBlank { extAbsolute(mainUrl, a.attr("href")) }
            val title = a.text().trim()
            if (href.contains("/series/") && title.isNotBlank()) out[href] = newAnimeSearchResponse(title, href) {
                posterUrl = extPoster(card, mainUrl)
                addDubStatus(dubExist = true, subExist = true)
            }
        }
        // The current site exposes series cards as ordinary /series/ anchors on its home,
        // releases and popular pages; keep this fallback in addition to legacy card selectors.
        for (a in doc.select("a[href*='/series/']")) {
            val href = a.attr("abs:href").ifBlank { extAbsolute(mainUrl, a.attr("href")) }
            val image = a.selectFirst("img")
            val title = a.attr("title").ifBlank { image?.attr("alt").orEmpty() }
                .ifBlank { a.text().trim() }.ifBlank { a.parent()?.text()?.trim().orEmpty() }
            if (href.contains("/series/") && title.isNotBlank()) out[href] = newAnimeSearchResponse(title, href) {
                posterUrl = extPoster(a, mainUrl) ?: extPoster(a.parent(), mainUrl)
                addDubStatus(dubExist = true, subExist = true)
            }
        }
        return out.values.toList()
    }
    override fun detailTitle(doc: org.jsoup.nodes.Document) = extText(doc, ".media-body h1")
    override fun detailPoster(doc: org.jsoup.nodes.Document): String? =
        doc.selectFirst(".media img.media-object")?.attr("abs:src")?.takeIf { it.isNotBlank() } ?: super.detailPoster(doc)
    override fun detailDescription(doc: org.jsoup.nodes.Document): String? =
        extText(doc, "p.ptext").takeIf { it.isNotBlank() } ?: super.detailDescription(doc)
    override fun episodeElements(doc: org.jsoup.nodes.Document) =
        doc.select("a[href*='-episode-'], a[href*='/watch/'], ul.newmanga li a.anm_det_pop")
            .filter { it.attr("abs:href").contains("-episode-") || it.attr("abs:href").contains("/watch/") }
            .distinctBy { it.attr("abs:href") }
    override fun episodeLabel(el: Element, index: Int): String {
        val combined = "${el.parent()?.text().orEmpty()} ${el.text()}"
        val number = Regex("""(?i)(?:episode|ep)\s*[-:# ]*([0-9]+)|(?:^|\s)([0-9]+)$""")
            .find(combined)?.let { it.groupValues[1].ifBlank { it.groupValues[2] } }?.toIntOrNull()
        return "Episode ${number ?: extNumber(combined, index + 1)}"
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val pageUrl = extAbsolute(mainUrl, data.substringBefore('#'))
        val doc = Jsoup.parse(app.get(pageUrl, referer = mainUrl).text, pageUrl)
        val wanted = data.substringAfter('#', "")
        val embeds = linkedMapOf<String, Element?>()
        for (frame in doc.select("iframe[src]")) {
            val src = frame.attr("abs:src").ifBlank { extAbsolute(pageUrl, frame.attr("src")) }
            if (src.contains("/embed/")) embeds[src] = null
        }
        for (player in doc.select("#videos a[data-id]")) {
            val version = player.attr("data-version").lowercase()
            if (version.isNotBlank() && wanted.isNotBlank() && wanted != version) continue
            val id = player.attr("data-id")
            if (id.matches(Regex("\\d+"))) embeds["$mainUrl/embed/$id"] = player
        }

        var found = false
        for ((embed, player) in embeds) {
            try {
                val html = app.get(embed, referer = pageUrl).text
                val start = html.indexOf("videoSources")
                if (start < 0) {
                    if (extractEpisode(embed, subtitleCallback, callback)) found = true
                    continue
                }
                val end = html.indexOf("];", start).let { if (it < 0) html.length else it }
                val block = html.substring(start, end)
                val regex = Regex("""\{\s*file:\s*["']([^"']+)["'](?:,\s*label:\s*["']([^"']*)["'])?""")
                for (m in regex.findAll(block)) {
                    val raw = m.groupValues[1].replace("\\\\/", "/")
                    val url = extAbsolute(embed, raw)
                    val quality = Regex("(\\d{3,4})p", RegexOption.IGNORE_CASE)
                        .find(m.groupValues.getOrElse(2) { "" })?.groupValues?.get(1)
                    val mirror = player?.attr("data-mirror")?.takeIf { it.isNotBlank() } ?: name
                    val language = if (wanted == "dubbed") "Dub" else "Sub"
                    callback(newExtractorLink(
                        source = name,
                        name = "$mirror $language ${quality?.plus("p") ?: ""}".trim(),
                        url = url,
                        type = ExtractorLinkType.VIDEO
                    ) { referer = embed })
                    found = true
                }
            } catch (_: Exception) { }
        }
        return found
    }
}

class AnimeHeavenPort : HtmlAnimePort() {
    override var mainUrl = "https://animeheaven.me"
    override var name = "AnimeHeaven"
    override fun searchUrl(query: String) = "$mainUrl/search.php?s=${URLEncoder.encode(query, "UTF-8")}"
    override fun mainUrlFor(request: MainPageRequest, page: Int): String = extAbsolute(mainUrl, if (request.name.contains("Popular", true)) "/popular.php" else "/new.php")
    override fun cards(doc: org.jsoup.nodes.Document): List<SearchResponse> {
        val out = linkedMapOf<String, SearchResponse>()
        for (card in doc.select("div.chart, div.similarimg")) {
            val a = card.selectFirst(".charttitle a, .similarname a") ?: continue
            val href = a.attr("abs:href").ifBlank { extAbsolute(mainUrl, a.attr("href")) }
            val title = a.text().trim()
            if (href.contains("anime.php?") && title.isNotBlank()) out[href] = newAnimeSearchResponse(title, href) {
                posterUrl = extPoster(card, mainUrl)
                addDubStatus(dubExist = false, subExist = true)
            }
        }
        return out.values.toList()
    }
    override fun detailTitle(doc: org.jsoup.nodes.Document) = extText(doc, ".infotitle")
    override fun detailPoster(doc: org.jsoup.nodes.Document): String? =
        doc.selectFirst("img.posterimg")?.attr("abs:src")?.takeIf { it.isNotBlank() } ?: super.detailPoster(doc)
    override fun detailDescription(doc: org.jsoup.nodes.Document): String? =
        extText(doc, ".infodes").takeIf { it.isNotBlank() } ?: super.detailDescription(doc)
    override fun episodeElements(doc: org.jsoup.nodes.Document) = doc.select("a[href='gate.php'][id]")
    override fun episodeHref(el: Element): String = el.attr("id").takeIf { it.matches(Regex("[0-9a-fA-F]{32}")) }.orEmpty()
    override fun episodeLabel(el: Element, index: Int): String =
        "Episode ${extNumber(extText(el, ".watch2"), index + 1)}"

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = extAbsolute(mainUrl, url)
        val doc = Jsoup.parse(app.get(pageUrl, referer = mainUrl).text, pageUrl)
        val title = detailTitle(doc).ifBlank { return null }
        val episodes = episodeElements(doc).mapIndexedNotNull { index, el ->
            val key = episodeHref(el)
            if (key.isBlank()) null else newEpisode(key) {
                name = episodeLabel(el, index)
                episode = extNumber(episodeLabel(el, index), index + 1)
                season = 1
            }
        }
        return newAnimeLoadResponse(title, pageUrl, TvType.Anime) {
            posterUrl = detailPoster(doc)
            this.plot = detailDescription(doc)
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val response = app.get("$mainUrl/gate.php", headers = mapOf("Cookie" to "key=$data"), referer = mainUrl)
        val doc = Jsoup.parse(response.text, "$mainUrl/gate.php")
        val src = doc.selectFirst("source[type=video/mp4]")?.attr("abs:src")
            ?: doc.selectFirst("source[type=video/mp4]")?.attr("src")?.let { extAbsolute(mainUrl, it) }
            ?: return false
        callback(newExtractorLink(source = name, name = name, url = src, type = ExtractorLinkType.VIDEO))
        return true
    }
}

abstract class AnimeStreamThemePort : HtmlAnimePort() {
    override fun searchUrl(query: String) = "$mainUrl/?s=${URLEncoder.encode(query, "UTF-8")}"
    override fun mainUrlFor(request: MainPageRequest, page: Int): String =
        if (request.name.contains("Popular", true)) "$mainUrl/anime/?order=popular&page=$page"
        else "$mainUrl/anime/?order=update&page=$page"
    override fun cards(doc: org.jsoup.nodes.Document): List<SearchResponse> {
        val out = linkedMapOf<String, SearchResponse>()
        for (card in doc.select(".listupd article.bs")) {
            val a = card.selectFirst("a[itemprop=url]") ?: card.selectFirst("a") ?: continue
            val href = a.attr("abs:href").ifBlank { extAbsolute(mainUrl, a.attr("href")) }
            val title = extText(card, ".tt h2").ifBlank { a.attr("title") }
            if (href.startsWith(mainUrl) && title.isNotBlank()) out[href] = newAnimeSearchResponse(title, href) {
                posterUrl = extPoster(card, mainUrl)
                addDubStatus(dubExist = false, subExist = true)
            }
        }
        return out.values.toList()
    }
    override fun detailTitle(doc: org.jsoup.nodes.Document) = extText(doc, "h1.entry-title")
    override fun detailPoster(doc: org.jsoup.nodes.Document): String? {
        val img: Element = doc.selectFirst(".thumbook .thumb img") ?: return super.detailPoster(doc)
        val raw = img.attr("data-src").ifBlank { img.attr("src") }
        return raw.takeIf { it.isNotBlank() && !it.startsWith("data:") }?.let { extAbsolute(mainUrl, it) }
            ?: super.detailPoster(doc)
    }
    override fun detailDescription(doc: org.jsoup.nodes.Document): String? =
        doc.select(".synp .entry-content p").joinToString("\\n\\n") { it.text().trim() }.takeIf { it.isNotBlank() }
    override fun episodeElements(doc: org.jsoup.nodes.Document) = doc.select(".eplister ul li a")
    override fun episodeLabel(el: Element, index: Int): String =
        extText(el.parent(), ".epl-title").ifBlank { extText(el.parent(), ".epl-num").ifBlank { "Episode ${index + 1}" } }
    override suspend fun extractEpisode(url: String, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val page = app.get(url, referer = mainUrl)
        val doc = Jsoup.parse(page.text, url)
        val options = doc.select("select.mirror option").take(8)
        val pages = options.mapNotNull { it.attr("value").takeIf { v -> v.startsWith("http") } }.ifEmpty { listOf(url) }
        var found = false
        for (serverPage in pages) {
            try {
                val embedDoc = if (serverPage == url) doc else Jsoup.parse(app.get(serverPage, referer = url).text, serverPage)
                val frame = embedDoc.selectFirst("#pembed iframe[src]") ?: embedDoc.selectFirst("iframe[src]")
                val src = frame?.attr("abs:src")?.takeIf { it.isNotBlank() }
                if (src != null) {
                    if (loadExtractor(src, referer = serverPage, subtitleCallback, callback)) found = true
                } else {
                    val videoId = embedDoc.selectFirst("#pembed script[data-video]")?.attr("data-video").orEmpty()
                    if (videoId.matches(Regex("[A-Za-z0-9]+")) &&
                        loadExtractor("https://www.dailymotion.com/video/$videoId", referer = serverPage, subtitleCallback, callback)
                    ) found = true
                }
            } catch (_: Exception) { }
        }
        return found
    }
}

class LMAnimePort : AnimeStreamThemePort() {
    override var mainUrl = "https://lmanime.com"
    override var name = "LMAnime"
}

class LuciferDonghuaPort : AnimeStreamThemePort() {
    override var mainUrl = "https://luciferdonghua.in"
    override var name = "Lucifer Donghua"
    override fun cards(doc: org.jsoup.nodes.Document): List<SearchResponse> {
        val results = super.cards(doc)
        return results
    }
    override fun detailTitle(doc: org.jsoup.nodes.Document): String =
        extText(doc, "h1.entry-title").ifBlank { extText(doc, "h1") }
}

/** AnimeParadise's current public JSON API adapter. */
class AnimeParadisePort : MainAPI() {
    override var mainUrl = "https://www.animeparadise.moe"
    override var name = "AnimeParadise"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Anime, TvType.OVA, TvType.Movie)
    private val apiUrl = "https://api.animeparadise.moe"
    private val streamUrl = "https://stream.animeparadise.moe"
    private val apiHeaders = mapOf(
        "Accept" to "application/json, text/plain, */*",
        "Origin" to mainUrl,
        "Referer" to "$mainUrl/"
    )
    private val streamHeaders = mapOf("Origin" to mainUrl, "Referer" to "$mainUrl/")

    private suspend fun getJson(url: String) =
        JSONObject(app.get(url, headers = apiHeaders, referer = "$mainUrl/").text)

    private fun toSearch(item: JSONObject): SearchResponse? {
        val slug = item.optString("link")
        val title = item.optString("title")
        if (slug.isBlank() || title.isBlank()) return null
        val image = item.optJSONObject("posterImage")
        val poster = image?.optString("large")?.takeIf { it.isNotBlank() }
            ?: image?.optString("medium")?.takeIf { it.isNotBlank() }
            ?: image?.optString("small")?.takeIf { it.isNotBlank() }
        return newAnimeSearchResponse(title, slug) {
            posterUrl = poster
            addDubStatus(dubExist = false, subExist = true)
        }
    }

    private suspend fun searchList(query: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        val params = buildString {
            append("sort=POPULARITY&page=$page&v=1")
            if (query.isNotBlank()) append("&q=${URLEncoder.encode(query, "UTF-8")}")
        }
        val body = getJson("$apiUrl/search?$params")
        val arr = body.optJSONArray("data") ?: JSONArray()
        val pagination = body.optJSONObject("pagination")
        val results = (0 until arr.length()).mapNotNull { toSearch(arr.optJSONObject(it) ?: JSONObject()) }
        return results to (pagination?.optBoolean("hasNext") ?: (results.size >= 20))
    }

    private suspend fun latestList(page: Int): Pair<List<SearchResponse>, Boolean> {
        val body = getJson("$apiUrl/ep/recently-added?limit=25&page=$page&v=1")
        val arr = body.optJSONArray("data") ?: JSONArray()
        val seen = linkedSetOf<String>()
        val results = (0 until arr.length()).mapNotNull { i ->
            val origin = arr.optJSONObject(i)?.optJSONObject("origin") ?: return@mapNotNull null
            val slug = origin.optString("link")
            if (slug.isBlank() || !seen.add(slug)) null else toSearch(origin)
        }
        val hasNext = body.optJSONObject("pagination")?.optBoolean("hasNext") ?: (results.size >= 25)
        return results to hasNext
    }

    override val mainPage = listOf(
        MainPageData("Popular", "popular", false),
        MainPageData("Recently Updated", "latest", false)
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val (results, hasNext) = if (request.name == "Recently Updated") latestList(page) else searchList("", page)
        return newHomePageResponse(request.name, results, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse>? =
        searchList(query.trim(), 1).first

    private suspend fun anime(slug: String) =
        getJson("$apiUrl/anime/${URLEncoder.encode(slug, "UTF-8")}").optJSONObject("data") ?: JSONObject()

    override suspend fun load(url: String): LoadResponse? {
        val details = anime(url)
        val title = details.optString("title")
        if (title.isBlank()) return null
        val id = details.optString("_id")
        if (id.isBlank()) return null
        val episodeBody = getJson("$apiUrl/anime/${URLEncoder.encode(id, "UTF-8")}/episode")
        val arr = episodeBody.optJSONArray("data") ?: JSONArray()
        val episodes = (0 until arr.length()).mapNotNull { i ->
            val ep = arr.optJSONObject(i) ?: return@mapNotNull null
            val uid = ep.optString("uid")
            val origin = ep.optString("origin").ifBlank { id }
            if (uid.isBlank()) return@mapNotNull null
            val num = ep.optString("number").toDoubleOrNull()
            newEpisode("$uid/$origin") {
                name = (num?.let { "Episode $it" } ?: "Episode ${i + 1}") +
                    ep.optString("title").takeIf { it.isNotBlank() }?.let { " - $it" }.orEmpty()
                episode = num?.toInt() ?: i + 1
                season = 1
            }
        }.reversed()
        val image = details.optJSONObject("posterImage")
        val poster = image?.optString("large")?.takeIf { it.isNotBlank() }
            ?: image?.optString("medium")?.takeIf { it.isNotBlank() }
        return newAnimeLoadResponse(title, "$mainUrl/anime/$url", TvType.Anime) {
            posterUrl = poster
            this.plot = details.optString("synopsys").takeIf { it.isNotBlank() }
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val parts = data.split("/", limit = 2)
        if (parts.size != 2) return false
        val uid = parts[0]
        val origin = parts[1]
        val answer = getJson(
            "$apiUrl/ep/${URLEncoder.encode(uid, "UTF-8")}?origin=${URLEncoder.encode(origin, "UTF-8")}&v=1"
        )
        val episode = answer.optJSONObject("data")?.optJSONObject("episode") ?: return false
        val stream = episode.optString("streamLink")
        if (stream.isBlank()) return false

        val subtitles = episode.optJSONArray("subData")
        if (subtitles != null) {
            for (i in 0 until subtitles.length()) {
                val track = subtitles.optJSONObject(i) ?: continue
                val raw = track.optString("src")
                val label = track.optString("label").ifBlank { "Unknown" }
                if (raw.isBlank()) continue
                val subtitleUrl = if (raw.startsWith("http")) raw else "$apiUrl/stream/file/$raw"
                subtitleCallback(newSubtitleFile(label, subtitleUrl))
            }
        }

        val playlist = "$streamUrl/m3u8?url=${URLEncoder.encode(stream, "UTF-8")}"
        callback(newExtractorLink(source = name, name = "AnimeParadise Auto", url = playlist, type = ExtractorLinkType.M3U8) {
            referer = "$mainUrl/"
            this.headers = streamHeaders
        })
        return true
    }
}

/** AnimeX uses a GraphQL catalogue and a separate REST stream API. */
class AnimeXPort : MainAPI() {
    override var mainUrl = "https://animex.one"
    override var name = "AnimeX"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Anime, TvType.OVA, TvType.Movie)
    private val catalog = "https://graphql.animex.one"
    private val streams = "https://pp.animex.one"
    private suspend fun gql(query: String, variables: JSONObject = JSONObject()): JSONObject {
        val variableMap = mutableMapOf<String, Any>()
        val keys = variables.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            variableMap[key] = variables.get(key)
        }
        val response = app.post(
            "$catalog/graphql",
            json = mapOf("query" to query, "variables" to variableMap),
            headers = mapOf(
                "Content-Type" to "application/json",
                "Accept" to "application/json",
                "Origin" to mainUrl,
                "Referer" to "$mainUrl/",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36"
            )
        )
        return JSONObject(response.text).optJSONObject("data") ?: JSONObject()
    }
    private fun cover(node: JSONObject): String? {
        val image = node.opt("coverImage")
        val obj = when (image) {
            is JSONObject -> image
            is String -> runCatching { JSONObject(image) }.getOrNull()
            else -> null
        }
        return obj?.optString("extraLarge")?.takeIf { it.isNotBlank() }
            ?: obj?.optString("large")?.takeIf { it.isNotBlank() }
            ?: obj?.optString("medium")?.takeIf { it.isNotBlank() }
            ?: image?.takeIf { it is String && it.startsWith("http") }?.toString()
    }
    private fun toSearch(node: JSONObject): SearchResponse? {
        val id = node.optString("id")
        val titleObj = node.optJSONObject("title")
        val title = node.optString("titleEnglish").ifBlank { node.optString("titleRomaji") }
            .ifBlank { titleObj?.optString("english").orEmpty().ifBlank { titleObj?.optString("romaji").orEmpty() } }
        if (id.isBlank() || title.isBlank() || node.optBoolean("isAdult")) return null
        return newAnimeSearchResponse(title, id) {
            posterUrl = cover(node)
            addDubStatus(dubExist = node.optInt("dubCount") > 0, subExist = node.optInt("subCount", 1) > 0)
        }
    }
    private suspend fun catalogue(queryText: String, page: Int): List<SearchResponse> {
        val filter = JSONObject().put("includeAdult", false)
        if (queryText.isNotBlank()) filter.put("query", queryText)
        val variables = JSONObject().put("f", filter)
            .put("s", JSONArray().put(JSONObject().put("field", "POPULARITY").put("direction", "DESC")))
            .put("l", 30).put("o", (page - 1) * 30)
        val data = gql("query(\$f:AnimeCatalogFilterInput,\$s:[AnimeSortInput!],\$l:Int,\$o:Int){catalogAnime(filter:\$f,sort:\$s,limit:\$l,offset:\$o){items{id titleRomaji titleEnglish coverImage status format genres seasonYear subCount dubCount isAdult} hasNextPage}}", variables)
        val arr = data.optJSONObject("catalogAnime")?.optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { toSearch(arr.optJSONObject(it) ?: JSONObject()) }
    }
    override val mainPage = listOf(MainPageData("Popular", "/popular", false), MainPageData("Recently Updated", "/recent", false))
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val items = if (request.name == "Recently Updated") {
            val obj = JSONObject(app.get("$catalog/api/recent?page=$page").text)
            val arr = obj.optJSONArray("results") ?: JSONArray()
            (0 until arr.length()).mapNotNull { toSearch(arr.optJSONObject(it) ?: JSONObject()) }
        } else catalogue("", page)
        return newHomePageResponse(request.name, items, hasNext = items.size >= 30)
    }
    override suspend fun search(query: String): List<SearchResponse>? = catalogue(query, 1)
    override suspend fun load(url: String): LoadResponse? {
        val data = gql("query(\$id:String!){anime(id:\$id){id titleRomaji titleEnglish description status format genres seasonYear coverImage synonyms studios isAdult}}", JSONObject().put("id", url))
        val node = data.optJSONObject("anime") ?: return null
        val title = node.optString("titleEnglish").ifBlank { node.optString("titleRomaji") }
        if (title.isBlank()) return null
        val epArr = JSONArray(app.get("$streams/rest/api/episodes?id=$url").text)
        val episodes = (0 until epArr.length()).mapNotNull { i ->
            val ep = epArr.optJSONObject(i) ?: return@mapNotNull null
            val numberText = ep.optString("number")
            val number = numberText.toDoubleOrNull() ?: return@mapNotNull null
            val hasSub = ep.optBoolean("hasSub", true)
            val hasDub = ep.optBoolean("hasDub", false)
            listOf("sub" to hasSub, "dub" to hasDub).filter { it.second }.map { (type, _) ->
                newEpisode("$url/$numberText/$type") {
                    name = ep.optJSONObject("titles")?.optString("en")?.ifBlank { "Episode $numberText" } ?: "Episode $numberText"
                    episode = number.toInt()
                    season = 1
                }
            }
        }.flatten().sortedByDescending { it.episode ?: 0 }
        return newAnimeLoadResponse(title, "$mainUrl/anime/$url", TvType.Anime) {
            posterUrl = cover(node)
            this.plot = node.optString("description").takeIf { it.isNotBlank() }
            addEpisodes(DubStatus.Subbed, episodes.filter { !it.data.endsWith("/dub") })
            addEpisodes(DubStatus.Dubbed, episodes.filter { it.data.endsWith("/dub") })
        }
    }
    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val p = data.split("/")
        if (p.size != 3) return false
        val id = URLEncoder.encode(p[0], "UTF-8")
        val number = URLEncoder.encode(p[1], "UTF-8")
        val type = p[2].takeIf { it == "dub" } ?: "sub"
        val headers = mapOf(
            "Accept" to "application/json",
            "Origin" to mainUrl,
            "Referer" to "$mainUrl/",
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36"
        )
        val serversJson = JSONObject(app.get(
            "$streams/rest/api/servers?id=$id&epNum=$number",
            headers = headers,
            referer = "$mainUrl/"
        ).text)
        val providers = serversJson.optJSONArray(if (type == "dub") "dubProviders" else "subProviders") ?: JSONArray()
        val providerIds = (0 until providers.length()).mapNotNull { i ->
            providers.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }
        }.ifEmpty { listOf("yuki") }

        var found = false
        val seenSubtitles = linkedSetOf<String>()
        for (provider in providerIds) {
            try {
                val sourceUrl = "$streams/rest/api/sources?id=$id&epNum=$number&type=$type&providerId=${URLEncoder.encode(provider, "UTF-8")}"
                val answer = JSONObject(app.get(sourceUrl, headers = headers, referer = "$mainUrl/").text)
                val sources = answer.optJSONArray("sources") ?: JSONArray()
                val responseHeaders = answer.optJSONObject("headers")
                val mediaHeaders = linkedMapOf<String, String>()
                if (responseHeaders != null) {
                    val keys = responseHeaders.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = responseHeaders.optString(key)
                        if (value.isNotBlank()) mediaHeaders[key] = value
                    }
                }
                val mediaReferer = mediaHeaders.entries.firstOrNull { it.key.equals("Referer", true) }?.value
                    ?: "$mainUrl/"
                for (i in 0 until sources.length()) {
                    val source = sources.optJSONObject(i) ?: continue
                    val url = source.optString("url")
                    if (url.isBlank()) continue
                    val sourceType = source.optString("type")
                    val linkType = if (sourceType.contains("mpegurl", true) || url.contains(".m3u8", true)) {
                        ExtractorLinkType.M3U8
                    } else {
                        ExtractorLinkType.VIDEO
                    }
                    val quality = source.optString("quality")
                    callback(newExtractorLink(
                        source = name,
                        name = "$provider ${type.uppercase()} ${quality}".trim(),
                        url = url,
                        type = linkType
                    ) {
                        referer = mediaReferer
                        this.headers = mediaHeaders
                    })
                    found = true
                }

                val tracks = answer.optJSONArray("tracks")
                if (tracks != null) {
                    for (i in 0 until tracks.length()) {
                        val track = tracks.optJSONObject(i) ?: continue
                        val trackUrl = track.optString("url")
                        val kind = track.optString("kind")
                        if (trackUrl.isBlank() || (kind.isNotBlank() && kind != "captions" && kind != "subtitles")) continue
                        if (!seenSubtitles.add(trackUrl)) continue
                        val label = track.optString("label").ifBlank { track.optString("lang").ifBlank { "Subtitle" } }
                        subtitleCallback(newSubtitleFile(label, trackUrl))
                    }
                }
            } catch (_: Exception) {
                // Providers fail independently; keep trying the other advertised servers.
            }
        }
        return found
    }
}
