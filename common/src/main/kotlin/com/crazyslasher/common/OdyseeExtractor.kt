package com.crazyslasher.common

import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Independent Odysee resolver:
 * - resolve/get through the public SDK proxy, preserving signed embed parameters;
 * - fall back to Odysee's public player CDN v6 route using claim_id and sd_hash.
 * A failed SDK route does not abort the CDN fallback.
 */
class OdyseeExtractor(
    override val mainUrl: String = "https://odysee.com"
) : ExtractorApi() {
    override val name = "Odysee"
    override val requiresReferer = true
    private val userAgent = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"

    private fun JSONObject?.objectAt(vararg keys: String): JSONObject? {
        if (this == null) return null
        for (key in keys) optJSONObject(key)?.let { return it }
        return null
    }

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
        val embedded = uri.rawPath.orEmpty().substringAfter("/embed/", uri.rawPath.orEmpty().removePrefix("/")).trim('/')
        if (embedded.isBlank()) return null
        val claimPath = runCatching { URLDecoder.decode(embedded.replace("+", "%2B"), "UTF-8") }
            .getOrDefault(embedded).trim('/')
        // Odysee embeds may identify a claim as @channel/name, name:claimId,
        // or name/40-character-claimId. Do not require a channel path.
        if (claimPath.isBlank() || claimPath.startsWith("$/") || claimPath.split('/').size !in 1..2) return null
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
        val payload = JSONObject().apply {
            put("jsonrpc", "2.0"); put("method", method); put("params", params); put("id", 1)
        }.toString().toRequestBody("application/json-rpc".toMediaType())
        val headers = mapOf(
            "Accept" to "application/json", "User-Agent" to userAgent,
            "Origin" to "https://odysee.com", "Referer" to "https://odysee.com/",
            "X-Requested-With" to "XMLHttpRequest"
        )
        for (attempt in 0..1) {
            val response = try {
                app.post(endpoint, requestBody = payload, headers = headers, timeout = 12)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (response != null) {
                val parsed = runCatching { JSONObject(response.text) }.getOrNull()
                if (parsed != null && parsed.optJSONObject("error") == null) {
                    return parsed.objectAt("result", "data") ?: parsed
                }
                if (response.code != 429 && response.code !in 500..599) break
                if (attempt == 0) {
                    val retryAfter = response.headers["Retry-After"]?.toLongOrNull()?.times(1000L)
                    delay((retryAfter ?: 900L).coerceIn(500L, 1800L))
                }
            } else if (attempt == 0) delay(650L)
        }
        return null
    }

    private suspend fun embedContentUrl(url: String): String? {
        // Odysee's signed embed publishes the actual progressive MP4 in its
        // VideoObject JSON-LD. Prefer this exact URL, including claim/stream IDs.
        val html = try {
            app.get(url, headers = mapOf(
                "User-Agent" to userAgent,
                "Accept" to "text/html,application/xhtml+xml,*/*"
            ), referer = "https://odysee.com/", timeout = 15).text
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        val normalized = html.replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("&amp;", "&")
        val raw = Regex("""(?is)["']contentUrl["']\s*:\s*["']([^"']+)["']""")
            .find(normalized)?.groupValues?.getOrNull(1)
            ?: Regex("""https?://player\.odycdn\.com/api/v3/streams/free/[^\s"'<>]+""", RegexOption.IGNORE_CASE)
                .find(normalized)?.value
        return raw?.let { org.jsoup.parser.Parser.unescapeEntities(it, false) }
            ?.replace("\\/", "/")?.replace("\\u0026", "&")
            ?.let(::validUrl)
    }

    private fun validUrl(value: String?): String? {
        if (value.isNullOrBlank() || value == "null") return null
        return value.takeIf {
            (it.startsWith("https://", true) || it.startsWith("http://", true)) &&
                runCatching { URI(it).host.orEmpty().isNotBlank() }.getOrDefault(false)
        }
    }

    private fun toSdkClaimPath(claimPath: String): String {
        val parts = claimPath.split('/').filter { it.isNotBlank() }
        // Odysee's name/claim-id embed form maps to the SDK's name#claim-id URI.
        if (parts.size == 2 && !parts[0].startsWith("@") &&
            parts[1].matches(Regex("[a-fA-F0-9]{40}"))) {
            return "${parts[0]}#${parts[1]}"
        }
        return parts.joinToString("/") { segment -> segment.replace(':', '#') }
    }

    private fun hasPositiveFee(value: Any?): Boolean {
        when (value) {
            is JSONObject -> {
                val fee = value.optJSONObject("fee")
                if (fee != null && (fee.optString("amount").toDoubleOrNull() ?: 0.0) > 0.0) return true
                val keys = value.keys()
                while (keys.hasNext()) if (hasPositiveFee(value.opt(keys.next()))) return true
            }
            is JSONArray -> for (i in 0 until value.length()) if (hasPositiveFee(value.opt(i))) return true
        }
        return false
    }

    private fun hasRestrictedTag(value: Any?, allowUnlisted: Boolean): Boolean {
        when (value) {
            is JSONObject -> {
                val tags = value.optJSONArray("tags")
                if (tags != null) for (i in 0 until tags.length()) {
                    val tag = tags.optString(i).lowercase()
                    if (tag.startsWith("c:purchase") || tag.startsWith("c:rental") ||
                        tag == "c:members-only" || tag.startsWith("c:scheduled") ||
                        (!allowUnlisted && tag == "c:unlisted")) return true
                }
                val keys = value.keys()
                while (keys.hasNext()) if (hasRestrictedTag(value.opt(keys.next()), allowUnlisted)) return true
            }
            is JSONArray -> for (i in 0 until value.length()) if (hasRestrictedTag(value.opt(i), allowUnlisted)) return true
        }
        return false
    }

    private fun claimNameFromPath(claimPath: String): String? {
        val last = claimPath.substringAfterLast('/')
        val name = if (last.contains(':')) last.substringBeforeLast(':')
            else if (claimPath.contains('/')) claimPath.substringBeforeLast('/')
            else last
        return name.takeIf { it.isNotBlank() && !it.startsWith("@") }
    }

    private fun encodeSegment(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun extensionForMediaType(mediaType: String?): String = when (mediaType?.lowercase()) {
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl" -> "m3u8"
        else -> "mp4"
    }

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (com.lagradost.cloudstream3.SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val parsed = parseEmbed(url) ?: return
        val claimPath = parsed.first
        // LBRY SDK URIs use # for claim IDs, while Odysee share URLs use :.
        // Convert every path segment before calling resolve/get.
        val claimUri = "lbry://" + toSdkClaimPath(claimPath)
        val getParams = JSONObject().put("uri", claimUri).put("save_file", false)
        listOf("signature", "signature_ts", "r").forEach { key ->
            parsed.second[key]?.takeIf { it.isNotBlank() }?.let { getParams.put(key, it) }
        }

        // Try the exact progressive stream published by Odysee's signed embed.
        // This is the live site's /api/v3/streams/free/ route; do not discard it.
        val embedStream = embedContentUrl(url)
        // Resolve first: Odysee's get RPC can initiate a purchase for paid LBC
        // claims. Never call it unless metadata confirms free/public playback.
        val metadata = sdkCall("resolve", JSONObject().put("urls", JSONArray().put(claimUri))) ?: return
        val hasEmbedSignature = !parsed.second["signature"].isNullOrBlank() &&
            !parsed.second["signature_ts"].isNullOrBlank()
        if (hasPositiveFee(metadata) || hasRestrictedTag(metadata, allowUnlisted = hasEmbedSignature)) return

        val getResult = sdkCall("get", getParams)
        val sdkStream = validUrl(findString(
            getResult, "streaming_url", "streamingUrl", "media_url", "mediaUrl", "content_url", "contentUrl"
        ))
        val getClaimId = findString(getResult, "claim_id", "claimId")
            ?: Regex(""":([a-f0-9]{20,})$""", RegexOption.IGNORE_CASE).find(claimPath)?.groupValues?.getOrNull(1)
        val getSdHash = findString(getResult, "sd_hash", "sdHash")
        // Keep every official Odysee delivery route. The legacy signed-embed
        // contentUrl can be rate-limited while the SDK's signed v6 URL is still
        // available; returning early on the first URL used to hide that fallback.
        val streams = linkedMapOf<String, String>()
        sdkStream?.let { streams["Odysee SDK (signed)"] = it }
        embedStream?.takeIf { it !in streams.values }?.let { streams["Odysee Site (v3)"] = it }

        // Resolve claim metadata independently of the signed SDK URL. The SDK
        // get() response commonly contains only streaming_url, so skipping
        // resolve() whenever that URL exists silently removes the unsigned CDN
        // fallback from the result.
        var claimId = getClaimId ?: findString(metadata, "claim_id", "claimId")
        var sdHash = getSdHash ?: findString(metadata, "sd_hash", "sdHash")
        var mediaType = findString(getResult, "media_type", "mediaType")
            ?: findString(metadata, "media_type", "mediaType")
        // Match Odysee's own generateDownloadUrl(): v6 uses the six-character
        // sd_hash prefix and the source media extension, not the full hash.
        val extension = extensionForMediaType(mediaType)
        val cdnStream = if (!claimId.isNullOrBlank() && !sdHash.isNullOrBlank()) {
            "https://player.odycdn.com/v6/streams/${encodeSegment(claimId)}/${encodeSegment(sdHash.take(6))}.$extension"
        } else null
        validUrl(cdnStream)?.takeIf { it !in streams.values }?.let {
            streams["Odysee CDN (v6 MP4)"] = it
        }

        if (streams.isEmpty()) return
        val siteReferer = "https://odysee.com/"
        val mediaHeaders = mapOf(
            "Referer" to siteReferer,
            "Origin" to "https://odysee.com",
            "User-Agent" to userAgent,
            "Accept" to "*/*"
        )
        // Odysee exposes several official HLS shapes. Validate each in order,
        // then publish only the first real playlist to avoid duplicate entries.
        val hlsCandidates = linkedSetOf<String>()
        sdkStream?.replace(Regex("""\.mp4(?=\?|$)""", RegexOption.IGNORE_CASE), "/master.m3u8")
            ?.takeIf { it != sdkStream }?.let(hlsCandidates::add)
        if (!claimId.isNullOrBlank() && !sdHash.isNullOrBlank() && mediaType?.startsWith("video/", true) == true) {
            hlsCandidates.add("https://player.odycdn.com/v6/streams/${encodeSegment(claimId)}/${encodeSegment(sdHash)}/master.m3u8")
            val claimName = claimNameFromPath(claimPath)
            if (!claimName.isNullOrBlank()) {
                hlsCandidates.add("https://player.odycdn.com/api/v4/streams/tc/${encodeSegment(claimName)}/${encodeSegment(claimId)}/${encodeSegment(sdHash)}/master.m3u8")
            }
        }
        for (hlsMaster in hlsCandidates) {
            val hlsLinks = try {
                M3u8Helper.generateM3u8(name, hlsMaster, siteReferer, headers = mediaHeaders)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (hlsLinks.isNotEmpty()) {
                hlsLinks.forEach(callback)
                // Keep one progressive fallback beside adaptive HLS. This gives
                // CloudStream a second transport without listing every duplicate CDN URL.
                val directFallback = sdkStream ?: validUrl(cdnStream) ?: embedStream
                if (!directFallback.isNullOrBlank()) {
                    val fallbackType = if (directFallback.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    callback(newExtractorLink(name, "Odysee direct fallback", directFallback, fallbackType) {
                        this.referer = siteReferer
                        headers = mediaHeaders
                        quality = Qualities.Unknown.value
                    })
                }
                return
            }
        }
        // If no HLS rendition is available, retain signed and distinct direct
        // routes, including the legacy v4 MP4 route used by Odysee's own clients.
        val claimName = claimNameFromPath(claimPath)
        if (!claimId.isNullOrBlank() && !sdHash.isNullOrBlank() && !claimName.isNullOrBlank()) {
            val v4Direct = "https://player.odycdn.com/api/v4/streams/free/${encodeSegment(claimName)}/${encodeSegment(claimId)}/${encodeSegment(sdHash.take(6))}"
            validUrl(v4Direct)?.takeIf { it !in streams.values }?.let {
                streams["Odysee CDN (v4 MP4)"] = it
            }
        }
        streams.forEach { (label, stream) ->
            val type = if (stream.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            callback(newExtractorLink(name, label, stream, type) {
                this.referer = siteReferer
                headers = mediaHeaders
                quality = Qualities.Unknown.value
            })
        }
    }
}