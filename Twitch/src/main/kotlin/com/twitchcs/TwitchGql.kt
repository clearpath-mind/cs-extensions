package com.twitchcs

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.ObjectMapper
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Minimal client for Twitch's internal GraphQL endpoint (the same one the
 * web/mobile clients use). One POST endpoint serves browsing, search,
 * followed streams and playback tokens, anonymously or with the user's
 * OAuth token when logged in. Query shapes follow the public Twitch web
 * client operations; reimplemented here, not copied from any client.
 */
object TwitchGql {
    // Public client id shipped by Twitch's own web client; Xtra and other
    // third-party clients use the same public identifier.
    const val CLIENT_ID = "kd1unb4b3q4t58fwlpcbzcbnm76a8fp"

    // Device-flow-enabled public client (the one Xtra ships for its Helix
    // login): Twitch rejects CLIENT_ID at /oauth2/device with
    // "invalid client" since Sep 2026, while this id returns device codes.
    // Authed GQL calls must send the Client-Id the token was issued for.
    const val LOGIN_CLIENT_ID = "ilfexgv3nnljz3isbm257gzwrzr7bi"
    const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    private const val GQL_URL = "https://gql.twitch.tv/gql"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
    private val mapper = ObjectMapper()

    // ---- Models -----------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class GqlError(
        @JsonProperty("message") val message: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class PageInfo(
        @JsonProperty("hasNextPage") val hasNextPage: Boolean? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Game(
        @JsonProperty("id") val id: String? = null,
        @JsonProperty("displayName") val displayName: String? = null,
        @JsonProperty("slug") val slug: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Tag(
        @JsonProperty("name") val name: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class BroadcastSettings(
        @JsonProperty("title") val title: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Broadcaster(
        @JsonProperty("id") val id: String? = null,
        @JsonProperty("login") val login: String? = null,
        @JsonProperty("displayName") val displayName: String? = null,
        @JsonProperty("profileImageURL") val profileImageURL: String? = null,
        @JsonProperty("broadcastSettings") val broadcastSettings: BroadcastSettings? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class StreamNode(
        @JsonProperty("id") val id: String? = null,
        @JsonProperty("previewImageURL") val previewImageURL: String? = null,
        @JsonProperty("viewersCount") val viewersCount: Int? = null,
        @JsonProperty("createdAt") val createdAt: String? = null,
        @JsonProperty("freeformTags") val freeformTags: List<Tag>? = null,
        @JsonProperty("game") val game: Game? = null,
        @JsonProperty("broadcaster") val broadcaster: Broadcaster? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Edge(
        @JsonProperty("cursor") val cursor: String? = null,
        @JsonProperty("node") val node: StreamNode? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class StreamConnection(
        @JsonProperty("edges") val edges: List<Edge>? = null,
        @JsonProperty("pageInfo") val pageInfo: PageInfo? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TopStreamsData(
        @JsonProperty("streams") val streams: StreamConnection? = null,
        @JsonProperty("searchStreams") val searchStreams: StreamConnection? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TopStreamsResponse(
        @JsonProperty("data") val data: TopStreamsData? = null,
        @JsonProperty("errors") val errors: List<GqlError>? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class LiveUser(
        @JsonProperty("id") val id: String? = null,
        @JsonProperty("login") val login: String? = null,
        @JsonProperty("displayName") val displayName: String? = null,
        @JsonProperty("profileImageURL") val profileImageURL: String? = null,
        @JsonProperty("stream") val stream: StreamNode? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class UsersStreamData(
        @JsonProperty("users") val users: List<LiveUser>? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class UsersStreamResponse(
        @JsonProperty("data") val data: UsersStreamData? = null,
        @JsonProperty("errors") val errors: List<GqlError>? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class FollowedNode(
        @JsonProperty("id") val id: String? = null,
        @JsonProperty("login") val login: String? = null,
        @JsonProperty("displayName") val displayName: String? = null,
        @JsonProperty("profileImageURL") val profileImageURL: String? = null,
        @JsonProperty("stream") val stream: StreamNode? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class FollowedEdge(
        @JsonProperty("cursor") val cursor: String? = null,
        @JsonProperty("node") val node: FollowedNode? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class FollowedConnection(
        @JsonProperty("edges") val edges: List<FollowedEdge>? = null,
        @JsonProperty("pageInfo") val pageInfo: PageInfo? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class FollowedUser(
        @JsonProperty("followedLiveUsers") val followedLiveUsers: FollowedConnection? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class FollowedData(
        @JsonProperty("user") val user: FollowedUser? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class FollowedResponse(
        @JsonProperty("data") val data: FollowedData? = null,
        @JsonProperty("errors") val errors: List<GqlError>? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class VideoOwner(
        @JsonProperty("id") val id: String? = null,
        @JsonProperty("login") val login: String? = null,
        @JsonProperty("displayName") val displayName: String? = null,
        @JsonProperty("profileImageURL") val profileImageURL: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class VideoNode(
        @JsonProperty("id") val id: String? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("lengthSeconds") val lengthSeconds: Int? = null,
        @JsonProperty("previewThumbnailURL") val previewThumbnailURL: String? = null,
        @JsonProperty("createdAt") val createdAt: String? = null,
        @JsonProperty("viewCount") val viewCount: Int? = null,
        @JsonProperty("broadcastType") val broadcastType: String? = null,
        @JsonProperty("game") val game: Game? = null,
        @JsonProperty("owner") val owner: VideoOwner? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class VideoEdge(
        @JsonProperty("cursor") val cursor: String? = null,
        @JsonProperty("node") val node: VideoNode? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class VideoConnection(
        @JsonProperty("edges") val edges: List<VideoEdge>? = null,
        @JsonProperty("pageInfo") val pageInfo: PageInfo? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class UserVideosUser(
        @JsonProperty("displayName") val displayName: String? = null,
        @JsonProperty("login") val login: String? = null,
        @JsonProperty("profileImageURL") val profileImageURL: String? = null,
        @JsonProperty("videos") val videos: VideoConnection? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class UserVideosData(
        @JsonProperty("user") val user: UserVideosUser? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class UserVideosResponse(
        @JsonProperty("data") val data: UserVideosData? = null,
        @JsonProperty("errors") val errors: List<GqlError>? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class SearchVideosConnection(
        @JsonProperty("items") val items: List<VideoNode>? = null,
        @JsonProperty("cursor") val cursor: String? = null,
        @JsonProperty("pageInfo") val pageInfo: PageInfo? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class SearchFor(
        @JsonProperty("videos") val videos: SearchVideosConnection? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class SearchVideosData(
        @JsonProperty("searchFor") val searchFor: SearchFor? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class SearchVideosResponse(
        @JsonProperty("data") val data: SearchVideosData? = null,
        @JsonProperty("errors") val errors: List<GqlError>? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class VideoData(
        @JsonProperty("video") val video: VideoNode? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class VideoResponse(
        @JsonProperty("data") val data: VideoData? = null,
        @JsonProperty("errors") val errors: List<GqlError>? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class PlaybackToken(
        @JsonProperty("signature") val signature: String? = null,
        @JsonProperty("value") val value: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class StreamTokenData(
        @JsonProperty("streamPlaybackAccessToken") val token: PlaybackToken? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class StreamTokenResponse(
        @JsonProperty("data") val data: StreamTokenData? = null,
        @JsonProperty("errors") val errors: List<GqlError>? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class VideoTokenData(
        @JsonProperty("videoPlaybackAccessToken") val token: PlaybackToken? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class VideoTokenResponse(
        @JsonProperty("data") val data: VideoTokenData? = null,
        @JsonProperty("errors") val errors: List<GqlError>? = null,
    )

    // Helix streams/followed (the device-login client is Helix-only:
    // gql.twitch.tv rejects its Client-Id as invalid).
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class HelixStream(
        @JsonProperty("id") val id: String? = null,
        @JsonProperty("user_id") val userId: String? = null,
        @JsonProperty("user_login") val userLogin: String? = null,
        @JsonProperty("user_name") val userName: String? = null,
        @JsonProperty("game_id") val gameId: String? = null,
        @JsonProperty("game_name") val gameName: String? = null,
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("viewer_count") val viewerCount: Int? = null,
        @JsonProperty("started_at") val startedAt: String? = null,
        @JsonProperty("thumbnail_url") val thumbnailUrl: String? = null,
        @JsonProperty("tags") val tags: List<String>? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class HelixPagination(
        @JsonProperty("cursor") val cursor: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class HelixStreamsResponse(
        @JsonProperty("data") val data: List<HelixStream>? = null,
        @JsonProperty("pagination") val pagination: HelixPagination? = null,
        @JsonProperty("error") val error: String? = null,
        @JsonProperty("message") val message: String? = null,
    )

    // ---- Queries ------------------------------------------------------------

    private const val STREAM_FIELDS = """
        id previewImageURL viewersCount createdAt
        freeformTags { name }
        game { id displayName slug }
        broadcaster {
          id login displayName profileImageURL(width: 300)
          broadcastSettings { title }
        }
    """

    private const val TOP_STREAMS_QUERY = """
        query TopStreams(${'$'}first: Int, ${'$'}after: Cursor) {
          streams(first: ${'$'}first, after: ${'$'}after, options: { sort: VIEWER_COUNT }) {
            edges { cursor node { $STREAM_FIELDS } }
            pageInfo { hasNextPage }
          }
        }
    """

    private const val SEARCH_STREAMS_QUERY = """
        query SearchStreams(${'$'}query: String!, ${'$'}first: Int) {
          searchStreams(userQuery: ${'$'}query, first: ${'$'}first) {
            edges { cursor node { $STREAM_FIELDS } }
            pageInfo { hasNextPage }
          }
        }
    """

    private const val USERS_STREAM_QUERY = """
        query UsersStream(${'$'}logins: [String!]) {
          users(logins: ${'$'}logins) {
            id login displayName profileImageURL(width: 300)
            stream { $STREAM_FIELDS }
          }
        }
    """

    private const val FOLLOWED_STREAMS_QUERY = """
        query UserFollowedStreams(${'$'}first: Int, ${'$'}after: Cursor) {
          user {
            followedLiveUsers(first: ${'$'}first, after: ${'$'}after) {
              edges {
                cursor
                node {
                  id login displayName profileImageURL(width: 300)
                  stream { $STREAM_FIELDS }
                }
              }
              pageInfo { hasNextPage }
            }
          }
        }
    """

    private const val VIDEO_FIELDS = """
        id title lengthSeconds previewThumbnailURL createdAt viewCount broadcastType
        game { id displayName slug }
        owner { id login displayName profileImageURL(width: 300) }
    """

    private const val USER_VIDEOS_QUERY = """
        query UserVideos(${'$'}login: String, ${'$'}first: Int) {
          user(login: ${'$'}login, lookupType: ALL) {
            displayName login profileImageURL(width: 300)
            videos(first: ${'$'}first, types: [ARCHIVE], sort: TIME) {
              edges { cursor node { $VIDEO_FIELDS } }
              pageInfo { hasNextPage }
            }
          }
        }
    """

    private const val SEARCH_VIDEOS_QUERY = """
        query SearchVideos(${'$'}query: String!, ${'$'}first: Int, ${'$'}after: String) {
          searchFor(userQuery: ${'$'}query, platform: "", target: { cursor: ${'$'}after, index: VOD, limit: ${'$'}first }) {
            videos {
              cursor
              items { $VIDEO_FIELDS }
              pageInfo { hasNextPage }
            }
          }
        }
    """

    private const val VIDEO_QUERY = """
        query Video(${'$'}id: ID) {
          video(id: ${'$'}id) { $VIDEO_FIELDS }
        }
    """

    private const val STREAM_TOKEN_QUERY = """
        query StreamPlaybackAccessToken(${'$'}login: String!, ${'$'}platform: String!, ${'$'}playerType: String!) {
          streamPlaybackAccessToken(channelName: ${'$'}login, params: { platform: ${'$'}platform, playerType: ${'$'}playerType }) {
            signature value
          }
        }
    """

    private const val VIDEO_TOKEN_QUERY = """
        query VideoPlaybackAccessToken(${'$'}id: ID!, ${'$'}platform: String!, ${'$'}playerType: String!) {
          videoPlaybackAccessToken(id: ${'$'}id, params: { platform: ${'$'}platform, playerType: ${'$'}playerType }) {
            signature value
          }
        }
    """

    // ---- Transport ------------------------------------------------------------

    private fun deviceId(): String = UUID.randomUUID().toString().replace("-", "")

    private fun headers(includeAuth: Boolean): Map<String, String> {
        // Twitch rejects requests whose Client-Id doesn't match the client
        // the OAuth token was issued for, so authed calls use the stored
        // token client-id (ilfexg... for device login, kd1unb... for a pasted
        // Xtra gql_token2); anonymous calls keep CLIENT_ID.
        val authedClientId = if (includeAuth) {
            TwitchAuth.clientId()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val out = mutableMapOf(
            "Client-Id" to (authedClientId ?: CLIENT_ID),
            "X-Device-Id" to deviceId(),
            "Content-Type" to "application/json",
        )
        if (includeAuth) {
            TwitchAuth.token()?.takeIf { it.isNotBlank() }?.let {
                out["Authorization"] = "OAuth $it"
            }
        }
        return out
    }

    private suspend fun postText(
        operationName: String,
        query: String,
        variables: Map<String, Any?>,
        includeAuth: Boolean,
    ): String? = withContext(Dispatchers.IO) {
        try {
            val payload = mapper.writeValueAsString(
                mapOf(
                    "operationName" to operationName,
                    "variables" to variables,
                    "query" to query,
                )
            )
            val request = Request.Builder()
                .url(GQL_URL)
                .post(payload.toRequestBody("application/json".toMediaType()))
                .apply { headers(includeAuth).forEach { (k, v) -> header(k, v) } }
                .build()
            client.newCall(request).execute().use { res ->
                if (!res.isSuccessful) return@withContext null
                res.body?.string()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun isIntegrityError(errors: List<GqlError>?): Boolean =
        errors?.any { it.message?.contains("failed integrity check", ignoreCase = true) == true } == true

    // ---- Normalized entries ---------------------------------------------------

    data class StreamEntry(
        val login: String,
        val displayName: String,
        val title: String?,
        val gameName: String?,
        val viewers: Int?,
        val previewUrl: String?,
        val profileUrl: String?,
        val tags: List<String>,
        val startedAt: String?,
    )

    data class StreamPage(
        val entries: List<StreamEntry>,
        val hasNext: Boolean,
        val nextCursor: String?,
    )

    data class VideoEntry(
        val id: String,
        val title: String,
        val lengthSeconds: Int?,
        val previewUrl: String?,
        val createdAt: String?,
        val viewCount: Int?,
        val gameName: String?,
        val ownerLogin: String?,
        val ownerName: String?,
        val ownerProfile: String? = null,
    )

    private fun StreamNode.toEntry(): StreamEntry? {
        val b = broadcaster ?: return null
        val login = b.login?.takeIf { it.isNotBlank() } ?: return null
        return StreamEntry(
            login = login,
            displayName = b.displayName?.takeIf { it.isNotBlank() } ?: login,
            title = b.broadcastSettings?.title,
            gameName = game?.displayName,
            viewers = viewersCount,
            previewUrl = previewImageURL,
            profileUrl = b.profileImageURL,
            tags = freeformTags.orEmpty().mapNotNull { it.name },
            startedAt = createdAt,
        )
    }

    private fun VideoNode.toEntry(): VideoEntry? {
        val vid = id?.takeIf { it.isNotBlank() } ?: return null
        val ttl = title?.takeIf { it.isNotBlank() } ?: return null
        return VideoEntry(
            id = vid,
            title = ttl,
            lengthSeconds = lengthSeconds,
            previewUrl = previewThumbnailURL,
            createdAt = createdAt,
            viewCount = viewCount,
            gameName = game?.displayName,
            ownerLogin = owner?.login,
            ownerName = owner?.displayName,
            ownerProfile = owner?.profileImageURL,
        )
    }

    // ---- Calls ------------------------------------------------------------------

    suspend fun topStreams(first: Int = 20, after: String? = null): StreamPage? {
        val text = postText(
            "TopStreams", TOP_STREAMS_QUERY,
            mapOf("first" to first, "after" to after),
            includeAuth = false,
        ) ?: return null
        val resp = runCatching { parseJson<TopStreamsResponse>(text) }.getOrNull() ?: return null
        if (isIntegrityError(resp.errors)) return null
        val conn = resp.data?.streams ?: return null
        val edges = conn.edges.orEmpty()
        return StreamPage(
            entries = edges.mapNotNull { it.node?.toEntry() },
            hasNext = conn.pageInfo?.hasNextPage == true,
            nextCursor = edges.lastOrNull()?.cursor,
        )
    }

    suspend fun searchStreams(query: String, first: Int = 20): List<StreamEntry> {
        val text = postText(
            "SearchStreams", SEARCH_STREAMS_QUERY,
            mapOf("query" to query, "first" to first),
            includeAuth = false,
        ) ?: return emptyList()
        val resp = runCatching { parseJson<TopStreamsResponse>(text) }.getOrNull() ?: return emptyList()
        if (isIntegrityError(resp.errors)) return emptyList()
        return resp.data?.searchStreams?.edges.orEmpty().mapNotNull { it.node?.toEntry() }
    }

    suspend fun usersStream(login: String): LiveUser? {
        val text = postText(
            "UsersStream", USERS_STREAM_QUERY,
            mapOf("logins" to listOf(login)),
            includeAuth = false,
        ) ?: return null
        val resp = runCatching { parseJson<UsersStreamResponse>(text) }.getOrNull() ?: return null
        if (isIntegrityError(resp.errors)) return null
        return resp.data?.users?.firstOrNull()
    }

    suspend fun followedStreamsGql(first: Int = 20, after: String? = null): StreamPage? {
        if (TwitchAuth.token().isNullOrBlank()) return null
        val text = postText(
            "UserFollowedStreams", FOLLOWED_STREAMS_QUERY,
            mapOf("first" to first, "after" to after),
            includeAuth = true,
        ) ?: run {
            TwitchAuth.noteFollowedStatus("GQL followed: request failed (no/invalid response)")
            return null
        }
        val resp = runCatching { parseJson<FollowedResponse>(text) }.getOrNull() ?: return null
        if (isIntegrityError(resp.errors)) {
            TwitchAuth.noteFollowedStatus("GQL followed: failed integrity check")
            return null
        }
        val conn = resp.data?.user?.followedLiveUsers ?: run {
            val err = resp.errors?.firstOrNull()?.message
            TwitchAuth.noteFollowedStatus("GQL followed: no user${err?.let { " - $it" }.orEmpty()}")
            return null
        }
        val edges = conn.edges.orEmpty()
        val entries = edges.mapNotNull { edge ->
            val node = edge.node ?: return@mapNotNull null
            val login = node.login?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val stream = node.stream
            StreamEntry(
                login = login,
                displayName = node.displayName?.takeIf { it.isNotBlank() } ?: login,
                title = stream?.broadcaster?.broadcastSettings?.title,
                gameName = stream?.game?.displayName,
                viewers = stream?.viewersCount,
                previewUrl = stream?.previewImageURL,
                profileUrl = node.profileImageURL,
                tags = stream?.freeformTags.orEmpty().mapNotNull { it.name },
                startedAt = stream?.createdAt,
            )
        }
        TwitchAuth.noteFollowedStatus("GQL followed: OK, ${entries.size} live")
        return StreamPage(
            entries = entries,
            hasNext = conn.pageInfo?.hasNextPage == true,
            nextCursor = edges.lastOrNull()?.cursor,
        )
    }

    /**
     * Followed live streams via Helix (`streams/followed`), the API that
     * accepts the device-login client/token pair (Bearer + its Client-Id).
     */
    suspend fun helixFollowedStreams(first: Int = 20, after: String? = null): StreamPage? =
        withContext(Dispatchers.IO) {
            val token = TwitchAuth.token() ?: return@withContext null
            val clientIdVal = TwitchAuth.clientId()?.takeIf { it.isNotBlank() } ?: LOGIN_CLIENT_ID
            var uid = TwitchAuth.userId()
            if (uid.isNullOrBlank()) {
                val login = TwitchAuth.loginName?.takeIf { it.isNotBlank() } ?: return@withContext null
                uid = usersStream(login)?.id?.takeIf { it.isNotBlank() } ?: return@withContext null
                TwitchAuth.storeUserId(uid)
            }
            try {
                val url = buildString {
                    append("https://api.twitch.tv/helix/streams/followed")
                    append("?user_id=${java.net.URLEncoder.encode(uid, "UTF-8")}")
                    append("&first=$first")
                    if (!after.isNullOrBlank()) {
                        append("&after=${java.net.URLEncoder.encode(after, "UTF-8")}")
                    }
                }
                val request = Request.Builder()
                    .url(url)
                    .header("Client-Id", clientIdVal)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                client.newCall(request).execute().use { res ->
                    val text = res.body?.string().orEmpty()
                    if (!res.isSuccessful) {
                        val err = runCatching { parseJson<HelixStreamsResponse>(text) }.getOrNull()
                        val detail = err?.message ?: err?.error
                        TwitchAuth.noteFollowedStatus(
                            "Helix followed: HTTP ${res.code}${detail?.let { " - $it" }.orEmpty()}"
                        )
                        return@withContext null
                    }
                    if (text.isBlank()) {
                        TwitchAuth.noteFollowedStatus("Helix followed: empty response")
                        return@withContext null
                    }
                    val resp = runCatching { parseJson<HelixStreamsResponse>(text) }.getOrNull()
                        ?: run {
                            TwitchAuth.noteFollowedStatus("Helix followed: unparseable response")
                            return@withContext null
                        }
                    val cursor = resp.pagination?.cursor
                    val page = StreamPage(
                        entries = resp.data.orEmpty().mapNotNull { hs ->
                            val hsLogin = hs.userLogin?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                            StreamEntry(
                                login = hsLogin,
                                displayName = hs.userName?.takeIf { it.isNotBlank() } ?: hsLogin,
                                title = hs.title,
                                gameName = hs.gameName,
                                viewers = hs.viewerCount,
                                previewUrl = hs.thumbnailUrl,
                                profileUrl = null,
                                tags = hs.tags.orEmpty(),
                                startedAt = hs.startedAt,
                            )
                        },
                        hasNext = !cursor.isNullOrBlank(),
                        nextCursor = cursor,
                    )
                    TwitchAuth.noteFollowedStatus("Helix followed: OK, ${page.entries.size} live")
                    page
                }
            } catch (e: Exception) {
                TwitchAuth.noteFollowedStatus("Helix followed: error ${e.javaClass.simpleName}")
                null
            }
        }

    /**
     * Followed page using whichever API matches the token's issuing client:
     * Helix for the device-login client, GQL for a pasted kd1unb token,
     * each falling back to the other.
     */
    suspend fun followedPage(first: Int = 20, after: String? = null): StreamPage? {
        val helixFirst = TwitchAuth.clientId() == LOGIN_CLIENT_ID
        val primary = if (helixFirst) {
            helixFollowedStreams(first, after)
        } else {
            followedStreamsGql(first, after)
        }
        if (primary != null) return primary
        return if (helixFirst) {
            followedStreamsGql(first, after)
        } else {
            helixFollowedStreams(first, after)
        }
    }

    suspend fun userVideos(login: String, first: Int = 12): List<VideoEntry> {
        val text = postText(
            "UserVideos", USER_VIDEOS_QUERY,
            mapOf("login" to login, "first" to first),
            includeAuth = false,
        ) ?: return emptyList()
        val resp = runCatching { parseJson<UserVideosResponse>(text) }.getOrNull() ?: return emptyList()
        if (isIntegrityError(resp.errors)) return emptyList()
        return resp.data?.user?.videos?.edges.orEmpty().mapNotNull { it.node?.toEntry() }
    }

    suspend fun searchVideos(query: String, first: Int = 20): List<VideoEntry> {
        val text = postText(
            "SearchVideos", SEARCH_VIDEOS_QUERY,
            mapOf("query" to query, "first" to first, "after" to null),
            includeAuth = false,
        ) ?: return emptyList()
        val resp = runCatching { parseJson<SearchVideosResponse>(text) }.getOrNull() ?: return emptyList()
        if (isIntegrityError(resp.errors)) return emptyList()
        return resp.data?.searchFor?.videos?.items.orEmpty().mapNotNull { it.toEntry() }
    }

    suspend fun videoById(id: String): VideoEntry? {
        val text = postText(
            "Video", VIDEO_QUERY,
            mapOf("id" to id),
            includeAuth = false,
        ) ?: return null
        val resp = runCatching { parseJson<VideoResponse>(text) }.getOrNull() ?: return null
        if (isIntegrityError(resp.errors)) return null
        return resp.data?.video?.toEntry()
    }

    private suspend fun streamToken(login: String, includeAuth: Boolean): PlaybackToken? {
        val text = postText(
            "StreamPlaybackAccessToken", STREAM_TOKEN_QUERY,
            mapOf("login" to login, "platform" to "web", "playerType" to "site"),
            includeAuth = includeAuth,
        ) ?: return null
        val resp = runCatching { parseJson<StreamTokenResponse>(text) }.getOrNull() ?: return null
        if (isIntegrityError(resp.errors)) return null
        return resp.data?.token
    }

    /**
     * Live token. An authed attempt is only paired correctly when the token
     * was issued for CLIENT_ID (gql.twitch.tv rejects the Helix login
     * client); any authed failure falls back to an anonymous token.
     */
    suspend fun liveToken(login: String): PlaybackToken? {
        val authed = !TwitchAuth.token().isNullOrBlank() && TwitchAuth.clientId() == CLIENT_ID
        if (authed) {
            val token = streamToken(login, includeAuth = true)
            if (token != null && token.value?.contains("\"forbidden\":true") != true) {
                return token
            }
        }
        return streamToken(login, includeAuth = false)
    }

    private suspend fun videoToken(id: String, includeAuth: Boolean): PlaybackToken? {
        val text = postText(
            "VideoPlaybackAccessToken", VIDEO_TOKEN_QUERY,
            mapOf("id" to id, "platform" to "web", "playerType" to "site"),
            includeAuth = includeAuth,
        ) ?: return null
        val resp = runCatching { parseJson<VideoTokenResponse>(text) }.getOrNull() ?: return null
        if (isIntegrityError(resp.errors)) return null
        return resp.data?.token
    }

    suspend fun vodToken(id: String): PlaybackToken? {
        val authed = !TwitchAuth.token().isNullOrBlank() && TwitchAuth.clientId() == CLIENT_ID
        if (authed) {
            val token = videoToken(id, includeAuth = true)
            if (token != null && token.value?.contains("\"forbidden\":true") != true) {
                return token
            }
        }
        return videoToken(id, includeAuth = false)
    }

    /** `https://static-cdn.jtvnw.net/previews-ttv/live_user_x-{width}x{height}.jpg` → real size. */
    fun thumb(url: String?, width: Int = 1280, height: Int = 720): String? {
        if (url.isNullOrBlank()) return null
        return url.replace("{width}", width.toString()).replace("{height}", height.toString())
    }

    /**
     * Live preview with a per-minute cache-buster: the CDN path never
     * changes while a stream is live, so the fixed URL stays in the image
     * loader's disk cache forever. The query changes the cache key each
     * minute (the CDN ignores it) while remaining stable within a minute.
     */
    fun liveThumb(url: String?): String? =
        thumb(url)?.let { "$it?t=${System.currentTimeMillis() / 60_000L}" }
}
