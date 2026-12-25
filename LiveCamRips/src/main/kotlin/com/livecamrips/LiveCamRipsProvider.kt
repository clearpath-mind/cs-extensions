// Ported from Kraptor123/Cs-GizliKeyif LiveCamRips (by kraptor), with the
// upstream CloudflareKiller interceptor replaced by the EgyDead-style
// visible WebView solver (see LiveCamCloudflareSolver): requests are plain
// app.get calls under the WebView User-Agent with the persisted clearance
// snapshot; a Cloudflare block pops the verification dialog on top and the
// request is retried with the fresh session. No settings toggle involved.

package com.livecamrips

import android.app.Activity
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import com.lagradost.api.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

class LiveCamRipsProvider : MainAPI() {
    override var mainUrl              = "https://livecamrips.to"
    override var name                 = "LiveCamRips"
    override val hasMainPage          = true
    override var lang                 = "en"
    override val hasQuickSearch       = false
    override val supportedTypes       = setOf(TvType.NSFW)
    override var sequentialMainPage   = true
    override var sequentialMainPageDelay       = 550L
    override var sequentialMainPageScrollDelay = 550L

    private companion object {
        const val TAG = "LiveCamRips"
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
        const val FAILED_SOLVE_COOLDOWN_MS = 15_000L
    }

    // In-memory site cookies (session cookies plus the solver's clearance).
    @Volatile
    private var sessionCookies: Map<String, String> = emptyMap()
    private val cookieLock = Any()

    @Volatile
    private var cachedWebViewUa: String? = null

    // Single-flight Cloudflare solving: parallel rows share one dialog.
    private val cfMutex = Mutex()
    private val cfSolveEpoch = AtomicLong(0L)

    @Volatile
    private var lastFailedSolveAtMs: Long = 0L

    // ------------------------------------------------------------------
    // Cloudflare session handling (EgyDead pattern)
    // ------------------------------------------------------------------

    private fun resolveActivity(): Activity? {
        return try {
            CommonActivity.activity?.takeIf { !it.isFinishing && !it.isDestroyed }
        } catch (_: Throwable) {
            null
        }
    }

    private fun cleanWebViewUserAgent(rawUa: String): String {
        return rawUa
            .replace("; wv)", ")")
            .replace("Version/4.0 ", "")
            .replace(" Version/4.0", "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun resolveWebViewUserAgent(): String {
        cachedWebViewUa?.let { return it }
        val ctx: Context? = resolveActivity() ?: LiveCamPrefs.appContext
        if (ctx != null) {
            val rawUa = runCatching { WebSettings.getDefaultUserAgent(ctx) }.getOrNull()
            if (!rawUa.isNullOrBlank()) {
                val cleaned = cleanWebViewUserAgent(rawUa)
                if (cleaned.isNotBlank()) {
                    cachedWebViewUa = cleaned
                    return cleaned
                }
            }
        }
        return DEFAULT_USER_AGENT
    }

    private fun effectiveCookies(url: String, userAgent: String): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        // Persisted clearance snapshot, only replayed under its origin + UA.
        LiveCamPrefs.savedCloudflareSession()
            ?.takeIf { it.matches(url, userAgent) }
            ?.let { session ->
                LiveCamCookieSession.parseCookieHeader(session.cookieHeader)
                    .forEach { merged[it.name] = it.value }
            }
        merged.putAll(sessionCookies)
        return merged
    }

    private fun rememberCookies(cookies: Map<String, String>?) {
        if (cookies.isNullOrEmpty()) return
        synchronized(cookieLock) {
            sessionCookies = sessionCookies + cookies
        }
    }

