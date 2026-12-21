package com.crazyslasher.donghive

import com.crazyslasher.common.OdyseeExtractor
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.extractors.Odnoklassniki
import com.lagradost.cloudstream3.extractors.VidHidePro
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*
import java.net.URI

@CloudstreamPlugin
class DonghivePlugin : BasePlugin() {
    override fun load() {
        registerExtractorAPI(Odnoklassniki())
        registerExtractorAPI(OkRuExtractor())
        registerExtractorAPI(OdyseeExtractor())
        registerExtractorAPI(MorenciusExtractor())
        registerMainAPI(DonghiveProvider())
    }
}

/** OK.ru is the alternate host for the Odnoklassniki player. */
class OkRuExtractor : Odnoklassniki() {
    override val name = "OK.ru"
    override val mainUrl = "https://ok.ru"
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

class MorenciusExtractor : VidHidePro() {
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

        val subtitleRegex = Regex("""(?is)(?:file|src)\s*:\s*['"]([^'"]+\.(?:vtt|srt|ass)[^'"]*)['"]\s*,\s*(?:label|name)\s*:\s*['"]([^'"]+)['"]""")
        subtitleRegex.findAll(unpacked).forEach { match ->
            val subtitleUrl = match.groupValues[1].replace("\\/", "/")
            val label = match.groupValues[2]
            if (subtitleUrl.startsWith("http")) subtitleCallback(newSubtitleFile(label, subtitleUrl))
        }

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

        // Keep the site's existing direct-HLS route, then let CloudStream's
        // proven VidHidePro/JWPlayer parser discover packed MP4/HLS variants
        // that are not exposed as a literal .m3u8 URL in the page source.
        runCatching {
            super.getUrl(url, playerReferer, subtitleCallback) { link ->
                if (streams.none { it == link.url }) callback(link)
            }
        }
    }
}
