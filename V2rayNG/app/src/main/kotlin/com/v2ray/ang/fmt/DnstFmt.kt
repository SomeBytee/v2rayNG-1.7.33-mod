package com.v2ray.ang.fmt

import com.google.gson.JsonParser
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.PluginBeans
import com.v2ray.ang.dto.ServerConfig
import com.v2ray.ang.util.Utils

/**
 * DNSTT and Slipstream profile links. Both tunnels forward to ONE fixed
 * server-side service, so a profile also carries the inner backend
 * (socks / ssh / shadowsocks) login that is spoken over tunnel streams.
 *
 * Imported forms:
 *  - dnst://<domain>/<dnstt|slipstream>/<socks|ssh|shadowsocks>?pubkey=..&user=..#name
 *    and the base64-JSON form dnst://<base64url(JSON)> (net2share spec)
 *  - DNSTT://<pubkey-hex>@<domain>:53?dns=<resolver>#name   (Slipstreamplus)
 *  - SLIPSTREAM://[user:pass@]<domain>:53?dns=<resolver>[,<resolver>]#name
 *  - dnstt://<domain>?pubkey=..&dns=..|doh=..|dot=..&inner=socks&user=..&password=..
 *  - slipstream://<domain>?dns=..&cc=bbr&cert=<base64url(DER)>&inner=ssh&user=..
 *
 * Export is the dnst:// human form plus documented extension params
 * (dns/doh/dot/cc/keepalive) that carry the resolver choice the spec
 * leaves out. Unknown params are ignored on import.
 */
object DnstFmt {

    private fun newProfile(type: EConfigType, domain: String, remarks: String): ServerConfig {
        val config = ServerConfig.create(type)
        config.server = domain
        config.serverPort = "53"
        config.remarks = remarks.ifEmpty {
            (if (type == EConfigType.DNSTT) "DNSTT " else "Slipstream ") + domain
        }
        config.innerType = "socks"
        config.resolverMode = "udp"
        config.resolver = "1.1.1.1:53"
        return config
    }

    private fun applyParams(config: ServerConfig, q: Map<String, String>) {
        q["pubkey"]?.let { config.publicKey = it }
        q["cert"]?.let { cert ->
            // spec: base64url(DER); store PEM for the sidecar/profile
            config.cert = LinkUtil.decodeBase64Bytes(cert)?.let { der ->
                val b64 = android.util.Base64.encodeToString(
                    der, android.util.Base64.NO_WRAP
                )
                "-----BEGIN CERTIFICATE-----\n" +
                    b64.chunked(64).joinToString("\n") +
                    "\n-----END CERTIFICATE-----"
            } ?: cert
        }
        q["user"]?.let { config.username = it }
        q["password"]?.let { config.password = it }
        q["method"]?.let { config.method = it }
        q["pk"]?.let { pk ->
            // spec: base64url of the PEM body without header/footer
            val body = LinkUtil.decodeBase64Text(pk)
            config.sshPrivateKey = if (body != null && !body.contains("PRIVATE KEY")) {
                "-----BEGIN OPENSSH PRIVATE KEY-----\n" +
                    body.chunked(70).joinToString("\n") +
                    "\n-----END OPENSSH PRIVATE KEY-----"
            } else {
                body ?: pk
            }
        }
        q["privatekey"]?.let { config.sshPrivateKey = LinkUtil.decodeBase64Text(it) ?: it }
        q["passphrase"]?.let { config.sshPassphrase = it }
        q["hostkey"]?.let { config.hostKeyFingerprint = it }
        q["inner"]?.let { config.innerType = it.lowercase() }
        q["cc"]?.let { config.congestionControl = it.lowercase() }
        q["congestion"]?.let { config.congestionControl = it.lowercase() }
        q["keepalive"]?.let { config.keepAliveInterval = it.toIntOrNull() }
        // Resolver: extension params (spec has none; it is a local choice)
        when {
            !q["doh"].isNullOrEmpty() -> {
                config.resolverMode = "doh"
                config.resolver = q["doh"]
            }
            !q["dot"].isNullOrEmpty() -> {
                config.resolverMode = "dot"
                config.resolver = withDefaultPort(q["dot"].orEmpty(), 853)
            }
            !q["dns"].isNullOrEmpty() -> {
                config.resolverMode = "udp"
                config.resolver = q["dns"]!!.split(",")
                    .joinToString(",") { withDefaultPort(it.trim(), 53) }
            }
            !q["resolver"].isNullOrEmpty() -> {
                config.resolverMode = "udp"
                config.resolver = q["resolver"]!!.split(",")
                    .joinToString(",") { withDefaultPort(it.trim(), 53) }
            }
        }
    }

