package com.crazyslasher.donghive

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.extractors.Dailymotion
import com.lagradost.cloudstream3.extractors.Geodailymotion
import com.lagradost.cloudstream3.extractors.Odnoklassniki
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.utils.*

@CloudstreamPlugin
class DonghivePlugin : BasePlugin() {
    override fun load() {
        registerExtractorAPI(Dailymotion())
        registerExtractorAPI(Geodailymotion())
        registerExtractorAPI(Odnoklassniki())
        registerExtractorAPI(DonghiveRumbleExtractor())
        registerMainAPI(DonghiveProvider())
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
