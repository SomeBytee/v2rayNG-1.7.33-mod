package com.v2ray.ang.util

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.text.TextUtils
import android.util.Log
import androidx.preference.PreferenceManager
import com.google.gson.Gson
import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.ANG_CONFIG
import com.v2ray.ang.AppConfig.HTTPS_PROTOCOL
import com.v2ray.ang.AppConfig.HTTP_PROTOCOL
import com.v2ray.ang.R
import com.v2ray.ang.dto.*
import com.v2ray.ang.dto.V2rayConfig.Companion.DEFAULT_SECURITY
import com.v2ray.ang.dto.V2rayConfig.Companion.REALITY
import com.v2ray.ang.dto.V2rayConfig.Companion.TLS
import com.v2ray.ang.util.MmkvManager.KEY_SELECTED_SERVER
import java.net.URI
import java.util.*
import com.v2ray.ang.extension.idnHost
import com.v2ray.ang.fmt.AmneziawgFmt
import com.v2ray.ang.fmt.DnstFmt
import com.v2ray.ang.fmt.Hysteria1Fmt
import com.v2ray.ang.fmt.Hysteria2Fmt
import com.v2ray.ang.fmt.SshFmt
import com.v2ray.ang.fmt.WireguardFmt

object AngConfigManager {
    private val mainStorage by lazy { MMKV.mmkvWithID(MmkvManager.ID_MAIN, MMKV.MULTI_PROCESS_MODE) }
    private val serverRawStorage by lazy { MMKV.mmkvWithID(MmkvManager.ID_SERVER_RAW, MMKV.MULTI_PROCESS_MODE) }
    private val settingsStorage by lazy { MMKV.mmkvWithID(MmkvManager.ID_SETTING, MMKV.MULTI_PROCESS_MODE) }
    private val subStorage by lazy { MMKV.mmkvWithID(MmkvManager.ID_SUB, MMKV.MULTI_PROCESS_MODE) }

