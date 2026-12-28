package com.v2ray.ang

import androidx.multidex.MultiDexApplication
import androidx.preference.PreferenceManager
import com.tencent.mmkv.MMKV
import com.v2ray.ang.util.MmkvManager

class AngApplication : MultiDexApplication() {
    companion object {
        const val PREF_LAST_VERSION = "pref_last_version"
    }

    var firstRun = false
        private set

    override fun onCreate() {
        super.onCreate()

//        LeakCanary.install(this)

        val defaultSharedPreferences = PreferenceManager.getDefaultSharedPreferences(this)
        firstRun = defaultSharedPreferences.getInt(PREF_LAST_VERSION, 0) != BuildConfig.VERSION_CODE
        if (firstRun)
            defaultSharedPreferences.edit().putInt(PREF_LAST_VERSION, BuildConfig.VERSION_CODE).apply()

        //Logger.init().logLevel(if (BuildConfig.DEBUG) LogLevel.FULL else LogLevel.NONE)
        MMKV.initialize(this)
        migrateMod2Defaults(defaultSharedPreferences)
    }

    /**
     * Mod2 one-time migrations: allowInsecure ON by default and mux ON
     * by default, including existing Mod1 installs. Runs once (flag in
     * MMKV); turning either off in Settings afterwards sticks. Both
     * stores are written: settings UI reads SharedPreferences, the
     * daemon/config-gen reads MMKV.
     */
    private fun migrateMod2Defaults(prefs: android.content.SharedPreferences) {
        try {
            val editor = prefs.edit()
            if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_ALLOW_INSECURE_MIGRATED, false)) {
                MmkvManager.encodeSettings(AppConfig.PREF_ALLOW_INSECURE, true)
                editor.putBoolean(AppConfig.PREF_ALLOW_INSECURE, true)
                MmkvManager.encodeSettings(AppConfig.PREF_ALLOW_INSECURE_MIGRATED, true)
            }
            if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_MUX_MIGRATED, false)) {
                MmkvManager.encodeSettings(AppConfig.PREF_MUX_ENABLED, true)
                editor.putBoolean(AppConfig.PREF_MUX_ENABLED, true)
                MmkvManager.encodeSettings(AppConfig.PREF_MUX_MIGRATED, true)
            }
            editor.apply()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
