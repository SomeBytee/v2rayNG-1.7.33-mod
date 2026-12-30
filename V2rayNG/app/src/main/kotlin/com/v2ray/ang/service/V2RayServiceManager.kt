package com.v2ray.ang.service

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.ANG_PACKAGE
import com.v2ray.ang.AppConfig.TAG_DIRECT
import com.v2ray.ang.R
import com.v2ray.ang.dto.ServerConfig
import com.v2ray.ang.extension.toSpeedString
import com.v2ray.ang.extension.toast
import com.v2ray.ang.ui.DnsChangerActivity
import com.v2ray.ang.ui.MainActivity
import com.v2ray.ang.util.DnsChanger
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.PluginUtil
import com.v2ray.ang.util.RapidPing
import com.v2ray.ang.util.MmkvManager
import com.v2ray.ang.util.ModeSwitch
import com.v2ray.ang.util.Utils
import com.v2ray.ang.util.V2rayConfigUtil
import go.Seq
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import libv2ray.Libv2ray
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import rx.Observable
import rx.Subscription
import java.lang.ref.SoftReference
import kotlin.math.min

object V2RayServiceManager {
    private const val NOTIFICATION_ID = 1
    private const val NOTIFICATION_PENDING_INTENT_CONTENT = 0
    private const val NOTIFICATION_PENDING_INTENT_STOP_V2RAY = 1
    private const val NOTIFICATION_PENDING_INTENT_SWITCH = 2
    private const val NOTIFICATION_PENDING_INTENT_DNS_SETUP = 3
    private const val NOTIFICATION_ICON_THRESHOLD = 3000

    val v2rayPoint: CoreController = Libv2ray.newCoreController(V2RayCallback())
    private val mMsgReceive = ReceiveMessageHandler()
    private val mainStorage by lazy { MMKV.mmkvWithID(MmkvManager.ID_MAIN, MMKV.MULTI_PROCESS_MODE) }
    private val settingsStorage by lazy { MMKV.mmkvWithID(MmkvManager.ID_SETTING, MMKV.MULTI_PROCESS_MODE) }

    var serviceControl: SoftReference<ServiceControl>? = null
        set(value) {
            field = value
            Seq.setContext(value?.get()?.getService()?.applicationContext)
            Libv2ray.initCoreEnv(Utils.userAssetPath(value?.get()?.getService()), Utils.getDeviceIdForXUDPBaseKey())
        }
    var currentConfig: ServerConfig? = null

    // Mod5: DNS Changer runtime state (service process). Desired
    // state lives in DnsChanger prefs so sticky restarts resume it.
    @Volatile var dnsChangerActive: Boolean = false
        private set

    // Mod2 RapidPing state
    @Volatile private var runningPingPort: Int = 0
    @Volatile private var pingGeneration: Int = 0
    private val pingLock = Any()
    private var pingInFlight: Boolean = false
    private var pingPending: Boolean = false
    private var pingStartedAt: Long = 0L

    private var lastQueryTime = 0L
    private var mBuilder: NotificationCompat.Builder? = null
    private var mSubscription: Subscription? = null
    private var mNotificationManager: NotificationManager? = null

