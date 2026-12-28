package com.apkupdateross.util

import android.webkit.CookieManager
import com.apkupdateross.prefs.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

class FourPdaSession(
    private val prefs: Prefs
) {
    private val _loggedInUserId = MutableStateFlow(readValidUserId())
    val loggedInUserId: StateFlow<String> = _loggedInUserId.asStateFlow()

    private fun readValidUserId(): String {
        val cookies = prefs.fourPdaCookies.get()
        if (!hasValidFourPdaSession(cookies)) return ""
        return prefs.fourPdaUserId.get().ifBlank { extractFourPdaMemberId(cookies).orEmpty() }
    }

    fun isLoggedIn(): Boolean = hasValidFourPdaSession(prefs.fourPdaCookies.get())

    fun saveSession(cookies: String, memberId: String? = null, userAgent: String? = null) {
        val cleanCookies = cookies.trim()
        val resolvedId = memberId?.trim()?.takeIf { it.isNotEmpty() && it != "0" }
            ?: extractFourPdaMemberId(cleanCookies).orEmpty()
        prefs.fourPdaCookies.put(cleanCookies)
        prefs.fourPdaUserId.put(resolvedId)
        val cleanUa = userAgent?.trim().orEmpty()
        if (cleanUa.isNotEmpty()) {
            prefs.fourPdaUserAgent.put(cleanUa)
        }
        _loggedInUserId.value = if (hasValidFourPdaSession(cleanCookies)) resolvedId else ""
    }

    fun clear(clearWebViewAuthCookies: Boolean = true) {
        prefs.fourPdaCookies.put("")
        prefs.fourPdaUserId.put("")
        prefs.fourPdaUserAgent.put("")
        _loggedInUserId.value = ""
        if (clearWebViewAuthCookies) {
            clearFourPdaAuthCookiesInWebView()
        }
    }

    fun userAgentOr(fallback: String): String =
        prefs.fourPdaUserAgent.get().trim().takeIf { it.isNotEmpty() } ?: fallback

    fun cookieHeaderFor(url: String): String? {
        if (!isFourPdaUrl(url)) return null
        val stored = prefs.fourPdaCookies.get().trim()
        return stored.takeIf { hasValidFourPdaSession(it) }
    }

    fun updateCookiesFromResponse(setCookieHeaders: List<String>) {
        if (setCookieHeaders.isEmpty()) return
        val current = prefs.fourPdaCookies.get().trim()
        val updated = applySetCookieHeaders(current, setCookieHeaders)
        if (updated != current && hasValidFourPdaSession(updated)) {
            prefs.fourPdaCookies.put(updated)
            extractFourPdaMemberId(updated)?.let { id ->
                prefs.fourPdaUserId.put(id)
                _loggedInUserId.value = id
            }
        }
    }
}

internal fun clearFourPdaAuthCookiesInWebView(onComplete: (() -> Unit)? = null) {
    val ran = runCatching {
        val cookieManager = CookieManager.getInstance()
        val targets = listOf(
            "https://4pda.to" to ".4pda.to",
            "https://4pda.to" to "4pda.to",
            "https://4pda.to/forum/" to ".4pda.to",
            "https://4pda.ru" to ".4pda.ru",
            "https://4pda.ru" to "4pda.ru"
        )
        val names = listOf("member_id", "pass_hash")
        val expirePairs = buildList {
            for ((url, domain) in targets) {
                for (name in names) {
                    add(url to "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Domain=$domain; Secure")
                    add(url to "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0; Path=/; Secure")
                }
            }
        }
        expirePairs.dropLast(1).forEach { (url, cookie) ->
            cookieManager.setCookie(url, cookie)
        }
        val (lastUrl, lastCookie) = expirePairs.last()
        cookieManager.setCookie(lastUrl, lastCookie) {
            cookieManager.flush()
            onComplete?.invoke()
        }
    }.isSuccess
    if (!ran) {
        onComplete?.invoke()
    }
}

internal fun isFourPdaUrl(url: String): Boolean {
    val parsed = url.trim().toHttpUrlOrNull() ?: return false
    if (!parsed.isHttps) return false
    val host = parsed.host.lowercase(Locale.ROOT)
    return host == "4pda.to" || host.endsWith(".4pda.to") ||
        host == "4pda.ru" || host.endsWith(".4pda.ru")
}

