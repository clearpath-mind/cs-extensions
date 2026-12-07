package com.pornhoarder

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener

data class PornhoarderWebResult(
    val code: Int,
    val body: String,
    val finalUrl: String,
    val error: String = "",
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

    private const val READ_HTML_JS =
        "(function(){try{return document.documentElement?document.documentElement.outerHTML:'';}catch(e){return '';}})();"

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
     * until the selector appears or a short timeout passes.
     */
    suspend fun load(
        activity: Activity,
        url: String,
        userAgent: String,
        postData: String? = null,
        submitSelector: String? = null,
        waitForSelector: String? = null,
    ): PornhoarderWebResult? = navLock.withLock {
        withContext(Dispatchers.Main) {
            if (activity.isFinishing || activity.isDestroyed) return@withContext null
            val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return@withContext null
            val view = ensure(activity, root, userAgent) ?: return@withContext null
            seedCookies()

            val deferred = CompletableDeferred<PornhoarderWebResult>()
            var pendingChallenge: PornhoarderWebResult? = null
            var submittedForm = false

            fun decodeJsString(raw: String?): String {
                if (raw.isNullOrBlank() || raw == "null") return ""
                return runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
            }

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
                if (waitForSelector != null) pollThenCapture(target, waitForSelector, 0) else capture(target)
            }

            view.webViewClient = object : WebViewClient() {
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
}
