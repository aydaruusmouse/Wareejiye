package com.hage.system.ui.more

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.hage.system.R
import com.hage.system.data.HageRoomDatabase
import com.hage.system.data.Referrals
import com.hage.system.data.SmsOut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Side menu → Referrals: bonus setting and who brought which customers. */
class ReferralsFragment : Fragment() {
    private lateinit var list: LinearLayout
    private lateinit var totals: TextView
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun n(v: Double) = "%,.0f".format(v)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        val ctx = requireContext()
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(24)) }

        // Settings card
        val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_card); setPadding(dp(16), dp(14), dp(16), dp(14)) }
        card.addView(TextView(ctx).apply { text = "Referral bonus"; textSize = 16f; setTypeface(typeface, Typeface.BOLD) })
        card.addView(TextView(ctx).apply {
            text = "When a customer brings a new customer, set \"Referred by\" in Edit customer. " +
                "On the new customer's first delivered bundle, the bonus is added to the referrer's balance and they get an SMS."
            textSize = 12.5f; setTextColor(ctx.getColor(R.color.hage_muted)); setPadding(0, dp(4), 0, dp(8)) })
        val sw = SwitchCompat(ctx).apply { text = "Give referral bonus"; isChecked = Referrals.enabled(ctx) }
        card.addView(sw)
        val amountBox = TextInputLayout(ctx).apply { hint = "Bonus amount (e.g. 1000)" }
        val amount = TextInputEditText(amountBox.context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            Referrals.bonus(ctx).takeIf { it > 0 }?.let { setText(n(it).replace(",", "")) } }
        amountBox.addView(amount); card.addView(amountBox)
        card.addView(MaterialButton(ctx).apply {
            text = "Save"
            setOnClickListener {
                val v = amount.text?.toString()?.toDoubleOrNull() ?: 0.0
                if (sw.isChecked && v <= 0) { amountBox.error = "Enter the bonus amount"; return@setOnClickListener }
                amountBox.error = null
                Referrals.save(ctx, sw.isChecked, v)
                SmsOut.setEnabled(ctx, SmsOut.AUTO_REFERRAL, sw.isChecked)
                Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show(); load()
            } })
        col.addView(card)

        totals = TextView(ctx).apply { textSize = 13f; setPadding(dp(2), dp(16), 0, dp(6)); setTypeface(typeface, Typeface.BOLD) }
        col.addView(totals)
        list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)
        return ScrollView(ctx).apply { addView(col) }
    }

    override fun onResume() { super.onResume(); load() }

    private fun load() {
        val ctx = context ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) { Referrals.report(ctx, HageRoomDatabase.get(ctx)) }
            list.removeAllViews()
            val referred = rows.sumOf { it.referred.size }
            val paid = rows.sumOf { r -> r.referred.count { it.referral_paid } }
            totals.text = "${rows.size} referrers · $referred referred · $paid bonuses paid · ${n(rows.sumOf { it.earned })} earned"
            if (rows.isEmpty()) list.addView(TextView(ctx).apply {
                text = "No referrals yet. Open a customer → Edit → \"Referred by\" and enter the phone of the customer who brought them."
                setTextColor(ctx.getColor(R.color.hage_muted)); setPadding(dp(2), dp(8), 0, 0) })
            rows.forEach { r ->
                val box = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.bg_card); setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) } }
                val who = r.referrer?.name?.takeIf { it.isNotBlank() }?.let { "$it · ${SmsOut.withZero(r.phone)}" } ?: SmsOut.withZero(r.phone)
                box.addView(TextView(ctx).apply { text = who; textSize = 15f; setTypeface(typeface, Typeface.BOLD) })
                box.addView(TextView(ctx).apply {
                    text = "Referred ${r.referred.size} · Paid ${r.referred.count { it.referral_paid }} · Earned ${n(r.earned)} · Balance ${n(r.referrer?.balance ?: 0.0)}" +
                        if (r.referrer == null) "\nNot a customer yet — bonus starts when they are added" else ""
                    textSize = 12.5f; setTextColor(ctx.getColor(R.color.hage_muted)) })
                r.referred.forEach { c ->
                    box.addView(TextView(ctx).apply {
                        text = "• ${c.name?.takeIf { it.isNotBlank() } ?: SmsOut.withZero(c.phone)} — " + if (c.referral_paid) "bonus paid" else "waiting for first bundle"
                        textSize = 13f; setPadding(0, dp(4), 0, 0) })
                }
                list.addView(box)
            }
        }
    }
}
