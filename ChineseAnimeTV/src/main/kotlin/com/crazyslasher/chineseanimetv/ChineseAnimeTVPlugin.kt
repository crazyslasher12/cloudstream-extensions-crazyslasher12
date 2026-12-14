package com.crazyslasher.chineseanimetv

import com.crazyslasher.common.OdyseeExtractor
import com.lagradost.cloudstream3.extractors.Dailymotion
import com.lagradost.cloudstream3.extractors.Geodailymotion
import com.lagradost.cloudstream3.extractors.Odnoklassniki
import com.lagradost.cloudstream3.extractors.YoutubeExtractor
import com.lagradost.cloudstream3.extractors.YoutubeShortLinkExtractor
import com.lagradost.cloudstream3.extractors.YoutubeMobileExtractor
import com.lagradost.cloudstream3.extractors.YoutubeNoCookieExtractor
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.BasePlugin

@CloudstreamPlugin
class ChineseAnimeTVPlugin : BasePlugin() {
    override fun load() {
        registerExtractorAPI(OdyseeExtractor())
        registerExtractorAPI(OdyseeExtractor("https://lbry.tv"))
        // Register all common site-provided mirrors; only links found on the page are offered.
        registerExtractorAPI(Dailymotion())
        registerExtractorAPI(Geodailymotion())
        registerExtractorAPI(Odnoklassniki())
        registerExtractorAPI(OkRuExtractor())
        registerExtractorAPI(SiteRumbleExtractor())
        registerExtractorAPI(YoutubeExtractor())
        registerExtractorAPI(YoutubeShortLinkExtractor())
        registerExtractorAPI(YoutubeMobileExtractor())
        registerExtractorAPI(YoutubeNoCookieExtractor())
        registerMainAPI(ChineseAnimeTVProvider())
    }
}

/** OK.ru is the alternate host for the Odnoklassniki player. */
class OkRuExtractor : Odnoklassniki() {
    override val name = "OK.ru"
    override val mainUrl = "https://ok.ru"
}


class SiteRumbleExtractor : com.lagradost.cloudstream3.utils.ExtractorApi() {
    override val name = "Rumble"
    override val mainUrl = "https://rumble.com"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (com.lagradost.cloudstream3.SubtitleFile) -> Unit,
        callback: (com.lagradost.cloudstream3.utils.ExtractorLink) -> Unit
    ) {
        val response = com.lagradost.cloudstream3.app.get(url, referer = referer ?: "${mainUrl}/")
        val script = response.document.selectFirst("script:containsData(jwplayer)")?.data() ?: response.text
        val sourceRegex = Regex(
            """"file"\s*:\s*"(https?:[^"]+\.(?:mp4|m3u8)[^"]*)"""",
            RegexOption.IGNORE_CASE
        )
        for (match in sourceRegex.findAll(script)) {
            val mediaUrl = match.groupValues[1].replace("\\/", "/")
            if (mediaUrl.contains(".m3u8", true)) {
                com.lagradost.cloudstream3.utils.M3u8Helper.generateM3u8(name, mediaUrl, mainUrl).forEach(callback)
            } else {
                callback(com.lagradost.cloudstream3.utils.newExtractorLink(
                    name, name, mediaUrl, com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO
                ) { this.referer = referer ?: "${mainUrl}/" })
            }
        }
        val subtitleRegex = Regex(
            """"file"\s*:\s*"(https?:[^"]+\.vtt[^"]*)"\s*,\s*"label"\s*:\s*"([^"]+)"""",
            RegexOption.IGNORE_CASE
        )
        for (match in subtitleRegex.findAll(script)) {
            subtitleCallback(com.lagradost.cloudstream3.newSubtitleFile(
                match.groupValues[2], match.groupValues[1].replace("\\/", "/")
            ))
        }
    }
}
