// Vendored from upstream cloudstream3 SeenSt extractor: it exists in
// upstream master but is not in the pinned pre-release jar this repo
// compiles against, so mangoporn.net's seen.st embeds need a local copy.

package com.mangoporn

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.AppUtils
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.extractors.Voe
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.serialization.Serializable
import java.net.URLDecoder

class MangopornSeenSt : ExtractorApi() {
    override val name: String = "Seen"
    override val mainUrl: String = "https://seen.st"
    override val requiresReferer: Boolean = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val dataString = app.get(url).document.select("script#pl-cfg").first()!!.data()

        val data = AppUtils.parseJson<PlCfg>(dataString)
        callback.invoke(newExtractorLink(
            source = name,
            name = name,
            url = data.src
        ))
    }

    @Serializable
    private data class PlCfg(
        val id: String,
        val src: String,
    )
}

// Voe serves audio as a separate HLS rendition (EXT-X-MEDIA audio0), so
// the per-quality variant playlists upstream's M3u8Helper splits out
// play silent. Drop those splits; keep the master playlist (Unknown
// quality), which the player pairs with the audio rendition, and the
// direct MP4. Same workaround as Onlyjerk's OnlyjerkVoe.
class MangopornVoe : Voe() {
    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        super.getUrl(url, referer, subtitleCallback) { link ->
            val isSilentVariantSplit =
                link.type == ExtractorLinkType.M3U8 && link.quality != Qualities.Unknown.value
            if (!isSilentVariantSplit) callback(link)
        }
    }
}

// peeplayer.com embed pages carry MSG_ID/STOK literals; the master
// playlist lives at /m/<MSG_ID>/master.m3u8?t=<STOK> (verified live).
class PeeplayerExtractor : ExtractorApi() {
    override var name = "Peeplayer"
    override var mainUrl = "https://peeplayer.com"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val html = app.get(url, referer = referer).text
        val id = Regex("""MSG_ID\s*=\s*["']?(\d+)""").find(html)?.groupValues?.get(1) ?: return
        val tok = Regex("""STOK\s*=\s*"([^"]+)""").find(html)?.groupValues?.get(1) ?: return
        callback.invoke(newExtractorLink(
            source = name,
            name = name,
            url = "$mainUrl/m/$id/master.m3u8?t=$tok",
            type = ExtractorLinkType.M3U8,
            initializer = { this.referer = url }
        ))
    }
}

// streamasia.live /e/ pages are thin wrappers whose iframe src query
// carries an /api/tg-stream?... URL that returns the master playlist
// directly (verified live).
class StreamasiaExtractor : ExtractorApi() {
    override var name = "Streamasia"
    override var mainUrl = "https://streamasia.live"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val iframeSrc = app.get(url, referer = referer).document
            .selectFirst("iframe")?.attr("src")?.takeIf { it.isNotEmpty() } ?: return
        val srcParam = iframeSrc.substringAfter("?", "")
            .split("&")
            .firstOrNull { it.startsWith("src=") }
            ?.substringAfter("=") ?: return
        val api = URLDecoder.decode(srcParam, "UTF-8")
        val streamUrl = if (api.startsWith("http")) api else "$mainUrl$api"
        callback.invoke(newExtractorLink(
            source = name,
            name = name,
            url = streamUrl,
            type = ExtractorLinkType.M3U8,
            initializer = { this.referer = url }
        ))
    }
}

// Vendored from upstream cloudstream3 Flyfile extractor (same reason
// as MangopornSeenSt above: new upstream extractor, not in the pinned
// pre-release jar). Uses AppUtils.parseJson instead of upstream's
// NiceHttp .parsed<T>().
class MangopornFlyfile : ExtractorApi() {
    override val name = "FlyFile"
    override val mainUrl = "https://flyfile.app"
    override val requiresReferer = false
    private val apiUrl = "https://api.flyfile.app"

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val videoId = url.substringAfterLast("/")
        val videoInfo = AppUtils.parseJson<StreamInfo>(
            app.get("$apiUrl/api/streaming/assign/$videoId").text
        )
        val streamUrl = "${videoInfo.url}/hls/${videoInfo.token}/master.m3u8"
        callback.invoke(newExtractorLink(
            source = name,
            name = name,
            url = streamUrl,
            type = ExtractorLinkType.M3U8,
            initializer = { this.referer = url }
        ))
    }

    @Serializable
    private data class StreamInfo(
        val url: String,
        val token: String,
    )
}

// framestream.cv embeds are an encrypted JS SPA (CryptoJS bundle);
// no extractor for now — every video also carries the other servers
// registered in MangopornPlugin.
