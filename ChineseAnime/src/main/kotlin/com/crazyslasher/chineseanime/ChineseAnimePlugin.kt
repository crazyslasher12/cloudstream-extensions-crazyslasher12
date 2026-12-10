package com.crazyslasher.chineseanime

import android.content.Context
import com.lagradost.cloudstream3.extractors.Dailymotion
import com.lagradost.cloudstream3.extractors.Geodailymotion
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ChineseAnimePlugin : Plugin() {
    override fun load(context: Context) {
        registerExtractorAPI(Dailymotion())
        registerExtractorAPI(Geodailymotion())
        registerMainAPI(ChineseAnimeProvider())
    }
}
