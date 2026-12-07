package com.pornhoarder

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebSettings
import com.lagradost.cloudstream3.CommonActivity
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
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * Pornhoarder is a Cloudflare-protected video search engine/aggregator.
 *
 * Every request to a pornhoarder host goes through [PornhoarderWeb] (a cleared WebView session)
 * because cf_clearance is bound to the WebView's Chromium fingerprint. OkHttp is only used by
 * [loadExtractor] for the third-party embed hosts.
 */
class PornhoarderProvider(private val context: Context) : MainAPI() {
    override var mainUrl = "https://pornhoarder.tv"
    override var name = "PornHoarder"
    override var lang = "en"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    override val mainPage = mainPageOf(
        "latest" to "Latest Videos",
        "popular" to "Popular Videos",
        "random" to "Random Videos",
    )

    private val tag = "PornHoarder"
    private val cfLock = Mutex()

    // Host filter ids observed in the open Kodi (Cumination) and CXXX scrapers. Sending the union
    // covers every source either implementation could play; unknown ids are ignored server-side.
    private val serverFilters = listOf(
        "12", "17", "21", "25", "29", "35", "40", "41", "42",
        "43", "44", "45", "46", "47", "48",
    )

    // ------------------------------------------------------------------
    // Cloudflare session
    // ------------------------------------------------------------------

    private fun activeActivity(): Activity? {
        val supplied = (context as? Activity)?.takeIf { !it.isFinishing && !it.isDestroyed }
        if (supplied != null) return supplied
        return CommonActivity.activity?.takeIf { !it.isFinishing && !it.isDestroyed }
    }

    private val userAgent: String by lazy {
        val nativeWebViewAgent = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull()
        nativeWebViewAgent
            ?.replace("; wv)", ")")
            ?.replace("Version/4.0 ", "")
            ?.replace(" Version/4.0", "")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    }

    /**
     * Drops a stale cf_clearance before opening the interactive challenge. Cloudflare keeps
     * rejecting a clearance that no longer matches the current browser fingerprint, and the
     * WebView then loops on the challenge page instead of showing a solvable one.
     */
    private fun purgeStaleClearance(url: String) {
        runCatching {
            val host = java.net.URI(url).host?.lowercase()?.takeIf { it.isNotBlank() } ?: return
            val rootDomain = host.split('.').takeLast(2).joinToString(".")
            val cookieManager = CookieManager.getInstance()
            listOf(
                "cf_clearance=; Max-Age=0; Path=/; Secure; HttpOnly; SameSite=None",
                "cf_clearance=; Max-Age=0; Domain=$rootDomain; Path=/; Secure; HttpOnly; SameSite=None",
                "cf_clearance=; Max-Age=0; Domain=.$rootDomain; Path=/; Secure; HttpOnly; SameSite=None",
            ).forEach { cookieManager.setCookie(url, it) }
            cookieManager.flush()
        }
    }

    private fun solveTarget(url: String): String = runCatching {
        val uri = java.net.URI(url)
        "${uri.scheme}://${uri.host}/"
    }.getOrDefault(mainUrl)

    /** Loads [url] in the cleared session, solving an interactive challenge once if needed. */
    private suspend fun webRequest(
        url: String,
        postData: String? = null,
        submitSelector: String? = null,
        waitForSelector: String? = null,
        collectMedia: Boolean = false,
    ): PornhoarderWebResult? {
        val activity = activeActivity() ?: return null
        PornhoarderWeb.seedCookies()

        val first = PornhoarderWeb.load(activity, url, userAgent, postData, submitSelector, waitForSelector, collectMedia)
        if (first != null && !isCloudflareBlock(first.code, first.body)) return first

        cfLock.withLock {
            // Another coroutine may have cleared the challenge while this one was waiting.
            val second = PornhoarderWeb.load(activity, url, userAgent, postData, submitSelector, waitForSelector, collectMedia)
            if (second != null && !isCloudflareBlock(second.code, second.body)) return second

            purgeStaleClearance(url)
            val target = solveTarget(url)
            val solved = CloudflareSolver.solve(activity, target, userAgent) ?: return null
            PornhoarderWeb.seedCookies()
            Log.d(tag, "Cloudflare cleared for $target (final ${solved.finalUrl})")
        }

        return PornhoarderWeb.load(activity, url, userAgent, postData, submitSelector, waitForSelector, collectMedia)
    }

