// Ported from Kraptor123/Cs-GizliKeyif LiveCamRips (by kraptor).
// Extractor bodies are upstream's; converted to the callback-style getUrl
// used by this repo's other plugins. Hosts pinned per mirror (subclasses
// share one flow but match/register by their own mainUrl).

package com.livecamrips

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.base64Decode
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.fixUrl
import com.lagradost.cloudstream3.utils.getAndUnpack
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URI
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

open class Xpornium : ExtractorApi() {
    override var name = "Xpornium"
    override var mainUrl = "https://xpornium.net"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val fixedurl = if (url.startsWith("//")) "https:$url" else url
        val iframeAl = app.get(fixedurl).text
        val regex = Regex(pattern = "XPSYS\\('([^']*)'\\);", options = setOf(RegexOption.IGNORE_CASE))
        val videob64 = regex.find(iframeAl)?.groupValues?.get(1) ?: return
        val video = fixUrl(base64Decode(videob64))

        callback.invoke(newExtractorLink(
            source = "Xpornium",
            name = "Xpornium",
            url = video,
            type = ExtractorLinkType.VIDEO
        ))
    }
}

open class Abstream : ExtractorApi() {
    override var name = "Abstream"
    override var mainUrl = "https://abstream.to"
    override val requiresReferer = true
    // null: play with the embed page's referer
    open val streamReferer: String? = null

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val extReferer = referer ?: ""
        val response = app.get(url, referer = extReferer, headers = mapOf("Referer" to extReferer, "Accept-Language" to "en-US,en;q=0.5"))
        val htmlContent = response.text.let { if (it.contains("eval(function(p,a,c,k,e")) getAndUnpack(it) else it }

        val found = Regex("""sources\s*:\s*\[\s*\{\s*file\s*:\s*["']([^"']+)["']""").find(htmlContent)?.groupValues?.get(1)
            ?: Regex("""file\s*:\s*["']([^"']+)["']""").findAll(htmlContent).map { it.groupValues[1] }
                .firstOrNull { it.contains(".m3u8") || it.contains(".mp4") }
        val videoUrl = found?.let {
            when {
                it.startsWith("http") -> it
                it.startsWith("//") -> "https:$it"
                else -> URI(response.url).let { u -> "${u.scheme}://${u.host}" } + it
            }
        } ?: return

        callback.invoke(newExtractorLink(
            source = name,
            name = name,
            url = videoUrl,
            type = ExtractorLinkType.M3U8,
            initializer = {
                this.headers = mapOf("Referer" to (streamReferer ?: extReferer), "Accept-Language" to "en-US,en;q=0.5")
                this.quality = Qualities.Unknown.value
            }
        ))
    }
}

// Packed jwplayer host whose CDN only accepts its own referer.
class UqloadVc : Abstream() {
    override var name = "Uqload"
    override var mainUrl = "https://uqload.vc"
    override val streamReferer get() = "$mainUrl/"
}

class VidaraTo : ExtractorApi() {
    override var name = "Vidara"
    override var mainUrl = "https://vidara.to"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val filecode = url.substringBefore("?").trimEnd('/').substringAfterLast("/")
        val stream = app.post(
            "$mainUrl/api/stream",
            headers = mapOf("Origin" to mainUrl, "Referer" to url),
            json = mapOf("filecode" to filecode, "device" to "web", "codecs" to emptyMap<String, Any>())
        ).parsedSafe<VidaraResponse>()?.streamingUrl ?: return

        callback.invoke(newExtractorLink(name, name, stream, ExtractorLinkType.M3U8) {
            this.referer = "$mainUrl/"
            this.headers = mapOf("Origin" to mainUrl)
        })
    }

    data class VidaraResponse(
        @com.fasterxml.jackson.annotation.JsonProperty("streaming_url") val streamingUrl: String? = null
    )
}

class StreamCash : ExtractorApi() {
    override var name = "StreamCash"
    override var mainUrl = "https://streamcash.to"
    override val requiresReferer = false

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val html = app.get(url, referer = referer).text
        val b64 = Regex("""__PCr\s*=\s*['"]([A-Za-z0-9+/=_-]+)['"]""").find(html)?.groupValues?.get(1) ?: return
        val src = try {
            org.json.JSONObject(base64Decode(b64.replace('-', '+').replace('_', '/'))).optString("src")
        } catch (e: Exception) {
            null
        }
        if (src.isNullOrEmpty()) return
        val origin = URI(url).let { "${it.scheme}://${it.host}" }
        callback.invoke(newExtractorLink(name, name, src, if (src.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO) {
            this.referer = "$origin/"
            this.headers = mapOf("Origin" to origin)
        })
    }
}

