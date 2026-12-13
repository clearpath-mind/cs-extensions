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
    private const val KEY_CLIENT = "client_id"
    private const val KEY_USERID = "user_id"
    private const val KEY_SCOPES = "scopes"
    private const val KEY_FOLLOWED_STATUS = "followed_status"

    // Helix streams/followed requires the modern colon scope; legacy
    // Kraken-era names (user_follows_edit etc.) are accepted by the device
    // endpoint but not reliably granted.
    private const val SCOPES = "user:read:follows"

    @Volatile private var prefs: SharedPreferences? = null
    @Volatile private var accessToken: String? = null
    @Volatile private var refreshToken: String? = null
    @Volatile private var validatedFor: String? = null
    @Volatile private var tokenClientId: String? = null
    @Volatile private var userIdValue: String? = null
    @Volatile private var scopesValue: String? = null
    @Volatile private var followedStatusValue: String? = null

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
        tokenClientId = p.getString(KEY_CLIENT, null)
        userIdValue = p.getString(KEY_USERID, null)
        scopesValue = p.getString(KEY_SCOPES, null)
        followedStatusValue = p.getString(KEY_FOLLOWED_STATUS, null)
    }

    fun token(): String? = accessToken?.takeIf { it.isNotBlank() }

    /** Client-id the stored token was issued for (must match on authed calls). */
    fun clientId(): String? = tokenClientId?.takeIf { it.isNotBlank() }

    fun userId(): String? = userIdValue?.takeIf { it.isNotBlank() }

    fun storeUserId(id: String?) {
        if (id.isNullOrBlank()) return
        userIdValue = id
        prefs?.edit()?.putString(KEY_USERID, id)?.apply()
    }

    fun scopes(): String? = scopesValue?.takeIf { it.isNotBlank() }

    /** Last followed-fetch outcome, shown in plugin settings for diagnosis. */
    fun followedStatus(): String? = followedStatusValue

    fun noteFollowedStatus(status: String?) {
        followedStatusValue = status
        prefs?.edit()?.putString(KEY_FOLLOWED_STATUS, status)?.apply()
    }

    fun isLoggedIn(): Boolean = token() != null

    private fun save(
        token: String,
        refresh: String?,
        login: String?,
        clientId: String? = null,
        userId: String? = null,
        scopes: List<String>? = null,
    ) {
        accessToken = token
        if (!refresh.isNullOrBlank()) refreshToken = refresh
        if (!login.isNullOrBlank()) loginName = login
        if (!clientId.isNullOrBlank()) tokenClientId = clientId
        if (!userId.isNullOrBlank()) userIdValue = userId
        if (!scopes.isNullOrEmpty()) scopesValue = scopes.joinToString(",")
        validatedFor = token
        prefs?.edit()
            ?.putString(KEY_TOKEN, token)
            ?.putString(KEY_REFRESH, refreshToken)
            ?.putString(KEY_LOGIN, loginName)
            ?.putString(KEY_CLIENT, tokenClientId)
            ?.putString(KEY_USERID, userIdValue)
            ?.putString(KEY_SCOPES, scopesValue)
            ?.apply()
    }

    private fun clear() {
        accessToken = null
        refreshToken = null
        loginName = null
        validatedFor = null
        tokenClientId = null
        userIdValue = null
        scopesValue = null
        followedStatusValue = null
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
        @JsonProperty("message") val message: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class ValidationResponse(
        @JsonProperty("user_id") val userId: String? = null,
        @JsonProperty("login") val login: String? = null,
        @JsonProperty("client_id") val clientId: String? = null,
        @JsonProperty("scopes") val scopes: List<String>? = null,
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

    /** Full validate response (login + issuing client-id), or null when rejected. */
    suspend fun validateFull(token: String): ValidationResponse? = withContext(Dispatchers.IO) {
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
                parsed?.takeIf { !it.login.isNullOrBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Returns the validated login, or null when the token is rejected. */
    suspend fun validate(token: String): String? = validateFull(token)?.login

    private suspend fun exchangeRefresh(refresh: String, clientId: String): TokenResponse? {
        val (code, body) = postForm(
            "https://id.twitch.tv/oauth2/token",
            mapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to refresh,
                "client_id" to clientId,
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
        validateFull(current)?.let { resp ->
            val respLogin = resp.login ?: return null
            loginName = respLogin
            if (!resp.clientId.isNullOrBlank()) tokenClientId = resp.clientId
            if (!resp.userId.isNullOrBlank()) userIdValue = resp.userId
            if (!resp.scopes.isNullOrEmpty()) scopesValue = resp.scopes.joinToString(",")
            validatedFor = current
            prefs?.edit()?.putString(KEY_LOGIN, respLogin)?.putString(KEY_CLIENT, tokenClientId)
                ?.putString(KEY_USERID, userIdValue)?.putString(KEY_SCOPES, scopesValue)?.apply()
            return current
        }
        val refresh = refreshToken?.takeIf { it.isNotBlank() } ?: run {
            clear()
            return null
        }
        val tokenClient = clientId() ?: TwitchGql.LOGIN_CLIENT_ID
        val exchanged = exchangeRefresh(refresh, tokenClient)
        val newToken = exchanged?.accessToken?.takeIf { it.isNotBlank() }
        if (newToken == null) {
            clear()
            return null
        }
        val checked = validateFull(newToken)
        val login = checked?.login
        if (login == null) {
            clear()
            return null
        }
        save(newToken, exchanged.refreshToken, login, checked.clientId ?: tokenClient, checked.userId, checked.scopes)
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
                "client_id" to TwitchGql.LOGIN_CLIENT_ID,
                "scopes" to SCOPES,
            ),
        )
        if (code !in 200..299 || body.isBlank()) {
            val detail = runCatching { parseJson<TokenResponse>(body) }.getOrNull()
                ?.let { it.errorDescription ?: it.message ?: it.error }
            onDone(false, "Could not start login (HTTP $code${detail?.let { ": $it" }.orEmpty()}). Try again.")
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
                    "client_id" to TwitchGql.LOGIN_CLIENT_ID,
                    "device_code" to deviceCode,
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                ),
            )
            val parsed = runCatching { parseJson<TokenResponse>(tokenBody) }.getOrNull()
            val access = parsed?.accessToken?.takeIf { it.isNotBlank() }
            if (access != null) {
                val checked = validateFull(access)
                val login = checked?.login
                if (login == null) {
                    onDone(false, "Login rejected by Twitch. Try again.")
                    return
                }
                save(access, parsed.refreshToken, login, checked.clientId ?: TwitchGql.LOGIN_CLIENT_ID, checked.userId, checked.scopes)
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
        val checked = validateFull(token) ?: return null
        val login = checked.login ?: return null
        save(token, null, login, checked.clientId?.takeIf { it.isNotBlank() } ?: TwitchGql.CLIENT_ID, checked.userId, checked.scopes)
        return login
    }

    suspend fun logout() {
        val current = token()
        if (!current.isNullOrBlank()) {
            runCatching {
                postForm(
                    "https://id.twitch.tv/oauth2/revoke",
                    mapOf(
                        "client_id" to (clientId() ?: TwitchGql.LOGIN_CLIENT_ID),
                        "token" to current,
                    ),
                )
            }
        }
        clear()
    }
}
