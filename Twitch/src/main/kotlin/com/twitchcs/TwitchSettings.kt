package com.twitchcs

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
 *
 * Visibility state machine: while logged in, all login controls are hidden
 * and only Logout is shown; while the WebView login is open, only Cancel
 * is shown; otherwise the login controls are shown.
 */
@SuppressLint("SetJavaScriptEnabled")
fun showTwitchSettings(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val density = context.resources.displayMetrics.density
    fun dp(value: Int): Int = (value * density).toInt()

    val purple = Color.parseColor("#9146FF")
    val purpleDark = Color.parseColor("#772CE8")
    val cardColor = Color.parseColor("#26262C")
    val inputColor = Color.parseColor("#1F1F23")
    val danger = Color.parseColor("#EB0400")
    val greyText = Color.parseColor("#ADADB8")

    fun roundedBg(fill: Int, stroke: Int? = null, radiusDp: Int = 14): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fill)
            if (stroke != null) setStroke(dp(1), stroke)
        }

    fun styleButton(
        button: Button,
        filled: Boolean,
        textColor: Int = Color.WHITE,
        topDp: Int = 10,
    ) {
        button.isAllCaps = false
        button.textSize = 15f
        button.setTextColor(textColor)
        button.background = if (filled) {
            roundedBg(purple)
        } else {
            roundedBg(Color.TRANSPARENT, purple)
        }
        button.setPadding(dp(16), dp(12), dp(16), dp(12))
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        params.topMargin = dp(topDp)
        button.layoutParams = params
    }

    val layout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(4))
    }

    // Status card: login state + granted scopes + last followed-fetch result.
    val statusTitle = TextView(context).apply {
        textSize = 16f
        setTextColor(Color.WHITE)
    }
    val statusSub = TextView(context).apply {
        textSize = 12f
        setTextColor(greyText)
        setPadding(0, dp(4), 0, 0)
    }
    val statusCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedBg(cardColor)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        addView(statusTitle)
        addView(statusSub)
    }
    layout.addView(statusCard)

    fun refreshStatusCard() {
        val loggedIn = TwitchAuth.isLoggedIn()
        statusTitle.text = TwitchAuth.loginName?.let { "●  @$it" }
            ?: if (loggedIn) "●  Logged in" else "○  Not logged in"
        statusTitle.setTextColor(if (loggedIn) purple else greyText)
        val sub = buildList {
            if (loggedIn) {
                TwitchAuth.scopes()?.let { add("Scopes: $it") }
                TwitchAuth.followedStatus()?.let { add("Followed: $it") }
            }
        }
        statusSub.text = sub.joinToString("\n")
        statusSub.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
    }
    refreshStatusCard()

    val hintText = TextView(context).apply {
        textSize = 13f
        setTextColor(greyText)
        setPadding(dp(2), dp(10), dp(2), 0)
        visibility = View.GONE
    }
    layout.addView(hintText)

    fun setHint(message: String?) {
        hintText.text = message
        hintText.visibility = if (message.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    val captured = AtomicBoolean(false)

    // Declared early so refreshVisibility() can reference them.
    lateinit var loginButton: Button
    lateinit var deviceButton: Button
    lateinit var openBrowserButton: Button
    lateinit var cancelButton: Button
    lateinit var tokenInput: EditText
    lateinit var saveTokenButton: Button
    lateinit var logoutButton: Button
    lateinit var webView: WebView

    fun refreshVisibility() {
        val webOpen = webView.visibility == View.VISIBLE
        val loggedIn = TwitchAuth.isLoggedIn()
        loginButton.visibility = if (!webOpen && !loggedIn) View.VISIBLE else View.GONE
        deviceButton.visibility = if (!webOpen && !loggedIn) View.VISIBLE else View.GONE
        tokenInput.visibility = if (!webOpen && !loggedIn) View.VISIBLE else View.GONE
        saveTokenButton.visibility = if (!webOpen && !loggedIn) View.VISIBLE else View.GONE
        logoutButton.visibility = if (!webOpen && loggedIn) View.VISIBLE else View.GONE
        cancelButton.visibility = if (webOpen) View.VISIBLE else View.GONE
        if (!webOpen) openBrowserButton.visibility = View.GONE
        refreshStatusCard()
    }

    fun finishWithToken(token: String) {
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
                    setHint("Logged in as @$login")
                    Toast.makeText(context, "Twitch login complete", Toast.LENGTH_SHORT).show()
                } else {
                    setHint("That token was rejected by Twitch.")
                }
                refreshVisibility()
            }
        }
    }

    webView = WebView(context).apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(420),
        ).apply { topMargin = dp(10) }
        visibility = View.GONE
        background = roundedBg(cardColor)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        webChromeClient = WebChromeClient()
    }
    layout.addView(webView)

    cancelButton = Button(context).apply { text = "Cancel login" }
    styleButton(cancelButton, filled = false, textColor = danger)
    cancelButton.visibility = View.GONE
    layout.addView(cancelButton)

    loginButton = Button(context).apply { text = "Login with Twitch" }
    styleButton(loginButton, filled = true)
    layout.addView(loginButton)

    deviceButton = Button(context).apply { text = "Use device code instead" }
    styleButton(deviceButton, filled = false, textColor = purple)
    layout.addView(deviceButton)

    var lastDeviceUri: String? = null
    openBrowserButton = Button(context).apply { text = "Open login page in browser" }
    styleButton(openBrowserButton, filled = false, textColor = purple)
    openBrowserButton.visibility = View.GONE
    layout.addView(openBrowserButton)

    tokenInput = EditText(context).apply {
        hint = "Or paste an OAuth token"
        setHintTextColor(greyText)
        setTextColor(Color.WHITE)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(true)
        background = roundedBg(inputColor, Color.parseColor("#3A3A44"))
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }
    val tokenParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    )
    tokenParams.topMargin = dp(14)
    tokenInput.layoutParams = tokenParams
    layout.addView(tokenInput)

    saveTokenButton = Button(context).apply { text = "Save token" }
    styleButton(saveTokenButton, filled = false, textColor = purple)
    layout.addView(saveTokenButton)

    logoutButton = Button(context).apply { text = "Logout" }
    styleButton(logoutButton, filled = false, textColor = danger)
    layout.addView(logoutButton)

    cancelButton.setOnClickListener {
        captured.set(true)
        webView.stopLoading()
        webView.visibility = View.GONE
        CookieManager.getInstance().removeAllCookies(null)
        loginButton.isEnabled = true
        deviceButton.isEnabled = true
        setHint("Login cancelled.")
        refreshVisibility()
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
                finishWithToken(token)
            } else {
                val error = params["error"]?.takeIf { it.isNotBlank() }
                scope.launch(Dispatchers.Main) {
                    loginButton.isEnabled = true
                    deviceButton.isEnabled = true
                    webView.visibility = View.GONE
                    setHint(
                        if (error != null) {
                            "Login failed: $error. Try again or use the device code."
                        } else {
                            "Login failed. Try again or use the device code."
                        }
                    )
                    refreshVisibility()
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
        setHint("Log in to Twitch below. This page stays inside CloudStream.")
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().setAcceptCookie(true)
        webView.visibility = View.VISIBLE
        webView.loadUrl(authorizeUrl())
        webView.requestFocus()
        refreshVisibility()
    }

    deviceButton.setOnClickListener {
        captured.set(false)
        loginButton.isEnabled = false
        deviceButton.isEnabled = false
        setHint("Requesting a login code…")
        scope.launch {
            TwitchAuth.startDeviceLogin(
                onCode = { userCode, uri ->
                    lastDeviceUri = uri
                    scope.launch(Dispatchers.Main) {
                        setHint("Enter this code on the Twitch page below:\n\nCode: $userCode")
                        openBrowserButton.visibility = View.VISIBLE
                        webView.visibility = View.VISIBLE
                        webView.loadUrl(uri)
                        webView.requestFocus()
                        refreshVisibility()
                        openBrowserButton.visibility = View.VISIBLE
                    }
                },
                onDone = { ok, message ->
                    scope.launch(Dispatchers.Main) {
                        loginButton.isEnabled = true
                        deviceButton.isEnabled = true
                        webView.visibility = View.GONE
                        setHint(message)
                        refreshVisibility()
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
            setHint("No browser available. Open this link on another device:\n$uri")
        }
    }

    saveTokenButton.setOnClickListener {
        val raw = tokenInput.text?.toString().orEmpty()
        if (raw.isBlank()) {
            setHint("Paste a token first.")
            return@setOnClickListener
        }
        saveTokenButton.isEnabled = false
        setHint("Validating token…")
        scope.launch {
            val login = runCatching { TwitchAuth.loginWithToken(raw) }.getOrNull()
            withContext(Dispatchers.Main) {
                saveTokenButton.isEnabled = true
                if (login != null) {
                    setHint("Logged in as @$login")
                    tokenInput.text?.clear()
                } else {
                    setHint("That token was rejected by Twitch.")
                }
                refreshVisibility()
            }
        }
    }

    logoutButton.setOnClickListener {
        logoutButton.isEnabled = false
        scope.launch {
            runCatching { TwitchAuth.logout() }
            withContext(Dispatchers.Main) {
                logoutButton.isEnabled = true
                setHint("Logged out.")
                refreshVisibility()
            }
        }
    }

    refreshVisibility()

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
