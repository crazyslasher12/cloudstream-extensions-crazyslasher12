package com.crazyslasher.common

import android.util.Base64
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Finds and resolves Dailymotion private/k-IDs explicitly exposed by a source page.
 *
 * A private ID is not interchangeable with the public video ID. The GEO endpoint
 * must receive the exact source episode URL as its embedder. The master HLS
 * playlist is emitted intact because it can declare a separate audio rendition.
 */
object DailymotionPrivateIdResolver {
    private val privateField = Regex(
        """(?i)["'](?:private[_-]?id|dm[_-]?private[_-]?id|dailymotion[_-]?private[_-]?id|video[_-]?id)["']\s*[:=]\s*["'](k[a-z0-9]{5,})["']"""
    )
    private val privateUrl = Regex(
        """(?i)(?:dailymotion\.com/(?:embed/)?video/|geo\.dailymotion\.com/video/|[?&]video=)(k[a-z0-9]{5,})"""
    )
    private val providerConfigId = Regex(
        """(?is)["'](?:platform|from)["']\s*[:=]\s*["'](?:dailymotion|dm)["'][\s\S]{0,600}?["'](?:url|id)["']\s*[:=]\s*["'](k[a-z0-9]{5,})["']"""
    )
    private val userAgent =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"

    fun discoverPrivateIds(source: String): List<String> {
        if (source.isBlank()) return emptyList()
        val queue = ArrayDeque<String>()
        val seenText = hashSetOf<String>()
        val ids = linkedSetOf<String>()
        queue.add(source.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&"))
        var decodedCount = 0
        while (queue.isNotEmpty() && seenText.size < 80 && ids.size < 32) {
            val text = queue.removeFirst()
            if (!seenText.add(text)) continue
            privateField.findAll(text).forEach { ids.add(it.groupValues[1]) }
            privateUrl.findAll(text).forEach { ids.add(it.groupValues[1]) }
            providerConfigId.findAll(text).forEach { ids.add(it.groupValues[1]) }
            if (decodedCount >= 40) continue
            val tokens = Regex("""(?i)[A-Za-z0-9+/_=-]{36,}""").findAll(text).take(40)
            for (match in tokens) {
                val token = match.value
                val decoded = runCatching {
                    val padded = token + "=".repeat((4 - token.length % 4) % 4)
                    String(Base64.decode(padded, Base64.URL_SAFE or Base64.DEFAULT), Charsets.UTF_8)
                }.getOrNull() ?: continue
                if (decoded != token && (decoded.contains("private", true) ||
                        decoded.contains("dailymotion", true) || decoded.contains("geo.dailymotion", true))) {
                    queue.add(decoded.replace("\\/", "/").replace("\\u0026", "&"))
                    decodedCount++
                }
            }
        }
        return ids.toList()
    }

    private fun collectMediaUrls(value: Any?, quality: String, out: MutableList<Pair<String, String>>) {
        when (value) {
            is JSONObject -> {
                val url = value.optString("url").takeIf { it.startsWith("http", true) }
                if (url != null) out.add(url to quality)
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key.equals("url", true)) continue
                    collectMediaUrls(value.opt(key), quality, out)
                }
            }
            is JSONArray -> for (i in 0 until value.length()) collectMediaUrls(value.opt(i), quality, out)
        }
    }

    private fun qualityNumber(url: String, hint: String): Int {
        val resolution = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val hinted = Regex("""\b(2160|1440|1080|720|540|480|360)\b""")
            .find(hint)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return resolution ?: hinted ?: Qualities.Unknown.value
    }

    private suspend fun emitSubtitles(root: JSONObject, subtitleCallback: (SubtitleFile) -> Unit, headers: Map<String, String>) {
        val subtitles = root.optJSONObject("subtitles") ?: return
        val keys = subtitles.keys()
        while (keys.hasNext()) {
            val language = keys.next()
            val entry = subtitles.optJSONObject(language) ?: continue
            val urls = entry.optJSONArray("urls") ?: JSONArray()
            for (i in 0 until urls.length()) {
                val url = urls.optString(i).takeIf { it.startsWith("http", true) } ?: continue
                subtitleCallback(newSubtitleFile(language, url) { this.headers = headers })
            }
        }
    }

    suspend fun resolveFromHtml(
        html: String,
        embedderUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val ids = discoverPrivateIds(html)
        if (ids.isEmpty()) return false
        val geoReferer = "https://geo.dailymotion.com/"
        val headers = mapOf("User-Agent" to userAgent, "Referer" to geoReferer)
        val encodedEmbedder = URLEncoder.encode(embedderUrl, "UTF-8")
        var emitted = false
        for (privateId in ids) {
            val encodedId = URLEncoder.encode(privateId, "UTF-8")
            val endpoint = "https://geo.dailymotion.com/video/$encodedId.json?legacy=true&embedder=$encodedEmbedder"
            val payload = runCatching {
                app.get(endpoint, headers = headers, timeout = 20).text
            }.getOrNull() ?: continue
            val root = runCatching { JSONObject(payload) }.getOrNull() ?: continue
            if (root.has("error")) continue
            val qualities = root.optJSONObject("qualities") ?: continue
            val streams = mutableListOf<Pair<String, String>>()
            val auto = qualities.opt("auto")
            if (auto != null) collectMediaUrls(auto, "Auto", streams)
            if (streams.isEmpty()) {
                val keys = qualities.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    collectMediaUrls(qualities.opt(key), key, streams)
                }
            }
            val uniqueStreams = streams.distinctBy { it.first }
            if (uniqueStreams.isEmpty()) continue
            emitSubtitles(root, subtitleCallback, headers)
            for ((streamUrl, qualityHint) in uniqueStreams) {
                val lower = streamUrl.substringBefore("?").lowercase()
                val type = if (lower.endsWith(".m3u8") || lower.endsWith(".m3u")) {
                    ExtractorLinkType.M3U8
                } else {
                    ExtractorLinkType.VIDEO
                }
                val quality = qualityNumber(streamUrl, qualityHint)
                callback(newExtractorLink(
                    source = "Dailymotion",
                    name = "Dailymotion · Private ID · " +
                        if (quality > 0) "${quality}p" else qualityHint,
                    url = streamUrl,
                    type = type
                ) {
                    this.referer = geoReferer
                    this.quality = quality
                    this.headers = headers
                })
                emitted = true
            }
        }
        return emitted
    }
}
