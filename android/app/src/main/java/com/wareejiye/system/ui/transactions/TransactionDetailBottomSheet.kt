package com.wareejiye.system.ui.transactions

import com.wareejiye.system.data.isExchange
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.HOLD_AUTO_SEND_OFF
import com.wareejiye.system.data.HOLD_KEPT_BALANCE
import com.wareejiye.system.data.HOLD_TOPUP
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.data.needsAssignment
import com.wareejiye.system.databinding.BottomSheetTransactionBinding
import com.wareejiye.system.ui.StatusColors
import com.wareejiye.system.ui.copyToClipboard
import com.wareejiye.system.ui.formatMoney
import com.wareejiye.system.ui.formatTime
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.time.LocalDateTime
import java.time.ZoneId

class TransactionDetailBottomSheet : BottomSheetDialogFragment() {
    private var aboveRange = false
    private var _binding: BottomSheetTransactionBinding? = null
    private val binding get() = _binding!!
    private lateinit var repo: HageRepository
    private var txId: String = ""
    private var panelMode = PanelMode.NONE

    enum class PanelMode { NONE, ACTIVITY, AUDIT }

    override fun onCreateView(inflater: LayoutInflater, container: android.view.ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = BottomSheetTransactionBinding.inflate(inflater, container, false)
        return binding.root
    }

    /** Package dropdown: names whose price equals the amount paid come first, marked with ✓. */
    /** Package label → price entry id, for the unassigned-order dropdown. */
    private var packageIds: Map<String, String> = emptyMap()
    /**
     * Bundle used when no category is chosen: only one category has a bundle for the amount (e.g. Casri 0.12 / 0.25),
     * or the amount is below every bundle (→ the category of the cheapest one; the order then waits for a top-up).
     * Null when several categories fit (0.5, 1): then the operator must choose.
     */
    private var autoPriceId: String? = null
    private val CASRI = "134"
    private val DHAMAYS = "137"

    private fun loadPackageChoices(paid: Double) {
        lifecycleScope.launch {
            // Category (Casri *134#, Unlimited *137# …); the amount paid picks the bundle inside it.
            val everything = repo.allPrices()
            val prices = everything.filter { it.enabled }
            val C = com.wareejiye.system.data.Categories
            // Every category with an enabled package: the one chosen is the customer's preferred category.
            val cats = C.active(requireContext(), everything)
            packageIds = cats.entries.mapNotNull { (code, name) ->
                val b = C.bundleFor(prices, code, paid) ?: C.cheapest(prices, code, paid)
                    ?: prices.filter { C.codeOf(it) == code }.minByOrNull { it.amount }
                    ?: everything.filter { C.codeOf(it) == code }.minByOrNull { it.amount }
                    ?: return@mapNotNull null
                C.label(code, name) to b.id   // category name only
            }.toMap()
            val fits = cats.keys.mapNotNull { code -> C.bundleFor(prices, code, paid) }
            val sameCurrency = prices.filter { (it.amount >= 100) == (paid >= 100) }
            // Only Casri (*134*): amounts in the 0.12 / 0.25 range (only Casri has them) or below the cheapest bundle.
            autoPriceId = when {
                fits.size == 1 -> fits.first()
                fits.isEmpty() && sameCurrency.isNotEmpty() && paid < sameCurrency.minOf { if (it.min_amount > 0) it.min_amount else it.amount } ->
                    sameCurrency.minByOrNull { it.amount }
                else -> null
            }?.takeIf { C.codeOf(it) == CASRI }?.id
            binding.inputService.apply { keyListener = null; isCursorVisible = false; setOnClickListener { showDropDown() } }
            binding.inputService.setAdapter(
                android.widget.ArrayAdapter(requireContext(), android.R.layout.simple_list_item_1, packageIds.keys.toList())
            )
            binding.layoutService.hint = "Package category"
            binding.layoutService.helperText = null
        }
    }

