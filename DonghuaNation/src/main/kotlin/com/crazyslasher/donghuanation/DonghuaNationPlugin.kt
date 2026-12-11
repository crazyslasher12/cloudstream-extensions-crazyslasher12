package com.crazyslasher.donghuanation

import android.content.Context
import com.lagradost.cloudstream3.extractors.Dailymotion
import com.lagradost.cloudstream3.extractors.Geodailymotion
import com.lagradost.cloudstream3.extractors.Odnoklassniki
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class DonghuaNationPlugin : Plugin() {
    override fun load(context: Context) {
        // Site pages may expose multiple mirrors; register extractors without inventing servers.
        registerExtractorAPI(Dailymotion())
        registerExtractorAPI(Geodailymotion())
        registerExtractorAPI(Odnoklassniki())
        registerExtractorAPI(OkRuExtractor())
        registerExtractorAPI(DonghuaNationRumbleExtractor())
        registerMainAPI(DonghuaNationProvider())
    }
}

/** OK.ru is the alternate host for the Odnoklassniki player. */
class OkRuExtractor : Odnoklassniki() {
    override val name = "OK.ru"
    override val mainUrl = "https://ok.ru"
}
