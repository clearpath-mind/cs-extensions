// Ported from Kraptor123/Cs-GizliKeyif Mangoporn (by kraptor).

package com.mangoporn

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.extractors.Lulustream1
import com.lagradost.cloudstream3.extractors.MixDropAg
import com.lagradost.cloudstream3.extractors.Playmogo
import com.lagradost.cloudstream3.extractors.VinovoTo
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MangopornPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MangopornProvider())

        // Hosts mangoporn.net embeds (verified live against its
        // data-servers). Upstream families cover most; peeplayer /
        // streamasia / flyfile are local (MangopornExtractors), voe.sx
        // uses the audio-safe MangopornVoe wrapper. framestream.cv
        // (encrypted JS SPA) has no extractor yet.
        registerExtractorAPI(Playmogo())
        registerExtractorAPI(MixDropAg())
        registerExtractorAPI(MangopornSeenSt())
        registerExtractorAPI(VinovoTo())
        registerExtractorAPI(Lulustream1())
        registerExtractorAPI(MangopornVoe())
        registerExtractorAPI(PeeplayerExtractor())
        registerExtractorAPI(StreamasiaExtractor())
        registerExtractorAPI(MangopornFlyfile())

        this.openSettings = { ctx: Context ->
            MangoAyarlar.showSettingsDialog(ctx as AppCompatActivity) {
                MainActivity.reloadHomeEvent.invoke(true)
            }
        }
    }
}