    /** Open fully so the whole form fits on screen without dragging it up. */
    override fun onStart() {
        super.onStart()
        (dialog as? com.google.android.material.bottomsheet.BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        txId = requireArguments().getString(ARG_ID).orEmpty()
        repo = HageRepository((requireActivity().application as HageApplication).db)

        binding.btnActivity.setOnClickListener {
            panelMode = if (panelMode == PanelMode.ACTIVITY) PanelMode.NONE else PanelMode.ACTIVITY
            load()
        }
        binding.btnAudit.setOnClickListener {
            panelMode = if (panelMode == PanelMode.AUDIT) PanelMode.NONE else PanelMode.AUDIT
            load()
        }
        binding.btnResolve.setOnClickListener {
            if (aboveRange) { lifecycleScope.launch { repo.waitForTopupAboveRange(txId); load() }; return@setOnClickListener }
            val recharge = binding.inputRecharge.text?.toString().orEmpty()
            val label = binding.inputService.text?.toString().orEmpty()
            if (recharge.count { it.isDigit() } < 7) {
                binding.layoutRecharge.error = "Enter the receiver number"
                return@setOnClickListener
            }
            binding.layoutRecharge.error = null
            // No category chosen: the amount itself picks it when only one category fits (Casri 0.12 / 0.25).
            val auto = packageIds[label] == null && label.isBlank() && autoPriceId != null
            val priceId = packageIds[label] ?: autoPriceId.takeIf { label.isBlank() }
            // Never validate against "no package": that made the order Invalid ("does not match any  package price").
            if (priceId == null && label.isBlank()) {
                binding.layoutService.error = if (packageIds.isEmpty()) "No package is switched on — turn one on in Packages" else "Several categories fit this amount — choose the package category"
                binding.inputService.showDropDown()
                return@setOnClickListener
            }
            binding.layoutService.error = null
            lifecycleScope.launch {
                if (priceId != null) repo.assignPackage(txId, recharge, priceId, if (auto) DHAMAYS else null) else repo.assignCustomer(txId, recharge, label)
                val after = repo.transaction(txId)
                // Valid and about to be sent: close at once so the lock screen shows while the bundle is dialled.
                if (after != null && after.status == "Pending" && after.hold_reason == null) {
                    android.widget.Toast.makeText(requireContext().applicationContext, "Assigned — sending ${after.service}…", android.widget.Toast.LENGTH_SHORT).show()
                    dismissAllowingStateLoss()
                } else load()   // invalid / waiting for top-up / auto send off: stay open to show why
            }
        }
        binding.btnResend.setOnClickListener {
            lifecycleScope.launch {
                val tx = repo.transaction(txId) ?: return@launch
                when {
                    aboveRange -> {
                        val err = repo.sendAboveRange(txId, null)
                        if (err != null) android.widget.Toast.makeText(requireContext(), err, android.widget.Toast.LENGTH_LONG).show()
                        load(); if (err == null) closeWhenDone()
                    }
                    tx.status == "Pending" && (tx.hold_reason == HOLD_TOPUP || tx.hold_reason == HOLD_KEPT_BALANCE) ->
                        askReference { ref -> lifecycleScope.launch { repo.sendNowFromBalance(txId, ref); load(); closeWhenDone() } }
                    tx.status == "Pending" -> { repo.sendNow(txId); load(); closeWhenDone() }
                    tx.status == "Scheduled" -> { repo.sendScheduledNow(txId); load(); closeWhenDone() }
                    else -> { repo.resend(txId); load(); closeWhenDone() }
                }
            }
        }
        binding.btnSchedule.setOnClickListener { pickScheduleTime() }
        binding.btnCloseSheet.setOnClickListener { dismiss() }
        binding.btnCancel.setOnClickListener { askCancel() }
        load()
    }

    /** After sending: close this popup as soon as the order is Successful (refresh it if it fails). */
    private fun closeWhenDone() {
        lifecycleScope.launch {
            repeat(120) {
                kotlinx.coroutines.delay(1000)
                val t = repo.transaction(txId) ?: return@launch
                when (t.status) {
                    "Successful" -> { if (isAdded) dismissAllowingStateLoss(); return@launch }
                    "Unsuccessful", "Invalid", "Cancelled" -> { if (isAdded) load(); return@launch }
                }
            }
        }
    }

    /** Cancel: when the bundle was not sent, the sender's money is refunded or kept in their wallet. */
    private fun askCancel() {
        lifecycleScope.launch {
            val tx = repo.transaction(txId) ?: return@launch
            // Exchange order not paid out: refund it, keep it in the customer's balance, or just cancel.
            if (tx.isExchange() && tx.status in listOf("Pending", "Unsuccessful") && tx.price > 0) {
                val money = com.wareejiye.system.data.Exchange.money(tx.price, tx.currency)
                val warn = if (tx.status == "Unsuccessful") "\n\nCheck the ZAAD statement first: if the payout actually went through, don't refund." else ""
                val ctx = requireContext()
                showButtonChoices(
                    "Cancel order — $money not paid out",
                    "Choose what happens to the money.$warn",
                    listOf(
                        Triple("Refund $money to ${tx.sender}", android.graphics.Color.parseColor("#F59E0B"), R.drawable.ic_refresh),
                        Triple("Keep $money in the customer's balance", androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_primary), R.drawable.ic_save),
                        Triple("Cancel only (no money back)", androidx.core.content.ContextCompat.getColor(ctx, R.color.status_failed), R.drawable.ic_close))
                ) { which ->
                    lifecycleScope.launch {
                        repo.cancelExchange(txId, listOf("refund", "keep", "cancel")[which]); load()
                        android.widget.Toast.makeText(ctx, when (which) {
                            0 -> "Refund queued — sent from the receiving number"
                            1 -> "$money kept — paid with ${tx.sender}'s next payment"
                            else -> "Order cancelled" }, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
                return@launch
            }
            val notSent = tx.status in listOf("Pending", "Invalid", "Unsuccessful") && tx.currency == "SLSH" && tx.price > 0
            if (!notSent) {
                com.wareejiye.system.ui.SoDialog(requireContext())
                    .setTitle("Cancel order?").setNegativeButton("Back", null)
                    .setPositiveButton("Cancel order") { _, _ -> lifecycleScope.launch { repo.cancel(txId); load() } }.show()
                return@launch
            }
            val recharge = binding.inputRecharge.text?.toString().orEmpty()
            val amt = "SLSH " + "%,.0f".format(tx.price)
            com.wareejiye.system.ui.SoDialog(requireContext())
                .setTitle("Cancel order")
                .setMessage("$amt from ${tx.sender} was not used. The sender is saved as a customer.\n\nRefund the money now, or keep it in their wallet?")
                .setNeutralButton("Back", null)
                .setNegativeButton("Keep in wallet") { _, _ ->
                    lifecycleScope.launch { repo.cancelKeepMoney(txId, recharge); load()
                        android.widget.Toast.makeText(requireContext(), "$amt kept in ${tx.sender}'s wallet", android.widget.Toast.LENGTH_SHORT).show() }
                }
                .setPositiveButton("Refund now") { _, _ ->
                    lifecycleScope.launch {
                        val total = repo.cancelKeepMoney(txId, recharge)
                        val app = requireContext().applicationContext
                        val r = com.wareejiye.system.moduleB.WalletRefund.refund(app, com.wareejiye.system.HageApplication.instance.db, tx.sender)
                        load()
                        android.widget.Toast.makeText(app, if (r.ok) "Refunded SLSH " + "%,.0f".format(total) else "Refund failed: ${r.message} — money kept in wallet",
                            android.widget.Toast.LENGTH_LONG).show()
                    }
                }.show()
        }
    }

    private fun load() {
        lifecycleScope.launch {
            val tx = repo.transaction(txId) ?: return@launch
            val ctx = requireContext()
            binding.textTitle.text = tx.service.takeUnless { it.isBlank() || it == "Unknown" } ?: "Unassigned order"
            binding.textStatus.text = tx.status
            StatusColors.applyChip(binding.textStatus, tx.status)

            val rows = binding.detailRows
            rows.removeAllViews()
            // Big amount as paid, with the time underneath.
            val allPkgs = repo.allPrices()
            val extraPaid = com.wareejiye.system.data.Profit.extraPaid(tx, allPkgs)
            val bundlePrice = com.wareejiye.system.data.Profit.bundlePrice(tx, allPkgs)
            val earlier = repo.combinedPaid()[tx.id.take(8)] ?: 0.0
            rows.addView(TextView(ctx).apply {
                text = if (tx.currency == "SLSH" && earlier > 0) "SLSH " + "%,.0f".format(tx.price + earlier) + "  (" + "%,.0f".format(earlier) + " + " + "%,.0f".format(tx.price) + ")"
                    else if (tx.currency == "SLSH" && extraPaid > 0) "SLSH " + "%,.0f".format(bundlePrice)
                    else if (tx.currency == "SLSH") "SLSH " + "%,.0f".format(tx.price) else formatMoney(tx.price)
                textSize = 22f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_on_surface))
            })
            // "Extra refunded by ZAAD on … (Tix …)" when the wallet was refunded after this order.
            val refundNote = Regex(""""message":"(Extra refunded[^"]*)"""").find(tx.activity_json)?.groupValues?.get(1)
            if (extraPaid > 0) rows.addView(TextView(ctx).apply {
                text = "+ SLSH " + "%,.0f".format(extraPaid) + " extra  " +
                    (refundNote?.replace("Extra refunded", "—  refunded")?.let { it } ?: "→  customer wallet")
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(androidx.core.content.ContextCompat.getColor(ctx, if (refundNote != null) R.color.status_success else R.color.hage_primary))
            })
            rows.addView(TextView(ctx).apply {
                text = formatTime(tx.created_at) + (tx.channel.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
                textSize = 13f
                setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_muted))
            })
            // Why it is waiting / failed — shown first, highlighted.
            tx.failure_reason?.takeIf { it.isNotBlank() }?.let { reason ->
                rows.addView(TextView(ctx).apply {
                    text = reason
                    textSize = 13f
                    val pad = (10 * resources.displayMetrics.density).toInt()
                    setPadding(pad, pad, pad, pad)
                    setTextColor(androidx.core.content.ContextCompat.getColor(ctx, StatusColors.textRes(tx.status)))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = pad.toFloat()
                        setColor(androidx.core.content.ContextCompat.getColor(ctx, StatusColors.bgRes(tx.status)))
                    }
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                        .apply { topMargin = pad }
                })
            }

            if (tx.service == com.wareejiye.system.data.SERVICE_EXCHANGE) {
                // Exchange: money in from the sender → paid back to the same number at the saved rate.
                val ex = com.wareejiye.system.data.Exchange
                addSection(rows, "Exchange")
                addRow2(rows, "Sender", tx.sender, "Received", ex.money(tx.price, tx.currency), copy1 = true)
                val tix = tx.sms_fingerprint?.takeIf { it.startsWith("txn:") }?.removePrefix("txn:")
                if (!tix.isNullOrBlank()) addRow2(rows, "Received Tix", tix, "Received at", formatTime(tx.created_at), copy1 = true)
                else addRow(rows, "Received at", formatTime(tx.created_at))
                if (tx.exchange_rate > 0) {
                    addRow2(rows, "Rate", "1 $ = " + "%,.0f".format(tx.exchange_rate) + " SLSH",
                        "Pays back", ex.money(tx.payout_amount, tx.payout_currency) + " → " + tx.recharge.ifBlank { tx.sender })
                } else addRow(rows, "Rate", "No rate for this amount")
                if (tx.payout_ref.isNotBlank()) addRow(rows, "Payout Tix", tx.payout_ref, copyable = true)
                tx.process_time?.let { addRow(rows, if (tx.status == "Refunded") "Refunded at" else "Transferred at", formatTime(it)) }
                if (tx.merchant_confirmed) {
                    val d = resources.displayMetrics.density
                    val badge = android.widget.TextView(ctx).apply {
                        text = "\u2713 Confirmed by merchant online"
                        setTextColor(android.graphics.Color.WHITE)
                        textSize = 12.5f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setPadding((12 * d).toInt(), (7 * d).toInt(), (12 * d).toInt(), (7 * d).toInt())
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = 10 * d
                            setColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.status_success))
                        }
                    }
                    badge.layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (9 * d).toInt() }
                    rows.addView(badge)
                }
                // Kept below the minimum / no rate / failed before sending: send the customer's money back.
                val canRefund = tx.status in listOf("Pending", "Unsuccessful") && tx.hold_reason != com.wareejiye.system.data.HOLD_REFUND && tx.price > 0
                if (canRefund) rows.addView(actionButton(
                    "Refund ${ex.money(tx.price, tx.currency)} to ${tx.sender}",
                    android.graphics.Color.parseColor("#F59E0B"), R.drawable.ic_refresh) {
                    val warn = if (tx.status == "Unsuccessful") "\n\nCheck the ZAAD statement first: if the payout already went out, do not refund." else ""
                    com.wareejiye.system.ui.SoDialog(ctx)
                        .setTitle("Refund?")
                        .setMessage("Sends ${ex.money(tx.price, tx.currency)} back to ${tx.sender} from the receiving number.$warn")
                        .setNegativeButton("Back", null)
                        .setPositiveButton("Refund") { _, _ ->
                            lifecycleScope.launch {
                                repo.transaction(txId)?.let { t ->
                                    com.wareejiye.system.HageApplication.instance.db.transactionDao().upsert(
                                        t.copy(status = "Pending", hold_reason = com.wareejiye.system.data.HOLD_REFUND, failure_reason = "Refund requested"))
                                }
                                load()
                                android.widget.Toast.makeText(ctx, "Refund queued — sends in a few seconds", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }.show()
                }, actionLp())
                // Customer paid us from a merchant account (the sender number has no ZAAD account), or the
                // payout number needs correcting: set the right number / pay as a merchant. Remembered next time.
                if (tx.status in listOf("Pending", "Unsuccessful") && tx.hold_reason != com.wareejiye.system.data.HOLD_REFUND) {
                    rows.addView(actionButton("Fix payout number / pay as merchant",
                        androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_primary), R.drawable.ic_form_order) {
                        showPayoutFix(tx)
                    }, actionLp())
                    // Operator paid this order by hand (worked manually): settle it without sending any money.
                    rows.addView(actionButton("Mark as already sent (manual)",
                        androidx.core.content.ContextCompat.getColor(ctx, R.color.status_success), R.drawable.ic_save) {
                        com.wareejiye.system.ui.SoDialog(ctx)
                            .setTitle("Already sent by hand?")
                            .setMessage("Marks this order as paid outside the system. No money is sent. Use this only if you already paid ${tx.sender} manually.")
                            .setNegativeButton("Back", null)
                            .setPositiveButton("Mark as sent") { _, _ ->
                                lifecycleScope.launch {
                                    repo.markSentManually(txId); load()
                                    android.widget.Toast.makeText(ctx, "Settled manually — no money sent", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }.show()
                    }, actionLp())
                }
            } else {
                addSection(rows, "Customer")
                addRow(rows, "Sender", tx.sender, copyable = true)
                addRow(rows, "Receiver", tx.recharge, copyable = true)

                addSection(rows, "Bundle & money")
                addRow(rows, "Price", com.wareejiye.system.data.Profit.priceLabel(ctx, tx))
                val extra = com.wareejiye.system.data.Profit.extraPaid(tx, repo.allPrices())
                if (extra > 0) {
                    addRow(rows, "Bundle price", "SLSH " + "%,.0f".format(bundlePrice))
                    addRow(rows, "Extra paid", "SLSH " + "%,.0f".format(extra) +
                        if (tx.activity_json.contains("Extra refunded")) " — refunded" else " → customer wallet")
                    addRow(rows, "Customer paid", "SLSH " + "%,.0f".format(tx.price))
                    val earlier = bundlePrice + extra - tx.price
                    if (earlier > 0) addRow(rows, "Earlier top-ups combined", "SLSH " + "%,.0f".format(earlier))
                }
                addRow(rows, "Data", formatMoney(tx.data))
                addRow(rows, "Profit", com.wareejiye.system.data.Profit.usdSigned(com.wareejiye.system.data.Profit.orderProfit(ctx, tx)))
            }

            addSection(rows, "Processing")
            addRow(rows, "SIM", tx.sim_no.ifBlank { tx.provider })

            val assign = tx.needsAssignment()
            // Paid above every bundle range (existing customer): Send now · Schedule · Wait for top-up · Cancel — no fields.
            val above = tx.status == "Pending" && tx.hold_reason == HOLD_KEPT_BALANCE && tx.service == "Unknown"
            aboveRange = above
            val manualSend = tx.status == "Pending" && tx.service != "Unknown" &&
                (tx.hold_reason == HOLD_AUTO_SEND_OFF || tx.hold_reason == HOLD_KEPT_BALANCE ||
                    tx.hold_reason == com.wareejiye.system.data.HOLD_REPORT_REVIEW)   // report-only: approve before it pays
            val scheduled = tx.status == "Scheduled"
            // Unsuccessful: Resend · Reschedule · Cancel.  Scheduled: Send now · Reschedule · Cancel.
            val waiting = tx.status == "Pending"   // any order not yet dialled (no SIM, waiting for top-up, queued) can be cancelled
            binding.layoutManage.isVisible = assign || manualSend || scheduled || waiting || tx.status == "Unsuccessful"
            binding.layoutRecharge.isVisible = assign
            binding.layoutService.isVisible = assign
            binding.btnResolve.isVisible = assign || above
            binding.btnResolve.text = if (above) "Wait for top-up" else "Assign & validate"
            if (assign && binding.inputRecharge.text.isNullOrEmpty()) {
                binding.inputRecharge.setText(tx.recharge)
                binding.inputService.setText("", false)
            }
            if (assign) loadPackageChoices(tx.price)
            binding.btnResend.isVisible = tx.status == "Unsuccessful" || manualSend || scheduled || above
            binding.btnResend.text = if (manualSend || scheduled || above) "Send now" else "Resend"
            binding.btnSchedule.isVisible = tx.status == "Unsuccessful" || scheduled || above
            binding.btnSchedule.text = if (above) "Schedule" else "Reschedule"
            binding.btnCancel.isVisible = assign || manualSend || scheduled || waiting || tx.status == "Unsuccessful"

            when (panelMode) {
                PanelMode.ACTIVITY -> {
                    binding.textPanel.isVisible = true
                    binding.textPanel.text = readActivity(tx.activity_json)
                }
                PanelMode.AUDIT -> {
                    binding.textPanel.isVisible = true
                    binding.textPanel.text = repo.formatAuditLog(tx.audit_json)
                }
                PanelMode.NONE -> binding.textPanel.isVisible = false
            }
        }
    }

    private fun pickScheduleTime() {
        val now = LocalDateTime.now()
        DatePickerDialog(requireContext(), { _, y, m, d ->
            TimePickerDialog(requireContext(), { _, h, min ->
                val at = LocalDateTime.of(y, m + 1, d, h, min).atZone(ZoneId.systemDefault()).toInstant()
                lifecycleScope.launch {
                    if (aboveRange) repo.sendAboveRange(txId, at)?.let { android.widget.Toast.makeText(requireContext(), it, android.widget.Toast.LENGTH_LONG).show() }
                    else repo.schedule(txId, at)
                    load()
                }
            }, now.hour, now.minute, true).show()
        }, now.year, now.monthValue - 1, now.dayOfMonth).show()
    }

    /** Small grey section header inside the detail list. */
    private fun addSection(parent: LinearLayout, title: String) {
        parent.addView(TextView(requireContext()).apply {
            text = title.uppercase()
            textSize = 11f
            letterSpacing = 0.08f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.hage_muted))
            setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, (2 * resources.displayMetrics.density).toInt())
        })
    }

    private fun addRow(parent: LinearLayout, label: String, value: String, copyable: Boolean = false) {
        val row = layoutInflater.inflate(R.layout.item_detail_row, parent, false)
        row.findViewById<TextView>(R.id.textLabel).text = label
        val valueView = row.findViewById<TextView>(R.id.textValue)
        valueView.text = value.ifBlank { "—" }
        val copyBtn = row.findViewById<View>(R.id.btnCopy)
        if (copyable) {
            copyBtn.isVisible = true
            copyBtn.setOnClickListener { copyToClipboard(requireContext(), label, value) }
        } else {
            copyBtn.isVisible = false
        }
        parent.addView(row)
    }

    /** Two detail fields side by side on one row (label above its value in each half). */
    private fun addRow2(parent: LinearLayout, l1: String, v1: String, l2: String, v2: String, copy1: Boolean = false, copy2: Boolean = false) {
        val ctx = requireContext(); val d = resources.displayMetrics.density
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.bg_row_divider)
            minimumHeight = (32 * d).toInt()
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, (5 * d).toInt(), 0, (5 * d).toInt())
        }
        row.addView(detailCell(l1, v1, copy1))
        row.addView(detailCell(l2, v2, copy2))
        parent.addView(row)
    }

    /** One half of a paired row: muted label on top, bold value (with an optional copy button) below. */
    private fun detailCell(label: String, value: String, copyable: Boolean): View {
        val ctx = requireContext(); val d = resources.displayMetrics.density
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, 0, (10 * d).toInt(), 0)
        }
        col.addView(TextView(ctx).apply {
            text = label; textSize = 12f
            setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_muted))
        })
        val valRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        valRow.addView(TextView(ctx).apply {
            text = value.ifBlank { "—" }; textSize = 13f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_on_surface))
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (copyable && value.isNotBlank()) valRow.addView(android.widget.ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_copy)
            background = null; setPadding((4 * d).toInt(), (4 * d).toInt(), 0, (4 * d).toInt())
            layoutParams = LinearLayout.LayoutParams((22 * d).toInt(), (22 * d).toInt())
            contentDescription = "Copy"
            setOnClickListener { copyToClipboard(ctx, label, value) }
        })
        col.addView(valRow)
        return col
    }

    private fun readActivity(json: String): String {
        return try {
            val arr = JSONArray(json)
            buildString {
                for (i in arr.length() - 1 downTo 0) {
                    appendLine(arr.getJSONObject(i).getString("message"))
                }
            }.ifBlank { "No activity" }
        } catch (_: Exception) {
            "No activity"
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_ID = "id"
        fun newInstance(id: String) = TransactionDetailBottomSheet().apply {
            arguments = bundleOf(ARG_ID to id)
        }
    }

    /**
     * Pay a failed/pending exchange order to the right account: a corrected normal number, or the customer's
     * merchant number using the pay-a-merchant USSD (*205*). The choice is remembered per sender so the next
     * payment from the same number is paid the right way automatically.
     */
    /** A full-width, coloured action button (Refund / Fix payout / Mark as sent) — filled, white text, rounded. */
    private fun actionButton(label: String, bgColor: Int, iconRes: Int, onClick: () -> Unit): com.google.android.material.button.MaterialButton {
        val ctx = requireContext(); val d = resources.displayMetrics.density
        return com.google.android.material.button.MaterialButton(ctx).apply {
            text = label; isAllCaps = false; textSize = 15f
            setTextColor(android.graphics.Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(bgColor)
            cornerRadius = (12 * d).toInt()
            minHeight = (50 * d).toInt(); insetTop = 0; insetBottom = 0
            gravity = android.view.Gravity.CENTER
            runCatching {
                icon = androidx.core.content.ContextCompat.getDrawable(ctx, iconRes)
                iconTint = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
                iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START
                iconPadding = (8 * d).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    /** Layout params for a full-width action button, with spacing above it. */
    private fun actionLp(): LinearLayout.LayoutParams {
        val d = resources.displayMetrics.density
        return LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = (10 * d).toInt() }
    }

    /** A dialog whose choices are full-width coloured buttons (not a plain text list). */
    private fun showButtonChoices(title: String, message: String?, choices: List<Triple<String, Int, Int>>, onPick: (Int) -> Unit) {
        val ctx = requireContext(); val d = resources.displayMetrics.density
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * d).toInt(); setPadding(p, (4 * d).toInt(), p, (8 * d).toInt())
        }
        val builder = com.wareejiye.system.ui.SoDialog(ctx).setTitle(title).setView(box).setNegativeButton("Back", null)
        if (!message.isNullOrBlank()) builder.setMessage(message)
        val dialog = builder.create()
        choices.forEachIndexed { i, (label, color, icon) ->
            box.addView(actionButton(label, color, icon) { dialog.dismiss(); onPick(i) }, actionLp())
        }
        dialog.show()
        dialog.window?.decorView?.let { com.wareejiye.system.ui.SomaliText.keepTranslated(it) }
    }

    private fun showPayoutFix(tx: com.wareejiye.system.data.TransactionEntity) {
        val ctx = requireContext()
        val saved = com.wareejiye.system.data.MerchantPay.get(ctx, tx.sender)
        val choices = mutableListOf(
            Triple("Pay as merchant (merchant number)", androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_primary), R.drawable.ic_form_order),
            Triple("Change payout number (normal number)", androidx.core.content.ContextCompat.getColor(ctx, R.color.status_success), R.drawable.ic_save))
        if (saved != null) choices.add(Triple("Clear — pay ${tx.sender} normally", androidx.core.content.ContextCompat.getColor(ctx, R.color.status_failed), R.drawable.ic_close))
        showButtonChoices("How should ${tx.sender} be paid?", null, choices) { which ->
            when (which) {
                0 -> askPayoutNumber("Merchant number",
                    "The customer's 6-digit ZAAD merchant number. Paid with the merchant USSD; remembered for this customer.",
                    saved?.takeIf { it.asMerchant }?.number.orEmpty(), 6, "e.g. 490479") { num -> savePayoutFix(num, asMerchant = true) }
                1 -> askPayoutNumber("Payout number",
                    "A normal ZAAD number (8 or 9 digits) that has an account. Remembered for this customer.",
                    (saved?.takeUnless { it.asMerchant }?.number ?: tx.recharge).ifBlank { tx.sender }, 8, "e.g. 63xxxxxxx") { num -> savePayoutFix(num, asMerchant = false) }
                2 -> clearPayoutFix()
            }
        }
    }

    private fun savePayoutFix(number: String, asMerchant: Boolean) {
        val ctx = requireContext()
        lifecycleScope.launch {
            val tx = repo.transaction(txId) ?: return@launch
            // A normal number is stored as the 9 digits that are dialled (252 / 00252 prefix removed).
            val num = if (asMerchant) number.filter { it.isDigit() } else com.wareejiye.system.data.Exchange.dialNumber(number)
            val ex = com.wareejiye.system.data.Exchange
            val bad = if (asMerchant) num.length != ex.MERCHANT_LEN else num.length !in ex.NORMAL_MIN..ex.NORMAL_MAX
            if (bad) {
                android.widget.Toast.makeText(ctx, if (asMerchant) "A merchant number has 6 digits"
                    else "A normal ZAAD number has 8 or 9 digits", android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            com.wareejiye.system.data.MerchantPay.set(ctx, tx.sender, num, asMerchant)
            com.wareejiye.system.HageApplication.instance.db.transactionDao().upsert(
                tx.copy(recharge = num, status = "Pending", failure_reason = null, hold_reason = null, payout_ref = ""))
            load(); closeWhenDone()
            android.widget.Toast.makeText(ctx,
                if (asMerchant) "Will pay as a merchant to $num — sending…" else "Will pay $num — sending…",
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearPayoutFix() {
        val ctx = requireContext()
        lifecycleScope.launch {
            val tx = repo.transaction(txId) ?: return@launch
            com.wareejiye.system.data.MerchantPay.clear(ctx, tx.sender)
            com.wareejiye.system.HageApplication.instance.db.transactionDao().upsert(
                tx.copy(recharge = "", status = "Pending", failure_reason = null, hold_reason = null, payout_ref = ""))
            load(); closeWhenDone()
            android.widget.Toast.makeText(ctx, "Paying ${tx.sender} normally — sending…", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun askPayoutNumber(title: String, message: String, prefill: String, minDigits: Int, placeholder: String, onOk: (String) -> Unit) {
        val ctx = requireContext(); val d = resources.displayMetrics.density
        val til = com.google.android.material.textfield.TextInputLayout(ctx, null,
            com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            hint = title
            placeholderText = placeholder
            boxBackgroundMode = com.google.android.material.textfield.TextInputLayout.BOX_BACKGROUND_OUTLINE
        }
        val input = com.google.android.material.textfield.TextInputEditText(til.context).apply {
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            textSize = 17f
            setText(prefill.filter { it.isDigit() })
        }
        til.addView(input)
        val box = android.widget.FrameLayout(ctx).apply {
            val p = (20 * d).toInt(); setPadding(p, (8 * d).toInt(), p, 0); addView(til)
        }
        com.wareejiye.system.ui.SoDialog(ctx)
            .setTitle(title).setMessage(message).setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save & send") { _, _ ->
                val num = input.text?.toString()?.filter { it.isDigit() }.orEmpty()
                if (num.length < minDigits) android.widget.Toast.makeText(ctx, "Enter at least $minDigits digits", android.widget.Toast.LENGTH_SHORT).show()
                else onOk(num)
            }.show()
    }

    /** Asks for a reference before sending an order held on the customer's balance. */
    private fun askReference(onOk: (String) -> Unit) {
        val ctx = requireContext()
        val input = com.google.android.material.textfield.TextInputEditText(ctx).apply {
            hint = "Reference (e.g. receipt no. or reason)"
            setSingleLine()
        }
        val box = android.widget.FrameLayout(ctx).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        com.wareejiye.system.ui.SoDialog(ctx)
            .setTitle("Send now from balance")
            .setMessage("The package price is taken from the customer's balance. Add a reference for this send.")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send now") { _, _ -> onOk(input.text?.toString().orEmpty()) }
            .show()
    }

}
