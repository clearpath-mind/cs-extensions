package com.twitchcs

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class TwitchPlugin : Plugin() {
    override fun load(context: Context) {
        TwitchAuth.init(context)
        registerMainAPI(TwitchProvider())
        registerExtractorAPI(TwitchExtractor())
        openSettings = { ctx -> showTwitchSettings(ctx) }
    }
}
