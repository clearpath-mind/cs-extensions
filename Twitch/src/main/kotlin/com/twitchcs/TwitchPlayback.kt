package com.twitchcs

import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URLEncoder
import kotlin.random.Random

/**
 * Playback resolution shared by the provider and the extractor:
 * GQL playback token → usher master playlist → one link per variant.
 */
object TwitchPlayback {
    private const val REFERER = "https://www.twitch.tv/"

    private val attrRegex = Regex("""([\w-]+)=("[^"]*"|[^,]+)""")
    private val heightRegex = Regex("""(\d{3,4})p""")

    private fun qualityFor(label: String, resolution: String?): Int {
        val height = resolution?.substringBefore("x")?.toIntOrNull()
            ?: heightRegex.find(label.lowercase())?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: return Qualities.Unknown.value
        return when {
            height >= 2160 -> Qualities.P2160.value
            height >= 1440 -> Qualities.P1440.value
            height >= 1080 -> Qualities.P1080.value
            height >= 720 -> Qualities.P720.value
            height >= 480 -> Qualities.P480.value
            height >= 360 -> Qualities.P360.value
            height >= 240 -> Qualities.P240.value
            height >= 144 -> Qualities.P144.value
            else -> Qualities.Unknown.value
        }
    }

    private fun cleanLabel(raw: String?): String? =
        raw?.trim()?.trim('"')?.takeIf { it.isNotBlank() }

    /**
     * Emits one [ExtractorLinkType.M3U8] per master-playlist variant.
     * Returns true when at least one link was emitted.
     */
    private suspend fun emitMasterVariants(
        masterUrl: String,
        sourceName: String,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val text = try {
            val res = app.get(
                masterUrl,
                headers = mapOf("User-Agent" to TwitchGql.BROWSER_UA),
                timeout = 15,
            )
            if (res.code != 200) return false
            res.text
        } catch (_: Exception) {
            return false
        }
        if (!text.contains("#EXT-X-STREAM-INF")) return false
        val lines = text.lineSequence().map { it.trim() }.toList()
        var found = false
        val seen = mutableSetOf<String>()
        for (i in lines.indices) {
            val line = lines[i]
            if (!line.startsWith("#EXT-X-STREAM-INF")) continue
            val attrs = attrRegex.findAll(line).associate {
                it.groupValues[1] to it.groupValues[2].trim('"')
            }
            val uri = (i + 1 until lines.size)
                .map { lines[it] }
                .firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                ?: continue
            if (!seen.add(uri)) continue
            val label = cleanLabel(attrs["IVS-NAME"])
                ?: cleanLabel(attrs["STABLE-VARIANT-ID"])
                ?: cleanLabel(attrs["NAME"])
            val resolution = attrs["RESOLUTION"]
            val name = when {
                label.isNullOrBlank() -> "Twitch ${resolution ?: "stream"}"
                label.equals("chunked", ignoreCase = true) ->
                    "Twitch Source${resolution?.let { " (${heightLabel(it)})" }.orEmpty()}"
                label.equals("audio_only", ignoreCase = true) -> "Twitch Audio only"
                else -> "Twitch $label"
            }
            found = true
            callback.invoke(
                newExtractorLink(sourceName, name, uri) {
                    this.type = ExtractorLinkType.M3U8
                    this.quality = qualityFor(label.orEmpty(), resolution)
                    this.referer = REFERER
                    this.headers = mapOf("User-Agent" to TwitchGql.BROWSER_UA)
                }
            )
        }
        return found
    }

    private fun heightLabel(resolution: String): String {
        val h = resolution.substringBefore("x").toIntOrNull() ?: return resolution
        return "${h}p"
    }

    private fun usherUrl(kind: String, id: String, token: TwitchGql.PlaybackToken, live: Boolean): String {
        val p = Random.nextInt(1_000_000, 9_999_999).toString()
        val params = buildString {
            append("allow_source=true")
            append("&allow_audio_only=true")
            if (live) append("&fast_bread=true")
            append("&include_unavailable=true")
            append("&p=$p")
            append("&platform=web")
            token.signature?.let { append("&sig=$it") }
            append("&supported_codecs=av1,h265,h264")
            token.value?.let { append("&token=${URLEncoder.encode(it, "UTF-8")}") }
        }
        return "https://usher.ttvnw.net/$kind/$id.m3u8?$params"
    }

    suspend fun emitLiveLinks(
        login: String,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val clean = login.trim().lowercase()
        if (clean.isBlank()) return false
        val token = TwitchGql.liveToken(clean) ?: return false
        val url = usherUrl("api/v2/channel/hls", clean, token, live = true)
        return emitMasterVariants(url, "Twitch", callback)
    }

    suspend fun emitVodLinks(
        videoId: String,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val clean = videoId.trim()
        if (clean.isBlank()) return false
        val token = TwitchGql.vodToken(clean) ?: return false
        val url = usherUrl("vod/v2", clean, token, live = false)
        return emitMasterVariants(url, "Twitch", callback)
    }
}
