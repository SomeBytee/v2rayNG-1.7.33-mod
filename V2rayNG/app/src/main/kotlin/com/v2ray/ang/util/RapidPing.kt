package com.v2ray.ang.util

import android.os.SystemClock
import android.util.Log
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.LOOPBACK
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Mod2 rapid connected ping (ported from 1.9.39 Mod8), modelled on the user's Nekoray-mod PC
 * test: plain-HTTP URL test (default http://cp.cloudflare.com/,
 * 3 s timeout) against the LIVE outbound, "Testing" -> "X ms"
 * per tap. The old path paid a fresh SOCKS + TCP + TLS + HTTP
 * handshake on every tap (https gstatic), inflating the number
 * (especially Hysteria2: QUIC session setup per tap) and making
 * tap-tap-tap feel dead.
 *
 * Here two warm keep-alive HTTP connections through the tunnel
 * (dedicated ping inbound routed straight to the proxy outbound,
 * so routing rules can never send the test direct) are kept open:
 * pre-warmed on connect, kept warm while connected, and raced on
 * every tap — first response wins, the loser is drained so its
 * connection stays warm. Every tap is a real fresh request; only
 * the handshake is reused, exactly like a browser. A custom
 * delay-test URL in Settings is respected as the single endpoint.
 */
object RapidPing {

    data class Result(
        val ms: Long,
        val error: String,
        val warm: Boolean,
        val endpoint: String,
        val connectMs: Long
    )

    private data class Endpoint(
        val host: String,
        val port: Int,
        val path: String,
        val tls: Boolean
    )

    private class Warm(val ep: Endpoint) {
        val lock = Any()
        var socket: Socket? = null
        var input: BufferedInputStream? = null
        @Volatile var lastUsed: Long = 0L
    }

    private const val DEADLINE_MS = 3000L // Nekoray UrlTest timeout
    private const val KEEP_WARM_IDLE_MS = 20000L

    @Volatile private var socksPort: Int = 0
    private val epoch = AtomicInteger(0)
    @Volatile private var warms: List<Warm> = emptyList()
    @Volatile private var keepWarmStarted = false
    private val lastActivity = AtomicLong(0L)