    /**
     * Legacy loading config
     */
    fun migrateLegacyConfig(c: Context): Boolean? {
        try {
            val defaultSharedPreferences = PreferenceManager.getDefaultSharedPreferences(c)
            val context = defaultSharedPreferences.getString(ANG_CONFIG, "")
            if (context.isNullOrBlank()) {
                return null
            }
            val angConfig = Gson().fromJson(context, AngConfig::class.java)
            for (i in angConfig.vmess.indices) {
                upgradeServerVersion(angConfig.vmess[i])
            }

            copyLegacySettings(defaultSharedPreferences)
            migrateVmessBean(angConfig, defaultSharedPreferences)
            migrateSubItemBean(angConfig)

            defaultSharedPreferences.edit().remove(ANG_CONFIG).apply()
            return true
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return false
    }

    private fun copyLegacySettings(sharedPreferences: SharedPreferences) {
        listOf(
            AppConfig.PREF_MODE,
            AppConfig.PREF_REMOTE_DNS,
            AppConfig.PREF_DOMESTIC_DNS,
            AppConfig.PREF_LOCAL_DNS_PORT,
            AppConfig.PREF_SOCKS_PORT,
            AppConfig.PREF_HTTP_PORT,
            AppConfig.PREF_LOGLEVEL,
            AppConfig.PREF_ROUTING_DOMAIN_STRATEGY,
            AppConfig.PREF_ROUTING_MODE,
            AppConfig.PREF_V2RAY_ROUTING_AGENT,
            AppConfig.PREF_V2RAY_ROUTING_BLOCKED,
            AppConfig.PREF_V2RAY_ROUTING_DIRECT,
        ).forEach { key ->
            settingsStorage?.encode(key, sharedPreferences.getString(key, null))
        }
        listOf(
            AppConfig.PREF_SPEED_ENABLED,
            AppConfig.PREF_PROXY_SHARING,
            AppConfig.PREF_LOCAL_DNS_ENABLED,
            AppConfig.PREF_PREFER_IPV6,
            AppConfig.PREF_PER_APP_PROXY,
            AppConfig.PREF_BYPASS_APPS,
        ).forEach { key ->
            settingsStorage?.encode(key, sharedPreferences.getBoolean(key, false))
        }
        settingsStorage?.encode(AppConfig.PREF_SNIFFING_ENABLED, sharedPreferences.getBoolean(AppConfig.PREF_SNIFFING_ENABLED, true))
        settingsStorage?.encode(AppConfig.PREF_ALLOW_INSECURE, sharedPreferences.getBoolean(AppConfig.PREF_ALLOW_INSECURE, true))
        settingsStorage?.encode(AppConfig.PREF_PER_APP_PROXY_SET, sharedPreferences.getStringSet(AppConfig.PREF_PER_APP_PROXY_SET, setOf()))
    }

    private fun migrateVmessBean(angConfig: AngConfig, sharedPreferences: SharedPreferences) {
        angConfig.vmess.forEachIndexed { index, vmessBean ->
            val type = EConfigType.fromInt(vmessBean.configType) ?: return@forEachIndexed
            val config = ServerConfig.create(type)
            config.remarks = vmessBean.remarks
            config.subscriptionId = vmessBean.subid
            if (type == EConfigType.CUSTOM) {
                val jsonConfig = sharedPreferences.getString(ANG_CONFIG + vmessBean.guid, "")
                val v2rayConfig = try {
                    Gson().fromJson(jsonConfig, V2rayConfig::class.java)
                } catch (e: Exception) {
                    e.printStackTrace()
                    return@forEachIndexed
                }
                config.fullConfig = v2rayConfig
                serverRawStorage?.encode(vmessBean.guid, jsonConfig)
            } else {
                config.outboundBean?.settings?.vnext?.get(0)?.let { vnext ->
                    vnext.address = vmessBean.address
                    vnext.port = vmessBean.port
                    vnext.users[0].id = vmessBean.id
                    if (config.configType == EConfigType.VMESS) {
                        vnext.users[0].alterId = vmessBean.alterId
                        vnext.users[0].security = vmessBean.security
                    } else if (config.configType == EConfigType.VLESS) {
                        vnext.users[0].encryption = vmessBean.security
                        vnext.users[0].flow = vmessBean.flow
                    }
                }
                config.outboundBean?.settings?.servers?.get(0)?.let { server ->
                    server.address = vmessBean.address
                    server.port = vmessBean.port
                    if (config.configType == EConfigType.SHADOWSOCKS) {
                        server.password = vmessBean.id
                        server.method = vmessBean.security
                    } else if (config.configType == EConfigType.SOCKS) {
                        if (TextUtils.isEmpty(vmessBean.security) && TextUtils.isEmpty(vmessBean.id)) {
                            server.users = null
                        } else {
                            val socksUsersBean = V2rayConfig.OutboundBean.OutSettingsBean.ServersBean.SocksUsersBean()
                            socksUsersBean.user = vmessBean.security
                            socksUsersBean.pass = vmessBean.id
                            server.users = listOf(socksUsersBean)
                        }
                    } else if (config.configType == EConfigType.TROJAN) {
                        server.password = vmessBean.id
                    }
                }
                config.outboundBean?.streamSettings?.let { streamSetting ->
                    val sni = streamSetting.populateTransportSettings(vmessBean.network, vmessBean.headerType,
                            vmessBean.requestHost, vmessBean.path, vmessBean.path, vmessBean.requestHost, vmessBean.path,
                            vmessBean.headerType, vmessBean.path)
                    val allowInsecure = if (vmessBean.allowInsecure.isBlank()) {
                        settingsStorage?.decodeBool(AppConfig.PREF_ALLOW_INSECURE, true) ?: true
                    } else {
                        vmessBean.allowInsecure.toBoolean()
                    }
                    var fingerprint = streamSetting.tlsSettings?.fingerprint
                    streamSetting.populateTlsSettings(vmessBean.streamSecurity, allowInsecure,
                        vmessBean.sni.ifBlank { sni }, fingerprint, null)
                }
            }
            val key = MmkvManager.encodeServerConfig(vmessBean.guid, config)
            if (index == angConfig.index) {
                mainStorage?.encode(KEY_SELECTED_SERVER, key)
            }
        }
    }

    private fun migrateSubItemBean(angConfig: AngConfig) {
        angConfig.subItem.forEach {
            val subItem = SubscriptionItem()
            subItem.remarks = it.remarks
            subItem.url = it.url
            subItem.enabled = it.enabled
            subStorage?.encode(it.id, Gson().toJson(subItem))
        }
    }

    /**
     * import config form qrcode or...
     */
    private fun importConfig(str: String?, subid: String, removedSelectedServer: ServerConfig?): Int {
        try {
            if (str == null || TextUtils.isEmpty(str)) {
                return R.string.toast_none_data
            }

            //maybe sub
            if (TextUtils.isEmpty(subid) && (str.startsWith(HTTP_PROTOCOL) || str.startsWith(HTTPS_PROTOCOL))) {
                MmkvManager.importUrlAsSubscription(str)
                return 0
            }

            var config: ServerConfig? = null
            val allowInsecure = settingsStorage?.decodeBool(AppConfig.PREF_ALLOW_INSECURE, true) ?: true
            if (str.startsWith(EConfigType.VMESS.protocolScheme)) {
                config = ServerConfig.create(EConfigType.VMESS)
                val streamSetting = config.outboundBean?.streamSettings ?: return -1

                if (!tryParseNewVmess(str, config, allowInsecure) && !tryParseVmessStd(str, config)) {
                    if (str.indexOf("?") > 0) {
                        if (!tryResolveVmess4Kitsunebi(str, config)) {
                            return R.string.toast_incorrect_protocol
                        }
                    } else {
                        var result = str.replace(EConfigType.VMESS.protocolScheme, "")
                        result = Utils.decode(result)
                        if (TextUtils.isEmpty(result)) {
                            return R.string.toast_decoding_failed
                        }
                        val vmessQRCode = Gson().fromJson(result, VmessQRCode::class.java)
                        // Although VmessQRCode fields are non null, looks like Gson may still create null fields
                        if (TextUtils.isEmpty(vmessQRCode.add)
                                || TextUtils.isEmpty(vmessQRCode.port)
                                || TextUtils.isEmpty(vmessQRCode.id)
                                || TextUtils.isEmpty(vmessQRCode.net)
                        ) {
                            return R.string.toast_incorrect_protocol
                        }

                        config.remarks = vmessQRCode.ps
                        config.outboundBean?.settings?.vnext?.get(0)?.let { vnext ->
                            vnext.address = vmessQRCode.add
                            vnext.port = Utils.parseInt(vmessQRCode.port)
                            vnext.users[0].id = vmessQRCode.id
                            vnext.users[0].security = if (TextUtils.isEmpty(vmessQRCode.scy)) DEFAULT_SECURITY else vmessQRCode.scy
                            vnext.users[0].alterId = Utils.parseInt(vmessQRCode.aid)
                        }
                        val net = normalizeNetwork(vmessQRCode.net)
                        val sni = streamSetting.populateTransportSettings(net, vmessQRCode.type, vmessQRCode.host,
                                vmessQRCode.path, vmessQRCode.path, vmessQRCode.host, vmessQRCode.path, vmessQRCode.type, vmessQRCode.path,
                                authority = vmessQRCode.host,
                                xhttpMode = if (net == "xhttp") vmessQRCode.type else null)
                        val qrSni = if (TextUtils.isEmpty(vmessQRCode.sni)) sni else vmessQRCode.sni
                        if (vmessQRCode.tls.lowercase() == REALITY) {
                            val err = validateReality(qrSni, vmessQRCode.pbk, vmessQRCode.sid)
                            if (err != 0) return err
                        }
                        streamSetting.populateTlsSettings(vmessQRCode.tls.lowercase(), allowInsecure,
                                qrSni, vmessQRCode.fp, vmessQRCode.alpn,
                                vmessQRCode.pbk, vmessQRCode.sid, vmessQRCode.spx)
                    }
                }
            } else if (str.startsWith(EConfigType.SHADOWSOCKS.protocolScheme)) {
                config = ServerConfig.create(EConfigType.SHADOWSOCKS)
                if (!tryResolveResolveSip002(str, config)) {
                    var result = str.replace(EConfigType.SHADOWSOCKS.protocolScheme, "")
                    val indexSplit = result.indexOf("#")
                    if (indexSplit > 0) {
                        try {
                            config.remarks = Utils.urlDecode(result.substring(indexSplit + 1, result.length))
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }

                        result = result.substring(0, indexSplit)
                    }

                    //part decode
                    val indexS = result.indexOf("@")
                    result = if (indexS > 0) {
                        Utils.decode(result.substring(0, indexS)) + result.substring(indexS, result.length)
                    } else {
                        Utils.decode(result)
                    }

                    val legacyPattern = "^(.+?):(.*)@(.+?):(\\d+?)/?$".toRegex()
                    val match = legacyPattern.matchEntire(result) ?: return R.string.toast_incorrect_protocol

                    config.outboundBean?.settings?.servers?.get(0)?.let { server ->
                        server.address = match.groupValues[3].removeSurrounding("[", "]")
                        server.port = match.groupValues[4].toInt()
                        server.password = match.groupValues[2]
                        server.method = match.groupValues[1].lowercase()
                    }
                }
            } else if (str.startsWith(EConfigType.SOCKS.protocolScheme)) {
                var result = str.replace(EConfigType.SOCKS.protocolScheme, "")
                val indexSplit = result.indexOf("#")
                config = ServerConfig.create(EConfigType.SOCKS)
                if (indexSplit > 0) {
                    try {
                        config.remarks = Utils.urlDecode(result.substring(indexSplit + 1, result.length))
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }

                    result = result.substring(0, indexSplit)
                }

                //part decode
                val indexS = result.indexOf("@")
                if (indexS > 0) {
                    result = Utils.decode(result.substring(0, indexS)) + result.substring(indexS, result.length)
                } else {
                    result = Utils.decode(result)
                }

                val legacyPattern = "^(.*):(.*)@(.+?):(\\d+?)$".toRegex()
                val match = legacyPattern.matchEntire(result) ?: return R.string.toast_incorrect_protocol

                config.outboundBean?.settings?.servers?.get(0)?.let { server ->
                    server.address = match.groupValues[3].removeSurrounding("[", "]")
                    server.port = match.groupValues[4].toInt()
                    val socksUsersBean = V2rayConfig.OutboundBean.OutSettingsBean.ServersBean.SocksUsersBean()
                    socksUsersBean.user = match.groupValues[1].lowercase()
                    socksUsersBean.pass = match.groupValues[2]
                    server.users = listOf(socksUsersBean)
                }
            } else if (str.startsWith(EConfigType.TROJAN.protocolScheme)) {
                val uri = URI(Utils.fixIllegalUrl(str))
                config = ServerConfig.create(EConfigType.TROJAN)
                config.remarks = Utils.urlDecode(uri.fragment ?: "")

                var flow = ""
                val queryParam = parseQuery(uri.rawQuery)
                val err = applyQueryToStreamSettings(config, queryParam, TLS)
                if (err != 0) return err
                flow = queryParam["flow"] ?: "" 

                config.outboundBean?.settings?.servers?.get(0)?.let { server ->
                    server.address = uri.idnHost
                    server.port = uri.port
                    server.password = uri.userInfo
                    server.flow = flow
                }
            } else if (str.startsWith(EConfigType.VLESS.protocolScheme)) {
                val uri = URI(Utils.fixIllegalUrl(str))
                val queryParam = parseQuery(uri.rawQuery)
                config = ServerConfig.create(EConfigType.VLESS)

                config.remarks = Utils.urlDecode(uri.fragment ?: "")
                config.outboundBean?.settings?.vnext?.get(0)?.let { vnext ->
                    vnext.address = uri.idnHost
                    vnext.port = uri.port
                    vnext.users[0].id = uri.userInfo
                    vnext.users[0].encryption = queryParam["encryption"] ?: "none"
                    vnext.users[0].flow = queryParam["flow"] ?: ""
                }
                val err = applyQueryToStreamSettings(config, queryParam, "")
                if (err != 0) return err
            } else {
                // Mod3/Mod4 plugin types, one shared parser for QR /
                // clipboard / subscription. Scheme match is
                // case-insensitive (Slipstreamplus uses DNSTT:// etc).
                val lower = str.trim().lowercase()
                val trimmed = str.trim()
                config = when {
                    lower.startsWith("ssh://") -> SshFmt.parse(trimmed)
                    lower.startsWith("vpn://") -> AmneziawgFmt.parseVpnLink(trimmed)
                    lower.startsWith("awg://") || lower.startsWith("amneziawg://") ||
                        lower.startsWith("wg://") -> AmneziawgFmt.parseLink(trimmed)
                    lower.startsWith("wireguard://") ->
                        AmneziawgFmt.parseLink(trimmed) ?: WireguardFmt.parse(trimmed)
                    lower.startsWith("dnst://") -> DnstFmt.parseDnst(trimmed)
                    lower.startsWith("dnstt://") -> DnstFmt.parseDnstt(trimmed)
                    lower.startsWith("slipstream://") -> DnstFmt.parseSlipstream(trimmed)
                    lower.startsWith("hysteria2://") || lower.startsWith("hy2://") ->
                        Hysteria2Fmt.parse(trimmed)
                    lower.startsWith("hysteria://") || lower.startsWith("hy1://") ->
                        Hysteria1Fmt.parse(trimmed)
                    else -> null
                }
                config?.syncPluginOutbound()
            }
            if (config == null){
                return R.string.toast_incorrect_protocol
            }
            config.subscriptionId = subid
            val guid = MmkvManager.encodeServerConfig("", config)
            if (removedSelectedServer != null &&
                    config.getProxyOutbound()?.getServerAddress() == removedSelectedServer.getProxyOutbound()?.getServerAddress() &&
                    config.getProxyOutbound()?.getServerPort() == removedSelectedServer.getProxyOutbound()?.getServerPort()) {
                mainStorage?.encode(KEY_SELECTED_SERVER, guid)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            return -1
        }
        return 0
    }


    /**
     * Mod2 query parsing: split on first '=' only, percent-decode
     * (preserves '+'/'=' in Reality pbk/spx and XHTTP extra JSON).
     */
    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (part in rawQuery.split("&")) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            if (idx < 0) {
                map[Utils.percentDecode(part)] = ""
            } else {
                map[Utils.percentDecode(part.substring(0, idx))] =
                    Utils.percentDecode(part.substring(idx + 1))
            }
        }
        return map
    }

