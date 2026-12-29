package com.wareejiye.system

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.wareejiye.system.data.BackendSync
import com.wareejiye.system.databinding.ActivityRenewBinding
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Renew: subscription status → choose 1 month / 6 months / 1 year → pay the ZAAD or eDahab merchant
 * (the Pay button only opens the dialler — the user confirms and types their own PIN). Payments from the
 * registered number are added automatically; from another number → "I paid from another number" (admin confirms).
 */
class RenewActivity : AppCompatActivity() {
    private lateinit var b: ActivityRenewBinding
    private var chosen = 0
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Int) = (v * d).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityRenewBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnBack.setOnClickListener { finish() }
        lifecycleScope.launch {
            // Fresh status + payment details from the server (falls back to the saved copy offline).
            runCatching { BackendSync.sync(this@RenewActivity, (application as HageApplication).db) }
            render()
        }
        render()
    }

    private fun render() {
        val a = BackendSync.account(this)
        b.textBusiness.text = a?.businessName?.ifBlank { null } ?: "Wareejiye"
        val c = b.content
        c.removeAllViews()
        if (a == null) { c.addView(text("Sign in to a business account to renew.", 14f)); return }
        val opts = a.renew?.options.orEmpty().ifEmpty {
            if (a.yearlyPrice > 0) listOf(BackendSync.RenewOption("1 year", 365, a.yearlyPrice, Math.round(a.yearlyPrice * 8500 / 100) * 100.0)) else emptyList()
        }
        if (chosen > opts.lastIndex) chosen = opts.lastIndex.coerceAtLeast(0)

        // ---- Status
        val exp = runCatching { DateTimeFormatter.ofPattern("dd MMM yyyy").withZone(ZoneId.systemDefault()).format(Instant.parse(a.expiresAt)) }.getOrDefault("—")
        val (line, color) = when {
            a.status == "suspended" -> "Account suspended — contact support" to R.color.status_failed
            !a.allowed -> "Expired on $exp — sending is stopped" to R.color.status_failed
            a.inGrace -> "Expired on $exp — sending stops in ${a.graceDays + a.daysLeft} day(s)" to R.color.status_failed
            a.daysLeft < a.remindDays -> "Ends on $exp — ${a.daysLeft} day(s) left" to R.color.status_pending
            else -> "Active until $exp" to R.color.status_success
        }
        c.addView(card().apply {
            addView(text("Subscription · ${a.plan.ifBlank { "Standard" }} plan", 11.5f, R.color.hage_muted))
            addView(text(line, 14.5f, color, bold = true))
        })

        // ---- Period: three cards in one row
        if (opts.isNotEmpty()) {
            c.addView(section("1 · Choose a period"))
            c.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                opts.forEachIndexed { i, o ->
                    val sel = i == chosen
                    addView(LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                        setBackgroundResource(if (sel) R.drawable.bg_option_selected else R.drawable.bg_option)
                        elevation = if (sel) dp(4).toFloat() else 0f
                        setPadding(dp(4), dp(8), dp(4), dp(8))
                        setOnClickListener { chosen = i; render() }
                        // Selected: blue check badge; others: empty ring.
                        addView(TextView(context).apply {
                            gravity = Gravity.CENTER; textSize = 12f; setTypeface(typeface, Typeface.BOLD)
                            if (sel) { text = "✓"; setTextColor(getColor(android.R.color.white)); setBackgroundResource(R.drawable.bg_check_badge) }
                            else { text = ""; setBackgroundResource(R.drawable.bg_option) }
                        }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { bottomMargin = dp(4) })
                        addView(text(o.label, 13.5f, if (sel) R.color.hage_primary else R.color.hage_on_surface, bold = true).apply { gravity = Gravity.CENTER })
                        addView(text("%,.0f".format(o.slsh), 15f, if (sel) R.color.hage_primary else R.color.hage_on_surface, bold = true).apply { gravity = Gravity.CENTER })
                        addView(text("SLSH · ≈ $" + "%,.0f".format(o.usd), 10.5f, R.color.hage_muted).apply { gravity = Gravity.CENTER })
                    }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = dp(8) })
                }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        val pick = opts.getOrNull(chosen)

        // ---- Pay: ZAAD and eDahab side by side
        c.addView(section("2 · Pay with"))
        val r = a.renew
        val methods = listOfNotNull(
            r?.zaadMerchant?.takeIf { it.isNotBlank() }?.let { method("ZAAD", "Telesom", it, r.zaadUssd, pick) },
            r?.edahabMerchant?.takeIf { it.isNotBlank() }?.let { method("eDahab", "Somtel", it, r.edahabUssd, pick) }
        )
        if (methods.isEmpty()) c.addView(card().apply { addView(text("Payment numbers are not set yet — contact support to renew.", 13.5f)) })
        else c.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            methods.forEachIndexed { i, v -> addView(v, LinearLayout.LayoutParams(0, -1, 1f).apply { if (i > 0) marginStart = dp(8) }) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        if (pick != null && methods.isNotEmpty()) c.addView(text(
            "Pay SLSH " + "%,.0f".format(pick.slsh) + " to the merchant: tap Pay, check the code, press call and enter your own PIN.",
            11.5f, R.color.hage_muted).apply { setPadding(dp(2), dp(6), 0, 0) })

        // ---- How it is confirmed
        val reg = a.payerPhones.split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(a.phone) }.joinToString(", ")
        c.addView(card().apply {
            setBackgroundResource(R.drawable.bg_chip); setPadding(dp(12), dp(8), dp(12), dp(8))
            addView(text("✓ Pay from $reg — extended automatically within a minute.", 12f))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        c.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "I paid from another number"; isAllCaps = false
            setOnClickListener { claim(pick) }
        }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
        c.addView(text("Need help? Contact support", 14f, R.color.hage_primary).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0)
            setOnClickListener { com.wareejiye.system.ui.more.SupportDialog.show(this@RenewActivity) }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    /** One payment method card: name, merchant number and a Pay button (opens the dialler; user confirms + PIN). */
    private fun method(name: String, network: String, merchant: String, ussd: String, o: BackendSync.RenewOption?): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundResource(R.drawable.bg_card); setPadding(dp(8), dp(10), dp(8), dp(10))
            addView(text(name, 16f, R.color.hage_on_surface, bold = true).apply { gravity = Gravity.CENTER })
            addView(text(network, 11.5f, R.color.hage_muted).apply { gravity = Gravity.CENTER })
            addView(text("Merchant", 11f, R.color.hage_muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
            addView(text(merchant, 15f, R.color.hage_primary, bold = true).apply { gravity = Gravity.CENTER })
            addView(MaterialButton(context).apply {
                text = "Pay"; isAllCaps = false
                setOnClickListener {
                    if (ussd.isBlank()) {
                        Toast.makeText(this@RenewActivity, "Open $name and pay merchant $merchant" +
                            (o?.let { " SLSH " + "%,.0f".format(it.slsh) } ?: ""), Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    }
                    val code = ussd.replace("{MERCHANT}", merchant).replace("{AMOUNT}", o?.slsh?.let { "%.0f".format(it) } ?: "")
                    runCatching { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(code)))) }
                }
            }, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(6) })
        }

    /** Paid from a number that isn't registered: number + transaction ID → admin confirms in the portal. */
    private fun claim(o: BackendSync.RenewOption?) {
        fun box(hint: String, type: Int) = TextInputLayout(this).apply {
            this.hint = hint
            addView(TextInputEditText(context).apply { inputType = type })
        }
        val num = box("Number you paid from", InputType.TYPE_CLASS_PHONE)
        val tix = box("Transaction ID (Tix) from the payment SMS", InputType.TYPE_CLASS_TEXT)
        var method = "ZAAD"
        val methods = arrayOf("ZAAD", "eDahab")
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(4), dp(20), 0)
            addView(text("Paid with:", 12.5f, R.color.hage_muted))
            addView(com.google.android.material.button.MaterialButtonToggleGroup(context).apply {
                isSingleSelection = true; isSelectionRequired = true
                methods.forEachIndexed { i, m ->
                    addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        id = View.generateViewId(); text = m; isAllCaps = false
                        if (i == 0) post { check(id) }
                    })
                }
                addOnButtonCheckedListener { g, id, checked -> if (checked) method = (g.findViewById<MaterialButton>(id)).text.toString() }
            })
            addView(num); addView(tix)
        }
        fun v(l: TextInputLayout) = l.editText?.text?.toString()?.trim().orEmpty()
        val dlg = com.wareejiye.system.ui.SoDialog(this).setTitle("I paid from another number")
            .setMessage("We'll check your payment and add it to your account.")
            .setView(col).setNegativeButton("Cancel", null).setPositiveButton("Send", null).create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { btn ->
                num.error = null; tix.error = null
                if (v(num).count { it.isDigit() } < 9) { num.error = "Enter the full number"; return@setOnClickListener }
                if (v(tix).length < 6) { tix.error = "Enter the transaction ID"; return@setOnClickListener }
                btn.isEnabled = false
                lifecycleScope.launch {
                    val err = BackendSync.paymentClaim(this@RenewActivity, method, v(num), v(tix), o?.slsh ?: 0.0, o?.label.orEmpty())
                    btn.isEnabled = true
                    if (err == null) {
                        dlg.dismiss()
                        com.wareejiye.system.ui.SoDialog(this@RenewActivity).setTitle("Sent ✓")
                            .setMessage("Thanks — we'll confirm your payment shortly. You'll get a notification when your subscription is extended.")
                            .setPositiveButton("OK", null).show()
                    } else Toast.makeText(this@RenewActivity, err, Toast.LENGTH_LONG).show()
                }
            }
        }
        dlg.show()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_card); setPadding(dp(14), dp(10), dp(14), dp(10))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
    }
    private fun section(t: String) = text(t, 12.5f, R.color.hage_muted, bold = true).apply { setPadding(dp(2), dp(12), 0, 0) }
    private fun text(t: String, size: Float, color: Int = R.color.hage_on_surface, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(getColor(color)); if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(dp(2).toFloat(), 1f)
    }
}
