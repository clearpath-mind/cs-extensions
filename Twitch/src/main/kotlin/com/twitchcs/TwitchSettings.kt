package com.twitchcs

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Plugin settings dialog (wired via `Plugin.openSettings`).
 *
 * Primary login is Twitch's implicit flow rendered in an embedded WebView:
 * the authorize page loads in-dialog, and the `#access_token=…` fragment on
 * the redirect back to https://localhost is captured by the WebViewClient.
 * The device-code flow (activation page also shown in the same WebView) is
 * kept as a fallback. Implicit tokens have no refresh token, so an expired
 * login simply requires logging in again.
 */
@SuppressLint("SetJavaScriptEnabled")
fun showTwitchSettings(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val density = context.resources.displayMetrics.density
    val layout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = (16 * density).toInt()
        setPadding(pad, pad, pad, pad)
    }

    fun statusText(): String {
        val base = TwitchAuth.loginName?.let { "Logged in as @$it" }
            ?: if (TwitchAuth.isLoggedIn()) "Logged in" else "Not logged in"
        if (!TwitchAuth.isLoggedIn()) return base
        return buildString {
            append(base)
            TwitchAuth.scopes()?.let { append("\nScopes: $it") }
            TwitchAuth.followedStatus()?.let { append("\nFollowed: $it") }
        }
    }

    val status = TextView(context).apply {
        text = statusText()
        textSize = 16f
    }
    layout.addView(status)

    val hintText = TextView(context).apply {
        textSize = 13f
        setPadding(0, (12 * density).toInt(), 0, 0)
    }
    layout.addView(hintText)

    val captured = AtomicBoolean(false)

    fun finishWithToken(token: String, webView: WebView, loginButton: Button, deviceButton: Button) {
        if (!captured.compareAndSet(false, true)) return
        webView.stopLoading()
        webView.visibility = View.GONE
        CookieManager.getInstance().removeAllCookies(null)
        scope.launch {
            val login = runCatching { TwitchAuth.loginWithToken(token) }.getOrNull()
            withContext(Dispatchers.Main) {
                loginButton.isEnabled = true
                deviceButton.isEnabled = true
                if (login != null) {
                    hintText.text = "Logged in as @$login"
                    status.text = statusText()
                    Toast.makeText(context, "Twitch login complete", Toast.LENGTH_SHORT).show()
                } else {
                    hintText.text = "That token was rejected by Twitch."
                }
            }
        }
    }

    val webView = WebView(context).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (420 * density).toInt(),
        )
        visibility = View.GONE
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        webChromeClient = WebChromeClient()
    }
    layout.addView(webView)

    val loginButton = Button(context).apply { text = "Login with Twitch" }
    layout.addView(loginButton)

    val deviceButton = Button(context).apply { text = "Use device code instead" }
    layout.addView(deviceButton)

    var lastDeviceUri: String? = null
    val openBrowserButton = Button(context).apply {
        text = "Open login page in browser"
        visibility = View.GONE
    }
    layout.addView(openBrowserButton)

    val tokenInput = EditText(context).apply {
        hint = "Or paste an OAuth token"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(true)
    }
    tokenInput.setPadding(0, (12 * density).toInt(), 0, 0)
    layout.addView(tokenInput)

    val saveTokenButton = Button(context).apply { text = "Save token" }
    layout.addView(saveTokenButton)

    val logoutButton = Button(context).apply {
        text = "Logout"
        visibility = if (TwitchAuth.isLoggedIn()) View.VISIBLE else View.GONE
    }
    layout.addView(logoutButton)

    fun refresh() {
        status.text = statusText()
        logoutButton.visibility =
            if (TwitchAuth.isLoggedIn()) View.VISIBLE else View.GONE
    }

    val redirectUri = "https://localhost"
    webView.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val url = request?.url?.toString().orEmpty()
            if (!url.startsWith(redirectUri)) return false
            val fragment = Uri.parse(url).fragment.orEmpty()
            val params = fragment.split('&').mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else part.substring(0, idx) to Uri.decode(part.substring(idx + 1))
            }.toMap()
            val token = params["access_token"]?.takeIf { it.isNotBlank() }
            if (token != null) {
                finishWithToken(token, webView, loginButton, deviceButton)
            } else {
                val error = params["error"]?.takeIf { it.isNotBlank() }
                scope.launch(Dispatchers.Main) {
                    loginButton.isEnabled = true
                    deviceButton.isEnabled = true
                    webView.visibility = View.GONE
                    hintText.text = if (error != null) {
                        "Login failed: $error. Try again or use the device code."
                    } else {
                        "Login failed. Try again or use the device code."
                    }
                }
            }
            return true
        }
    }

    fun authorizeUrl(): String = Uri.parse("https://id.twitch.tv/oauth2/authorize")
        .buildUpon()
        .appendQueryParameter("response_type", "token")
        .appendQueryParameter("client_id", TwitchGql.LOGIN_CLIENT_ID)
        .appendQueryParameter("redirect_uri", redirectUri)
        .appendQueryParameter("scope", TwitchAuth.SCOPES)
        .build()
        .toString()

    loginButton.setOnClickListener {
        captured.set(false)
        loginButton.isEnabled = false
        deviceButton.isEnabled = false
        openBrowserButton.visibility = View.GONE
        hintText.text = "Log in to Twitch below. This page stays inside CloudStream."
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().setAcceptCookie(true)
        webView.visibility = View.VISIBLE
        webView.loadUrl(authorizeUrl())
        webView.requestFocus()
    }

    deviceButton.setOnClickListener {
        captured.set(false)
        loginButton.isEnabled = false
        deviceButton.isEnabled = false
        hintText.text = "Requesting a login code…"
        scope.launch {
            TwitchAuth.startDeviceLogin(
                onCode = { userCode, uri ->
                    lastDeviceUri = uri
                    scope.launch(Dispatchers.Main) {
                        hintText.text = "Enter this code on the Twitch page below:\n\nCode: $userCode"
                        openBrowserButton.visibility = View.VISIBLE
                        webView.visibility = View.VISIBLE
                        webView.loadUrl(uri)
                        webView.requestFocus()
                    }
                },
                onDone = { ok, message ->
                    scope.launch(Dispatchers.Main) {
                        loginButton.isEnabled = true
                        deviceButton.isEnabled = true
                        webView.visibility = View.GONE
                        openBrowserButton.visibility = View.GONE
                        hintText.text = message
                        refresh()
                        if (ok) {
                            Toast.makeText(context, "Twitch login complete", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            )
        }
    }

    openBrowserButton.setOnClickListener {
        val uri = lastDeviceUri ?: return@setOnClickListener
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE)
            )
        } catch (_: Exception) {
            hintText.text = "No browser available. Open this link on another device:\n$uri"
        }
    }

    saveTokenButton.setOnClickListener {
        val raw = tokenInput.text?.toString().orEmpty()
        if (raw.isBlank()) {
            hintText.text = "Paste a token first."
            return@setOnClickListener
        }
        saveTokenButton.isEnabled = false
        hintText.text = "Validating token…"
        scope.launch {
            val login = runCatching { TwitchAuth.loginWithToken(raw) }.getOrNull()
            withContext(Dispatchers.Main) {
                saveTokenButton.isEnabled = true
                if (login != null) {
                    hintText.text = "Logged in as @$login"
                    tokenInput.text?.clear()
                } else {
                    hintText.text = "That token was rejected by Twitch."
                }
                refresh()
            }
        }
    }

    logoutButton.setOnClickListener {
        logoutButton.isEnabled = false
        scope.launch {
            runCatching { TwitchAuth.logout() }
            withContext(Dispatchers.Main) {
                logoutButton.isEnabled = true
                hintText.text = "Logged out."
                refresh()
            }
        }
    }

    val dialog = AlertDialog.Builder(context)
        .setTitle("Twitch")
        .setView(layout)
        .setNegativeButton("Close", null)
        .create()
    dialog.setOnDismissListener {
        scope.cancel()
        try {
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        } catch (_: Exception) {
        }
    }
    dialog.show()
    dialog.window?.setLayout(
        (context.resources.displayMetrics.widthPixels * 0.92).toInt(),
        ViewGroup.LayoutParams.WRAP_CONTENT,
    )
}
