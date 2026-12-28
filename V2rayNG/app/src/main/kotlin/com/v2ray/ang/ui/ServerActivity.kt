package com.v2ray.ang.ui

import android.os.Bundle
import android.text.TextUtils
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.PREF_ALLOW_INSECURE
import com.v2ray.ang.R
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ServerConfig
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.V2rayConfig.Companion.DEFAULT_PORT
import com.v2ray.ang.extension.toast
import com.v2ray.ang.util.MmkvManager
import com.v2ray.ang.util.MmkvManager.ID_MAIN
import com.v2ray.ang.util.MmkvManager.KEY_SELECTED_SERVER
import com.v2ray.ang.util.Utils

class ServerActivity : BaseActivity() {

    private val mainStorage by lazy { MMKV.mmkvWithID(ID_MAIN, MMKV.MULTI_PROCESS_MODE) }
    private val settingsStorage by lazy { MMKV.mmkvWithID(MmkvManager.ID_SETTING, MMKV.MULTI_PROCESS_MODE) }
    private val editGuid by lazy { intent.getStringExtra("guid").orEmpty() }
    private val isRunning by lazy {
        intent.getBooleanExtra("isRunning", false)
                && editGuid.isNotEmpty()
                && editGuid == mainStorage?.decodeString(KEY_SELECTED_SERVER)
    }
    private val createConfigType by lazy {
        EConfigType.fromInt(intent.getIntExtra("createConfigType", EConfigType.VMESS.value)) ?: EConfigType.VMESS
    }
    private val subscriptionId by lazy {
        intent.getStringExtra("subscriptionId")
    }

    private val securitys: Array<out String> by lazy {
        resources.getStringArray(R.array.securitys)
    }
    private val shadowsocksSecuritys: Array<out String> by lazy {
        resources.getStringArray(R.array.ss_securitys)
    }
    private val flows: Array<out String> by lazy {
        resources.getStringArray(R.array.flows)
    }
    private val networks: Array<out String> by lazy {
        resources.getStringArray(R.array.networks)
    }
    private val tcpTypes: Array<out String> by lazy {
        resources.getStringArray(R.array.header_type_tcp)
    }
    private val kcpAndQuicTypes: Array<out String> by lazy {
        resources.getStringArray(R.array.header_type_kcp_and_quic)
    }
    private val grpcModes: Array<out String> by lazy {
        resources.getStringArray(R.array.mode_type_grpc)
    }
    private val streamSecuritys: Array<out String> by lazy {
        resources.getStringArray(R.array.streamsecurityxs)
    }
    private val allowinsecures: Array<out String> by lazy {
        resources.getStringArray(R.array.allowinsecures)
    }
    private  val  uTlsItems:  Array<out String> by lazy {
        resources.getStringArray(R.array.streamsecurity_utls)
    }
    private val alpns: Array<out String> by lazy {
        resources.getStringArray(R.array.streamsecurity_alpn)
    }
    private val xhttpModes: Array<out String> by lazy {
        resources.getStringArray(R.array.xhttp_mode)
    }
    // Kotlin synthetics was used, but since it is removed in 1.8. We switch to old manual approach.
    // We don't use AndroidViewBinding because, it is better to share similar logics for different
    // protocols. Use findViewById manually ensures the xml are de-coupled with the activity logic.
    private val et_remarks: EditText by lazy { findViewById(R.id.et_remarks) }
    private val et_address: EditText by lazy { findViewById(R.id.et_address) }
    private val et_port: EditText by lazy { findViewById(R.id.et_port) }
    private val et_id: EditText by lazy { findViewById(R.id.et_id) }
    private val et_alterId: EditText? by lazy { findViewById(R.id.et_alterId) }
    private val et_security: EditText? by lazy { findViewById(R.id.et_security) }
    private val sp_flow: Spinner? by lazy { findViewById(R.id.sp_flow) }
    private val sp_security: Spinner? by lazy { findViewById(R.id.sp_security) }
    private val sp_stream_security: Spinner? by lazy { findViewById(R.id.sp_stream_security) }
    private val sp_allow_insecure: Spinner? by lazy { findViewById(R.id.sp_allow_insecure) }
    private val et_sni: EditText? by lazy { findViewById(R.id.et_sni) }
    private val sp_stream_fingerprint: Spinner? by lazy { findViewById(R.id.sp_stream_fingerprint) } //uTLS
    private val sp_network: Spinner? by lazy { findViewById(R.id.sp_network) }
    private val sp_header_type: Spinner? by lazy { findViewById(R.id.sp_header_type) }
    private val sp_header_type_title: TextView? by lazy { findViewById(R.id.sp_header_type_title) }
    private val et_request_host: EditText? by lazy { findViewById(R.id.et_request_host) }
    private val et_path: EditText? by lazy { findViewById(R.id.et_path) }
    private val sp_stream_alpn: Spinner? by lazy { findViewById(R.id.sp_stream_alpn) } //uTLS
    private val et_public_key: EditText? by lazy { findViewById(R.id.et_public_key) }
    private val et_short_id: EditText? by lazy { findViewById(R.id.et_short_id) }
    private val et_spider_x: EditText? by lazy { findViewById(R.id.et_spider_x) }
    private val et_extra: EditText? by lazy { findViewById(R.id.et_extra) }
    private val layout_extra: View? by lazy { findViewById(R.id.layout_extra) }
    private val sp_mux_state: Spinner? by lazy { findViewById(R.id.sp_mux_state) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.title_server)

