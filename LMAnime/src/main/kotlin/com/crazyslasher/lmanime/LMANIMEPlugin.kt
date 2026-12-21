package com.crazyslasher.lmanime

import com.crazyslasher.common.OdyseeExtractor
import com.lagradost.cloudstream3.extractors.Dailymotion
import com.lagradost.cloudstream3.extractors.Geodailymotion
import com.lagradost.cloudstream3.extractors.Odnoklassniki
import com.lagradost.cloudstream3.extractors.VidHidePro
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.BasePlugin

@CloudstreamPlugin
class LMANIMEPlugin : BasePlugin() {
    override fun load() {
        registerExtractorAPI(OdyseeExtractor())
        registerExtractorAPI(OdyseeExtractor("https://lbry.tv"))
        // Register all common site-provided mirrors; only links found on the page are offered.
        registerExtractorAPI(Dailymotion())
        registerExtractorAPI(Geodailymotion())
        registerExtractorAPI(Odnoklassniki())
        registerExtractorAPI(OkRuExtractor())
        registerExtractorAPI(SiteRumbleExtractor())
        registerExtractorAPI(MorenciusExtractor())
        registerMainAPI(LMANIMEProvider())
    }
}

/** OK.ru is the alternate host for the Odnoklassniki player. */
class OkRuExtractor : Odnoklassniki() {
    override val name = "OK.ru"
    override val mainUrl = "https://ok.ru"
}


class SiteRumbleExtractor : ExtractorApi() {
    override val name = "Rumble"
    override val mainUrl = "https://rumble.com"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (com.lagradost.cloudstream3.SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val headers = mapOf(
            "User-Agent" to com.lagradost.cloudstream3.USER_AGENT,
            "Origin" to mainUrl,
            "Referer" to "$mainUrl/"
        )
        val directType = when {
            url.substringBefore("?").endsWith(".m3u8", true) -> ExtractorLinkType.M3U8
            url.substringBefore("?").endsWith(".mp4", true) -> ExtractorLinkType.VIDEO
            else -> null
        }
        if (directType != null) {
            callback(newExtractorLink(name, "Rumble direct", url, directType) {
                this.referer = "$mainUrl/"
                this.headers = headers
                quality = Qualities.Unknown.value
            })
            return
        }

        val embedId = Regex("""rumble\.com/embed/(v[a-z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1)
        val streams = linkedMapOf<String, String>()
        if (!embedId.isNullOrBlank()) {
            val endpoint = "$mainUrl/embedJS/u3/?request=video&ver=2&v=$embedId"
            val body = try {
                com.lagradost.cloudstream3.app.get(endpoint, referer = "$mainUrl/").text.trim()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ""
            }
            if (body.isNotBlank() && body != "false" && !body.startsWith("<")) {
                val root = runCatching { JSONObject(body) }.getOrNull()
                val variants = root?.optJSONObject("ua")?.optJSONObject("hls")
                if (variants != null) {
                    val keys = variants.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val stream = variants.optJSONObject(key)?.optString("url").orEmpty()
                        if (stream.startsWith("https://") || stream.startsWith("http://")) {
                            streams.putIfAbsent(key.ifBlank { "Auto" }, stream)
                        }
                    }
                }
                val fallback = root?.optJSONObject("u")?.optJSONObject("hls")?.optString("url").orEmpty()
                if (fallback.startsWith("https://") || fallback.startsWith("http://")) {
                    streams.putIfAbsent("Auto", fallback)
                }
            }
        }

        // Inspect the page as well: older embeds may expose direct files or captions
        // there even when the embedJS API already returned HLS variants.
        val pageHtml = try {
            com.lagradost.cloudstream3.app.get(url, referer = referer ?: "$mainUrl/").text
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ""
        }
        if (streams.isEmpty()) {
            val sourceRegex = Regex(
                """"file"\s*:\s*"(https?:[^"]+\.(?:mp4|m3u8)[^"]*)"""",
                RegexOption.IGNORE_CASE
            )
            for (match in sourceRegex.findAll(pageHtml)) {
                val stream = match.groupValues[1].replace("\\/", "/")
                streams.putIfAbsent(if (stream.contains(".m3u8", true)) "Auto" else "MP4", stream)
            }
        }
        val subtitleRegex = Regex(
            """"file"\s*:\s*"(https?:[^"]+\.vtt[^"]*)"\s*,\s*"label"\s*:\s*"([^"]+)"""",
            RegexOption.IGNORE_CASE
        )
        for (match in subtitleRegex.findAll(pageHtml)) {
            subtitleCallback(com.lagradost.cloudstream3.newSubtitleFile(
                match.groupValues[2], match.groupValues[1].replace("\\/", "/")
            ))
        }

        for ((label, stream) in streams) {
            if (stream.contains(".m3u8", true)) {
                val links = try {
                    M3u8Helper.generateM3u8(name, stream, "$mainUrl/", headers = headers)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                if (links.isNotEmpty()) links.forEach(callback)
                else callback(newExtractorLink(name, "Rumble $label", stream, ExtractorLinkType.M3U8) {
                    this.referer = "$mainUrl/"
                    this.headers = headers
                    quality = Qualities.Unknown.value
                })
            } else {
                callback(newExtractorLink(name, "Rumble $label", stream, ExtractorLinkType.VIDEO) {
                    this.referer = "$mainUrl/"
                    this.headers = headers
                    quality = Qualities.Unknown.value
                })
            }
        }
    }
}

/** Morencius uses the VidHidePro packed-JWPlayer protocol. */
class MorenciusExtractor : VidHidePro() {
    override val name = "Morencius"
    override val mainUrl = "https://morencius.com"
}
