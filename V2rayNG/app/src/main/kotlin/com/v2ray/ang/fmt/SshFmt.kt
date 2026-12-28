package com.v2ray.ang.fmt

import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.PluginBeans
import com.v2ray.ang.dto.ServerConfig
import com.v2ray.ang.util.Utils

/**
 * SSH profile links:
 *   ssh://user:password@host:port#name
 *   ssh://user@host:port?privatekey=<base64url(PEM)>&passphrase=..&hostkey=SHA256:..#name
 * Query keys also accepted: password, pk (base64url PEM), keypass.
 */
object SshFmt {

    fun parse(str: String): ServerConfig? {
        val link = LinkUtil.parseLink(str) ?: return null
        if (link.scheme != "ssh" || link.host.isEmpty()) return null
        val (user, pass) = LinkUtil.splitUserInfo(link.userInfo)
        val config = ServerConfig.create(EConfigType.SSH)
        config.remarks = link.fragment.ifEmpty { "SSH ${link.host}" }
        config.server = link.host
        config.serverPort = (link.port ?: 22).toString()
        config.username = user.ifEmpty { link.query["user"].orEmpty() }
        config.password = pass.ifEmpty { link.query["password"].orEmpty() }
        val keyB64 = link.query["privatekey"] ?: link.query["pk"]
        if (!keyB64.isNullOrEmpty()) {
            config.sshPrivateKey = LinkUtil.decodeBase64Text(keyB64) ?: keyB64
        }
        config.sshPassphrase = link.query["passphrase"] ?: link.query["keypass"]
        config.hostKeyFingerprint = link.query["hostkey"]
        return config
    }

    fun toUri(config: ServerConfig): String {
        val userInfo = buildString {
            append(Utils.urlEncode(config.username.orEmpty()))
            if (!config.password.isNullOrEmpty()) {
                append(":")
                append(Utils.urlEncode(config.password.orEmpty()))
            }
            append("@")
        }
        val host = Utils.getIpv6Address(config.server.orEmpty())
        val query = LinkUtil.buildQuery(
            listOf(
                "privatekey" to config.sshPrivateKey?.let { LinkUtil.encodeBase64Url(it) },
                "passphrase" to config.sshPassphrase,
                "hostkey" to config.hostKeyFingerprint
            )
        )
        return "$userInfo$host:${config.serverPort ?: "22"}$query#${Utils.urlEncode(config.remarks)}"
    }

    fun toNativeConfig(config: ServerConfig, socksPort: Int): PluginBeans.SshBean {
        return PluginBeans.SshBean(
            listen = "127.0.0.1:$socksPort",
            server = config.server.orEmpty(),
            port = config.serverPort?.toIntOrNull() ?: 22,
            user = config.username.orEmpty(),
            password = config.password?.ifEmpty { null },
            privateKey = config.sshPrivateKey?.ifEmpty { null },
            passphrase = config.sshPassphrase?.ifEmpty { null },
            hostKey = config.hostKeyFingerprint?.ifEmpty { null }
        )
    }
}
