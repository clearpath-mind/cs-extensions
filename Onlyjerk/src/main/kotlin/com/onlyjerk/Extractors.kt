package com.onlyjerk

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.extractors.LuluStream
import com.lagradost.cloudstream3.extractors.Voe
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities

// OnlyJerk's current LuluStream-family mirror. The upstream registry
// covers luluvdo.com/lulustream.com/kinoger.pw but not luplaylu.com,
// whose /dl embed flow matches LuluStream (verified live).
class Luplaylu : LuluStream() {
    override var mainUrl = "https://luplaylu.com"
}

// Voe serves audio as a separate HLS rendition (EXT-X-MEDIA audio0), so
// the per-quality variant playlists upstream's M3u8Helper splits out
// play silent. Drop those splits; keep the master playlist (Unknown
// quality), which the player pairs with the audio rendition, and the
// direct MP4. Plugin-registered extractors win over upstream in
// loadExtractor's reverse-order scan.
class OnlyjerkVoe : Voe() {
    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        super.getUrl(url, referer, subtitleCallback) { link ->
            val isSilentVariantSplit =
                link.type == ExtractorLinkType.M3U8 && link.quality != Qualities.Unknown.value
            if (!isSilentVariantSplit) callback(link)
        }
    }
}