    private fun normalizeNetwork(network: String?): String {
        return when (network?.lowercase()) {
            "splithttp" -> "xhttp"
            "quic" -> {
                Log.d(AppConfig.ANG_PACKAGE, "mod1733: quic transport imported as tcp (core dropped quic)")
                "tcp"
            }
            null, "" -> "tcp"
            else -> network.lowercase()
        }
    }

    /** allowInsecure/insecure param: absent -> setting (default ON);
     *  explicit 0/false respected, 1/true -> true. TLS only. */
    private fun parseAllowInsecure(queryParam: Map<String, String>): Boolean {
        val raw = queryParam["allowInsecure"] ?: queryParam["insecure"]
        if (raw.isNullOrBlank()) {
            return settingsStorage?.decodeBool(AppConfig.PREF_ALLOW_INSECURE, true) ?: true
        }
        return raw == "1" || raw.equals("true", ignoreCase = true)
    }

    private fun isValidXhttpExtra(extra: String?): Boolean {
        if (extra.isNullOrBlank()) return true
        return try {
            com.google.gson.JsonParser.parseString(extra).isJsonObject
        } catch (e: Exception) {
            false
        }
    }

    /** Named Reality validation errors (0 = ok), never silent EOF. */
    private fun validateReality(sni: String?, pbk: String?, sid: String?): Int {
        if (sni.isNullOrBlank()) return R.string.toast_reality_missing_sni
        if (pbk.isNullOrBlank()) return R.string.toast_reality_missing_pbk
        if (!Utils.isValidRealityPublicKey(pbk)) return R.string.toast_reality_invalid_pbk
        if (!Utils.isValidRealityShortId(sid)) return R.string.toast_reality_invalid_sid
        return 0
    }

