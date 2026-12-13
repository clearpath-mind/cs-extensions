package com.twitchcs

import android.content.Context
import android.content.SharedPreferences
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Twitch OAuth token store + device-code login.
 *
 * Token lives in the plugin's own SharedPreferences (set up from
 * `Plugin.load(context)`); the provider/extractor read it via [token].
 * Login follows Twitch's device flow: request a device/user code, show it
 * to the user, poll the token endpoint until they approve on twitch.tv.
 */
object TwitchAuth {
    private const val PREFS = "twitch_cs"
    private const val KEY_TOKEN = "access_token"
    private const val KEY_REFRESH = "refresh_token"
    private const val KEY_LOGIN = "login"

    // user_read is enough for followedLiveUsers; user_follows_edit matches
    // what the first-party mobile clients request for the same query.
    private const val SCOPES = "user_read user_follows_edit"

    @Volatile private var prefs: SharedPreferences? = null
    @Volatile private var accessToken: String? = null
    @Volatile private var refreshToken: String? = null
    @Volatile private var validatedFor: String? = null

    var loginName: String? = null
        private set

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    fun init(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        accessToken = p.getString(KEY_TOKEN, null)
        refreshToken = p.getString(KEY_REFRESH, null)
        loginName = p.getString(KEY_LOGIN, null)
    }

    fun token(): String? = accessToken?.takeIf { it.isNotBlank() }

    fun isLoggedIn(): Boolean = token() != null

    private fun save(token: String, refresh: String?, login: String?) {
        accessToken = token
        if (!refresh.isNullOrBlank()) refreshToken = refresh
        if (!login.isNullOrBlank()) loginName = login
        validatedFor = token
        prefs?.edit()
            ?.putString(KEY_TOKEN, token)
            ?.putString(KEY_REFRESH, refreshToken)
            ?.putString(KEY_LOGIN, loginName)
            ?.apply()
    }

    private fun clear() {
        accessToken = null
        refreshToken = null
        loginName = null
        validatedFor = null
        prefs?.edit()?.clear()?.apply()
    }

