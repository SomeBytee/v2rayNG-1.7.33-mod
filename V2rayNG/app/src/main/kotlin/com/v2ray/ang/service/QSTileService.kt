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
import com.v2ray.ang.ui.MainActivity
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.MmkvManager
import com.v2ray.ang.util.ModeSwitch
import java.lang.ref.SoftReference

/**
 * Single QS tile (Mod5 behaviour, restored in Mod7 after the
 * separate DNS tile was removed at the user's request): active
 * while either a config or DNS Changer mode runs, label names
 * DNS Changer while that mode is on. Tap stops whatever runs,
 * or starts the selected config when nothing runs. DNS Changer
 * is toggled from the main-page button / DNS Changer screen.
 */
@TargetApi(Build.VERSION_CODES.N)
class QSTileService : TileService() {

    private var anyRunning = false
    private var dnsRunning = false
    private var mMsgReceive: BroadcastReceiver? = null

    private val mainStorage by lazy {
        MMKV.mmkvWithID(MmkvManager.ID_MAIN, MMKV.MULTI_PROCESS_MODE)
    }
    private val settingsStorage by lazy {
        MMKV.mmkvWithID(MmkvManager.ID_SETTING, MMKV.MULTI_PROCESS_MODE)
    }

    fun refreshTile() {
        val tile = qsTile ?: return
        tile.state = if (anyRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = when {
            dnsRunning -> getString(R.string.title_dns_changer)
            anyRunning -> V2RayServiceManager.currentConfig?.remarks
                ?: getString(R.string.app_name)
            else -> getString(R.string.app_name)
        }
        tile.icon = Icon.createWithResource(
            applicationContext, R.drawable.ic_stat_name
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
        val vpnMode =
            (settingsStorage?.decodeString(AppConfig.PREF_MODE) ?: "VPN") == "VPN"
        when {
            anyRunning -> {
                ModeSwitch.request(this, ModeSwitch.Target.NONE, true)
                anyRunning = false
                dnsRunning = false
            }
            mainStorage?.decodeString(MmkvManager.KEY_SELECTED_SERVER)
                .isNullOrEmpty() ||
                (vpnMode && VpnService.prepare(this) != null) -> {
                val intent = Intent(this, MainActivity::class.java).apply {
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
                ModeSwitch.request(this, ModeSwitch.Target.CONFIG, false)
                anyRunning = true
                dnsRunning = false
            }
        }
        refreshTile()
    }

    private class ReceiveMessageHandler(
        context: QSTileService
    ) : BroadcastReceiver() {
        internal var mReference: SoftReference<QSTileService> =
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
