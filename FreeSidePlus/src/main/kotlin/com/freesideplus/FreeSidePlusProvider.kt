package com.freesideplus

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class WpRendered(
    @JsonProperty("rendered") val rendered: String? = null,
)

data class WpPost(
    @JsonProperty("id") val id: Int = 0,
    @JsonProperty("link") val link: String? = null,
    @JsonProperty("date") val date: String? = null,
    @JsonProperty("title") val title: WpRendered? = null,
    @JsonProperty("content") val content: WpRendered? = null,
    @JsonProperty("featured_media") val featuredMedia: Int = 0,
    @JsonProperty("categories") val categories: List<Int>? = null,
)

data class WpMediaSize(
    @JsonProperty("source_url") val sourceUrl: String? = null,
)

data class WpMediaDetails(
    @JsonProperty("sizes") val sizes: Map<String, WpMediaSize>? = null,
)

data class WpMedia(
    @JsonProperty("id") val id: Int = 0,
    @JsonProperty("source_url") val sourceUrl: String? = null,
    @JsonProperty("media_details") val mediaDetails: WpMediaDetails? = null,
)

data class WpCategory(
    @JsonProperty("id") val id: Int = 0,
    @JsonProperty("name") val name: String? = null,
)

data class LinkData(
    @JsonProperty("id") val id: Int = 0,
)

data class FspServer(
    @JsonProperty("label") val label: String? = null,
    @JsonProperty("embed") val embed: String? = null,
    @JsonProperty("download") val download: String? = null,
)

data class FspSeries(
    @JsonProperty("id") val id: Int = 0,
    @JsonProperty("name") val name: String? = null,
    @JsonProperty("url") val url: String? = null,
)

/** Payload of the theme's `fsp/v1/episode/{id}` route, the same one fx.js uses. */
data class FspEpisode(
    @JsonProperty("id") val id: Int = 0,
    @JsonProperty("servers") val servers: List<FspServer>? = null,
    @JsonProperty("desc") val desc: String? = null,
    @JsonProperty("season") val season: String? = null,
    @JsonProperty("runtime") val runtime: String? = null,
    @JsonProperty("quality") val quality: String? = null,
    @JsonProperty("year") val year: String? = null,
    @JsonProperty("num") val num: String? = null,
    @JsonProperty("title") val title: String? = null,
    @JsonProperty("url") val url: String? = null,
    @JsonProperty("thumb") val thumb: String? = null,
    @JsonProperty("thumb_lg") val thumbLg: String? = null,
    @JsonProperty("date") val date: String? = null,
    @JsonProperty("series") val series: FspSeries? = null,
)

