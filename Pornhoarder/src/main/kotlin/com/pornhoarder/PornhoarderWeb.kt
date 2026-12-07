package com.pornhoarder

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

data class PornhoarderWebResult(
    val code: Int,
    val body: String,
    val finalUrl: String,
    val error: String = "",
    /** Media/embed URLs observed in the page or on the network while it was open. */
    val mediaUrls: List<String> = emptyList(),
)

/**
 * Hidden Chromium WebView used to read Pornhoarder pages.
 *
 * cf_clearance is issued to the WebView's Chromium network stack. Replaying the cookie through
 * OkHttp usually gets challenged again, so every request to a Cloudflare-protected Pornhoarder
 * host stays on this cleared session. All navigations are serialized by [navLock].
 */
object PornhoarderWeb {
    private const val NAV_TIMEOUT_MS = 30_000L
    private const val CHALLENGE_GRACE_MS = 4_000L
    private const val WAIT_SELECTOR_TIMEOUT_MS = 8_000L
    private const val POLL_INTERVAL_MS = 500L
    private const val MEDIA_PROBE_TIMEOUT_MS = 15_000L
    private const val MEDIA_PROBE_INTERVAL_MS = 1_000L

    private const val READ_HTML_JS =
        "(function(){try{return document.documentElement?document.documentElement.outerHTML:'';}catch(e){return '';}})();"

    // The player is script-driven, so after the play form there is usually no iframe tag to read.
    // This probe collects whatever the player exposed: frames, media elements and fetched streams.
    private const val PROBE_MEDIA_JS = """
        (function(){
          try {
            var out = {iframes: [], media: [], video: null};
            document.querySelectorAll('iframe[src]').forEach(function(f){ if (f.src) out.iframes.push(f.src); });
            var v = document.querySelector('video');
            if (v) { out.video = v.currentSrc || v.src || null; }
            document.querySelectorAll('source[src]').forEach(function(s){ out.media.push(s.src); });
            try {
              performance.getEntriesByType('resource').forEach(function(e){
                var u = e.name || '';
                if (/\.(m3u8|mp4|webm|mpd)(\?|$)/i.test(u) || /\/(hls|dash)\//i.test(u)) out.media.push(u);
              });
            } catch (e) {}
            return JSON.stringify(out);
          } catch (e) { return '{}'; }
        })();
    """.trimIndent()

