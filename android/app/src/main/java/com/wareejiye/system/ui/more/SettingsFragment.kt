package com.wareejiye.system.ui.more

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.wareejiye.system.HageApplication
import com.wareejiye.system.MainActivity
import com.wareejiye.system.data.SeedData
import com.wareejiye.system.data.SmsMessageEntity
import com.wareejiye.system.databinding.FragmentMoreBinding
import com.wareejiye.system.moduleA.SmsPaymentReader
import com.wareejiye.system.ussd.AccessibilityPermissionHelper
import com.wareejiye.system.ussd.OperatorPrefs
import com.wareejiye.system.ussd.SecurePrefs
import com.wareejiye.system.ussd.UssdPinBridge
import kotlinx.coroutines.launch
import java.time.Instant

class SettingsFragment : Fragment(com.wareejiye.system.R.layout.fragment_more) {
    private var _binding: FragmentMoreBinding? = null
    private val binding get() = _binding!!

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentMoreBinding.bind(view)
        val prefs = SecurePrefs(requireContext())
        val op = OperatorPrefs(requireContext())
        val repo = com.wareejiye.system.data.HageRepository((requireActivity().application as HageApplication).db)
        UssdPinBridge.applyRuntimeUssdTimings(prefs)

        // Server connection (web dashboard sync)
        val sync = com.wareejiye.system.data.BackendSync
        fun showSyncStatus() {
            val ctx = requireContext()
            binding.textSyncStatus.text = when {
                sync.lastError(ctx) != null -> "Last sync failed: ${sync.lastError(ctx)}"
                sync.lastOk(ctx) != null -> "Last sync: ${com.wareejiye.system.ui.formatTime(sync.lastOk(ctx)!!)}"
                else -> "Last sync: not yet"
            }
        }
        showSyncStatus()
        // Opens the mymerchant API test screen (Phase-1 reachability + login/report test).
        binding.btnMerchantTest.setOnClickListener {
            startActivity(android.content.Intent(requireContext(), com.wareejiye.system.ui.merchant.MerchantTestActivity::class.java))
        }
        binding.btnSaveServer.setOnClickListener {
            if (!sync.isSignedIn(requireContext())) {
                startActivity(android.content.Intent(requireContext(), com.wareejiye.system.LoginActivity::class.java)); return@setOnClickListener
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
        setupExchange()
        // Bundle-only customer SMS (top-up needed / extra kept) do not apply to exchange.
        listOf(binding.switchSmsTopup, binding.switchSmsExtra).forEach { (it.parent as? View)?.visibility = View.GONE }
        binding.inputBundleSteps.setText(prefs.bundleUssdSteps)
        setupSecurity(prefs)
        view.post { if (_binding != null) buildTabs() }

        // Exchange rate (SLSH → USD) used by Reports
        val pd = com.wareejiye.system.data.Profit
        val cur = pd.slshPerUsd(requireContext())
        binding.inputSlshRate.setText(if (cur % 1.0 == 0.0) cur.toLong().toString() else cur.toString())
        binding.btnSaveProfit.setOnClickListener {
            val slsh = binding.inputSlshRate.text.toString().toDoubleOrNull()
            if (slsh == null || slsh <= 0) {
                Toast.makeText(requireContext(), "Enter the exchange rate", Toast.LENGTH_SHORT).show(); return@setOnClickListener
            }
            pd.save(requireContext(), slsh, pd.resellerRate(requireContext()))
            Toast.makeText(requireContext(), "Rate saved", Toast.LENGTH_SHORT).show()
        }

        binding.btnSaveSettings.setOnClickListener {
            if (!securityUnlocked) { unlockSecurity(); return@setOnClickListener }
            val r = binding.inputPin.text?.toString().orEmpty().trim()
            val m = binding.inputMoneyPin.text?.toString().orEmpty().trim()
            val a = binding.inputAdminPin.text?.toString().orEmpty().trim()
            var simChanged = false
            simPinFields.forEach { (id, pair) ->
                pair.first.text?.toString().orEmpty().trim().takeIf { it.isNotEmpty() }?.let { prefs.setSimPin(id, it); simChanged = true }
                pair.second?.text?.toString().orEmpty().trim().takeIf { it.isNotEmpty() }?.let { prefs.setSimAdminPin(id, it); simChanged = true }
            }
            if (a.isNotEmpty()) prefs.adminPin = a
            if (r.isNotEmpty()) prefs.pin = r                 // empty = keep the saved PIN
            if (m.isNotEmpty()) prefs.moneyPin = m
            prefs.useAccessibilityUssdPin = true
            UssdPinBridge.applyRuntimeUssdTimings(prefs)
            Toast.makeText(requireContext(), if (r.isEmpty() && m.isEmpty() && a.isEmpty() && !simChanged) "No change" else "PIN saved", Toast.LENGTH_SHORT).show()
            setupSecurity(prefs)   // lock again
        }

        binding.btnAccessibility.setOnClickListener {
            AccessibilityPermissionHelper.promptEnable(requireActivity())
        }


        binding.btnSimulate.setOnClickListener {
            val exchangeOn = true
            val sample = if (exchangeOn)
                "Tix: ${System.currentTimeMillis() % 100000000000}, Waxaad $10 ka heshay TEST CUSTOMER (634000000) Tar: test"
            else """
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
                    phone = if (exchangeOn) "898" else "eMoney",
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
        val out = com.wareejiye.system.data.SmsOut
        viewLifecycleOwner.lifecycleScope.launch {
            val sims = db.simRouteDao().getAll().filter { it.enabled && com.wareejiye.system.data.Exchange.usable(it.network) }
            val labels = sims.map { it.sim_no + " · " + (if (it.network.equals("Telesom", true)) "Telesom" else "Somtel") }
            binding.inputSmsSim.apply { keyListener = null; isCursorVisible = false; setOnClickListener { showDropDown() } }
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
        val w = com.wareejiye.system.data.SmsWake
        val parent = binding.switchSmsRefund.parent as? android.view.ViewGroup ?: return
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(0, (12 * d).toInt(), 0, 0) }
        box.addView(android.widget.TextView(ctx).apply {
            text = "SMS wake-up call"; textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ctx.getColor(com.wareejiye.system.R.color.hage_on_surface))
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
        val last = android.widget.TextView(ctx).apply { textSize = 12f; setTextColor(ctx.getColor(com.wareejiye.system.R.color.hage_muted)) }
        fun showLast() { last.text = w.lastDial(ctx).takeIf { it > 0 }?.let { "Last call: " + com.wareejiye.system.ui.formatTime(java.time.Instant.ofEpochMilli(it).toString()) } ?: "Not called yet" }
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
            root.addView(android.widget.TextView(ctx, null, 0, com.wareejiye.system.R.style.ProfileSection).apply { text = "SMS wake-up call" }, at,
                android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = (20 * d).toInt() })
            val card = android.widget.LinearLayout(ctx, null, 0, com.wareejiye.system.R.style.ProfileCard).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(paddingLeft, (12 * d).toInt(), paddingRight, (12 * d).toInt())
            }
            box.setPadding(0, 0, 0, 0); box.removeViewAt(0)   // section header replaces the bold title
            card.addView(box); root.addView(card, at + 1, android.widget.LinearLayout.LayoutParams(-1, -2).apply { leftMargin = (16 * d).toInt(); rightMargin = (16 * d).toInt() })
        } else parent.addView(box, parent.indexOfChild(binding.switchSmsRefund) + 1)
        // Edit button next to each automatic SMS switch.
        val out = com.wareejiye.system.data.SmsOut
        listOf(binding.switchSmsTopup to out.AUTO_TOPUP, binding.switchSmsExtra to out.AUTO_EXTRA, binding.switchSmsRefund to out.AUTO_REFUND).forEach { (sw, key) ->
            val i = parent.indexOfChild(sw); parent.removeView(sw)
            val row = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            row.addView(sw, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(android.widget.ImageButton(ctx).apply {
                setImageResource(android.R.drawable.ic_menu_edit); contentDescription = "Edit text"
                background = null; setColorFilter(ctx.getColor(com.wareejiye.system.R.color.hage_primary))
                setOnClickListener { editAutoText(key, sw.text.toString()) }
            }, android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { gravity = android.view.Gravity.CENTER_VERTICAL })
            sw.minHeight = 0; sw.setPadding(sw.paddingLeft, 0, sw.paddingRight, 0)
            parent.addView(row, i)
        }
    }

    /**
     * Exchange: on/off, the rate table (several rates by amount range) and the two USSD steps that pay the sender back.
     * Placed under "USSD automation".
     */
    private fun setupExchange() {
        val ctx = requireContext()
        val ex = com.wareejiye.system.data.Exchange
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val card = binding.btnSimulate.parent as? android.view.ViewGroup ?: return
        val root = card.parent as? android.view.ViewGroup ?: return
        val at = root.indexOfChild(card) + 1
        val muted = ctx.getColor(com.wareejiye.system.R.color.hage_muted)

        val box = android.widget.LinearLayout(ctx, null, 0, com.wareejiye.system.R.style.ProfileCard).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(paddingLeft, dp(12), paddingRight, dp(12))
        }

        fun title(t: String) = android.widget.TextView(ctx).apply {
            text = t; textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, dp(14), 0, dp(4))
            setTextColor(ctx.getColor(com.wareejiye.system.R.color.hage_on_surface))
        }
        fun note(t: String) = android.widget.TextView(ctx).apply { visibility = View.GONE; text = t }   // descriptions hidden
        fun field(hint: String, value: String, number: Boolean = false) = com.google.android.material.textfield.TextInputLayout(ctx).apply {
            this.hint = hint
            addView(com.google.android.material.textfield.TextInputEditText(context).apply {
                setText(value); textSize = 13f; isSingleLine = true
                if (number) inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            })
        }
        fun picker(hint: String) = com.google.android.material.textfield.TextInputLayout(ctx, null,
            com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle).apply {
            this.hint = hint
            addView(android.widget.AutoCompleteTextView(context).apply { keyListener = null; isCursorVisible = false; textSize = 13f; setOnClickListener { showDropDown() } })
            layoutParams = android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4); topMargin = dp(4) }
        }
        val W = com.wareejiye.system.data.Wallets
        val types = listOf(W.NUMBER, W.MERCHANT)
        val typeLabels = types.map { W.label(it) }

        // 1) Sending number: the SIM that pays the exchange. Receiving SIM and each SIM's type are set in SIMs (Service / Type).
        box.addView(title("Sending number"))
        box.addView(note("The SIM that pays customers. The receiving SIM and each SIM's type (Merchant / Normal number) are set in SIMs."))
        var showStepsFor: (String) -> Unit = {}   // set by the USSD steps editor below
        val sendSim = picker("Sending SIM")
        sendSim.layoutParams = android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
        box.addView(sendSim)
        fun row(vararg v: View) = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.HORIZONTAL; v.forEach { addView(it) } }
        fun ac(t: com.google.android.material.textfield.TextInputLayout) = t.editText as android.widget.AutoCompleteTextView
        var sims: List<com.wareejiye.system.data.SimRouteEntity> = emptyList()
        viewLifecycleOwner.lifecycleScope.launch {
            val db = (requireActivity().application as HageApplication).db
            sims = db.simRouteDao().getAll().filter { it.enabled && com.wareejiye.system.data.Exchange.usable(it.network) }
            val labels = sims.map { it.sim_no + " · " + it.network }
            ac(sendSim).setAdapter(android.widget.ArrayAdapter(ctx, android.R.layout.simple_list_item_1, labels))
            val r = W.sendRoute(ctx, db)
            sims.indexOfFirst { it.id == r?.id }.takeIf { it >= 0 }?.let { ac(sendSim).setText(labels[it], false) }
            if (sims.isEmpty()) sendSim.helperText = "Add a SIM in SIMs first"
            // The steps follow the sending SIM's type (from the SIMs table).
            fun typeHint(id: String?) { id?.let { val t = W.typeOf(ctx, it); sendSim.helperText = null; showStepsFor(t) } }
            typeHint(r?.id)
            ac(sendSim).setOnItemClickListener { _, _, pos, _ -> typeHint(sims.getOrNull(pos)?.id) }
        }
        box.addView(com.google.android.material.button.MaterialButton(ctx).apply {
            text = "Save sending number"; isAllCaps = false
            setOnClickListener {
                val id = sims.firstOrNull { (it.sim_no + " · " + it.network) == ac(sendSim).text.toString() }?.id.orEmpty()
                if (id.isBlank()) { Toast.makeText(ctx, "Choose the sending SIM", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                // Only this SIM sends: it becomes Sender (or Both if it also receives); others stop sending.
                viewLifecycleOwner.lifecycleScope.launch {
                    val db = (requireActivity().application as HageApplication).db
                    db.simRouteDao().getAll().forEach { sim ->
                        val role = W.roleOf(ctx, sim)
                        val newRole = when {
                            sim.id == id -> if (W.receives(role)) W.ROLE_BOTH else W.ROLE_SENDER
                            role == W.ROLE_BOTH -> W.ROLE_RECEIVER
                            role == W.ROLE_SENDER -> W.ROLE_NONE
                            else -> role
                        }
                        if (newRole != sim.service) db.simRouteDao().update(sim.copy(service = newRole))
                    }
                    W.syncFromSims(ctx, db, prefer = id)
                    binding.rowSecondPin.visibility = if (W.twoNumbers(ctx)) View.VISIBLE else View.GONE
                    Toast.makeText(ctx, if (W.twoNumbers(ctx)) "Saved — this SIM pays, another receives" else "Saved — one SIM receives and pays", Toast.LENGTH_LONG).show()
                }
            }
        })

        // 2) USSD steps — different for a normal number and a merchant.
        box.addView(title("USSD steps"))
        val tabs = android.widget.RadioGroup(ctx).apply { orientation = android.widget.RadioGroup.HORIZONTAL }
        val tabBtns = types.map { t -> android.widget.RadioButton(ctx).apply { text = W.label(t); id = View.generateViewId() }.also { tabs.addView(it) } }
        box.addView(tabs)
        // Editable list of steps: step 1 = code dialled, each next step = answer typed into the next screen.
        class StepList(val title: String) {
            val box = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.VERTICAL }
            private val rows = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.VERTICAL }
            init {
                box.addView(android.widget.TextView(ctx).apply {
                    text = title; textSize = 13f; setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, dp(8), 0, 0)
                    setTextColor(ctx.getColor(com.wareejiye.system.R.color.hage_on_surface))
                })
                box.addView(rows)
                box.addView(com.google.android.material.button.MaterialButton(ctx, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                    text = "+ Add step"; isAllCaps = false; setOnClickListener { add("") }
                })
            }
            fun relabel() { for (i in 0 until rows.childCount) {
                val f = (rows.getChildAt(i) as android.widget.LinearLayout).getChildAt(0) as com.google.android.material.textfield.TextInputLayout
                f.hint = if (i == 0) "Step 1 · dial (e.g. ${if (title.contains("balance")) "*222#" else "*220*{PHONE}*{AMOUNT}#"})" else "Step ${i + 1} · answer (e.g. 1, {PIN})"
            } }
            fun add(v: String) {
                val row = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
                row.addView(field("", v), android.widget.LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(android.widget.ImageButton(ctx).apply {
                    setImageResource(android.R.drawable.ic_menu_delete); contentDescription = "Remove step"; background = null
                    setColorFilter(ctx.getColor(com.wareejiye.system.R.color.status_failed))
                    setOnClickListener {
                        val step = ((row.getChildAt(0) as com.google.android.material.textfield.TextInputLayout).editText?.text?.toString().orEmpty()).ifBlank { "this empty step" }
                        com.wareejiye.system.ui.SoDialog(ctx)
                            .setTitle("Delete step?").setMessage("Remove $step from $title? Save the steps afterwards to keep the change.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Delete") { _, _ -> rows.removeView(row); relabel() }
                            .show()
                    }
                }, android.widget.LinearLayout.LayoutParams(dp(40), dp(40)))
                rows.addView(row); relabel()
            }
            fun set(list: List<String>) { rows.removeAllViews(); list.forEach { add(it) } }
            fun values() = (0 until rows.childCount).map {
                ((rows.getChildAt(it) as android.widget.LinearLayout).getChildAt(0) as com.google.android.material.textfield.TextInputLayout)
                    .editText?.text?.toString().orEmpty().trim()
            }.filter { it.isNotEmpty() }
        }
        val slshSteps = StepList("Send Shilling (222)")
        val usdSteps = StepList("Send Dollar (898)")
        box.addView(slshSteps.box); box.addView(usdSteps.box)
        val balSlsh = StepList("Check Shilling balance")
        val balUsd = StepList("Check Dollar balance")
        box.addView(balSlsh.box); box.addView(balUsd.box)
        box.addView(note("{PHONE} = customer's number · {AMOUNT} = amount sent · {PIN} = ServicePin · {ADMINPIN} = AdminPin. No steps = that currency is not sent."))
        var editing = W.MERCHANT
        var editingNet = "Telesom"
        fun t(f: com.google.android.material.textfield.TextInputLayout) = f.editText?.text?.toString().orEmpty()
        fun show(type: String = editing, net: String = editingNet) {
            editing = type; editingNet = net
            slshSteps.set(ex.steps(ctx, "SLSH", type, net)); usdSteps.set(ex.steps(ctx, "USD", type, net))
            balSlsh.set(ex.balanceSteps(ctx, "SLSH", type, net)); balUsd.set(ex.balanceSteps(ctx, "USD", type, net))
        }
        // Network tabs: Telesom always; each other network appears once a SIM of it is added in SIMs.
        val netGroup = android.widget.RadioGroup(ctx).apply { orientation = android.widget.RadioGroup.HORIZONTAL; visibility = View.GONE; tag = "net" }
        box.addView(netGroup, box.indexOfChild(tabs))
        viewLifecycleOwner.lifecycleScope.launch {
            val nets = listOf("Telesom") + com.wareejiye.system.HageApplication.instance.db.simRouteDao().getAll()
                .map { if (ex.isSomtel(it.network)) "Somtel" else "Telesom" }.distinct().filter { it != "Telesom" && ex.usable(it) }
            if (nets.size < 2) return@launch
            nets.forEach { n ->
                netGroup.addView(android.widget.RadioButton(ctx).apply {
                    id = View.generateViewId(); text = "$n SIM"; isChecked = n == "Telesom"
                    setOnClickListener { show(net = n) }
                })
            }
            netGroup.visibility = View.VISIBLE
        }
        val startType = W.sendType(ctx)
        tabBtns[types.indexOf(startType).coerceAtLeast(0)].isChecked = true; show(startType)
        showStepsFor = { t -> tabBtns[types.indexOf(t).coerceAtLeast(0)].isChecked = true; show(t) }
        tabs.setOnCheckedChangeListener { _, id -> show(type = types[tabBtns.indexOfFirst { it.id == id }.coerceAtLeast(0)]) }
        box.addView(com.google.android.material.button.MaterialButton(ctx).apply {
            text = "Save USSD steps"; isAllCaps = false
            setOnClickListener {
                val s = slshSteps.values(); val u = usdSteps.values()
                if (listOf(s, u).any { it.isNotEmpty() && !it[0].startsWith("*") }) {
                    Toast.makeText(ctx, "Step 1 must be a USSD code starting with *", Toast.LENGTH_LONG).show(); return@setOnClickListener
                }
                if (listOf(s, u).any { l -> l.isNotEmpty() && (l.none { it.contains("{PHONE}") } || l.none { it.contains("{AMOUNT}") }) }) {
                    Toast.makeText(ctx, "The steps must include {PHONE} and {AMOUNT}", Toast.LENGTH_LONG).show(); return@setOnClickListener
                }
                ex.saveSteps(ctx, "SLSH", editing, s, editingNet); ex.saveSteps(ctx, "USD", editing, u, editingNet)
                if (listOf(balSlsh.values(), balUsd.values()).any { it.isNotEmpty() && !it[0].startsWith("*") }) {
                    Toast.makeText(ctx, "Balance step 1 must be a USSD code starting with *", Toast.LENGTH_LONG).show(); return@setOnClickListener
                }
                ex.saveBalanceSteps(ctx, "SLSH", editing, balSlsh.values(), editingNet); ex.saveBalanceSteps(ctx, "USD", editing, balUsd.values(), editingNet)
                Toast.makeText(ctx, "$editingNet ${W.label(editing)} USSD steps saved — locked", Toast.LENGTH_SHORT).show()
                applyUssdLock()
            }
        })

        // 3) Minimum transfer
        box.addView(title("Minimum to receive"))
        box.addView(note("A customer must send at least this before it is exchanged (earlier small payments are added together). 0 = no minimum."))
        fun plain(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        val minSlsh = field("Minimum Shilling received", plain(ex.minPayout(ctx, "SLSH")), number = true)
        val minUsd = field("Minimum Dollar received (e.g. 5)", plain(ex.minPayout(ctx, "USD")), number = true)
        box.addView(row(minSlsh.apply { layoutParams = android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) } },
            minUsd.apply { layoutParams = android.widget.LinearLayout.LayoutParams(0, -2, 1f) }))
        val actions = android.widget.RadioGroup(ctx)
        val keep = android.widget.RadioButton(ctx).apply { id = View.generateViewId(); text = "Keep in the customer's balance and SMS them to top up" }
        val refund = android.widget.RadioButton(ctx).apply { id = View.generateViewId(); text = "Refund it to the customer automatically" }
        actions.addView(keep); actions.addView(refund)
        (if (ex.belowMinAction(ctx) == ex.BELOW_MIN_REFUND) refund else keep).isChecked = true
        box.addView(actions)
        box.addView(row(
            com.google.android.material.button.MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Reminder SMS"; isAllCaps = false; maxLines = 1; textSize = 13f
                setPadding((8 * resources.displayMetrics.density).toInt(), paddingTop, (8 * resources.displayMetrics.density).toInt(), paddingBottom)
                setOnClickListener { editAutoText(com.wareejiye.system.data.SmsOut.AUTO_BELOW_MIN, "Below minimum SMS") }
                layoutParams = android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) }
            },
            com.google.android.material.button.MaterialButton(ctx).apply {
                text = "Save minimum"; isAllCaps = false
                layoutParams = android.widget.LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener {
                    val s = t(minSlsh).toDoubleOrNull() ?: 0.0; val u = t(minUsd).toDoubleOrNull() ?: 0.0
                    ex.saveMinimum(ctx, s.coerceAtLeast(0.0), u.coerceAtLeast(0.0), if (refund.isChecked) ex.BELOW_MIN_REFUND else ex.BELOW_MIN_KEEP)
                    Toast.makeText(ctx, "Minimum saved", Toast.LENGTH_SHORT).show()
                }
            }))

        root.addView(android.widget.TextView(ctx, null, 0, com.wareejiye.system.R.style.ProfileSection).apply { text = "Exchange" }, at,
            android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        root.addView(box, at + 1, android.widget.LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(16); rightMargin = dp(16) })
    }

    private fun editAutoText(key: String, title: String) {
        val ctx = requireContext(); val out = com.wareejiye.system.data.SmsOut
        val d = resources.displayMetrics.density
        val input = android.widget.EditText(ctx).apply { setText(out.template(ctx, key)); textSize = 13f; minLines = 4 }
        val box = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
            addView(input)
            addView(android.widget.TextView(ctx).apply { textSize = 12f; setTextColor(ctx.getColor(com.wareejiye.system.R.color.hage_muted))
                text = if (key == com.wareejiye.system.data.SmsOut.AUTO_BELOW_MIN) "{received} {min} {total} {missing}" else "{amount}" })
        }
        com.wareejiye.system.ui.SoDialog(ctx)
            .setTitle(title).setView(box)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Default") { _, _ -> out.setTemplate(ctx, key, null); Toast.makeText(ctx, "Default text restored", Toast.LENGTH_SHORT).show() }
            .setPositiveButton("Save") { _, _ -> out.setTemplate(ctx, key, input.text.toString().trim()); Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show() }
            .show()
    }

    // PINs are locked behind the phone's screen lock; values are never shown, only replaced.
    private var securityUnlocked = false
    private val unlockLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == android.app.Activity.RESULT_OK) openSecurity()
    }

    /** simId → (ServicePin field, AdminPin field if the SIM is a merchant). */
    private val simPinFields = linkedMapOf<String, Pair<com.google.android.material.textfield.TextInputEditText, com.google.android.material.textfield.TextInputEditText?>>()

    /** Saved PIN shown masked (••••); the eye icon reveals it, after the screen lock if still locked. No helper text. */
    private fun maskPin(e: com.google.android.material.textfield.TextInputEditText, value: String?) {
        val til = e.parent?.parent as? com.google.android.material.textfield.TextInputLayout ?: return
        til.helperText = null; til.isHelperTextEnabled = false
        e.transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        if (value != null) e.setText(value)
        til.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_CUSTOM
        til.setEndIconDrawable(android.R.drawable.ic_menu_view)
        til.isEndIconVisible = !value.isNullOrEmpty() || securityUnlocked
        til.setEndIconOnClickListener {
            if (!securityUnlocked) { unlockSecurity(); return@setEndIconOnClickListener }
            val hidden = e.transformationMethod is android.text.method.PasswordTransformationMethod
            e.transformationMethod = if (hidden) null else android.text.method.PasswordTransformationMethod.getInstance()
            e.setSelection(e.text?.length ?: 0)
        }
        // keep the eye clickable while the field itself is locked
        til.isEnabled = true; e.isFocusable = securityUnlocked; e.isFocusableInTouchMode = securityUnlocked; e.isCursorVisible = securityUnlocked
    }

    private fun pinField(hint: String, set: Boolean): Pair<View, com.google.android.material.textfield.TextInputEditText> {
        val ctx = requireContext()
        val til = com.google.android.material.textfield.TextInputLayout(ctx, null, com.google.android.material.R.attr.textInputOutlinedStyle)
        til.hint = hint
        val e = com.google.android.material.textfield.TextInputEditText(til.context)
        e.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        e.textSize = 14f
        til.addView(e)
        return til to e
    }

    /** One ServicePin per SIM, plus an AdminPin for merchant SIMs. Adding a SIM adds its fields here. */
    private fun buildSimPins(prefs: SecurePrefs) {
        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            val db = (requireActivity().application as HageApplication).db
            val sims = db.simRouteDao().getAll().filter { it.enabled && com.wareejiye.system.data.Exchange.usable(it.network) }
            val box = binding.simPinsContainer
            box.removeAllViews(); simPinFields.clear()
            val globalRow = binding.inputMoneyPin.parent?.parent?.parent as? View
            globalRow?.visibility = if (sims.isEmpty()) View.VISIBLE else View.GONE
            binding.rowSecondPin.visibility = View.GONE
            val dp = resources.displayMetrics.density
            for (sim in sims) {
                val type = com.wareejiye.system.data.Wallets.typeOf(ctx, sim.id)
                val merchant = type == com.wareejiye.system.data.Wallets.MERCHANT
                box.addView(android.widget.TextView(ctx).apply {
                    text = "${sim.network} ${sim.sim_no} · ${com.wareejiye.system.data.Wallets.label(type)}"
                    textSize = 13f; setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, (10 * dp).toInt(), 0, (4 * dp).toInt())
                })
                val row = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
                val (sv, se) = pinField("ServicePin", prefs.simPin(sim.id).isNotBlank())
                maskPin(se, prefs.simPin(sim.id))
                row.addView(sv, android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (6 * dp).toInt() })
                var ae: com.google.android.material.textfield.TextInputEditText? = null
                if (merchant) {
                    val (av, e) = pinField("AdminPin", prefs.simAdminPin(sim.id).isNotBlank())
                    maskPin(e, prefs.simAdminPin(sim.id))
                    row.addView(av, android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (6 * dp).toInt() })
                    ae = e
                }
                box.addView(row)
                simPinFields[sim.id] = se to ae
            }
        }
    }

    private fun setupSecurity(prefs: SecurePrefs) {
        securityUnlocked = false
        buildSimPins(prefs)
        binding.inputPin.setText("")
        maskPin(binding.inputPin, null)
        maskPin(binding.inputMoneyPin, prefs.moneyPin)
        maskPin(binding.inputAdminPin, prefs.adminPin)
        binding.btnSaveSettings.text = "Unlock to change"
    }

    private fun unlockSecurity() {
        val km = requireContext().getSystemService(android.app.KeyguardManager::class.java)
        if (km == null || !km.isDeviceSecure) { openSecurity(); return }   // no screen lock on this phone
        @Suppress("DEPRECATION")
        km.createConfirmDeviceCredentialIntent("Unlock PINs", "Confirm it's you to change the PIN")
            ?.let { unlockLauncher.launch(it) } ?: openSecurity()
    }

    private fun openSecurity() {
        securityUnlocked = true
        (listOf(binding.inputPin, binding.inputMoneyPin, binding.inputAdminPin) + simPinFields.values.flatMap { listOfNotNull(it.first, it.second) }).forEach {
            it.isEnabled = true; maskPin(it, null)
        }
        binding.btnSaveSettings.text = "Save PINs"
    }

    override fun onResume() {
        super.onResume()
        // Shows whether Android actually has Hage's accessibility service connected.
        val ctx = requireContext()
        val running = com.wareejiye.system.ussd.UssdAccessibilityService.isRunning()
        val enabled = com.wareejiye.system.ussd.UssdAccessibilityService.isEnabled(ctx)
        val (label, fg, bg) = when {
            running -> Triple("On", com.wareejiye.system.R.color.status_success, com.wareejiye.system.R.color.status_success_bg)
            enabled -> Triple("Not running", com.wareejiye.system.R.color.status_pending, com.wareejiye.system.R.color.status_pending_bg)
            else -> Triple("Off", com.wareejiye.system.R.color.status_failed, com.wareejiye.system.R.color.status_failed_bg)
        }
        binding.textAccessibilityState.text = label
        binding.textAccessibilityState.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, fg))
        binding.textAccessibilityState.background.mutate().setTint(androidx.core.content.ContextCompat.getColor(ctx, bg))
    }

    // ------------------------------------------------------------------ tabs
    private val TABS = listOf("exchange" to "USSD steps", "security" to "Security", "sms" to "SMS")

    /** Groups the settings into tabs: each section (header + card) goes under one tab; only the chosen tab shows. */
    private fun buildTabs() {
        val ctx = requireContext(); val d = resources.displayMetrics.density
        val root = (binding.root as android.view.ViewGroup).getChildAt(0) as? android.widget.LinearLayout ?: return
        val sectionTab = mapOf("USSD automation" to "exchange", "Security pins" to "security", "Automatic customer SMS" to "sms",
            "SMS wake-up call" to "sms", "Cloud sync" to "none", "Exchange" to "exchange")
        // Split the Exchange card into its parts (Sending number · USSD steps · Minimum), each its own card.
        val exHeader = (0 until root.childCount).map { root.getChildAt(it) }.firstOrNull { (it as? android.widget.TextView)?.text == "Exchange" }
        if (exHeader != null) {
            val exBox = root.getChildAt(root.indexOfChild(exHeader) + 1) as android.view.ViewGroup
            val partTab = mapOf("Sending number" to "exchange", "USSD steps" to "exchange", "Minimum to receive" to "security")
            var at = root.indexOfChild(exBox)
            root.removeView(exBox); root.removeView(exHeader); at -= 2   // next insert goes where the header was
            val kids = (0 until exBox.childCount).map { exBox.getChildAt(it) }; exBox.removeAllViews()
            var card: android.widget.LinearLayout? = null
            for (v in kids) {
                val t = (v as? android.widget.TextView)?.text?.toString()
                if (t != null && t in partTab) {
                    root.addView(android.widget.TextView(ctx, null, 0, com.wareejiye.system.R.style.ProfileSection).apply { text = t; tag = "tab:" + partTab[t] }, ++at,
                        android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = (16 * d).toInt() })
                    card = android.widget.LinearLayout(ctx, null, 0, com.wareejiye.system.R.style.ProfileCard).apply {
                        orientation = android.widget.LinearLayout.VERTICAL; setPadding(paddingLeft, (12 * d).toInt(), paddingRight, (12 * d).toInt()); tag = "tab:" + partTab[t] }
                    if (t == "USSD steps") stepsCard = card
                    root.addView(card, ++at, android.widget.LinearLayout.LayoutParams(-1, -2).apply { leftMargin = (16 * d).toInt(); rightMargin = (16 * d).toInt() })
                    continue   // the section header replaces the bold title
                }
                card?.addView(v)
            }
        }
        // Tag every other child with the tab of the header above it.
        var cur = "exchange"
        for (i in 0 until root.childCount) {
            val v = root.getChildAt(i)
            val own = (v.tag as? String)?.takeIf { it.startsWith("tab:") }
            if (own != null) { cur = own.removePrefix("tab:"); continue }
            (v as? android.widget.TextView)?.text?.toString()?.let { sectionTab[it] }?.let { cur = it }
            v.tag = "tab:$cur"
        }
        // No automatic customer SMS — hide that whole section (header + card), both brands.
        run {
            val smsHeader = (0 until root.childCount).map { root.getChildAt(it) }.firstOrNull { (it as? android.widget.TextView)?.text == "Automatic customer SMS" }
            if (smsHeader != null) {
                root.getChildAt(root.indexOfChild(smsHeader) + 1)?.tag = "tab:none"
                smsHeader.tag = "tab:none"
            }
        }
        val primary = ctx.getColor(com.wareejiye.system.R.color.hage_primary); val muted = ctx.getColor(com.wareejiye.system.R.color.hage_muted)
        // All five tabs fit across the screen: fixed width, small titles.
        // Minimum to receive sits below the PINs in the Security tab.
        val minHeader = (0 until root.childCount).map { root.getChildAt(it) }.firstOrNull { (it as? android.widget.TextView)?.text == "Minimum to receive" }
        val secHeader = (0 until root.childCount).map { root.getChildAt(it) }.firstOrNull { (it as? android.widget.TextView)?.text == "Security pins" }
        // Admin can hide "Minimum to receive" for this business (portal → Edit business).
        if (minHeader != null && !ctx.getSharedPreferences("wareejiye_exchange", android.content.Context.MODE_PRIVATE).getBoolean("min_show", true)) {
            val minCard = root.getChildAt(root.indexOfChild(minHeader) + 1)
            minHeader.tag = "tab:none"; minCard.tag = "tab:none"
        }
        if (minHeader != null && secHeader != null) {
            val minCard = root.getChildAt(root.indexOfChild(minHeader) + 1)
            root.removeView(minCard); root.removeView(minHeader)
            val at = root.indexOfChild(secHeader) + 2
            root.addView(minHeader, at); root.addView(minCard, at + 1)
        }
        // USSD accessibility (and cloud sync) sit at the bottom of the Exchange tab.
        val autoHeader = (0 until root.childCount).map { root.getChildAt(it) }.firstOrNull { (it as? android.widget.TextView)?.text == "USSD automation" }
        if (autoHeader != null) {
            val i = root.indexOfChild(autoHeader); val card = root.getChildAt(i + 1)
            root.removeView(card); root.removeView(autoHeader)
            root.addView(autoHeader); root.addView(card)
        }
        val tabs = com.google.android.material.tabs.TabLayout(ctx).apply {
            tabMode = com.google.android.material.tabs.TabLayout.MODE_FIXED
            tabGravity = com.google.android.material.tabs.TabLayout.GRAVITY_FILL
            setBackgroundColor(ctx.getColor(com.wareejiye.system.R.color.hage_bg))
            setSelectedTabIndicatorColor(primary)
            TABS.forEach { (_, label) -> addTab(newTab().setCustomView(android.widget.TextView(ctx).apply {
                text = label; textSize = 11.5f; maxLines = 1; gravity = android.view.Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD); setTextColor(muted) })) }
            addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
                override fun onTabSelected(t: com.google.android.material.tabs.TabLayout.Tab) { (t.customView as? android.widget.TextView)?.setTextColor(primary) }
                override fun onTabUnselected(t: com.google.android.material.tabs.TabLayout.Tab) { (t.customView as? android.widget.TextView)?.setTextColor(muted) }
                override fun onTabReselected(t: com.google.android.material.tabs.TabLayout.Tab) {}
            })
        }
        root.addView(tabs, 0, android.widget.LinearLayout.LayoutParams(-1, -2))
        val sp = ctx.getSharedPreferences("wareejiye_ui", android.content.Context.MODE_PRIVATE)
        fun show(key: String) {
            sp.edit().putString("settings_tab", key).apply()
            var firstHeader = true
            for (i in 1 until root.childCount) {
                val v = root.getChildAt(i)
                val on = v.tag == "tab:$key"
                v.visibility = if (on) View.VISIBLE else View.GONE
                // The first section title of a tab repeats the tab name when the tab has one section: keep it small but visible.
                if (on && v is android.widget.TextView && firstHeader) { firstHeader = false }
            }
        }
        styleButtons(root)
        setupUssdLock(root)
        val start = sp.getString("settings_tab", "exchange")!!.let { k -> TABS.indexOfFirst { it.first == k }.coerceAtLeast(0) }
        tabs.getTabAt(start)?.select(); (tabs.getTabAt(start)?.customView as? android.widget.TextView)?.setTextColor(primary)
        show(TABS[start].first)
        tabs.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: com.google.android.material.tabs.TabLayout.Tab) = show(TABS[t.position].first)
            override fun onTabUnselected(t: com.google.android.material.tabs.TabLayout.Tab) {}
            override fun onTabReselected(t: com.google.android.material.tabs.TabLayout.Tab) {}
        })
    }

    /** Main action buttons: full width, same height, rounded, text centred with its icon. */
    private fun styleButtons(v: View) {
        val d = resources.displayMetrics.density
        if (v is com.google.android.material.button.MaterialButton) {
            val small = v.text?.toString()?.startsWith("+") == true || v.tag == "lock"
            if (!small) {
                v.cornerRadius = (12 * d).toInt(); v.isAllCaps = false; v.textSize = 14f
                v.iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START
                v.minHeight = (48 * d).toInt(); v.insetTop = 0; v.insetBottom = 0
                val lp = v.layoutParams as? android.widget.LinearLayout.LayoutParams
                val horizontal = (v.parent as? android.widget.LinearLayout)?.orientation == android.widget.LinearLayout.HORIZONTAL
                if (lp != null) {
                    if (horizontal) { lp.width = 0; lp.weight = 1f } else lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
                    lp.height = (48 * d).toInt(); lp.topMargin = (10 * d).toInt(); lp.bottomMargin = 0
                    v.layoutParams = lp
                }
            }
            return
        }
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) styleButtons(v.getChildAt(i))
    }

    // USSD steps are locked so they can't be changed or deleted by mistake; unlocking needs the phone's screen lock.
    private var stepsCard: android.view.View? = null
    private val ussdLocked = true
    private var ussdLockBtn: com.google.android.material.button.MaterialButton? = null
    private var ussdCards: List<android.view.ViewGroup> = emptyList()
    private val ussdUnlockLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { res ->
        applyUssdLock()
    }

    private fun setupUssdLock(root: android.widget.LinearLayout) {
        val ctx = requireContext(); val d = resources.displayMetrics.density
        ussdCards = (0 until root.childCount).map { root.getChildAt(it) }.filter { it === stepsCard }
            .map { it as android.view.ViewGroup }
        val card = ussdCards.firstOrNull() ?: return
        // Steps are set in the portal and downloaded at sync: shown read-only, Merchant / Normal number to view.
        card.addView(android.widget.TextView(ctx).apply {
            text = "Set in the ${com.wareejiye.system.Brand.name} portal"; textSize = 12f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ctx.getColor(com.wareejiye.system.R.color.hage_primary))
            setCompoundDrawablesRelativeWithIntrinsicBounds(android.R.drawable.ic_lock_lock, 0, 0, 0); compoundDrawablePadding = (6 * d).toInt()
            compoundDrawablesRelative[0]?.setTint(ctx.getColor(com.wareejiye.system.R.color.hage_primary))
            gravity = android.view.Gravity.CENTER_VERTICAL
        }, 0, android.widget.LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = (6 * d).toInt() })
        // Step rows are rebuilt when switching Merchant / Normal number: keep them locked.
        ussdCards.forEach { c -> c.viewTreeObserver.addOnGlobalLayoutListener { if (_binding != null) applyUssdLock(quiet = true) } }
        applyUssdLock()
    }

    private fun applyUssdLock(quiet: Boolean = false) {
        val locked = ussdLocked
        fun walk(v: View) {
            when {
                v.tag == "lock" -> {}
                v is android.widget.EditText -> if (v.isEnabled == locked) v.isEnabled = !locked
                v is android.widget.ImageButton -> { val vis = if (locked) View.GONE else View.VISIBLE; if (v.visibility != vis) v.visibility = vis }
                v is com.google.android.material.button.MaterialButton -> {
                    val t = v.text?.toString().orEmpty()
                    if (t.startsWith("+") || t.startsWith("Save")) { val vis = if (locked) View.GONE else View.VISIBLE; if (v.visibility != vis) v.visibility = vis }
                }
                v is android.view.ViewGroup -> for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        ussdCards.forEach { walk(it) }
        // Admin can hide the step details: then only the Merchant / Normal number choice shows.
        val show = requireContext().getSharedPreferences("wareejiye_exchange", android.content.Context.MODE_PRIVATE).getBoolean("ussd_steps_show", true)
        (stepsCard as? android.view.ViewGroup)?.let { c ->
            for (i in 0 until c.childCount) { val v = c.getChildAt(i)
                if (v is android.widget.RadioGroup && v.childCount > 0 && v.tag != "net") { if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE }
                else if (!show) v.visibility = View.GONE
            }
        }
        if (quiet) return
        ussdLockBtn?.apply {
            val ctx = context
            text = if (locked) "Locked — tap to edit" else "Editing — tap to lock"
            setIconResource(if (locked) android.R.drawable.ic_lock_lock else android.R.drawable.ic_menu_edit)
            val c = ctx.getColor(if (locked) com.wareejiye.system.R.color.hage_primary else com.wareejiye.system.R.color.status_failed)
            setTextColor(c); iconTint = android.content.res.ColorStateList.valueOf(c); strokeColor = android.content.res.ColorStateList.valueOf(c)
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