    /**
     * One shared parser for VLESS / Trojan / VMess-std query links:
     * transports incl. xhttp/httpupgrade, security tls/reality,
     * pbk/sid/spx/fp/sni/alpn, allowInsecure. Returns 0 or a toast
     * string resource id naming the validation failure.
     */
    private fun applyQueryToStreamSettings(
        config: ServerConfig,
        queryParam: Map<String, String>,
        defaultSecurity: String
    ): Int {
        val streamSetting = config.outboundBean?.streamSettings ?: return -1
        val network = normalizeNetwork(queryParam["type"])
        val sniFromTransport = streamSetting.populateTransportSettings(
            network, queryParam["headerType"],
            queryParam["host"], queryParam["path"], queryParam["seed"],
            queryParam["quicSecurity"], queryParam["key"],
            queryParam["mode"], queryParam["serviceName"],
            authority = queryParam["authority"] ?: queryParam["host"],
            xhttpMode = queryParam["mode"]
        )
        if (!queryParam["extra"].isNullOrBlank()) {
            if (!isValidXhttpExtra(queryParam["extra"])) {
                return R.string.toast_xhttp_extra_invalid
            }
            config.xhttpExtra = queryParam["extra"]
        }
        val security = when (val raw = queryParam["security"]?.lowercase()) {
            TLS, REALITY -> raw ?: ""
            "xtls" -> TLS
            null -> defaultSecurity
            else -> ""
        }
        val sni = queryParam["sni"]?.takeIf { it.isNotBlank() } ?: sniFromTransport
        if (security == REALITY) {
            val err = validateReality(sni, queryParam["pbk"], queryParam["sid"])
            if (err != 0) return err
        }
        streamSetting.populateTlsSettings(
            security, parseAllowInsecure(queryParam), sni,
            queryParam["fp"], queryParam["alpn"],
            queryParam["pbk"], queryParam["sid"], queryParam["spx"]
        )
        return 0
    }

