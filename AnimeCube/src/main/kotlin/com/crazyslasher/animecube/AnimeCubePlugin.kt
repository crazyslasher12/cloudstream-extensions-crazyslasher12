package com.crazyslasher.animecube

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class AnimeCubePlugin : BasePlugin() {
    override fun load() { registerMainAPI(AnimeCubeProvider()) }
}
