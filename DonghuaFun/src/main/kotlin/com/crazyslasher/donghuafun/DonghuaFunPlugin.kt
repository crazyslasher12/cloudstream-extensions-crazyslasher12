package com.crazyslasher.donghuafun

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class DonghuaFunPlugin : BasePlugin() {
    override fun load() { registerMainAPI(DonghuaFunProvider()) }
}
