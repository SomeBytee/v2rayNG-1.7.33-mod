package com.v2ray.ang.service

import android.annotation.TargetApi
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.ui.DnsChangerActivity
import com.v2ray.ang.ui.MainActivity
import com.v2ray.ang.util.DnsChanger
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.MmkvManager
import com.v2ray.ang.util.ModeSwitch
import java.lang.ref.SoftReference

/**
 * Mod6: two separate QS tiles. The config tile reflects/controls
 * only the config connection; the DNS tile only DNS Changer
 * mode. Tapping one while the other runs switches modes (one
 * Android VPN, last tap wins via ModeSwitch).
 */
@TargetApi(Build.VERSION_CODES.N)
abstract class ModeTileService(private val dnsTile: Boolean) : TileService() {

    private var anyRunning = false
    private var dnsRunning = false
    private var mMsgReceive: BroadcastReceiver? = null

    private val mainStorage by lazy {
        MMKV.mmkvWithID(MmkvManager.ID_MAIN, MMKV.MULTI_PROCESS_MODE)
    }
    private val settingsStorage by lazy {
        MMKV.mmkvWithID(MmkvManager.ID_SETTING, MMKV.MULTI_PROCESS_MODE)
    }

    private fun isActive(): Boolean =
        if (dnsTile) dnsRunning else anyRunning && !dnsRunning

    fun refreshTile() {
        val tile = qsTile ?: return
        tile.state = if (isActive()) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = when {
            dnsTile -> getString(R.string.title_dns_changer)
            isActive() -> V2RayServiceManager.currentConfig?.remarks
                ?: getString(R.string.app_name)
            else -> getString(R.string.app_name)
        }
        tile.icon = Icon.createWithResource(
            applicationContext,
            if (dnsTile) R.drawable.ic_dns_changer else R.drawable.ic_stat_name
        )
        tile.updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
        if (mMsgReceive == null) {
            mMsgReceive = ReceiveMessageHandler(this)
            registerReceiver(
                mMsgReceive, IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY)
            )
        }
        MessageUtil.sendMsg2Service(this, AppConfig.MSG_REGISTER_CLIENT, "")
    }

    override fun onStopListening() {
        super.onStopListening()
        mMsgReceive?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
            }
        }
        mMsgReceive = null
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { handleClick() }
        } else {
            handleClick()
        }
    }

    private fun openActivity(cls: Class<*>) {
        val intent = Intent(this, cls).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        @Suppress("DEPRECATION")
        startActivityAndCollapse(intent)
    }

    private fun handleClick() {
        if (dnsTile) {
            when {
                dnsRunning -> {
                    ModeSwitch.request(this, ModeSwitch.Target.NONE, true)
                    dnsRunning = false
                    anyRunning = false
                }
                DnsChanger.servers().isEmpty() ||
                    VpnService.prepare(this) != null -> {
                    // No DNS saved yet, or VPN permission not
                    // granted: open the setup screen, never fail
                    // silently.
                    openActivity(DnsChangerActivity::class.java)
                    return
                }
                else -> {
                    ModeSwitch.request(
                        this, ModeSwitch.Target.DNS, anyRunning
                    )
                    dnsRunning = true
                    anyRunning = true
                }
            }
        } else {
            val configRunning = anyRunning && !dnsRunning
            val vpnMode =
                (settingsStorage?.decodeString(AppConfig.PREF_MODE) ?: "VPN") == "VPN"
            when {
                configRunning -> {
                    ModeSwitch.request(this, ModeSwitch.Target.NONE, true)
                    anyRunning = false
                    dnsRunning = false
                }
                mainStorage?.decodeString(MmkvManager.KEY_SELECTED_SERVER)
                    .isNullOrEmpty() ||
                    (vpnMode && VpnService.prepare(this) != null) -> {
                    openActivity(MainActivity::class.java)
                    return
                }
                else -> {
                    ModeSwitch.request(
                        this, ModeSwitch.Target.CONFIG, anyRunning
                    )
                    anyRunning = true
                    dnsRunning = false
                }
            }
        }
        refreshTile()
    }

    private class ReceiveMessageHandler(
        context: ModeTileService
    ) : BroadcastReceiver() {
        internal var mReference: SoftReference<ModeTileService> =
            SoftReference(context)

        override fun onReceive(ctx: Context?, intent: Intent?) {
            val tile = mReference.get() ?: return
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_STATE_RUNNING,
                AppConfig.MSG_STATE_START_SUCCESS -> {
                    tile.anyRunning = true
                    tile.dnsRunning =
                        intent.getStringExtra("content") == "dns"
                    tile.refreshTile()
                }
                AppConfig.MSG_STATE_NOT_RUNNING,
                AppConfig.MSG_STATE_START_FAILURE,
                AppConfig.MSG_STATE_STOP_SUCCESS -> {
                    tile.anyRunning = false
                    tile.dnsRunning = false
                    tile.refreshTile()
                }
            }
        }
    }
}

/** Config connection tile (existing tile, config-only in Mod6). */
@TargetApi(Build.VERSION_CODES.N)
class QSTileService : ModeTileService(false)

/** Mod6: separate DNS Changer tile. */
@TargetApi(Build.VERSION_CODES.N)
class DnsQSTileService : ModeTileService(true)