internal fun isAllowedFourPdaLoginNavigation(url: String?): Boolean {
    val raw = url?.trim().orEmpty()
    if (raw.isEmpty()) return false
    val parsed = raw.toHttpUrlOrNull() ?: return false
    if (!parsed.isHttps && !parsed.scheme.equals("http", ignoreCase = true)) return false
    val host = parsed.host.lowercase(Locale.ROOT)
    return host == "4pda.to" || host.endsWith(".4pda.to") ||
        host == "4pda.ru" || host.endsWith(".4pda.ru") ||
        host == "challenges.cloudflare.com" || host.endsWith(".challenges.cloudflare.com")
}

private val FOURPDA_URL_IN_TEXT_RE = Regex(
    """https?://(?:[A-Za-z0-9-]+\.)*4pda\.(?:to|ru)[^\s<>"'\)]*""",
    RegexOption.IGNORE_CASE
)

internal fun normalizeFourPdaLink(rawInput: String?): String? {
    val raw = rawInput?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val candidate = FOURPDA_URL_IN_TEXT_RE.find(raw)?.value ?: raw
    val upgraded = if (candidate.startsWith("http://", ignoreCase = true)) {
        "https://" + candidate.removePrefix("http://").removePrefix("HTTP://")
    } else if (!candidate.contains("://") && (candidate.startsWith("4pda.to/", ignoreCase = true) || candidate.startsWith("4pda.ru/", ignoreCase = true))) {
        "https://$candidate"
    } else {
        candidate
    }
    val parsed = upgraded.toHttpUrlOrNull() ?: return null
    if (!isFourPdaUrl(parsed.toString())) return null
    val normalizedHost = if (parsed.host.equals("4pda.ru", ignoreCase = true)) "4pda.to" else parsed.host
    return parsed.newBuilder()
        .scheme("https")
        .host(normalizedHost)
        .build()
        .toString()
}

internal fun isFourPdaExpiredDownloadResponse(
    httpCode: Int,
    contentType: String?,
    finalUrl: String?
): Boolean {
    if (httpCode == 401 || httpCode == 403) return true
    val lowerType = contentType.orEmpty().lowercase(Locale.ROOT)
    val isHtml = lowerType.contains("text/html") || lowerType.contains("application/xhtml")
    if (isHtml && (httpCode == 404 || httpCode in 200..299)) return true
    val lowerUrl = finalUrl.orEmpty().lowercase(Locale.ROOT)
    if (lowerUrl.contains("act=auth") || lowerUrl.contains("act=login")) return true
    return false
}

internal fun extractFourPdaMemberId(cookieHeader: String?): String? {
    val value = extractCookieValue(cookieHeader, "member_id")?.trim() ?: return null
    return value.takeIf { it.isNotEmpty() && it != "0" && it.all(Char::isDigit) }
}

internal fun hasValidFourPdaSession(cookieHeader: String?): Boolean {
    val memberId = extractFourPdaMemberId(cookieHeader) ?: return false
    val passHash = extractCookieValue(cookieHeader, "pass_hash")?.trim().orEmpty()
    return memberId.isNotEmpty() &&
        passHash.length >= 8 &&
        !passHash.equals("deleted", ignoreCase = true)
}

internal fun applySetCookieHeaders(
    currentCookieHeader: String?,
    setCookieHeaders: List<String>
): String {
    val cookies = linkedMapOf<String, String>()
    currentCookieHeader.orEmpty().split(';').forEach { raw ->
        val trimmed = raw.trim()
        val sep = trimmed.indexOf('=')
        if (sep > 0) {
            val name = trimmed.substring(0, sep).trim()
            if (name.isNotEmpty()) {
                cookies[name.lowercase(Locale.ROOT)] = "$name=${trimmed.substring(sep + 1).trim()}"
            }
        }
    }
    setCookieHeaders.forEach { header ->
        val parts = header.split(';')
        val nameValue = parts.firstOrNull()?.trim().orEmpty()
        val sep = nameValue.indexOf('=')
        if (sep <= 0) return@forEach
        val name = nameValue.substring(0, sep).trim()
        val value = nameValue.substring(sep + 1).trim()
        if (name.isEmpty()) return@forEach

        val attrs = parts.drop(1).map { it.trim().lowercase(Locale.ROOT) }
        val expiredByMaxAge = attrs.any { attr ->
            attr.startsWith("max-age=") && (attr.substringAfter('=').trim().toLongOrNull() ?: 1L) <= 0L
        }
        val expiredByDate = attrs.any { attr ->
            attr.startsWith("expires=") && attr.contains("1970")
        }
        val deleted = value.isEmpty() || value.equals("deleted", ignoreCase = true)

        if (expiredByMaxAge || expiredByDate || deleted) {
            cookies.remove(name.lowercase(Locale.ROOT))
        } else {
            cookies[name.lowercase(Locale.ROOT)] = "$name=$value"
        }
    }
    return cookies.values.joinToString("; ")
}
