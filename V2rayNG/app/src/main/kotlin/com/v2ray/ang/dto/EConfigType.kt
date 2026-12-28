package com.v2ray.ang.dto

enum class EConfigType(val value: Int, val protocolScheme: String) {
    VMESS(1, "vmess://"),
    CUSTOM(2, ""),
    SHADOWSOCKS(3, "ss://"),
    SOCKS(4, "socks://"),
    VLESS(5, "vless://"),
    TROJAN(6, "trojan://"),
    WIREGUARD(7, "wireguard://"),
    // 8 was TUIC upstream, 10 is HTTP in the 1.9.39 Mod line: both
    // left as gaps so values stay aligned and never renumbered.
    HYSTERIA2(9, "hysteria2://"),
    SSH(11, "ssh://"),
    AMNEZIAWG(12, "awg://"),
    DNSTT(13, "dnst://"),
    SLIPSTREAM(14, "dnst://"),
    HYSTERIA1(15, "hysteria://");

    companion object {
        fun fromInt(value: Int) = values().firstOrNull { it.value == value }
    }
}
