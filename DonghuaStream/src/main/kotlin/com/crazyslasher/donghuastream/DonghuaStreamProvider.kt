package com.crazyslasher.donghuastream

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.crazyslasher.common.CloudStreamLinkResolver
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.Base64

class DonghuaStreamProvider : MainAPI() {
    override var mainUrl = "https://donghuastream.org"
    override var name = "DonghuaStream"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.OVA, TvType.Movie)

    override val mainPage = listOf(
        MainPageData("Hot Series Update", "hot", false),
        MainPageData("Latest Release", "latest", false),
        MainPageData("Recommendation", "recommendation", false),
        MainPageData("New Series", "new", false)
    )

    private fun absolute(raw: String, base: String = mainUrl): String? {
        val value = raw.trim()
        if (value.isBlank() || value.startsWith("javascript:", true) ||
            value.startsWith("data:", true) || value.startsWith("#")) return null
        return runCatching { URI(base).resolve(value).toString() }
            .getOrNull()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun cleanTitle(raw: String): String = raw
        .replace(Regex("""(?i)^\s*(?:ONA|TV|Movie|Special)\s*"""), "")
        .replace(Regex("""(?i)\s*(?:episode|ep)\s*#?\s*\d+(?:\.\d+)?\s*(?:multiple subtitles?|english sub)?\s*$"""), "")
        .replace(Regex("""(?i)\s*(?:multiple subtitles?|good sub|4k|download link)\s*"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    private fun episodeNumber(url: String, label: String = ""): Double? {
        val pattern = Regex("""(?i)(?:episode|ep)[-\s_]*(\d+(?:\.\d+)?)""")
        return pattern.find(label)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            ?: pattern.find(url)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
    }

    private fun seriesUrl(raw: String, base: String): String? {
        val resolved = absolute(raw, base) ?: return null
        val path = runCatching { URI(resolved).path.orEmpty() }.getOrDefault("")
        if (path.startsWith("/anime/") || path.startsWith("/series/")) {
            return resolved.substringBefore("#").substringBefore("?")
        }
        val slug = path.trimEnd('/').substringAfterLast('/')
        val seriesSlug = slug.replace(
            Regex("""(?i)-episode-\d+(?:\.\d+)?(?:-[a-z0-9-]+)?$"""), ""
        ).trim('-')
        if (seriesSlug == slug || seriesSlug.isBlank()) return null
        return absolute("/anime/$seriesSlug/", resolved)
    }

    private fun poster(element: Element?, base: String): String? {
        val image = element?.selectFirst("img") ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { image.attr(it).trim().takeIf(String::isNotBlank) }
            ?: return null
        return absolute(raw, base)
    }

    private fun decodePlayerOption(raw: String, base: String): List<String> {
        val token = raw.trim()
        if (token.length < 24 || !token.matches(Regex("""[A-Za-z0-9_+/=-]+"""))) return emptyList()
        val padded = token + "=".repeat((4 - token.length % 4) % 4)
        val decoded = runCatching {
            Base64.getDecoder().decode(padded).toString(Charsets.UTF_8)
        }.getOrElse {
            runCatching { Base64.getUrlDecoder().decode(padded).toString(Charsets.UTF_8) }
                .getOrNull() ?: return emptyList()
        }
        if (!decoded.contains("<iframe", true) && !decoded.contains("<video", true) &&
            !decoded.contains("<source", true) && !decoded.contains("src=", true)) return emptyList()
        return Jsoup.parse(decoded, base).select("iframe[src],video[src],source[src],embed[src]")
            .mapNotNull { absolute(it.attr("src"), base) }
            .filterNot { it.contains("odysee.com", true) }
            .distinct()
    }

    private fun cards(document: org.jsoup.nodes.Document, pageUrl: String): List<SearchResponse> {
        val anchors = document.select(
            "a[href*='/anime/'],a[href*='/series/'],a[href*='-episode-']"
        )
        val output = linkedMapOf<String, SearchResponse>()
        for (anchor in anchors) {
            val href = seriesUrl(anchor.attr("href"), pageUrl) ?: continue
            val container = anchor.closest("article,.bs,.bsx,.item,.anime-card,.post")
                ?: anchor.parent()
            val image = container?.selectFirst("img")
            val rawTitle = anchor.attr("title").ifBlank { image?.attr("alt").orEmpty() }
                .ifBlank { container?.selectFirst(".tt,.title,.entry-title,h2,h3")?.text().orEmpty() }
                .ifBlank { anchor.text() }
            val title = cleanTitle(rawTitle)
            if (title.isBlank() || title.length > 160) continue
            if (output.containsKey(href)) continue
            output[href] = newAnimeSearchResponse(title, href) {
                posterUrl = poster(container, pageUrl)
                addDubStatus(dubExist = false, subExist = true)
            }
        }
        return output.values.toList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
        val html = app.get("$mainUrl/", referer = mainUrl).text
        val doc = Jsoup.parse(html, mainUrl)
        val sectionName = request.name
        val heading = doc.select("h1,h2,h3,h4,.section-title,.widget-title").firstOrNull {
            it.text().trim().equals(sectionName, true)
        }
        val sectionDoc = if (heading == null) doc else {
            val wrapper = heading.parents().firstOrNull { parent ->
                parent.select("a[href*='-episode-'],a[href*='/anime/'],a[href*='/series/']").size >= 2
            }
            wrapper ?: heading.parent() ?: doc
        }
        val results = cards(sectionDoc, mainUrl)
        return newHomePageResponse(request.name, results, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val urls = listOf("$mainUrl/?s=$encoded", "$mainUrl/search?q=$encoded", "$mainUrl/anime/?s=$encoded")
        for (searchUrl in urls) {
            val results = runCatching {
                cards(app.get(searchUrl, referer = mainUrl).document, searchUrl)
            }.getOrDefault(emptyList())
            if (results.isNotEmpty()) return results.distinctBy { it.url }
        }
        return emptyList()
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = absolute(url) ?: return null
        val page = app.get(pageUrl, referer = mainUrl)
        var doc = page.document
        val path = runCatching { URI(pageUrl).path.orEmpty() }.getOrDefault("")
        val isEpisodePage = episodeNumber(path) != null
        val seriesAnchor = doc.select("a[href*='/anime/'],a[href*='/series/']").firstOrNull()
        val derivedSeries = seriesUrl(pageUrl, pageUrl)
        val archiveUrl = when {
            path.startsWith("/anime/") || path.startsWith("/series/") -> pageUrl
            else -> absolute(seriesAnchor?.attr("href").orEmpty(), pageUrl) ?: derivedSeries
        }

        if (isEpisodePage && archiveUrl != null && archiveUrl != pageUrl) {
            val archive = runCatching { app.get(archiveUrl, referer = pageUrl).document }.getOrNull()
            if (archive != null && archive.select("a[href*='episode-']").isNotEmpty()) doc = archive
        }

        val rawTitle = doc.selectFirst("h1.entry-title,h1.post-title,h1")?.text()?.trim()
            ?.takeIf(String::isNotBlank)
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
                ?.takeIf(String::isNotBlank)
            ?: return null
        val title = cleanTitle(rawTitle)
        val posterUrl = absolute(
            doc.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(), archiveUrl ?: pageUrl
        ) ?: poster(doc.selectFirst(".poster,.anime-poster,.series-poster"), archiveUrl ?: pageUrl)
        val plot = doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
            ?.takeIf(String::isNotBlank)
            ?: doc.selectFirst(".description,.synopsis,.entry-content")?.text()?.trim()
                ?.takeIf(String::isNotBlank)

        val episodeAnchors = doc.select("a[href*='-episode-'],a[href*='/episode/']")
        val episodes = episodeAnchors.mapNotNull { anchor ->
            val episodeUrl = absolute(anchor.attr("href"), archiveUrl ?: pageUrl) ?: return@mapNotNull null
            val number = episodeNumber(episodeUrl, anchor.text()) ?: return@mapNotNull null
            if (number < 0) return@mapNotNull null
            newEpisode(episodeUrl) {
                name = "Episode ${number.toInt()}" + if (number % 1.0 != 0.0) ".${(number % 1.0) * 10}" else ""
                episode = number.toInt()
                season = 1
            }
        }.distinctBy { it.data }.sortedBy { episodeNumber(it.data). ?: Double.MAX_VALUE }

        val finalTitle = if (isEpisodePage && archiveUrl != null) {
            cleanTitle(seriesAnchor?.text().orEmpty()).ifBlank {
                cleanTitle(rawTitle.replace(Regex("""(?i)\s*(?:episode|ep)\s*#?\s*\d+.*$"""), ""))
            }
        } else title

        return newAnimeLoadResponse(finalTitle, archiveUrl ?: pageUrl, TvType.Anime) {
            posterUrl = posterUrl
            this.plot = plot
            addEpisodes(DubStatus.Subbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val watchUrl = absolute(data) ?: return false
        val response = app.get(watchUrl, referer = mainUrl)
        val doc = response.document
        val candidates = linkedSetOf<String>()

        // The site's Dark Player is treated as a player wrapper, not as an assumed
        // media host. Follow only player/server controls and embedded media URLs.
        val playerNodes = doc.select(
            "iframe[src],video[src],video source[src],source[src]," +
                "[data-src],[data-url],[data-embed],[data-lazy-src]," +
                "a[href*='player'],a[href*='dark'],button[onclick],a[onclick],select option," +
                ".server a,.servers a,.player a,[data-server],[data-player],.dark-player"
        )
        for (node in playerNodes) {
            val context = (node.attr("id") + " " + node.attr("class") + " " +
                node.parent()?.attr("id").orEmpty() + " " + node.parent()?.attr("class").orEmpty() +
                " " + node.text()).lowercase(Locale.ROOT)
            val raw = listOf("src", "data-src", "data-url", "data-embed", "data-lazy-src", "value", "href")
                .firstNotNullOfOrNull { key -> node.attr(key).takeIf(String::isNotBlank) }
            if (node.tagName() == "option") {
                decodePlayerOption(node.attr("value"), watchUrl).forEach(candidates::add)
            }
            val encodedPayload = raw?.matches(Regex("""[A-Za-z0-9_+/=-]{32,}""")) == true
            val resolved = if (encodedPayload) null else raw?.let { absolute(it, watchUrl) }
            val isPlayerFrame = node.tagName() == "iframe" && resolved != null &&
                (context.contains("player") || context.contains("dark") || context.contains("server") ||
                    resolved.contains("/embed/", true) || resolved.contains("/player/", true) ||
                    resolved.contains("dark", true))
            if (resolved != null && !resolved.contains("odysee.com", true) &&
                (context.contains("player") || context.contains("dark") || context.contains("server") ||
                    node.tagName() in listOf("video", "source") || isPlayerFrame)) {
                candidates.add(resolved)
            }
            val onclick = node.attr("onclick")
            Regex("""https?://[^'""\s)]+""").findAll(onclick).forEach { match ->
                absolute(match.value, watchUrl)?.takeUnless { it.contains("odysee.com", true) }?.let(candidates::add)
            }
        }

        // Some Dark Player builds keep their source URL in inline script/config data.
        for (script in doc.select("script:not([src])")) {
            val body = script.data().ifBlank { script.html() }
            if (!Regex("""(?i)(dark|player|iframe|video|source|embed|m3u8|mp4)""").containsMatchIn(body)) continue
            Regex("""(?i)(?:https?:)?//[^'""\s<>]+""").findAll(body).forEach { match ->
                val scriptUrl = absolute(match.value, watchUrl) ?: return@forEach
                if (!scriptUrl.contains("odysee.com", true) &&
                    (scriptUrl.contains("/embed/", true) || scriptUrl.contains("/player/", true) ||
                        scriptUrl.contains("dark", true))) {
                    candidates.add(scriptUrl)
                }
            }
        }

        var emitted = false
        for (candidate in candidates) {
            if (candidate == watchUrl || candidate.startsWith("javascript:")) continue
            val directType = when {
                candidate.contains(".m3u8", true) -> ExtractorLinkType.M3U8
                candidate.contains(".mp4", true) -> ExtractorLinkType.VIDEO
                else -> null
            }
            if (directType != null) {
                callback(newExtractorLink(name, "Dark Player", candidate, directType) {
                    referer = watchUrl
                    quality = Qualities.Unknown.value
                })
                emitted = true
            } else if (!candidate.contains("odysee.com", true)) {
                var resolved = runCatching {
                    CloudStreamLinkResolver.loadExtractorWithEmission(
                        candidate, watchUrl, subtitleCallback, callback
                    )
                }.getOrDefault(false)

                // Dark Player can be a wrapper page rather than a media URL.
                // Follow one explicit player layer and resolve only its real media/player children.
                if (!resolved && (candidate.contains("dark", true) ||
                        candidate.contains("player", true) || candidate.contains("/embed/", true))) {
                    val nested = runCatching { app.get(candidate, referer = watchUrl).document }.getOrNull()
                    val nestedNodes = nested?.select("iframe[src],video[src],video source[src],source[src],[data-src],[data-url]")
                        .orEmpty()
                    for (nestedNode in nestedNodes) {
                        val nestedRaw = listOf("src", "data-src", "data-url")
                            .firstNotNullOfOrNull { key -> nestedNode.attr(key).takeIf(String::isNotBlank) }
                            ?: continue
                        val nestedUrl = absolute(nestedRaw, candidate) ?: continue
                        if (nestedUrl.contains("odysee.com", true)) continue
                        val nestedType = when {
                            nestedUrl.contains(".m3u8", true) -> ExtractorLinkType.M3U8
                            nestedUrl.contains(".mp4", true) -> ExtractorLinkType.VIDEO
                            else -> null
                        }
                        if (nestedType != null) {
                            callback(newExtractorLink(name, "Dark Player", nestedUrl, nestedType) {
                                referer = candidate
                                quality = Qualities.Unknown.value
                            })
                            resolved = true
                        } else if (CloudStreamLinkResolver.loadExtractorWithEmission(
                                nestedUrl, candidate, subtitleCallback, callback
                            )) {
                            resolved = true
                        }
                    }
                }
                if (resolved) emitted = true
            }
        }
        return emitted
    }
}