    // ---- Wire models ------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class DeviceCodeResponse(
        @JsonProperty("device_code") val deviceCode: String? = null,
        @JsonProperty("user_code") val userCode: String? = null,
        @JsonProperty("verification_uri") val verificationUri: String? = null,
        @JsonProperty("verification_uri_complete") val verificationUriComplete: String? = null,
        @JsonProperty("interval") val interval: Int? = null,
        @JsonProperty("expires_in") val expiresIn: Int? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class TokenResponse(
        @JsonProperty("access_token") val accessToken: String? = null,
        @JsonProperty("refresh_token") val refreshToken: String? = null,
        @JsonProperty("error") val error: String? = null,
        @JsonProperty("error_description") val errorDescription: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class ValidationResponse(
        @JsonProperty("user_id") val userId: String? = null,
        @JsonProperty("login") val login: String? = null,
        @JsonProperty("client_id") val clientId: String? = null,
    )

    // ---- HTTP helpers -------------------------------------------------------

    private suspend fun postForm(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String> = emptyMap(),
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val body = form.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val request = Request.Builder()
            .url(url)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        try {
            client.newCall(request).execute().use { res ->
                (res.code to (res.body?.string().orEmpty()))
            }
        } catch (_: Exception) {
            (0 to "")
        }
    }

    /** Returns the validated login, or null when the token is rejected. */
    suspend fun validate(token: String): String? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("https://id.twitch.tv/oauth2/validate")
                .header("Authorization", "OAuth $token")
                .get()
                .build()
            client.newCall(request).execute().use { res ->
                if (res.code == 401) return@withContext null
                if (!res.isSuccessful) return@withContext null
                val parsed = runCatching { parseJson<ValidationResponse>(res.body?.string().orEmpty()) }.getOrNull()
                parsed?.login
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun exchangeRefresh(refresh: String): TokenResponse? {
        val (code, body) = postForm(
            "https://id.twitch.tv/oauth2/token",
            mapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to refresh,
                "client_id" to TwitchGql.CLIENT_ID,
            ),
        )
        if (code !in 200..299 || body.isBlank()) return null
        return runCatching { parseJson<TokenResponse>(body) }.getOrNull()
    }

    /**
     * Token guaranteed valid against id.twitch.tv (validated once per token
     * per process, refreshed when Twitch hands back a refresh token), or
     * null when logged out / the token is dead.
     */
    suspend fun validatedToken(): String? {
        val current = token() ?: return null
        if (validatedFor == current) return current
        validate(current)?.let {
            loginName = it
            validatedFor = current
            prefs?.edit()?.putString(KEY_LOGIN, it)?.apply()
            return current
        }
        val refresh = refreshToken?.takeIf { it.isNotBlank() } ?: run {
            clear()
            return null
        }
        val exchanged = exchangeRefresh(refresh)
        val newToken = exchanged?.accessToken?.takeIf { it.isNotBlank() }
        if (newToken == null) {
            clear()
            return null
        }
        val login = validate(newToken)
        if (login == null) {
            clear()
            return null
        }
        save(newToken, exchanged.refreshToken, login)
        return newToken
    }

    // ---- Flows ----------------------------------------------------------------

    /**
     * Device-code login. [onCode] fires with the user code + URL to display;
     * [onDone] fires with (success, message). Runs on the caller's coroutine.
     */
    suspend fun startDeviceLogin(
        onCode: (userCode: String, verificationUri: String) -> Unit,
        onDone: (Boolean, String) -> Unit,
    ) {
        val (code, body) = postForm(
            "https://id.twitch.tv/oauth2/device",
            mapOf(
                "client_id" to TwitchGql.CLIENT_ID,
                "scopes" to SCOPES,
            ),
        )
        if (code !in 200..299 || body.isBlank()) {
            onDone(false, "Could not start login (HTTP $code). Try again.")
            return
        }
        val device = runCatching { parseJson<DeviceCodeResponse>(body) }.getOrNull()
        val deviceCode = device?.deviceCode
        val userCode = device?.userCode
        val uri = device?.verificationUriComplete?.takeIf { it.isNotBlank() }
            ?: device?.verificationUri
        if (deviceCode.isNullOrBlank() || userCode.isNullOrBlank() || uri.isNullOrBlank()) {
            onDone(false, "Could not start login. Try again.")
            return
        }
        onCode(userCode, uri)
        var interval = (device?.interval ?: 5).coerceAtLeast(5)
        val deadline = System.currentTimeMillis() + ((device?.expiresIn ?: 1800) * 1000L)
        while (System.currentTimeMillis() < deadline) {
            delay(interval * 1000L)
            val (tokenCode, tokenBody) = postForm(
                "https://id.twitch.tv/oauth2/token",
                mapOf(
                    "client_id" to TwitchGql.CLIENT_ID,
                    "device_code" to deviceCode,
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                ),
            )
            val parsed = runCatching { parseJson<TokenResponse>(tokenBody) }.getOrNull()
            val access = parsed?.accessToken?.takeIf { it.isNotBlank() }
            if (access != null) {
                val login = validate(access)
                if (login == null) {
                    onDone(false, "Login rejected by Twitch. Try again.")
                    return
                }
                save(access, parsed.refreshToken, login)
                onDone(true, "Logged in as @$login")
                return
            }
            when (parsed?.error) {
                "authorization_pending" -> continue
                "slow_down" -> interval += 5
                "access_denied" -> {
                    onDone(false, "Login declined.")
                    return
                }
                "expired_token" -> {
                    onDone(false, "Login code expired. Try again.")
                    return
                }
                else -> {
                    if (tokenCode == 429) interval += 5 else continue
                }
            }
        }
        onDone(false, "Login timed out. Try again.")
    }

    /** Paste-a-token fallback: validates, stores, returns login or null. */
    suspend fun loginWithToken(rawToken: String): String? {
        val token = rawToken.trim().removePrefix("OAuth ").trim()
        if (token.isBlank()) return null
        val login = validate(token) ?: return null
        save(token, null, login)
        return login
    }

    suspend fun logout() {
        val current = token()
        if (!current.isNullOrBlank()) {
            runCatching {
                postForm(
                    "https://id.twitch.tv/oauth2/revoke",
                    mapOf(
                        "client_id" to TwitchGql.CLIENT_ID,
                        "token" to current,
                    ),
                )
            }
        }
        clear()
    }
}
