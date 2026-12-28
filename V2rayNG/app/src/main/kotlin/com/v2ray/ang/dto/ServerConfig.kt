package com.v2ray.ang.dto

import com.v2ray.ang.AppConfig.TAG_AGENT
import com.v2ray.ang.AppConfig.TAG_BLOCKED
import com.v2ray.ang.AppConfig.TAG_DIRECT
import com.v2ray.ang.util.Utils

data class ServerConfig(
        val configVersion: Int = 3,
        val configType: EConfigType,
        var subscriptionId: String = "",
        val addedTime: Long = System.currentTimeMillis(),
        var remarks: String = "",
        val outboundBean: V2rayConfig.OutboundBean? = null,
        var fullConfig: V2rayConfig? = null,
        // Mod2 per-profile extras (nullable: old stored JSON has no key,
        // gson constructor-bypass gives null = follow global / no extra)
        var muxState: Int? = null,
        var xhttpExtra: String? = null,
        // Mod3/Mod4 plugin profile fields (sidecar types: Hysteria1/2,
        // WireGuard, AmneziaWG, SSH, DNSTT, Slipstream). Flat nullable
        // fields mirroring the 1.9.39 Mod line ProfileItem names so the
        // fmt parsers port directly. outboundBean.servers[0] mirrors
        // server/serverPort/password for list/tcping/share plumbing.
        var server: String? = null,
        var serverPort: String? = null,
        var password: String? = null,
        var username: String? = null,
        var method: String? = null,
        var security: String? = null,
        var sni: String? = null,
        var alpn: String? = null,
        var fingerPrint: String? = null,
        var insecure: Boolean? = null,
        var publicKey: String? = null,
        var secretKey: String? = null,
        var preSharedKey: String? = null,
        var localAddress: String? = null,
        var reserved: String? = null,
        var mtu: Int? = null,
        var dns: String? = null,
        var allowedIps: String? = null,
        var persistentKeepalive: Int? = null,
        var awgJc: Int? = null,
        var awgJmin: Int? = null,
        var awgJmax: Int? = null,
        var awgS1: Int? = null,
        var awgS2: Int? = null,
        var awgS3: Int? = null,
        var awgS4: Int? = null,
        var awgH1: String? = null,
        var awgH2: String? = null,
        var awgH3: String? = null,
        var awgH4: String? = null,
        var awgI1: String? = null,
        var awgI2: String? = null,
        var awgI3: String? = null,
        var awgI4: String? = null,
        var awgI5: String? = null,
        var sshPrivateKey: String? = null,
        var sshPassphrase: String? = null,
        var hostKeyFingerprint: String? = null,
        var resolverMode: String? = null,
        var resolver: String? = null,
        var innerType: String? = null,
        var congestionControl: String? = null,
        var keepAliveInterval: Int? = null,
        var cert: String? = null,
        var obfsPassword: String? = null,
        var portHopping: String? = null,
        var portHoppingInterval: String? = null,
        var pinSHA256: String? = null,
        var bandwidthDown: String? = null,
        var bandwidthUp: String? = null,
        // Hysteria1 only: udp / wechat-video / faketcp
        var hy1Protocol: String? = null
) {
    companion object {
        fun create(configType: EConfigType): ServerConfig {
            when(configType) {
                EConfigType.VMESS, EConfigType.VLESS ->
                    return ServerConfig(
                            configType = configType,
                            outboundBean = V2rayConfig.OutboundBean(
                                    protocol = configType.name.lowercase(),
                                    settings = V2rayConfig.OutboundBean.OutSettingsBean(
                                            vnext = listOf(V2rayConfig.OutboundBean.OutSettingsBean.VnextBean(
                                                    users = listOf(V2rayConfig.OutboundBean.OutSettingsBean.VnextBean.UsersBean())))),
                                    streamSettings = V2rayConfig.OutboundBean.StreamSettingsBean()))
                EConfigType.CUSTOM ->
                    return ServerConfig(configType = configType)
                EConfigType.SHADOWSOCKS, EConfigType.SOCKS, EConfigType.TROJAN,
                EConfigType.WIREGUARD, EConfigType.HYSTERIA2, EConfigType.HYSTERIA1,
                EConfigType.SSH, EConfigType.AMNEZIAWG,
                EConfigType.DNSTT, EConfigType.SLIPSTREAM ->
                    return ServerConfig(
                            configType = configType,
                            outboundBean = V2rayConfig.OutboundBean(
                                    protocol = configType.name.lowercase(),
                                    settings = V2rayConfig.OutboundBean.OutSettingsBean(
                                            servers = listOf(V2rayConfig.OutboundBean.OutSettingsBean.ServersBean())),
                                    streamSettings = V2rayConfig.OutboundBean.StreamSettingsBean()))
            }
        }

        /** Sidecar profile types (native lib*.so + loopback SOCKS). */
        fun isPluginType(configType: EConfigType): Boolean =
                configType == EConfigType.HYSTERIA2 || configType == EConfigType.HYSTERIA1 ||
                configType == EConfigType.SSH || configType == EConfigType.WIREGUARD ||
                configType == EConfigType.AMNEZIAWG || configType == EConfigType.DNSTT ||
                configType == EConfigType.SLIPSTREAM
    }

    fun isPluginProfile(): Boolean = isPluginType(configType)

    /** Mirror flat plugin fields into outboundBean.servers[0] so list,
     *  tcping, reselect-compare and domain/port plumbing keep working. */
    fun syncPluginOutbound() {
        val srv = outboundBean?.settings?.servers?.getOrNull(0) ?: return
        srv.address = server.orEmpty()
        srv.port = serverPort?.toIntOrNull() ?: 0
        srv.password = password.orEmpty()
        if (!method.isNullOrEmpty()) srv.method = method!!
    }

    fun getServerAddressAndPort(): String =
            Utils.getIpv6Address(server.orEmpty()) + ":" + serverPort

    fun getProxyOutbound(): V2rayConfig.OutboundBean? {
        if (configType != EConfigType.CUSTOM) {
            return outboundBean
        }
        return fullConfig?.getProxyOutbound()
    }

    fun getAllOutboundTags(): MutableList<String> {
        if (configType != EConfigType.CUSTOM) {
            return mutableListOf(TAG_AGENT, TAG_DIRECT, TAG_BLOCKED)
        }
        fullConfig?.let { config ->
            return config.outbounds.map { it.tag }.toMutableList()
        }
        return mutableListOf()
    }

    fun getV2rayPointDomainAndPort(): String {
        if (isPluginProfile()) {
            val address = server.orEmpty()
            return if (Utils.isIpv6Address(address)) {
                String.format("[%s]:%s", address, serverPort)
            } else {
                String.format("%s:%s", address, serverPort)
            }
        }
        val address = getProxyOutbound()?.getServerAddress().orEmpty()
        val port = getProxyOutbound()?.getServerPort()
        return if (Utils.isIpv6Address(address)) {
            String.format("[%s]:%s", address, port)
        } else {
            String.format("%s:%s", address, port)
        }
    }
}
