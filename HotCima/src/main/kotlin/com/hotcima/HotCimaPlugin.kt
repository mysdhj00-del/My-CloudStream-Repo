package com.hotcima

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HotCimaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(HotCimaProvider())
    }
}
