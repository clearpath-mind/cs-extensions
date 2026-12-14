package com.porn4fans

import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.VPNStatus
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.nodes.Element

class Porn4fansProvider : MainAPI() {
    override var mainUrl = "https://www.porn4fans.com"
    override var name = "Porn4fans"
    override val hasMainPage = true
    override var lang = "en"
    override val hasQuickSearch = false
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.NSFW)
    override val vpnStatus = VPNStatus.MightBeNeeded

    override val mainPage = mainPageOf(
        "$mainUrl/onlyfans-videos/%d/" to "Latest",
        "$mainUrl/onlyfans-videos/%d/?p=video_viewed&post_date_from=7" to "Most Viewed(This Week)",
        "$mainUrl/categories/roleplay-fantasy/%d/" to "Roleplay",
        "$mainUrl/categories/pornstar/%d/" to "Pornstars",
        "$mainUrl/onlyfans-videos/%d/?p=video_viewed&post_date_from=30" to "Most Viewed(Month)",
        "$mainUrl/onlyfans-videos/%d/?p=video_viewed" to "Most Viewed(All time)",
    )

    private val posterHeaders = mapOf(
        "Referer" to "$mainUrl/",
        "User-Agent" to "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val document = app.get(request.data.format(page)).document
        val home = document.select("div.item").mapNotNull { it.toSearchResult() }

        return newHomePageResponse(
            list = HomePageList(
                name = request.name,
                list = home,
                isHorizontalImages = true
            ),
            hasNext = home.isNotEmpty()
        )
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val title = this.select("a").attr("title")
        val href = this.select("a").attr("href")
        if (title.isBlank() || href.isBlank()) return null
        val posterUrl = this.select("img").attr("data-webp")

        return newMovieSearchResponse(title, href, TvType.NSFW) {
            this.posterUrl = posterUrl
            this.posterHeaders = this@Porn4fansProvider.posterHeaders
        }
    }

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        val document = app.get("$mainUrl/search/$query/?mode=async&function=get_block&block_id=custom_list_videos_videos_list_search_result&q=$query&category_ids&sort_by&from_videos=$page&from_albums=$page").document
        val results = document.select("div.item").mapNotNull { it.toSearchResult() }
        val hasNext = results.isNotEmpty()
        return newSearchResponseList(results, hasNext)
    }

    override suspend fun load(url: String): LoadResponse {
        val document = app.get(url).document
        val jsonString = document.selectFirst("script[type=application/ld+json]")?.data().orEmpty()
        val jsonObject = runCatching { parseJson<Response>(jsonString) }.getOrNull()

        val title = jsonObject?.name?.takeIf { it.isNotBlank() }
            ?: document.select("meta[property=og:title]").attr("content").takeIf { it.isNotBlank() }
            ?: "Porn4fans"

        // Pornstar/model blocks under the player: name + avatar per model.
        // Rendered by the app as the actors row on the details screen.
        val actors = document.select("a.player-model-item").mapNotNull { item ->
            val img = item.selectFirst("img")
            val name = item.selectFirst(".player-model-name")?.text()?.trim()?.takeIf { it.isNotBlank() }
                ?: img?.attr("alt")?.trim()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val image = img?.attr("src")?.trim()
                ?.replace(" ", "%20")
                ?.takeIf { it.startsWith("http") }
            Actor(name, image)
        }.distinctBy { it.name }

        // Duration: video:duration meta (seconds), ld+json ISO8601 as fallback.
        val durationMinutes = document.selectFirst("meta[property=video:duration]")
            ?.attr("content")?.toIntOrNull()?.let(::roundedMinutes)
            ?: iso8601Minutes(jsonObject?.duration)

        // Description: meta description (richer than the ld+json one,
        // which is often just the title), empty when the page has none.
        val plotText = document.selectFirst("meta[name=description]")
            ?.attr("content")?.trim()?.takeIf { it.isNotBlank() }
            ?: document.select("meta[property=og:description]").attr("content")
                .trim().takeIf { it.isNotBlank() }
            ?: jsonObject?.description?.trim()?.takeIf { it.isNotBlank() }
            ?: ""

        val recommendations = document.select("#list_videos_related_videos_items div.item")
            .mapNotNull { it.toSearchResult() }
            .filter { it.url != url }
            .distinctBy { it.url }

        // data is the page URL, not the ld+json contentUrl: that URL has
        // no ?v-acctoken= and answers 403. loadLinks re-fetches the page
        // for fresh tokenized player URLs (tokens expire).
        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            this.posterUrl = jsonObject?.thumbnailUrl
            this.plot = plotText
            this.duration = durationMinutes
            this.recommendations = recommendations
            this.posterHeaders = this@Porn4fansProvider.posterHeaders
            addActors(actors)
        }
    }

    private fun roundedMinutes(totalSeconds: Int): Int? =
        ((totalSeconds + 30) / 60).takeIf { totalSeconds > 0 && it > 0 }

    private fun iso8601Minutes(iso: String?): Int? {
        val match = iso8601DurationRegex.matchEntire(iso?.trim().orEmpty()) ?: return null
        val hours = match.groupValues.getOrNull(1)?.toIntOrNull() ?: 0
        val minutes = match.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
        val seconds = match.groupValues.getOrNull(3)?.toIntOrNull() ?: 0
        return roundedMinutes(hours * 3600 + minutes * 60 + seconds)
    }

    // Player config keys in the page's inline script, e.g.
    //   video_url: 'https://www.porn4fans.com/get_file/5/<hash>/…/13502.mp4/?v-acctoken=…',
    //   video_alt_url: '…/13502_720p.mp4/?v-acctoken=…',
    //   video_alt_url2: 'https://www.porn4fans.com/login-required/' (1080p, locked)
    // The colon anchor keeps video_alt_url2 from matching video_alt_url.
    private val iso8601DurationRegex = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""")
    private val videoUrlRegex = Regex("""video_url:\s*'([^']+)'""")
    private val videoAltUrlRegex = Regex("""video_alt_url:\s*'([^']+)'""")

    private fun usableStreamUrl(url: String?): String? =
        url?.trim()?.takeIf {
            it.startsWith("http") && !it.contains("login-required")
        }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val document = app.get(data).document
        val scripts = document.select("script").joinToString("\n") { it.data() }

        // Link name is the source name; the player UI appends the
        // quality string itself ("${name} ${quality}"), so putting
        // "720p" in the name as well renders as "720p 720p".
        val streams = listOf(
            usableStreamUrl(videoUrlRegex.find(scripts)?.groupValues?.getOrNull(1)) to Qualities.P480,
            usableStreamUrl(videoAltUrlRegex.find(scripts)?.groupValues?.getOrNull(1)) to Qualities.P720,
        ).filter { (url, _) -> url != null }

        var found = false
        for ((url, quality) in streams) {
            callback.invoke(
                newExtractorLink(
                    this.name,
                    this.name,
                    url!!,
                    ExtractorLinkType.VIDEO,
                ) {
                    this.referer = data
                    this.quality = quality.value
                    this.headers = posterHeaders
                }
            )
            found = true
        }
        return found
    }

    data class Response(
        val name: String? = null,
        val thumbnailUrl: String? = null,
        val description: String? = null,
        val duration: String? = null,
        val contentUrl: String? = null
    )
}
