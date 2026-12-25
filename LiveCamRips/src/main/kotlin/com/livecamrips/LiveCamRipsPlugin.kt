// Ported from Kraptor123/Cs-GizliKeyif LiveCamRips (by kraptor).

package com.livecamrips

import android.content.Context
import com.lagradost.cloudstream3.extractors.MixDrop
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class LiveCamRipsPlugin : Plugin() {
    override fun load(context: Context) {
        LiveCamPrefs.init(context)

        registerMainAPI(LiveCamRipsProvider())

        // Hosts livecamrips.to embeds. Xpornium/Abstream(+UqloadVc)/
        // VidaraTo/StreamCash and the VidStack mirrors are local
        // (LiveCamRipsExtractors); MixDrop is upstream. Upstream defines
        // Server1uns (server1.uns.bio) but never registers it, so it is
        // left out here too until that host is seen in embeds.
        registerExtractorAPI(Xpornium())
        registerExtractorAPI(Abstream())
        registerExtractorAPI(UqloadVc())
        registerExtractorAPI(VidaraTo())
        registerExtractorAPI(StreamCash())
        registerExtractorAPI(MixDrop())
        registerExtractorAPI(LiveCamVidStack())
        registerExtractorAPI(LiveCamR())
        registerExtractorAPI(Videosh())
        registerExtractorAPI(MyUpns())
        registerExtractorAPI(MyEmbedSeek())
        registerExtractorAPI(VipSeekPlayer())
    }
}
