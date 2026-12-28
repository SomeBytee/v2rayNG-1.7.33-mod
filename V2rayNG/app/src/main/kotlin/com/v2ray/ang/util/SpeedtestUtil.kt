package com.v2ray.ang.util

import android.content.Context
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.responseLength
import kotlinx.coroutines.isActive
import libv2ray.Libv2ray
import java.io.IOException
import java.net.*
import java.util.*
import kotlin.coroutines.coroutineContext

object SpeedtestUtil {

    private val tcpTestingSockets = ArrayList<Socket?>()

    suspend fun tcping(url: String, port: Int): Long {
        var time = -1L
        for (k in 0 until 2) {
            val one = socketConnectTime(url, port)
            if (!coroutineContext.isActive) {
                break
            }
            if (one != -1L && (time == -1L || one < time)) {
                time = one
            }
        }
        return time
    }

    fun realPing(config: String): Long {
        return try {
            // Plain-HTTP DelayTestUrl (Mod2); custom delay-test URL respected.
            val custom = MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL)
            val url = if (!custom.isNullOrBlank()) custom else AppConfig.DelayTestUrl
            Libv2ray.measureOutboundDelay(config, url)
        } catch (e: Exception) {
            Log.d(AppConfig.ANG_PACKAGE, "realPing: $e")
            -1L
        }
    }

    fun ping(url: String): String {
        try {
            val command = "/system/bin/ping -c 3 $url"
            val process = Runtime.getRuntime().exec(command)
            val allText = process.inputStream.bufferedReader().use { it.readText() }
            if (!TextUtils.isEmpty(allText)) {
                val tempInfo = allText.substring(allText.indexOf("min/avg/max/mdev") + 19)
                val temps = tempInfo.split("/".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()
                if (temps.count() > 0 && temps[0].length < 10) {
                    return temps[0].toFloat().toInt().toString() + "ms"
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return "-1ms"
    }

    fun socketConnectTime(url: String, port: Int): Long {
        try {
            val socket = Socket()
            synchronized(this) {
                tcpTestingSockets.add(socket)
            }
            val start = System.currentTimeMillis()
            socket.connect(InetSocketAddress(url, port),3000)
            val time = System.currentTimeMillis() - start
            synchronized(this) {
                tcpTestingSockets.remove(socket)
            }
            socket.close()
            return time
        } catch (e: UnknownHostException) {
            e.printStackTrace()
        } catch (e: IOException) {
            Log.d(AppConfig.ANG_PACKAGE, "socketConnectTime IOException: $e")
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return -1
    }

    fun closeAllTcpSockets() {
        synchronized(this) {
            tcpTestingSockets.forEach {
                it?.close()
            }
            tcpTestingSockets.clear()
        }
    }

    fun testConnection(context: Context, port: Int): String {
        // return V2RayVpnService.measureV2rayDelay()
        var result: String
        var conn: HttpURLConnection? = null

        try {
            val url = URL("https",
                    "www.google.com",
                    "/generate_204")

            conn = url.openConnection(
                    Proxy(Proxy.Type.HTTP,
                            InetSocketAddress("127.0.0.1", port))) as HttpURLConnection
            conn.connectTimeout = 30000
            conn.readTimeout = 30000
            conn.setRequestProperty("Connection", "close")
            conn.instanceFollowRedirects = false
            conn.useCaches = false

            val start = SystemClock.elapsedRealtime()
            val code = conn.responseCode
            val elapsed = SystemClock.elapsedRealtime() - start

            if (code == 204 || code == 200 && conn.responseLength == 0L) {
                result = context.getString(R.string.connection_test_available, elapsed)
            } else {
                throw IOException(context.getString(R.string.connection_test_error_status_code, code))
            }
        } catch (e: IOException) {
            // network exception
            Log.d(AppConfig.ANG_PACKAGE, "testConnection IOException: " + Log.getStackTraceString(e))
            result = context.getString(R.string.connection_test_error, e.message)
        } catch (e: Exception) {
            // library exception, eg sumsung
            Log.d(AppConfig.ANG_PACKAGE, "testConnection Exception: " + Log.getStackTraceString(e))
            result = context.getString(R.string.connection_test_error, e.message)
        } finally {
            conn?.disconnect()
        }

        return result
    }

    fun getLibVersion(): String {
        return Libv2ray.checkVersionX()
    }


    fun batchDelayTestUrl(): String {
        val custom = MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL)
        return if (!custom.isNullOrBlank()) custom else AppConfig.DelayTestUrl
    }

    /**
     * Real-delay test through a loopback SOCKS5 sidecar. Manual SOCKS5
     * CONNECT with domain atyp so the hostname is resolved inside the
     * tunnel (never locally), then HTTP/TLS to the delay-test URL.
     * Returns (elapsedMs or -1, classification): OK, DNS_FAIL,
     * TCP_TIMEOUT, TCP_FAIL, TLS_FAIL, HTTP_STATUS, SOCKS_FAIL.
     */
    fun testSocksConnection(port: Int, timeoutMs: Int = 6000, urlOverride: String? = null): Pair<Long, String> {
        val url = try { URL(urlOverride ?: batchDelayTestUrl()) } catch (e: Exception) {
            return -1L to "CONFIG_INVALID"
        }
        val host = url.host
        val isTls = url.protocol.equals("https", ignoreCase = true)
        val destPort = if (url.port > 0) url.port else if (isTls) 443 else 80
        val path = if (url.path.isNullOrEmpty()) "/" else url.path
        val start = SystemClock.elapsedRealtime()
        var socket: Socket? = null
        try {
            socket = Socket()
            socket.connect(InetSocketAddress(AppConfig.LOOPBACK, port), 2000)
            socket.soTimeout = timeoutMs
            val out = socket.getOutputStream()
            val inp = socket.getInputStream()
            // SOCKS5 greeting: no-auth
            out.write(byteArrayOf(0x05, 0x01, 0x00)); out.flush()
            val greet = ByteArray(2)
            if (!readFully(inp, greet) || greet[0] != 0x05.toByte()) {
                return -1L to "SOCKS_FAIL"
            }
            // CONNECT with domain atyp
            val hostBytes = host.toByteArray(Charsets.UTF_8)
            val req = ByteArray(4 + 1 + hostBytes.size + 2)
            req[0] = 0x05; req[1] = 0x01; req[2] = 0x00; req[3] = 0x03
            req[4] = hostBytes.size.toByte()
            hostBytes.copyInto(req, 5)
            req[5 + hostBytes.size] = (destPort shr 8).toByte()
            req[6 + hostBytes.size] = destPort.toByte()
            out.write(req); out.flush()
            val head = ByteArray(4)
            if (!readFully(inp, head)) return -1L to "SOCKS_FAIL"
            if (head[1] != 0x00.toByte()) {
                val cls = when (head[1].toInt()) {
                    0x04 -> "TCP_FAIL"       // host unreachable (often DNS in tunnel)
                    0x05 -> "TCP_FAIL"       // connection refused
                    0x06 -> "TCP_TIMEOUT"
                    else -> "SOCKS_FAIL"
                }
                return -1L to cls
            }
            val addrLen = when (head[3].toInt()) {
                0x01 -> 4
                0x04 -> 16
                0x03 -> { val b = ByteArray(1); if (!readFully(inp, b)) return -1L to "SOCKS_FAIL"; b[0].toInt() and 0xff }
                else -> return -1L to "SOCKS_FAIL"
            }
            if (!readFully(inp, ByteArray(addrLen + 2))) return -1L to "SOCKS_FAIL"

            var stream: Socket = socket
            if (isTls) {
                val ssl = (javax.net.ssl.SSLSocketFactory.getDefault()
                    as javax.net.ssl.SSLSocketFactory)
                    .createSocket(socket, host, destPort, true) as javax.net.ssl.SSLSocket
                ssl.soTimeout = timeoutMs
                try {
                    ssl.startHandshake()
                } catch (e: java.net.SocketTimeoutException) {
                    return -1L to "TCP_TIMEOUT"
                } catch (e: Exception) {
                    Log.d(AppConfig.ANG_PACKAGE, "testSocks TLS: $e")
                    return -1L to "TLS_FAIL"
                }
                stream = ssl
            }
            val reqText = "GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"
            stream.getOutputStream().write(reqText.toByteArray(Charsets.UTF_8))
            stream.getOutputStream().flush()
            val buf = ByteArray(1024)
            val n = stream.getInputStream().read(buf)
            if (n <= 0) return -1L to "TCP_FAIL"
            val statusLine = String(buf, 0, n, Charsets.UTF_8).lineSequence().firstOrNull().orEmpty()
            val code = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: -1
            val elapsed = SystemClock.elapsedRealtime() - start
            return if (code == 204 || code == 200) elapsed to "OK"
            else -1L to "HTTP_STATUS_$code"
        } catch (e: java.net.SocketTimeoutException) {
            return -1L to "TCP_TIMEOUT"
        } catch (e: Exception) {
            Log.d(AppConfig.ANG_PACKAGE, "testSocksConnection: $e")
            return -1L to "TCP_FAIL"
        } finally {
            try { socket?.close() } catch (e: Exception) { }
        }
    }

    private fun readFully(inp: java.io.InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    fun getLibVersion(): String {
        return Libv2ray.checkVersionX()
    }


}
