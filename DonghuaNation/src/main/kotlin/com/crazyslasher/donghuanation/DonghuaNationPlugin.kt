package com.crazyslasher.donghuanation

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.extractors.Dailymotion
import com.lagradost.cloudstream3.extractors.Geodailymotion

@CloudstreamPlugin
// Registered sources are packaged together in the published DonghuaNation.cs3 plugin.
class DonghuaNationPlugin : Plugin() {
    override fun load(context: Context) {
        registerExtractorAPI(Dailymotion())
        registerExtractorAPI(Geodailymotion())
        registerExtractorAPI(DonghuaNationRumbleExtractor())
        registerMainAPI(DonghuaNationProvider())
        registerMainAPI(AnimeGGPort())
        registerMainAPI(AnimeHeavenPort())
        registerMainAPI(AnimeParadisePort())
        registerMainAPI(AnimeXPort())
        registerMainAPI(LMAnimePort())
        registerMainAPI(LuciferDonghuaPort())
    }
}
