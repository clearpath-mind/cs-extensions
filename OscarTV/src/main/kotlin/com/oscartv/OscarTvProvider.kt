package com.oscartv

import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newLiveSearchResponse
import com.lagradost.cloudstream3.newLiveStreamLoadResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.random.Random

class OscarTvProvider : MainAPI() {

    override var mainUrl = HOSTS.first()
    override var name = "Oscar TV"
    override var lang = "ar"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Anime, TvType.Live)

    companion object {
        /** Encrypted `domains.json` from the app; all hosts serve the same API. */
        private val HOSTS = listOf(
            "https://brightpebblenorthfield.shop",
            "https://copperwillowstationhub.shop",
            "https://emeraldvalleyharborline.shop",
            "https://getmostjson.shop",
            "https://newresources.shop",
            "https://getallmyres.shop",
            "https://quiet-relay.lumora-edge.workers.dev",
            "https://weathered-forest-d8db.manon-lol2000.workers.dev",
        )

        private const val APP_VERSION = "117"
        private const val USER_AGENT = "okhttp/4.12.0"

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }

        @Volatile private var hostIndex = 0
        @Volatile private var timeOffsetSeconds = 0L
        @Volatile private var timeSynced = false

        @Volatile private var homeCache: JsonObject? = null
        @Volatile private var homeCacheAt = 0L

        /** Rotating CDN path prefix, e.g. `/t/tpvlve/ipgy-.../`. */
        private val TOKEN_SEGMENT = Regex("/t/[^/]+/")
    }

    // ---------------------------------------------------------------- transport

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000 + timeOffsetSeconds

    /** The signature embeds the timestamp, so align with the server before the first call. */
    private suspend fun syncServerTime() {
        if (timeSynced) return
        try {
            val res = app.get("${HOSTS[hostIndex]}/api/ping.php", timeout = 6)
            val date = res.headers["Date"] ?: res.headers["date"]
            if (!date.isNullOrBlank()) {
                val parsed = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(date)
                if (parsed != null) {
                    timeOffsetSeconds = parsed.time / 1000 - System.currentTimeMillis() / 1000
                }
            }
        } catch (_: Throwable) {
            // Fall back to the local clock.
        }
        timeSynced = true
    }

    /**
     * Signed GET with mirror failover. A random `_` parameter is always added:
     * Cloudflare can otherwise serve a cached 200/403 for a previous signature.
     */
    private suspend fun api(path: String, query: String? = null): JsonObject? {
        syncServerTime()
        val buster = "_=${Random.nextInt(1, Int.MAX_VALUE)}"
        val fullQuery = if (query.isNullOrBlank()) buster else "$query&$buster"

        for (offset in HOSTS.indices) {
            val index = (hostIndex + offset) % HOSTS.size
            val host = HOSTS[index].trimEnd('/')
            val relative = path.trimStart('/')
            try {
                val res = app.get(
                    "$host/$relative?$fullQuery",
                    headers = OscarSign.headers(relative, nowSeconds()),
                    timeout = 25,
                )
                if (res.code !in 200..299) continue
                val body = json.parseToJsonElement(res.text) as? JsonObject ?: continue
                if (body.str("status") == "error") continue
                if (index != hostIndex) hostIndex = index
                if (mainUrl != host) mainUrl = host
                return body
            } catch (_: Throwable) {
                // Try the next mirror.
            }
        }
        return null
    }

    // ------------------------------------------------------------- json helpers

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.arr(key: String): List<JsonObject> =
        (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

    private fun JsonObject.str(vararg keys: String): String? {
        for (key in keys) {
            val value = (this[key] as? JsonPrimitive)?.contentOrNull ?: continue
            if (value.isNotBlank() && value != "null") return value
        }
        return null
    }

    private fun JsonObject.int(key: String): Int? = str(key)?.toDoubleOrNull()?.toInt()

    private fun JsonObject.dataObj(): JsonObject? = this["data"] as? JsonObject

    private fun JsonObject.dataArr(): List<JsonObject> =
        (this["data"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

    private fun img(path: String?): String? {
        if (path.isNullOrBlank()) return null
        if (path.startsWith("http")) return path
        return mainUrl.trimEnd('/') + "/" + path.trimStart('/')
    }

    /** Real API URL used as a card's internal `url`; `fixUrl` passes http through. */
    private fun apiUrl(path: String, id: Int): String = "${mainUrl.trimEnd('/')}$path?id=$id"

    private fun idOf(url: String): String? =
        Regex("[?&]id=([^&]+)").find(url)?.groupValues?.get(1)

    /** CloudStream `fixUrl` can't mangle a real http(s) URL. */
    private fun kindOf(url: String): String? {
        val p = url.substringBefore('?')
        return when {
            p.contains("/api/anime/episodes/show.php") -> "anime_ep"
            p.contains("/api/episodes/show.php") -> "ep"
            p.contains("/api/movies/show.php") -> "movie"
            p.contains("/api/anime/show.php") -> "anime"
            p.contains("/api/series/show.php") -> "serie"
            p.contains("/api/wrestling/show.php") -> "wrestling"
            p.contains("/api/channels/show.php") -> "channel"
            p.contains("/api/matches/show.php") -> "match"
            else -> null
        }
    }

    private fun JsonObject.tags(): List<String> {
        val raw = this["genres"] as? JsonArray ?: return emptyList()
        return raw.mapNotNull { element ->
            when (element) {
                is JsonPrimitive -> element.contentOrNull
                is JsonObject -> element.str("name_ar", "name", "title")
                else -> null
            }
        }.filter { it.isNotBlank() }
    }

    private fun JsonObject.teamName(key: String): String? {
        val value = this[key] ?: return null
        val name = when (value) {
            is JsonPrimitive -> value.contentOrNull
            is JsonObject -> value.str("name", "name_ar", "title_ar", "title")
            else -> null
        }?.trim()
        if (name.isNullOrBlank() || name == "null") return null
        // Detail endpoints sometimes replace stolen content with a warning string.
        if (name.contains("مسروق") || name.contains("oscartv.app", ignoreCase = true)) return null
        return name
    }

    private fun JsonObject.teamLogo(key: String): String? {
        val obj = this[key] as? JsonObject ?: return null
        return img(obj.str("logo", "image", "icon"))
    }

    // -------------------------------------------------------------------- cards

    private fun channelCard(item: JsonObject): SearchResponse? {
        val id = item.int("id") ?: return null
        val title = item.str("name") ?: return null
        return newLiveSearchResponse(title, apiUrl("/api/channels/show.php", id), TvType.Live, fix = false) {
            posterUrl = img(item.str("logo", "cover"))
        }
    }

    private fun card(item: JsonObject, sectionType: String): SearchResponse? {
        // Today's matches.
        if (sectionType == "today_matches" || item.containsKey("kickoff_ts")) {
            val id = item.int("id") ?: return null
            val home = item.teamName("home_team").orEmpty()
            val away = item.teamName("away_team").orEmpty()
            val title = if (home.isNotBlank() || away.isNotBlank()) "$home × $away" else "مباراة $id"
            val poster = img(item.str("league_logo", "poster", "banner", "thumbnail", "image"))
                ?: item.teamLogo("home_team")
                ?: item.teamLogo("away_team")
            return newLiveSearchResponse(title, apiUrl("/api/matches/show.php", id), TvType.Live, fix = false) {
                posterUrl = poster
            }
        }

        // Spotlight cards carry a target type/id instead of a full object.
        val itemType = item.str("item_type")
        val itemId = item.int("item_id")
        if (itemType != null && itemId != null) {
            val title = item.str("title_ar", "title_en") ?: "$itemType $itemId"
            val poster = img(item.str("bg_image", "logo_image"))
            return when (itemType) {
                "series", "tv" -> newTvSeriesSearchResponse(
                    title, apiUrl("/api/series/show.php", itemId), TvType.TvSeries, fix = false,
                ) { posterUrl = poster }

                "anime" -> newTvSeriesSearchResponse(
                    title, apiUrl("/api/anime/show.php", itemId), TvType.Anime, fix = false,
                ) { posterUrl = poster }

                else -> newMovieSearchResponse(
                    title, apiUrl("/api/movies/show.php", itemId), TvType.Movie, fix = false,
                ) { posterUrl = poster }
            }
        }

        // Episode cards (home "latest episodes" rails) carry their parent's
        // series_title/series_poster but no series id; open the episode itself.
        if (item.containsKey("season_id") && item.containsKey("episode_number") && !item.containsKey("title_ar")) {
            val id = item.int("id") ?: return null
            val episode = item.int("episode_number") ?: 0
            val series = item.str("series_title")
            val label = if (series != null) "$series — الحلقة $episode" else "الحلقة $episode"
            return newMovieSearchResponse(
                label, apiUrl("/api/episodes/show.php", id), TvType.Movie, fix = false,
            ) {
                posterUrl = img(item.str("series_poster", "thumbnail"))
                year = item.str("air_date")?.take(4)?.toIntOrNull()
            }
        }

        val id = item.int("id") ?: return null
        val title = item.str("title_ar", "title_en", "name") ?: return null
        val poster = img(item.str("poster", "cover", "banner", "logo", "thumbnail"))

        if (sectionType == "wrestling" || sectionType == "latest_wrestling") {
            return newMovieSearchResponse(title, apiUrl("/api/wrestling/show.php", id), TvType.Movie, fix = false) {
                posterUrl = poster
            }
        }

        val isAnime = sectionType == "anime"
        val isSeries = when (sectionType) {
            "series", "ongoing_series", "latest_additions", "series_spotlight" -> true
            "most_viewed" -> item.containsKey("episode_count")
            else -> item.containsKey("episode_count")
        }

        return when {
            isAnime -> newTvSeriesSearchResponse(
                title, apiUrl("/api/anime/show.php", id), TvType.Anime, fix = false,
            ) { posterUrl = poster }

            isSeries -> newTvSeriesSearchResponse(
                title, apiUrl("/api/series/show.php", id), TvType.TvSeries, fix = false,
            ) { posterUrl = poster }

            else -> newMovieSearchResponse(
                title, apiUrl("/api/movies/show.php", id), TvType.Movie, fix = false,
            ) { posterUrl = poster }
        }
    }

    // ----------------------------------------------------------------- main page

    override val mainPage = mainPageOf(
        "rail:today_matches" to "مباريات اليوم",
        "rail:movies_top" to "رائج اليوم",
        "rail:latest_episodes" to "أحدث الحلقات",
        "rail:series_spotlight" to "مسلسلات مميزة",
        "rail:movies_spotlight" to "أفلام مميزة",
        "rail:most_viewed" to "الأكثر مشاهدة",
        "rail:ongoing_series" to "مسلسلات تُعرض",
        "rail:latest_additions" to "أحدث الإضافات",
        "rail:latest_wrestling" to "أحدث عروض المصارعة",
        "browse:movies" to "أفلام",
        "browse:series" to "مسلسلات",
        "browse:anime" to "أنمي",
        "browse:channels" to "قنوات مباشرة",
        "browse:wrestling" to "مصارعة",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val key = request.data
        val items = when {
            key.startsWith("browse:") -> browse(key.removePrefix("browse:"), page)
            key.startsWith("rail:") -> if (page > 1) emptyList() else rail(key.removePrefix("rail:"))
            else -> emptyList()
        }
        val hasNext = key.startsWith("browse:") && items.isNotEmpty()
        return newHomePageResponse(request.name, items, hasNext)
    }

    private suspend fun home(force: Boolean = false): JsonObject? {
        val cached = homeCache
        val now = System.currentTimeMillis()
        if (!force && cached != null && now - homeCacheAt < 60_000L) return cached
        val fresh = api("api/v2/home.php", "app_version=$APP_VERSION")
        if (fresh != null) {
            homeCache = fresh
            homeCacheAt = now
        }
        return fresh ?: cached
    }

    private suspend fun rail(type: String): List<SearchResponse> {
        val sections = home()?.dataObj()?.arr("sections") ?: return emptyList()
        val section = sections.firstOrNull {
            it.str("section_type") == type && it.arr("items").isNotEmpty()
        } ?: return emptyList()
        return section.arr("items").mapNotNull { card(it, type) }
    }

    private suspend fun browse(kind: String, page: Int): List<SearchResponse> {
        val (path, query, type) = when (kind) {
            "movies" -> Triple("api/movies/", "page=$page&limit=20&app_version=$APP_VERSION", "movies")
            "series" -> Triple("api/series/", "page=$page&limit=20&app_version=$APP_VERSION", "series")
            "anime" -> Triple("api/anime/", "page=$page&limit=20&app_version=$APP_VERSION", "anime")
            "channels" -> Triple("api/channels/", "page=$page&limit=20", "channels")
            "wrestling" -> Triple("api/wrestling/", "page=$page&limit=20", "wrestling")
            else -> return emptyList()
        }
        val data = api(path, query) ?: return emptyList()
        return data.dataArr().mapNotNull { item ->
            if (type == "channels") channelCard(item) else card(item, type)
        }
    }

    // -------------------------------------------------------------------- search

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val data = api("api/search/all.php", "q=$encoded&limit=20&app_version=$APP_VERSION")?.dataObj()
            ?: return emptyList()

        val out = mutableListOf<SearchResponse>()
        data.obj("movies")?.dataArr()?.mapNotNullTo(out) { card(it, "movies") }
        data.obj("series")?.dataArr()?.mapNotNullTo(out) { card(it, "series") }
        data.obj("anime")?.dataArr()?.mapNotNullTo(out) { card(it, "anime") }
        data.obj("wrestling")?.dataArr()?.mapNotNullTo(out) { card(it, "wrestling") }
        data.obj("channels")?.dataArr()?.mapNotNullTo(out) { channelCard(it) }
        return out.distinctBy { it.url }
    }

    // ---------------------------------------------------------------------- load

    override suspend fun load(url: String): LoadResponse? {
        val kind = kindOf(url) ?: return null
        val id = idOf(url) ?: return null
        return when (kind) {
            "movie" -> loadMovie(id, url)
            "serie" -> loadSeries(id, url, anime = false)
            "anime" -> loadSeries(id, url, anime = true)
            "ep" -> loadEpisode(id, anime = false, url = url)
            "anime_ep" -> loadEpisode(id, anime = true, url = url)
            "channel" -> loadChannel(id, url)
            "match" -> loadMatch(id, url)
            "wrestling" -> loadWrestling(id, url)
            else -> null
        }
    }

    private suspend fun loadMovie(id: String, url: String): LoadResponse? {
        val data = api("api/movies/show.php", "id=$id")?.dataObj() ?: return null
        val title = data.str("title_ar", "title_en", "original_title") ?: return null
        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            posterUrl = img(data.str("poster", "banner"))
            plot = data.str("story", "story_en", "tagline")
            year = data.int("release_year") ?: data.str("release_date")?.take(4)?.toIntOrNull()
            tags = data.tags()
        }
    }

    private suspend fun loadSeries(id: String, url: String, anime: Boolean): LoadResponse? {
        val base = if (anime) "api/anime" else "api/series"
        val data = api("$base/show.php", "id=$id")?.dataObj() ?: return null
        val title = data.str("title_ar", "title_en", "name") ?: return null

        val episodes = mutableListOf<EpisodeHolder>()
        val seasons = data.arr("seasons")
        for (season in seasons) {
            val seasonId = season.int("id") ?: season.int("season_id") ?: continue
            val seasonNumber = season.int("season_number") ?: 1
            val path = if (anime) "api/anime/episodes/" else "api/episodes/"
            val items = api(path, "season_id=$seasonId")?.dataArr() ?: emptyList()
            items.forEachIndexed { index, item ->
                val episodeId = item.int("id") ?: return@forEachIndexed
                episodes += EpisodeHolder(
                    id = episodeId,
                    season = seasonNumber,
                    number = item.int("episode_number") ?: (index + 1),
                    thumbnail = item.str("thumbnail"),
                    anime = anime,
                )
            }
        }

        return newTvSeriesLoadResponse(
            title, url, if (anime) TvType.Anime else TvType.TvSeries,
            episodes.map {
                newEpisode(
                    if (it.anime) apiUrl("/api/anime/episodes/show.php", it.id) else apiUrl("/api/episodes/show.php", it.id),
                    initializer = {
                        name = "الحلقة ${it.number}"
                        season = it.season
                        episode = it.number
                        posterUrl = img(it.thumbnail)
                    },
                    fix = false,
                )
            },
        ) {
            posterUrl = img(data.str("poster", "banner"))
            plot = data.str("story", "tagline", "description")
            year = data.int("release_year") ?: data.str("release_date")?.take(4)?.toIntOrNull()
            tags = data.tags()
        }
    }

    private data class EpisodeHolder(
        val id: Int,
        val season: Int,
        val number: Int,
        val thumbnail: String?,
        val anime: Boolean,
    )

    private suspend fun loadEpisode(id: String, anime: Boolean, url: String): LoadResponse? {
        val path = if (anime) "api/anime/episodes/show.php" else "api/episodes/show.php"
        val data = api(path, "id=$id")?.dataObj() ?: return null
        val series = data.str("series_title", "series_title_en") ?: "الحلقة"
        val season = data.int("season_number") ?: 1
        val number = data.int("episode_number") ?: 0
        val title = if (season > 1) "$series — الموسم $season الحلقة $number" else "$series — الحلقة $number"

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            posterUrl = img(data.str("series_poster", "series_banner", "thumbnail"))
            plot = data.str("description")
            year = data.str("series_year")?.toIntOrNull()
        }
    }

    private suspend fun loadChannel(id: String, url: String): LoadResponse? {
        val data = api("api/channels/show.php", "id=$id")?.dataObj() ?: return null
        val title = data.str("name") ?: return null
        return newLiveStreamLoadResponse(title, url, url) {
            posterUrl = img(data.str("logo", "cover"))
            plot = data.str("description")
            tags = listOfNotNull(data.str("category_label", "category"), data.str("country_name", "country"))
        }
    }

    private suspend fun loadMatch(id: String, url: String): LoadResponse? {
        val data = api("api/matches/show.php", "id=$id")?.dataObj() ?: return null
        val home = data.teamName("home_team").orEmpty()
        val away = data.teamName("away_team").orEmpty()
        val title = if (home.isNotBlank() || away.isNotBlank()) "$home × $away" else "مباراة $id"
        val poster = img(data.str("league_logo"))
            ?: data.teamLogo("home_team")
            ?: data.teamLogo("away_team")
        return newLiveStreamLoadResponse(title, url, url) {
            posterUrl = poster
            plot = data.str("league_name")
            tags = listOfNotNull(data.str("league_name"), data.str("status"))
        }
    }

    private suspend fun loadWrestling(id: String, url: String): LoadResponse? {
        val data = api("api/wrestling/show.php", "id=$id")?.dataObj() ?: return null
        val title = data.str("title_ar", "title_en") ?: return null
        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            posterUrl = img(data.str("poster", "banner"))
            plot = data.str("description")
            year = data.int("release_year") ?: data.str("air_date")?.take(4)?.toIntOrNull()
        }
    }

    // --------------------------------------------------------------------- links

    private data class RawLink(val url: String, val server: String?, val quality: String?)

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val links = mutableListOf<RawLink>()
        val kind = kindOf(data) ?: return false
        val id = idOf(data) ?: return false

        when (kind) {
            "movie" -> collectVod(api("api/movies/show.php", "id=$id")?.dataObj(), links)
            "wrestling" -> collectVod(api("api/wrestling/show.php", "id=$id")?.dataObj(), links)
            "ep" -> collectVod(api("api/episodes/show.php", "id=$id")?.dataObj(), links)
            "anime_ep" -> collectVod(api("api/anime/episodes/show.php", "id=$id")?.dataObj(), links)

            "channel" -> {
                val channel = api("api/channels/show.php", "id=$id")?.dataObj() ?: return false
                channel.arr("streams").forEach { stream ->
                    stream.str("stream_url")?.let {
                        links += RawLink(it, stream.str("server_name"), stream.str("quality"))
                    }
                }
            }

            "match" -> {
                val match = api("api/matches/show.php", "id=$id")?.dataObj() ?: return false
                match.arr("channels").forEach { channel ->
                    val server = channel.str("channel_name") ?: channel.str("server_name")
                    channel.arr("streams").forEach { stream ->
                        stream.str("stream_url")?.let {
                            links += RawLink(it, server, stream.str("quality"))
                        }
                    }
                }
            }

            else -> return false
        }

        var emitted = false
        val seen = HashSet<String>()
        for (link in links) {
            if (!link.url.startsWith("http")) continue
            if (!seen.add(stableKey(link.url))) continue

            val master = fetchMaster(link.url)
            if (master != null && master.variants.isNotEmpty()) {
                for ((variantUrl, height) in master.variants) {
                    if (!seen.add(stableKey(variantUrl))) continue
                    emitLink(
                        name = label(link.server, height),
                        url = variantUrl,
                        type = ExtractorLinkType.M3U8,
                        quality = height ?: qualityValue(link.quality),
                        callback = callback,
                    )
                }
                emitted = true
                continue
            }

            val type = if (link.url.contains(".mp4", ignoreCase = true)) {
                ExtractorLinkType.VIDEO
            } else {
                ExtractorLinkType.M3U8
            }
            val quality = master?.bestHeight ?: qualityValue(link.quality)
            emitLink(
                name = label(link.server, quality),
                url = link.url,
                type = type,
                quality = quality,
                callback = callback,
            )
            emitted = true
        }
        return emitted
    }

    private suspend fun emitLink(
        name: String,
        url: String,
        type: ExtractorLinkType,
        quality: Int,
        callback: (ExtractorLink) -> Unit,
    ) {
        callback(
            newExtractorLink(this.name, name, url, type) {
                this.quality = quality
                this.headers = mapOf("User-Agent" to USER_AGENT)
            }
        )
    }

    private fun collectVod(data: JsonObject?, into: MutableList<RawLink>) {
        if (data == null) return
        for (field in listOf("watch_links", "download_links")) {
            data.arr(field).forEach { link ->
                link.str("url")?.let {
                    into += RawLink(it, link.str("server_name"), link.str("quality"))
                }
            }
        }
    }

    private fun label(server: String?, quality: Int?): String {
        val parts = listOfNotNull(
            server?.takeIf { it.isNotBlank() },
            quality?.takeIf { it != Qualities.Unknown.value }?.let { "${it}p" },
        )
        return parts.joinToString(" ").ifBlank { name }
    }

    private data class Master(val variants: List<Pair<String, Int?>>, val bestHeight: Int?)

    /** CDN object identity, ignoring the rotating `/t/<token>/` path segment. */
    private fun stableKey(url: String): String = url.replace(TOKEN_SEGMENT, "/t/")

    /**
     * The CDN serves HLS masters as `index.css`. Parse the variant list so each
     * quality becomes a real link. When a "variant" points at the same CDN
     * object as the master (placeholder/notice playlists do this) it is
     * dropped, and the caller plays the master itself.
     */
    private suspend fun fetchMaster(url: String): Master? {
        return try {
            val body = app.get(url, headers = mapOf("User-Agent" to USER_AGENT), timeout = 15).text
            if (!body.contains("#EXTM3U")) return null
            val base = url.substringBeforeLast('/')
            val self = stableKey(url)
            val lines = body.lineSequence().map { it.trim() }.toList()
            val variants = mutableListOf<Pair<String, Int?>>()
            var bestHeight: Int? = null
            for (index in lines.indices) {
                val line = lines[index]
                if (!line.startsWith("#EXT-X-STREAM-INF")) continue
                val height = Regex("RESOLUTION=\\d+x(\\d+)")
                    .find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (height != null && (bestHeight == null || height > bestHeight!!)) bestHeight = height
                val next = lines.getOrNull(index + 1)
                    ?.takeIf { it.isNotBlank() && !it.startsWith("#") } ?: continue
                val absolute = if (next.startsWith("http")) next else "$base/${next.trimStart('/')}"
                if (stableKey(absolute) == self) continue
                variants += absolute to height
            }
            Master(variants.distinctBy { stableKey(it.first) }, bestHeight)
        } catch (_: Throwable) {
            null
        }
    }

    private fun qualityValue(raw: String?): Int {
        val value = raw?.trim()?.lowercase() ?: return Qualities.Unknown.value
        when {
            value.contains("2160") || value.contains("4k") -> return 2160
            value.contains("1440") -> return 1440
            value.contains("1080") || value.contains("fhd") -> return 1080
            value.contains("720") || value == "hd" -> return 720
            value.contains("480") -> return 480
            value.contains("360") -> return 360
            value.contains("240") -> return 240
        }
        val number = Regex("(\\d{3,4})").find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: return Qualities.Unknown.value
        return Qualities.entries.firstOrNull { it.value == number }?.value ?: number
    }
}
