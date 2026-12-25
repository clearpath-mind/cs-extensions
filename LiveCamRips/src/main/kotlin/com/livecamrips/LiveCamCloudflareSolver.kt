// Ported from Kraptor123/Cs-GizliKeyif LiveCamRips (by kraptor), with the
// Cloudflare hand-off adapted from mehdigm4life/mehdigm-stream EgyDead
// (CloudflareSolver): when livecamrips.to answers with a Cloudflare block,
// a visible fullscreen WebView is shown on top so the user can complete the
// check there; the verified session is then reused for the request. A
// cf_clearance value is session-bound, so it is never replayed outside the
// origin + User-Agent it was issued for (see LiveCamPrefs).

package com.livecamrips

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** A page obtained in the same WebView session that completed Cloudflare's check. */
data class SolverResult(
    val finalUrl: String,
    val cookies: String?,
    val html: String? = null
)

object LiveCamCloudflareSolver {
    private const val MAX_WAIT_MS = 180_000L
    private const val POLL_INTERVAL_MS = 1_000L

    // Positive markers of a real livecamrips.to page (tag/search grids, video pages).
    private fun hasPositiveDom(body: String): Boolean =
        body.contains("tm-gallery") ||
            body.contains("col-xl-3") ||
            body.contains("video-caption") ||
            body.contains("embed-responsive-item")

    fun isCloudflareBlock(code: Int, body: String): Boolean {
        if (code in 200..299 && hasPositiveDom(body)) return false
        if (code in listOf(403, 503, 429)) return true
        return !hasPositiveDom(body) && (
            body.contains("Just a moment", ignoreCase = true) ||
                body.contains("Attention Required", ignoreCase = true) ||
                (body.contains("cf-turnstile", ignoreCase = true) && body.contains("_cf_chl_", ignoreCase = true))
            )
    }

    fun isValidSiteHtml(code: Int, body: String): Boolean {
        if (body.isBlank() || isCloudflareBlock(code, body)) return false
        return hasPositiveDom(body)
    }

    private class SolverJsBridge(
        private val report: (url: String, title: String, html: String) -> Unit
    ) {
        @JavascriptInterface
        fun reportPage(url: String, title: String, html: String) = report(url, title, html)
    }

