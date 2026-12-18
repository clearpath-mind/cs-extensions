// Ported from Kraptor123/Cs-GizliKeyif Mangoporn (by kraptor).

package com.mangoporn

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.extractors.Lulustream1
import com.lagradost.cloudstream3.extractors.MixDropAg
import com.lagradost.cloudstream3.extractors.Playmogo
import com.lagradost.cloudstream3.extractors.SeenSt
import com.lagradost.cloudstream3.extractors.VinovoTo
import com.lagradost.cloudstream3.extractors.Voe
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MangopornPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MangopornProvider())

        // Hosts mangoporn.net embeds (verified live against its
        // data-servers). Upstream extractor families cover all of these
        // except peeplayer.com / framestream.cv / streamasia.live, which
        // simply don't resolve until a dedicated extractor is added.
        registerExtractorAPI(Playmogo())
        registerExtractorAPI(MixDropAg())
        registerExtractorAPI(SeenSt())
        registerExtractorAPI(VinovoTo())
        registerExtractorAPI(Lulustream1())
        registerExtractorAPI(Voe())

        this.openSettings = { ctx: Context ->
            MangoAyarlar.showSettingsDialog(ctx as AppCompatActivity) {
                MainActivity.reloadHomeEvent.invoke(true)
            }
        }
    }
}
