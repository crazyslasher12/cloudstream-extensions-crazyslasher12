package com.crazyslasher.misterdonghua

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import java.net.URI
import kotlinx.coroutines.CancellationException

/**
 * LPlayGo/XFS extractor. Uses the host's own GET page and /dl form flow,
 * including hidden form fields and packed JWPlayer source parsing.
 */
class LPlayGoExtractor : ExtractorApi() {
    override val name = "LPlayGo"
    override val mainUrl = "https://lplaygo.com"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        try {
            val embedUrl = url.trim()
            if (embedUrl.isBlank()) return
            val origin = originOf(embedUrl)
            val pageResponse = app.get(
                embedUrl,
                referer = referer ?: "$origin/",
                headers = browserHeaders,
                timeout = 15
            )
            val pageUrl = pageResponse.url.ifBlank { embedUrl }
            val pageHtml = pageResponse.text
            if (pageHtml.isBlank()) return

            com.crazyslasher.common.SiteSubtitleDiscovery.emitFromHtml(pageHtml, pageUrl, subtitleCallback)
            val pageDoc = pageResponse.document
            val fileCode = fileCode(pageUrl) ?: return

            var sources = extractPlayerMediaUrls(pageHtml, pageUrl)
            var playerText = pageHtml
            if (sources.isEmpty()) {
                val postRequest = buildXfsPost(pageDoc, pageUrl, fileCode, referer) ?: return
                val postResponse = app.post(
                    postRequest.first,
                    headers = postRequest.second,
                    data = postRequest.third,
                    timeout = 15
                )
                playerText = postResponse.text
                if (playerText.isBlank()) return
                sources = extractPlayerMediaUrls(playerText, pageUrl)
            }

            val quality = detectQuality(playerText)
            val headers = mapOf(
                "User-Agent" to USER_AGENT,
                "Referer" to "$origin/",
                "Origin" to origin
            )
            val emitted = mutableSetOf<String>()
            for (mediaUrl in sources) {
                if (!emitted.add(mediaUrl)) continue
                if (mediaUrl.contains(".m3u8", true)) {
                    val hlsLinks = runCatching {
                        M3u8Helper.generateM3u8(name, mediaUrl, "$origin/", quality = quality, headers = headers)
                    }.getOrDefault(emptyList())
                    if (hlsLinks.isNotEmpty()) {
                        hlsLinks.forEach(callback)
                    } else {
                        callback(newExtractorLink(name, name, mediaUrl, ExtractorLinkType.M3U8) {
                            this.referer = "$origin/"
                            this.quality = quality
                            this.headers = headers
                        })
                    }
                } else {
                    callback(newExtractorLink(name, name, mediaUrl, ExtractorLinkType.VIDEO) {
                        this.referer = "$origin/"
                        this.quality = quality
                        this.headers = headers
                    })
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
    }

    private fun buildXfsPost(
        document: org.jsoup.nodes.Document,
        pageUrl: String,
        code: String,
        referer: String?
    ): Triple<String, Map<String, String>, Map<String, String>>? {
        val pageUri = URI(pageUrl)
        val form = document.select("form").firstOrNull {
            it.attr("method").equals("post", true)
        }
        val actionValue = form?.attr("action")?.ifBlank { "/dl" } ?: "/dl"
        val action = pageUri.resolve(actionValue)
        if (action.host != pageUri.host || action.scheme != pageUri.scheme || action.path != "/dl") return null

        val fields = linkedMapOf<String, String>()
        form?.select("input[name]:not([disabled])")?.forEach { input ->
            val key = input.attr("name").trim()
            if (key.isNotBlank()) fields[key] = input.attr("value")
        }
        fields["op"] = "embed"
        fields["file_code"] = code
        if (fields["auto"].isNullOrBlank()) fields["auto"] = "1"
        fields["referer"] = referer.orEmpty()

        val headers = mapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Content-Type" to "application/x-www-form-urlencoded",
            "Origin" to "${pageUri.scheme}://${pageUri.host}",
            "Referer" to pageUrl
        )
        return Triple(action.toString(), headers, fields)
    }

    private fun extractPlayerMediaUrls(html: String, pageUrl: String): List<String> {
        val expanded = StringBuilder(html.replace("\\/", "/"))
        val document = Jsoup.parse(html, pageUrl)
        document.select("script").forEach { script ->
            val body = script.data().ifBlank { script.html() }
            if (body.isBlank()) return@forEach
            expanded.append('\n').append(body)
            runCatching { JsUnpacker(body).unpack() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { expanded.append('\n').append(it) }
        }

        val text = expanded.toString()
        val candidates = linkedSetOf<String>()
        val quoted = Regex(
            """(?i)['"]([^'"\r\n<>]{1,2048}\.(?:m3u8|mp4)(?:\?[^'"\r\n<>]*)?)['"]"""
        )
        val unquoted = Regex(
            """(?i)(?:(?:https?:)?//|/|[a-z0-9.-]+\.[a-z]{2,}(?::\d+)?/)[^\s'"<>\\]{0,2048}\.(?:m3u8|mp4)(?:\?[^\s'"<>\\]*)?"""
        )
        quoted.findAll(text).forEach { candidates.add(it.groupValues[1]) }
        unquoted.findAll(text).forEach { candidates.add(it.value) }
        return candidates.mapNotNull { normalizeMediaUrl(it, pageUrl) }.distinct()
    }

    private fun normalizeMediaUrl(rawUrl: String, baseUrl: String): String? {
        val raw = rawUrl.trim()
            .trim('"', '\'', ',', ';', ')', '}', ']')
            .replace("\\/", "/")
            .replace("\\u0026", "&", ignoreCase = true)
            .replace("&amp;", "&", ignoreCase = true)
        if (raw.isBlank() || raw.length > 8192 || raw.startsWith("javascript:", true)) return null
        val base = URI(baseUrl)
        val absolute = when {
            raw.startsWith("https://", true) || raw.startsWith("http://", true) -> raw
            raw.startsWith("//") -> "${base.scheme}:$raw"
            Regex("""^[a-z0-9.-]+\.[a-z]{2,}(?::\d+)?/""", RegexOption.IGNORE_CASE).containsMatchIn(raw) -> "https://$raw"
            else -> base.resolve(raw).toString()
        }
        val parsed = runCatching { URI(absolute) }.getOrNull() ?: return null
        if (parsed.scheme !in setOf("http", "https")) return null
        val path = parsed.path.orEmpty().lowercase()
        if (!path.endsWith(".m3u8") && !path.endsWith(".mp4")) return null
        return parsed.toString()
    }

    private fun fileCode(url: String): String? {
        val path = runCatching { URI(url).path }.getOrNull() ?: return null
        val code = path.trim('/').substringAfterLast('/')
            .removeSuffix(".html")
            .removePrefix("embed-")
            .removePrefix("emb-")
            .trim()
        return code.takeIf { it.matches(Regex("[A-Za-z0-9_-]{4,128}")) }
    }

    private fun originOf(url: String): String {
        val uri = URI(url)
        return "${uri.scheme}://${uri.host}"
    }

    private fun detectQuality(text: String): Int {
        val digits = Regex("""(\d{3,4})p?""", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return when {
            digits == null -> Qualities.P1080.value
            digits >= 2160 -> Qualities.P2160.value
            digits >= 1440 -> Qualities.P1440.value
            digits >= 1080 -> Qualities.P1080.value
            digits >= 720 -> Qualities.P720.value
            digits >= 480 -> Qualities.P480.value
            digits >= 360 -> Qualities.P360.value
            else -> Qualities.Unknown.value
        }
    }

    private val browserHeaders = mapOf(
        "User-Agent" to USER_AGENT,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9"
    )
}
