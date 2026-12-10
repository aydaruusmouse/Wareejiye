package com.hage.system.ui.more

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.hage.system.R
import com.hage.system.data.BackendSync
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Side menu → Refer & earn: this business's own referral code. A new business that signs up with it and pays
 * earns this business a reward (set by the T-Transfer admin) in its referral wallet, withdrawn to ZAAD or eDahab.
 */
class ReferEarnFragment : Fragment() {
    private lateinit var col: LinearLayout
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun usd(v: Double) = "$" + if (v % 1.0 == 0.0) "%,.0f".format(v) else "%,.2f".format(v)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        col = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(24)) }
        return ScrollView(requireContext()).apply { addView(col) }
    }

    override fun onResume() { super.onResume(); load() }

    private fun text(t: String, size: Float = 13f, bold: Boolean = false, muted: Boolean = false) = TextView(requireContext()).apply {
        text = t; textSize = size; if (bold) setTypeface(typeface, Typeface.BOLD)
        if (muted) setTextColor(context.getColor(R.color.hage_muted))
    }

    private fun card() = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_card); setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }

    private fun load() {
        val ctx = context ?: return
        col.removeAllViews(); col.addView(text("Loading…", muted = true))
        viewLifecycleOwner.lifecycleScope.launch {
            val (r, err) = BackendSync.referral(ctx)
            if (!isAdded) return@launch
            col.removeAllViews()
            if (r == null) { col.addView(text(err ?: "Could not load", muted = true)); return@launch }
            render(r)
        }
    }

    private fun render(r: JSONObject) {
        val ctx = requireContext()
        val code = r.optString("code")

        // Code card
        col.addView(card().apply {
            addView(text("Your referral code", 13f, muted = true))
            addView(text(code, 30f, bold = true).apply { letterSpacing = 0.12f; setTextColor(ctx.getColor(R.color.hage_primary)); setPadding(0, dp(4), 0, dp(4)) })
            addView(text(r.optString("offer"), 13.5f))
            addView(text("A business that signs up in T-Transfer with your code and pays for its subscription earns you the reward.", 12.5f, muted = true)
                .apply { setPadding(0, dp(6), 0, dp(8)) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(MaterialButton(ctx).apply { text = "Share code"; setOnClickListener { share(code, r.optString("offer")) } },
                    LinearLayout.LayoutParams(0, -2, 1f))
                addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "Copy"; setOnClickListener {
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("code", code))
                        Toast.makeText(ctx, "Code copied", Toast.LENGTH_SHORT).show() } },
                    LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
            })
        })

        // Wallet card
        val wallet = r.optDouble("wallet_usd", 0.0)
        val min = r.optDouble("min_payout_usd", 0.0)
        val payouts = r.optJSONArray("payouts")
        val waiting = (0 until (payouts?.length() ?: 0)).map { payouts!!.getJSONObject(it) }.firstOrNull { it.optString("status") == "requested" }
        col.addView(card().apply {
            addView(text("Referral wallet", 13f, muted = true))
            addView(text(usd(wallet), 26f, bold = true))
            addView(text("Earned in total ${usd(r.optDouble("earned_usd", 0.0))}", 12.5f, muted = true))
            when {
                waiting != null -> addView(text("Withdrawal of ${usd(waiting.optDouble("amount_usd"))} to ${waiting.optString("method")} ${waiting.optString("number")} is being sent by T-Transfer.", 13f)
                    .apply { setPadding(0, dp(8), 0, 0) })
                wallet <= 0 -> {}
                wallet + 1e-9 < min -> addView(text("You can withdraw from ${usd(min)}.", 12.5f, muted = true).apply { setPadding(0, dp(8), 0, 0) })
                else -> addView(MaterialButton(ctx).apply {
                    text = "Withdraw ${usd(wallet)}"
                    setOnClickListener { withdraw(wallet, r.optString("payout_method", "ZAAD"), r.optString("payout_number")) }
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            }
        })

        // Referred businesses
        val friends = r.optJSONArray("friends")
        col.addView(text("Businesses you referred (${friends?.length() ?: 0})", 15f, bold = true).apply { setPadding(dp(2), dp(18), 0, dp(2)) })
        if (friends == null || friends.length() == 0) col.addView(text("None yet — share your code with other bundle sellers.", muted = true).apply { setPadding(dp(2), dp(6), 0, 0) })
        else for (i in 0 until friends.length()) {
            val f = friends.getJSONObject(i)
            col.addView(card().apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text(f.optString("name"), 14.5f, bold = true))
                    addView(text("Joined " + f.optString("joined").take(10) + " · " + f.optString("status"), 12f, muted = true))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                val reward = f.optDouble("reward", 0.0)
                if (reward > 0) addView(text("+" + usd(reward), 15f, bold = true).apply { setTextColor(0xFF16A34A.toInt()) })
            })
        }

        // Withdrawal history
        if (payouts != null && payouts.length() > 0) {
            col.addView(text("Withdrawals", 15f, bold = true).apply { setPadding(dp(2), dp(18), 0, dp(2)) })
            for (i in 0 until payouts.length()) {
                val p = payouts.getJSONObject(i)
                val st = p.optString("status")
                col.addView(card().apply {
                    addView(text("${usd(p.optDouble("amount_usd"))} → ${p.optString("method")} ${p.optString("number")}", 14f, bold = true))
                    addView(text(p.optString("created_at").take(10) + " · " + when (st) {
                        "paid" -> "Sent" + p.optString("reference").takeIf { it.isNotBlank() }?.let { " (Tix $it)" }.orEmpty()
                        "rejected" -> "Rejected — returned to wallet" + p.optString("note").takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                        else -> "Waiting to be sent"
                    }, 12f, muted = true))
                })
            }
        }
    }

    private fun share(code: String, offer: String) {
        val msg = "Ku dir bundles si toos ah adigoo isticmaalaya T-Transfer. Markaad is diiwaangelinayso geli code-kan: $code\n" +
            "Send bundles automatically with T-Transfer. When you sign up, enter my code: $code"
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, msg) }, "Share code"))
    }

    private fun withdraw(amount: Double, method: String, number: String) {
        val ctx = requireContext()
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val methods = arrayOf("ZAAD", "eDahab")
        var chosen = if (method.equals("eDahab", true)) 1 else 0
        val methodBtn = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Send to: ${methods[chosen]}"
            setOnClickListener {
                chosen = 1 - chosen; text = "Send to: ${methods[chosen]}"
            }
        }
        box.addView(methodBtn)
        val numBox = TextInputLayout(ctx).apply { hint = "Number (ZAAD / eDahab)" }
        val num = TextInputEditText(numBox.context).apply { inputType = InputType.TYPE_CLASS_PHONE; setText(number) }
        numBox.addView(num); box.addView(numBox)
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Withdraw ${usd(amount)}")
            .setMessage("T-Transfer sends the money to this number. Tap the button to switch between ZAAD and eDahab.")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Request") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val (r, err) = BackendSync.referralPayout(ctx.applicationContext, methods[chosen], num.text?.toString().orEmpty())
                    if (!isAdded) return@launch
                    if (r == null) Toast.makeText(ctx, err ?: "Not sent", Toast.LENGTH_LONG).show()
                    else { Toast.makeText(ctx, "Withdrawal requested", Toast.LENGTH_SHORT).show(); col.removeAllViews(); render(r) }
                }
            }.show()
    }
}
