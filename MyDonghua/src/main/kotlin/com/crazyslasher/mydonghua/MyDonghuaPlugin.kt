package com.crazyslasher.mydonghua
import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
@CloudstreamPlugin
class MyDonghuaPlugin:Plugin(){ override fun load(context:Context){registerMainAPI(MyDonghuaProvider())} }
