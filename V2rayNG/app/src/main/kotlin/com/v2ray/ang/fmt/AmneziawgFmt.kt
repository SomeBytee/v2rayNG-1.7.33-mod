package com.v2ray.ang.fmt

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.PluginBeans
import com.v2ray.ang.dto.ServerConfig
import com.v2ray.ang.util.Utils
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * AmneziaWG import/export. Supported inputs:
 *  - vpn://<base64url of a plain .conf>            (panel subscriptions)
 *  - vpn://<base64url of qCompress(JSON)>          (AmneziaVPN app export)
 *  - awg:// / amneziawg://<base64url of .conf>#name
 *  - awg://<privateKey>@host:port?publickey=..&address=..&jc=..#name
 *  - wg://host:port?private_key=..&public_key=..&jc=..#name (Throne style)
 *  - wireguard://... carrying Amnezia params (jc/s1/h1/i1/...) or a
 *    base64 .conf payload
 *  - raw .conf text with Amnezia parameters
 * Export is awg://<base64url(.conf)>#name, which round-trips everything.
 */
object AmneziawgFmt {

    private val amneziaKeys = listOf(
        "jc", "jmin", "jmax", "s1", "s2", "s3", "s4",
        "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5"
    )

    /** WG/AWG key must base64-decode to exactly 32 bytes. */
    fun isValidKey(key: String): Boolean {
        val bytes = LinkUtil.decodeBase64Bytes(key.trim()) ?: return false
        return bytes.size == 32
    }

    fun hasAmneziaParams(keys: Set<String>): Boolean =
        amneziaKeys.any { it in keys } || "enable_amnezia" in keys || "obfs" in keys

    /** Parses .conf text. Returns AWG profile, or plain WireGuard when
     *  the conf carries no Amnezia parameters. */
    fun parseConf(str: String, remarksHint: String = ""): ServerConfig? {
        val iface = LinkedHashMap<String, String>()
        val peer = LinkedHashMap<String, String>()
        var section: String? = null
        var nameComment = ""
        str.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            if (line.startsWith("#") || line.startsWith(";")) {
                if (nameComment.isEmpty() && section == null) {
                    nameComment = line.trimStart('#', ';').trim()
                }
                return@forEach
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim().lowercase()
                return@forEach
            }
            val eq = line.indexOf('=')
            if (eq <= 0) return@forEach
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            when (section) {
                "interface", "device" -> iface[key] = value
                "peer" -> peer[key] = value
            }
        }
        val privateKey = iface["privatekey"].orEmpty()
        val publicKey = peer["publickey"].orEmpty()
        if (!isValidKey(privateKey) || !isValidKey(publicKey)) return null

