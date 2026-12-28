package com.v2ray.ang.dto

/**
 * JSON configs handed to the mod plugin sidecars (libssh, libawg,
 * libdnstt, libslipstream). Field names must match the Go structs
 * under mod-plugins/cmd/.
 */
object PluginBeans {

    data class SshBean(
        val listen: String,
        val server: String,
        val port: Int,
        val user: String,
        val password: String? = null,
        val privateKey: String? = null,
        val passphrase: String? = null,
        val hostKey: String? = null
    )

    data class AwgBean(
        val listen: String,
        val privateKey: String,
        val publicKey: String,
        val presharedKey: String? = null,
        val endpoint: String,
        val addresses: List<String>,
        val dns: List<String>? = null,
        val mtu: Int? = null,
        val allowedIps: List<String>? = null,
        val keepalive: Int? = null,
        val reserved: List<Int>? = null,
        val jc: Int? = null,
        val jmin: Int? = null,
        val jmax: Int? = null,
        val s1: Int? = null,
        val s2: Int? = null,
        val s3: Int? = null,
        val s4: Int? = null,
        val h1: String? = null,
        val h2: String? = null,
        val h3: String? = null,
        val h4: String? = null,
        val i1: String? = null,
        val i2: String? = null,
        val i3: String? = null,
        val i4: String? = null,
        val i5: String? = null
    )

    data class InnerBean(
        val type: String,
        val user: String? = null,
        val password: String? = null,
        val privateKey: String? = null,
        val passphrase: String? = null,
        val method: String? = null,
        val hostKey: String? = null
    )

    data class DnsttBean(
        val listen: String,
        val domain: String,
        val pubkey: String,
        val resolverMode: String,
        val resolver: String,
        val inner: InnerBean
    )

    data class SlipstreamBean(
        val listen: String,
        val domain: String,
        val resolvers: List<String>,
        val congestion: String? = null,
        val keepAliveMs: Int? = null,
        val cert: String? = null,
        val inner: InnerBean
    )
}