    /** VMess standard URI: vmess://uuid@host:port?query#remarks */
    private fun tryParseVmessStd(uriString: String, config: ServerConfig): Boolean {
        return runCatching {
            val uri = URI(Utils.fixIllegalUrl(uriString))
            check(uri.scheme == "vmess")
            val uuid = uri.userInfo ?: error("no user info")
            check(!uuid.contains(":"))
            check(uri.host != null && uri.port > 0)
            val queryParam = parseQuery(uri.rawQuery)
            check(queryParam.isNotEmpty())
            config.remarks = Utils.urlDecode(uri.fragment ?: "")
            config.outboundBean?.settings?.vnext?.get(0)?.let { vnext ->
                vnext.address = uri.idnHost
                vnext.port = uri.port
                vnext.users[0].id = uuid
                vnext.users[0].security = queryParam["encryption"] ?: DEFAULT_SECURITY
                vnext.users[0].alterId = Utils.parseInt(queryParam["alterId"], 0)
            }
            check(applyQueryToStreamSettings(config, queryParam, "") == 0)
            true
        }.getOrElse { false }
    }

    private fun tryParseNewVmess(uriString: String, config: ServerConfig, allowInsecure: Boolean): Boolean {
        return runCatching {
            val uri = URI(uriString)
            check(uri.scheme == "vmess")
            val (_, protocol, tlsStr, uuid, alterId) =
                    Regex("(tcp|http|ws|kcp|quic|grpc|httpupgrade|xhttp|splithttp)(\\+tls)?:([0-9a-z]{8}-[0-9a-z]{4}-[0-9a-z]{4}-[0-9a-z]{4}-[0-9a-z]{12})")
                            .matchEntire(uri.userInfo)?.groupValues
                            ?: error("parse user info fail.")
            val tls = tlsStr.isNotBlank()
            val queryParam = parseQuery(uri.rawQuery)

            val streamSetting = config.outboundBean?.streamSettings ?: return false
            config.remarks = Utils.urlDecode(uri.fragment ?: "")
            config.outboundBean.settings?.vnext?.get(0)?.let { vnext ->
                vnext.address = uri.idnHost
                vnext.port = uri.port
                vnext.users[0].id = uuid
                vnext.users[0].security = DEFAULT_SECURITY
                vnext.users[0].alterId = alterId.toInt()
            }
            val sni = streamSetting.populateTransportSettings(normalizeNetwork(protocol), queryParam["type"],
                    queryParam["host"]?.split("|")?.get(0) ?: "",
                    queryParam["path"]?.takeIf { it.trim() != "/" } ?: "", queryParam["seed"], queryParam["quicSecurity"],
                    queryParam["key"], queryParam["mode"], queryParam["serviceName"],
                    authority = queryParam["authority"] ?: queryParam["host"],
                    xhttpMode = queryParam["mode"])
            val security = queryParam["security"]?.takeIf { it == TLS || it == REALITY }
                ?: if (tls) TLS else ""
            if (security == REALITY) {
                val err = validateReality(queryParam["sni"] ?: sni, queryParam["pbk"], queryParam["sid"])
                if (err != 0) error("reality validation failed")
            }
            if (!queryParam["extra"].isNullOrBlank()) {
                if (!isValidXhttpExtra(queryParam["extra"])) error("xhttp extra invalid")
                config.xhttpExtra = queryParam["extra"]
            }
            streamSetting.populateTlsSettings(security, parseAllowInsecure(queryParam),
                    queryParam["sni"] ?: sni, queryParam["fp"], queryParam["alpn"],
                    queryParam["pbk"], queryParam["sid"], queryParam["spx"])
            true
        }.getOrElse { false }
    }

    private fun tryResolveVmess4Kitsunebi(server: String, config: ServerConfig): Boolean {

        var result = server.replace(EConfigType.VMESS.protocolScheme, "")
        val indexSplit = result.indexOf("?")
        if (indexSplit > 0) {
            result = result.substring(0, indexSplit)
        }
        result = Utils.decode(result)

        val arr1 = result.split('@')
        if (arr1.count() != 2) {
            return false
        }
        val arr21 = arr1[0].split(':')
        val arr22 = arr1[1].split(':')
        if (arr21.count() != 2) {
            return false
        }

        config.remarks = "Alien"
        config.outboundBean?.settings?.vnext?.get(0)?.let { vnext ->
            vnext.address = arr22[0]
            vnext.port = Utils.parseInt(arr22[1])
            vnext.users[0].id = arr21[1]
            vnext.users[0].security = arr21[0]
            vnext.users[0].alterId = 0
        }
        return true
    }