    // ------------------------------------------------------------------
    // Main page
    // ------------------------------------------------------------------

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = when (request.data) {
            "latest" -> fetchAjax(page, sort = 0)
            "popular" -> fetchAjax(page, sort = 2)
            else -> {
                val url = if (page <= 1) "$mainUrl/random-videos/" else "$mainUrl/random-videos/?page=$page"
                val res = webRequest(url)
                    ?: return newHomePageResponse(
                        HomePageList(request.name, emptyList(), isHorizontalImages = true),
                        false,
                    )
                val base = res.finalUrl.takeIf { it.startsWith("http") } ?: url
                parseCards(Jsoup.parse(res.body, base), base)
            }
        }
        // Posters on Pornhoarder are landscape stills, so use horizontal cards.
        return newHomePageResponse(HomePageList(request.name, items, isHorizontalImages = true), items.isNotEmpty())
    }

    private suspend fun fetchAjax(page: Int, sort: Int, query: String = ""): List<SearchResponse> {
        val fields = buildList {
            add("search" to query)
            add("sort" to sort.toString())
            add("date" to "0")
            serverFilters.forEach { add("servers[]" to it) }
            add("author" to "0")
            add("page" to page.toString())
        }
        val res = webRequest("$mainUrl/ajax_search.php", postData = encodeForm(fields)) ?: return emptyList()
        val base = res.finalUrl.takeIf { it.startsWith("http") } ?: "$mainUrl/"
        return parseCards(Jsoup.parse(res.body, base), base)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val found = LinkedHashMap<String, SearchResponse>()
        for (page in 1..5) {
            val items = fetchAjax(page, sort = 0, query = q)
            if (items.isEmpty()) break
            val before = found.size
            items.forEach { found.putIfAbsent(it.url, it) }
            if (found.size == before) break
        }
        return found.values.toList()
    }

    // ------------------------------------------------------------------
    // Detail page
    // ------------------------------------------------------------------

    override suspend fun load(url: String): LoadResponse {
        val res = webRequest(url)
        val base = res?.finalUrl?.takeIf { it.startsWith("http") } ?: url
        val doc = Jsoup.parse(res?.body.orEmpty(), base)

        val title = cleanTitle(
            doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
                ?: doc.selectFirst("h1")?.text()?.trim().orEmpty()
        ).ifBlank { "Pornhoarder video" }

        val poster = toAbsolute(doc.selectFirst("meta[property='og:image']")?.attr("content"), base)
        val plot = doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim()
        val tags = doc.select(".video-detail-keyword-list a").map { it.text().trim() }
            .filter { it.isNotBlank() }.distinct()
        val recommendations = doc.select(".video-list article")
            .mapNotNull { it.toSearchResult(base) }
            .filter { it.url != url }

        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            this.posterUrl = poster
            this.plot = plot
            this.tags = tags.ifEmpty { null }
            this.duration = durationMinutes(doc)
            this.recommendations = recommendations.ifEmpty { null }
        }
    }

    private fun durationMinutes(doc: Document): Int? {
        val ldJson = doc.select("script[type='application/ld+json']").joinToString(" ") { it.data() }
        val iso = Regex("\"duration\"\\s*:\\s*\"([^\"]+)\"").find(ldJson)?.groupValues?.get(1)
        if (iso != null) {
            val h = Regex("(\\d+)H").find(iso)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val m = Regex("(\\d+)M").find(iso)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val s = Regex("(\\d+)S").find(iso)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val total = h * 3600 + m * 60 + s
            if (total > 0) return (total + 30) / 60
        }
        val clock = doc.select(".video-info .item").map { it.text().trim() }
            .firstOrNull { it.matches(Regex("""\d{1,2}:\d{2}(?::\d{2})?""")) } ?: return null
        val parts = clock.split(":").mapNotNull { it.toIntOrNull() }
        val seconds = when (parts.size) {
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            2 -> parts[0] * 60 + parts[1]
            else -> return null
        }
        return (seconds + 30) / 60
    }

    // ------------------------------------------------------------------
    // Playback
    // ------------------------------------------------------------------

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val page = webRequest(data) ?: return false
        val base = page.finalUrl.takeIf { it.startsWith("http") } ?: data
        val doc = Jsoup.parse(page.body, base)

        val playerUrls = linkedSetOf<String>()
        fun addPlayer(src: String?, origin: String) {
            toAbsolute(src, origin)?.let(playerUrls::add)
        }

        addPlayer(doc.selectFirst(".video-player iframe[src]")?.attr("src"), base)
        doc.select(".video-detail-servers li a[href], .video-detail-servers a[href]").forEach { mirror ->
            val mirrorUrl = toAbsolute(mirror.attr("href"), base) ?: return@forEach
            val res = webRequest(mirrorUrl) ?: return@forEach
            val mirrorBase = res.finalUrl.takeIf { it.startsWith("http") } ?: mirrorUrl
            addPlayer(
                Jsoup.parse(res.body, mirrorBase).selectFirst(".video-player iframe[src]")?.attr("src"),
                mirrorBase,
            )
        }
        if (playerUrls.isEmpty()) {
            Log.d(tag, "No player iframe on $data")
            return false
        }

        var found = false
        for (playerUrl in playerUrls) {
            // player.php shows a "Press to play" form. Submitting it starts a script-driven
            // player, so afterwards collect every frame/media URL instead of tag-scraping once.
            val played = webRequest(
                playerUrl,
                submitSelector = "#form-button-click",
                collectMedia = true,
            ) ?: continue
            val playedBase = played.finalUrl.takeIf { it.startsWith("http") } ?: playerUrl
            val playedDoc = Jsoup.parse(played.body, playedBase)

            val embeds = linkedSetOf<String>()
            played.mediaUrls.forEach(embeds::add)
            playedDoc.select("iframe[src]").forEach { el ->
                toAbsolute(el.attr("src"), playedBase)?.let(embeds::add)
            }
            playedDoc.select("video[src], source[src]").forEach { el ->
                toAbsolute(el.attr("src"), playedBase)?.let(embeds::add)
            }
            if (playedBase != playerUrl && !hostOf(playedBase).contains("pornhoarder")) {
                embeds.add(playedBase)
            }
            val captcha = playedDoc.selectFirst(".captcha-holder, .captcha-button, .captcha-checkbox") != null
            if (captcha) Log.d(tag, "Player shows a captcha at $playerUrl")

            fun usable(candidate: String): Boolean {
                val candidateHost = hostOf(candidate)
                return candidateHost.isNotBlank() && !candidateHost.contains("pornhoarder")
            }

            // The script player may hide its source or sit behind a captcha; a visible WebView
            // lets the user press play / solve it while we keep probing for the stream.
            if (captcha || embeds.none { usable(it) }) {
                val activity = activeActivity()
                if (activity != null) {
                    Log.d(tag, "Opening interactive player for $playerUrl")
                    val interactive = PornhoarderWeb.loadInteractive(activity, playerUrl, userAgent)
                    if (interactive != null) {
                        val interactiveBase = interactive.finalUrl.takeIf { it.startsWith("http") } ?: playerUrl
                        embeds.addAll(interactive.mediaUrls)
                        val interactiveDoc = Jsoup.parse(interactive.body, interactiveBase)
                        interactiveDoc.select("iframe[src]").forEach { el ->
                            toAbsolute(el.attr("src"), interactiveBase)?.let(embeds::add)
                        }
                        interactiveDoc.select("video[src], source[src]").forEach { el ->
                            toAbsolute(el.attr("src"), interactiveBase)?.let(embeds::add)
                        }
                        Log.d(tag, "Interactive player returned ${interactive.mediaUrls.size} media URLs")
                    }
                }
            }

            if (embeds.isEmpty()) {
                Log.d(tag, "No embed after play form at $playerUrl (${played.body.length} bytes)")
                continue
            }
            Log.d(
                tag,
                "Player candidates (${embeds.size}): " +
                    embeds.take(6).joinToString(", ") { hostOf(it).ifBlank { it.take(60) } },
            )

            // Iframe embeds first (extractors know those hosts), then direct media, capped so
            // one ad-heavy page cannot stall the whole load.
            val ordered = embeds.sortedBy { if (looksLikeMediaUrl(it)) 1 else 0 }
            for (embed in ordered.take(8)) {
                val host = hostOf(embed)
                if (host.isBlank() || host.contains("pornhoarder")) continue
                if (looksLikeMediaUrl(embed)) {
                    val emitted = runCatching {
                        if (embed.contains(".m3u8", ignoreCase = true)) {
                            M3u8Helper.generateM3u8(name, embed, playerUrl).forEach(callback)
                        } else {
                            callback(
                                newExtractorLink(name, name, embed, ExtractorLinkType.VIDEO) {
                                    this.referer = playerUrl
                                    this.quality = Qualities.Unknown.value
                                }
                            )
                        }
                        true
                    }.getOrDefault(false)
                    if (emitted) found = true
                    continue
                }
                runCatching {
                    if (loadExtractor(embed, playerUrl, subtitleCallback, callback)) {
                        found = true
                    } else {
                        Log.d(tag, "No extractor resolved $host")
                    }
                }.onFailure { Log.d(tag, "Extractor failed for $host: ${it.message}") }
            }
        }
        return found
    }

    // ------------------------------------------------------------------
    // Parsing helpers
    // ------------------------------------------------------------------

    private fun toAbsolute(url: String?, base: String): String? {
        val value = url?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val lower = value.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("data:") || lower.startsWith("mailto:") || value.startsWith("#")) {
            return null
        }
        val baseUrl = base.toHttpUrlOrNull() ?: mainUrl.toHttpUrlOrNull() ?: return null
        val resolved = baseUrl.resolve(value) ?: return null
        return resolved.toString().takeIf { resolved.scheme == "https" || resolved.scheme == "http" }
    }

    private fun hostOf(url: String): String =
        runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")

    private val titleSuffix = Regex("""\s*\|\s*PornHoarder(?:\.tv)?\s*$""", RegexOption.IGNORE_CASE)

    private fun cleanTitle(raw: String): String =
        raw.replace(titleSuffix, "").replace(Regex("\\s+"), " ").trim()

    private fun encodeForm(fields: List<Pair<String, String>>): String =
        fields.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
        }

    private fun parseCards(doc: Document, base: String): List<SearchResponse> {
        val seen = linkedSetOf<String>()
        return doc.select("article").mapNotNull { it.toSearchResult(base) }
            .filter { seen.add(it.url) }
    }

    private fun Element.toSearchResult(base: String): SearchResponse? {
        val link = selectFirst("a.video-link[href]") ?: selectFirst("a[href*='/pornvideo/']") ?: return null
        val href = toAbsolute(link.attr("href"), base) ?: return null
        if (!videoPath.containsMatchIn(href)) return null
        val rawTitle = selectFirst(".video-content h1, h1, h2")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: link.attr("title").trim().takeIf { it.isNotBlank() }
            ?: return null
        val title = cleanTitle(rawTitle)
        if (title.isBlank() || title.lowercase() in placeholderTitles) return null
        return newMovieSearchResponse(title, href, TvType.NSFW) {
            this.posterUrl = toAbsolute(cardPoster(), base)
        }
    }

    /** Matches both the current `/pornvideo/…` pages and legacy `/video/…` mirrors. */
    private val videoPath = Regex("""/(?:porn)?video/""", RegexOption.IGNORE_CASE)

    private val placeholderTitles = setOf("video", "videos", "watch", "porn video", "advertisement", "ads")

    /**
     * Cards carry the thumbnail either in `data-src`/`src` or as an inline
     * `background-image: url(...)` once the lazy loader has swapped it in.
     */
    private fun Element.cardPoster(): String? {
        val node = selectFirst(
            ".video-image.primary[data-src], .video-image[data-src], " +
                ".video-image.primary[style], .video-image[style], " +
                "img[data-src], img[src]:not([src*='server_icons'])"
        ) ?: return null
        val direct = node.attr("data-src").ifBlank { node.attr("src") }.trim()
        if (direct.isNotBlank()) return direct
        val style = node.attr("style")
        return Regex("""url\((?:&quot;|['"])?(.*?)(?:&quot;|['"])?\)""")
            .find(style)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotBlank() && !it.startsWith("data:") }
    }
}
