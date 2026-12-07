package com.pornhoarder

import android.content.Context
import com.lagradost.cloudstream3.extractors.StreamTape
import com.lagradost.cloudstream3.extractors.Wishonly
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class PornhoarderPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(PornhoarderProvider(context))
        registerExtractorAPI(StreamTape())
        registerExtractorAPI(Wishonly())
    }
}
