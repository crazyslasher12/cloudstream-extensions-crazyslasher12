package com.crazyslasher.lmanime

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder

class LMANIMEProvider : MainAPI() {
 private fun Element.isCommunityElement():Boolean = closest(
  "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,.sidebar,.widget_recent_comments,nav,footer"
 ) != null

    private fun Element.isPlayerNoise(): Boolean = closest(
        "#comments,.comments-area,.commentlist,.comment-list,.comment,.comment-body,.comment-author,.comment-meta,.comment-content,.comment-form,.wpdiscuz,#wpdcom,.disqus,.avatar,.profile,.user-profile,.user-avatar,.author-avatar,.sidebar,.widget_recent_comments,footer"
    ) != null

    override var mainUrl = "https://lmanime.com"
    override var name = "LMANIME"
    override var lang = "en"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime, TvType.AnimeMovie)

    override val mainPage = listOf(
        MainPageData("Latest Release", "latest", false),
        MainPageData("Popular", "anime/?status=&type=&order=popular", false),
        MainPageData("Ongoing", "ongoing/", false),
        MainPageData("Completed Series", "anime/?status=completed&type=&order=update", false),
        MainPageData("Upcoming", "upcoming/", false),
        MainPageData("Schedule", "schedule/", false),
        MainPageData("Anime List", "anime-list/", false)
    )

    private fun Element.poster(): String? {
        val img = select("img").firstOrNull { !it.isCommunityElement() } ?: return null
        val raw = listOf("data-src", "data-lazy-src", "data-original", "src")
            .firstNotNullOfOrNull { key ->
                img.attr(key).trim().takeIf { it.isNotBlank() && !it.startsWith("data:") }
            } ?: return null
        return fixUrlNull(raw)
    }

    private fun Element.toResult(): SearchResponse? {
        if (isCommunityElement()) return null
        val anchor = if (tagName() == "a") this
            else selectFirst("a.tip, a[itemprop=url], a[href]") ?: return null
        val href = fixUrlNull(anchor.attr("href")) ?: return null
        val titleBlock = anchor.selectFirst("div.tt, div.ttl")
        val title = titleBlock?.let { block ->
            block.ownText().trim().ifBlank { block.text().trim() }
        } ?: anchor.attr("title").ifBlank { anchor.attr("oldtitle") }
        val cleanTitle = title.replace(Regex("(?i)\\s+Episode\\s+\\d+.*$"), "").trim()
        if (cleanTitle.isBlank()) return null

        val badge = anchor.selectFirst("span.epx")?.text()?.trim()
        val displayTitle = if (!badge.isNullOrBlank() &&
            !badge.equals("Ongoing", true) &&
            !badge.equals("Completed", true) &&
            !cleanTitle.contains(badge, true)
        ) "$cleanTitle $badge" else cleanTitle

        val typeText = anchor.selectFirst("div.typez")?.text()?.trim()
        val type = if (typeText.equals("Movie", true)) TvType.AnimeMovie else TvType.Anime
        return newAnimeSearchResponse(displayTitle, href, type) {
            posterUrl = this@toResult.poster()
            addDubStatus(dubExist = false, subExist = true)
        }
    }

    private fun Element.toResults(): List<SearchResponse> {
        val siteCards = select("div.listupd > article a.tip, div.listupd article.bs a[href]")
        val cards = if (siteCards.isNotEmpty()) siteCards else
            select("div.listupd .bsx a[href], div.listupd .bs a[href]")
        return cards.mapNotNull { it.toResult() }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = when (request.data) {
            "latest" -> if (page == 1) "$mainUrl/" else "$mainUrl/page/$page/"
            else -> {
                val path = request.data.trimStart('/')
                if (path.contains("?")) {
                    "$mainUrl/$path" + if (page > 1) "&page=$page" else ""
                } else {
                    "$mainUrl/" + path.trimEnd('/') + "/" + if (page > 1) "page/$page/" else ""
                }
            }
        }
        val document = app.get(target, referer = mainUrl).document

        if (request.data == "latest") {
            val rows = mutableListOf<HomePageList>()
            document.select("div.bixbox").filterNot { it.isCommunityElement() }.forEach { section ->
                val heading = section.selectFirst("h2, h3")?.text()?.trim().orEmpty()
                if (heading.isBlank()) return@forEach

                if (heading.contains("Recommendation", true)) {
                    val tabs = section.select("div.tab-pane")
                    if (tabs.isNotEmpty()) {
                        tabs.forEach { tab ->
                            val tabId = tab.id()
                            val genre = document.selectFirst(".nav-tabs a[href='#$tabId']")
                                ?.text()?.trim()?.takeIf { it.isNotBlank() } ?: "Recommendation"
                            val items = tab.toResults()
                            if (items.isNotEmpty()) rows.add(HomePageList(genre, items))
                        }
                    } else {
                        val items = section.toResults()
                        if (items.isNotEmpty()) rows.add(HomePageList(heading, items))
                    }
                } else {
                    val items = section.toResults()
                    if (items.isNotEmpty()) rows.add(HomePageList(heading, items))
                }
            }
            if (rows.isNotEmpty()) return newHomePageResponse(rows, hasNext = true)
        }

        val items = document.toResults()
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val document = app.get("$mainUrl/page/1/?s=$encoded", referer = mainUrl).document
        return document.toResults()
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun episodeNumber(url: String, label: String): Int? =
        Regex("(?i)(?:episode|ep)[^0-9]*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("(?i)-episode-(\\d+)").find(url)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("^\\s*(\\d+)").find(label)?.groupValues?.get(1)?.toIntOrNull()

    private fun parseEpisodes(document: org.jsoup.nodes.Document): List<Episode> {
        val listLinks = document.select(
            "div.eplister > ul > li > a, #singlepisode .episodelist ul li a, " +
                ".episodelist ul li a, div.bxcl ul li a, .eplister ul li a, " +
                "#episodelist ul li a, #episode-list a[href], .episode-list a[href]"
        )
        val links = listLinks.ifEmpty { document.select("a[href*='-episode-']") }
        return links.mapNotNull { anchor ->
            if (anchor.isCommunityElement()) return@mapNotNull null
            val href = fixUrlNull(anchor.attr("href")) ?: return@mapNotNull null
            if (!href.contains("-episode-", true)) return@mapNotNull null
            val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
            val numberText = anchor.selectFirst(".epl-num")?.text()?.trim()
            val number = numberText?.substringBefore(" ")?.toIntOrNull()
                ?: episodeNumber(href, label)
            newEpisode(href) {
                name = if (number != null) "Episode $number" else label.ifBlank { "Episode ?" }
                episode = number
            }
        }.distinctBy { it.data }
    }

    private fun pageTitle(document: org.jsoup.nodes.Document): String =
        document.selectFirst("h1.entry-title")?.text()?.trim()
            ?: document.selectFirst("h1")?.text()?.trim()
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: "LMANIME"

    private fun poster(document: org.jsoup.nodes.Document): String? {
        val raw = document.select("div.thumb > img, div.limage > img, .bigcontent .thumb img, .single-info .thumb img")
            .firstOrNull { !it.isCommunityElement() }
            ?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            ?: document.selectFirst("meta[property=og:image]")?.attr("content")
        return raw?.takeIf { it.isNotBlank() }?.let { fixUrlNull(it) }
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url, referer = mainUrl).document
        val isEpisode = url.contains("-episode-", true) || document.selectFirst("#singlepisode") != null

        val seriesUrl = if (isEpisode) {
            (document.selectFirst(
                "#singlepisode .headlist .det h2 a, #singlepisode .headlist .det h3 a, " +
                    ".naveps .nvsc a, .navepsx .nvsc a"
            )?.takeUnless { it.isCommunityElement() } ?: document.select("a[href]").firstOrNull {
                !it.isCommunityElement() && it.text().contains("All Episodes", true)
            })?.attr("href")?.let { fixUrl(it) }
                ?.takeIf { it.isNotBlank() && !it.contains("-episode-", true) }
                ?: url.replace(Regex("(?i)-episode-\\d+.*$"), "/")
        } else url

        val seriesDocument = if (seriesUrl != url) {
            runCatching { app.get(seriesUrl, referer = mainUrl).document }.getOrNull() ?: document
        } else document

        val episodes = parseEpisodes(seriesDocument).ifEmpty { parseEpisodes(document) }
        val title = pageTitle(seriesDocument)
            .replace(Regex("(?i)\\s+Episode\\s+\\d+.*$"), "")
            .trim()
        val image = poster(seriesDocument) ?: poster(document)
        val plot = seriesDocument.selectFirst("div.desc.mindes, .bixbox.synp .entry-content, div.desc p")
            ?.text()?.trim()
        val year = Regex("\\b(?:19|20)\\d{2}\\b")
            .find(seriesDocument.select(".single-info .spe span, .bigcontent .infox .spe span").text())
            ?.value?.toIntOrNull()

        if (episodes.isNotEmpty()) {
            return newTvSeriesLoadResponse(title, seriesUrl, TvType.Anime, episodes) {
                posterUrl = image
                this.plot = plot
                if (year != null) this.year = year
            }
        }

        return newMovieLoadResponse(title, url, TvType.AnimeMovie, url) {
            posterUrl = image
            this.plot = plot
            if (year != null) this.year = year
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data, referer = mainUrl).document
        var found = false
        val embedUrls = linkedSetOf<String>()

        // Primary player: LMANIME currently embeds Dailymotion's geo player.
        document.select(
            "#player iframe[src], #player iframe[data-src], .player-embed iframe[src], .player-embed iframe[data-src], " +
                ".video-player iframe[src], .video-player iframe[data-src], iframe[src*='dailymotion'], " +
                "iframe[data-src*='dailymotion']"
        ).filterNot { it.isPlayerNoise() }.forEach { frame ->
            val src = frame.attr("src").ifBlank { frame.attr("data-src") }.trim()
            fixUrlNull(src)?.let { embedUrls.add(it) }
        }

        // The live episode template also publishes free player links beneath
        // explicit English and Multisub headings (for example Vidhide/mp4upload).
        // Read only the links in those language sections; never include paid or
        // unrelated-language downloads.
        val languageHeadings = document.select("h2, h3, h4, h5, h6").filterNot { it.isPlayerNoise() }
        for (heading in languageHeadings) {
            val language = heading.text().trim()
            if (!language.contains("English", true) && !language.contains("Multisub", true) &&
                !language.contains("Multi Sub", true)
            ) continue

            var sibling = heading.nextElementSibling()
            while (sibling != null) {
                if (sibling.tagName() in setOf("h2", "h3", "h4", "h5", "h6")) break
                if (sibling.isPlayerNoise()) {
                    sibling = sibling.nextElementSibling()
                    continue
                }

                val anchors = buildList {
                    if (sibling.tagName() == "a") add(sibling)
                    addAll(sibling.select("a[href]"))
                }
                for (anchor in anchors) {
                    if (anchor.isPlayerNoise()) continue
                    val href = anchor.attr("href").trim()
                    if (href.isBlank() || href == "#" ||
                        href.contains("patreon.com", true) ||
                        anchor.text().contains("paid", true)
                    ) continue
                    fixUrlNull(href)?.let { embedUrls.add(it) }
                }
                sibling = sibling.nextElementSibling()
            }
        }

        // LMANIME's mirror menu stores either a URL or Base64-encoded embed HTML.
        // Prefer English and multisub entries so the extension doesn't return unrelated dubs.
        document.select("select.mirror > option[data-index], ul.mirror a[data-em]").filterNot { it.isPlayerNoise() }.forEach { mirror ->
            val language = mirror.text().trim()
            if (!language.contains("English", true) && !language.contains("Multisub", true)) {
                return@forEach
            }
            val encoded = if (mirror.tagName() == "option") mirror.attr("value")
                else mirror.attr("data-em")
            if (encoded.isBlank()) return@forEach

            val embed = runCatching {
                val mirrorDocument = if (encoded.startsWith("http", true)) {
                    app.get(encoded, referer = data).document
                } else {
                    val html = String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
                    Jsoup.parse(html, mainUrl)
                }
                val element = mirrorDocument.select(
                    "iframe[src], iframe[data-src], meta[itemprop=embedUrl][content]"
                ).firstOrNull { !it.isPlayerNoise() } ?: return@runCatching null
                val raw = if (element.tagName() == "meta") element.attr("content")
                    else element.attr("src").ifBlank { element.attr("data-src") }
                fixUrlNull(raw)
            }.getOrNull()
            if (embed != null) embedUrls.add(embed)
        }

        for (embed in embedUrls) {
            runCatching {
                loadExtractor(embed, data, subtitleCallback) { link ->
                    found = true
                    callback(link)
                }
            }
        }

        document.select("video[src], video source[src]").filterNot { it.isPlayerNoise() }.forEach { element ->
            val src = element.attr("src").trim()
            if (src.isBlank()) return@forEach
            val fixed = fixUrl(src)
            val type = if (fixed.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            callback(newExtractorLink(name, name, fixed, type) { referer = data })
            found = true
        }
        return found
    }
}
