package com.v2ray.ang.util

import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlin.random.Random

/**
 * Mod5: DNS Changer mode.
 *
 * Standalone DNS-only VPN: the TUN advertises the chosen DNS
 * server(s) and routes ONLY those IPs (/32 or /128) into the
 * tunnel; everything else bypasses the VPN entirely. DNS packets
 * go tun2socks -> core socks inbound -> freedom (direct) outbound.
 * The app itself is excluded from the TUN, so the core's upstream
 * sockets cannot loop.
 *
 * The chosen IPs live only in app MMKV storage. Nothing is
 * hardcoded for any particular server and IPs are never logged
 * (presence only).
 */
object DnsChanger {
    private val settingsStorage by lazy {
        MMKV.mmkvWithID(MmkvManager.ID_SETTING, MMKV.MULTI_PROCESS_MODE)
    }

    fun primary(): String =
        settingsStorage?.decodeString(AppConfig.PREF_DNS_CHANGER_PRIMARY).orEmpty()

    fun secondary(): String =
        settingsStorage?.decodeString(AppConfig.PREF_DNS_CHANGER_SECONDARY).orEmpty()

    fun save(primary: String, secondary: String) {
        settingsStorage?.encode(AppConfig.PREF_DNS_CHANGER_PRIMARY, normalize(primary))
        settingsStorage?.encode(AppConfig.PREF_DNS_CHANGER_SECONDARY, normalize(secondary))
    }

    /** Desired state: survives process death so a sticky service
     *  restart resumes DNS mode instead of a config. Cleared on
     *  any stop and whenever a config connection is started. */
    fun isDesiredActive(): Boolean =
        settingsStorage?.decodeBool(AppConfig.PREF_DNS_CHANGER_ACTIVE) == true

    fun setDesiredActive(active: Boolean) {
        settingsStorage?.encode(AppConfig.PREF_DNS_CHANGER_ACTIVE, active)
    }

    /** Trim and strip IPv6 brackets; stored/used bare. */
    fun normalize(value: String): String {
        var v = value.trim()
        if (v.startsWith("[") && v.endsWith("]") && v.length > 2) {
            v = v.substring(1, v.length - 1)
        }
        return v
    }

    fun isValidIp(value: String): Boolean {
        val v = normalize(value)
        return v.isNotEmpty() && Utils.isPureIpAddress(v)
    }

    fun isIpv6(value: String): Boolean = normalize(value).contains(':')

    /** Valid chosen servers, primary first, de-duplicated. */
    fun servers(): List<String> =
        listOf(primary(), secondary())
            .map { normalize(it) }
            .filter { it.isNotEmpty() && Utils.isPureIpAddress(it) }
            .distinct()

    /**
     * Minimal core config for DNS-only mode: socks inbound (the
     * port tun2socks already points at) + freedom outbound.
     * No dns/routing/sniffing sections: nothing may rewrite the
     * destination, the packet must reach the real DNS server IP.
     */
    fun coreConfig(socksPort: Int, logLevel: String): String {
        val level = logLevel.ifBlank { "warning" }
        return """
            {
              "log": {"loglevel": "$level"},
              "inbounds": [
                {
                  "tag": "socks-in",
                  "port": $socksPort,
                  "listen": "127.0.0.1",
                  "protocol": "socks",
                  "settings": {"auth": "noauth", "udp": true}
                }
              ],
              "outbounds": [
                {"tag": "direct", "protocol": "freedom"}
              ]
            }
        """.trimIndent()
    }
}

/**
 * Minimal hand-rolled DNS A-query client for the Test button.
 * Sends one UDP query straight to the chosen server IP (the app
 * is excluded from its own TUN, so this reaches the real server
 * whether DNS mode or a config is active, and cannot loop).
 */
object DnsQuery {

    data class Result(
        val ips: List<String>,
        val ms: Long,
        val rcode: Int,
        val error: String = ""
    )