    private fun endpoints(): List<Endpoint> {
        val custom = MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL)
        if (!custom.isNullOrBlank() && custom != AppConfig.DelayTestUrl) {
            try {
                val u = URL(custom)
                val tls = u.protocol.equals("https", ignoreCase = true)
                val port = if (u.port > 0) u.port else if (tls) 443 else 80
                val path = if (u.path.isNullOrEmpty()) "/" else u.path
                return listOf(Endpoint(u.host, port, path, tls))
            } catch (e: Exception) {
                Log.d(AppConfig.ANG_PACKAGE, "mod1733: bad custom delay url $e")
            }
        }
        // Nekoray-mod default test_url is http://cp.cloudflare.com/
        // (plain HTTP, anycast, 204). gstatic over HTTP is the
        // second racer. No TLS handshake on the ping path at all.
        return listOf(
            Endpoint("cp.cloudflare.com", 80, "/", false),
            Endpoint("www.gstatic.com", 80, "/generate_204", false)
        )
    }

    fun configure(port: Int) {
        if (port == socksPort && warms.isNotEmpty()) return
        closeAll()
        socksPort = port
        warms = endpoints().map { Warm(it) }
        lastActivity.set(SystemClock.elapsedRealtime())
        startKeepWarm()
    }

    fun closeAll() {
        epoch.incrementAndGet()
        socksPort = 0
        val old = warms
        warms = emptyList()
        old.forEach { w ->
            synchronized(w.lock) {
                try { w.socket?.close() } catch (e: Exception) { }
                w.socket = null
                w.input = null
            }
        }
    }

    /** Warm both connections right after connect (result discarded). */
    fun prewarm() {
        if (socksPort <= 0) return
        Thread {
            val t0 = SystemClock.elapsedRealtime()
            val r = measureInternal()
            Log.d(
                AppConfig.ANG_PACKAGE,
                "mod1733: prewarm ms=${r.ms} err=${r.error} ep=${r.endpoint} " +
                    "wall=${SystemClock.elapsedRealtime() - t0}ms"
            )
        }.apply { isDaemon = true; name = "mod1733-prewarm" }.start()
    }

    private fun startKeepWarm() {
        if (keepWarmStarted) return
        keepWarmStarted = true
        Thread {
            while (true) {
                try { Thread.sleep(15000) } catch (e: Exception) { }
                if (socksPort <= 0 || warms.isEmpty()) continue
                val idle = SystemClock.elapsedRealtime() - lastActivity.get()
                if (idle < KEEP_WARM_IDLE_MS) continue
                // One tiny 204 request per warm connection keeps
                // NAT/QUIC/keep-alive state alive so the next tap
                // is warm even after minutes connected.
                warms.forEach { w ->
                    if (socksPort > 0) attempt(w, epoch.get())
                }
                lastActivity.set(SystemClock.elapsedRealtime())
            }
        }.apply { isDaemon = true; name = "mod1733-keepwarm" }.start()
    }

    fun measure(): Result {
        lastActivity.set(SystemClock.elapsedRealtime())
        return measureInternal()
    }

    // Warm pool only: cold superseding connections gave worse
    // numbers in the 1.9.39 line; do not re-add.
    private fun measureInternal(): Result {
        val port = socksPort
        val list = warms
        if (port <= 0 || list.isEmpty()) {
            return Result(-1L, "not connected", false, "-", 0L)
        }
        val myEpoch = epoch.get()
        val winner = AtomicReference<Result?>(null)
        val firstError = AtomicReference<Result?>(null)
        val done = AtomicInteger(0)
        list.forEach { pooled ->
            Thread {
                val r = attempt(pooled, myEpoch)
                if (r.ms >= 0) {
                    winner.compareAndSet(null, r)
                } else {
                    firstError.compareAndSet(null, r)
                }
                done.incrementAndGet()
            }.apply { isDaemon = true; name = "mod1733-ping" }.start()
        }
        val deadline = SystemClock.elapsedRealtime() + DEADLINE_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            winner.get()?.let { return it }
            if (done.get() >= list.size) break
            try { Thread.sleep(2) } catch (e: Exception) { break }
        }
        winner.get()?.let { return it }
        firstError.get()?.let { return it }
        return Result(-1L, "timeout", false, "-", 0L)
    }

    /** One request on [w], connecting cold first if needed. */
    private fun attempt(w: Warm, myEpoch: Int): Result {
        synchronized(w.lock) {
            val port = socksPort
            if (port <= 0 || epoch.get() != myEpoch) {
                return Result(-1L, "disconnected", false, w.ep.host, 0L)
            }
            val wasWarm = w.socket != null
            var connectMs = 0L
            val t0 = SystemClock.elapsedRealtime()
            try {
                if (w.socket == null) {
                    val c0 = SystemClock.elapsedRealtime()
                    connect(w, port)
                    connectMs = SystemClock.elapsedRealtime() - c0
                }
                val sock = w.socket ?: return Result(-1L, "connect failed", wasWarm, w.ep.host, connectMs)
                val inp = w.input ?: return Result(-1L, "connect failed", wasWarm, w.ep.host, connectMs)
                sock.soTimeout = DEADLINE_MS.toInt()
                val req = "GET ${w.ep.path} HTTP/1.1\r\n" +
                    "Host: ${w.ep.host}\r\n" +
                    "User-Agent: v2rayNG-Mod ping\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Connection: keep-alive\r\n\r\n"
                val out = sock.getOutputStream()
                out.write(req.toByteArray(Charsets.UTF_8))
                out.flush()
                val status = readResponse(inp)
                val elapsed = SystemClock.elapsedRealtime() - t0
                w.lastUsed = SystemClock.elapsedRealtime()
                lastActivity.set(w.lastUsed)
                if (status in 200..399) {
                    return Result(elapsed.coerceAtLeast(1L), "OK", wasWarm, w.ep.host, connectMs)
                }
                return Result(-1L, "HTTP $status", wasWarm, w.ep.host, connectMs)
            } catch (e: Exception) {
                // Dead warm connection (server/NAT closed it):
                // drop it; the racer may still win, next tap
                // reconnects cold in parallel with the other warm.
                try { w.socket?.close() } catch (ignored: Exception) { }
                w.socket = null
                w.input = null
                val cls = when (e) {
                    is java.net.SocketTimeoutException -> "timeout"
                    else -> e.message?.take(60) ?: "connection failed"
                }
                Log.d(AppConfig.ANG_PACKAGE, "mod1733: ping attempt ${w.ep.host} warm=$wasWarm fail=$cls")
                return Result(-1L, cls, wasWarm, w.ep.host, connectMs)
            }
        }
    }

    /** SOCKS5 CONNECT (domain atyp, DNS inside tunnel) + opt. TLS. */
    private fun connect(w: Warm, port: Int) {
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(LOOPBACK, port), 2000)
        s.soTimeout = DEADLINE_MS.toInt()
        val out = s.getOutputStream()
        val rawIn = s.getInputStream()
        out.write(byteArrayOf(0x05, 0x01, 0x00))
        out.flush()
        val greet = ByteArray(2)
        if (!readFully(rawIn, greet) || greet[0] != 0x05.toByte()) {
            s.close()
            throw java.io.IOException("SOCKS_FAIL")
        }
        val hostBytes = w.ep.host.toByteArray(Charsets.UTF_8)
        val req = ByteArray(4 + 1 + hostBytes.size + 2)
        req[0] = 0x05; req[1] = 0x01; req[2] = 0x00; req[3] = 0x03
        req[4] = hostBytes.size.toByte()
        hostBytes.copyInto(req, 5)
        req[5 + hostBytes.size] = (w.ep.port shr 8).toByte()
        req[6 + hostBytes.size] = w.ep.port.toByte()
        out.write(req)
        out.flush()
        val head = ByteArray(4)
        if (!readFully(rawIn, head) || head[1] != 0x00.toByte()) {
            s.close()
            throw java.io.IOException("SOCKS_CONNECT_FAIL")
        }
        val addrLen = when (head[3].toInt()) {
            0x01 -> 4
            0x04 -> 16
            0x03 -> {
                val b = ByteArray(1)
                if (!readFully(rawIn, b)) { s.close(); throw java.io.IOException("SOCKS_FAIL") }
                b[0].toInt() and 0xff
            }
            else -> { s.close(); throw java.io.IOException("SOCKS_FAIL") }
        }
        if (!readFully(rawIn, ByteArray(addrLen + 2))) {
            s.close()
            throw java.io.IOException("SOCKS_FAIL")
        }
        var stream: Socket = s
        if (w.ep.tls) {
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(s, w.ep.host, w.ep.port, true) as SSLSocket
            ssl.soTimeout = DEADLINE_MS.toInt()
            ssl.startHandshake()
            stream = ssl
        }
        w.socket = stream
        w.input = BufferedInputStream(stream.getInputStream(), 4096)
    }

    /** Read status line + headers, drain body, keep socket usable. */
    private fun readResponse(inp: BufferedInputStream): Int {
        val header = StringBuilder()
        var matched = 0
        while (matched < 4) {
            val b = inp.read()
            if (b < 0) throw java.io.IOException("connection closed")
            header.append(b.toChar())
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (header.length > 16384) throw java.io.IOException("headers too large")
        }
        val lines = header.toString().split("\r\n")
        val status = lines.firstOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: -1
        var contentLength = -1L
        var chunked = false
        for (line in lines) {
            val lower = line.lowercase()
            if (lower.startsWith("content-length:")) {
                contentLength = lower.substringAfter(':').trim().toLongOrNull() ?: -1L
            } else if (lower.startsWith("transfer-encoding:") && lower.contains("chunked")) {
                chunked = true
            }
        }
        if (status == 204 || status == 304) return status
        if (chunked) {
            while (true) {
                val sizeLine = readLine(inp)
                val size = sizeLine.trim().substringBefore(';').toIntOrNull(16) ?: 0
                if (size <= 0) {
                    // trailer headers until empty line
                    while (readLine(inp).isNotEmpty()) { }
                    break
                }
                skipFully(inp, size.toLong())
                readLine(inp) // trailing CRLF
            }
        } else if (contentLength > 0) {
            skipFully(inp, contentLength)
        }
        return status
    }

    private fun readLine(inp: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = inp.read()
            if (b < 0 || b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 8192) break
        }
        return sb.toString()
    }

    private fun skipFully(inp: InputStream, count: Long) {
        var left = count
        val buf = ByteArray(4096)
        while (left > 0) {
            val n = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw java.io.IOException("connection closed")
            left -= n
        }
    }

    private fun readFully(inp: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }
}
