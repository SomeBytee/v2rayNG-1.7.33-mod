package com.v2ray.ang.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toast
import com.v2ray.ang.service.V2RayServiceManager

/**
 * Mod6: one serialized mode switch for every control surface
 * (main-page DNS button, config FAB, both QS tiles, notification
 * actions, DNS Changer screen). Android allows one VPN, so DNS
 * Changer and a connected config are mutually exclusive and the
 * last tap wins.
 *
 * The desired mode is persisted in MMKV (multi-process) at tap
 * time. A switch that has to stop the running mode first waits
 * 700 ms (the proven Mod5 stop->start sequencing), then starts
 * the new mode only if it is still the desired one, so rapid
 * alternate taps from different processes cannot oscillate or
 * resurrect a mode the user just turned off.
 */
object ModeSwitch {
    enum class Target { NONE, CONFIG, DNS }

    private val handler = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null
    private var generation = 0

    private val settingsStorage by lazy {
        MMKV.mmkvWithID(MmkvManager.ID_SETTING, MMKV.MULTI_PROCESS_MODE)
    }
    private val mainStorage by lazy {
        MMKV.mmkvWithID(MmkvManager.ID_MAIN, MMKV.MULTI_PROCESS_MODE)
    }

    fun desiredMode(): Target = when (
        settingsStorage?.decodeString(AppConfig.PREF_MODE_DESIRED)
    ) {
        "dns" -> Target.DNS
        "config" -> Target.CONFIG
        else -> Target.NONE
    }

    fun setDesiredMode(target: Target) {
        settingsStorage?.encode(
            AppConfig.PREF_MODE_DESIRED,
            when (target) {
                Target.DNS -> "dns"
                Target.CONFIG -> "config"
                Target.NONE -> "none"
            }
        )
    }

    /**
     * Request [target] mode. [wasRunning] says whether any mode
     * (config or DNS) is currently running and must stop first.
     * Callers handle VPN permission / missing setup before this.
     */
    @Synchronized
    fun request(context: Context, target: Target, wasRunning: Boolean) {
        generation++
        pending?.let { handler.removeCallbacks(it) }
        pending = null
        setDesiredMode(target)
        val ctx = context.applicationContext
        when {
            target == Target.NONE -> {
                DnsChanger.setDesiredActive(false)
                MessageUtil.sendMsg2Service(ctx, AppConfig.MSG_STATE_STOP, "")
                ctx.toast(R.string.toast_services_stop)
            }
            wasRunning -> {
                // Stop first (one VPN), start after the proven
                // delay, only if still the last tap's mode.
                MessageUtil.sendMsg2Service(ctx, AppConfig.MSG_STATE_STOP, "")
                val runnable = Runnable {
                    synchronized(this) { pending = null }
                    if (desiredMode() == target) {
                        apply(ctx, target)
                    }
                }
                pending = runnable
                handler.postDelayed(runnable, 700)
            }
            else -> apply(ctx, target)
        }
    }

    private fun apply(context: Context, target: Target) {
        when (target) {
            Target.DNS -> {
                if (DnsChanger.servers().isEmpty()) {
                    setDesiredMode(Target.NONE)
                    return
                }
                DnsChanger.setDesiredActive(true)
                V2RayServiceManager.startDnsChanger(context)
            }
            Target.CONFIG -> {
                if (mainStorage?.decodeString(MmkvManager.KEY_SELECTED_SERVER)
                        .isNullOrEmpty()
                ) {
                    setDesiredMode(Target.NONE)
                    context.toast(R.string.app_tile_first_use)
                    return
                }
                DnsChanger.setDesiredActive(false)
                V2RayServiceManager.startV2Ray(context)
            }
            Target.NONE -> Unit
        }
    }
}