        val isAwg = hasAmneziaParams(iface.keys)
        val config = ServerConfig.create(
            if (isAwg) EConfigType.AMNEZIAWG else EConfigType.WIREGUARD
        )
        val endpoint = peer["endpoint"].orEmpty()
        val (host, port) = LinkUtil.splitHostPort(endpoint)
        config.server = host
        config.serverPort = port?.toString().orEmpty()
        config.remarks = remarksHint.ifEmpty { nameComment }
            .ifEmpty { if (isAwg) "AmneziaWG $host" else "WireGuard $host" }
        config.secretKey = privateKey.trim()
        config.publicKey = publicKey.trim()
        config.preSharedKey = peer["presharedkey"].orEmpty()
        config.localAddress = iface["address"].orEmpty()
        config.dns = iface["dns"]
        config.mtu = iface["mtu"]?.toIntOrNull()
        config.allowedIps = peer["allowedips"]
        config.persistentKeepalive =
            peer["persistentkeepalive"]?.substringBefore('-')?.trim()?.toIntOrNull()
        config.reserved = peer["reserved"] ?: "0,0,0"
        config.awgJc = iface["jc"]?.toIntOrNull()
        config.awgJmin = iface["jmin"]?.toIntOrNull()
        config.awgJmax = iface["jmax"]?.toIntOrNull()
        config.awgS1 = iface["s1"]?.toIntOrNull()
        config.awgS2 = iface["s2"]?.toIntOrNull()
        config.awgS3 = iface["s3"]?.toIntOrNull()
        config.awgS4 = iface["s4"]?.toIntOrNull()
        config.awgH1 = iface["h1"]
        config.awgH2 = iface["h2"]
        config.awgH3 = iface["h3"]
        config.awgH4 = iface["h4"]
        config.awgI1 = iface["i1"]
        config.awgI2 = iface["i2"]
        config.awgI3 = iface["i3"]
        config.awgI4 = iface["i4"]
        config.awgI5 = iface["i5"]
        return config
    }

    /** awg:// / amneziawg:// / wg:// / wireguard-with-amnezia links. */
    fun parseLink(str: String): ServerConfig? {
        val trimmed = str.trim()
        val (scheme, rest) = LinkUtil.splitScheme(trimmed) ?: return null
        // base64 .conf payload form: awg://<b64>#name
        val payload = rest.substringBefore('#')
        val fragment = if ('#' in rest) Utils.percentDecode(rest.substringAfter('#')) else ""
        if (!payload.contains('@') && !payload.contains('?') && !payload.contains('/')) {
            val conf = LinkUtil.decodeBase64Text(payload)
            if (conf != null && conf.contains("[Interface]", ignoreCase = true)) {
                return parseConf(conf, fragment)
            }
        }
        // query form
        val link = LinkUtil.parseLink(trimmed) ?: return null
        // Shadowrocket form: obfs=amneziawg&obfsParam=<url-encoded JSON>
        val q = HashMap(link.query)
        q["obfsparam"]?.let { raw ->
            try {
                val obj = JsonParser.parseString(raw)
                if (obj.isJsonObject) {
                    obj.asJsonObject.entrySet().forEach { (k, v) ->
                        if (v.isJsonPrimitive) q[k.lowercase()] = v.asString
                    }
                }
            } catch (e: Exception) {
                // ignore malformed obfsParam
            }
        }
        val privateKey = when {
            !link.userInfo.isNullOrEmpty() -> Utils.percentDecode(link.userInfo)
            else -> q["privatekey"] ?: q["private_key"] ?: ""
        }
        val publicKey = q["publickey"] ?: q["public_key"] ?: ""
        if (!isValidKey(privateKey) || !isValidKey(publicKey) || link.host.isEmpty()) return null
        val isAwg = scheme == "awg" || scheme == "amneziawg" ||
            hasAmneziaParams(q.keys) || q["obfs"]?.contains("amnezia", true) == true
        val config = ServerConfig.create(
            if (isAwg) EConfigType.AMNEZIAWG else EConfigType.WIREGUARD
        )
        config.remarks = link.fragment.ifEmpty { if (isAwg) "AmneziaWG ${link.host}" else "WireGuard ${link.host}" }
        config.server = link.host
        config.serverPort = (link.port ?: 51820).toString()
        config.secretKey = privateKey.trim()
        config.publicKey = publicKey.trim()
        config.preSharedKey = q["presharedkey"] ?: q["preshared_key"] ?: ""
        config.localAddress = q["address"] ?: q["local_address"] ?: q["ip"] ?: ""
        config.dns = q["dns"]
        config.mtu = q["mtu"]?.toIntOrNull()
        config.allowedIps = q["allowedips"] ?: q["allowed_ips"]
        config.persistentKeepalive =
            (q["keepalive"] ?: q["persistentkeepalive"] ?: q["persistent_keepalive"])
                ?.substringBefore('-')?.trim()?.toIntOrNull()
        config.reserved = q["reserved"] ?: "0,0,0"
        config.awgJc = q["jc"]?.toIntOrNull()
        config.awgJmin = q["jmin"]?.toIntOrNull()
        config.awgJmax = q["jmax"]?.toIntOrNull()
        config.awgS1 = q["s1"]?.toIntOrNull()
        config.awgS2 = q["s2"]?.toIntOrNull()
        config.awgS3 = q["s3"]?.toIntOrNull()
        config.awgS4 = q["s4"]?.toIntOrNull()
        config.awgH1 = q["h1"]
        config.awgH2 = q["h2"]
        config.awgH3 = q["h3"]
        config.awgH4 = q["h4"]
        config.awgI1 = q["i1"]
        config.awgI2 = q["i2"]
        config.awgI3 = q["i3"]
        config.awgI4 = q["i4"]
        config.awgI5 = q["i5"]
        return config
    }

    /** AmneziaVPN vpn:// links (plain-conf and qCompress-JSON forms). */
    fun parseVpnLink(str: String): ServerConfig? {
        val (_, rest) = LinkUtil.splitScheme(str.trim()) ?: return null
        val payload = rest.substringBefore('#')
        val fragment = if ('#' in rest) Utils.percentDecode(rest.substringAfter('#')) else ""
        val bytes = LinkUtil.decodeBase64Bytes(payload) ?: return null

        // 1) plain .conf text (what panel subscriptions emit)
        val asText = try {
            String(bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            ""
        }
        if (asText.contains("[Interface]", ignoreCase = true)) {
            return parseConf(asText, fragment)
        }
        if (asText.trimStart().startsWith("{")) {
            return parseAmneziaJson(asText, fragment)
        }
        // 2) qCompress: 4-byte big-endian length + zlib stream
        val inflated = qUncompress(bytes) ?: return null
        val innerText = try {
            String(inflated, Charsets.UTF_8)
        } catch (e: Exception) {
            return null
        }
        if (innerText.contains("[Interface]", ignoreCase = true)) {
            return parseConf(innerText, fragment)
        }
        return parseAmneziaJson(innerText, fragment)
    }

    private fun qUncompress(bytes: ByteArray): ByteArray? {
        if (bytes.size < 5) return null
        return try {
            val inflater = Inflater()
            inflater.setInput(bytes, 4, bytes.size - 4)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, n)
                }
            }
            inflater.end()
            if (out.size() == 0) null else out.toByteArray()
        } catch (e: Exception) {
            null
        }
    }

    /** AmneziaVPN JSON: containers[].awg.last_config(.config = .conf). */
    private fun parseAmneziaJson(json: String, fragment: String): ServerConfig? {
        val root = try {
            JsonParser.parseString(json)
        } catch (e: Exception) {
            return null
        }
        if (!root.isJsonObject) return null
        val obj = root.asJsonObject
        val name = fragment.ifEmpty {
            listOf("description", "name", "hostName")
                .firstNotNullOfOrNull { key ->
                    obj.get(key)?.takeIf { it.isJsonPrimitive }?.asString
                }.orEmpty()
        }
        val dns1 = obj.get("dns1")?.takeIf { it.isJsonPrimitive }?.asString ?: "1.1.1.1"
        val dns2 = obj.get("dns2")?.takeIf { it.isJsonPrimitive }?.asString ?: "1.0.0.1"

        fun confFrom(element: JsonElement?): String? {
            if (element == null) return null
            if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
                val text = element.asString
                if (text.contains("[Interface]", ignoreCase = true)) return text
                // last_config is often a JSON string containing "config"
                return try {
                    val inner = JsonParser.parseString(text)
                    if (inner.isJsonObject) {
                        inner.asJsonObject.get("config")
                            ?.takeIf { it.isJsonPrimitive }?.asString
                    } else null
                } catch (e: Exception) {
                    null
                }
            }
            if (element.isJsonObject) {
                val o = element.asJsonObject
                o.get("config")?.let { confFrom(it)?.let { c -> return c } }
                o.get("last_config")?.let { confFrom(it)?.let { c -> return c } }
            }
            return null
        }

        var conf: String? = confFrom(obj)
        if (conf == null) {
            val containers = obj.getAsJsonArray("containers")
            if (containers != null) {
                for (container in containers) {
                    if (!container.isJsonObject) continue
                    val cObj = container.asJsonObject
                    for (key in listOf("awg", "amnezia-awg", "amnezia-awg2", "wireguard", "amnezia-wireguard")) {
                        conf = confFrom(cObj.get(key))
                        if (conf != null) break
                    }
                    if (conf != null) break
                }
            }
        }
        if (conf == null) return null
        val filled = conf
            .replace("\$PRIMARY_DNS", dns1)
            .replace("\$SECONDARY_DNS", dns2)
        return parseConf(filled, name)
    }

    fun toConf(config: ServerConfig): String {
        val sb = StringBuilder()
        sb.appendLine("[Interface]")
        sb.appendLine("PrivateKey = ${config.secretKey.orEmpty()}")
        if (!config.localAddress.isNullOrEmpty()) sb.appendLine("Address = ${config.localAddress}")
        if (!config.dns.isNullOrEmpty()) sb.appendLine("DNS = ${config.dns}")
        config.mtu?.let { sb.appendLine("MTU = $it") }
        config.awgJc?.let { sb.appendLine("Jc = $it") }
        config.awgJmin?.let { sb.appendLine("Jmin = $it") }
        config.awgJmax?.let { sb.appendLine("Jmax = $it") }
        config.awgS1?.let { sb.appendLine("S1 = $it") }
        config.awgS2?.let { sb.appendLine("S2 = $it") }
        config.awgS3?.let { sb.appendLine("S3 = $it") }
        config.awgS4?.let { sb.appendLine("S4 = $it") }
        config.awgH1?.let { sb.appendLine("H1 = $it") }
        config.awgH2?.let { sb.appendLine("H2 = $it") }
        config.awgH3?.let { sb.appendLine("H3 = $it") }
        config.awgH4?.let { sb.appendLine("H4 = $it") }
        config.awgI1?.let { sb.appendLine("I1 = $it") }
        config.awgI2?.let { sb.appendLine("I2 = $it") }
        config.awgI3?.let { sb.appendLine("I3 = $it") }
        config.awgI4?.let { sb.appendLine("I4 = $it") }
        config.awgI5?.let { sb.appendLine("I5 = $it") }
        sb.appendLine()
        sb.appendLine("[Peer]")
        sb.appendLine("PublicKey = ${config.publicKey.orEmpty()}")
        if (!config.preSharedKey.isNullOrEmpty()) {
            sb.appendLine("PresharedKey = ${config.preSharedKey}")
        }
        if (!config.allowedIps.isNullOrEmpty()) sb.appendLine("AllowedIPs = ${config.allowedIps}")
        val host = Utils.getIpv6Address(config.server.orEmpty())
        sb.appendLine("Endpoint = $host:${config.serverPort.orEmpty()}")
        config.persistentKeepalive?.let { sb.appendLine("PersistentKeepalive = $it") }
        return sb.toString()
    }

    /** Export body (scheme "awg://" is prepended by shareConfig). */
    fun toUri(config: ServerConfig): String {
        return LinkUtil.encodeBase64Url(toConf(config)) +
            "#${Utils.urlEncode(config.remarks)}"
    }

    fun toNativeConfig(config: ServerConfig, socksPort: Int): PluginBeans.AwgBean {
        fun splitList(s: String?): List<String>? =
            s?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?.takeIf { it.isNotEmpty() }
        return PluginBeans.AwgBean(
            listen = "127.0.0.1:$socksPort",
            privateKey = config.secretKey.orEmpty(),
            publicKey = config.publicKey.orEmpty(),
            presharedKey = config.preSharedKey?.ifEmpty { null },
            endpoint = "${Utils.getIpv6Address(config.server.orEmpty())}:${config.serverPort.orEmpty()}",
            addresses = splitList(config.localAddress) ?: listOf("172.16.0.2/32"),
            dns = splitList(config.dns),
            mtu = config.mtu,
            allowedIps = splitList(config.allowedIps),
            keepalive = config.persistentKeepalive,
            reserved = config.reserved?.split(",")?.mapNotNull { it.trim().toIntOrNull() }
                ?.takeIf { it.any { v -> v != 0 } },
            jc = config.awgJc,
            jmin = config.awgJmin,
            jmax = config.awgJmax,
            s1 = config.awgS1,
            s2 = config.awgS2,
            s3 = config.awgS3,
            s4 = config.awgS4,
            h1 = config.awgH1?.ifEmpty { null },
            h2 = config.awgH2?.ifEmpty { null },
            h3 = config.awgH3?.ifEmpty { null },
            h4 = config.awgH4?.ifEmpty { null },
            i1 = config.awgI1?.ifEmpty { null },
            i2 = config.awgI2?.ifEmpty { null },
            i3 = config.awgI3?.ifEmpty { null },
            i4 = config.awgI4?.ifEmpty { null },
            i5 = config.awgI5?.ifEmpty { null }
        )
    }
}
