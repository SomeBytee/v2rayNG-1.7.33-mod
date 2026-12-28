package com.v2ray.ang.fmt

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.Hysteria1Bean
import com.v2ray.ang.dto.ServerConfig
import com.v2ray.ang.extension.idnHost
import com.v2ray.ang.util.MmkvManager
import com.v2ray.ang.util.Utils
import java.net.URI

/**
 * Hysteria1: hysteria://auth@host:port?peer=sni&insecure=1&upmbps=..&
 * downmbps=..&obfs=..&alpn=h3&protocol=udp#name
 * allowInsecure (insecure param) defaults ON from app settings;
 * explicit insecure=0 respected.
 */
object Hysteria1Fmt {
    fun parse(str: String): ServerConfig? {
        return try {
            val uri = URI(Utils.fixIllegalUrl(str))
            val config = ServerConfig.create(EConfigType.HYSTERIA1)
            config.remarks = Utils.percentDecode(uri.fragment.orEmpty())
            config.server = uri.idnHost
            config.serverPort = if (uri.port > 0) uri.port.toString() else "443"
            config.password = uri.userInfo.orEmpty()
            val q = FmtBase.getQueryParam(uri)
            config.sni = q["peer"] ?: q["sni"] ?: config.server
            val rawInsecure = q["insecure"] ?: q["allowInsecure"]
            config.insecure = if (rawInsecure.isNullOrBlank()) {
                MmkvManager.decodeSettingsBool(AppConfig.PREF_ALLOW_INSECURE, true)
            } else {
                rawInsecure == "1" || rawInsecure.equals("true", ignoreCase = true)
            }
            config.bandwidthUp = q["upmbps"] ?: q["up"]
            config.bandwidthDown = q["downmbps"] ?: q["down"]
            config.obfsPassword = q["obfs"]
            config.alpn = q["alpn"]
            config.hy1Protocol = q["protocol"]?.lowercase() ?: "udp"
            config.syncPluginOutbound()
            config
        } catch (e: Exception) {
            null
        }
    }

    fun toUri(config: ServerConfig): String {
        val dicQuery = HashMap<String, String>()
        config.sni?.takeIf { it.isNotEmpty() }?.let { dicQuery["peer"] = it }
        dicQuery["insecure"] = if (config.insecure == true) "1" else "0"
        config.bandwidthUp?.takeIf { it.isNotEmpty() }?.let { dicQuery["upmbps"] = it }
        config.bandwidthDown?.takeIf { it.isNotEmpty() }?.let { dicQuery["downmbps"] = it }
        config.obfsPassword?.takeIf { it.isNotEmpty() }?.let { dicQuery["obfs"] = it }
        config.alpn?.takeIf { it.isNotEmpty() }?.let { dicQuery["alpn"] = it }
        config.hy1Protocol?.takeIf { it.isNotEmpty() && it != "udp" }?.let { dicQuery["protocol"] = it }
        return FmtBase.toUri(config, config.password, dicQuery)
    }

    fun toNativeConfig(config: ServerConfig, socksPort: Int): Hysteria1Bean {
        return Hysteria1Bean(
            listen = "${AppConfig.LOOPBACK}:$socksPort",
            server = config.server.orEmpty(),
            port = config.serverPort?.toIntOrNull() ?: 443,
            auth = config.password?.takeIf { it.isNotEmpty() },
            peer = config.sni?.takeIf { it.isNotEmpty() } ?: config.server,
            insecure = config.insecure
                ?: MmkvManager.decodeSettingsBool(AppConfig.PREF_ALLOW_INSECURE, true),
            upMbps = config.bandwidthUp?.filter { it.isDigit() }?.toIntOrNull(),
            downMbps = config.bandwidthDown?.filter { it.isDigit() }?.toIntOrNull(),
            obfs = config.obfsPassword?.takeIf { it.isNotEmpty() },
            alpn = config.alpn?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() },
            protocol = config.hy1Protocol?.takeIf { it.isNotEmpty() } ?: "udp"
        )
    }
}
