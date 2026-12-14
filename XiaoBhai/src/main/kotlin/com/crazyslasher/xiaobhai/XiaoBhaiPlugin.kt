package com.crazyslasher.xiaobhai

import com.crazyslasher.common.OdyseeExtractor
import com.lagradost.cloudstream3.extractors.Dailymotion
import com.lagradost.cloudstream3.extractors.Geodailymotion
import com.lagradost.cloudstream3.extractors.Odnoklassniki
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.BasePlugin

@CloudstreamPlugin
class XiaoBhaiPlugin : BasePlugin() {
    override fun load() {
        registerExtractorAPI(OdyseeExtractor())
        registerExtractorAPI(OdyseeExtractor("https://lbry.tv"))
        registerExtractorAPI(Dailymotion())
        registerExtractorAPI(Geodailymotion())
        registerExtractorAPI(Odnoklassniki())
        registerMainAPI(XiaoBhaiProvider())
    }
}