// VidStack-family mirrors livecamrips.to embeds. Upstream's generic
// VidStack (vidstack.io) does not carry this site's `r=livecamrips.to`
// parameter or the videosh.upns.live Origin/Referer, hence the local copy.
// Base class named LiveCamVidStack to avoid clashing with the library's.
class MyUpns : LiveCamVidStack() {
    override var name = "UPNS"
    override var mainUrl = "https://my.upns.online"
    override var requiresReferer = true
}

class MyEmbedSeek : LiveCamVidStack() {
    override var name = "UPNS"
    override var mainUrl = "https://my.embedseek.online"
    override var requiresReferer = true
}

class VipSeekPlayer : LiveCamVidStack() {
    override var name = "UPNS"
    override var mainUrl = "https://vip.seekplayer.vip"
    override var requiresReferer = true
}

class Videosh : LiveCamVidStack() {
    override var name = "Videosh"
    override var mainUrl = "https://videosh.upns.live"
    override var requiresReferer = true
}

class LiveCamR : LiveCamVidStack() {
    override var name = "LiveCamRips"
    override var mainUrl = "https://videosh.upns.live"
    override var requiresReferer = true
}

open class LiveCamVidStack : ExtractorApi() {
    override var name = "Vidstack"
    override var mainUrl = "https://vidstack.io"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val headers = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:147.0) Gecko/20100101 Firefox/147.0",
            "Origin" to "https://videosh.upns.live",
            "Referer" to "https://videosh.upns.live/"
        )

        val hash = url.substringAfterLast("#").substringAfter("/")
        val baseurl = getBaseUrl(url)

        val encoded = app.get("$baseurl/api/v1/video?id=$hash&r=livecamrips.to", headers = headers).text.trim()

        val key = "kiemtienmua911ca"
        val ivList = listOf("1234567890oiuytr", "0123456789abcdef")

        val json = ivList.firstNotNullOfOrNull { iv ->
            try {
                org.json.JSONObject(LiveCamAesHelper.decryptAES(encoded, key, iv))
            } catch (e: Exception) {
                null
            }
        } ?: return

        val m3u8 = listOf("source", "hls", "cf").map { json.optString(it) }
            .firstOrNull { it.isNotEmpty() }
            ?.replace("\\/", "/")
            ?.let { if (it.startsWith("//")) "https:$it" else it } ?: ""

        if (m3u8.isNotEmpty()) {
            callback.invoke(
                newExtractorLink(
                    source = this.name,
                    name = this.name,
                    url = m3u8,
                    initializer = {
                        this.referer = "https://videosh.upns.live/"
                        this.quality = getQualityFromName(this@LiveCamVidStack.name)
                        this.headers = headers
                        this.type = ExtractorLinkType.M3U8
                    }
                )
            )
        }
    }

    private fun getBaseUrl(url: String): String {
        return try {
            URI(url).let { "${it.scheme}://${it.host}" }
        } catch (e: Exception) {
            mainUrl
        }
    }

    private fun getQualityFromName(name: String): Int {
        val lower = name.lowercase().trim()
        return when {
            "1080" in lower || "1080p" in lower -> 1080
            "720" in lower || "720p" in lower -> 720
            "480" in lower || "480p" in lower -> 480
            "360" in lower || "360p" in lower -> 360
            else -> 0
        }
    }
}

object LiveCamAesHelper {
    private const val TRANSFORMATION = "AES/CBC/PKCS5PADDING"

    fun decryptAES(inputHex: String, key: String, iv: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val secretKey = SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES")
        val ivSpec = IvParameterSpec(iv.toByteArray(Charsets.UTF_8))

        cipher.init(Cipher.DECRYPT_MODE, secretKey, ivSpec)
        val decryptedBytes = cipher.doFinal(inputHex.hexToByteArray())
        return String(decryptedBytes, Charsets.UTF_8)
    }

    private fun String.hexToByteArray(): ByteArray {
        check(length % 2 == 0) { "Hex string must have an even length" }
        return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
