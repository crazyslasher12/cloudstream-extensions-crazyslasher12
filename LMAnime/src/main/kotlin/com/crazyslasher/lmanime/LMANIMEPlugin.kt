package com.crazyslasher.lmanime

import android.content.Context
import com.lagradost.cloudstream3.extractors.Dailymotion
import com.lagradost.cloudstream3.extractors.Geodailymotion
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class LMANIMEPlugin : Plugin() {
    override fun load(context: Context) {
        registerExtractorAPI(Dailymotion())
        registerExtractorAPI(Geodailymotion())
        registerMainAPI(LMANIMEProvider())
    }
}
