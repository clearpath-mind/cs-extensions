package com.twitchcs

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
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

/**
 * Plugin settings dialog (wired via `Plugin.openSettings`): device-code
 * login, paste-token fallback, and logout. Views are built in code so the
 * plugin needs no resource files.
 */
fun showTwitchSettings(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val layout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = (16 * resources.displayMetrics.density).toInt()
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
        setPadding(0, (12 * resources.displayMetrics.density).toInt(), 0, 0)
    }
    layout.addView(hintText)

    val loginButton = Button(context).apply { text = "Login with Twitch" }
    layout.addView(loginButton)

    val tokenInput = EditText(context).apply {
        hint = "Or paste an OAuth token"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(true)
    }
    tokenInput.setPadding(0, (12 * context.resources.displayMetrics.density).toInt(), 0, 0)
    layout.addView(tokenInput)

    val saveTokenButton = Button(context).apply { text = "Save token" }
    layout.addView(saveTokenButton)

    val logoutButton = Button(context).apply {
        text = "Logout"
        visibility = if (TwitchAuth.isLoggedIn()) android.view.View.VISIBLE else android.view.View.GONE
    }
    layout.addView(logoutButton)

    fun refresh() {
        status.text = statusText()
        logoutButton.visibility =
            if (TwitchAuth.isLoggedIn()) android.view.View.VISIBLE else android.view.View.GONE
    }

    loginButton.setOnClickListener {
        loginButton.isEnabled = false
        hintText.text = "Requesting a login code…"
        scope.launch {
            TwitchAuth.startDeviceLogin(
                onCode = { userCode, uri ->
                    scope.launch(Dispatchers.Main) {
                        hintText.text = "Open this link on any device and enter the code:\n$uri\n\nCode: $userCode"
                    }
                },
                onDone = { ok, message ->
                    scope.launch(Dispatchers.Main) {
                        loginButton.isEnabled = true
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
    dialog.setOnDismissListener { scope.cancel() }
    dialog.show()
}