    private fun withDefaultPort(addr: String, port: Int): String {
        val (_, existing) = LinkUtil.splitHostPort(addr)
        return if (existing != null) addr else "$addr:$port"
    }

    /** dnst:// both forms. */
    fun parseDnst(str: String): ServerConfig? {
        val trimmed = str.trim()
        val (_, rest) = LinkUtil.splitScheme(trimmed) ?: return null
        if (!rest.contains('/')) {
            // base64-JSON form
            val payload = rest.substringBefore('#')
            val fragment = if ('#' in rest) Utils.urlDecode(rest.substringAfter('#')) else ""
            val json = LinkUtil.decodeBase64Text(payload) ?: return null
            return parseDnstJson(json, fragment)
        }
        val link = LinkUtil.parseLink(trimmed) ?: return null
        val segments = link.path.trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.size < 2) return null
        val transport = segments[0].lowercase()
        val backend = segments[1].lowercase()
        val type = when (transport) {
            "dnstt" -> EConfigType.DNSTT
            "slipstream" -> EConfigType.SLIPSTREAM
            else -> return null // vaydns/masterdns not supported
        }
        if (backend !in listOf("socks", "ssh", "shadowsocks")) return null
        val config = newProfile(type, link.host, link.fragment)
        config.innerType = backend
        applyParams(config, link.query)
        return config
    }

    private fun parseDnstJson(json: String, fragment: String): ServerConfig? {
        val root = try {
            JsonParser.parseString(json)
        } catch (e: Exception) {
            return null
        }
        if (!root.isJsonObject) return null
        val obj = root.asJsonObject
        val transport = obj.getAsJsonObject("transport") ?: return null
        val backend = obj.getAsJsonObject("backend")
        fun str(o: com.google.gson.JsonObject?, key: String): String? =
            o?.get(key)?.takeIf { it.isJsonPrimitive }?.asString
        val type = when (str(transport, "type")?.lowercase()) {
            "dnstt" -> EConfigType.DNSTT
            "slipstream" -> EConfigType.SLIPSTREAM
            else -> return null
        }
        val domain = str(transport, "domain").orEmpty()
        if (domain.isEmpty()) return null
        val backendType = (str(backend, "type") ?: "socks").lowercase()
        if (backendType !in listOf("socks", "ssh", "shadowsocks")) return null
        val config = newProfile(type, domain, fragment.ifEmpty { str(obj, "tag").orEmpty() })
        config.innerType = backendType
        val params = HashMap<String, String>()
        str(transport, "pubkey")?.let { params["pubkey"] = it }
        str(transport, "cert")?.let { config.cert = it }
        str(transport, "resolver")?.let { params["dns"] = it }
        str(transport, "doh")?.let { params["doh"] = it }
        str(transport, "dot")?.let { params["dot"] = it }
        str(transport, "cc")?.let { params["cc"] = it }
        str(backend, "user")?.let { params["user"] = it }
        str(backend, "password")?.let { params["password"] = it }
        str(backend, "method")?.let { params["method"] = it }
        str(backend, "pk")?.let { pk ->
            // JSON form carries the full PEM
            config.sshPrivateKey = pk
        }
        applyParams(config, params)
        return config
    }

    /** DNSTT://pubkey@domain / dnstt://domain?pubkey=.. forms. */
    fun parseDnstt(str: String): ServerConfig? {
        val link = LinkUtil.parseLink(str.trim()) ?: return null
        if (link.host.isEmpty()) return null
        val config = newProfile(EConfigType.DNSTT, link.host, link.fragment)
        // Slipstreamplus form puts the pubkey hex in userinfo
        if (!link.userInfo.isNullOrEmpty() && link.query["pubkey"].isNullOrEmpty()) {
            config.publicKey = Utils.urlDecode(link.userInfo)
        }
        applyParams(config, link.query)
        if (config.publicKey.isNullOrEmpty()) return null
        return config
    }

    /** SLIPSTREAM://[user:pass@]domain / slipstream://domain forms. */
    fun parseSlipstream(str: String): ServerConfig? {
        val link = LinkUtil.parseLink(str.trim()) ?: return null
        if (link.host.isEmpty()) return null
        val config = newProfile(EConfigType.SLIPSTREAM, link.host, link.fragment)
        val (user, pass) = LinkUtil.splitUserInfo(link.userInfo)
        if (user.isNotEmpty()) config.username = user
        if (pass.isNotEmpty()) config.password = pass
        applyParams(config, link.query)
        return config
    }

    /** Export body (scheme "dnst://" is prepended by shareConfig). */
    fun toUri(config: ServerConfig): String {
        val transport = if (config.configType == EConfigType.DNSTT) "dnstt" else "slipstream"
        val backend = config.innerType?.lowercase()?.ifEmpty { "socks" } ?: "socks"
        val params = mutableListOf<Pair<String, String?>>()
        if (config.configType == EConfigType.DNSTT) {
            params.add("pubkey" to config.publicKey)
        }
        config.cert?.let { pem ->
            val der = LinkUtil.decodeBase64Bytes(
                pem.replace("-----BEGIN CERTIFICATE-----", "")
                    .replace("-----END CERTIFICATE-----", "")
            )
            if (der != null) {
                params.add(
                    "cert" to android.util.Base64.encodeToString(
                        der,
                        android.util.Base64.URL_SAFE or
                            android.util.Base64.NO_WRAP or
                            android.util.Base64.NO_PADDING
                    )
                )
            }
        }
        params.add("user" to config.username)
        params.add("password" to config.password)
        if (backend == "shadowsocks") params.add("method" to config.method)
        if (backend == "ssh") {
            config.sshPrivateKey?.let { pem ->
                val body = pem.lines()
                    .filter { !it.startsWith("-----") }
                    .joinToString("")
                params.add("pk" to LinkUtil.encodeBase64Url(body))
            }
            params.add("passphrase" to config.sshPassphrase)
            params.add("hostkey" to config.hostKeyFingerprint)
        }
        // Resolver extension params
        when (config.resolverMode?.lowercase()) {
            "doh" -> params.add("doh" to config.resolver)
            "dot" -> params.add("dot" to config.resolver)
            else -> params.add("dns" to config.resolver)
        }
        if (config.configType == EConfigType.SLIPSTREAM) {
            params.add("cc" to config.congestionControl)
            params.add("keepalive" to config.keepAliveInterval?.toString())
        }
        val query = LinkUtil.buildQuery(params)
        return "${config.server.orEmpty()}/$transport/$backend$query" +
            "#${Utils.urlEncode(config.remarks)}"
    }

    private fun innerBean(config: ServerConfig): PluginBeans.InnerBean {
        return PluginBeans.InnerBean(
            type = config.innerType?.lowercase()?.ifEmpty { "socks" } ?: "socks",
            user = config.username?.ifEmpty { null },
            password = config.password?.ifEmpty { null },
            privateKey = config.sshPrivateKey?.ifEmpty { null },
            passphrase = config.sshPassphrase?.ifEmpty { null },
            method = config.method?.ifEmpty { null },
            hostKey = config.hostKeyFingerprint?.ifEmpty { null }
        )
    }

    fun toNativeConfigDnstt(config: ServerConfig, socksPort: Int): PluginBeans.DnsttBean {
        val mode = config.resolverMode?.lowercase()?.ifEmpty { "udp" } ?: "udp"
        var resolver = config.resolver.orEmpty()
        if (mode == "udp") {
            // DNSTT uses a single UDP resolver
            resolver = withDefaultPort(resolver.split(",").first().trim(), 53)
        } else if (mode == "dot") {
            resolver = withDefaultPort(resolver.trim(), 853)
        }
        return PluginBeans.DnsttBean(
            listen = "127.0.0.1:$socksPort",
            domain = config.server.orEmpty(),
            pubkey = config.publicKey.orEmpty(),
            resolverMode = mode,
            resolver = resolver,
            inner = innerBean(config)
        )
    }

    fun toNativeConfigSlipstream(
        config: ServerConfig,
        socksPort: Int
    ): PluginBeans.SlipstreamBean {
        val resolvers = config.resolver.orEmpty().split(",")
            .map { withDefaultPort(it.trim(), 53) }
            .filter { it.isNotEmpty() }
        return PluginBeans.SlipstreamBean(
            listen = "127.0.0.1:$socksPort",
            domain = config.server.orEmpty(),
            resolvers = resolvers.ifEmpty { listOf("1.1.1.1:53") },
            congestion = config.congestionControl?.ifEmpty { null },
            keepAliveMs = config.keepAliveInterval,
            cert = config.cert?.ifEmpty { null },
            inner = innerBean(config)
        )
    }
}
