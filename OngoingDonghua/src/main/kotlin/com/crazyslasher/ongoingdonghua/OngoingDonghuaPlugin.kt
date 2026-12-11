package com.crazyslasher.ongoingdonghua
import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
@CloudstreamPlugin
class OngoingDonghuaPlugin:Plugin(){ override fun load(context:Context){registerMainAPI(OngoingDonghuaProvider())} }
