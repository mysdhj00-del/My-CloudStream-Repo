package com.elif

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class ElifPlugin : Plugin() {
    override fun load(context: Context) {
        runCatching { registerMainAPI(ElifProvider()) }
    }
}
