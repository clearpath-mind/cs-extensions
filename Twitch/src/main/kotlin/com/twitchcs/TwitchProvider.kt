package com.twitchcs

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newLiveSearchResponse
import com.lagradost.cloudstream3.newLiveStreamLoadResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap

class TwitchProvider : MainAPI() {
    override var mainUrl = "https://www.twitch.tv"
    override var name = "Twitch"
    override val hasMainPage = true
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Live, TvType.Movie)
    override val getMainPageTimeoutMs = 60_000L

    private val sectionTop = "top"
    private val sectionFollowed = "followed"

    override val mainPage = mainPageOf(
        sectionTop to "Top Live",
        sectionFollowed to "Followed Live",
    )

    private data class CachedRow(
        val items: List<SearchResponse>,
        val hasNext: Boolean,
        val timestamp: Long,
    )

    private val rowCache = ConcurrentHashMap<String, CachedRow>()
    private val rowTtlMs = 3 * 60 * 1000L
    private val pageSize = 20
    private val maxWalkPages = 25

    /**
     * Payload carried in card urls and through load() into loadLinks().
     * kind = "channel" (live) or "video" (VOD).
     */
    data class LinkData(
        @JsonProperty("kind") val kind: String = "channel",
        @JsonProperty("login") val login: String? = null,
        @JsonProperty("displayName") val displayName: String? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("game") val game: String? = null,
        @JsonProperty("viewers") val viewers: Int? = null,
        @JsonProperty("preview") val preview: String? = null,
        @JsonProperty("profile") val profile: String? = null,
        @JsonProperty("tags") val tags: List<String>? = null,
        @JsonProperty("videoId") val videoId: String? = null,
        @JsonProperty("durationSec") val durationSec: Int? = null,
        @JsonProperty("views") val views: Int? = null,
        @JsonProperty("createdAt") val createdAt: String? = null,
        @JsonProperty("ownerLogin") val ownerLogin: String? = null,
        @JsonProperty("ownerName") val ownerName: String? = null,
    )

    private fun TwitchGql.StreamEntry.toCard(): SearchResponse {
        val data = LinkData(
            kind = "channel",
            login = login,
            displayName = displayName,
            title = title,
            game = gameName,
            viewers = viewers,
            preview = previewUrl,
            profile = profileUrl,
            tags = tags.takeIf { it.isNotEmpty() },
        ).toJson()
        // Card title is the broadcast title; falls back to the channel name.
        return newLiveSearchResponse(title?.takeIf { it.isNotBlank() } ?: displayName, data, TvType.Live) {
            this.posterUrl = TwitchGql.thumb(previewUrl)
        }
    }

    private fun TwitchGql.VideoEntry.toCard(): SearchResponse {
        val data = LinkData(
            kind = "video",
            login = ownerLogin,
            displayName = ownerName,
            title = title,
            game = gameName,
            preview = previewUrl,
            profile = ownerProfile,
            videoId = id,
            durationSec = lengthSeconds,
            views = viewCount,
            createdAt = createdAt,
            ownerLogin = ownerLogin,
            ownerName = ownerName,
        ).toJson()
        val year = createdAt?.take(4)?.toIntOrNull()
        return newMovieSearchResponse(title, data, TvType.Movie) {
            this.posterUrl = TwitchGql.thumb(previewUrl)
            this.year = year
        }
    }

    private suspend fun fetchSectionPage(
        section: String,
        after: String?,
    ): TwitchGql.StreamPage? = when (section) {
        sectionFollowed -> TwitchGql.followedPage(pageSize, after)
        else -> TwitchGql.topStreams(pageSize, after)
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val section = request.data
        if (section == sectionFollowed && !TwitchAuth.isLoggedIn()) {
            return newHomePageResponse(emptyList(), false)
        }
        val key = "$section:$page"
        rowCache[key]?.takeIf { System.currentTimeMillis() - it.timestamp < rowTtlMs }?.let {
            return newHomePageResponse(
                listOf(HomePageList(request.name, it.items, isHorizontalImages = true)),
                it.hasNext,
            )
        }
        // GraphQL pagination is cursor-based while CloudStream passes a page
        // index: walk from the first page to the requested one (bounded),
        // which also survives process restarts without cursor bookkeeping.
        var after: String? = null
        var result: TwitchGql.StreamPage? = null
        val target = page.coerceIn(1, maxWalkPages)
        for (p in 1..target) {
            result = fetchSectionPage(section, after) ?: break
            if (p == target) break
            if (!result.hasNext) break
            after = result.nextCursor ?: break
        }
        val items = result?.entries.orEmpty().map { it.toCard() }
        val hasNext = result?.hasNext == true && items.isNotEmpty()
        rowCache[key] = CachedRow(items, hasNext, System.currentTimeMillis())
        return newHomePageResponse(
            listOf(HomePageList(request.name, items, isHorizontalImages = true)),
            hasNext,
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val (streams, videos) = coroutineScope {
            val streamsDeferred = async { TwitchGql.searchStreams(q, pageSize) }
            val videosDeferred = async { TwitchGql.searchVideos(q, pageSize) }
            streamsDeferred.await() to videosDeferred.await()
        }
        val results = mutableListOf<SearchResponse>()
        results.addAll(streams.map { it.toCard() })
        results.addAll(videos.map { it.toCard() })
        return results
    }

    private val videoUrlRegex = Regex("""twitch\.tv/videos/(\d+)""")
    private val channelUrlRegex = Regex("""twitch\.tv/([^/?#]+)""")
    private val reservedPaths = setOf(
        "videos", "directory", "clip", "clips", "following", "settings",
        "login", "signup", "downloads", "p", "search", "collections",
    )

    private fun parseLinkData(url: String): LinkData? {
        val trimmed = url.trim()
        if (trimmed.startsWith("{")) {
            runCatching { parseJson<LinkData>(trimmed) }.getOrNull()?.let { return it }
        }
        videoUrlRegex.find(trimmed)?.let { m ->
            return LinkData(kind = "video", videoId = m.groupValues[1])
        }
        channelUrlRegex.find(trimmed)?.let { m ->
            val login = m.groupValues[1].lowercase()
            if (login !in reservedPaths) {
                return LinkData(kind = "channel", login = login)
            }
        }
        return null
    }

    override suspend fun load(url: String): LoadResponse {
        val data = parseLinkData(url)
            ?: throw IllegalStateException("Unsupported Twitch url: $url")
        return if (data.kind == "video") loadVideo(url, data) else loadChannel(url, data)
    }

    private fun formatCount(count: Int): String =
        if (count >= 1_000_000) "${count / 1_000_000}.${(count % 1_000_000) / 100_000}M"
        else if (count >= 1_000) "${count / 1_000}.${(count % 1_000) / 100}K"
        else count.toString()

    private suspend fun loadChannel(url: String, data: LinkData): LoadResponse {
        val login = data.login?.trim()?.lowercase()
            ?: throw IllegalStateException("Missing channel login")
        // Refresh live state; fall back to the card data when offline/failed.
        val (liveUser, videos) = coroutineScope {
            val userDeferred = async { runCatching { TwitchGql.usersStream(login) }.getOrNull() }
            val videosDeferred = async { runCatching { TwitchGql.userVideos(login, 12) }.getOrNull().orEmpty() }
            userDeferred.await() to videosDeferred.await()
        }
        val stream = liveUser?.stream
        val displayName = liveUser?.displayName?.takeIf { it.isNotBlank() }
            ?: data.displayName?.takeIf { it.isNotBlank() }
            ?: login
        val title = stream?.broadcaster?.broadcastSettings?.title ?: data.title
        val game = stream?.game?.displayName ?: data.game
        val viewers = stream?.viewersCount ?: data.viewers
        val preview = stream?.previewImageURL ?: data.preview
        val profile = liveUser?.profileImageURL ?: data.profile
        val tags = stream?.freeformTags.orEmpty().mapNotNull { it.name }
            .ifEmpty { data.tags.orEmpty() }
        val isLive = stream != null
        val plot = buildString {
            title?.takeIf { it.isNotBlank() }?.let { append("📺 $it<br><br>") }
            game?.takeIf { it.isNotBlank() }?.let { append("🎮 $it<br><br>") }
            viewers?.let { append("👁 ${formatCount(it)} watching now<br><br>") }
            if (tags.isNotEmpty()) append("🏷 ${tags.joinToString(" · ")}<br><br>")
            append("twitch.tv/$login")
        }.trim().takeIf { it.isNotBlank() }
        val cardData = LinkData(
            kind = "channel",
            login = login,
            displayName = displayName,
            title = title,
            game = game,
            viewers = viewers,
            preview = preview,
            profile = profile,
            tags = tags.takeIf { it.isNotEmpty() },
        )
        val recommendations = videos
            .filter { it.id.isNotBlank() }
            .map { it.toCard() }
        return newLiveStreamLoadResponse(
            name = displayName,
            url = "https://www.twitch.tv/$login",
            dataUrl = cardData.toJson(),
        ) {
            this.posterUrl = TwitchGql.thumb(preview) ?: profile
            this.backgroundPosterUrl = TwitchGql.thumb(preview)
            this.plot = plot
            this.tags = buildList {
                add(if (isLive) "Live" else "Offline")
                game?.takeIf { it.isNotBlank() }?.let { add(it) }
                addAll(tags)
            }.distinct()
            this.actors = listOf(
                ActorData(
                    Actor(displayName, profile),
                    roleString = game?.takeIf { it.isNotBlank() }
                        ?: if (isLive) "Live now" else "Offline",
                )
            )
            this.recommendations = recommendations.takeIf { it.isNotEmpty() }
        }
    }

    private suspend fun loadVideo(url: String, data: LinkData): LoadResponse {
        val videoId = data.videoId?.trim()
            ?: throw IllegalStateException("Missing video id")
        val entry = TwitchGql.videoById(videoId)
        val title = entry?.title ?: data.title?.takeIf { it.isNotBlank() } ?: "Twitch VOD"
        val game = entry?.gameName ?: data.game
        val ownerLogin = entry?.ownerLogin ?: data.ownerLogin ?: data.login
        val ownerName = entry?.ownerName ?: data.ownerName ?: data.displayName
        val ownerProfile = entry?.ownerProfile ?: data.profile
        val preview = entry?.previewUrl ?: data.preview
        val durationSec = entry?.lengthSeconds ?: data.durationSec
        val views = entry?.viewCount ?: data.views
        val createdAt = entry?.createdAt ?: data.createdAt
        val recommendations = if (!ownerLogin.isNullOrBlank()) {
            runCatching { TwitchGql.userVideos(ownerLogin, 12) }.getOrNull().orEmpty()
                .filter { it.id != videoId }
                .map { it.toCard() }
        } else {
            emptyList()
        }
        val plot = buildString {
            game?.takeIf { it.isNotBlank() }?.let { append("🎮 $it<br><br>") }
            ownerName?.takeIf { it.isNotBlank() }?.let { append("📺 $it<br><br>") }
            views?.let { append("👁 ${formatCount(it)} views<br><br>") }
            append("twitch.tv/videos/$videoId")
        }.trim().takeIf { it.isNotBlank() }
        val cardData = LinkData(
            kind = "video",
            login = ownerLogin,
            displayName = ownerName,
            title = title,
            game = game,
            preview = preview,
            profile = ownerProfile,
            videoId = videoId,
            durationSec = durationSec,
            views = views,
            createdAt = createdAt,
            ownerLogin = ownerLogin,
            ownerName = ownerName,
        )
        return newMovieLoadResponse(
            name = title,
            url = "https://www.twitch.tv/videos/$videoId",
            type = TvType.Movie,
            dataUrl = cardData.toJson(),
        ) {
            this.posterUrl = TwitchGql.thumb(preview)
            this.backgroundPosterUrl = TwitchGql.thumb(preview)
            this.plot = plot
            this.year = createdAt?.take(4)?.toIntOrNull()
            this.duration = durationSec?.let { (it + 30) / 60 }
            this.tags = buildList {
                game?.takeIf { it.isNotBlank() }?.let { add(it) }
                ownerName?.takeIf { it.isNotBlank() }?.let { add(it) }
            }.distinct().takeIf { it.isNotEmpty() }
            this.actors = ownerName?.takeIf { it.isNotBlank() }?.let { name ->
                listOf(
                    ActorData(
                        Actor(name, ownerProfile),
                        roleString = game?.takeIf { it.isNotBlank() } ?: "Channel",
                    )
                )
            }
            this.recommendations = recommendations.takeIf { it.isNotEmpty() }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val parsed = parseLinkData(data) ?: return false
        return if (parsed.kind == "video") {
            val id = parsed.videoId?.takeIf { it.isNotBlank() } ?: return false
            TwitchPlayback.emitVodLinks(id, callback)
        } else {
            val login = parsed.login?.takeIf { it.isNotBlank() } ?: return false
            TwitchPlayback.emitLiveLinks(login, callback)
        }
    }
}
