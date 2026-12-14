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
            if (a.isNotEmpty()) prefs.adminPin = a
            if (r.isNotEmpty()) prefs.pin = r                 // empty = keep the saved PIN
            if (m.isNotEmpty()) prefs.moneyPin = m
            prefs.useAccessibilityUssdPin = true
            UssdPinBridge.applyRuntimeUssdTimings(prefs)
            Toast.makeText(requireContext(), if (r.isEmpty() && m.isEmpty() && a.isEmpty()) "No change" else "PIN saved", Toast.LENGTH_SHORT).show()
            setupSecurity(prefs)   // lock again
        }

        binding.btnAccessibility.setOnClickListener {
            AccessibilityPermissionHelper.openAccessibilitySettings(requireContext())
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
            val sims = db.simRouteDao().getAll().filter { it.enabled }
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
            }, android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()))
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
        box.addView(android.widget.TextView(ctx).apply {
            textSize = 12f; setTextColor(muted)
            text = "A customer sends Dollar (898) → the app sends Shilling cash (222) back to the same number at your rate, then marks the order Transferred."
        })

        fun title(t: String) = android.widget.TextView(ctx).apply {
            text = t; textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, dp(14), 0, dp(4))
            setTextColor(ctx.getColor(com.wareejiye.system.R.color.hage_on_surface))
        }
        fun note(t: String) = android.widget.TextView(ctx).apply { textSize = 12f; setTextColor(muted); text = t }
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

        // 1) Numbers: receiving and sending — the same SIM or two SIMs, each a normal number or a merchant.
        box.addView(title("Numbers"))
        box.addView(note("Receiving number gets the customers' money (refunds go from it). Sending number pays the exchange. Use the same SIM for both, or two."))
        val recvSim = picker("Receiving SIM"); val recvType = picker("Type")
        val sendSim = picker("Sending SIM"); val sendType = picker("Type")
        fun row(vararg v: View) = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.HORIZONTAL; v.forEach { addView(it) } }
        box.addView(row(recvSim, recvType)); box.addView(row(sendSim, sendType))
        fun ac(t: com.google.android.material.textfield.TextInputLayout) = t.editText as android.widget.AutoCompleteTextView
        listOf(recvType to W.receiveType(ctx), sendType to W.sendType(ctx)).forEach { (t, v) ->
            ac(t).setAdapter(android.widget.ArrayAdapter(ctx, android.R.layout.simple_list_item_1, typeLabels))
            ac(t).setText(W.label(v), false)
        }
        var sims: List<com.wareejiye.system.data.SimRouteEntity> = emptyList()
        viewLifecycleOwner.lifecycleScope.launch {
            val db = (requireActivity().application as HageApplication).db
            sims = db.simRouteDao().getAll().filter { it.enabled }
            val labels = sims.map { it.sim_no + " · " + it.network }
            listOf(recvSim to W.receiveRoute(ctx, db), sendSim to W.sendRoute(ctx, db)).forEach { (t, r) ->
                ac(t).setAdapter(android.widget.ArrayAdapter(ctx, android.R.layout.simple_list_item_1, labels))
                sims.indexOfFirst { it.id == r?.id }.takeIf { it >= 0 }?.let { ac(t).setText(labels[it], false) }
            }
            if (sims.isEmpty()) recvSim.helperText = "Add a SIM in SIMs first"
        }
        box.addView(com.google.android.material.button.MaterialButton(ctx).apply {
            text = "Save numbers"; isAllCaps = false
            setOnClickListener {
                fun simId(t: com.google.android.material.textfield.TextInputLayout) =
                    sims.firstOrNull { (it.sim_no + " · " + it.network) == ac(t).text.toString() }?.id.orEmpty()
                fun type(t: com.google.android.material.textfield.TextInputLayout) = types[typeLabels.indexOf(ac(t).text.toString()).coerceAtLeast(0)]
                W.save(ctx, simId(recvSim), type(recvType), simId(sendSim), type(sendType))
                binding.rowSecondPin.visibility = if (W.twoNumbers(ctx)) View.VISIBLE else View.GONE
                Toast.makeText(ctx, if (W.twoNumbers(ctx)) "Saved — two numbers. Set the receiving number's PIN under Money PIN if it is different"
                    else "Saved — one number receives and sends", Toast.LENGTH_LONG).show()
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
                    setOnClickListener { rows.removeView(row); relabel() }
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
        var editing = W.NUMBER
        fun t(f: com.google.android.material.textfield.TextInputLayout) = f.editText?.text?.toString().orEmpty()
        fun show(type: String) {
            editing = type
            slshSteps.set(ex.steps(ctx, "SLSH", type)); usdSteps.set(ex.steps(ctx, "USD", type))
            balSlsh.set(ex.balanceSteps(ctx, "SLSH", type)); balUsd.set(ex.balanceSteps(ctx, "USD", type))
        }
        tabBtns[0].isChecked = true; show(W.NUMBER)
        tabs.setOnCheckedChangeListener { _, id -> show(types[tabBtns.indexOfFirst { it.id == id }.coerceAtLeast(0)]) }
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
                ex.saveSteps(ctx, "SLSH", editing, s); ex.saveSteps(ctx, "USD", editing, u)
                if (listOf(balSlsh.values(), balUsd.values()).any { it.isNotEmpty() && !it[0].startsWith("*") }) {
                    Toast.makeText(ctx, "Balance step 1 must be a USSD code starting with *", Toast.LENGTH_LONG).show(); return@setOnClickListener
                }
                ex.saveBalanceSteps(ctx, "SLSH", editing, balSlsh.values()); ex.saveBalanceSteps(ctx, "USD", editing, balUsd.values())
                Toast.makeText(ctx, "${W.label(editing)} USSD steps saved", Toast.LENGTH_SHORT).show()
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
                text = "Reminder SMS text"; isAllCaps = false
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
        com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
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

    private fun setupSecurity(prefs: SecurePrefs) {
        securityUnlocked = false
        binding.rowSecondPin.visibility = if (com.wareejiye.system.data.Wallets.twoNumbers(requireContext())) View.VISIBLE else View.GONE
        listOf(binding.inputPin to prefs.hasResellerPin, binding.inputMoneyPin to prefs.moneyPin.isNotBlank(), binding.inputAdminPin to prefs.adminPin.isNotBlank()).forEach { (e, set) ->
            e.setText(""); e.isEnabled = false
            (e.parent?.parent as? com.google.android.material.textfield.TextInputLayout)?.helperText = if (set) "Saved ••••" else "Not set"
        }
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
        listOf(binding.inputPin, binding.inputMoneyPin, binding.inputAdminPin).forEach {
            it.isEnabled = true
            (it.parent?.parent as? com.google.android.material.textfield.TextInputLayout)?.helperText = "Type new PIN, or leave empty to keep"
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

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
