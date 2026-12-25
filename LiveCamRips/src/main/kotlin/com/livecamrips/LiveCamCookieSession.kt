// Adapted from mehdigm4life/mehdigm-stream EgyDead (EgyDeadCookieSession):
// pure helpers for keeping a Cloudflare cookie snapshot scoped to its
// origin and User-Agent, so a clearance obtained in the solver WebView is
// only replayed later under exactly the same conditions.

package com.livecamrips

import java.net.URI

internal data class LiveCamCookiePair(
    val name: String,
    val value: String,
)

internal data class CachedLiveCamSession(
    val cookieHeader: String,
    val domainOrigin: String,
    val userAgent: String,
) {
    fun matches(targetUrl: String?, activeUserAgent: String?): Boolean =
        LiveCamCookieSession.matchesOrigin(domainOrigin, targetUrl) &&
            !activeUserAgent.isNullOrBlank() && userAgent == activeUserAgent
}

/** Pure helpers for keeping a LiveCamRips Cloudflare cookie snapshot scoped to its origin and UA. */
internal object LiveCamCookieSession {
    fun parseCookieHeader(header: String?): List<LiveCamCookiePair> {
        if (header.isNullOrBlank()) return emptyList()
        val cookies = LinkedHashMap<String, LiveCamCookiePair>()
        header.split(';').forEach { rawPair ->
            val separator = rawPair.indexOf('=')
            if (separator <= 0) return@forEach
            val name = rawPair.substring(0, separator).trim()
            val value = rawPair.substring(separator + 1).trim()
            if (name.isBlank() || value.isBlank() || name.any { it.isWhitespace() || it == ';' }) {
                return@forEach
            }
            cookies[name.lowercase()] = LiveCamCookiePair(name, value)
        }
        return cookies.values.toList()
    }

    fun cloudflareCookieHeader(header: String?): String? {
        val cookies = parseCookieHeader(header).filter { isCloudflareCookie(it.name) }
        if (cookies.none { it.name.equals("cf_clearance", ignoreCase = true) }) return null
        return cookies.joinToString("; ") { "${it.name}=${it.value}" }
    }

    fun createSession(
        cookieHeader: String?,
        rawOrigin: String?,
        userAgent: String?,
    ): CachedLiveCamSession? {
        val cloudflareCookies = cloudflareCookieHeader(cookieHeader) ?: return null
        val origin = normalizeOrigin(rawOrigin) ?: return null
        val ua = userAgent?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return CachedLiveCamSession(cloudflareCookies, origin, ua)
    }

    fun clearanceValue(header: String?): String? =
        parseCookieHeader(header)
            .firstOrNull { it.name.equals("cf_clearance", ignoreCase = true) }
            ?.value

    fun mergeCookieHeaders(vararg headers: String?): String? {
        val cookies = LinkedHashMap<String, LiveCamCookiePair>()
        headers.forEach { header ->
            parseCookieHeader(header).forEach { pair ->
                cookies[pair.name.lowercase()] = pair
            }
        }
        return cookies.values
            .takeIf { it.isNotEmpty() }
            ?.joinToString("; ") { "${it.name}=${it.value}" }
    }

    fun normalizeOrigin(rawUrl: String?): String? {
        val value = rawUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val parsed = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase()?.takeIf { it == "http" || it == "https" } ?: return null
        val host = parsed.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val port = parsed.port.takeIf {
            it != -1 && !((scheme == "https" && it == 443) || (scheme == "http" && it == 80))
        }?.let { ":$it" }.orEmpty()
        return "$scheme://$host$port"
    }

    fun matchesOrigin(savedOrigin: String?, targetUrl: String?): Boolean {
        val saved = normalizeOrigin(savedOrigin) ?: return false
        val target = normalizeOrigin(targetUrl) ?: return false
        return saved.equals(target, ignoreCase = true)
    }

    internal fun isCloudflareCookie(name: String): Boolean {
        val normalized = name.lowercase()
        return normalized == "cf_clearance" || normalized.startsWith("__cf") ||
            normalized.startsWith("cf_") || normalized == "__cfruid"
    }
}
