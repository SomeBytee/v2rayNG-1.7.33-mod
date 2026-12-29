package com.v2ray.ang.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toast
import com.v2ray.ang.service.V2RayServiceManager
import com.v2ray.ang.util.DnsChanger
import com.v2ray.ang.util.DnsQuery
import com.v2ray.ang.util.MessageUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mod5: DNS Changer screen. Enter a DNS server IP once (e.g.
 * your own Smart DNS), Activate, and only DNS traffic goes
 * through the VPN to that server; everything else stays direct.
 * Mutually exclusive with a connected config (one Android VPN).
 */
class DnsChangerActivity : BaseActivity() {

    private enum class Running { UNKNOWN, NONE, CONFIG, DNS }

    private var running = Running.UNKNOWN
    private var applyingPreset = false

    private lateinit var spPreset: Spinner
    private lateinit var etPrimary: EditText
    private lateinit var etSecondary: EditText
    private lateinit var etDomain: EditText
    private lateinit var tvStatus: TextView
    private lateinit var tvTestResult: TextView
    private lateinit var btnTest: Button

    private val presets = listOf(
        Triple("Custom", "", ""),
        Triple("Cloudflare", "1.1.1.1", "1.0.0.1"),
        Triple("Google", "8.8.8.8", "8.8.4.4"),
        Triple("Quad9", "9.9.9.9", "149.112.112.112"),
        Triple("AdGuard", "94.140.14.14", "94.140.15.15")
    )

