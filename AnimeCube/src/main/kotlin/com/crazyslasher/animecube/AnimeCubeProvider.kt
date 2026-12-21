package com.crazyslasher.animecube

import android.util.Base64
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class AnimeCubeProvider : MainAPI() {
    override var mainUrl = "https://animecube.live"
    override var name = "AnimeCube"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)
    override val mainPage = listOf(
        MainPageData("Recently Updated", "latest", false),
        MainPageData("Schedule", "schedule", false),
        MainPageData("All Donghua", "catalogue", false)
    )

    private val headers
        get() = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
            "Referer" to (mainUrl + "/")
        )

    private val animeCubeJson = ObjectMapper()

    private data class CatalogEntry(
        val code: String,
        val title: String,
        val aliases: List<String>,
        val poster: String?,
        val cardKind: String,
        val primaryWatchCode: String?,
        val latestWatchCode: String?,
        val hasEpisodes: Boolean
    )

    private data class EpisodeEntry(
        val code: String,
        val number: Int,
        val title: String,
        val season: Int?
    )

    private var catalogCache: List<CatalogEntry>? = null
    private var catalogCacheAt = 0L

    private fun abs(raw: String, base: String = mainUrl): String? {
        val value = raw.trim().replace("&amp;", "&").replace("\\/", "/")
        if (value.isBlank() || value.startsWith("#") ||
            value.startsWith("javascript:", true) || value.startsWith("data:", true)
        ) return null
        return runCatching { URI(base).resolve(value).toString() }
            .getOrNull()?.takeIf { it.startsWith("http") }
    }

    private fun Element.img(base: String): String? {
        val image = if (tagName() == "img") this else selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src", "srcset")
            .firstNotNullOfOrNull { image.attr(it).takeIf(String::isNotBlank) } ?: return null
        return abs(raw.substringBefore(",").substringBefore(" "), base)
    }

    private fun Element.cardTitle(): String =
        selectFirst("h2,h3,h4,.title,[class*=title]")?.text()?.trim().orEmpty()
            .ifBlank { selectFirst("img[alt]")?.attr("alt").orEmpty() }
            .ifBlank { selectFirst("a[title]")?.attr("title").orEmpty() }
            .ifBlank { selectFirst("a")?.text()?.trim().orEmpty() }
            .replace(Regex("\\s+"), " ").trim()

    /**
     * AnimeCube's current catalogue is exposed by /api/catalog. Do not infer
     * titles from episode slugs or scrape repeated watch cards as separate items.
     */
    private suspend fun animeCubeCatalog(force: Boolean = false): List<CatalogEntry> {
        val now = System.currentTimeMillis()
        catalogCache?.takeIf { !force && now - catalogCacheAt < 10 * 60 * 1000L }?.let { return it }

        val response = runCatching {
            app.get(
                mainUrl + "/api/catalog",
                headers = headers + mapOf("Accept" to "application/json"),
                timeout = 25
            ).text
        }.getOrNull() ?: return catalogCache.orEmpty()

        val items = runCatching {
            animeCubeJson.readTree(response).path("data").path("items")
        }.getOrNull()?.takeIf { it.isArray } ?: return catalogCache.orEmpty()

        val parsed = items.mapNotNull { item ->
            val code = item.path("animeCode").asText().trim()
            val title = item.path("title").asText().trim()
            if (code.isBlank() || title.isBlank()) return@mapNotNull null
            val aliases = item.path("aliases").takeIf { it.isArray }?.mapNotNull {
                it.asText().takeIf(String::isNotBlank)
            }.orEmpty()
            CatalogEntry(
                code = code,
                title = title,
                aliases = aliases,
                poster = item.path("coverImage").asText().takeIf { it.startsWith("http") },
                cardKind = item.path("cardKind").asText("series"),
                primaryWatchCode = item.path("primaryWatchEpisodeCode").asText().takeIf(String::isNotBlank),
                latestWatchCode = item.path("latestWatchEpisodeCode").asText().takeIf(String::isNotBlank),
                hasEpisodes = item.path("hasEpisodes").asBoolean(true)
            )
        }.distinctBy { it.code }

        if (parsed.isNotEmpty()) {
            catalogCache = parsed
            catalogCacheAt = now
        }
        return parsed.ifEmpty { catalogCache.orEmpty() }
    }

    private fun catalogueResponse(entries: List<CatalogEntry>): List<SearchResponse> =
        entries.map { entry ->
            val type = if (entry.cardKind.equals("movie", true)) TvType.AnimeMovie else TvType.Anime
            newAnimeSearchResponse(entry.title, mainUrl + "/title/" + entry.code, type) {
                posterUrl = entry.poster
                addDubStatus(dubExist = false, subExist = true)
            }
        }.distinctBy { it.url.substringBefore("?").trimEnd('/').lowercase() }

    /**
     * Homepage cards point to /watch/{episodeCode}. Map those real episode
     * routes back to their catalogue title, preserving the site's row order.
     */
    private suspend fun cards(root: Element, base: String, entries: List<CatalogEntry>): List<SearchResponse> {
        val byWatchCode = linkedMapOf<String, CatalogEntry>()
        entries.forEach { entry ->
            entry.primaryWatchCode?.let { byWatchCode.putIfAbsent(it, entry) }
            entry.latestWatchCode?.let { byWatchCode.putIfAbsent(it, entry) }
        }

        val out = linkedMapOf<String, SearchResponse>()
        for (anchor in root.select("a[href]")) {
            val url = abs(anchor.attr("href"), base) ?: continue
            val uri = runCatching { URI(url) }.getOrNull() ?: continue
            val path = uri.path.orEmpty().trimEnd('/')
            if (!path.startsWith("/watch/")) continue
            val watchCode = path.substringAfterLast("/")
            if (watchCode.isBlank()) continue

            val entry = byWatchCode[watchCode]
            val contextAnime = if (entry == null) animeCubeContext(watchCode)?.path("anime") else null
            val card = anchor.closest("article,li,.card,.anime-card,.group,.grid-item,[class*=card]")
                ?: anchor.parent() ?: anchor
            val contextTitle = contextAnime?.path("title")?.asText()?.takeIf(String::isNotBlank)
            val title = entry?.title ?: contextTitle ?: card.cardTitle().ifBlank { anchor.attr("title") }.trim()
            if (title.isBlank() || title.length > 160 || title.matches(Regex("""(?i)^(?:ep|episode)\s*\d+.*"""))) continue

            val animeCode = entry?.code ?: contextAnime?.path("animeCode")?.asText()?.takeIf(String::isNotBlank)
            val target = animeCode?.let { mainUrl + "/title/" + it } ?: url
            val poster = entry?.poster
                ?: contextAnime?.path("coverImage")?.asText()?.takeIf { it.startsWith("http") }
                ?: card.img(base) ?: anchor.img(base)
            val cardKind = entry?.cardKind ?: contextAnime?.path("cardKind")?.asText().orEmpty()
            val type = if (cardKind.equals("movie", true)) TvType.AnimeMovie else TvType.Anime
            out.putIfAbsent(target.substringBefore("?").trimEnd('/').lowercase(),
                newAnimeSearchResponse(title, target, type) {
                    posterUrl = poster
                    addDubStatus(dubExist = false, subExist = true)
                })
        }
        return out.values.toList()
    }

    private fun section(
        document: org.jsoup.nodes.Document,
        labels: List<String>
    ): Element {
        val heading = document.select("h1,h2,h3,h4").firstOrNull { element ->
            labels.any { element.text().contains(it, true) }
        } ?: return document
        var node: Element? = heading
        var found: Element? = null
        repeat(6) {
            node = node?.parent()
            if (found == null && node != null && node!!.select("a[href*='/watch/']").size >= 2) {
                found = node
            }
        }
        return found ?: document
    }

    private fun rscText(html: String): String {
        val pattern = Regex("""self\.__next_f\.push\(\[1,"(.*?)"\]\)""", setOf(RegexOption.DOT_MATCHES_ALL))
        return pattern.findAll(html).mapNotNull { match ->
            runCatching {
                animeCubeJson.readValue("\"" + match.groupValues[1] + "\"", String::class.java)
            }.getOrNull()
        }.joinToString("\n")
    }

    private fun lastJsonString(text: String, key: String): String? {
        val pattern = Regex("\"" + Regex.escape(key) + "\":\"([^\"]*)\"")
        return pattern.findAll(text).lastOrNull()?.groupValues?.get(1)
            ?.takeIf(String::isNotBlank)
    }

    /**
     * The homepage's Schedule cards are RSC upcoming records, not watch links.
     * Read their actual animeCode/title/cover from the server payload so
     * upcoming titles are not lost or replaced by duplicate Recently Updated cards.
     */
    private fun upcomingCards(html: String, entries: List<CatalogEntry>): List<SearchResponse> {
        val decoded = rscText(html)
        val markers = Regex("\"upcoming\":\\{").findAll(decoded)
        val out = linkedMapOf<String, SearchResponse>()
        for (marker in markers) {
            val start = (marker.range.first - 25000).coerceAtLeast(0)
            val before = decoded.substring(start, marker.range.first)
            val code = lastJsonString(before, "animeCode") ?: lastJsonString(before, "id") ?: continue
            val title = lastJsonString(before, "title") ?: continue
            val posterFromPage = lastJsonString(before, "coverImage")
            val entry = entries.firstOrNull { it.code == code }
            val target = mainUrl + "/title/" + code
            val type = if (entry?.cardKind.equals("movie", true)) TvType.AnimeMovie else TvType.Anime
            val poster = entry?.poster ?: posterFromPage
            out.putIfAbsent(target.lowercase(), newAnimeSearchResponse(title, target, type) {
                posterUrl = poster
                addDubStatus(dubExist = false, subExist = true)
            })
        }
        return out.values.toList()
    }

    /**
     * CloudStream must still receive usable cards if the JSON catalogue endpoint
     * is unavailable to the app's HTTP client. The public /catalog page links to
     * real watch routes; resolve those through the site's own context endpoint.
     */
    private suspend fun catalogueFallback(): List<SearchResponse> = runCatching {
        val response = app.get(
            mainUrl + "/catalog",
            headers = headers + mapOf("Accept" to "text/html,application/xhtml+xml"),
            timeout = 25
        )
        cards(response.document, mainUrl + "/catalog", emptyList())
    }.getOrDefault(emptyList())

    private fun route(data: String, page: Int): String =
        when (data) {
            "latest", "schedule" -> if (page == 1) mainUrl + "/" else mainUrl + "/?page=" + page
            else -> mainUrl + "/catalog"
        }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val entries = animeCubeCatalog()
        if (request.data == "catalogue") {
            val all = catalogueResponse(entries).ifEmpty { catalogueFallback() }
            val items = all.drop((page - 1).coerceAtLeast(0) * 24).take(24)
            return newHomePageResponse(request.name, items, hasNext = all.size > page * 24)
        }

        val url = route(request.data, page)
        val document = runCatching {
            app.get(url, headers = headers, timeout = 25).document
        }.getOrNull() ?: return newHomePageResponse(
            request.name, catalogueResponse(entries).ifEmpty { catalogueFallback() }, hasNext = false
        )
        if (request.data == "schedule") {
            val scheduled = upcomingCards(document.html(), entries)
            return newHomePageResponse(
                request.name, scheduled.ifEmpty { catalogueResponse(entries).ifEmpty { catalogueFallback() } },
                hasNext = false
            )
        }
        val root = section(document, listOf("Recently Updated"))
        val parsedItems = cards(root, url, entries)
        val items = parsedItems.ifEmpty { catalogueResponse(entries).ifEmpty { catalogueFallback() } }
        val nextLinks = document.select("a[rel=next][href],a[aria-label*=Next][href],a[title*=Next][href]")
        val hasNext = nextLinks.any { anchor ->
            val next = abs(anchor.attr("href"), url) ?: return@any false
            next != url
        }
        return newHomePageResponse(request.name, items, hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val normalized = query.trim()
        val entries = animeCubeCatalog()
        return catalogueResponse(entries.filter { entry ->
            entry.title.contains(normalized, true) ||
                entry.aliases.any { it.contains(normalized, true) }
        }).take(60)
    }

    override suspend fun quickSearch(query: String) = search(query)

    private suspend fun animeCubeContext(episodeCode: String): JsonNode? {
        if (!episodeCode.matches(Regex("[A-Za-z0-9_-]{4,}"))) return null
        val response = runCatching {
            app.get(
                mainUrl + "/api/watch/" + episodeCode + "/context",
                headers = headers + mapOf("Accept" to "application/json"),
                timeout = 25
            ).text
        }.getOrNull() ?: return null
        val envelope = runCatching { animeCubeJson.readTree(response) }.getOrNull() ?: return null
        if (!envelope.path("success").asBoolean(false)) return null
        return envelope.path("data").takeIf { it.isObject && !it.path("anime").isMissingNode }
    }

    override suspend fun load(url: String): LoadResponse? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val path = uri.path.orEmpty().trimEnd('/')
        val isWatch = path.startsWith("/watch/")
        val isTitle = path.startsWith("/title/")
        if (!isWatch && !isTitle) return null

        val code = path.substringAfterLast("/")
        val entry = if (isTitle) animeCubeCatalog().firstOrNull { it.code == code } else null
        if (isTitle && entry == null) return null

        val episodeCode = if (isWatch) code else entry?.latestWatchCode ?: entry?.primaryWatchCode
        if (episodeCode.isNullOrBlank()) {
            val noEpisodeEntry = entry ?: return null
            return newTvSeriesLoadResponse(noEpisodeEntry.title, url, TvType.Anime, emptyList()) {
                posterUrl = noEpisodeEntry.poster
            }
        }
        val dto = animeCubeContext(episodeCode) ?: return null
        val anime = dto.path("anime")
        val title = anime.path("title").asText(entry?.title.orEmpty()).ifBlank { entry?.title.orEmpty() }
        if (title.isBlank()) return null
        val animeCode = anime.path("animeCode").asText(entry?.code.orEmpty())
        val poster = anime.path("coverImage").asText().takeIf { it.startsWith("http") } ?: entry?.poster
        val plot = anime.path("description").asText().takeIf(String::isNotBlank)

        val episodesByCode = linkedMapOf<String, EpisodeEntry>()
        val groups = dto.path("episodeGroups")
        if (groups.isArray) {
            for (group in groups) {
                val season = group.path("officialSeasonNumber").takeUnless { it.isMissingNode || it.isNull }
                    ?.asInt()?.takeIf { it > 0 }
                val episodes = group.path("episodes")
                if (!episodes.isArray) continue
                for (episodeNode in episodes) {
                    val episodeCodeValue = episodeNode.path("episodeCode").asText().trim()
                    val number = episodeNode.path("number").asInt(-1)
                    if (episodeCodeValue.isBlank() || number < 0) continue
                    val episodeTitle = episodeNode.path("title").asText().ifBlank { "Episode " + number }
                    episodesByCode.putIfAbsent(
                        episodeCodeValue,
                        EpisodeEntry(episodeCodeValue, number, episodeTitle, season)
                    )
                }
            }
        }

        val episodes = episodesByCode.values
            .sortedWith(compareBy<EpisodeEntry>({ it.season ?: 0 }, { it.number }, { it.code }))
            .map { episodeEntry ->
                newEpisode(mainUrl + "/watch/" + episodeEntry.code) {
                    name = episodeEntry.title
                    episode = episodeEntry.number
                    season = episodeEntry.season
                    posterUrl = poster
                }
            }

        val isMovie = anime.path("cardKind").asText(entry?.cardKind.orEmpty()).equals("movie", true) ||
            (episodes.size == 1 && groups.firstOrNull()?.path("episodes")?.firstOrNull()?.path("contentKind")?.asText() == "movie")
        if (isMovie) {
            val movieCode = episodesByCode.keys.firstOrNull() ?: episodeCode
            return newMovieLoadResponse(title, url, TvType.AnimeMovie, mainUrl + "/watch/" + movieCode) {
                posterUrl = poster
                this.plot = plot
            }
        }

        if (episodes.isEmpty()) {
            val current = dto.path("currentEpisodeCode").asText(episodeCode)
            return newTvSeriesLoadResponse(title, mainUrl + "/title/" + animeCode, TvType.Anime,
                listOf(newEpisode(mainUrl + "/watch/" + current) {
                    name = "Episode"
                    posterUrl = poster
                })
            ) {
                posterUrl = poster
                this.plot = plot
            }
        }

        return newTvSeriesLoadResponse(title, mainUrl + "/title/" + animeCode, TvType.Anime, episodes) {
            posterUrl = poster
            this.plot = plot
        }
    }

    private fun animeCubeObf(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * The current site client calls /api/watch/{episodeCode}/sources. Its "d"
     * payload is AES-GCM encrypted with SHA-256(X-Obf), not the retired
     * /api/anime-sources-versions registry.
     */
    private fun animeCubeDecrypt(value: String, obf: String): String {
        val key = MessageDigest.getInstance("SHA-256").digest(obf.toByteArray(Charsets.UTF_8))
        val raw = Base64.decode(value, Base64.DEFAULT)
        require(raw.size > 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        return String(cipher.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
    }

    private suspend fun animeCubeSources(episodeCode: String): JsonNode? {
        if (!episodeCode.matches(Regex("[A-Za-z0-9_-]{4,}"))) return null
        val obf = animeCubeObf()
        val response = runCatching {
            app.get(
                mainUrl + "/api/watch/" + episodeCode + "/sources",
                headers = headers + mapOf("X-Obf" to obf, "Accept" to "application/json"),
                timeout = 30
            ).text
        }.getOrNull() ?: return null
        val envelope = runCatching { animeCubeJson.readTree(response) }.getOrNull() ?: return null
        if (!envelope.path("success").asBoolean(false)) return null
        val encrypted = envelope.path("data").path("d").asText().takeIf(String::isNotBlank)
        val decoded = if (encrypted != null) {
            runCatching { animeCubeDecrypt(encrypted, obf) }.getOrNull() ?: return null
        } else {
            envelope.path("data").toString()
        }
        val payload = runCatching { animeCubeJson.readTree(decoded) }.getOrNull() ?: return null
        return payload.takeIf { it.path("sources").isArray }
    }

    private suspend fun emitDirect(raw: String, referer: String, callback: (ExtractorLink) -> Unit) {
        val url = abs(raw, referer) ?: return
        val quality = Regex("(2160|1440|1080|720|540|480)")
            .find(url)?.groupValues?.get(1)?.toIntOrNull() ?: Qualities.Unknown.value
        val type = if (url.substringBefore("?").contains(".m3u8", true)) {
            ExtractorLinkType.M3U8
        } else {
            ExtractorLinkType.VIDEO
        }
        callback(newExtractorLink(name, "AnimeCube " + if (quality > 0) quality.toString() + "p" else "Auto", url, type) {
            this.referer = referer
            this.quality = quality
            this.headers = mapOf("Referer" to referer, "User-Agent" to this@AnimeCubeProvider.headers.getValue("User-Agent"))
        })
    }

    /**
     * AnimeCube Dailymotion uploads are embed-restricted. Resolve the private ID
     * through Dailymotion's GEO endpoint using the exact AnimeCube watch page as
     * embedder, then emit media playlists (not the cross-host master playlist).
     * This preserves the audio-bearing HLS variant and its required request headers.
     */
    private suspend fun emitAnimeCubeDailymotion(
        privateId: String,
        embedder: String,
        qualityHint: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (privateId.isBlank()) return false
        val geoReferer = "https://geo.dailymotion.com/"
        val userAgent = headers.getValue("User-Agent")
        val requestHeaders = mapOf("User-Agent" to userAgent, "Referer" to geoReferer)
        val encodedId = URLEncoder.encode(privateId, "UTF-8")
        val encodedEmbedder = URLEncoder.encode(embedder, "UTF-8")
        val geoUrl = "https://geo.dailymotion.com/video/$encodedId.json?legacy=true&embedder=$encodedEmbedder"
        val geoText = runCatching {
            app.get(geoUrl, headers = requestHeaders, timeout = 25).text
        }.getOrNull() ?: return false
        val geo = runCatching { animeCubeJson.readTree(geoText) }.getOrNull() ?: return false
        if (geo.has("error")) return false
        // The GEO response carries the site's actual subtitle tracks. The
        // private-ID route must emit them too; otherwise the successful custom
        // HLS path bypasses the shared resolver's subtitle discovery.
        val subtitleEnvelope = geo.path("subtitles")
        // Dailymotion's GEO response has used both the legacy flat
        // {language: { urls: [...] }} layout and the newer
        // {data: {language: {label, urls: [...]}}, enable: ...} layout.
        // Read the actual language map in either shape; iterating the newer
        // envelope directly silently drops every subtitle track.
        val subtitleGroups = subtitleEnvelope.path("data")
            .takeIf { it.isObject } ?: subtitleEnvelope
        if (subtitleGroups.isObject) {
            val groups = subtitleGroups.fields()
            while (groups.hasNext()) {
                val group = groups.next()
                val entry = group.value
                val language = entry.path("label").asText()
                    .takeIf(String::isNotBlank) ?: entry.path("language").asText()
                    .takeIf(String::isNotBlank) ?: group.key
                val urls = entry.path("urls")
                if (urls.isArray) {
                    urls.forEach { node ->
                        val subtitleUrl = node.asText().takeIf { it.startsWith("http", true) }
                            ?: return@forEach
                        subtitleCallback(newSubtitleFile(language, subtitleUrl) {
                            this.headers = requestHeaders
                        })
                    }
                } else {
                    val singleUrl = entry.path("url").asText()
                        .takeIf { it.startsWith("http", true) }
                    if (singleUrl != null) {
                        subtitleCallback(newSubtitleFile(language, singleUrl) {
                            this.headers = requestHeaders
                        })
                    }
                }
            }
        }
        val master = geo.path("qualities").path("auto").firstOrNull()
            ?.path("url")?.asText()?.takeIf { it.startsWith("http") } ?: return false

        val masterText = runCatching {
            app.get(master, headers = requestHeaders, timeout = 25).text
        }.getOrNull().orEmpty()
        // Keep the master playlist intact. Dailymotion can declare audio-only
        // renditions in EXT-X-MEDIA:TYPE=AUDIO entries and connect them to video
        // variants with AUDIO="...". Emitting a child variant URI discards those
        // declarations, which makes CloudStream play silent video for these
        // embed-authorized/private-ID uploads. ExoPlayer must receive the master.
        val lines = masterText.lineSequence().map(String::trim).toList()
        val heights = lines.filter { it.startsWith("#EXT-X-STREAM-INF", true) }
            .mapNotNull { line ->
                Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE)
                    .find(line)?.groupValues?.get(1)?.toIntOrNull()
            }
        val hinted = Regex("""\d{3,4}""").find(qualityHint.orEmpty())
            ?.value?.toIntOrNull()
        val quality = heights.maxOrNull() ?: hinted ?: Qualities.Unknown.value
        callback(newExtractorLink(
            name,
            "AnimeCube Dailymotion " + if (quality > 0) "${quality}p" else "Auto",
            master,
            ExtractorLinkType.M3U8
        ) {
            this.referer = geoReferer
            this.quality = quality
            this.headers = requestHeaders
        })
        // A master without a separate audio group is still the correct HLS entry
        // point; audio may be muxed into its selected media playlist.
        return true
    }

    /** Collect the site's real private Dailymotion IDs without replacing other player paths. */
    private fun animeCubeDailymotionCandidates(payload: JsonNode): List<Pair<String, String?>> {
        val found = linkedMapOf<String, String?>()
        fun visit(node: JsonNode) {
            if (node.isArray) {
                node.forEach(::visit)
                return
            }
            if (!node.isObject) return
            val platform = node.path("platform").asText().lowercase()
            val privateId = node.path("privateId").asText().ifBlank { node.path("private_id").asText() }
            val videoId = node.path("videoId").asText().ifBlank { node.path("video_id").asText() }
            // The current sources API can omit its platform/type label while
            // still returning the embed-authorized private Dailymotion ID.
            // A k-prefixed privateId is authoritative on its own; public IDs
            // are accepted only when the source explicitly identifies Dailymotion.
            // Prefer an explicit privateId even when the API omits its platform
            // label or the identifier does not use the usual k-prefix. When a
            // platform is present, also accept its public videoId as a GEO fallback.
            val id = privateId.takeIf { it.isNotBlank() }
                ?: if (platform == "dailymotion" || platform == "dm") videoId else ""
            if (id.isNotBlank()) {
                val quality = node.path("quality").asText().takeIf(String::isNotBlank)
                found.putIfAbsent(id, quality)
            }
            val fields = node.fields()
            while (fields.hasNext()) {
                val value = fields.next().value
                if (value.isContainerNode) visit(value)
            }
        }
        visit(payload)
        return found.map { it.key to it.value }
    }

    /** Extract Dailymotion IDs from real player URLs found in API or page markup. */
    private fun animeCubeDailymotionUrlCandidates(urls: Set<String>): List<Pair<String, String?>> {
        val ids = linkedSetOf<String>()
        val pattern = Regex("""(?i)(?:dailymotion\.com|geo\.dailymotion\.com)/(?:embed/video/|video/)([a-z0-9]+)""")
        urls.forEach { url ->
            pattern.find(url)?.groupValues?.get(1)?.let { id ->
                if (id.isNotBlank()) ids.add(id)
            }
        }
        return ids.map { it to null }
    }

    /** Collect real player URLs exposed directly by the watch HTML and its inline scripts. */
    private fun animeCubePageCandidates(html: String, page: String): Pair<Set<String>, Set<String>> {
        val direct = linkedSetOf<String>()
        val embeds = linkedSetOf<String>()
        fun add(raw: String?) {
            val url = raw?.trim()?.replace("\\/", "/")?.replace("&amp;", "&") ?: return
            val absolute = abs(url, page) ?: return
            val lower = absolute.lowercase()
            when {
                Regex("""(?i)\.(?:m3u8|mp4|pmp4|m4v|webm)(?:[?#].*)?$""").containsMatchIn(absolute) -> direct.add(absolute)
                listOf("dailymotion.com", "geo.dailymotion.com", "rumble.com", "youtube.com", "youtu.be",
                    "anex", "streamtape", "mixdrop", "mp4upload", "ok.ru", "streamwish", "vidhide",
                    "/embed/", "/player/").any { lower.contains(it) } -> embeds.add(absolute)
            }
        }
        val document = runCatching { org.jsoup.Jsoup.parse(html, page) }.getOrNull()
        document?.select("iframe[src], video[src], video source[src], source[src], embed[src], object[data], [data-embed-url], [data-video-url], [data-player-url], [data-src]")
            ?.forEach { element ->
                listOf("src", "data", "data-embed-url", "data-video-url", "data-player-url", "data-src")
                    .forEach { key -> element.attr(key).takeIf(String::isNotBlank)?.let(::add) }
            }
        val decoded = html.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
        val urlPattern = Regex("""(?i)https?://[^\s"'<>\\]+""")
        urlPattern.findAll(decoded).forEach { match ->
            add(match.value.trimEnd(')', ']', '}', ',', ';'))
        }
        val dailymotionIds = Regex("""(?i)(?:dailymotion\.com/video/|[?&]video=)([a-z0-9]+)""")
        dailymotionIds.findAll(decoded).forEach { match ->
            embeds.add("https://www.dailymotion.com/video/" + match.groupValues[1])
        }
        return direct to embeds
    }

    /** Recursively inspect source DTO variants; only known URL fields are accepted. */
    private fun animeCubeSourceCandidates(payload: JsonNode): Pair<Set<String>, Set<String>> {
        val direct = linkedSetOf<String>()
        val embeds = linkedSetOf<String>()
        val urlKeys = setOf("url", "embedurl", "embed_url", "file", "src", "videourl", "video_url",
            "playurl", "play_url", "iframe", "iframeurl", "iframe_url", "link")
        fun visit(node: JsonNode) {
            if (node.isArray) {
                node.forEach(::visit)
                return
            }
            if (!node.isObject) return
            val platform = node.path("platform").asText().lowercase()
            val videoId = node.path("videoId").asText().ifBlank { node.path("video_id").asText() }
            val privateId = node.path("privateId").asText().ifBlank { node.path("private_id").asText() }
            // AnimeCube's Dailymotion uploads are private/unlisted: videoId can
            // resolve to a "Private Video" page, while privateId is the playable
            // k-prefixed identifier. Prefer it whenever the API supplies it.
            val id = if (platform == "dailymotion" || platform == "dm") {
                privateId.ifBlank { videoId }
            } else {
                videoId.ifBlank { privateId }
            }
            when (platform) {
                "dailymotion", "dm" -> if (id.isNotBlank()) embeds.add("https://www.dailymotion.com/video/" + id)
                "rumble" -> if (id.isNotBlank()) embeds.add("https://rumble.com/embed/" + if (id.startsWith("v", true)) id else "v$id")
                "youtube", "yt" -> if (id.isNotBlank()) embeds.add("https://www.youtube.com/watch?v=" + id)
            }
            val fields = node.fields()
            while (fields.hasNext()) {
                val field = fields.next()
                val key = field.key.lowercase()
                val value = field.value
                if (key in urlKeys && value.isTextual) {
                    val raw = value.asText()
                    if (raw.startsWith("http", true) || raw.startsWith("//") || raw.startsWith("/")) {
                        val absolute = abs(raw, mainUrl) ?: continue
                        if (Regex("""(?i)\.(?:m3u8|mp4|pmp4|m4v|webm)(?:[?#].*)?$""").containsMatchIn(absolute)) direct.add(absolute)
                        else embeds.add(absolute)
                    }
                } else if (value.isContainerNode) visit(value)
            }
        }
        visit(payload)
        return direct to embeds
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val page = abs(data) ?: return false
        val episodeCode = runCatching { URI(page).path.substringAfterLast("/") }.getOrNull()
            ?.takeIf { URI(page).path.startsWith("/watch/") } ?: return false

        val pageResponse = app.get(page, headers = headers, timeout = 25)
        com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(pageResponse.text, page, subtitleCallback)

        val direct = linkedSetOf<String>()
        val embeds = linkedSetOf<String>()
        val dailymotionSources = mutableListOf<Pair<String, String?>>()

        // API source registry is primary, but HTML and inline Next/player payloads
        // are independent real discovery paths and must still run if the API fails.
        animeCubeSources(episodeCode)?.let { payload ->
            val (apiDirect, apiEmbeds) = animeCubeSourceCandidates(payload)
            direct.addAll(apiDirect)
            embeds.addAll(apiEmbeds)
            val privateCandidates = animeCubeDailymotionCandidates(payload)
            dailymotionSources.addAll(privateCandidates)
            // Keep the ordinary CloudStream extractor as a fallback if the
            // GEO private-ID endpoint is temporarily unavailable.
            privateCandidates.forEach { (id, _) ->
                embeds.add("https://www.dailymotion.com/video/$id")
            }
        }
        val (pageDirect, pageEmbeds) = animeCubePageCandidates(pageResponse.text, page)
        direct.addAll(pageDirect)
        embeds.addAll(pageEmbeds)

        // Some episode records expose only a player URL (rather than structured
        // platform/privateId fields). Try the same site-authorized GEO path for
        // Dailymotion IDs extracted from those actual URLs before native fallback.
        dailymotionSources.addAll(animeCubeDailymotionUrlCandidates(embeds))
        val uniqueDailymotionSources = dailymotionSources.distinctBy { it.first }

        direct.forEach { emitDirect(it, page, callback) }
        // Prefer AnimeCube's embed-authorized Dailymotion GEO HLS variants. If
        // this site-specific route fails, retain the original native extractor
        // candidate below as a fallback; all other real players remain untouched.
        var emittedDailymotion = false
        for ((privateId, quality) in uniqueDailymotionSources) {
            val emitted = emitAnimeCubeDailymotion(privateId, page, quality, subtitleCallback) { callback(it) }
            emittedDailymotion = emittedDailymotion || emitted
            if (emitted) embeds.remove("https://www.dailymotion.com/video/$privateId")
        }
        if (!emittedDailymotion) {
            emittedDailymotion = com.crazyslasher.common.DailymotionPrivateIdResolver.resolveFromHtml(
                pageResponse.text, page, subtitleCallback, callback
            )
        }
        val resolved = com.crazyslasher.common.CloudStreamLinkResolver.resolveCandidatesBounded(
            embeds.toList(),
            subtitleCallback,
            callback,
            maxConcurrent = 4
        ) { candidate, subtitles, links ->
            com.crazyslasher.common.CloudStreamLinkResolver.loadExtractorWithEmission(
                candidate,
                referer = page,
                subtitleCallback = subtitles,
                callback = links
            )
        }
        return direct.isNotEmpty() || emittedDailymotion || resolved
    }
}
