package com.v2ray.ang.fmt

import android.util.Base64
import com.v2ray.ang.util.Utils

/**
 * Tolerant helpers for the mod protocol link formats (SSH, AmneziaWG,
 * DNSTT, Slipstream). Unlike FmtBase.getQueryParam these never crash on
 * a query parameter without '=' and treat keys case-insensitively.
 */
object LinkUtil {

    data class ParsedLink(
        val scheme: String,
        val userInfo: String?,
        val host: String,
        val port: Int?,
        val path: String,
        val query: Map<String, String>,
        val fragment: String,
        val rest: String
    )

    /** Splits "scheme://rest#fragment"; rest is returned untouched. */
    fun splitScheme(str: String): Pair<String, String>? {
        val idx = str.indexOf("://")
        if (idx <= 0) return null
        return str.substring(0, idx).lowercase() to str.substring(idx + 3)
    }

    fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        rawQuery.split("&").forEach { part ->
            if (part.isEmpty()) return@forEach
            val eq = part.indexOf('=')
            if (eq < 0) {
                map[part.lowercase()] = ""
            } else {
                map[part.substring(0, eq).lowercase()] =
                    Utils.percentDecode(part.substring(eq + 1))
            }
        }
        return map
    }

    /**
     * Parses scheme://[userinfo@]host[:port][/path][?query][#fragment]
     * without java.net.URI, which rejects several real-world links
     * (unencoded keys, underscores in hostnames, missing ports).
     */
    fun parseLink(str: String): ParsedLink? {
        val (scheme, rest0) = splitScheme(str.trim()) ?: return null
        var rest = rest0
        var fragment = ""
        val hashIdx = rest.indexOf('#')
        if (hashIdx >= 0) {
            fragment = Utils.percentDecode(rest.substring(hashIdx + 1))
            rest = rest.substring(0, hashIdx)
        }
        var query = emptyMap<String, String>()
        val qIdx = rest.indexOf('?')
        if (qIdx >= 0) {
            query = parseQuery(rest.substring(qIdx + 1))
            rest = rest.substring(0, qIdx)
        }
        var path = ""
        val slashIdx = rest.indexOf('/')
        val authority: String
        if (slashIdx >= 0) {
            authority = rest.substring(0, slashIdx)
            path = rest.substring(slashIdx)
        } else {
            authority = rest
        }
        var userInfo: String? = null
        var hostPort = authority
        val atIdx = authority.lastIndexOf('@')
        if (atIdx >= 0) {
            userInfo = authority.substring(0, atIdx)
            hostPort = authority.substring(atIdx + 1)
        }
        val (host, port) = splitHostPort(hostPort)
        return ParsedLink(scheme, userInfo, host, port, path, query, fragment, rest0)
    }

    /** "host:port", "[ipv6]:port", "host" -> (host, port?) */
    fun splitHostPort(hostPort: String): Pair<String, Int?> {
        val s = hostPort.trim()
        if (s.startsWith("[")) {
            val close = s.indexOf(']')
            if (close > 0) {
                val host = s.substring(1, close)
                val tail = s.substring(close + 1)
                val port = if (tail.startsWith(":")) tail.substring(1).toIntOrNull() else null
                return host to port
            }
        }
        val colon = s.lastIndexOf(':')
        if (colon > 0 && s.indexOf(':') == colon) {
            val port = s.substring(colon + 1).toIntOrNull()
            if (port != null) return s.substring(0, colon) to port
        }
        return s to null
    }

    /** userinfo "user:pass" (both url-encoded) -> decoded pair. */
    fun splitUserInfo(userInfo: String?): Pair<String, String> {
        if (userInfo.isNullOrEmpty()) return "" to ""
        val colon = userInfo.indexOf(':')
        return if (colon < 0) {
            Utils.percentDecode(userInfo) to ""
        } else {
            Utils.percentDecode(userInfo.substring(0, colon)) to
                Utils.percentDecode(userInfo.substring(colon + 1))
        }
    }

    /** Base64 / base64url, with or without padding, to bytes or null. */
    fun decodeBase64Bytes(text: String): ByteArray? {
        var s = text.trim().replace("\n", "").replace("\r", "").replace(" ", "")
        if (s.isEmpty()) return null
        val rem = s.length % 4
        if (rem == 1) return null
        if (rem > 0) s += "=".repeat(4 - rem)
        for (flags in listOf(Base64.URL_SAFE, 0)) {
            try {
                return Base64.decode(s, flags or Base64.NO_WRAP)
            } catch (e: Exception) {
                // try next alphabet
            }
        }
        return null
    }

    fun decodeBase64Text(text: String): String? {
        val bytes = decodeBase64Bytes(text) ?: return null
        return try {
            String(bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    fun encodeBase64Url(text: String): String {
        return Base64.encodeToString(
            text.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    fun buildQuery(params: List<Pair<String, String?>>): String {
        val parts = params
            .filter { !it.second.isNullOrEmpty() }
            .map { "${it.first}=${Utils.urlEncode(it.second.orEmpty())}" }
        return if (parts.isEmpty()) "" else "?" + parts.joinToString("&")
    }
}
