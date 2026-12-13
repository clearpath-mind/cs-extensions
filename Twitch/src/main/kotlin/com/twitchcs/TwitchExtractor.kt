package com.twitchcs

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink

/**
 * Lets other providers / pasted links resolve twitch.tv channel and VOD
 * urls natively, without going through the provider's load pipeline.
 */
class TwitchExtractor : ExtractorApi() {
    override val mainUrl = "https://www.twitch.tv"
    override val name = "Twitch"
    override val requiresReferer = false

    private val videoRegex = Regex("""twitch\.tv/videos/(\d+)""")
    private val channelRegex = Regex("""twitch\.tv/([^/?#]+)""")
    private val reservedPaths = setOf(
        "videos", "directory", "clip", "clips", "following", "settings",
        "login", "signup", "downloads", "p", "search", "collections",
    )

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ) {
        videoRegex.find(url)?.let { m ->
            TwitchPlayback.emitVodLinks(m.groupValues[1], callback)
            return
        }
        val login = channelRegex.find(url)?.groupValues?.getOrNull(1)?.lowercase()
        if (!login.isNullOrBlank() && login !in reservedPaths) {
            TwitchPlayback.emitLiveLinks(login, callback)
        }
    }
}
