package com.onlyjerk

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class OnlyjerkPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(OnlyjerkProvider())
        registerExtractorAPI(Luplaylu())
        registerExtractorAPI(OnlyjerkVoe())
    }
}