    fun startV2Ray(context: Context) {
        ModeSwitch.setDesiredMode(ModeSwitch.Target.CONFIG)
        // Mod5: starting a config wins over DNS Changer mode.
        // (Callers stop a running DNS mode first; one Android VPN.)
        DnsChanger.setDesiredActive(false)
        if (settingsStorage?.decodeBool(AppConfig.PREF_PROXY_SHARING) == true) {
            context.toast(R.string.toast_warning_pref_proxysharing_short)
        } else {
            context.toast(R.string.toast_services_start)
        }
        val intent = if (settingsStorage?.decodeString(AppConfig.PREF_MODE) ?: "VPN" == "VPN") {
            Intent(context.applicationContext, V2RayVpnService::class.java)
        } else {
            Intent(context.applicationContext, V2RayProxyOnlyService::class.java)
        }
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.N_MR1) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    /** Mod5: start the VPN service in DNS Changer mode. Caller
     *  sets DnsChanger desired-active and stops any running
     *  config first (one Android VPN). Always the VPN service,
     *  even if the app mode is proxy-only. */
    fun startDnsChanger(context: Context) {
        ModeSwitch.setDesiredMode(ModeSwitch.Target.DNS)
        context.toast(R.string.toast_services_start)
        val intent = Intent(context.applicationContext, V2RayVpnService::class.java)
        if (Build.VERSION.SDK_INT > Build.VERSION_CODES.N_MR1) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    /** Mod6: ask both QS tiles to re-read their state. */
    fun refreshTiles(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        try {
            android.service.quicksettings.TileService.requestListeningState(
                context,
                android.content.ComponentName(context, QSTileService::class.java)
            )
            android.service.quicksettings.TileService.requestListeningState(
                context,
                android.content.ComponentName(
                    context, DnsQSTileService::class.java
                )
            )
        } catch (e: Exception) {
            Log.d(ANG_PACKAGE, e.toString())
        }
    }

    private class V2RayCallback : CoreCallbackHandler {
        override fun shutdown(): Long {
            val serviceControl = serviceControl?.get() ?: return -1
            // called by go
            return try {
                serviceControl.stopService()
                0
            } catch (e: Exception) {
                Log.d(ANG_PACKAGE, e.toString())
                -1
            }
        }

        override fun onEmitStatus(l: Long, s: String?): Long {
            return 0
        }

        override fun startup(): Long {
            val serviceControl = serviceControl?.get() ?: return -1
            return try {
                serviceControl.startService()
                lastQueryTime = System.currentTimeMillis()
                startSpeedNotification()
                0
            } catch (e: Exception) {
                Log.d(ANG_PACKAGE, e.toString())
                -1
            }
        }
    }

    /** Mod5: DNS-only core (socks inbound + freedom). The TUN
     *  side (addDnsServer + route only the DNS IPs) is in
     *  V2RayVpnService.setup(). Logs carry presence only. */
    private fun startDnsChangerPoint(service: Service) {
        if (v2rayPoint.isRunning) return
        val servers = DnsChanger.servers()
        if (servers.isEmpty()) {
            Log.d(ANG_PACKAGE, "mod1733: dns-changer active=false reason=no-valid-dns")
            DnsChanger.setDesiredActive(false)
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
            return
        }
        try {
            val mFilter = IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE)
            mFilter.addAction(Intent.ACTION_SCREEN_ON)
            mFilter.addAction(Intent.ACTION_SCREEN_OFF)
            mFilter.addAction(Intent.ACTION_USER_PRESENT)
            service.registerReceiver(mMsgReceive, mFilter)
        } catch (e: Exception) {
            Log.d(ANG_PACKAGE, e.toString())
        }
        currentConfig = null
        dnsChangerActive = true
        val socksPort = Utils.parseInt(
            settingsStorage?.decodeString(AppConfig.PREF_SOCKS_PORT),
            AppConfig.PORT_SOCKS.toInt()
        )
        val logLevel = settingsStorage?.decodeString(AppConfig.PREF_LOGLEVEL) ?: "warning"
        try {
            v2rayPoint.startLoop(DnsChanger.coreConfig(socksPort, logLevel))
        } catch (e: Exception) {
            Log.d(ANG_PACKAGE, e.toString())
        }
        if (v2rayPoint.isRunning) {
            pingGeneration++
            runningPingPort = 0
            RapidPing.closeAll()
            Log.d(
                ANG_PACKAGE,
                "mod1733: dns-changer active=true primary=present " +
                    "secondary=${if (servers.size > 1) "present" else "absent"} " +
                    "route=dns-only"
            )
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, "dns")
            showNotification()
            refreshTiles(service)
        } else {
            dnsChangerActive = false
            DnsChanger.setDesiredActive(false)
            Log.d(ANG_PACKAGE, "mod1733: dns-changer active=false reason=core-start-failed")
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
            cancelNotification()
            refreshTiles(service)
        }
    }

    fun startV2rayPoint() {
        val service = serviceControl?.get()?.getService() ?: return
        // Mod5: DNS Changer mode needs no selected config.
        if (DnsChanger.isDesiredActive()) {
            startDnsChangerPoint(service)
            return
        }
        dnsChangerActive = false
        val guid = mainStorage?.decodeString(MmkvManager.KEY_SELECTED_SERVER) ?: return
        val config = MmkvManager.decodeServerConfig(guid) ?: return
        if (!v2rayPoint.isRunning) {
            val result = V2rayConfigUtil.getV2rayConfig(service, guid)
            if (!result.status)
                return

            try {
                val mFilter = IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE)
                mFilter.addAction(Intent.ACTION_SCREEN_ON)
                mFilter.addAction(Intent.ACTION_SCREEN_OFF)
                mFilter.addAction(Intent.ACTION_USER_PRESENT)
                service.registerReceiver(mMsgReceive, mFilter)
            } catch (e: Exception) {
                Log.d(ANG_PACKAGE, e.toString())
            }

            currentConfig = config
            // Sidecar first, so its SOCKS port exists before TUN traffic.
            if (result.sidecarPort > 0) {
                PluginUtil.runPlugin(service, config, result.sidecarPort)
            }

            try {
                v2rayPoint.startLoop(result.content)
            } catch (e: Exception) {
                Log.d(ANG_PACKAGE, e.toString())
            }

            if (v2rayPoint.isRunning) {
                pingGeneration++
                runningPingPort = result.pingPort
                RapidPing.configure(runningPingPort)
                RapidPing.prewarm()
                MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, "")
                showNotification()
                refreshTiles(service)
            } else {
                PluginUtil.stopPlugin()
                runningPingPort = 0
                RapidPing.closeAll()
                MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
                cancelNotification()
                refreshTiles(service)
            }
        }
    }

    fun stopV2rayPoint() {
        // Mod5: a stop means nothing is desired anymore (config
        // or DNS Changer). Mode switches set their desired state
        // after issuing the stop.
        if (dnsChangerActive) {
            Log.d(ANG_PACKAGE, "mod1733: dns-changer active=false reason=stop")
        }
        dnsChangerActive = false
        DnsChanger.setDesiredActive(false)
        // Disconnect wins: kill the warm ping pool first, always.
        pingGeneration++
        synchronized(pingLock) { pingPending = false }
        runningPingPort = 0
        RapidPing.closeAll()
        PluginUtil.stopPlugin()
        val service = serviceControl?.get()?.getService() ?: return

        if (v2rayPoint.isRunning) {
            GlobalScope.launch(Dispatchers.Default) {
                try {
                    v2rayPoint.stopLoop()
                } catch (e: Exception) {
                    Log.d(ANG_PACKAGE, e.toString())
                }
            }
        }

        MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_STOP_SUCCESS, "")
        cancelNotification()
        refreshTiles(service)

        try {
            service.unregisterReceiver(mMsgReceive)
        } catch (e: Exception) {
            Log.d(ANG_PACKAGE, e.toString())
        }
    }

    private class ReceiveMessageHandler : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val serviceControl = serviceControl?.get() ?: return
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_REGISTER_CLIENT -> {
                    //Logger.e("ReceiveMessageHandler", intent?.getIntExtra("key", 0).toString())
                    if (v2rayPoint.isRunning) {
                        // Mod5: "dns" content marks DNS Changer mode.
                        MessageUtil.sendMsg2UI(
                            serviceControl.getService(), AppConfig.MSG_STATE_RUNNING,
                            if (dnsChangerActive) "dns" else ""
                        )
                    } else {
                        MessageUtil.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_NOT_RUNNING, "")
                    }
                }
                AppConfig.MSG_UNREGISTER_CLIENT -> {
                    // nothing to do
                }
                AppConfig.MSG_STATE_START -> {
                    // nothing to do
                }
                AppConfig.MSG_STATE_STOP -> {
                    serviceControl.stopService()
                }
                // Mod6: notification switch actions. Last tap
                // wins through ModeSwitch, same as tiles/button.
                AppConfig.MSG_SWITCH_DNS -> {
                    if (DnsChanger.servers().isNotEmpty()) {
                        ModeSwitch.request(
                            serviceControl.getService(),
                            ModeSwitch.Target.DNS,
                            v2rayPoint.isRunning
                        )
                    }
                }
                AppConfig.MSG_SWITCH_CONFIG -> {
                    ModeSwitch.request(
                        serviceControl.getService(),
                        ModeSwitch.Target.CONFIG,
                        v2rayPoint.isRunning
                    )
                }
                AppConfig.MSG_STATE_RESTART -> {
                    startV2rayPoint()
                }
                AppConfig.MSG_MEASURE_DELAY -> {
                    measureV2rayDelay()
                }
            }

            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    Log.d(ANG_PACKAGE, "SCREEN_OFF, stop querying stats")
                    stopSpeedNotification()
                }
                Intent.ACTION_SCREEN_ON -> {
                    Log.d(ANG_PACKAGE, "SCREEN_ON, start querying stats")
                    startSpeedNotification()
                }
            }
        }
    }

    /**
     * Mod2 connected ping: RapidPing warm pool first (plain HTTP,
     * fresh request per tap); core measureDelay with the plain-HTTP
     * DelayTestUrl only as fallback when there is no ping inbound
     * (custom config). A tap during an in-flight ping queues ONE
     * immediate warm rerun; a ping wedged over the 6 s lease may be
     * superseded so a tap never dead-ends.
     */
    private fun measureV2rayDelay() {
        // Mod5: no config ping in DNS Changer mode (it would
        // measure the direct path and mislead). Say what is on.
        if (dnsChangerActive) {
            val service = serviceControl?.get()?.getService() ?: return
            MessageUtil.sendMsg2UI(
                service, AppConfig.MSG_MEASURE_DELAY_SUCCESS,
                service.getString(R.string.dns_changer_active_status)
            )
            return
        }
        val now = System.currentTimeMillis()
        synchronized(pingLock) {
            if (pingInFlight && now - pingStartedAt < 6000L) {
                pingPending = true
                Log.d(ANG_PACKAGE, "mod1733: ping tap queued rerun (warm)")
                return
            }
            pingInFlight = true
            pingStartedAt = now
        }
        val generation = pingGeneration
        GlobalScope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val service = serviceControl?.get()?.getService() ?: break
                    var time = -1L
                    var errstr = ""
                    if (v2rayPoint.isRunning) {
                        if (runningPingPort > 0) {
                            val wall0 = System.currentTimeMillis()
                            val r = RapidPing.measure()
                            Log.d(ANG_PACKAGE, "mod1733: ping ms=${r.ms} warm=${r.warm} ep=${r.endpoint} " +
                                    "connectMs=${r.connectMs} wall=${System.currentTimeMillis() - wall0}ms err=${r.error}")
                            time = r.ms
                            errstr = r.error
                        } else {
                            try {
                                val custom = MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL)
                                val url = if (!custom.isNullOrBlank()) custom else AppConfig.DelayTestUrl
                                time = v2rayPoint.measureDelay(url)
                                Log.d(ANG_PACKAGE, "mod1733: ping fallback core ms=$time url=$url")
                            } catch (e: Exception) {
                                Log.d(ANG_PACKAGE, "measureV2rayDelay: $e")
                                errstr = e.message?.substringAfter("\":") ?: "empty message"
                            }
                        }
                    } else {
                        errstr = "not connected"
                    }
                    if (generation == pingGeneration) {
                        val result = if (time == -1L) {
                            service.getString(R.string.connection_test_error, errstr)
                        } else {
                            service.getString(R.string.connection_test_available, time)
                        }
                        MessageUtil.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_SUCCESS, result)
                    }
                    var rerun = false
                    synchronized(pingLock) {
                        if (pingPending && generation == pingGeneration) {
                            pingPending = false
                            pingStartedAt = System.currentTimeMillis()
                            rerun = true
                        } else {
                            pingPending = false
                        }
                    }
                    if (!rerun) break
                }
            } finally {
                synchronized(pingLock) { pingInFlight = false }
            }
        }
    }

    private fun showNotification() {
        val service = serviceControl?.get()?.getService() ?: return
        val startMainIntent = Intent(service, MainActivity::class.java)
        val contentPendingIntent = PendingIntent.getActivity(service,
                NOTIFICATION_PENDING_INTENT_CONTENT, startMainIntent,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            })

        val stopV2RayIntent = Intent(AppConfig.BROADCAST_ACTION_SERVICE)
        stopV2RayIntent.`package` = ANG_PACKAGE
        stopV2RayIntent.putExtra("key", AppConfig.MSG_STATE_STOP)

        val stopV2RayPendingIntent = PendingIntent.getBroadcast(service,
                NOTIFICATION_PENDING_INTENT_STOP_V2RAY, stopV2RayIntent,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            })

        val channelId =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    createNotificationChannel()
                } else {
                    // If earlier version channel ID is not used
                    // https://developer.android.com/reference/android/support/v4/app/NotificationCompat.Builder.html#NotificationCompat.Builder(android.content.Context)
                    ""
                }

        // Mod6: switch-to-other-mode action, beside Stop. With
        // no DNS saved yet it opens the DNS Changer setup screen
        // instead of failing silently.
        val switchAction: NotificationCompat.Action = if (dnsChangerActive) {
            val switchIntent = Intent(AppConfig.BROADCAST_ACTION_SERVICE)
            switchIntent.`package` = ANG_PACKAGE
            switchIntent.putExtra("key", AppConfig.MSG_SWITCH_CONFIG)
            NotificationCompat.Action(
                R.drawable.ic_stat_name,
                service.getString(R.string.notification_action_connect_config),
                PendingIntent.getBroadcast(
                    service, NOTIFICATION_PENDING_INTENT_SWITCH, switchIntent,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        PendingIntent.FLAG_IMMUTABLE or
                            PendingIntent.FLAG_UPDATE_CURRENT
                    } else {
                        PendingIntent.FLAG_UPDATE_CURRENT
                    }
                )
            )
        } else if (DnsChanger.servers().isEmpty()) {
            NotificationCompat.Action(
                R.drawable.ic_dns_changer,
                service.getString(R.string.notification_action_dns_changer),
                PendingIntent.getActivity(
                    service, NOTIFICATION_PENDING_INTENT_DNS_SETUP,
                    Intent(service, DnsChangerActivity::class.java),
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        PendingIntent.FLAG_IMMUTABLE or
                            PendingIntent.FLAG_UPDATE_CURRENT
                    } else {
                        PendingIntent.FLAG_UPDATE_CURRENT
                    }
                )
            )
        } else {
            val switchIntent = Intent(AppConfig.BROADCAST_ACTION_SERVICE)
            switchIntent.`package` = ANG_PACKAGE
            switchIntent.putExtra("key", AppConfig.MSG_SWITCH_DNS)
            NotificationCompat.Action(
                R.drawable.ic_dns_changer,
                service.getString(R.string.notification_action_dns_changer),
                PendingIntent.getBroadcast(
                    service, NOTIFICATION_PENDING_INTENT_SWITCH, switchIntent,
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        PendingIntent.FLAG_IMMUTABLE or
                            PendingIntent.FLAG_UPDATE_CURRENT
                    } else {
                        PendingIntent.FLAG_UPDATE_CURRENT
                    }
                )
            )
        }

        mBuilder = NotificationCompat.Builder(service, channelId)
                .setSmallIcon(R.drawable.ic_stat_name)
                .setContentTitle(
                    // Mod5: user's own notification may show their DNS.
                    if (dnsChangerActive) {
                        service.getString(
                            R.string.dns_changer_status_active, DnsChanger.primary()
                        )
                    } else {
                        currentConfig?.remarks
                    }
                )
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .setShowWhen(false)
                .setOnlyAlertOnce(true)
                .setContentIntent(contentPendingIntent)
                .addAction(switchAction)
                .addAction(R.drawable.ic_close_grey_800_24dp,
                        service.getString(R.string.notification_action_stop_v2ray),
                        stopV2RayPendingIntent)
        //.build()

        //mBuilder?.setDefaults(NotificationCompat.FLAG_ONLY_ALERT_ONCE)  //取消震动,铃声其他都不好使

        service.startForeground(NOTIFICATION_ID, mBuilder?.build())
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun createNotificationChannel(): String {
        val channelId = "RAY_NG_M_CH_ID"
        val channelName = "V2rayNG Background Service"
        val chan = NotificationChannel(channelId,
                channelName, NotificationManager.IMPORTANCE_HIGH)
        chan.lightColor = Color.DKGRAY
        chan.importance = NotificationManager.IMPORTANCE_NONE
        chan.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        getNotificationManager()?.createNotificationChannel(chan)
        return channelId
    }

    fun cancelNotification() {
        val service = serviceControl?.get()?.getService() ?: return
        service.stopForeground(true)
        mBuilder = null
        mSubscription?.unsubscribe()
        mSubscription = null
    }

    private fun updateNotification(contentText: String?, proxyTraffic: Long, directTraffic: Long) {
        if (mBuilder != null) {
            if (proxyTraffic < NOTIFICATION_ICON_THRESHOLD && directTraffic < NOTIFICATION_ICON_THRESHOLD) {
                mBuilder?.setSmallIcon(R.drawable.ic_stat_name)
            } else if (proxyTraffic > directTraffic) {
                mBuilder?.setSmallIcon(R.drawable.ic_stat_proxy)
            } else {
                mBuilder?.setSmallIcon(R.drawable.ic_stat_direct)
            }
            mBuilder?.setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            mBuilder?.setContentText(contentText) // Emui4.1 need content text even if style is set as BigTextStyle
            getNotificationManager()?.notify(NOTIFICATION_ID, mBuilder?.build())
        }
    }

    private fun getNotificationManager(): NotificationManager? {
        if (mNotificationManager == null) {
            val service = serviceControl?.get()?.getService() ?: return null
            mNotificationManager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        }
        return mNotificationManager
    }

    private fun startSpeedNotification() {
        // Mod5: DNS-only core has no stats/policy; skip speed.
        if (mSubscription == null &&
                !dnsChangerActive &&
                v2rayPoint.isRunning &&
                settingsStorage?.decodeBool(AppConfig.PREF_SPEED_ENABLED) == true) {
            var lastZeroSpeed = false
            val outboundTags = currentConfig?.getAllOutboundTags()
            outboundTags?.remove(TAG_DIRECT)

            mSubscription = Observable.interval(3, java.util.concurrent.TimeUnit.SECONDS)
                    .subscribe {
                        val queryTime = System.currentTimeMillis()
                        val sinceLastQueryInSeconds = (queryTime - lastQueryTime) / 1000.0
                        var proxyTotal = 0L
                        val text = StringBuilder()
                        outboundTags?.forEach {
                            val up = v2rayPoint.queryStats(it, "uplink")
                            val down = v2rayPoint.queryStats(it, "downlink")
                            if (up + down > 0) {
                                appendSpeedString(text, it, up / sinceLastQueryInSeconds, down / sinceLastQueryInSeconds)
                                proxyTotal += up + down
                            }
                        }
                        val directUplink = v2rayPoint.queryStats(TAG_DIRECT, "uplink")
                        val directDownlink = v2rayPoint.queryStats(TAG_DIRECT, "downlink")
                        val zeroSpeed = (proxyTotal == 0L && directUplink == 0L && directDownlink == 0L)
                        if (!zeroSpeed || !lastZeroSpeed) {
                            if (proxyTotal == 0L) {
                                appendSpeedString(text, outboundTags?.firstOrNull(), 0.0, 0.0)
                            }
                            appendSpeedString(text, TAG_DIRECT, directUplink / sinceLastQueryInSeconds,
                                    directDownlink / sinceLastQueryInSeconds)
                            updateNotification(text.toString(), proxyTotal, directDownlink + directUplink)
                        }
                        lastZeroSpeed = zeroSpeed
                        lastQueryTime = queryTime
                    }
        }
    }

    private fun appendSpeedString(text: StringBuilder, name: String?, up: Double, down: Double) {
        var n = name ?: "no tag"
        n = n.substring(0, min(n.length, 6))
        text.append(n)
        for (i in n.length..6 step 2) {
            text.append("\t")
        }
        text.append("•  ${up.toLong().toSpeedString()}↑  ${down.toLong().toSpeedString()}↓\n")
    }

    private fun stopSpeedNotification() {
        if (mSubscription != null) {
            mSubscription?.unsubscribe() //stop queryStats
            mSubscription = null
            updateNotification(currentConfig?.remarks, 0, 0)
        }
    }
}