    suspend fun solve(activity: Activity?, initialUrl: String, userAgent: String): SolverResult? =
        suspendCancellableCoroutine { continuation ->
            if (activity == null || activity.isFinishing || activity.isDestroyed) {
                continuation.resume(null)
                return@suspendCancellableCoroutine
            }

            val mainHandler = Handler(Looper.getMainLooper())
            val finished = AtomicBoolean(false)
            val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull()
            var dialog: Dialog? = null
            var webView: WebView? = null
            var statusView: TextView? = null
            var pollRunnable: Runnable? = null
            var timeoutRunnable: Runnable? = null
            var reloadedAfterClearance = false
            var inspectCurrentPage: () -> Unit = {}

            fun cleanupOnMainThread() {
                pollRunnable?.let(mainHandler::removeCallbacks)
                timeoutRunnable?.let(mainHandler::removeCallbacks)
                runCatching { dialog?.setOnCancelListener(null) }
                runCatching { dialog?.setOnDismissListener(null) }
                runCatching {
                    webView?.let { view ->
                        view.stopLoading()
                        view.removeJavascriptInterface("LiveCamCfBridge")
                        (view.parent as? ViewGroup)?.removeView(view)
                        view.destroy()
                    }
                }
                webView = null
                runCatching { dialog?.dismiss() }
                dialog = null
            }

            fun complete(result: SolverResult?) {
                if (!finished.compareAndSet(false, true)) return
                val withLatestCookies = result?.let {
                    val latest = runCatching {
                        cookieManager?.getCookie(it.finalUrl)?.takeIf { value -> value.isNotBlank() }
                            ?: cookieManager?.getCookie(initialUrl)
                    }.getOrNull()
                    it.copy(cookies = latest ?: it.cookies)
                }
                runCatching { cookieManager?.flush() }
                cleanupOnMainThread()
                if (continuation.isActive) continuation.resume(withLatestCookies)
            }

            continuation.invokeOnCancellation {
                mainHandler.post {
                    if (finished.compareAndSet(false, true)) cleanupOnMainThread()
                }
            }

            mainHandler.post {
                if (finished.get()) return@post
                if (activity.isFinishing || activity.isDestroyed) {
                    complete(null)
                    return@post
                }

                val cm = cookieManager ?: run {
                    complete(null)
                    return@post
                }
                val targetHost = runCatching { URI(initialUrl).host?.lowercase() }.getOrNull()
                if (targetHost.isNullOrBlank()) {
                    complete(null)
                    return@post
                }
                cm.setAcceptCookie(true)

                fun isAllowedMainFrame(url: String): Boolean {
                    val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
                    if (host == "challenges.cloudflare.com" || host.endsWith(".challenges.cloudflare.com")) {
                        return true
                    }
                    val rootDomain = targetHost.split('.').takeLast(2).joinToString(".")
                    return host == targetHost || host == rootDomain || host.endsWith(".$rootDomain")
                }

                fun reportPage(url: String, title: String, html: String) {
                    if (finished.get()) return
                    val safeUrl = url.ifBlank { webView?.url ?: initialUrl }
                    if (!isAllowedMainFrame(safeUrl)) return
                    val challengePage = isCloudflareBlock(200, html) ||
                        title.contains("Just a moment", ignoreCase = true)

                    if (!challengePage && isValidSiteHtml(200, html)) {
                        val cookies = runCatching {
                            cm.getCookie(safeUrl)?.takeIf { it.isNotBlank() } ?: cm.getCookie(initialUrl)
                        }.getOrNull()
                        complete(SolverResult(safeUrl, cookies, html))
                        return
                    }

                    statusView?.text = if (challengePage) {
                        "Complete the Cloudflare check in the page. Content will reload after it succeeds."
                    } else {
                        "Waiting for the LiveCamRips page… if a challenge appears, complete it and wait a moment."
                    }

                    val hasClearance = runCatching { cm.getCookie(initialUrl) }
                        .getOrNull()
                        ?.split(';')
                        ?.any { it.trim().startsWith("cf_clearance=", ignoreCase = true) } == true
                    val currentView = webView
                    if (challengePage && hasClearance && !reloadedAfterClearance && currentView != null) {
                        reloadedAfterClearance = true
                        statusView?.text = "Verification received; reloading the page…"
                        mainHandler.postDelayed({
                            if (!finished.get()) currentView.loadUrl(initialUrl)
                        }, 350L)
                    }
                }

                val root = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.rgb(18, 20, 27))
                }
                val header = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(activity, 14), dp(activity, 8), dp(activity, 14), dp(activity, 8))
                    setBackgroundColor(Color.rgb(29, 33, 44))
                }
                val titleView = TextView(activity).apply {
                    text = "Cloudflare verification"
                    textSize = 17f
                    setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD)
                    gravity = Gravity.CENTER_VERTICAL
                }
                val checkButton = Button(activity).apply {
                    text = "Done, check"
                    isAllCaps = false
                    setOnClickListener { inspectCurrentPage() }
                }
                val cancelButton = Button(activity).apply {
                    text = "Cancel"
                    isAllCaps = false
                    setOnClickListener { complete(null) }
                }
                header.addView(titleView, LinearLayout.LayoutParams(0, dp(activity, 48), 1f))
                header.addView(checkButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 48)))
                header.addView(cancelButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 48)))

                val message = TextView(activity).apply {
                    text = "If a verification is requested, complete it here. The plugin will reuse this WebView session to read the content."
                    textSize = 13f
                    setTextColor(Color.rgb(208, 213, 224))
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10))
                }
                statusView = message

                val web = WebView(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                    isFocusable = true
                    isFocusableInTouchMode = true
                    isClickable = true
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        userAgentString = userAgent
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        javaScriptCanOpenWindowsAutomatically = false
                        setSupportMultipleWindows(false)
                        mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        loadsImagesAutomatically = true
                        blockNetworkImage = false
                        cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
                    }
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                }
                webView = web

                val bridge = SolverJsBridge { pageUrl, pageTitle, html ->
                    mainHandler.post { reportPage(pageUrl, pageTitle, html) }
                }
                web.addJavascriptInterface(bridge, "LiveCamCfBridge")
                web.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        if (request?.isForMainFrame != true) return false
                        return !isAllowedMainFrame(request.url.toString())
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        inspectCurrentPage()
                    }
                }

                root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 56)))
                root.addView(message, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                root.addView(web)

                val verificationDialog = Dialog(activity).apply {
                    setContentView(root)
                    setCancelable(true)
                    setCanceledOnTouchOutside(false)
                    setOnCancelListener { complete(null) }
                }
                dialog = verificationDialog

                val shown = runCatching {
                    verificationDialog.show()
                    verificationDialog.window?.setBackgroundDrawable(
                        GradientDrawable().apply { setColor(Color.rgb(18, 20, 27)) }
                    )
                    verificationDialog.window?.setLayout(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    verificationDialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                    web.requestFocus()
                    web.loadUrl(initialUrl)
                }.isSuccess
                if (!shown) {
                    complete(null)
                    return@post
                }

                val inspect = object : Runnable {
                    override fun run() {
                        if (finished.get()) return
                        inspectCurrentPage()
                        mainHandler.postDelayed(this, POLL_INTERVAL_MS)
                    }
                }
                pollRunnable = inspect
                mainHandler.postDelayed(inspect, POLL_INTERVAL_MS)

                val timeout = Runnable {
                    if (!finished.get()) {
                        statusView?.text = "Verification timed out. Try again later if the page did not load."
                        complete(null)
                    }
                }
                timeoutRunnable = timeout
                mainHandler.postDelayed(timeout, MAX_WAIT_MS)
            }

            inspectCurrentPage = {
                val view = webView
                if (view != null && !finished.get()) {
                    val js = """
                        (function(){
                          try {
                            var d=document.documentElement;
                            if(window.LiveCamCfBridge && d){
                              window.LiveCamCfBridge.reportPage(location.href||'',document.title||'',d.outerHTML||'');
                            }
                          } catch(e) {}
                        })();
                    """.trimIndent()
                    runCatching { view.evaluateJavascript(js, null) }
                }
            }
        }

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
