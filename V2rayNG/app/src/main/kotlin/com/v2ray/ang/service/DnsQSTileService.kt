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
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.ui.DnsChangerActivity
import com.v2ray.ang.util.DnsChanger
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.ModeSwitch
import java.lang.ref.SoftReference

/**
 * Mod8: separate DNS Changer QS tile beside the config (V) tile,
 * at the user's request after Mod7 proved good. Reflects and
 * controls DNS Changer mode only; the config tile reflects and
 * controls the config connection only. Both go through the
 * serialized ModeSwitch (one VPN, last tap wins). Long-press is
 * handled by MainActivity via QS_TILE_PREFERENCES, which routes
 * this tile straight to the DNS Changer settings screen.
 */
@TargetApi(Build.VERSION_CODES.N)
class DnsQSTileService : TileService() {

    private var anyRunning = false
    private var dnsRunning = false
    private var mMsgReceive: BroadcastReceiver? = null

    fun refreshTile() {
        val tile = qsTile ?: return
        tile.state = if (dnsRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.title_dns_changer)
        tile.icon = Icon.createWithResource(
            applicationContext, R.drawable.ic_dns_changer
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

    private fun handleClick() {
        when {
            dnsRunning -> {
                ModeSwitch.request(this, ModeSwitch.Target.NONE, true)
                anyRunning = false
                dnsRunning = false
            }
            DnsChanger.servers().isEmpty() ||
                VpnService.prepare(this) != null -> {
                val intent = Intent(this, DnsChangerActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                }
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
                return
            }
            else -> {
                ModeSwitch.request(this, ModeSwitch.Target.DNS, anyRunning)
                anyRunning = true
                dnsRunning = true
            }
        }
        refreshTile()
    }

    private class ReceiveMessageHandler(
        context: DnsQSTileService
    ) : BroadcastReceiver() {
        internal var mReference: SoftReference<DnsQSTileService> =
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
