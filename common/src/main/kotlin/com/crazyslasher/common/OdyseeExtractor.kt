package com.crazyslasher.common

import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

/**
 * Resolves signed Odysee/LBRY embed URLs through Odysee's SDK proxy.
 * The signature fields must be preserved; the bare claim URI is insufficient
 * for many site-embedded videos.
 */
class OdyseeExtractor(
    override val mainUrl: String = "https://odysee.com"
) : ExtractorApi() {
    override val name = "Odysee"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (com.lagradost.cloudstream3.SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val rawPath = runCatching { URI(url).rawPath.orEmpty() }.getOrDefault("")
        val embedPath = rawPath.substringAfter("/embed/", rawPath.removePrefix("/"))
        if (embedPath.isBlank()) return

        val claimPath = runCatching { URLDecoder.decode(embedPath.replace("+", "%2B"), "UTF-8") }
            .getOrDefault(embedPath).trim('/')
        if (!claimPath.startsWith("@") || !claimPath.contains("/")) return

        val queryParams = runCatching {
            URI(url).rawQuery.orEmpty().split("&").mapNotNull { part ->
                val key = part.substringBefore("=")
                val value = part.substringAfter("=", "")
                if (key.isBlank()) null else
                    URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
            }.toMap()
        }.getOrDefault(emptyMap())

        val apiParams = JSONObject().put("uri", "lbry://$claimPath").put("save_file", false)
        listOf("signature", "signature_ts", "r").forEach { key ->
            queryParams[key]?.takeIf { it.isNotBlank() }?.let { apiParams.put(key, it) }
        }
        val endpoint = "https://api.na-backend.odysee.com/api/v1/proxy?m=get"
        val payload = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("method", "get")
            put("params", apiParams)
            put("id", 1)
        }.toString()
        val apiHeaders = mapOf(
            "Accept" to "application/json",
            "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
            "Origin" to "https://odysee.com",
            "Referer" to "https://odysee.com/",
            "X-Requested-With" to "XMLHttpRequest"
        )

        var resolved: JSONObject? = null
        for (attempt in 0 until 2) {
            val response = runCatching {
                app.post(
                    endpoint,
                    requestBody = payload.toRequestBody("application/json-rpc".toMediaType()),
                    headers = apiHeaders,
                    timeout = 12
                )
            }.getOrNull()

            if (response != null) {
                val parsed = runCatching { JSONObject(response.text) }.getOrNull()
                val root = parsed?.optJSONObject("result") ?: parsed?.optJSONObject("data") ?: parsed
                val firstOutput = root?.optJSONArray("outputs")?.optJSONObject(0)
                val streamUrl = listOfNotNull(
                    root?.optString("streaming_url"),
                    root?.optJSONObject("value")?.optString("streaming_url"),
                    firstOutput?.optString("streaming_url"),
                    firstOutput?.optJSONObject("value")?.optString("streaming_url"),
                    root?.optJSONObject("result")?.optString("streaming_url"),
                    root?.optJSONObject("data")?.optString("streaming_url")
                ).firstOrNull {
                    it.isNotBlank() && it != "null" &&
                        (it.startsWith("https://") || it.startsWith("http://"))
                }
                resolved = streamUrl?.let { JSONObject().put("streaming_url", it) }
                if (resolved != null) break

                val retryable = response.code == 429 || response.code in 500..599
                if (!retryable) return
                if (attempt < 1) {
                    val retryAfter = response.headers["Retry-After"]?.toLongOrNull()?.times(1000L)
                    delay((retryAfter ?: (750L shl attempt)).coerceIn(500L, 1500L))
                }
            } else if (attempt < 1) {
                delay(500L shl attempt)
            }
        }

        val stream = resolved?.optString("streaming_url")?.takeIf {
            (it.startsWith("https://") || it.startsWith("http://")) &&
                runCatching { URI(it).host.orEmpty().isNotBlank() }.getOrDefault(false)
        } ?: return

        val type = if (stream.contains(".m3u8", true)) {
            ExtractorLinkType.M3U8
        } else {
            ExtractorLinkType.VIDEO
        }
        callback(newExtractorLink(name, "Odysee", stream, type) {
            this.referer = "https://odysee.com/"
            headers = mapOf(
                "Referer" to "https://odysee.com/",
                "Origin" to "https://odysee.com",
                "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
                "Accept" to "*/*"
            )
            quality = Qualities.Unknown.value
        })
    }
}