    private fun siteHeaders(userAgent: String, referer: String?): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
        put("Accept-Language", "en-US,en;q=0.9")
        if (!referer.isNullOrBlank()) put("Referer", referer)
    }

    private data class RawPage(val finalUrl: String, val body: String, val code: Int)

    private suspend fun rawGet(url: String, userAgent: String, referer: String?): RawPage {
        val response = app.get(
            url,
            headers = siteHeaders(userAgent, referer),
            cookies = effectiveCookies(url, userAgent),
            timeout = 30
        )
        rememberCookies(response.cookies)
        return RawPage(response.url, response.text, response.code)
    }

    private suspend fun fetchRaw(url: String, referer: String? = null): RawPage {
        val userAgent = resolveWebViewUserAgent()
        val epochBefore = cfSolveEpoch.get()

        var raw = rawGet(url, userAgent, referer)
        if (!LiveCamCloudflareSolver.isCloudflareBlock(raw.code, raw.body)) return raw

        // Confirmed Cloudflare block: show the verification dialog on top
        // (single-flight), then reuse the cleared session for this request.
        val solvedHtml = solveCloudflareIfNeeded(url, userAgent, epochBefore)
        if (!solvedHtml.isNullOrBlank() && LiveCamCloudflareSolver.isValidSiteHtml(200, solvedHtml)) {
            return RawPage(url, solvedHtml, 200)
        }
        raw = rawGet(url, userAgent, referer)
        return raw
    }

    private suspend fun fetchDocument(url: String, referer: String? = null): Document {
        val raw = fetchRaw(url, referer)
        return Jsoup.parse(raw.body, raw.finalUrl)
    }

    private suspend fun solveCloudflareIfNeeded(
        initialUrl: String,
        userAgent: String,
        epochBefore: Long
    ): String? {
        var directHtml: String? = null
        cfMutex.withLock {
            // Another request already completed (or attempted) the solve for us.
            if (cfSolveEpoch.get() != epochBefore) return@withLock
            val now = System.currentTimeMillis()
            if (lastFailedSolveAtMs > 0L && now - lastFailedSolveAtMs < FAILED_SOLVE_COOLDOWN_MS) {
                return@withLock
            }
            val activity = resolveActivity() ?: run {
                Log.d(TAG, "cloudflare block but no activity to solve with: $initialUrl")
                return@withLock
            }

            // Keep the host app's other WebView cookies intact; remove only stale clearance.
            purgeSiteClearanceCookie(initialUrl)

            Log.d(TAG, "opening cloudflare verification for $initialUrl")
            val solver = LiveCamCloudflareSolver.solve(activity, initialUrl, userAgent)
            val cookieValid = LiveCamCookieSession.clearanceValue(solver?.cookies) != null
            val htmlValid = !solver?.html.isNullOrBlank() &&
                LiveCamCloudflareSolver.isValidSiteHtml(200, solver?.html.orEmpty())

            if (solver != null && (cookieValid || htmlValid)) {
                if (cookieValid && !solver.cookies.isNullOrBlank()) {
                    synchronized(cookieLock) {
                        val merged = LinkedHashMap(sessionCookies)
                        LiveCamCookieSession.parseCookieHeader(solver.cookies)
                            .forEach { merged[it.name] = it.value }
                        sessionCookies = merged
                    }
                    if (!LiveCamPrefs.saveCloudflareSession(solver.cookies, initialUrl, userAgent)) {
                        Log.d(TAG, "cloudflare verification succeeded, but its session snapshot could not be saved")
                    }
                }
                if (htmlValid) directHtml = solver.html
                lastFailedSolveAtMs = 0L
                cfSolveEpoch.incrementAndGet()
            } else {
                lastFailedSolveAtMs = System.currentTimeMillis()
            }
        }
        return directHtml
    }

    /**
     * Removes only LiveCamRips' old clearance cookie. Clearing the global WebView
     * cookie jar would sign the user out of unrelated sites in the host app, and
     * persisted copies can be stale or bound to a different WebView User-Agent.
     */
    private suspend fun purgeSiteClearanceCookie(targetUrl: String) {
        synchronized(cookieLock) {
            sessionCookies = sessionCookies.filterKeys {
                !it.equals("cf_clearance", ignoreCase = true)
            }
        }
        LiveCamPrefs.clearStoredCookieCredentials()

        withContext(Dispatchers.Main) {
            withTimeoutOrNull(4_000L) {
                suspendCancellableCoroutine<Unit> { cont ->
                    val cm = runCatching { CookieManager.getInstance() }.getOrNull()
                    if (cm == null) {
                        if (cont.isActive) cont.resume(Unit)
                        return@suspendCancellableCoroutine
                    }
                    val host = runCatching { URI(targetUrl).host?.lowercase() }.getOrNull()
                    if (host.isNullOrBlank()) {
                        if (cont.isActive) cont.resume(Unit)
                        return@suspendCancellableCoroutine
                    }
                    val rootDomain = host.split('.').takeLast(2).joinToString(".")
                    val deletions = listOf(
                        "cf_clearance=; Max-Age=0; Path=/; Secure; HttpOnly; SameSite=None",
                        "cf_clearance=; Max-Age=0; Domain=$rootDomain; Path=/; Secure; HttpOnly; SameSite=None",
                        "cf_clearance=; Max-Age=0; Domain=.$rootDomain; Path=/; Secure; HttpOnly; SameSite=None"
                    ).distinct()
                    val remaining = AtomicInteger(deletions.size)
                    for (cookie in deletions) {
                        runCatching {
                            cm.setCookie(targetUrl, cookie) {
                                if (remaining.decrementAndGet() == 0 && cont.isActive) {
                                    runCatching { cm.flush() }
                                    cont.resume(Unit)
                                }
                            }
                        }.onFailure {
                            if (remaining.decrementAndGet() == 0 && cont.isActive) cont.resume(Unit)
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // MainAPI
    // ------------------------------------------------------------------

    // The site's own category filters (verified against category pages:
    // page 1 is the bare /category/<Name>, page N is /category/<Name>/N).
    override val mainPage = mainPageOf(
        "${mainUrl}/category/Featured" to "Featured",
        "${mainUrl}/category/All"      to "All",
        "${mainUrl}/category/Couple"   to "Couple",
        "${mainUrl}/category/Female"   to "Female",
        "${mainUrl}/category/Trans"    to "Trans",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page == 1) request.data else "${request.data}/$page"
        val document = fetchDocument(url, referer = "${mainUrl}/")
        val items = document.select("div.col-xl-3").mapParallel { toMainPageResult() }

        return newHomePageResponse(
            list = HomePageList(
                name = request.name,
                list = items,
                isHorizontalImages = true
            )
        )
    }

    // Thumbnails on images.livecamrips.to sit behind the same Cloudflare
    // zone as the site (403 cf-mitigated challenge without clearance), so
    // poster requests must carry the session cookies — cf_clearance under
    // the same WebView UA it was issued to — like the browser does.
    private fun posterHeaders(): Map<String, String> {
        val userAgent = resolveWebViewUserAgent()
        val cookies = effectiveCookies(mainUrl, userAgent)
        return buildMap {
            put("Referer", "${mainUrl}/")
            put("User-Agent", userAgent)
            if (cookies.isNotEmpty()) {
                put("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
        }
    }

    private fun dataStringWithPoster(href: String, posterUrl: String?): String =
        if (posterUrl.isNullOrBlank()) href
        else "$href:livecamrips:${posterUrl.substringAfter("//")}"

    // Poster selection mirrors the site's ImageFallback.handle chain
    // (verified live in a real browser): src -> canonical
    // buildThumb(data-image-base, thumbId) -> data-default-thumb.
    // data-failed-thumbs is an already-failed history to skip, never a
    // candidate. images.livecamrips.to primaries are trusted as-is (our
    // posterHeaders carry the cf_clearance they need; replay verified).
    // External primaries intermittently fail in-app (dead/slow CDN files —
    // e.g. e15.uqload.vc thumbs that load in a browser via the JS fallback
    // but leave empty posters here), so probe them and substitute the
    // canonical PNG, exactly like the site's JS does on error.
    private fun Element.pickSrcUrl(): String? {
        val img = this.selectFirst("img.img-fluid") ?: this.selectFirst("img") ?: return null
        return fixUrlNull(img.attr("src"))
    }

    private suspend fun probeImage(url: String): Boolean {
        return try {
            val userAgent = resolveWebViewUserAgent()
            val cookies = if (url.contains("livecamrips.to")) effectiveCookies(mainUrl, userAgent) else emptyMap()
            val response = app.get(
                url,
                headers = mapOf("User-Agent" to userAgent, "Referer" to "${mainUrl}/"),
                cookies = cookies,
                timeout = 8
            )
            val contentType = response.headers["Content-Type"] ?: response.headers["content-type"]
            response.code in 200..299 && (contentType == null || contentType.startsWith("image/"))
        } catch (e: Exception) {
            false
        }
    }

    private suspend fun Element.pickPosterUrl(): String? {
        val img = this.selectFirst("img.img-fluid") ?: this.selectFirst("img") ?: return null
        val src = fixUrlNull(img.attr("src")) ?: return null
        if (src.contains("images.livecamrips.to")) return src
        if (probeImage(src)) return src
        val canonical = img.attr("data-image-base")?.trimEnd('/')?.let { base ->
            img.attr("data-thumb-id")?.toLongOrNull()?.let { thumbId -> "$base/${thumbId / 10000}/$thumbId.png" }
        }
        if (canonical != null && canonical != src && probeImage(canonical)) return fixUrlNull(canonical)
        val defaultThumb = fixUrlNull(img.attr("data-default-thumb"))
        if (!defaultThumb.isNullOrBlank() && defaultThumb != src) return defaultThumb
        return src
    }

    // Card mapping probes thumbnails; run cards in parallel per row/page.
    private suspend fun List<Element>.mapParallel(block: suspend Element.() -> SearchResponse?): List<SearchResponse> =
        coroutineScope { map { el -> async { el.block() } }.awaitAll().filterNotNull() }

    private suspend fun Element.toMainPageResult(): SearchResponse? {
        val title     = this.selectFirst("span.tm-text-gray-light")?.text() ?: return null
        val href      = fixUrlNull(this.selectFirst("a")?.attr("href")) ?: return null
        val posterUrl = pickPosterUrl()

        val dataString = dataStringWithPoster(href, posterUrl)

        return newMovieSearchResponse(title, dataString, TvType.NSFW) {
            this.posterUrl = posterUrl
            this.posterHeaders = posterHeaders()
        }
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val url = if (page == 1) "${mainUrl}/search/$encodedQuery" else "${mainUrl}/search/$encodedQuery/$page"
        val document = fetchDocument(url, referer = "${mainUrl}/")

        val results = document.select("div.tm-gallery div.col-12").mapParallel { toSearchResult() }

        return newSearchResponseList(results, hasNext = results.isNotEmpty())
    }

    private suspend fun Element.toSearchResult(): SearchResponse? {
        val title     = this.selectFirst("span.tm-text-gray-light")?.text() ?: return null
        val href      = fixUrlNull(this.selectFirst("a")?.attr("href")) ?: return null
        val posterUrl = pickPosterUrl()

        val dataString = dataStringWithPoster(href, posterUrl)

        return newMovieSearchResponse(title, dataString, TvType.NSFW) {
            this.posterUrl = posterUrl
            this.posterHeaders = posterHeaders()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val split = url.split(":livecamrips:")
        val targetUrl = split[0]
        val poster = split.getOrNull(1)
            ?.takeIf { it.isNotBlank() && it != "null" }
            ?.let { "https://$it" }

        val document = fetchDocument(targetUrl, referer = targetUrl)

        val title = document.selectFirst("h1")?.text()?.trim() ?: return null
        val description = document.selectFirst("div.video-caption p")?.text()
        var recommendations = document.select("div.col-xl-3").mapParallel { toRecommendationResult() }
        if (recommendations.isEmpty()) {
            val relatedUrl = document.selectFirst("div#related-videos")?.attr("data-related-url")?.ifBlank { null }
            if (relatedUrl != null) {
                recommendations = try {
                    val relatedBody = fetchRaw(fixUrl(relatedUrl), referer = targetUrl).body
                    val relatedHtml = AppUtils.tryParseJson<RelatedResponse>(relatedBody)?.html
                    if (relatedHtml != null) {
                        Jsoup.parse(relatedHtml).select("div.col-xl-3").mapParallel { toMainPageResult() }
                    } else {
                        emptyList()
                    }
                } catch (e: Exception) {
                    emptyList()
                }
            }
        }
        val actors = document.select("span.valor a").map { Actor(it.text()) }
        val tags = document.select("div.video-caption a").map { it.text() }
        val trailer = Regex("""embed\/(.*)\?rel""").find(document.html())?.groupValues?.get(1)?.let { "https://www.youtube.com/embed/$it" }

        val isModelPage = targetUrl.contains("/model/")

        val episodes = document.select("div.tm-gallery div.col-12").mapNotNull { bolum ->
            val epTitle = bolum.selectFirst("span.tm-text-gray-light")?.text() ?: return@mapNotNull null
            val epHref = fixUrlNull(bolum.selectFirst("a")?.attr("href")) ?: return@mapNotNull null
            // Episode posters cannot carry headers (no posterHeaders on
            // Episode), so images.livecamrips.to episode thumbs may still
            // hit the CF challenge; external-host thumbs load fine.
            val epPoster = bolum.pickSrcUrl()
            newEpisode(epHref) {
                this.name = epTitle
                this.posterUrl = epPoster
            }
        }

        return if (isModelPage) {
            newTvSeriesLoadResponse(title, targetUrl, TvType.NSFW, episodes) {
                this.posterUrl = poster
                this.posterHeaders = posterHeaders()
                this.plot = description
                this.recommendations = recommendations
                this.tags = tags
                addActors(actors)
                addTrailer(trailer)
            }
        } else {
            newMovieLoadResponse(title, targetUrl, TvType.NSFW, targetUrl) {
                this.posterUrl = poster
                this.posterHeaders = posterHeaders()
                this.plot = description
                this.recommendations = recommendations
                this.tags = tags
                addActors(actors)
                addTrailer(trailer)
            }
        }
    }

    private suspend fun Element.toRecommendationResult(): SearchResponse? {
        val title     = this.selectFirst("div:nth-child(2) > a:nth-child(1) > span")?.text() ?: return null
        val href      = fixUrlNull(this.selectFirst("a")?.attr("href")) ?: return null
        val posterUrl = pickPosterUrl()

        val dataString = dataStringWithPoster(href, posterUrl)

        return newMovieSearchResponse(title, dataString, TvType.NSFW) {
            this.posterUrl = posterUrl
            this.posterHeaders = posterHeaders()
        }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val document = fetchDocument(data, referer = data)

        val iframe = document.selectFirst("iframe.embed-responsive-item")?.attr("src") ?: return false

        val fixedIframe = if (iframe.contains("mdzsmutpcvykb")) iframe.replace("mdzsmutpcvykb.net", "mixdrop.my") else iframe

        loadExtractor(fixedIframe, referer = "${mainUrl}/", subtitleCallback, callback)
        return true
    }

    @Serializable
    private data class RelatedResponse(val html: String? = null)
}
