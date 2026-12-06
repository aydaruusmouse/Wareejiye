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
        setupSmsWake()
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

    /** SMS wake-up call: number to call, quiet minutes before calling, call length. Added under the SMS switches. */
    private fun setupSmsWake() {
        val ctx = requireContext()
        val w = com.hage.system.data.SmsWake
        val parent = binding.switchSmsRefund.parent as? android.view.ViewGroup ?: return
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(0, (12 * d).toInt(), 0, 0) }
        box.addView(android.widget.TextView(ctx).apply {
            text = "SMS wake-up call"; textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ctx.getColor(com.hage.system.R.color.hage_on_surface))
        })
        box.addView(android.widget.TextView(ctx).apply {
            text = "If no payment SMS comes from 222 or 898 for the set minutes, the phone calls this number and hangs up so waiting SMS arrive."
            textSize = 12f; setTextColor(ctx.getColor(com.hage.system.R.color.hage_muted))
        })
        val sw = com.google.android.material.switchmaterial.SwitchMaterial(ctx).apply { text = "Wake-up call on"; isChecked = w.enabled(ctx) }
        box.addView(sw)
        fun field(hint: String, value: String, number: Boolean = true) = com.google.android.material.textfield.TextInputLayout(ctx).apply {
            this.hint = hint
            addView(com.google.android.material.textfield.TextInputEditText(context).apply {
                setText(value); textSize = 13f
                inputType = if (number) android.text.InputType.TYPE_CLASS_NUMBER else android.text.InputType.TYPE_CLASS_PHONE
            })
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (6 * d).toInt() }
        }
        val num = field("Dial", w.number(ctx), number = false)
        val mins = field("Every (min)", w.minutes(ctx).toString())
        val secs = field("Call (sec)", w.seconds(ctx).toString())
        box.addView(android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.HORIZONTAL; addView(num); addView(mins); addView(secs) })
        val last = android.widget.TextView(ctx).apply { textSize = 12f; setTextColor(ctx.getColor(com.hage.system.R.color.hage_muted)) }
        fun showLast() { last.text = w.lastDial(ctx).takeIf { it > 0 }?.let { "Last call: " + com.hage.system.ui.formatTime(java.time.Instant.ofEpochMilli(it).toString()) } ?: "Not called yet" }
        showLast(); box.addView(last)
        box.addView(com.google.android.material.button.MaterialButton(ctx).apply {
            text = "Save wake-up call"; isAllCaps = false
            setOnClickListener {
                val m = mins.editText?.text?.toString()?.toIntOrNull() ?: 10
                val s = secs.editText?.text?.toString()?.toIntOrNull() ?: 5
                val n = num.editText?.text?.toString().orEmpty()
                if (sw.isChecked && n.isBlank()) { Toast.makeText(ctx, "Enter the number to dial", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                w.save(ctx, sw.isChecked, n, m, s)
                if (sw.isChecked && android.os.Build.VERSION.SDK_INT >= 28 &&
                    ctx.checkSelfPermission(android.Manifest.permission.ANSWER_PHONE_CALLS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(android.Manifest.permission.ANSWER_PHONE_CALLS, android.Manifest.permission.CALL_PHONE), 77)
                Toast.makeText(ctx, if (sw.isChecked) "Calls $n after $m min without payment SMS, for $s s" else "Wake-up call off", Toast.LENGTH_LONG).show()
                showLast()
            }
        })
        // Own section under "Automatic customer SMS".
        val root = parent.parent as? android.view.ViewGroup
        if (root != null) {
            val at = root.indexOfChild(parent) + 1
            root.addView(android.widget.TextView(ctx, null, 0, com.hage.system.R.style.ProfileSection).apply { text = "SMS wake-up call" }, at,
                android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = (20 * d).toInt() })
            val card = android.widget.LinearLayout(ctx, null, 0, com.hage.system.R.style.ProfileCard).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(paddingLeft, (12 * d).toInt(), paddingRight, (12 * d).toInt())
            }
            box.setPadding(0, 0, 0, 0); box.removeViewAt(0)   // section header replaces the bold title
            card.addView(box); root.addView(card, at + 1, android.widget.LinearLayout.LayoutParams(-1, -2).apply { leftMargin = (16 * d).toInt(); rightMargin = (16 * d).toInt() })
        } else parent.addView(box, parent.indexOfChild(binding.switchSmsRefund) + 1)
        parent.addView(com.google.android.material.button.MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "View / edit automatic SMS texts"; isAllCaps = false
            setOnClickListener { editAutoTexts() }
        }, parent.indexOfChild(binding.switchSmsRefund) + 1)
    }

    private fun editAutoTexts() {
        val ctx = requireContext(); val out = com.hage.system.data.SmsOut
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0) }
        val titles = linkedMapOf(out.AUTO_TOPUP to "Top-up needed", out.AUTO_EXTRA to "Extra kept", out.AUTO_REFUND to "Refund done")
        val inputs = titles.map { (key, title) ->
            box.addView(android.widget.TextView(ctx).apply { text = title; setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, (8 * d).toInt(), 0, 0) })
            key to android.widget.EditText(ctx).apply { setText(out.template(ctx, key)); textSize = 13f; minLines = 3 }.also { box.addView(it) }
        }
        box.addView(android.widget.TextView(ctx).apply {
            textSize = 12f; setTextColor(ctx.getColor(com.hage.system.R.color.hage_muted))
            text = "Placeholders: {bundle} {missing} {paid} {extra} {total} {amount}. Each line is sent as its own SMS."
        })
        com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle("Automatic SMS texts")
            .setView(android.widget.ScrollView(ctx).apply { addView(box) })
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Reset") { _, _ -> inputs.forEach { (k, _) -> out.setTemplate(ctx, k, null) }; Toast.makeText(ctx, "Default texts restored", Toast.LENGTH_SHORT).show() }
            .setPositiveButton("Save") { _, _ -> inputs.forEach { (k, e) -> out.setTemplate(ctx, k, e.text.toString().trim()) }; Toast.makeText(ctx, "Automatic SMS texts saved", Toast.LENGTH_SHORT).show() }
            .show()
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