    fun isValidDomain(domain: String): Boolean {
        val d = domain.trim().trimEnd('.')
        if (d.isEmpty() || d.length > 253) return false
        return d.split('.').all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                label.all { it.isLetterOrDigit() || it == '-' } &&
                !label.startsWith('-') && !label.endsWith('-')
        }
    }

    fun buildQuery(domain: String, id: Int): ByteArray {
        val labels = domain.trim().trimEnd('.').split('.')
        val out = ArrayList<Byte>(64)
        fun u16(v: Int) {
            out.add((v shr 8).toByte())
            out.add(v.toByte())
        }
        u16(id and 0xFFFF)
        u16(0x0100) // RD
        u16(1)      // QDCOUNT
        u16(0); u16(0); u16(0)
        for (label in labels) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.add(bytes.size.toByte())
            bytes.forEach { out.add(it) }
        }
        out.add(0)
        u16(1) // QTYPE A
        u16(1) // QCLASS IN
        return ByteArray(out.size) { out[it] }
    }

    /** Parse A/AAAA answers. Returns (ips, rcode). Never throws
     *  on malformed input; returns empty ips instead. */
    fun parseAnswers(data: ByteArray, length: Int): Pair<List<String>, Int> {
        try {
            if (length < 12) return Pair(emptyList(), -1)
            fun u16(off: Int): Int =
                ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)
            val rcode = data[3].toInt() and 0x0F
            val qd = u16(4)
            val an = u16(6)
            var pos = 12
            fun skipName(): Boolean {
                while (true) {
                    if (pos >= length) return false
                    val len = data[pos].toInt() and 0xFF
                    when {
                        len == 0 -> {
                            pos += 1
                            return true
                        }
                        len and 0xC0 == 0xC0 -> {
                            pos += 2
                            return pos <= length
                        }
                        else -> pos += 1 + len
                    }
                }
            }
            repeat(qd) {
                if (!skipName()) return Pair(emptyList(), rcode)
                pos += 4 // QTYPE + QCLASS
                if (pos > length) return Pair(emptyList(), rcode)
            }
            val ips = mutableListOf<String>()
            repeat(an) {
                if (!skipName()) return Pair(ips, rcode)
                if (pos + 10 > length) return Pair(ips, rcode)
                val type = u16(pos)
                val rdlen = u16(pos + 8)
                pos += 10
                if (pos + rdlen > length) return Pair(ips, rcode)
                if (type == 1 && rdlen == 4) {
                    ips.add((0 until 4).joinToString(".") {
                        (data[pos + it].toInt() and 0xFF).toString()
                    })
                } else if (type == 28 && rdlen == 16) {
                    val sb = StringBuilder()
                    var i = 0
                    while (i < 16) {
                        if (i > 0) sb.append(':')
                        sb.append(u16(pos + i).toString(16))
                        i += 2
                    }
                    ips.add(sb.toString())
                }
                pos += rdlen
            }
            return Pair(ips, rcode)
        } catch (e: Exception) {
            return Pair(emptyList(), -1)
        }
    }

    /** Blocking; call off the main thread. Named failures only. */
    fun test(serverIp: String, domain: String, timeoutMs: Int = 3000): Result {
        val start = System.currentTimeMillis()
        return try {
            val address = InetAddress.getByName(DnsChanger.normalize(serverIp))
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.connect(address, 53)
                val query = buildQuery(domain, Random.nextInt(0x10000))
                socket.send(DatagramPacket(query, query.size))
                val buf = ByteArray(2048)
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                val ms = System.currentTimeMillis() - start
                val (ips, rcode) = parseAnswers(buf, packet.length)
                when {
                    rcode != 0 -> Result(ips, ms, rcode, "server error (rcode $rcode)")
                    ips.isEmpty() -> Result(ips, ms, rcode, "no A record in answer")
                    else -> Result(ips, ms, rcode)
                }
            }
        } catch (e: SocketTimeoutException) {
            Result(emptyList(), System.currentTimeMillis() - start, -1, "timeout")
        } catch (e: Exception) {
            Result(emptyList(), System.currentTimeMillis() - start, -1,
                "unreachable (${e.javaClass.simpleName})")
        }
    }
}
