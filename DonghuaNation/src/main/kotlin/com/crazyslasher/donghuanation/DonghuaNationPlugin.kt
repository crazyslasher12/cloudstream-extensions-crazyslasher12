package com.crazyslasher.donghuanation

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.extractors.Dailymotion
import com.lagradost.cloudstream3.extractors.Geodailymotion

@CloudstreamPlugin
class DonghuaNationPlugin : Plugin() {
    override fun load(context: Context) {
        // Register only the players actually offered by DonghuaNation.
        registerExtractorAPI(Dailymotion())
        registerExtractorAPI(Geodailymotion())
        registerExtractorAPI(DonghuaNationRumbleExtractor())

        // This package is a DonghuaNation provider, not a bundle of unrelated anime sites.
        registerMainAPI(DonghuaNationProvider())
    }
}