    // Cookies handed over by the user: site preferences (0---0---1---1) and the adult
    // acknowledgement flag. PHPSESSID is deliberately not seeded: it is ephemeral and the
    // WebView gets its own session after Cloudflare clearance.
    private val SEED_COOKIES = listOf(
        "pornhoarder_settings=0---0---1---1",
        "pornhoarder_a=1",
    )
    private val COOKIE_HOSTS = listOf(
        "https://pornhoarder.tv/",
        "https://pornhoarder.net/",
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val navLock = Mutex()

    private var webView: WebView? = null
    private var ownerActivity: Activity? = null
    private var activeUserAgent: String? = null

    fun seedCookies() {
        runCatching {
            val cookieManager = CookieManager.getInstance()
            COOKIE_HOSTS.forEach { host ->
                SEED_COOKIES.forEach { cookie ->
                    cookieManager.setCookie(host, "$cookie; Path=/")
                }
            }
            cookieManager.flush()
        }
    }

    fun destroy() {
        mainHandler.post {
            val view = webView
            webView = null
            ownerActivity = null
            activeUserAgent = null
            runCatching {
                (view?.parent as? ViewGroup)?.removeView(view)
                view?.stopLoading()
                view?.destroy()
            }
        }
    }

    /**
     * Loads [url] in the cleared session and returns the final page HTML.
     *
     * [postData], when set, is sent as an urlencoded POST body. [submitSelector], when set, loads
     * the page normally and then submits that form exactly like the site's own button would
     * (used for the player's "Press to play" form). [waitForSelector] delays the HTML capture
     * until the selector appears or a short timeout passes. [collectMedia] keeps probing the
     * page after it settles and returns every frame/media URL it can see, including network
     * requests the page made (script-driven players expose no usable tags).
     */
    suspend fun load(
        activity: Activity,
        url: String,
        userAgent: String,
        postData: String? = null,
        submitSelector: String? = null,
        waitForSelector: String? = null,
        collectMedia: Boolean = false,
    ): PornhoarderWebResult? = navLock.withLock {
        withContext(Dispatchers.Main) {
            if (activity.isFinishing || activity.isDestroyed) return@withContext null
            val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return@withContext null
            val view = ensure(activity, root, userAgent) ?: return@withContext null
            seedCookies()

            val deferred = CompletableDeferred<PornhoarderWebResult>()
            val mediaRequests = java.util.Collections.synchronizedList(mutableListOf<String>())
            var pendingChallenge: PornhoarderWebResult? = null
            var submittedForm = false

            fun capture(target: WebView) {
                target.evaluateJavascript(READ_HTML_JS) { raw ->
                    if (!deferred.isCompleted) {
                        deferred.complete(
                            PornhoarderWebResult(200, decodeJsString(raw), target.url ?: url)
                        )
                    }
                }
            }

            fun pollThenCapture(target: WebView, selector: String, waited: Long) {
                if (deferred.isCompleted) return
                val js = "(function(){try{return document.querySelector(\"$selector\")?1:0}catch(e){return 1}})();"
                target.evaluateJavascript(js) { raw ->
                    if (deferred.isCompleted) return@evaluateJavascript
                    if (raw == "1" || waited >= WAIT_SELECTOR_TIMEOUT_MS) {
                        capture(target)
                    } else {
                        mainHandler.postDelayed(
                            { pollThenCapture(target, selector, waited + POLL_INTERVAL_MS) },
                            POLL_INTERVAL_MS,
                        )
                    }
                }
            }

            fun pollMedia(target: WebView, initial: PornhoarderWebResult, waited: Long) {
                if (deferred.isCompleted) return
                target.evaluateJavascript(PROBE_MEDIA_JS) { raw ->
                    if (deferred.isCompleted) return@evaluateJavascript
                    val network = synchronized(mediaRequests) { mediaRequests.toList() }
                    val found = (parseProbe(raw) + network).distinct()
                    // Give the player a couple of seconds after the first hit so all its
                    // sources are collected, but do not stall on a page that never plays.
                    val ready = found.isNotEmpty() && waited >= 2_000L
                    if (ready || waited >= MEDIA_PROBE_TIMEOUT_MS) {
                        deferred.complete(initial.copy(mediaUrls = found))
                    } else {
                        mainHandler.postDelayed(
                            { pollMedia(target, initial, waited + MEDIA_PROBE_INTERVAL_MS) },
                            MEDIA_PROBE_INTERVAL_MS,
                        )
                    }
                }
            }

            fun handlePage(target: WebView, html: String) {
                if (deferred.isCompleted) return
                val result = PornhoarderWebResult(200, html, target.url ?: url)
                if (isCloudflareBlock(200, html)) {
                    // A challenge page may still redirect to the real page once the clearance
                    // cookie is accepted; give it a grace period first.
                    pendingChallenge = result
                    mainHandler.postDelayed({
                        if (!deferred.isCompleted) pendingChallenge?.let { deferred.complete(it) }
                    }, CHALLENGE_GRACE_MS)
                    return
                }
                pendingChallenge = null
                if (submitSelector != null && !submittedForm) {
                    submittedForm = true
                    val js = "(function(){try{var f=document.querySelector(\"$submitSelector\");" +
                        "if(!f)return 0;if(f.requestSubmit)f.requestSubmit();else f.submit();return 1;}" +
                        "catch(e){return 0;}})();"
                    target.evaluateJavascript(js) { raw ->
                        // No form on this page: return it as-is instead of waiting for a
                        // navigation that will never happen.
                        if (raw != "1" && !deferred.isCompleted) deferred.complete(result)
                    }
                    return
                }
                if (collectMedia) {
                    pollMedia(target, result, 0)
                    return
                }
                if (waitForSelector != null) pollThenCapture(target, waitForSelector, 0) else capture(target)
            }

            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    interceptedView: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val requested = request?.url?.toString()
                    if (requested != null && looksLikeMediaUrl(requested)) {
                        synchronized(mediaRequests) {
                            if (!mediaRequests.contains(requested)) mediaRequests.add(requested)
                        }
                    }
                    return super.shouldInterceptRequest(interceptedView, request)
                }

                override fun onPageFinished(finishedView: WebView?, finishedUrl: String?) {
                    super.onPageFinished(finishedView, finishedUrl)
                    val target = finishedView ?: return
                    if (deferred.isCompleted) return
                    target.evaluateJavascript(READ_HTML_JS) { raw ->
                        if (deferred.isCompleted) return@evaluateJavascript
                        handlePage(target, decodeJsString(raw))
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onReceivedError(
                    erroredView: WebView?,
                    errorCode: Int,
                    description: String?,
                    failingUrl: String?,
                ) {
                    super.onReceivedError(erroredView, errorCode, description, failingUrl)
                    if (!deferred.isCompleted) {
                        deferred.complete(
                            PornhoarderWebResult(
                                code = 0,
                                body = "",
                                finalUrl = failingUrl ?: url,
                                error = "$errorCode: ${description.orEmpty()}",
                            )
                        )
                    }
                }
            }

            when {
                postData != null -> view.postUrl(url, postData.toByteArray(Charsets.UTF_8))
                else -> view.loadUrl(url)
            }
            withTimeoutOrNull(NAV_TIMEOUT_MS) { deferred.await() }.also { result ->
                if (result == null) runCatching { view.stopLoading() }
            }
        }
    }

    private fun ensure(activity: Activity, root: ViewGroup, agent: String): WebView? {
        val existing = webView
        if (existing != null && ownerActivity === activity && !activity.isFinishing && !activity.isDestroyed) {
            if (activeUserAgent != agent) existing.settings.userAgentString = agent
            activeUserAgent = agent
            return existing
        }
        runCatching {
            (existing?.parent as? ViewGroup)?.removeView(existing)
            existing?.destroy()
        }
        webView = null

        val created = WebView(activity).apply {
            layoutParams = ViewGroup.LayoutParams(1, 1)
            alpha = 0f
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = false
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                userAgentString = agent
                useWideViewPort = true
                loadWithOverviewMode = true
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                loadsImagesAutomatically = false
                blockNetworkImage = true
                cacheMode = WebSettings.LOAD_DEFAULT
            }
        }
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(created, true)
        if (root.childCount > 0) root.addView(created, 0) else root.addView(created)
        webView = created
        ownerActivity = activity
        activeUserAgent = agent
        return created
    }

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
    }

    private fun parseProbe(raw: String?): List<String> {
        val text = decodeJsString(raw)
        if (text.isBlank() || text == "{}") return emptyList()
        return runCatching {
            val json = JSONObject(text)
            val result = linkedSetOf<String>()
            listOf("iframes", "media").forEach { key ->
                val array = json.optJSONArray(key) ?: return@forEach
                for (index in 0 until array.length()) {
                    array.optString(index).trim().takeIf { it.isNotBlank() }?.let(result::add)
                }
            }
            json.optString("video").trim().takeIf { it.isNotBlank() }?.let(result::add)
            result.toList()
        }.getOrDefault(emptyList())
    }
}

private val MEDIA_URL_HINTS = listOf(".m3u8", ".mp4", ".webm", ".mpd", "/hls/", "/dash/")

/** True when a URL looks like a playable media manifest/file rather than a page or embed. */
internal fun looksLikeMediaUrl(url: String): Boolean {
    val lower = url.lowercase()
    if (lower.startsWith("data:") || lower.startsWith("blob:")) return false
    return MEDIA_URL_HINTS.any { lower.contains(it) }
}
