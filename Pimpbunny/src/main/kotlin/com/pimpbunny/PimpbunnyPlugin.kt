// Ported from Kraptor123/Cs-GizliKeyif Pimpbunny (by ByAyzen).

package com.pimpbunny

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class PimpbunnyPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(PimpbunnyProvider())
    }
}
