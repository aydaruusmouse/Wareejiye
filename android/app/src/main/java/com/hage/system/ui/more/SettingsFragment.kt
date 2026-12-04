package com.hage.system.ui.more

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.hage.system.HageApplication
import com.hage.system.MainActivity
import com.hage.system.data.SeedData
import com.hage.system.data.SmsMessageEntity
import com.hage.system.databinding.FragmentMoreBinding
import com.hage.system.moduleA.SmsPaymentReader
import com.hage.system.ussd.AccessibilityPermissionHelper
import com.hage.system.ussd.OperatorPrefs
import com.hage.system.ussd.SecurePrefs
import com.hage.system.ussd.UssdPinBridge
import kotlinx.coroutines.launch
import java.time.Instant

class SettingsFragment : Fragment(com.hage.system.R.layout.fragment_more) {
    private var _binding: FragmentMoreBinding? = null
    private val binding get() = _binding!!

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentMoreBinding.bind(view)
        val prefs = SecurePrefs(requireContext())
        val op = OperatorPrefs(requireContext())
        val repo = com.hage.system.data.HageRepository((requireActivity().application as HageApplication).db)
        UssdPinBridge.applyRuntimeUssdTimings(prefs)

        // Server connection (web dashboard sync)
        val sync = com.hage.system.data.BackendSync
        fun showSyncStatus() {
            val ctx = requireContext()
            binding.textSyncStatus.text = when {
                sync.lastError(ctx) != null -> "Last sync failed: ${sync.lastError(ctx)}"
                sync.lastOk(ctx) != null -> "Last sync: ${com.hage.system.ui.formatTime(sync.lastOk(ctx)!!)}"
                else -> "Last sync: not yet"
            }
        }
        showSyncStatus()
        binding.btnSaveServer.setOnClickListener {
            if (!sync.isSignedIn(requireContext())) {
                startActivity(android.content.Intent(requireContext(), com.hage.system.LoginActivity::class.java)); return@setOnClickListener
            }
            binding.textSyncStatus.text = "Syncing…"
            viewLifecycleOwner.lifecycleScope.launch {
                val err = sync.sync(requireContext(), (requireActivity().application as HageApplication).db)
                android.widget.Toast.makeText(requireContext(), err?.let { "Sync failed: $it" } ?: "Synced with server", android.widget.Toast.LENGTH_LONG).show()
                showSyncStatus()
            }
        }

        setupSms()
        binding.inputBundleSteps.setText(prefs.bundleUssdSteps)
        binding.inputPin.setText(prefs.pin)

        // Exchange rate (SLSH → USD) used by Reports
        val pd = com.hage.system.data.Profit
        val cur = pd.slshPerUsd(requireContext())
        binding.inputSlshRate.setText(if (cur % 1.0 == 0.0) cur.toLong().toString() else cur.toString())
        binding.btnSaveProfit.setOnClickListener {
            val slsh = binding.inputSlshRate.text.toString().toDoubleOrNull()
            if (slsh == null || slsh <= 0) {
                Toast.makeText(requireContext(), "Enter the exchange rate", Toast.LENGTH_SHORT).show(); return@setOnClickListener
            }
            pd.save(requireContext(), slsh, pd.resellerRate(requireContext()))
            Toast.makeText(requireContext(), "Exchange rate saved", Toast.LENGTH_SHORT).show()
        }

        binding.btnSaveSettings.setOnClickListener {
            prefs.pin = binding.inputPin.text?.toString().orEmpty()
            prefs.useAccessibilityUssdPin = true
            UssdPinBridge.applyRuntimeUssdTimings(prefs)
            Toast.makeText(requireContext(), "PIN saved", Toast.LENGTH_SHORT).show()
        }

        binding.btnAccessibility.setOnClickListener {
            AccessibilityPermissionHelper.openAccessibilitySettings(requireContext())
        }


        binding.btnSimulate.setOnClickListener {
            val sample = """
                Adeegsadaha: 650123456
                Lacagta: ${'$'}5,500.00
                Lambarka helaya: 657654321
                Adeegga: Dhamays Unlimited
                Transaction: TXN${System.currentTimeMillis()}
            """.trimIndent()
            val app = requireActivity().application as HageApplication
            viewLifecycleOwner.lifecycleScope.launch {
                val sms = SmsMessageEntity(
                    id = SeedData.newId(),
                    phone = "eMoney",
                    body = sample,
                    direction = "inbound",
                    sim_type = "provider_a",
                    timestamp = Instant.now().toString(),
                    processed = false
                )
                app.db.smsDao().insert(sms)
                val id = SmsPaymentReader(app.db).processSms(sms)
                Toast.makeText(
                    requireContext(),
                    if (id != null) "Transaction created: $id" else "No transaction created",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** Customer SMS: which SIM sends, and the three automatic messages. */
    private fun setupSms() {
        val ctx = requireContext()
        val db = (requireActivity().application as HageApplication).db
        val out = com.hage.system.data.SmsOut
        viewLifecycleOwner.lifecycleScope.launch {
            val sims = db.simRouteDao().getAll().filter { it.enabled }
            val labels = sims.map { it.sim_no + " · " + (if (it.network.equals("Telesom", true)) "Telesom" else "Somtel") }
            binding.inputSmsSim.setAdapter(android.widget.ArrayAdapter(ctx, android.R.layout.simple_list_item_1, labels))
            val current = sims.indexOfFirst { it.id == out.senderSimId(ctx) }.takeIf { it >= 0 } ?: 0
            if (labels.isNotEmpty()) binding.inputSmsSim.setText(labels[current], false)
            binding.inputSmsSim.setOnItemClickListener { _, _, pos, _ ->
                out.setSenderSimId(ctx, sims[pos].id)
                Toast.makeText(ctx, "SMS will be sent from ${sims[pos].sim_no}", Toast.LENGTH_SHORT).show()
            }
        }
        listOf(binding.switchSmsTopup to out.AUTO_TOPUP, binding.switchSmsExtra to out.AUTO_EXTRA, binding.switchSmsRefund to out.AUTO_REFUND)
            .forEach { (sw, key) ->
                sw.isChecked = out.enabled(ctx, key)
                sw.setOnCheckedChangeListener { _, on -> out.setEnabled(ctx, key, on) }
            }
    }

    override fun onResume() {
        super.onResume()
        // Shows whether Android actually has Hage's accessibility service connected.
        val ctx = requireContext()
        val running = com.hage.system.ussd.UssdAccessibilityService.isRunning()
        val enabled = com.hage.system.ussd.UssdAccessibilityService.isEnabled(ctx)
        val (label, fg, bg) = when {
            running -> Triple("On", com.hage.system.R.color.status_success, com.hage.system.R.color.status_success_bg)
            enabled -> Triple("Not running", com.hage.system.R.color.status_pending, com.hage.system.R.color.status_pending_bg)
            else -> Triple("Off", com.hage.system.R.color.status_failed, com.hage.system.R.color.status_failed_bg)
        }
        binding.textAccessibilityState.text = label
        binding.textAccessibilityState.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, fg))
        binding.textAccessibilityState.background.mutate().setTint(androidx.core.content.ContextCompat.getColor(ctx, bg))
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