        val config = MmkvManager.decodeServerConfig(editGuid)
        when(config?.configType ?: createConfigType) {
            EConfigType.VMESS -> setContentView(R.layout.activity_server_vmess)
            EConfigType.CUSTOM -> return
            EConfigType.SHADOWSOCKS -> setContentView(R.layout.activity_server_shadowsocks)
            EConfigType.SOCKS -> setContentView(R.layout.activity_server_socks)
            EConfigType.VLESS -> setContentView(R.layout.activity_server_vless)
            EConfigType.TROJAN -> setContentView(R.layout.activity_server_trojan)
            EConfigType.WIREGUARD -> setContentView(R.layout.activity_server_wireguard)
            EConfigType.AMNEZIAWG -> setContentView(R.layout.activity_server_amneziawg)
            EConfigType.HYSTERIA2 -> setContentView(R.layout.activity_server_hysteria2)
            EConfigType.HYSTERIA1 -> setContentView(R.layout.activity_server_hysteria1)
            EConfigType.SSH -> setContentView(R.layout.activity_server_ssh)
            EConfigType.DNSTT -> setContentView(R.layout.activity_server_dnstt)
            EConfigType.SLIPSTREAM -> setContentView(R.layout.activity_server_slipstream)
        }
        sp_network?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val types = transportTypes(networks[position])
                sp_header_type?.isEnabled = types.size > 1
                val adapter = ArrayAdapter(this@ServerActivity, android.R.layout.simple_spinner_item, types)
                adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                sp_header_type?.adapter = adapter
                sp_header_type_title?.text = when (networks[position]) {
                    "grpc" -> getString(R.string.server_lab_mode_type)
                    "xhttp" -> getString(R.string.server_lab_mode_type_xhttp)
                    else -> getString(R.string.server_lab_head_type)
                }
                layout_extra?.visibility = if (networks[position] == "xhttp") View.VISIBLE else View.GONE
                val storedNetwork = config?.getProxyOutbound()?.streamSettings?.network
                if (storedNetwork == networks[position] ||
                    (storedNetwork == "splithttp" && networks[position] == "xhttp")) {
                    config?.getProxyOutbound()?.getTransportSettingDetails()?.let { transportDetails ->
                        val idx = Utils.arrayFind(types, transportDetails[0])
                        if (idx >= 0) sp_header_type?.setSelection(idx)
                        et_request_host?.text = Utils.getEditable(transportDetails[1])
                        et_path?.text = Utils.getEditable(transportDetails[2])
                    }
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {
                // do nothing
            }
        }
        sp_stream_security?.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                updateSecurityVisibility(streamSecuritys[position])
            }
            override fun onNothingSelected(parent: AdapterView<*>?) { }
        }
        if (config != null) {
            bindingServer(config)
        } else {
            clearServer()
        }
        sp_stream_security?.let { updateSecurityVisibility(streamSecuritys[it.selectedItemPosition]) }
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    /** tls: sni/fp/alpn/allowInsecure. reality: sni/fp/pbk/sid/spx. */
    private fun updateSecurityVisibility(security: String) {
        val isTls = security == V2rayConfig.TLS
        val isReality = security == V2rayConfig.REALITY
        findViewById<View>(R.id.l2)?.visibility = if (isTls || isReality) View.VISIBLE else View.GONE
        findViewById<View>(R.id.l3)?.visibility = if (isTls || isReality) View.VISIBLE else View.GONE
        findViewById<View>(R.id.l4)?.visibility = if (isTls) View.VISIBLE else View.GONE
        findViewById<View>(R.id.l5)?.visibility = if (isTls) View.VISIBLE else View.GONE
        findViewById<View>(R.id.lay_public_key)?.visibility = if (isReality) View.VISIBLE else View.GONE
        findViewById<View>(R.id.lay_short_id)?.visibility = if (isReality) View.VISIBLE else View.GONE
        findViewById<View>(R.id.lay_spider_x)?.visibility = if (isReality) View.VISIBLE else View.GONE
    }

    /**
     * bingding seleced server config
     */
    private fun et(id: Int): EditText? = findViewById(id)
    private fun setEt(id: Int, value: String?) { et(id)?.text = Utils.getEditable(value.orEmpty()) }
    private fun getEt(id: Int): String = et(id)?.text?.toString()?.trim().orEmpty()
    private fun setSpinner(id: Int, values: Array<out String>, value: String?) {
        val idx = Utils.arrayFind(values, value.orEmpty())
        if (idx >= 0) findViewById<Spinner>(id)?.setSelection(idx)
    }
    private fun getSpinner(id: Int, values: Array<out String>): String =
        values.getOrElse(findViewById<Spinner>(id)?.selectedItemPosition ?: 0) { "" }

    private fun bindingPlugin(config: ServerConfig): Boolean {
        et_remarks.text = Utils.getEditable(config.remarks)
        et_address.text = Utils.getEditable(config.server.orEmpty())
        et_port.text = Utils.getEditable(config.serverPort ?: DEFAULT_PORT.toString())
        when (config.configType) {
            EConfigType.WIREGUARD, EConfigType.AMNEZIAWG -> {
                et_id.text = Utils.getEditable(config.secretKey.orEmpty())
                setEt(R.id.et_public_key, config.publicKey)
                setEt(R.id.et_preshared_key, config.preSharedKey)
                setEt(R.id.et_local_address, config.localAddress)
                setEt(R.id.et_dns, config.dns)
                setEt(R.id.et_mtu, config.mtu?.toString())
                setEt(R.id.et_allowed_ips, config.allowedIps)
                setEt(R.id.et_keepalive, config.persistentKeepalive?.toString())
                setEt(R.id.et_reserved, config.reserved)
                setEt(R.id.et_awg_jc, config.awgJc?.toString()); setEt(R.id.et_awg_jmin, config.awgJmin?.toString())
                setEt(R.id.et_awg_jmax, config.awgJmax?.toString()); setEt(R.id.et_awg_s1, config.awgS1?.toString())
                setEt(R.id.et_awg_s2, config.awgS2?.toString()); setEt(R.id.et_awg_s3, config.awgS3?.toString())
                setEt(R.id.et_awg_s4, config.awgS4?.toString()); setEt(R.id.et_awg_h1, config.awgH1)
                setEt(R.id.et_awg_h2, config.awgH2); setEt(R.id.et_awg_h3, config.awgH3); setEt(R.id.et_awg_h4, config.awgH4)
                setEt(R.id.et_awg_i1, config.awgI1); setEt(R.id.et_awg_i2, config.awgI2)
                setEt(R.id.et_awg_i3, config.awgI3); setEt(R.id.et_awg_i4, config.awgI4); setEt(R.id.et_awg_i5, config.awgI5)
            }
            EConfigType.HYSTERIA2, EConfigType.HYSTERIA1 -> {
                et_id.text = Utils.getEditable(config.password.orEmpty())
                setEt(R.id.et_sni, config.sni)
                sp_allow_insecure?.setSelection(if (config.insecure == false) 2 else 1)
                setEt(R.id.et_alpn, config.alpn)
                setEt(R.id.et_obfs_password, config.obfsPassword)
                setEt(R.id.et_port_hopping, config.portHopping)
                setEt(R.id.et_port_hopping_interval, config.portHoppingInterval)
                setEt(R.id.et_pin_sha256, config.pinSHA256)
                setEt(R.id.et_bandwidth_down, config.bandwidthDown)
                setEt(R.id.et_bandwidth_up, config.bandwidthUp)
                setEt(R.id.et_hy1_protocol, config.hy1Protocol ?: "udp")
            }
            EConfigType.SSH -> {
                setEt(R.id.et_username, config.username)
                et_id.text = Utils.getEditable(config.password.orEmpty())
                setEt(R.id.et_ssh_private_key, config.sshPrivateKey)
                setEt(R.id.et_ssh_passphrase, config.sshPassphrase)
                setEt(R.id.et_ssh_host_key, config.hostKeyFingerprint)
            }
            EConfigType.DNSTT, EConfigType.SLIPSTREAM -> {
                et_id.text = Utils.getEditable(config.publicKey.orEmpty())
                setSpinner(R.id.sp_resolver_mode, resources.getStringArray(R.array.resolver_modes), config.resolverMode ?: "udp")
                setSpinner(R.id.sp_congestion, resources.getStringArray(R.array.congestion_controls), config.congestionControl ?: "bbr")
                setEt(R.id.et_keepalive_ms, config.keepAliveInterval?.toString())
                setEt(R.id.et_cert, config.cert)
                setEt(R.id.et_resolver, config.resolver ?: "1.1.1.1:53")
                setSpinner(R.id.sp_inner_type, resources.getStringArray(R.array.inner_types), config.innerType ?: "socks")
                setEt(R.id.et_inner_user, config.username)
                setEt(R.id.et_inner_password, config.password)
                setEt(R.id.et_inner_method, config.method)
                setEt(R.id.et_ssh_private_key, config.sshPrivateKey)
                setEt(R.id.et_ssh_passphrase, config.sshPassphrase)
                setEt(R.id.et_ssh_host_key, config.hostKeyFingerprint)
            }
            else -> return false
        }
        return true
    }

    private fun savePlugin(config: ServerConfig, port: Int): Boolean {
        config.server = et_address.text.toString().trim()
        config.serverPort = port.toString()
        when (config.configType) {
            EConfigType.WIREGUARD, EConfigType.AMNEZIAWG -> {
                config.secretKey = et_id.text.toString().trim()
                config.password = config.secretKey
                config.publicKey = getEt(R.id.et_public_key).ifEmpty { null }
                config.preSharedKey = getEt(R.id.et_preshared_key).ifEmpty { null }
                config.localAddress = getEt(R.id.et_local_address).ifEmpty { null }
                config.dns = getEt(R.id.et_dns).ifEmpty { null }
                config.mtu = getEt(R.id.et_mtu).toIntOrNull()
                config.allowedIps = getEt(R.id.et_allowed_ips).ifEmpty { null }
                config.persistentKeepalive = getEt(R.id.et_keepalive).toIntOrNull()
                config.reserved = getEt(R.id.et_reserved).ifEmpty { null }
                config.awgJc = getEt(R.id.et_awg_jc).toIntOrNull(); config.awgJmin = getEt(R.id.et_awg_jmin).toIntOrNull()
                config.awgJmax = getEt(R.id.et_awg_jmax).toIntOrNull(); config.awgS1 = getEt(R.id.et_awg_s1).toIntOrNull()
                config.awgS2 = getEt(R.id.et_awg_s2).toIntOrNull(); config.awgS3 = getEt(R.id.et_awg_s3).toIntOrNull()
                config.awgS4 = getEt(R.id.et_awg_s4).toIntOrNull(); config.awgH1 = getEt(R.id.et_awg_h1).ifEmpty { null }
                config.awgH2 = getEt(R.id.et_awg_h2).ifEmpty { null }; config.awgH3 = getEt(R.id.et_awg_h3).ifEmpty { null }
                config.awgH4 = getEt(R.id.et_awg_h4).ifEmpty { null }; config.awgI1 = getEt(R.id.et_awg_i1).ifEmpty { null }
                config.awgI2 = getEt(R.id.et_awg_i2).ifEmpty { null }; config.awgI3 = getEt(R.id.et_awg_i3).ifEmpty { null }
                config.awgI4 = getEt(R.id.et_awg_i4).ifEmpty { null }; config.awgI5 = getEt(R.id.et_awg_i5).ifEmpty { null }
            }
            EConfigType.HYSTERIA2, EConfigType.HYSTERIA1 -> {
                config.password = et_id.text.toString().trim()
                config.sni = getEt(R.id.et_sni).ifEmpty { null }
                val sel = sp_allow_insecure?.selectedItemPosition ?: 1
                config.insecure = if (allowinsecures[sel].isBlank()) {
                    settingsStorage?.decodeBool(PREF_ALLOW_INSECURE, true) ?: true
                } else allowinsecures[sel].toBoolean()
                config.alpn = getEt(R.id.et_alpn).ifEmpty { null }
                config.obfsPassword = getEt(R.id.et_obfs_password).ifEmpty { null }
                config.portHopping = getEt(R.id.et_port_hopping).ifEmpty { null }
                config.portHoppingInterval = getEt(R.id.et_port_hopping_interval).ifEmpty { null }
                config.pinSHA256 = getEt(R.id.et_pin_sha256).ifEmpty { null }
                config.bandwidthDown = getEt(R.id.et_bandwidth_down).ifEmpty { null }
                config.bandwidthUp = getEt(R.id.et_bandwidth_up).ifEmpty { null }
                config.hy1Protocol = getEt(R.id.et_hy1_protocol).ifEmpty { "udp" }
                config.security = "tls"
            }
            EConfigType.SSH -> {
                config.username = getEt(R.id.et_username).ifEmpty { null }
                config.password = et_id.text.toString().trim().ifEmpty { null }
                config.sshPrivateKey = getEt(R.id.et_ssh_private_key).ifEmpty { null }
                config.sshPassphrase = getEt(R.id.et_ssh_passphrase).ifEmpty { null }
                config.hostKeyFingerprint = getEt(R.id.et_ssh_host_key).ifEmpty { null }
                if (config.password.isNullOrEmpty() && config.sshPrivateKey.isNullOrEmpty()) {
                    toast(R.string.server_lab_id); return false
                }
            }
            EConfigType.DNSTT, EConfigType.SLIPSTREAM -> {
                config.publicKey = et_id.text.toString().trim().ifEmpty { null }
                config.resolverMode = getSpinner(R.id.sp_resolver_mode, resources.getStringArray(R.array.resolver_modes))
                config.congestionControl = getSpinner(R.id.sp_congestion, resources.getStringArray(R.array.congestion_controls))
                config.keepAliveInterval = getEt(R.id.et_keepalive_ms).toIntOrNull()
                config.cert = getEt(R.id.et_cert).ifEmpty { null }
                config.resolver = getEt(R.id.et_resolver).ifEmpty { "1.1.1.1:53" }
                config.innerType = getSpinner(R.id.sp_inner_type, resources.getStringArray(R.array.inner_types))
                config.username = getEt(R.id.et_inner_user).ifEmpty { null }
                config.password = getEt(R.id.et_inner_password).ifEmpty { null }
                config.method = getEt(R.id.et_inner_method).ifEmpty { null }
                config.sshPrivateKey = getEt(R.id.et_ssh_private_key).ifEmpty { null }
                config.sshPassphrase = getEt(R.id.et_ssh_passphrase).ifEmpty { null }
                config.hostKeyFingerprint = getEt(R.id.et_ssh_host_key).ifEmpty { null }
            }
            else -> return false
        }
        config.syncPluginOutbound()
        return true
    }

    private fun bindingServer(config: ServerConfig): Boolean {
        if (config.isPluginProfile()) return bindingPlugin(config)
        val outbound = config.getProxyOutbound() ?: return false
        val streamSetting = config.outboundBean?.streamSettings ?: return false

        et_remarks.text = Utils.getEditable(config.remarks)
        et_address.text = Utils.getEditable(outbound.getServerAddress().orEmpty())
        et_port.text = Utils.getEditable(outbound.getServerPort()?.toString() ?: DEFAULT_PORT.toString())
        et_id.text = Utils.getEditable(outbound.getPassword().orEmpty())
        et_alterId?.text = Utils.getEditable(outbound.settings?.vnext?.get(0)?.users?.get(0)?.alterId.toString())
        if (config.configType == EConfigType.SOCKS) {
            et_security?.text = Utils.getEditable(outbound.settings?.servers?.get(0)?.users?.get(0)?.user.orEmpty())
        } else if (config.configType == EConfigType.VLESS) {
            et_security?.text = Utils.getEditable(outbound.getSecurityEncryption().orEmpty())
            val flow = Utils.arrayFind(flows, outbound.settings?.vnext?.get(0)?.users?.get(0)?.flow.orEmpty())
            if (flow >= 0) {
                sp_flow?.setSelection(flow)
            }
        } else if (config.configType == EConfigType.TROJAN) {
            val flow = Utils.arrayFind(flows, outbound.settings?.servers?.get(0)?.flow.orEmpty())
            if (flow >= 0) {
                sp_flow?.setSelection(flow)
            }
        }
        val securityEncryptions = if (config.configType == EConfigType.SHADOWSOCKS) shadowsocksSecuritys else securitys
        val security = Utils.arrayFind(securityEncryptions, outbound.getSecurityEncryption().orEmpty())
        if (security >= 0) {
            sp_security?.setSelection(security)
        }

        // Old xtls profiles bind as tls.
        val boundSecurity = if (streamSetting.security == V2rayConfig.XTLS) {
            V2rayConfig.TLS
        } else {
            streamSetting.security
        }
        val streamSecurity = Utils.arrayFind(streamSecuritys, boundSecurity)
        if (streamSecurity >= 0) {
            sp_stream_security?.setSelection(streamSecurity)
        }
        // allowInsecure pre-selected true unless a TLS profile stored false.
        sp_allow_insecure?.setSelection(1)
        (streamSetting.tlsSettings ?: streamSetting.xtlsSettings)?.let { tlsSetting ->
            val allowinsecure = Utils.arrayFind(allowinsecures, tlsSetting.allowInsecure.toString())
            if (allowinsecure >= 0) {
                sp_allow_insecure?.setSelection(allowinsecure)
            }
            et_sni?.text = Utils.getEditable(tlsSetting.serverName)
            tlsSetting.fingerprint?.let {
                val utlsIndex = Utils.arrayFind(uTlsItems, it)
                if (utlsIndex >= 0) sp_stream_fingerprint?.setSelection(utlsIndex)
            }
            tlsSetting.alpn?.let {
                val alpnIndex = Utils.arrayFind(alpns, Utils.removeWhiteSpace(it.joinToString()).orEmpty())
                if (alpnIndex >= 0) sp_stream_alpn?.setSelection(alpnIndex)
            }
        }
        streamSetting.realitySettings?.let { r ->
            et_sni?.text = Utils.getEditable(r.serverName.orEmpty())
            et_public_key?.text = Utils.getEditable(r.publicKey.orEmpty())
            et_short_id?.text = Utils.getEditable(r.shortId.orEmpty())
            et_spider_x?.text = Utils.getEditable(r.spiderX.orEmpty())
            val utlsIndex = Utils.arrayFind(uTlsItems, r.fingerprint ?: "chrome")
            if (utlsIndex >= 0) sp_stream_fingerprint?.setSelection(utlsIndex)
        }
        et_extra?.text = Utils.getEditable(config.xhttpExtra.orEmpty())
        sp_mux_state?.setSelection((config.muxState ?: 0).coerceIn(0, 2))
        val boundNetwork = if (streamSetting.network == "splithttp") "xhttp" else streamSetting.network
        val network = Utils.arrayFind(networks, boundNetwork)
        if (network >= 0) {
            sp_network?.setSelection(network)
        }
        return true
    }

    /**
     * clear or init server config
     */
    private fun clearServer(): Boolean {
        et_remarks.text = null
        et_address.text = null
        et_port.text = Utils.getEditable(DEFAULT_PORT.toString())
        et_id.text = null
        et_alterId?.text = Utils.getEditable("0")
        sp_security?.setSelection(0)
        sp_network?.setSelection(0)

        sp_header_type?.setSelection(0)
        et_request_host?.text = null
        et_path?.text = null
        sp_stream_security?.setSelection(0)
        sp_allow_insecure?.setSelection(1)
        et_sni?.text = null
        et_public_key?.text = null
        et_short_id?.text = null
        et_spider_x?.text = null
        et_extra?.text = null
        sp_mux_state?.setSelection(0)
        sp_stream_fingerprint?.setSelection(0)
        sp_stream_alpn?.setSelection(0)

        //et_security.text = null
        sp_flow?.setSelection(0)
        when (createConfigType) {
            EConfigType.SSH -> et_port.text = Utils.getEditable("22")
            EConfigType.DNSTT, EConfigType.SLIPSTREAM -> {
                et_port.text = Utils.getEditable("53")
                setEt(R.id.et_resolver, "1.1.1.1:53")
                setEt(R.id.et_inner_method, "aes-256-gcm")
            }
            EConfigType.AMNEZIAWG -> {
                setEt(R.id.et_mtu, "1280")
                setEt(R.id.et_allowed_ips, "0.0.0.0/0, ::/0")
                setEt(R.id.et_dns, "1.1.1.1")
                setEt(R.id.et_local_address, AppConfig.WIREGUARD_LOCAL_ADDRESS_V4)
            }
            EConfigType.WIREGUARD -> {
                setEt(R.id.et_mtu, AppConfig.WIREGUARD_LOCAL_MTU)
                setEt(R.id.et_local_address, AppConfig.WIREGUARD_LOCAL_ADDRESS_V4)
                setEt(R.id.et_reserved, "0,0,0")
            }
            EConfigType.HYSTERIA1 -> setEt(R.id.et_hy1_protocol, "udp")
            else -> { }
        }
        return true
    }

    /**
     * save server config
     */
    private fun saveServer(): Boolean {
        if (TextUtils.isEmpty(et_remarks.text.toString())) {
            toast(R.string.server_lab_remarks)
            return false
        }
        if (TextUtils.isEmpty(et_address.text.toString())) {
            toast(R.string.server_lab_address)
            return false
        }
        val port = Utils.parseInt(et_port.text.toString())
        val effectiveType = MmkvManager.decodeServerConfig(editGuid)?.configType ?: createConfigType
        if (port <= 0 && effectiveType != EConfigType.HYSTERIA2) {
            toast(R.string.server_lab_port)
            return false
        }
        val config = MmkvManager.decodeServerConfig(editGuid) ?: ServerConfig.create(createConfigType)
        if (config.configType != EConfigType.SOCKS && config.configType != EConfigType.SSH &&
            config.configType != EConfigType.SLIPSTREAM && TextUtils.isEmpty(et_id.text.toString())) {
            toast(R.string.server_lab_id)
            return false
        }
        sp_stream_security?.let {
            if (config.configType == EConfigType.TROJAN && TextUtils.isEmpty(streamSecuritys[it.selectedItemPosition])) {
                toast(R.string.server_lab_stream_security)
                return false
            }
        }
        et_alterId?.let {
            val alterId = Utils.parseInt(it.text.toString())
            if (alterId < 0) {
                toast(R.string.server_lab_alterid)
                return false
            }
        }

        config.remarks = et_remarks.text.toString().trim()
        if (config.isPluginProfile()) {
            if (!savePlugin(config, if (port > 0) port else 443)) return false
            if (config.subscriptionId.isEmpty() && !subscriptionId.isNullOrEmpty()) {
                config.subscriptionId = subscriptionId!!
            }
            MmkvManager.encodeServerConfig(editGuid, config)
            toast(R.string.toast_success)
            finish()
            return true
        }
        config.outboundBean?.settings?.vnext?.get(0)?.let { vnext ->
            saveVnext(vnext, port, config)
        }
        config.outboundBean?.settings?.servers?.get(0)?.let { server ->
            saveServers(server, port, config)
        }
        val streamOk = config.outboundBean?.streamSettings?.let {
            saveStreamSettings(it, config)
        } ?: true
        if (!streamOk) {
            return false
        }
        if(config.subscriptionId.isEmpty() && !subscriptionId.isNullOrEmpty()) {
            config.subscriptionId = subscriptionId!!
        }

        MmkvManager.encodeServerConfig(editGuid, config)
        toast(R.string.toast_success)
        finish()
        return true
    }

    private fun saveVnext(vnext: V2rayConfig.OutboundBean.OutSettingsBean.VnextBean, port: Int, config: ServerConfig) {
        vnext.address = et_address.text.toString().trim()
        vnext.port = port
        vnext.users[0].id = et_id.text.toString().trim()
        if (config.configType == EConfigType.VMESS) {
            vnext.users[0].alterId = Utils.parseInt(et_alterId?.text.toString())
            vnext.users[0].security = securitys[sp_security?.selectedItemPosition ?: 0]
        } else if (config.configType == EConfigType.VLESS) {
            vnext.users[0].encryption = et_security?.text.toString().trim()
            vnext.users[0].flow = flows[sp_flow?.selectedItemPosition ?: 0]
        }
    }

    private fun saveServers(server: V2rayConfig.OutboundBean.OutSettingsBean.ServersBean, port: Int, config: ServerConfig) {
        server.address = et_address.text.toString().trim()
        server.port = port
        if (config.configType == EConfigType.SHADOWSOCKS) {
            server.password = et_id.text.toString().trim()
            server.method = shadowsocksSecuritys[sp_security?.selectedItemPosition ?: 0]
        } else if (config.configType == EConfigType.SOCKS) {
            if (TextUtils.isEmpty(et_security?.text) && TextUtils.isEmpty(et_id.text)) {
                server.users = null
            } else {
                val socksUsersBean = V2rayConfig.OutboundBean.OutSettingsBean.ServersBean.SocksUsersBean()
                socksUsersBean.user = et_security?.text.toString().trim()
                socksUsersBean.pass = et_id.text.toString().trim()
                server.users = listOf(socksUsersBean)
            }
        } else if (config.configType == EConfigType.TROJAN) {
            server.password = et_id.text.toString().trim()
            server.flow =
                    if (streamSecuritys[sp_stream_security?.selectedItemPosition ?: 0].isNotEmpty()) {
                        flows[sp_flow?.selectedItemPosition ?: 0]
                    } else {
                        ""
                    }
        }
    }

    private fun saveStreamSettings(streamSetting: V2rayConfig.OutboundBean.StreamSettingsBean, config: ServerConfig): Boolean {
        val network = sp_network?.selectedItemPosition ?: return true
        val types = transportTypes(networks[network])
        val type = (sp_header_type?.selectedItemPosition ?: 0).coerceIn(0, types.size - 1)
        val requestHost = et_request_host?.text?.toString()?.trim() ?: return true
        val path = et_path?.text?.toString()?.trim() ?: return true
        val sniField = et_sni?.text?.toString()?.trim() ?: return true
        val allowInsecureField = sp_allow_insecure?.selectedItemPosition ?: return true
        val streamSecurity = sp_stream_security?.selectedItemPosition ?: return true
        val utlsIndex = sp_stream_fingerprint?.selectedItemPosition ?: return true
        val alpnIndex = sp_stream_alpn?.selectedItemPosition ?: return true
        val security = streamSecuritys[streamSecurity]

        var sni = streamSetting.populateTransportSettings(
                transport = networks[network],
                headerType = types[type],
                host = requestHost,
                path = path,
                seed = path,
                quicSecurity = requestHost,
                key = path,
                mode = types[type],
                serviceName = path,
                authority = requestHost,
                xhttpMode = if (networks[network] == "xhttp") types[type] else null
        )
        if (sniField.isNotBlank()) {
            sni = sniField
        }
        if (security == V2rayConfig.REALITY) {
            val pbk = et_public_key?.text?.toString()?.trim()
            val sid = et_short_id?.text?.toString()?.trim()
            when {
                sni.isBlank() -> { toast(R.string.toast_reality_missing_sni); return false }
                pbk.isNullOrBlank() -> { toast(R.string.toast_reality_missing_pbk); return false }
                !Utils.isValidRealityPublicKey(pbk) -> { toast(R.string.toast_reality_invalid_pbk); return false }
                !Utils.isValidRealityShortId(sid) -> { toast(R.string.toast_reality_invalid_sid); return false }
            }
        }
        if (networks[network] == "xhttp") {
            val extra = et_extra?.text?.toString()?.trim()
            if (!extra.isNullOrBlank()) {
                val valid = try {
                    com.google.gson.JsonParser.parseString(extra).isJsonObject
                } catch (e: Exception) {
                    false
                }
                if (!valid) {
                    toast(R.string.toast_xhttp_extra_invalid)
                    return false
                }
                config.xhttpExtra = extra
            } else {
                config.xhttpExtra = null
            }
        }
        config.muxState = sp_mux_state?.selectedItemPosition ?: 0
        val allowInsecure = if (allowinsecures[allowInsecureField].isBlank()) {
            settingsStorage?.decodeBool(PREF_ALLOW_INSECURE, true) ?: true
        } else {
            allowinsecures[allowInsecureField].toBoolean()
        }

        streamSetting.populateTlsSettings(security, allowInsecure, sni, uTlsItems[utlsIndex], alpns[alpnIndex],
                et_public_key?.text?.toString()?.trim(),
                et_short_id?.text?.toString()?.trim(),
                et_spider_x?.text?.toString()?.trim())
        return true
    }

    private fun transportTypes(network: String?): Array<out String> {
        return if (network == "tcp") {
            tcpTypes
        } else if (network == "kcp" || network == "quic") {
            kcpAndQuicTypes
        } else if (network == "grpc") {
            grpcModes
        } else if (network == "xhttp") {
            xhttpModes
        } else {
            arrayOf("---")
        }
    }

    /**
     * save server config
     */
    private fun deleteServer(): Boolean {
        if (editGuid.isNotEmpty()) {
            if (editGuid != mainStorage?.decodeString(MmkvManager.KEY_SELECTED_SERVER)) {
                if (settingsStorage?.decodeBool(AppConfig.PREF_CONFIRM_REMOVE) == true) {
                    AlertDialog.Builder(this).setMessage(R.string.del_config_comfirm)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            MmkvManager.removeServer(editGuid)
                            finish()
                        }
                        .show()
                } else {
                    MmkvManager.removeServer(editGuid)
                    finish()
                }
            }
        }
        return true
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.action_server, menu)
        val delButton = menu.findItem(R.id.del_config)
        val saveButton = menu.findItem(R.id.save_config)

        if (editGuid.isNotEmpty()) {
            if (isRunning) {
                delButton?.isVisible = false
                saveButton?.isVisible = false
            }
        } else {
            delButton?.isVisible = false
        }

        return super.onCreateOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {
        R.id.del_config -> {
            deleteServer()
            true
        }
        R.id.save_config -> {
            saveServer()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }
}