    private val requestVpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) {
                activate()
            } else {
                toast(R.string.dns_changer_vpn_permission_denied)
            }
        }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_STATE_RUNNING,
                AppConfig.MSG_STATE_START_SUCCESS -> {
                    running = if (intent.getStringExtra("content") == "dns") {
                        Running.DNS
                    } else {
                        Running.CONFIG
                    }
                    refreshStatus()
                }
                AppConfig.MSG_STATE_NOT_RUNNING,
                AppConfig.MSG_STATE_STOP_SUCCESS,
                AppConfig.MSG_STATE_START_FAILURE -> {
                    running = Running.NONE
                    refreshStatus()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.title_dns_changer)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun label(textRes: Int) = TextView(this).apply { setText(textRes) }
        fun field(hint: String, value: String) = EditText(this).apply {
            this.hint = hint
            setText(value)
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }

        tvStatus = TextView(this).apply { textSize = 16f }
        root.addView(tvStatus)

        root.addView(label(R.string.dns_changer_preset))
        spPreset = Spinner(this)
        spPreset.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            presets.map { it.first }
        )
        root.addView(spPreset)

        root.addView(label(R.string.dns_changer_primary))
        etPrimary = field("1.1.1.1", DnsChanger.primary())
        root.addView(etPrimary)

        root.addView(label(R.string.dns_changer_secondary))
        etSecondary = field(getString(R.string.dns_changer_optional), DnsChanger.secondary())
        root.addView(etSecondary)

        val btnActivate = Button(this).apply {
            setText(R.string.dns_changer_activate)
            setOnClickListener { onActivateClicked() }
        }
        root.addView(btnActivate)

        val btnDeactivate = Button(this).apply {
            setText(R.string.dns_changer_deactivate)
            setOnClickListener { deactivate() }
        }
        root.addView(btnDeactivate)

        root.addView(label(R.string.dns_changer_test_domain))
        etDomain = field("discord.com", "discord.com")
        root.addView(etDomain)

        btnTest = Button(this).apply {
            setText(R.string.dns_changer_test)
            setOnClickListener { onTestClicked() }
        }
        root.addView(btnTest)

        tvTestResult = TextView(this)
        root.addView(tvTestResult)

        root.addView(TextView(this).apply {
            setText(R.string.dns_changer_note)
            setPadding(0, pad, 0, 0)
        })

        setContentView(ScrollView(this).apply { addView(root) })

        // Preset fills the fields; typing in a field means Custom.
        spPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?, view: View?, position: Int, id: Long
            ) {
                if (position == 0) return
                applyingPreset = true
                etPrimary.setText(presets[position].second)
                etSecondary.setText(presets[position].third)
                applyingPreset = false
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        val watcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                if (!applyingPreset && spPreset.selectedItemPosition != 0) {
                    spPreset.setSelection(0)
                }
            }

            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        }
        etPrimary.addTextChangedListener(watcher)
        etSecondary.addTextChangedListener(watcher)
        // Reflect a saved preset, if the saved values match one.
        val saved = presets.indexOfFirst {
            it.second == DnsChanger.primary() && it.third == DnsChanger.secondary()
        }
        if (saved > 0) spPreset.setSelection(saved)

        registerReceiver(receiver, IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY))
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        MessageUtil.sendMsg2Service(this, AppConfig.MSG_REGISTER_CLIENT, "")
    }

    override fun onPause() {
        super.onPause()
        // Remember typed values even without activating.
        DnsChanger.save(
            etPrimary.text.toString(),
            etSecondary.text.toString()
        )
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(receiver)
        } catch (e: Exception) {
        }
        super.onDestroy()
    }

    private fun refreshStatus() {
        tvStatus.text = when (running) {
            Running.DNS -> getString(
                R.string.dns_changer_status_active, DnsChanger.primary()
            )
            Running.CONFIG -> getString(R.string.dns_changer_status_config)
            else -> if (DnsChanger.isDesiredActive()) {
                getString(R.string.dns_changer_status_starting)
            } else {
                getString(R.string.dns_changer_status_inactive)
            }
        }
    }

    /** Validate + save; returns false (with a named error) if bad. */
    private fun validateAndSave(): Boolean {
        val primary = DnsChanger.normalize(etPrimary.text.toString())
        val secondary = DnsChanger.normalize(etSecondary.text.toString())
        if (!DnsChanger.isValidIp(primary)) {
            etPrimary.error = getString(R.string.dns_changer_invalid_primary)
            etPrimary.requestFocus()
            return false
        }
        if (secondary.isNotEmpty() && !DnsChanger.isValidIp(secondary)) {
            etSecondary.error = getString(R.string.dns_changer_invalid_secondary)
            etSecondary.requestFocus()
            return false
        }
        DnsChanger.save(primary, secondary)
        return true
    }

    private fun onActivateClicked() {
        if (!validateAndSave()) return
        val intent = VpnService.prepare(this)
        if (intent == null) {
            activate()
        } else {
            requestVpnPermission.launch(intent)
        }
    }

    private fun activate() {
        lifecycleScope.launch {
            if (running == Running.UNKNOWN) {
                // Give the register-client reply a moment so we
                // never start DNS mode over a running config.
                MessageUtil.sendMsg2Service(
                    this@DnsChangerActivity, AppConfig.MSG_REGISTER_CLIENT, ""
                )
                delay(600)
            }
            if (running == Running.CONFIG || running == Running.DNS) {
                // One VPN only: stop the config (or restart DNS with
                // new IPs) first, then start DNS mode. Desired flag
                // is set AFTER the stop, because a stop clears it.
                MessageUtil.sendMsg2Service(
                    this@DnsChangerActivity, AppConfig.MSG_STATE_STOP, ""
                )
                running = Running.NONE
                delay(700)
            }
            DnsChanger.setDesiredActive(true)
            refreshStatus()
            V2RayServiceManager.startDnsChanger(this@DnsChangerActivity)
        }
    }

    private fun deactivate() {
        DnsChanger.setDesiredActive(false)
        MessageUtil.sendMsg2Service(this, AppConfig.MSG_STATE_STOP, "")
        running = Running.NONE
        refreshStatus()
    }

    private fun onTestClicked() {
        if (!validateAndSave()) return
        val domain = etDomain.text.toString().trim()
        if (!DnsQuery.isValidDomain(domain)) {
            etDomain.error = getString(R.string.dns_changer_invalid_domain)
            etDomain.requestFocus()
            return
        }
        val primary = DnsChanger.primary()
        btnTest.isEnabled = false
        tvTestResult.text = getString(R.string.connection_test_testing)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                DnsQuery.test(primary, domain)
            }
            btnTest.isEnabled = true
            tvTestResult.text = if (result.error.isEmpty()) {
                getString(
                    R.string.dns_changer_test_result,
                    domain, result.ips.joinToString(", "), result.ms
                )
            } else {
                getString(
                    R.string.dns_changer_test_failed,
                    domain, result.error, result.ms
                )
            }
        }
    }
}
