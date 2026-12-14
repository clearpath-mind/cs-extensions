package com.porn4fans

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class Porn4fansPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(Porn4fansProvider())
    }
}
