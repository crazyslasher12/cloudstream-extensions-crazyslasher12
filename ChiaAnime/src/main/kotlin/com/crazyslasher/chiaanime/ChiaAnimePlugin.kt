package com.crazyslasher.chiaanime

import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.BasePlugin

@CloudstreamPlugin
class ChiaAnimePlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(ChiaAnimeProvider())
    }
}
