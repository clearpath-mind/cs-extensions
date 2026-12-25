// Adapted from mehdigm4life/mehdigm-stream EgyDead (EgyDeadPrefs, Cloudflare
// parts only): persists the solver's Cloudflare cookie snapshot, scoped to
// origin + User-Agent, across plugin/app reloads.

package com.livecamrips

import android.content.Context
import android.content.SharedPreferences

object LiveCamPrefs {
    private const val FILE_NAME = "livecamrips_prefs"
    private const val KEY_CF_CLEARANCE = "cf_clearance"
    private const val KEY_SAVED_COOKIE_HEADER = "saved_cookie_header"
    private const val KEY_CF_UA = "cf_ua"
    private const val KEY_CF_DOMAIN_ORIGIN = "cf_domain_origin"

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    var appContext: Context? = null
        private set

    fun init(context: Context) {
        appContext = context.applicationContext
        if (prefs == null) {
            prefs = appContext?.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
        }
    }

    /**
     * Returns the last verified Cloudflare cookie snapshot only when it has complete origin/UA
     * metadata. Incomplete legacy values are discarded rather than replayed blindly.
     */
    internal fun savedCloudflareSession(): CachedLiveCamSession? {
        val currentPrefs = prefs ?: return null
        val header = currentPrefs.getString(KEY_SAVED_COOKIE_HEADER, null)
        val origin = currentPrefs.getString(KEY_CF_DOMAIN_ORIGIN, null)
        val userAgent = currentPrefs.getString(KEY_CF_UA, null)
        val savedClearance = currentPrefs.getString(KEY_CF_CLEARANCE, null)
        val session = LiveCamCookieSession.createSession(header, origin, userAgent)
        if (session == null || LiveCamCookieSession.clearanceValue(session.cookieHeader) != savedClearance) {
            if (header != null || origin != null || userAgent != null || savedClearance != null) {
                clearStoredCookieCredentials()
            }
            return null
        }
        return session
    }

    /** Persist only Cloudflare cookies; the response remains the authority on whether they expire. */
    internal fun saveCloudflareSession(cookieHeader: String, origin: String, userAgent: String): Boolean {
        val currentPrefs = prefs ?: return false
        val session = LiveCamCookieSession.createSession(cookieHeader, origin, userAgent) ?: return false
        val clearance = LiveCamCookieSession.clearanceValue(session.cookieHeader) ?: return false
        return runCatching {
            currentPrefs.edit()
                .putString(KEY_CF_CLEARANCE, clearance)
                .putString(KEY_SAVED_COOKIE_HEADER, session.cookieHeader)
                .putString(KEY_CF_UA, session.userAgent)
                .putString(KEY_CF_DOMAIN_ORIGIN, session.domainOrigin)
                .commit()
        }.getOrDefault(false)
    }

    /** Removes the stored Cloudflare session snapshot. */
    fun clearStoredCookieCredentials() {
        prefs?.edit()
            ?.remove(KEY_CF_CLEARANCE)
            ?.remove(KEY_SAVED_COOKIE_HEADER)
            ?.remove(KEY_CF_UA)
            ?.remove(KEY_CF_DOMAIN_ORIGIN)
            ?.apply()
    }
}
