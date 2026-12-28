package com.v2ray.ang.fmt

import com.v2ray.ang.dto.ServerConfig
import com.v2ray.ang.util.Utils
import java.net.URI

/** Shared link helpers for Hysteria/WireGuard forms (1.9.39 Mod line).
 *  Query values are percent-decoded only: '+' in base64 keys survives. */
object FmtBase {
    fun toUri(config: ServerConfig, userInfo: String?, dicQuery: HashMap<String, String>?): String {
        val query = if (dicQuery != null)
            ("?" + dicQuery.toList().joinToString(
                separator = "&",
                transform = { it.first + "=" + Utils.percentEncode(it.second) }))
        else ""

        val url = String.format(
            "%s@%s:%s",
            Utils.percentEncode(userInfo ?: ""),
            Utils.getIpv6Address(config.server.orEmpty()),
            config.serverPort
        )

        return "${url}${query}#${Utils.percentEncode(config.remarks)}"
    }

    fun getQueryParam(uri: URI): Map<String, String> {
        val raw = uri.rawQuery ?: return emptyMap()
        return raw.split("&").mapNotNull {
            val eq = it.indexOf('=')
            if (eq < 0) {
                if (it.isEmpty()) null else it to ""
            } else {
                it.substring(0, eq) to Utils.percentDecode(it.substring(eq + 1))
            }
        }.toMap()
    }
}