class FreeSidePlusProvider : MainAPI() {
    override var mainUrl = "https://freesideplus.plus"
    private val apiBase = "$mainUrl/wp-json/wp/v2"
    override var name = "FreeSidePlus"
    override val hasMainPage = true
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Movie)
    override val getMainPageTimeoutMs = 60_000L

    // The JSON API usually answers in well under a second, but the theme has
    // been slow in the past; cap every request so one stuck call cannot pin a
    // load or search indefinitely. NiceHttp timeouts are in SECONDS — the old
    // 30_000L meant ~8 hours. Lists/media get the tighter cap; single-post
    // payloads (episode JSON, full content HTML) get 30s.
    private val apiTimeoutSec = 30L
    private val apiListTimeoutSec = 15L

    // Editorial order: Latest, then the main shows.
    override val mainPage = mainPageOf(
        "0" to "Latest Episodes",
        "37" to "Side+ Saturdays",
        "34" to "Sidecast",
        "36" to "BTS",
    )

    // Site art is portrait (1280x1920, 2:3); these categories render vertical cards.
    private val verticalCategories = setOf(37) // Side+ Saturdays

    // Full fields (with content HTML) — only for single-post load()/loadLinks().
    private val postFields = "_fields=id,link,date,title,content,categories,featured_media"
    // List fields (no content): the full post HTML is ~45x the payload
    // (122KB vs 2.6KB for 12 posts) and cards never use it.
    private val listFields = "_fields=id,link,date,title,categories,featured_media"
    private val yearRegex = Regex("""\b(19|20)\d{2}\b""")
    private val durationRegex = Regex("""\b(\d{1,2}):(\d{2})(?::(\d{2}))?\b""")
    private val qualitySuffixRegex = Regex("""\s*\(?\d{3,4}p\)?\s*$""", RegexOption.IGNORE_CASE)
    private val brokenSchemeRegex = Regex("""^(https?://)\s+""")
    private val pageRegex = Regex("[?&]page=(\\d+)")
    private val leadingEpisodeRegex = Regex("""^(?:ep|episode)\.?\s*(\d{1,4})\b""", RegexOption.IGNORE_CASE)

    private fun unescape(s: String): String = Parser.unescapeEntities(s, false).trim()

    // Media IDs repeat across rows and paginations — cache hits skip the
    // /media round-trip entirely. The key carries orientation too: the same
    // post appears in horizontal rows (Latest) and in
    // the vertical Side+ Saturdays row, which need different crops.
    private val posterCache = ConcurrentHashMap<String, String>()

    private fun posterKey(id: Int, vertical: Boolean): String = "$id:${if (vertical) "v" else "h"}"

    private data class CachedRow(
        val timestamp: Long,
        val items: List<SearchResponse>,
        val hasNext: Boolean,
    )
    // Homepage has no app-level cache; a short TTL makes back-nav/initial
    // revisit instant without noticeably delaying new episodes.
    private val rowCache = ConcurrentHashMap<String, CachedRow>()
    private val rowTtlMs = 3 * 60 * 1000L

    private data class CachedEpisode(
        val timestamp: Long,
        val episode: FspEpisode,
    )
    // load() and loadLinks() want the same payload; caching it makes opening an
    // episode cost one request instead of two.
    private val episodeCache = ConcurrentHashMap<Int, CachedEpisode>()
    private val episodeTtlMs = 10 * 60 * 1000L

    // TTL checks only skip stale reads; without a cap the maps keep every key
    // for the whole session. Trim on write once a map grows past its budget.
    private val posterCacheMax = 600
    private val episodeCacheMax = 200
    private val rowCacheMax = 100

    private fun <K, V> trimCache(map: ConcurrentHashMap<K, V>, max: Int, isExpired: (V) -> Boolean) {
        if (map.size <= max) return
        map.entries.removeAll { isExpired(it.value) }
        if (map.size > max) map.clear()
    }

    /** Everything load()/loadLinks() need, straight from the theme's episode route. */
    private suspend fun fetchEpisode(id: Int): FspEpisode? {
        if (id <= 0) return null
        val now = System.currentTimeMillis()
        episodeCache[id]?.takeIf { now - it.timestamp < episodeTtlMs }
            ?.let { return it.episode }
        val episode = runCatching {
            parseJson<FspEpisode>(
                app.get("$mainUrl/wp-json/fsp/v1/episode/$id", timeout = apiTimeoutSec).text
            ).takeIf { it.title?.isNotBlank() == true }
        }.getOrNull() ?: return null
        episodeCache[id] = CachedEpisode(now, episode)
        trimCache(episodeCache, episodeCacheMax) { now - it.timestamp > episodeTtlMs }
        return episode
    }

    /** Some server rows ship broken ("https:// bysevepoin.com/…"); drop the gap. */
    private fun normalizeEmbed(url: String?): String? =
        url?.trim()
            ?.replace(brokenSchemeRegex) { it.groupValues[1] }
            ?.takeIf { it.startsWith("http") }

    /** "Mirror" rows that are not videos: Side+ landing pages and raw image assets. */
    private fun isJunkServer(url: String): Boolean =
        url.contains("sideplus.com", true) || url.contains("imgix.net", true)

    /** The site occasionally puts unrelated copy in the description field. */
    private val junkPlots = listOf(
        "You will immediately log out of this account",
        "Click here to apply",
    )

    private fun plotText(raw: String?): String? =
        raw?.trim()?.takeIf { plot ->
            plot.isNotBlank() && junkPlots.none { plot.contains(it, ignoreCase = true) }
        }

    /** "November 5, 2026" -> "5 Nov 2026". */
    private fun formatApiDate(value: String?): String? {
        val raw = value?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return try {
            val parsed = java.text.SimpleDateFormat("MMMM d, yyyy", java.util.Locale.US)
                .parse(raw) ?: return null
            java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.US).format(parsed)
        } catch (_: Exception) { null }
    }

    /** "BTS [2026]" -> "2026"; null when the season just repeats the series name. */
    private fun seasonLabel(season: String?, seriesName: String?): String? {
        var label = season?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val name = seriesName?.trim().orEmpty()
        if (name.isNotEmpty() && label.startsWith(name, ignoreCase = true)) {
            label = label.substring(name.length)
        }
        label = label.trim(' ', '-', '–', '—', ':', '[', ']', '(', ')')
        return label.takeIf { it.isNotBlank() && !it.equals(name, ignoreCase = true) }
    }

    /**
     * "#264 – We End On GTA". Titles that already open with "Episode N" are
     * renumbered the same way ("Episode 45" -> "#45") so numbering is
     * consistent; the series suffix is dropped first.
     */
    private fun formatEpisodeTitle(raw: String?, num: String?, seriesName: String?): String? {
        val cleaned = raw?.let(::cleanTitle)?.takeIf { it.isNotBlank() } ?: return null
        val title = trimSeriesSuffix(cleaned, seriesName) ?: cleaned
        val leading = leadingEpisodeRegex.find(title)
        val number = leading?.groupValues?.getOrNull(1)
            ?: num?.trim()?.takeIf { it.isNotEmpty() }
            ?: return title
        val rest = if (leading != null) {
            title.substring(leading.range.last + 1).trim(' ', '-', '–', '—', ':', '.', ',')
        } else {
            title
        }
        return if (rest.isBlank()) "#$number" else "#$number – $rest"
    }

    /** "00:25:01" / "25:01" -> minutes, rounded up like the site's own runtime. */
    private fun runtimeMinutes(value: String?): Int? {
        val match = value?.let { durationRegex.find(it) } ?: return null
        val parts = match.groupValues
        val totalSeconds = if (parts[3].isNotEmpty()) {
            (parts[1].toIntOrNull() ?: 0) * 3600 +
                (parts[2].toIntOrNull() ?: 0) * 60 +
                (parts[3].toIntOrNull() ?: 0)
        } else {
            (parts[1].toIntOrNull() ?: 0) * 60 + (parts[2].toIntOrNull() ?: 0)
        }
        return (totalSeconds + 30) / 60
    }

    private var categoryNames: Map<Int, String>? = null
    private val categoryNamesLock = Mutex()
    private var categoryNamesFailedAt = 0L
    private val categoryNamesRetryMs = 60_000L

    private suspend fun getCategoryNames(): Map<Int, String> {
        categoryNames?.let { return it }
        // Home rows load concurrently; without the lock each cold row would
        // fire its own categories request before the first one lands.
        return categoryNamesLock.withLock {
            categoryNames?.let { return@withLock it }
            // A failing endpoint is retried once a minute, not once per row.
            if (System.currentTimeMillis() - categoryNamesFailedAt < categoryNamesRetryMs) {
                return@withLock emptyMap()
            }
            val map = runCatching {
                parseJson<List<WpCategory>>(
                    app.get(
                        "$apiBase/categories?per_page=100&_fields=id,name",
                        timeout = apiListTimeoutSec,
                    ).text
                ).mapNotNull { cat ->
                    val n = cat.name?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    cat.id to Parser.unescapeEntities(n, false)
                }.toMap()
            }.getOrNull()
            // Do not cache a failed call for the rest of the session.
            if (!map.isNullOrEmpty()) categoryNames = map
            else categoryNamesFailedAt = System.currentTimeMillis()
            map.orEmpty()
        }
    }

    /** "2026-09-25T20:37:01" -> "25 Sep 2026". */
    private fun formatDate(iso: String): String? {
        return try {
            val parsed = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                .parse(iso.substring(0, 10)) ?: return null
            java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.US).format(parsed)
        } catch (_: Exception) { null }
    }

    /** Drops trailing quality tokens sites bake into titles ("… (1080p)"). */
    private fun cleanTitle(raw: String): String =
        unescape(raw).replace(qualitySuffixRegex, "").trim()

    /**
     * Drops a trailing "| Show" or "[Show]" when it just repeats the series
     * tag ("Don't Overthink It | Side+ Saturdays", "Episode 45 [Fine Or
     * Fucked]"). Bare suffixes are kept: "BTS" is part of the real title.
     */
    private fun trimSeriesSuffix(title: String?, seriesName: String?): String? {
        val clean = title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = seriesName?.trim()?.takeIf { it.isNotEmpty() } ?: return clean
        val escaped = Regex.escape(name)
        val pattern = Regex(
            """\s*(?:\|\s*\[?$escaped\]?|\[$escaped])\s*$""",
            RegexOption.IGNORE_CASE,
        )
        return clean.replace(pattern, "").trim().takeIf { it.isNotBlank() } ?: clean
    }

    /**
     * Poster URL for a featured image. Site originals are portrait (1280x1920),
     * so horizontal cards use the theme's landscape crops while vertical cards
     * use the 2:3 sizes.
     */
    private fun posterUrl(media: WpMedia, vertical: Boolean = false): String? {
        val sizes = media.mediaDetails?.sizes
        val preferred = if (vertical) {
            listOf("medium_large", "large", "1536x1536")
        } else {
            listOf("jannah-image-post", "jannah-image-large")
        }
        preferred.firstNotNullOfOrNull { name ->
            sizes?.get(name)?.sourceUrl?.takeIf { it.startsWith("http") }
        }?.let { return it }
        return media.sourceUrl?.takeIf { it.startsWith("http") }
    }

    private suspend fun fetchPosters(ids: List<Int>, vertical: Boolean = false): Map<Int, String> {
        val wanted = ids.filter { it > 0 }.distinct()
        if (wanted.isEmpty()) return emptyMap()
        val cached = wanted.mapNotNull { id ->
            posterCache[posterKey(id, vertical)]?.let { id to it }
        }.toMap()
        val missing = wanted.filter { posterCache[posterKey(it, vertical)] == null }
        if (missing.isEmpty()) return cached
        val fetched = runCatching {
            val url = "$apiBase/media?include=${missing.joinToString(",")}" +
                "&per_page=100&_fields=id,source_url,media_details"
            parseJson<List<WpMedia>>(
                app.get(url, timeout = apiListTimeoutSec).text
            ).mapNotNull { media ->
                val thumb = posterUrl(media, vertical) ?: return@mapNotNull null
                media.id to thumb
            }.toMap()
        }.getOrNull().orEmpty()
        fetched.forEach { (id, url) -> posterCache[posterKey(id, vertical)] = url }
        if (posterCache.size > posterCacheMax) posterCache.clear()
        return cached + fetched
    }

    private fun toSearchResponse(
        post: WpPost,
        posters: Map<Int, String>,
        seriesName: String? = null,
    ): SearchResponse? {
        if (post.id <= 0) return null
        val title = trimSeriesSuffix(post.title?.rendered?.let(::cleanTitle), seriesName)
            ?: return null
        return newMovieSearchResponse(title, LinkData(post.id).toJson(), TvType.Movie) {
            this.posterUrl = posters[post.featuredMedia]
        }
    }

    private suspend fun fetchPosts(url: String): Pair<List<WpPost>, Boolean> {
        // A network/timeout failure must not throw through getMainPage/search:
        // an empty row/list is recoverable, a thrown error is not. The
        // recommendation callers already runCatching around this.
        val res = runCatching { app.get(url, timeout = apiListTimeoutSec) }.getOrNull()
            ?: return emptyList<WpPost>() to false
        val posts = runCatching { parseJson<List<WpPost>>(res.text) }.getOrNull().orEmpty()
        val totalPages = (0 until res.headers.size)
            .firstOrNull { res.headers.name(it).equals("X-WP-TotalPages", ignoreCase = true) }
            ?.let { res.headers.value(it).toIntOrNull() }
        val page = pageRegex.find(url)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        // Missing total-pages header on an empty page means the request failed
        // (or ran past the end); claiming hasNext would paginate forever.
        val hasNext = posts.isNotEmpty() && (totalPages == null || page < totalPages)
        return posts to hasNext
    }

    private suspend fun postsToCards(
        posts: List<WpPost>,
        vertical: Boolean = false,
    ): List<SearchResponse> {
        if (posts.isEmpty()) return emptyList()
        // Category names feed the card-title cleanup; they are cached after
        // the first call, so run them alongside the poster lookup.
        val (posters, names) = coroutineScope {
            val postersDeferred = async {
                fetchPosters(posts.map { it.featuredMedia }, vertical)
            }
            val namesDeferred = async { getCategoryNames() }
            postersDeferred.await() to namesDeferred.await()
        }
        return posts.mapNotNull { post ->
            toSearchResponse(post, posters, post.categories?.firstOrNull()?.let { names[it] })
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val catId = request.data.toIntOrNull() ?: 0
        val vertical = catId in verticalCategories
        val key = "$catId:$page"
        rowCache[key]?.takeIf { System.currentTimeMillis() - it.timestamp < rowTtlMs }?.let {
            return newHomePageResponse(
                listOf(HomePageList(request.name, it.items, isHorizontalImages = !vertical)),
                it.hasNext,
            )
        }
        val url = buildString {
            append("$apiBase/posts?per_page=12&page=$page&$listFields")
            append("&orderby=date&order=desc")
            if (catId > 0) append("&categories=$catId")
        }
        val (posts, hasNext) = fetchPosts(url)
        val items = postsToCards(posts, vertical)
        rowCache[key] = CachedRow(System.currentTimeMillis(), items, hasNext)
        trimCache(rowCache, rowCacheMax) { System.currentTimeMillis() - it.timestamp > rowTtlMs }
        return newHomePageResponse(
            listOf(HomePageList(request.name, items, isHorizontalImages = !vertical)),
            hasNext,
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val url = "$apiBase/posts?search=${URLEncoder.encode(query.trim(), "UTF-8")}" +
            "&per_page=20&$listFields&orderby=relevance"
        val (posts, _) = fetchPosts(url)
        return postsToCards(posts)
    }

    private suspend fun fetchPost(id: Int, fields: String = postFields): WpPost? {
        if (id <= 0) return null
        return runCatching {
            parseJson<WpPost>(
                app.get("$apiBase/posts/$id?$fields", timeout = apiTimeoutSec).text
            ).takeIf { it.id > 0 }
        }.getOrNull()
    }

    override suspend fun load(url: String): LoadResponse {
        val id = runCatching { parseJson<LinkData>(url).id }.getOrNull() ?: 0
        fetchEpisode(id)?.let { return loadFromEpisode(url, id, it) }
        // Fallback for when the theme route is unavailable.
        return loadFromPost(url, id)
    }

    /** Title, plot, runtime, poster and servers in a single request. */
    private suspend fun loadFromEpisode(url: String, id: Int, episode: FspEpisode): LoadResponse {
        val seriesName = episode.series?.name?.let(::cleanTitle)?.takeIf { it.isNotBlank() }
        val title = formatEpisodeTitle(episode.title, episode.num, seriesName) ?: seriesName ?: "Episode"
        val vertical = episode.series?.id?.let { it in verticalCategories } == true
        val recommendations = episode.series?.id?.takeIf { it > 0 }?.let { catId ->
            runCatching {
                val (related, _) = fetchPosts(
                    "$apiBase/posts?categories=$catId&exclude=$id" +
                        "&per_page=12&$listFields&orderby=date&order=desc"
                )
                postsToCards(related, vertical)
            }.getOrNull()
        }.orEmpty()
        val year = episode.year?.trim()?.toIntOrNull()
        val tags = buildList {
            seriesName?.let(::add)
            seasonLabel(episode.season, seriesName)
                ?.takeIf { it != episode.year?.trim() }
                ?.let(::add)
            formatApiDate(episode.date)?.let(::add)
        }.distinct().takeIf { it.isNotEmpty() }
        val poster = episode.thumbLg?.takeIf { it.startsWith("http") }
            ?: episode.thumb?.takeIf { it.startsWith("http") }
        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot = plotText(episode.desc)
            this.tags = tags
            this.year = year
            this.duration = runtimeMinutes(episode.runtime)
            this.recommendations = recommendations.takeIf { it.isNotEmpty() }
        }
    }

    private suspend fun loadFromPost(url: String, id: Int): LoadResponse {
        val post = fetchPost(id) ?: throw IllegalStateException("Post not found")
        val rawTitle = post.title?.rendered?.let(::cleanTitle)?.takeIf { it.isNotBlank() } ?: "Episode"
        val frag = post.content?.rendered?.let { Jsoup.parseBodyFragment(it) }
        val plot = plotText(frag?.selectFirst(".fsp-desc")?.text())
        // LoadResponse.duration is in minutes.
        val duration = frag?.select(".fsp-tag, .fsp-item-value")
            ?.firstNotNullOfOrNull { runtimeMinutes(it.text()) }
        val year = yearRegex.find(post.date.orEmpty())?.value?.toIntOrNull()
            ?: yearRegex.find(rawTitle)?.value?.toIntOrNull()
        // Poster, categories, and recommendations are independent — fetch them
        // concurrently instead of sequentially.
        // Portrait art: detail posters and same-category recommendations stay vertical.
        val vertical = post.categories?.any { it in verticalCategories } == true
        val (poster, names, recommendations) = coroutineScope {
            val posterDeferred = async {
                if (post.featuredMedia > 0) fetchPosters(listOf(post.featuredMedia), vertical)[post.featuredMedia]
                else null
            }
            val namesDeferred = async { getCategoryNames() }
            val recsDeferred = async {
                post.categories?.firstOrNull()?.let { catId ->
                    runCatching {
                        val (related, _) = fetchPosts(
                            "$apiBase/posts?categories=$catId&exclude=${post.id}" +
                                "&per_page=12&$listFields&orderby=date&order=desc"
                        )
                        postsToCards(related, vertical)
                    }.getOrNull()
                }.orEmpty()
            }
            Triple(posterDeferred.await(), namesDeferred.await(), recsDeferred.await())
        }
        val seriesName = post.categories?.firstOrNull()?.let { names[it] }
        val title = formatEpisodeTitle(post.title?.rendered, null, seriesName) ?: "Episode"
        val tags = buildList {
            post.categories?.mapNotNullTo(this) { names[it] }
            post.date?.let(::formatDate)?.let(::add)
        }.distinct().takeIf { it.isNotEmpty() }
        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot = plot
            this.tags = tags
            this.year = year
            this.duration = duration
            this.recommendations = recommendations.takeIf { it.isNotEmpty() }
        }
    }

    /** Runs every embed through the extractor registry; true when one resolves. */
    private suspend fun emitEmbeds(
        embeds: Collection<String>,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        var found = false
        for (embed in embeds) {
            runCatching {
                loadExtractor(embed, referer, subtitleCallback) { found = true; callback(it) }
            }
        }
        return found
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val id = runCatching { parseJson<LinkData>(data).id }.getOrNull() ?: 0
        fetchEpisode(id)?.let { episode ->
            val embeds = episode.servers.orEmpty().mapNotNull { server ->
                normalizeEmbed(server.embed)?.takeIf { !isJunkServer(it) }
            }.distinct()
            if (embeds.isNotEmpty()) {
                val referer = normalizeEmbed(episode.url) ?: mainUrl
                if (emitEmbeds(embeds, referer, subtitleCallback, callback)) return true
                // Every extractor failed to resolve: fall through to the
                // post-HTML scan below instead of giving up here.
            }
        }
        // Fallback for when the theme route is unavailable.
        val post = fetchPost(id, "_fields=id,link,content") ?: return false
        val html = post.content?.rendered?.takeIf { it.isNotBlank() } ?: return false
        val doc = Jsoup.parseBodyFragment(html)
        val embeds = linkedSetOf<String>()
        doc.select("[data-fsp-embed]").forEach { el ->
            normalizeEmbed(el.attr("data-fsp-embed"))?.let(embeds::add)
        }
        doc.select("iframe[src^=http]").forEach { el ->
            normalizeEmbed(el.attr("src"))?.let(embeds::add)
        }
        if (embeds.isEmpty()) return false
        val referer = post.link?.takeIf { it.startsWith("http") } ?: mainUrl
        return emitEmbeds(embeds, referer, subtitleCallback, callback)
    }
}
