package com.crazyslasher.donghive

import com.crazyslasher.common.OdyseeExtractor
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.extractors.Dailymotion
import com.lagradost.cloudstream3.extractors.Geodailymotion
import com.lagradost.cloudstream3.extractors.Odnoklassniki
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import java.net.URI

@CloudstreamPlugin
class DonghivePlugin : BasePlugin() {
    override fun load() {
        registerExtractorAPI(Dailymotion())
        registerExtractorAPI(Geodailymotion())
        registerExtractorAPI(Odnoklassniki())
        registerExtractorAPI(OdyseeExtractor())
        registerExtractorAPI(OdyseeExtractor("https://lbry.tv"))
        registerExtractorAPI(DonghiveRumbleExtractor())
        registerExtractorAPI(MorenciusExtractor())
        registerMainAPI(DonghiveProvider())
    }
}

private object DonghivePacker {
    fun unpack(packed: String): String {
        return try {
            val pattern = Regex(
                """eval\(function\(p,a,c,k,e,[rd]\).+?\}\('(.*)',(\d+),(\d+),'([^']*)'\.split\('\|'\)""",
                RegexOption.DOT_MATCHES_ALL
            )
            val match = pattern.find(packed) ?: return packed
            val payload = match.groupValues[1]
            val radix = match.groupValues[2].toIntOrNull() ?: 36
            val count = match.groupValues[3].toIntOrNull() ?: 0
            val symbols = match.groupValues[4].split('|')
            val alphabet = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

            fun decodeWord(word: String): Int {
                var value = 0
                for (char in word) {
                    val digit = alphabet.indexOf(char)
                    if (digit < 0 || digit >= radix) return -1
                    value = value * radix + digit
                }
                return value
            }

            Regex("""\b\w+\b""").replace(payload) { token ->
                val index = decodeWord(token.value)
                if (index in 0 until count && index in symbols.indices && symbols[index].isNotBlank()) {
                    symbols[index]
                } else token.value
            }
        } catch (_: Exception) {
            packed
        }
    }
}

class MorenciusExtractor : ExtractorApi() {
    override val name = "Morencius"
    override val mainUrl = "https://morencius.com"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val playerReferer = referer ?: "https://donghive.vip/"
        val html = runCatching {
            app.get(
                url,
                headers = mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
                    "Referer" to playerReferer
                ),
                timeout = 15
            ).text
        }.getOrNull() ?: return

        val unpacked = if (html.contains("eval(function(p,a,c,k,e,")) {
            DonghivePacker.unpack(html)
        } else html

        val streams = Regex("""https?://[^\s"'<>]+\.m3u8[^\s"'<>]*""", RegexOption.IGNORE_CASE)
            .findAll(unpacked)
            .map { it.value.replace("\\/", "/").trimEnd(';', ')', ',') }
            .distinct()
            .toList()

        for (stream in streams) {
            callback(newExtractorLink(name, "Morencius (Auto)", stream, ExtractorLinkType.M3U8) {
                this.referer = url
                this.headers = mapOf("Referer" to url)
                this.quality = Qualities.P1080.value
            })
            runCatching {
                M3u8Helper.generateM3u8(
                    source = name,
                    streamUrl = stream,
                    referer = url,
                    headers = mapOf("Referer" to url)
                ).forEach(callback)
            }
        }
    }
}

class DonghiveRumbleExtractor : ExtractorApi() {
    override val name = "Rumble"
    override val mainUrl = "https://rumble.com"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val response = app.get(url, referer = referer ?: "$mainUrl/")
        val script = response.document.selectFirst("script:containsData(jwplayer)")?.data() ?: response.text
        val sourceRegex = Regex(
            """"file"\s*:\s*"(https?:[^"]+\.(?:mp4|m3u8)[^"]*)"""",
            RegexOption.IGNORE_CASE
        )
        for (match in sourceRegex.findAll(script)) {
            val mediaUrl = match.groupValues[1].replace("\\/", "/")
            if (mediaUrl.contains(".m3u8", true)) {
                M3u8Helper.generateM3u8(name, mediaUrl, mainUrl).forEach(callback)
            } else {
                callback(newExtractorLink(name, name, mediaUrl, ExtractorLinkType.VIDEO) {
                    this.referer = referer ?: "$mainUrl/"
                })
            }
        }
        val subtitleRegex = Regex(
            """"file"\s*:\s*"(https?:[^"]+\.vtt[^"]*)"\s*,\s*"label"\s*:\s*"([^"]+)"""",
            RegexOption.IGNORE_CASE
        )
        for (match in subtitleRegex.findAll(script)) {
            subtitleCallback(newSubtitleFile(
                match.groupValues[2], match.groupValues[1].replace("\\/", "/")
            ))
        }
    }
}
