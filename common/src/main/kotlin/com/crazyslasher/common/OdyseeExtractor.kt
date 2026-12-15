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
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** Shared Odysee resolver for providers that expose Odysee embeds. */
class OdyseeExtractor(override val mainUrl: String = "https://odysee.com") : ExtractorApi() {
    override val name = "Odysee"
    override val requiresReferer = true
    private val userAgent = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"

    private fun findString(value: Any?, vararg keys: String): String? {
        when (value) {
            is JSONObject -> {
                for (key in keys) {
                    val candidate = value.opt(key)
                    if (candidate is String && candidate.isNotBlank() && candidate != "null") return candidate
                }
                val iterator = value.keys()
                while (iterator.hasNext()) {
                    val found = findString(value.opt(iterator.next()), *keys)
                    if (!found.isNullOrBlank()) return found
                }
            }
            is JSONArray -> for (index in 0 until value.length()) {
                val found = findString(value.opt(index), *keys)
                if (!found.isNullOrBlank()) return found
            }
        }
        return null
    }

    private fun parseEmbed(url: String): Pair<String, Map<String, String>>? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val rawPath = uri.rawPath.orEmpty()
        val embedded = rawPath.substringAfter("/embed/", rawPath.removePrefix("/")).trim('/')
        if (embedded.isBlank()) return null
        val claimPath = runCatching { URLDecoder.decode(embedded.replace("+", "%2B"), "UTF-8") }
            .getOrDefault(embedded).trim('/')
        if (!claimPath.startsWith("@") || !claimPath.contains("/")) return null
        val params = linkedMapOf<String, String>()
        uri.rawQuery.orEmpty().split("&").forEach { part ->
            if (part.isBlank()) return@forEach
            val keyRaw = part.substringBefore("=")
            val valueRaw = part.substringAfter("=", "")
            val key = runCatching { URLDecoder.decode(keyRaw, "UTF-8") }.getOrDefault(keyRaw)
            val value = runCatching { URLDecoder.decode(valueRaw.replace("+", "%2B"), "UTF-8") }.getOrDefault(valueRaw)
            if (key.isNotBlank()) params[key] = value
        }
        return claimPath to params
    }

    private suspend fun sdkCall(method: String, params: JSONObject): JSONObject? {
        val endpoint = "https://api.na-backend.odysee.com/api/v1/proxy?m=$method"
        val body = JSONObject().apply {
            put("jsonrpc", "2.0"); put("method", method); put("params", params); put("id", 1)
        }.toString().toRequestBody("application/json-rpc".toMediaType())
        val headers = mapOf("Accept" to "application/json", "User-Agent" to userAgent,
            "Origin" to "https://odysee.com", "Referer" to "https://odysee.com/",
            "X-Requested-With" to "XMLHttpRequest")
        for (attempt in 0..1) {
            val response = runCatching { app.post(endpoint, requestBody = body, headers = headers, timeout = 15) }.getOrNull()
            if (response == null) {
                if (attempt == 0) delay(650L)
                continue
            }
            val parsed = runCatching { JSONObject(response.text) }.getOrNull()
            val rpcError = parsed?.opt("error")
            val result = parsed?.optJSONObject("result")
            val resultError = result?.opt("error")
            val hasError = (rpcError != null && rpcError != JSONObject.NULL) ||
                (resultError != null && resultError != JSONObject.NULL)
            if (parsed != null && !hasError) return result ?: parsed.optJSONObject("data") ?: parsed
            if (response.code != 429 && response.code !in 500..599) break
            if (attempt == 0) {
                val retryAfter = response.headers["Retry-After"]?.toLongOrNull()?.times(1000L)
                delay((retryAfter ?: 900L).coerceIn(500L, 1800L))
            }
        }
        return null
    }

    private fun toSdkClaimPath(claimPath: String): String = claimPath.split('/').joinToString("/") { segment ->
        val separator = segment.indexOfAny(charArrayOf(':', '#'))
        if (separator > 0 && segment.substring(separator + 1).matches(Regex("[a-fA-F0-9]{20,40}"))) {
            segment.substring(0, separator) + "#" + segment.substring(separator + 1)
        } else segment
    }

    private fun validUrl(value: String?): String? {
        if (value.isNullOrBlank() || value == "null") return null
        return value.takeIf { (it.startsWith("https://", true) || it.startsWith("http://", true)) &&
            runCatching { URI(it).host.orEmpty().isNotBlank() }.getOrDefault(false) }
    }

    private fun encodeSegment(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun sourceExtension(mediaType: String?): String? = when (mediaType?.lowercase()) {
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/quicktime" -> "mov"
        "video/x-matroska" -> "mkv"
        "video/x-flv" -> "flv"
        "application/vnd.apple.mpegurl", "application/x-mpegurl" -> "m3u8"
        else -> null
    }

    override suspend fun getUrl(url: String, referer: String?,
        subtitleCallback: (com.lagradost.cloudstream3.SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit) {
        val parsed = parseEmbed(url) ?: return
        val claimPath = parsed.first
        // Odysee's current frontend canonicalizes claim IDs with # separators.
        val sdkClaimPath = toSdkClaimPath(claimPath)
        val claimUri = "lbry://$sdkClaimPath"
        val getParams = JSONObject().put("uri", claimUri).put("save_file", false)
        listOf("signature", "signature_ts", "r").forEach { key ->
            parsed.second[key]?.takeIf { it.isNotBlank() }?.let { getParams.put(key, it) }
        }

        // resolve expects urls:[...]; get expects uri.
        val metadata = sdkCall("resolve", JSONObject().put("urls", JSONArray().put(claimUri)))
        val getResult = sdkCall("get", getParams)
        val sdkStream = validUrl(findString(getResult, "streaming_url", "streamingUrl", "media_url", "mediaUrl"))
        // Prefer the stream claim ID in the embed path; resolved metadata may
        // also contain the channel claim ID in nested channel fields.
        val pathClaimId = Regex("""[#:]([a-f0-9]{20,40})$""", RegexOption.IGNORE_CASE)
            .find(claimPath)?.groupValues?.getOrNull(1)
        val claimId = pathClaimId
            ?: findString(metadata, "claim_id", "claimId")
            ?: findString(getResult, "claim_id", "claimId")
        val lastSegment = claimPath.substringAfterLast('/')
        val claimName = lastSegment.substringBefore(':').substringBefore('#').takeIf { it.isNotBlank() }
        val sdHash = findString(metadata, "sd_hash", "sdHash") ?: findString(getResult, "sd_hash", "sdHash")
        val mediaType = findString(metadata, "media_type", "mediaType") ?: findString(getResult, "media_type", "mediaType")
        val extension = sourceExtension(mediaType)

        // Odysee's frontend uses v3 (not v4) and appends the source hash prefix + extension.
        val cdnStream = if (claimId != null && claimName != null) {
            val base = "https://player.odycdn.com/api/v3/streams/free/${encodeSegment(claimName)}/${encodeSegment(claimId)}"
            if (!sdHash.isNullOrBlank() && sdHash.length >= 6 && extension != null)
                "$base/${sdHash.take(6)}.$extension" else base
        } else null

        val stream = sdkStream ?: validUrl(cdnStream) ?: return
        val type = if (stream.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
        // The media request is made by Odysee's embedded player, not by the
        // parent DonghuaWorld page. Use the actual embed URL as Referer so the
        // CDN sees the same origin/referrer context as a browser iframe request.
        val playerReferer = url.takeIf { it.contains("odysee.com", true) }
            ?: "https://odysee.com/"
        callback(newExtractorLink(name, "Odysee", stream, type) {
            this.referer = playerReferer
            headers = mapOf("Referer" to playerReferer, "Origin" to "https://odysee.com",
                "User-Agent" to userAgent, "Accept" to "*/*")
            quality = Qualities.Unknown.value
        })
    }
}
