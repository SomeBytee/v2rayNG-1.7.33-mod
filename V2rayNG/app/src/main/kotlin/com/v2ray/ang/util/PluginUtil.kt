package com.v2ray.ang.util

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.v2ray.ang.AppConfig.ANG_PACKAGE
import com.v2ray.ang.dto.EConfigType
import com.v2ray.ang.dto.ServerConfig
import com.google.gson.Gson
import com.v2ray.ang.fmt.AmneziawgFmt
import com.v2ray.ang.fmt.DnstFmt
import com.v2ray.ang.fmt.Hysteria1Fmt
import com.v2ray.ang.fmt.Hysteria2Fmt
import com.v2ray.ang.fmt.SshFmt
import com.v2ray.ang.service.ProcessService
import java.io.File

object PluginUtil {
    private const val TAG = ANG_PACKAGE
    private val procService: ProcessService by lazy {
        ProcessService()
    }

    /** Profile types served by a native sidecar exposing loopback SOCKS5. */
    fun isPluginType(configType: EConfigType): Boolean {
        return configType == EConfigType.HYSTERIA2 ||
            configType == EConfigType.HYSTERIA1 ||
            configType == EConfigType.SSH ||
            configType == EConfigType.WIREGUARD ||
            configType == EConfigType.AMNEZIAWG ||
            configType == EConfigType.DNSTT ||
            configType == EConfigType.SLIPSTREAM
    }

    /**
     * Plain WireGuard runs through the same netstack sidecar as
     * AmneziaWG (like Nekoray's wgcore), including WARP reserved
     * bytes, which the sidecar bind injects.
     */
    fun isPluginProfile(config: ServerConfig): Boolean =
        isPluginType(config.configType)

    private fun pluginName(configType: EConfigType): String? {
        return when (configType) {
            EConfigType.HYSTERIA2 -> "libhysteria2.so"
            EConfigType.HYSTERIA1 -> "libhysteria1.so"
            EConfigType.SSH -> "libssh.so"
            EConfigType.WIREGUARD, EConfigType.AMNEZIAWG -> "libawg.so"
            EConfigType.DNSTT -> "libdnstt.so"
            EConfigType.SLIPSTREAM -> "libslipstream.so"
            else -> null
        }
    }

    /** Native sidecar config object for a profile, or null. */
    fun nativeConfig(config: ServerConfig, socksPort: Int): Any? {
        return when (config.configType) {
            EConfigType.HYSTERIA2 -> Hysteria2Fmt.toNativeConfig(config, socksPort)
            EConfigType.HYSTERIA1 -> Hysteria1Fmt.toNativeConfig(config, socksPort)
            EConfigType.SSH -> SshFmt.toNativeConfig(config, socksPort)
            EConfigType.WIREGUARD, EConfigType.AMNEZIAWG -> AmneziawgFmt.toNativeConfig(config, socksPort)
            EConfigType.DNSTT -> DnstFmt.toNativeConfigDnstt(config, socksPort)
            EConfigType.SLIPSTREAM -> DnstFmt.toNativeConfigSlipstream(config, socksPort)
            else -> null
        }
    }

    @Volatile private var liveCmd: MutableList<String>? = null
    @Volatile private var liveContext: Context? = null
    @Volatile private var liveConfigFile: File? = null
    @Volatile private var restartCount = 0
    @Volatile private var wantRunning = false

    fun runPlugin(context: Context, config: ServerConfig?, socksPort: Int) {
        Log.d(TAG, "mod1733: runPlugin type=${config?.configType} port=$socksPort")
        if (config == null || !isPluginProfile(config) || socksPort <= 0) return
        val (cmd, file) = genCmd(context, config, socksPort) ?: return
        liveCmd = cmd
        liveContext = context.applicationContext
        liveConfigFile = file
        restartCount = 0
        wantRunning = true
        procService.onUnexpectedExit = { code ->
            // Watchdog: crashed sidecar must not blackhole traffic
            // forever. Restart with backoff, capped.
            if (wantRunning && restartCount < 5) {
                restartCount++
                val delayMs = 500L * restartCount
                Log.d(TAG, "mod1733: sidecar exited code=$code, restart $restartCount in ${delayMs}ms")
                Thread {
                    Thread.sleep(delayMs)
                    val ctx = liveContext
                    val c = liveCmd
                    if (wantRunning && ctx != null && c != null && !procService.isAlive()) {
                        procService.runProcess(ctx, c)
                    }
                }.apply { isDaemon = true }.start()
            } else if (wantRunning) {
                Log.d(TAG, "mod1733: sidecar restart cap reached, giving up")
            }
        }
        procService.runProcess(context, cmd)
    }

    fun stopPlugin() {
        wantRunning = false
        try {
            Log.d(TAG, "plugin destroy")
            procService.stopProcess()
        } catch (e: Exception) {
            Log.d(TAG, e.toString())
        }
        liveCmd = null
        liveConfigFile?.delete()
        liveConfigFile = null
    }