    private fun tryResolveResolveSip002(str: String, config: ServerConfig): Boolean {
        try {
            val uri = URI(Utils.fixIllegalUrl(str))
            config.remarks = Utils.urlDecode(uri.fragment ?: "")

            val method: String
            val password: String
            if (uri.userInfo.contains(":")) {
                val arrUserInfo = uri.userInfo.split(":").map { it.trim() }
                if (arrUserInfo.count() != 2) {
                    return false
                }
                method = arrUserInfo[0]
                password = Utils.urlDecode(arrUserInfo[1])
            } else {
                val base64Decode = Utils.decode(uri.userInfo)
                val arrUserInfo = base64Decode.split(":").map { it.trim() }
                if (arrUserInfo.count() < 2) {
                    return false
                }
                method = arrUserInfo[0]
                password = base64Decode.substringAfter(":")
            }

            config.outboundBean?.settings?.servers?.get(0)?.let { server ->
                server.address = uri.idnHost
                server.port = uri.port
                server.password = password
                server.method = method
            }
            return true
        } catch (e: Exception) {
            Log.d(AppConfig.ANG_PACKAGE, e.toString())
            return false
        }
    }

    /**
     * share config
     */
    private fun shareConfig(guid: String): String {
        try {
            val config = MmkvManager.decodeServerConfig(guid) ?: return ""
            val outbound = config.getProxyOutbound() ?: return ""
            val streamSetting = outbound.streamSettings ?: return ""
            return config.configType.protocolScheme + when (config.configType) {
                EConfigType.VMESS -> {
                    val vmessQRCode = VmessQRCode()
                    vmessQRCode.v = "2"
                    vmessQRCode.ps = config.remarks
                    vmessQRCode.add = outbound.getServerAddress().orEmpty()
                    vmessQRCode.port = outbound.getServerPort().toString()
                    vmessQRCode.id = outbound.getPassword().orEmpty()
                    vmessQRCode.aid = outbound.settings?.vnext?.get(0)?.users?.get(0)?.alterId.toString()
                    vmessQRCode.scy = outbound.settings?.vnext?.get(0)?.users?.get(0)?.security.toString()
                    vmessQRCode.net = streamSetting.network
                    vmessQRCode.tls = streamSetting.security
                    vmessQRCode.sni = streamSetting.tlsSettings?.serverName
                        ?: streamSetting.realitySettings?.serverName.orEmpty()
                    vmessQRCode.alpn = Utils.removeWhiteSpace(streamSetting.tlsSettings?.alpn?.joinToString()).orEmpty()
                    vmessQRCode.fp = streamSetting.tlsSettings?.fingerprint
                        ?: streamSetting.realitySettings?.fingerprint.orEmpty()
                    vmessQRCode.pbk = streamSetting.realitySettings?.publicKey.orEmpty()
                    vmessQRCode.sid = streamSetting.realitySettings?.shortId.orEmpty()
                    vmessQRCode.spx = streamSetting.realitySettings?.spiderX.orEmpty()
                    outbound.getTransportSettingDetails()?.let { transportDetails ->
                        vmessQRCode.type = transportDetails[0]
                        vmessQRCode.host = transportDetails[1]
                        vmessQRCode.path = transportDetails[2]
                    }
                    val json = Gson().toJson(vmessQRCode)
                    Utils.encode(json)
                }
                EConfigType.CUSTOM -> ""
                EConfigType.WIREGUARD -> WireguardFmt.toUri(config)
                EConfigType.HYSTERIA2 -> Hysteria2Fmt.toUri(config)
                EConfigType.HYSTERIA1 -> Hysteria1Fmt.toUri(config)
                EConfigType.SSH -> SshFmt.toUri(config)
                EConfigType.AMNEZIAWG -> AmneziawgFmt.toUri(config)
                EConfigType.DNSTT, EConfigType.SLIPSTREAM -> DnstFmt.toUri(config)
                EConfigType.SHADOWSOCKS -> {
                    val remark = "#" + Utils.urlEncode(config.remarks)
                    val pw = Utils.encode("${outbound.getSecurityEncryption()}:${outbound.getPassword()}")
                    val url = String.format("%s@%s:%s",
                            pw,
                            Utils.getIpv6Address(outbound.getServerAddress()!!),
                            outbound.getServerPort())
                    url + remark
                }
                EConfigType.SOCKS -> {
                    val remark = "#" + Utils.urlEncode(config.remarks)
                    val pw = Utils.encode("${outbound.settings?.servers?.get(0)?.users?.get(0)?.user}:${outbound.getPassword()}")
                    val url = String.format("%s@%s:%s",
                        pw,
                        Utils.getIpv6Address(outbound.getServerAddress()!!),
                        outbound.getServerPort())
                    url + remark
                }
                EConfigType.VLESS,
                EConfigType.TROJAN -> {
                    val remark = "#" + Utils.urlEncode(config.remarks)

                    val dicQuery = LinkedHashMap<String, String>()
                    if (config.configType == EConfigType.VLESS) {
                        outbound.settings?.vnext?.get(0)?.users?.get(0)?.flow?.let {
                            if (!TextUtils.isEmpty(it)) {
                                dicQuery["flow"] = it
                            }
                        }
                        dicQuery["encryption"] =
                            if (outbound.getSecurityEncryption().isNullOrEmpty()) "none"
                            else outbound.getSecurityEncryption().orEmpty()
                    } else if (config.configType == EConfigType.TROJAN) {
                        config.outboundBean?.settings?.servers?.get(0)?.flow?.let {
                            if (!TextUtils.isEmpty(it)) {
                                dicQuery["flow"] = it
                            }
                        }
                    }

                    dicQuery["security"] = streamSetting.security.ifEmpty { "none" }
                    if (streamSetting.security == REALITY) {
                        // Reality: sni/fp/pbk/sid/spx only; allowInsecure
                        // and alpn are TLS-only and never exported here.
                        streamSetting.realitySettings?.let { r ->
                            if (!r.serverName.isNullOrEmpty()) dicQuery["sni"] = r.serverName!!
                            if (!r.fingerprint.isNullOrEmpty()) dicQuery["fp"] = r.fingerprint!!
                            if (!r.publicKey.isNullOrEmpty()) dicQuery["pbk"] = r.publicKey!!
                            if (!r.shortId.isNullOrEmpty()) dicQuery["sid"] = r.shortId!!
                            if (!r.spiderX.isNullOrEmpty()) dicQuery["spx"] = r.spiderX!!
                        }
                    } else {
                        (streamSetting.tlsSettings ?: streamSetting.xtlsSettings)?.let { tlsSetting ->
                            if (!TextUtils.isEmpty(tlsSetting.serverName)) {
                                dicQuery["sni"] = tlsSetting.serverName
                            }
                            if (!tlsSetting.alpn.isNullOrEmpty()) {
                                dicQuery["alpn"] = Utils.removeWhiteSpace(tlsSetting.alpn!!.joinToString()).orEmpty()
                            }
                            if (!tlsSetting.fingerprint.isNullOrEmpty()) {
                                dicQuery["fp"] = tlsSetting.fingerprint!!
                            }
                            if (streamSetting.security == TLS) {
                                dicQuery["allowInsecure"] = if (tlsSetting.allowInsecure) "1" else "0"
                            }
                        }
                    }
                    dicQuery["type"] = streamSetting.network.ifEmpty { V2rayConfig.DEFAULT_NETWORK }

                    outbound.getTransportSettingDetails()?.let { transportDetails ->
                        when (streamSetting.network) {
                            "tcp" -> {
                                dicQuery["headerType"] = transportDetails[0].ifEmpty { "none" }
                                if (!TextUtils.isEmpty(transportDetails[1])) {
                                    dicQuery["host"] = transportDetails[1]
                                }
                                if (!TextUtils.isEmpty(transportDetails[2])) {
                                    dicQuery["path"] = transportDetails[2]
                                }
                            }
                            "kcp" -> {
                                dicQuery["headerType"] = transportDetails[0].ifEmpty { "none" }
                                if (!TextUtils.isEmpty(transportDetails[2])) {
                                    dicQuery["seed"] = transportDetails[2]
                                }
                            }
                            "ws", "httpupgrade" -> {
                                if (!TextUtils.isEmpty(transportDetails[1])) {
                                    dicQuery["host"] = transportDetails[1]
                                }
                                if (!TextUtils.isEmpty(transportDetails[2])) {
                                    dicQuery["path"] = transportDetails[2]
                                }
                            }
                            "xhttp" -> {
                                if (!TextUtils.isEmpty(transportDetails[1])) {
                                    dicQuery["host"] = transportDetails[1]
                                }
                                if (!TextUtils.isEmpty(transportDetails[2])) {
                                    dicQuery["path"] = transportDetails[2]
                                }
                                if (!TextUtils.isEmpty(transportDetails[0])) {
                                    dicQuery["mode"] = transportDetails[0]
                                }
                                if (!config.xhttpExtra.isNullOrBlank()) {
                                    dicQuery["extra"] = config.xhttpExtra!!
                                }
                            }
                            "http", "h2" -> {
                                dicQuery["type"] = "http"
                                if (!TextUtils.isEmpty(transportDetails[1])) {
                                    dicQuery["host"] = transportDetails[1]
                                }
                                if (!TextUtils.isEmpty(transportDetails[2])) {
                                    dicQuery["path"] = transportDetails[2]
                                }
                            }
                            "quic" -> {
                                dicQuery["headerType"] = transportDetails[0].ifEmpty { "none" }
                                dicQuery["quicSecurity"] = transportDetails[1]
                                dicQuery["key"] = transportDetails[2]
                            }
                            "grpc" -> {
                                dicQuery["mode"] = transportDetails[0]
                                if (!TextUtils.isEmpty(transportDetails[1])) {
                                    dicQuery["authority"] = transportDetails[1]
                                }
                                dicQuery["serviceName"] = transportDetails[2]
                            }
                        }
                    }
                    // Encode each value exactly once at join time.
                    val query = "?" + dicQuery.toList().joinToString(
                            separator = "&",
                            transform = { it.first + "=" + Utils.percentEncode(it.second) })

                    val url = String.format("%s@%s:%s",
                            outbound.getPassword(),
                            Utils.getIpv6Address(outbound.getServerAddress()!!),
                            outbound.getServerPort())
                    url + query + remark
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            return ""
        }
    }

    /**
     * share2Clipboard
     */
    fun share2Clipboard(context: Context, guid: String): Int {
        try {
            val conf = shareConfig(guid)
            if (TextUtils.isEmpty(conf)) {
                return -1
            }

            Utils.setClipboard(context, conf)

        } catch (e: Exception) {
            e.printStackTrace()
            return -1
        }
        return 0
    }

    /**
     * share2Clipboard
     */
    fun shareNonCustomConfigsToClipboard(context: Context, serverList: List<String>): Int {
        try {
            val sb = StringBuilder()
            for (guid in serverList) {
                val url = shareConfig(guid)
                if (TextUtils.isEmpty(url)) {
                    continue
                }
                sb.append(url)
                sb.appendLine()
            }
            if (sb.count() > 0) {
                Utils.setClipboard(context, sb.toString())
            }
        } catch (e: Exception) {
            e.printStackTrace()
            return -1
        }
        return 0
    }

    /**
     * share2QRCode
     */
    fun share2QRCode(guid: String): Bitmap? {
        try {
            val conf = shareConfig(guid)
            if (TextUtils.isEmpty(conf)) {
                return null
            }
            return Utils.createQRCode(conf)

        } catch (e: Exception) {
            e.printStackTrace()
            return null
        }
    }

    /**
     * shareFullContent2Clipboard
     */
    fun shareFullContent2Clipboard(context: Context, guid: String?): Int {
        try {
            if (guid == null) return -1
            val result = V2rayConfigUtil.getV2rayConfig(context, guid)
            if (result.status) {
                Utils.setClipboard(context, result.content)
            } else {
                return -1
            }
        } catch (e: Exception) {
            e.printStackTrace()
            return -1
        }
        return 0
    }

    /**
     * upgrade
     */
    private fun upgradeServerVersion(vmess: AngConfig.VmessBean): Int {
        try {
            if (vmess.configVersion == 2) {
                return 0
            }

            when (vmess.network) {
                "ws", "h2" -> {
                    var path = ""
                    var host = ""
                    val lstParameter = vmess.requestHost.split(";")
                    if (lstParameter.isNotEmpty()) {
                        path = lstParameter[0].trim()
                    }
                    if (lstParameter.size > 1) {
                        path = lstParameter[0].trim()
                        host = lstParameter[1].trim()
                    }
                    vmess.path = path
                    vmess.requestHost = host
                }
            }
            vmess.configVersion = 2
            return 0
        } catch (e: Exception) {
            e.printStackTrace()
            return -1
        }
    }

    fun importBatchConfig(servers: String?, subid: String, append: Boolean): Int {
        try {
            if (servers == null) {
                return 0
            }
            val removedSelectedServer =
                    if (!TextUtils.isEmpty(subid) && !append) {
                        MmkvManager.decodeServerConfig(mainStorage?.decodeString(KEY_SELECTED_SERVER) ?: "")?.let {
                            if (it.subscriptionId == subid) {
                                return@let it
                            }
                            return@let null
                        }
                    } else {
                        null
                    }
            if(!append) {
                MmkvManager.removeServerViaSubid(subid)
            }
//            var servers = server
//            if (server.indexOf("vmess") >= 0 && server.indexOf("vmess") == server.lastIndexOf("vmess")) {
//                servers = server.replace("\n", "")
//            }

            var count = 0
            // Raw WireGuard/AmneziaWG .conf blocks mixed into a
            // subscription/clipboard body are extracted first.
            val (confProfiles, rest) = extractConfProfiles(servers)
            confProfiles.forEach { conf ->
                conf.subscriptionId = subid
                conf.syncPluginOutbound()
                val guid = MmkvManager.encodeServerConfig("", conf)
                if (removedSelectedServer != null &&
                        conf.server == removedSelectedServer.server &&
                        conf.serverPort == removedSelectedServer.serverPort) {
                    mainStorage?.encode(KEY_SELECTED_SERVER, guid)
                }
                count++
            }
            rest.lines()
                    .forEach {
                        if (it.isBlank()) return@forEach
                        val resId = importConfig(it, subid, removedSelectedServer)
                        if (resId == 0) {
                            count++
                        }
                    }
            return count
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return 0
    }

    private fun isLinkLine(line: String): Boolean {
        val l = line.trim().lowercase()
        return listOf("vmess://", "vless://", "ss://", "socks://", "socks5://",
            "trojan://", "http://", "https://", "ssh://", "vpn://", "awg://",
            "amneziawg://", "wg://", "wireguard://", "dnst://", "dnstt://",
            "slipstream://", "hysteria2://", "hy2://", "hysteria://", "hy1://")
            .any { l.startsWith(it) }
    }

    /** Split raw .conf blocks out of a batch body; returns profiles + rest. */
    private fun extractConfProfiles(body: String): Pair<List<ServerConfig>, String> {
        if (!body.contains("[Interface]") && !body.contains("[interface]")) {
            return emptyList<ServerConfig>() to body
        }
        val profiles = mutableListOf<ServerConfig>()
        val rest = StringBuilder()
        var conf: StringBuilder? = null
        fun flush() {
            conf?.let { text ->
                AmneziawgFmt.parseConf(text.toString())?.let { profiles.add(it) }
            }
            conf = null
        }
        body.lines().forEach { line ->
            val t = line.trim()
            when {
                t.equals("[Interface]", ignoreCase = true) ||
                    t.equals("[Device]", ignoreCase = true) -> {
                    flush()
                    conf = StringBuilder().appendLine(line)
                }
                conf != null && (t.startsWith("[") || t.isEmpty() ||
                    t.startsWith("#") || t.startsWith(";") ||
                    (t.contains("=") && !isLinkLine(t))) -> {
                    conf!!.appendLine(line)
                }
                else -> {
                    flush()
                    rest.appendLine(line)
                }
            }
        }
        flush()
        return profiles to rest.toString()
    }
}
