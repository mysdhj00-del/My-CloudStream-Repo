package com.faselhdx

import android.content.Context
import android.util.Log
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FaselHdxPlugin : Plugin() {
    override fun load(context: Context) {
        // v7: throw-proof registration. A throw in provider
        // construction or registration used to kill the whole
        // plugin load (PluginManager.loadPlugin catches Throwable
        // and returns false -> AndroidRepositoryManager throws
        // ErrorLoadingException "Unable to load plugin FaselHdx").
        // The provider must still load; a failure here is logged
        // to logcat instead of failing the install.
        runCatching {
            registerMainAPI(FaselHdxProvider())
        }.onFailure {
            Log.e("FaselHdx", "registerMainAPI failed", it)
        }
    }
}
