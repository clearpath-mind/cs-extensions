package com.faselhd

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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener

data class FaselWebResult(
    val code: Int,
    val body: String,
    val finalUrl: String,
    val error: String = "",
)

/**
 * Hidden Chromium WebView used to load FaselHD pages after Cloudflare clearance.
 *
 * cf_clearance is issued to the WebView's Chromium network stack. Replaying the cookie through
 * OkHttp usually gets challenged again, which made the verification dialog reopen for every
 * request. Loading pages in this WebView keeps every request on the same cleared session.
 */
object FaselHDWebView {
    private const val NAV_TIMEOUT_MS = 25_000L
    private const val CHALLENGE_GRACE_MS = 4_000L

    private val mainHandler = Handler(Looper.getMainLooper())

    private var webView: WebView? = null
    private var ownerActivity: Activity? = null
    private var activeUserAgent: String? = null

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

    suspend fun loadHtml(activity: Activity, url: String, agent: String): FaselWebResult? =
        withContext(Dispatchers.Main) {
            if (activity.isFinishing || activity.isDestroyed) return@withContext null
            val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return@withContext null
            val view = ensure(activity, root, agent) ?: return@withContext null

            val deferred = CompletableDeferred<FaselWebResult>()
            var pendingChallenge: FaselWebResult? = null

            fun completeChallengeLater() {
                mainHandler.postDelayed({
                    val challenge = pendingChallenge
                    if (!deferred.isCompleted && challenge != null) deferred.complete(challenge)
                }, CHALLENGE_GRACE_MS)
            }

            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(finishedView: WebView?, finishedUrl: String?) {
                    super.onPageFinished(finishedView, finishedUrl)
                    if (deferred.isCompleted) return
                    finishedView?.evaluateJavascript(
                        "(function(){try{return document.documentElement?document.documentElement.outerHTML:'';}catch(e){return '';}})();"
                    ) { raw ->
                        if (deferred.isCompleted) return@evaluateJavascript
                        val html = decodeJsString(raw)
                        val result = FaselWebResult(
                            code = 200,
                            body = html,
                            finalUrl = finishedUrl ?: finishedView.url ?: url,
                        )
                        if (isCloudflareBlock(200, html)) {
                            // A challenge page may still redirect to the real page once the
                            // clearance cookie is accepted; give it a grace period first.
                            pendingChallenge = result
                            completeChallengeLater()
                        } else {
                            deferred.complete(result)
                        }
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
                            FaselWebResult(
                                code = 0,
                                body = "",
                                finalUrl = failingUrl ?: url,
                                error = "$errorCode: ${description.orEmpty()}",
                            )
                        )
                    }
                }
            }

            view.loadUrl(url)
            withTimeoutOrNull(NAV_TIMEOUT_MS) { deferred.await() }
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
}