    /**
     * Real-delay test for sidecar profiles: wait for the SOCKS port
     * (no fixed sleep), then manual SOCKS5 domain CONNECT + TLS.
     * WG/AWG get up to 3 attempts while the sidecar stays alive so
     * the handshake (5s retransmit cadence) can complete — a single
     * short attempt false-negatives working tunnels.
     * Last classification is logged: OK / PROCESS_EXITED /
     * PORT_TIMEOUT / HANDSHAKE_TIMEOUT / DNS_FAIL / TCP_TIMEOUT /
     * TLS_FAIL / HTTP_STATUS_*.
     */
    /**
     * Mod9: best-of-3 real delay. Sidecar started ONCE; all three
     * attempts run through the same instance so attempts 2-3 are
     * warm (handshake paid once, like Nekoray retries). Lowest
     * successful ms wins; all-fail returns -1 + last class.
     */
    fun realPingPluginBestOf3(context: Context, config: ServerConfig?): Pair<Long, String> {
        if (config == null || !isPluginProfile(config)) return -1L to "CONFIG_INVALID"
        val socksPort = Utils.findFreePort()
        val (cmd, cfgFile) = genCmd(context, config, socksPort)
            ?: return -1L to "CONFIG_INVALID"
        val proc = ProcessService()
        proc.runProcess(context, cmd)
        try {
            val portDeadline = SystemClock.elapsedRealtime() +
                if (config.configType == EConfigType.SLIPSTREAM) 5000 else 3000
            var portReady = false
            while (SystemClock.elapsedRealtime() < portDeadline) {
                if (!proc.isAlive() && proc.exitCode != null) {
                    Log.d(TAG, "mod1733: ${config.configType} PROCESS_EXITED code=${proc.exitCode}")
                    Log.d(TAG, proc.recentLog())
                    return -1L to "PROCESS_EXITED"
                }
                try {
                    java.net.Socket().use {
                        it.connect(java.net.InetSocketAddress("127.0.0.1", socksPort), 200)
                    }
                    portReady = true
                    break
                } catch (e: Exception) {
                    Thread.sleep(10L)
                }
            }
            if (!portReady) return -1L to "PORT_TIMEOUT"
            val url = SpeedtestUtil.batchDelayTestUrl()
            var best = -1L
            var lastClass = "TCP_FAIL"
            val attempts = mutableListOf<Long>()
            for (attempt in 1..3) {
                if (!proc.isAlive() && proc.exitCode != null) {
                    lastClass = "PROCESS_EXITED"
                    attempts.add(-1L)
                    break
                }
                // First attempt may pay cold handshake (WG retransmit
                // cadence, DNSTT/Slipstream setup); later attempts warm.
                val timeoutMs = when (config.configType) {
                    EConfigType.DNSTT, EConfigType.SLIPSTREAM ->
                        if (attempt == 1) 8000 else 5000
                    EConfigType.WIREGUARD, EConfigType.AMNEZIAWG ->
                        if (attempt == 1) 6000 else 3000
                    else -> 4000
                }
                val (delay, cls) = SpeedtestUtil.testSocksConnection(socksPort, timeoutMs, url)
                attempts.add(delay)
                lastClass = cls
                if (delay >= 0 && (best < 0 || delay < best)) best = delay
            }
            Log.d(TAG, "mod1733: ${config.configType} attempts=$attempts best=$best class=$lastClass")
            return best to if (best >= 0) "OK" else lastClass
        } finally {
            proc.stopProcess()
            cfgFile.delete()
        }
    }

    fun realPingPlugin(context: Context, config: ServerConfig?): Long =
        realPingPluginBestOf3(context, config).first

    // Kept for compatibility with older call sites.
    fun realPingHy2(context: Context, config: ServerConfig?): Long =
        realPingPlugin(context, config)

    private fun genCmd(
        context: Context,
        config: ServerConfig,
        socksPort: Int
    ): Pair<MutableList<String>, File>? {
        val name = pluginName(config.configType) ?: return null
        val nativeConfig = nativeConfig(config, socksPort) ?: return null
        val prefix = name.removePrefix("lib").removeSuffix(".so")
        val configFile = File(
            context.noBackupFilesDir,
            "${prefix}_${java.util.UUID.randomUUID()}.json"
        )
        configFile.parentFile?.mkdirs()
        // Do not log the config contents: they contain private keys and
        // passwords.
        configFile.writeText(Gson().toJson(nativeConfig))
        Log.d(TAG, "runPlugin $name ${configFile.absolutePath}")
        val exe = File(context.applicationInfo.nativeLibraryDir, name).absolutePath
        val cmd = if (config.configType == EConfigType.HYSTERIA2) {
            mutableListOf(
                exe,
                "--disable-update-check",
                "--config",
                configFile.absolutePath,
                "--log-level",
                "warn",
                "client"
            )
        } else {
            mutableListOf(exe, configFile.absolutePath)
        }
        return Pair(cmd, configFile)
    }
}
