package com.v2ray.ang.dto

import android.text.TextUtils
import com.google.gson.GsonBuilder
import com.google.gson.JsonPrimitive
import com.google.gson.JsonSerializationContext
import com.google.gson.JsonSerializer
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import java.lang.reflect.Type

data class V2rayConfig(
        var stats: Any? = null,
        val log: LogBean,
        var policy: PolicyBean?,
        val inbounds: ArrayList<InboundBean>,
        var outbounds: ArrayList<OutboundBean>,
        var dns: DnsBean,
        val routing: RoutingBean,
        val api: Any? = null,
        val transport: Any? = null,
        val reverse: Any? = null,
        var fakedns: Any? = null,
        val browserForwarder: Any? = null) {
    companion object {
        const val DEFAULT_PORT = 443
        const val DEFAULT_SECURITY = "auto"
        const val DEFAULT_LEVEL = 8
        const val DEFAULT_NETWORK = "tcp"

        const val TLS = "tls"
        const val XTLS = "xtls"
        const val REALITY = "reality"
        const val HTTP = "http"
    }

    data class LogBean(val access: String,
                       val error: String,
                       var loglevel: String?,
                       val dnsLog: Boolean? = null)

    data class InboundBean(
            var tag: String,
            var port: Int,
            var protocol: String,
            var listen: String? = null,
            val settings: Any? = null,
            val sniffing: SniffingBean?,
            val streamSettings: Any? = null,
            val allocate: Any? = null) {

        data class InSettingsBean(val auth: String? = null,
                                  val udp: Boolean? = null,
                                  val userLevel: Int? = null,
                                  val address: String? = null,
                                  val port: Int? = null,
                                  val network: String? = null)

        data class SniffingBean(var enabled: Boolean,
                                val destOverride: ArrayList<String>,
                                val metadataOnly: Boolean? = null)
    }

    data class OutboundBean(val tag: String = "proxy",
                            var protocol: String,
                            var settings: OutSettingsBean? = null,
                            var streamSettings: StreamSettingsBean? = null,
                            val proxySettings: Any? = null,
                            val sendThrough: String? = null,
                            var mux: MuxBean? = MuxBean(false)) {

        data class OutSettingsBean(var vnext: List<VnextBean>? = null,
                                   var servers: List<ServersBean>? = null,
                /*Blackhole*/
                                   var response: Response? = null,
                /*DNS*/
                                   val network: String? = null,
                                   val address: Any? = null,
                                   val port: Int? = null,
                /*Freedom*/
                                   var domainStrategy: String? = null,
                                   val redirect: String? = null,
                                   val userLevel: Int? = null,
                /*Loopback*/
                                   val inboundTag: String? = null,
                /*Wireguard*/
                                   val secretKey: String? = null,
                                   val peers: List<WireGuardBean>? = null,
        ) {

            data class VnextBean(var address: String = "",
                                 var port: Int = DEFAULT_PORT,
                                 var users: List<UsersBean>) {

                data class UsersBean(var id: String = "",
                                     var alterId: Int? = null,
                                     var security: String = DEFAULT_SECURITY,
                                     var level: Int = DEFAULT_LEVEL,
                                     var encryption: String? = null,
                                     var flow: String? = null)
            }

            data class ServersBean(var address: String = "",
                                   var method: String = "chacha20-poly1305",
                                   var ota: Boolean = false,
                                   var password: String = "",
                                   var port: Int = DEFAULT_PORT,
                                   var level: Int = DEFAULT_LEVEL,
                                   val email: String? = null,
                                   var flow: String? = null,
                                   val ivCheck: Boolean? = null,
                                   var users: List<SocksUsersBean>? = null) {


                data class SocksUsersBean(var user: String = "",
                                          var pass: String = "",
                                          var level: Int = DEFAULT_LEVEL)
            }

            data class Response(var type: String)

            data class WireGuardBean(var publicKey: String = "",
                                     var endpoint: String = "")
        }

        data class StreamSettingsBean(var network: String = DEFAULT_NETWORK,
                                      var security: String = "",
                                      var tcpSettings: TcpSettingsBean? = null,
                                      var kcpSettings: KcpSettingsBean? = null,
                                      var wsSettings: WsSettingsBean? = null,
                                      var httpSettings: HttpSettingsBean? = null,
                                      var tlsSettings: TlsSettingsBean? = null,
                                      var quicSettings: QuicSettingBean? = null,
                                      var xtlsSettings: TlsSettingsBean? = null,
                                      var grpcSettings: GrpcSettingsBean? = null,
                                      var httpupgradeSettings: HttpUpgradeSettingsBean? = null,
                                      var xhttpSettings: XhttpSettingsBean? = null,
                                      var realitySettings: RealitySettingsBean? = null,
                                      val dsSettings: Any? = null,
                                      val sockopt: Any? = null
        ) {

            data class TcpSettingsBean(var header: HeaderBean = HeaderBean(),
                                       val acceptProxyProtocol: Boolean? = null) {
                data class HeaderBean(var type: String = "none",
                                      var request: RequestBean? = null,
                                      var response: Any? = null) {
                    data class RequestBean(var path: List<String> = ArrayList(),
                                           var headers: HeadersBean = HeadersBean(),
                                           val version: String? = null,
                                           val method: String? = null) {
                        data class HeadersBean(var Host: List<String> = ArrayList(),
                                               @SerializedName("User-Agent")
                                               val userAgent: List<String>? = null,
                                               @SerializedName("Accept-Encoding")
                                               val acceptEncoding: List<String>? = null,
                                               val Connection: List<String>? = null,
                                               val Pragma: String? = null)
                    }
                }
            }

            data class KcpSettingsBean(var mtu: Int = 1350,
                                       var tti: Int = 50,
                                       var uplinkCapacity: Int = 12,
                                       var downlinkCapacity: Int = 100,
                                       var congestion: Boolean = false,
                                       var readBufferSize: Int = 1,
                                       var writeBufferSize: Int = 1,
                                       var header: HeaderBean = HeaderBean(),
                                       var seed: String? = null) {
                data class HeaderBean(var type: String = "none")
            }

            data class WsSettingsBean(var path: String = "",
                                      var headers: HeadersBean = HeadersBean(),
                                      val maxEarlyData: Int? = null,
                                      val useBrowserForwarding: Boolean? = null,
                                      val acceptProxyProtocol: Boolean? = null) {
                data class HeadersBean(var Host: String = "")
            }

            data class HttpSettingsBean(var host: List<String> = ArrayList(),
                                        var path: String = "")

            data class TlsSettingsBean(var allowInsecure: Boolean = false,
                                       var serverName: String = "",
                                       var alpn: List<String>? = null,
                                       val minVersion: String? = null,
                                       val maxVersion: String? = null,
                                       val preferServerCipherSuites: Boolean? = null,
                                       val cipherSuites: String? = null,
                                       var fingerprint: String? = null,
                                       val certificates: List<Any>? = null,
                                       val disableSystemRoot: Boolean? = null,
                                       val enableSessionResumption: Boolean? = null)

            data class QuicSettingBean(var security: String = "none",
                                       var key: String = "",
                                       var header: HeaderBean = HeaderBean()) {
                data class HeaderBean(var type: String = "none")
            }

            data class GrpcSettingsBean(var serviceName: String = "",
                                        var multiMode: Boolean? = null,
                                        var authority: String? = null,
                                        var idle_timeout: Int? = null,
                                        var health_check_timeout: Int? = null)

            data class HttpUpgradeSettingsBean(var path: String = "/",
                                               var host: String = "",
                                               val acceptProxyProtocol: Boolean? = null)

            // extra is parsed from ServerConfig.xhttpExtra (raw string)
            // at config-gen time only; never stored as an object here.
            data class XhttpSettingsBean(var path: String = "/",
                                         var host: String = "",
                                         var mode: String? = null,
                                         var extra: Any? = null)

            /**
             * Mod2 Reality settings: ONLY these five fields, ever.
             * Structurally cannot emit allowInsecure/alpn/show, which
             * inside realitySettings was the prime EOF suspect in the
             * 1.9.39 Mod line.
             */
            data class RealitySettingsBean(var serverName: String? = null,
                                           var fingerprint: String? = null,
                                           var publicKey: String? = null,
                                           var shortId: String? = null,
                                           var spiderX: String? = null)

            fun populateTransportSettings(transport: String, headerType: String?, host: String?, path: String?, seed: String?,
                                          quicSecurity: String?, key: String?, mode: String?, serviceName: String?,
                                          authority: String? = null, xhttpMode: String? = null): String {
                var sni = ""
                network = if (transport == "splithttp") "xhttp" else transport
                // Clear stale transport beans so switching transport in
                // the form never emits the previous transport settings.
                tcpSettings = null
                kcpSettings = null
                wsSettings = null
                httpSettings = null
                quicSettings = null
                grpcSettings = null
                httpupgradeSettings = null
                xhttpSettings = null
                when (network) {
                    "tcp" -> {
                        val tcpSetting = TcpSettingsBean()
                        if (headerType == HTTP) {
                            tcpSetting.header.type = HTTP
                            if (!TextUtils.isEmpty(host) || !TextUtils.isEmpty(path)) {
                                val requestObj = TcpSettingsBean.HeaderBean.RequestBean()
                                requestObj.headers.Host = (host ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
                                requestObj.path = (path ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
                                tcpSetting.header.request = requestObj
                                sni = requestObj.headers.Host.getOrNull(0) ?: sni
                            }
                        } else {
                            tcpSetting.header.type = "none"
                            sni = host ?: ""
                        }
                        tcpSettings = tcpSetting
                    }
                    "kcp" -> {
                        val kcpsetting = KcpSettingsBean()
                        kcpsetting.header.type = headerType ?: "none"
                        if (seed.isNullOrEmpty()) {
                            kcpsetting.seed = null
                        } else {
                            kcpsetting.seed = seed
                        }
                        kcpSettings = kcpsetting
                    }
                    "ws" -> {
                        val wssetting = WsSettingsBean()
                        wssetting.headers.Host = host ?: ""
                        sni = wssetting.headers.Host
                        wssetting.path = path ?: "/"
                        wsSettings = wssetting
                    }
                    "h2", "http" -> {
                        network = "h2"
                        val h2Setting = HttpSettingsBean()
                        h2Setting.host = (host ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        sni = h2Setting.host.getOrNull(0) ?: sni
                        h2Setting.path = path ?: "/"
                        httpSettings = h2Setting
                    }
                    "quic" -> {
                        val quicsetting = QuicSettingBean()
                        quicsetting.security = quicSecurity ?: "none"
                        quicsetting.key = key ?: ""
                        quicsetting.header.type = headerType ?: "none"
                        quicSettings = quicsetting
                    }
                    "grpc" -> {
                        val grpcSetting = GrpcSettingsBean()
                        grpcSetting.multiMode = mode == "multi"
                        grpcSetting.serviceName = serviceName ?: ""
                        grpcSetting.authority = authority?.takeIf { it.isNotBlank() }
                        grpcSetting.idle_timeout = 60
                        grpcSetting.health_check_timeout = 20
                        sni = grpcSetting.authority ?: host ?: ""
                        grpcSettings = grpcSetting
                    }
                    "httpupgrade" -> {
                        val setting = HttpUpgradeSettingsBean()
                        setting.host = host ?: ""
                        sni = setting.host
                        setting.path = if (path.isNullOrEmpty()) "/" else path
                        httpupgradeSettings = setting
                    }
                    "xhttp" -> {
                        val setting = XhttpSettingsBean()
                        setting.host = host ?: ""
                        sni = setting.host
                        setting.path = if (path.isNullOrEmpty()) "/" else path
                        setting.mode = xhttpMode?.takeIf { it.isNotBlank() }
                            ?: mode?.takeIf { it.isNotBlank() } ?: "auto"
                        xhttpSettings = setting
                    }
                }
                return sni
            }

            fun populateTlsSettings(streamSecurity: String, allowInsecure: Boolean, sni: String, fingerprint: String?, alpns: String?,
                                    publicKey: String? = null, shortId: String? = null, spiderX: String? = null) {
                // Old xtls profiles map to tls (core dropped xtls security;
                // Vision flow is preserved separately on the user/server).
                security = when (streamSecurity.lowercase()) {
                    TLS, XTLS -> TLS
                    REALITY -> REALITY
                    else -> ""
                }
                when (security) {
                    TLS -> {
                        tlsSettings = TlsSettingsBean(
                            allowInsecure = allowInsecure,
                            serverName = sni,
                            fingerprint = fingerprint?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
                            alpn = if (alpns.isNullOrEmpty()) null else alpns.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        )
                        xtlsSettings = null
                        realitySettings = null
                    }
                    REALITY -> {
                        // allowInsecure/alpn are TLS-only and are never
                        // emitted here; fingerprint defaults to chrome.
                        tlsSettings = null
                        xtlsSettings = null
                        realitySettings = RealitySettingsBean(
                            // Normalize: SNI case/trailing dot, pbk to
                            // raw base64url (core RawURLEncoding rejects
                            // +/= padded forms), spx percent-decoded once.
                            serverName = sni.trim().lowercase().trimEnd('.').takeIf { it.isNotBlank() },
                            fingerprint = fingerprint?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: "chrome",
                            publicKey = publicKey?.trim()?.trimEnd('=')?.replace('+', '-')?.replace('/', '_')?.takeIf { it.isNotEmpty() },
                            shortId = shortId?.trim()?.takeIf { it.isNotEmpty() },
                            spiderX = spiderX?.let { if (it.contains("%")) try { java.net.URLDecoder.decode(it, "UTF-8") } catch (e: Exception) { it } else it }?.takeIf { it.isNotBlank() }
                        )
                    }
                    else -> {
                        tlsSettings = null
                        xtlsSettings = null
                        realitySettings = null
                    }
                }
            }
        }

        data class MuxBean(var enabled: Boolean,
                           var concurrency: Int? = 8,
                           var xudpConcurrency: Int? = null,
                           var xudpProxyUDP443: String? = null)

        fun getServerAddress(): String? {
            if (protocol.equals(EConfigType.VMESS.name, true)
                    || protocol.equals(EConfigType.VLESS.name, true)) {
                return settings?.vnext?.get(0)?.address
            } else if (protocol.equals(EConfigType.SHADOWSOCKS.name, true)
                    || protocol.equals(EConfigType.SOCKS.name, true)
                    || protocol.equals(EConfigType.TROJAN.name, true)
                    || protocol.equals(EConfigType.WIREGUARD.name, true)
                    || protocol.equals(EConfigType.HYSTERIA2.name, true)
                    || protocol.equals(EConfigType.HYSTERIA1.name, true)
                    || protocol.equals(EConfigType.SSH.name, true)
                    || protocol.equals(EConfigType.AMNEZIAWG.name, true)
                    || protocol.equals(EConfigType.DNSTT.name, true)
                    || protocol.equals(EConfigType.SLIPSTREAM.name, true)) {
                return settings?.servers?.getOrNull(0)?.address
            }
            return null
        }

        fun getServerPort(): Int? {
            if (protocol.equals(EConfigType.VMESS.name, true)
                    || protocol.equals(EConfigType.VLESS.name, true)) {
                return settings?.vnext?.get(0)?.port
            } else if (protocol.equals(EConfigType.SHADOWSOCKS.name, true)
                    || protocol.equals(EConfigType.SOCKS.name, true)
                    || protocol.equals(EConfigType.TROJAN.name, true)
                    || protocol.equals(EConfigType.WIREGUARD.name, true)
                    || protocol.equals(EConfigType.HYSTERIA2.name, true)
                    || protocol.equals(EConfigType.HYSTERIA1.name, true)
                    || protocol.equals(EConfigType.SSH.name, true)
                    || protocol.equals(EConfigType.AMNEZIAWG.name, true)
                    || protocol.equals(EConfigType.DNSTT.name, true)
                    || protocol.equals(EConfigType.SLIPSTREAM.name, true)) {
                return settings?.servers?.getOrNull(0)?.port
            }
            return null
        }

        fun getPassword(): String? {
            if (protocol.equals(EConfigType.VMESS.name, true)
                    || protocol.equals(EConfigType.VLESS.name, true)) {
                return settings?.vnext?.get(0)?.users?.get(0)?.id
            } else if (protocol.equals(EConfigType.SHADOWSOCKS.name, true)
                    || protocol.equals(EConfigType.TROJAN.name, true)) {
                return settings?.servers?.get(0)?.password
            } else if (protocol.equals(EConfigType.SOCKS.name, true)) {
                return settings?.servers?.get(0)?.users?.get(0)?.pass
            } else if (protocol.equals(EConfigType.WIREGUARD.name, true)
                    || protocol.equals(EConfigType.HYSTERIA2.name, true)
                    || protocol.equals(EConfigType.HYSTERIA1.name, true)
                    || protocol.equals(EConfigType.SSH.name, true)
                    || protocol.equals(EConfigType.AMNEZIAWG.name, true)
                    || protocol.equals(EConfigType.DNSTT.name, true)
                    || protocol.equals(EConfigType.SLIPSTREAM.name, true)) {
                return settings?.servers?.getOrNull(0)?.password
            }
            return null
        }

        fun getSecurityEncryption(): String? {
            return when {
                protocol.equals(EConfigType.VMESS.name, true) -> settings?.vnext?.get(0)?.users?.get(0)?.security
                protocol.equals(EConfigType.VLESS.name, true) -> settings?.vnext?.get(0)?.users?.get(0)?.encryption
                protocol.equals(EConfigType.SHADOWSOCKS.name, true) -> settings?.servers?.get(0)?.method
                else -> null
            }
        }

        fun getTransportSettingDetails(): List<String>? {
            if (protocol.equals(EConfigType.VMESS.name, true)
                    || protocol.equals(EConfigType.VLESS.name, true)
                    || protocol.equals(EConfigType.TROJAN.name, true)) {
                val transport = streamSettings?.network ?: return null
                return when (transport) {
                    "tcp" -> {
                        val tcpSetting = streamSettings?.tcpSettings ?: return null
                        listOf(tcpSetting.header.type,
                                tcpSetting.header.request?.headers?.Host?.joinToString().orEmpty(),
                                tcpSetting.header.request?.path?.joinToString().orEmpty())
                    }
                    "kcp" -> {
                        val kcpSetting = streamSettings?.kcpSettings ?: return null
                        listOf(kcpSetting.header.type,
                                "",
                                kcpSetting.seed.orEmpty())
                    }
                    "ws" -> {
                        val wsSetting = streamSettings?.wsSettings ?: return null
                        listOf("",
                                wsSetting.headers.Host,
                                wsSetting.path)
                    }
                    "h2" -> {
                        val h2Setting = streamSettings?.httpSettings ?: return null
                        listOf("",
                                h2Setting.host.joinToString(),
                                h2Setting.path)
                    }
                    "quic" -> {
                        val quicSetting = streamSettings?.quicSettings ?: return null
                        listOf(quicSetting.header.type,
                                quicSetting.security,
                                quicSetting.key)
                    }
                    "grpc" -> {
                        val grpcSetting = streamSettings?.grpcSettings ?: return null
                        listOf(if (grpcSetting.multiMode == true) "multi" else "gun",
                                grpcSetting.authority.orEmpty(),
                                grpcSetting.serviceName)
                    }
                    "httpupgrade" -> {
                        val setting = streamSettings?.httpupgradeSettings ?: return null
                        listOf("",
                                setting.host,
                                setting.path)
                    }
                    "xhttp", "splithttp" -> {
                        val setting = streamSettings?.xhttpSettings ?: return null
                        listOf(setting.mode ?: "auto",
                                setting.host,
                                setting.path)
                    }
                    "http" -> {
                        val h2Setting = streamSettings?.httpSettings ?: return null
                        listOf("",
                                h2Setting.host.joinToString(),
                                h2Setting.path)
                    }
                    else -> null
                }
            }
            return null
        }
    }

    data class DnsBean(var servers: ArrayList<Any>? = null,
                       var hosts: Map<String, Any>? = null,
                       val clientIp: String? = null,
                       val disableCache: Boolean? = null,
                       val queryStrategy: String? = null,
                       val tag: String? = null
    ) {
        data class ServersBean(var address: String = "",
                               var port: Int? = null,
                               var domains: List<String>? = null,
                               var expectIPs: List<String>? = null,
                               val clientIp: String? = null)
    }

    data class RoutingBean(var domainStrategy: String,
                           var domainMatcher: String? = null,
                           var rules: ArrayList<RulesBean>,
                           val balancers: List<Any>? = null) {

        data class RulesBean(var type: String = "",
                             var ip: ArrayList<String>? = null,
                             var domain: ArrayList<String>? = null,
                             var outboundTag: String = "",
                             var balancerTag: String? = null,
                             var port: String? = null,
                             val sourcePort: String? = null,
                             val network: String? = null,
                             val source: List<String>? = null,
                             val user: List<String>? = null,
                             var inboundTag: List<String>? = null,
                             val protocol: List<String>? = null,
                             val attrs: String? = null,
                             val domainMatcher: String? = null
        )
    }

    data class PolicyBean(var levels: Map<String, LevelBean>,
                          var system: Any? = null) {
        data class LevelBean(
                var handshake: Int? = null,
                var connIdle: Int? = null,
                var uplinkOnly: Int? = null,
                var downlinkOnly: Int? = null,
                val statsUserUplink: Boolean? = null,
                val statsUserDownlink: Boolean? = null,
                var bufferSize: Int? = null)
    }

    data class FakednsBean(var ipPool: String = "198.18.0.0/15",
                           var poolSize: Int = 10000) // roughly 10 times smaller than total ip pool

    fun getProxyOutbound(): OutboundBean? {
        outbounds.forEach { outbound ->
            EConfigType.values().forEach {
                if (outbound.protocol.equals(it.name, true)) {
                    return outbound
                }
            }
        }
        return null
    }

    fun toPrettyPrinting(): String {
        return GsonBuilder()
                .setPrettyPrinting()
                .disableHtmlEscaping()
                .registerTypeAdapter( // custom serialiser is needed here since JSON by default parse number as Double, core will fail to start
                        object : TypeToken<Double>() {}.type,
                        JsonSerializer { src: Double?, _: Type?, _: JsonSerializationContext? -> JsonPrimitive(src?.toInt()) }
                )
                .create()
                .toJson(this)
    }
}
