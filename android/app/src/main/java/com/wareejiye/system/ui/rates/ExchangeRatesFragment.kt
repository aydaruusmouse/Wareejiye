package com.wareejiye.system.ui.rates

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.wareejiye.system.R
import com.wareejiye.system.data.Exchange
import com.wareejiye.system.ui.common.Cards
import com.wareejiye.system.ui.formatTime

/**
 * Exchange rates (left menu): the rates in use — add, change or delete — and the history of every change,
 * so you can always see when a rate changed, from what to what, and who changed it.
 */
class ExchangeRatesFragment : Fragment() {
    private lateinit var content: LinearLayout

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val pad = (16 * resources.displayMetrics.density).toInt()
        content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, pad * 2) }
        return NestedScrollView(ctx).apply {
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_bg))
            addView(content)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        render()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun render() {
        val ctx = requireContext()
        content.removeAllViews()

        content.addView(Cards.section(ctx, "RATES IN USE"))
        val rates = Exchange.rates(ctx)
        content.addView(Cards.card(ctx) {
            if (rates.isEmpty()) addView(Cards.empty(ctx, "No rate yet — payments wait until you add one."))
            rates.forEach { r ->
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, dp(6))
                    addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(Cards.body(ctx, "1 $ = " + "%,.0f".format(r.rate) + " SLSH", 18f).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) })
                        addView(Cards.muted(ctx, rangeText(r)))
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(iconButton(android.R.drawable.ic_menu_edit, "Change rate", R.color.hage_primary) { rateDialog(r) })
                    addView(iconButton(android.R.drawable.ic_menu_delete, "Delete rate", R.color.status_failed) { confirmDelete(r) })
                })
            }
            addView(MaterialButton(ctx).apply {
                text = "Add rate"; isAllCaps = false
                setOnClickListener { rateDialog(null) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            addView(Cards.muted(ctx, "Example: received $10 on 898 at 11,500 → pays SLSH 115,000 on 222 to the same number. " +
                "Each order keeps the rate it was paid with, so changing a rate never changes past orders."))
        })

        content.addView(Cards.section(ctx, "CHANGE HISTORY"))
        val history = Exchange.history(ctx)
        content.addView(Cards.card(ctx) {
            if (history.isEmpty()) addView(Cards.empty(ctx, "No changes yet."))
            history.forEachIndexed { i, c ->
                if (i > 0) addView(View(ctx).apply { setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_card_stroke)) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { topMargin = dp(8); bottomMargin = dp(8) })
                addView(Cards.headerRow(ctx, formatTime(c.at), c.action, when (c.action) {
                    "Added" -> "Successful"; "Deleted" -> "Unsuccessful"; else -> "Processing"
                }))
                when (c.action) {
                    "Changed" -> { addView(Cards.body(ctx, "From  " + c.before, 13f, R.color.hage_muted)); addView(Cards.body(ctx, "To      " + c.after, 13f)) }
                    "Deleted" -> addView(Cards.body(ctx, c.before, 13f, R.color.hage_muted))
                    else -> addView(Cards.body(ctx, c.after, 13f))
                }
                addView(Cards.muted(ctx, "by " + c.by))
            }
        })
    }

    private fun rangeText(r: Exchange.Rate): String {
        val unit = if (r.from == "USD") "$" else "SLSH "
        fun f(v: Double) = if (v % 1.0 == 0.0) "%,.0f".format(v) else "%,.2f".format(v)
        val dir = if (r.from == "USD") "Receive $ → pay SLSH" else "Receive SLSH → pay $"
        return "$dir · " + if (r.max > 0) "$unit${f(r.min)} – $unit${f(r.max)}" else "$unit${f(r.min)} and above"
    }

    private fun iconButton(icon: Int, desc: String, color: Int, onClick: () -> Unit) = android.widget.ImageButton(requireContext()).apply {
        setImageResource(icon); contentDescription = desc; background = null
        setColorFilter(ContextCompat.getColor(context, color))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
    }

    private fun confirmDelete(r: Exchange.Rate) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Delete rate?")
            .setMessage(r.label() + "\n\nPayments in this range will wait until another rate covers them.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ -> Exchange.deleteRate(requireContext(), r); render() }
            .show()
    }

    /** Add a rate ([old] = null) or change one; the change is written to the history. */
    private fun rateDialog(old: Exchange.Rate?) {
        val ctx = requireContext()
        val group = android.widget.RadioGroup(ctx).apply { orientation = android.widget.RadioGroup.VERTICAL }
        val rUsd = android.widget.RadioButton(ctx).apply { text = "Receive $ → pay SLSH"; id = View.generateViewId() }
        val rSlsh = android.widget.RadioButton(ctx).apply { text = "Receive SLSH → pay $"; id = View.generateViewId() }
        group.addView(rUsd); group.addView(rSlsh)
        (if (old?.from == "SLSH") rSlsh else rUsd).isChecked = true   // usual: receive Dollar (898) → pay Shilling cash (222)
        fun num(hint: String, v: Double?) = TextInputLayout(ctx).apply {
            this.hint = hint
            addView(TextInputEditText(context).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                v?.takeIf { it > 0 }?.let { setText(if (it % 1.0 == 0.0) it.toLong().toString() else it.toString()) }
            })
        }
        val rate = num("Rate: SLSH for 1 $ (e.g. 11500)", old?.rate)
        val min = num("From amount (e.g. 1)", old?.min)
        val max = num("To amount (blank = no limit)", old?.max)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            addView(group); addView(rate); addView(min); addView(max)
        }
        val dlg = MaterialAlertDialogBuilder(ctx)
            .setTitle(if (old == null) "Add exchange rate" else "Change exchange rate")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .show()
        // Validate without closing the dialog on a mistake.
        dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            fun v(l: TextInputLayout) = l.editText?.text?.toString()?.replace(",", "")?.toDoubleOrNull()
            val r = v(rate); val lo = v(min) ?: 0.0; val hi = v(max) ?: 0.0
            when {
                r == null || r <= 0 -> { rate.error = "Enter the rate"; return@setOnClickListener }
                hi > 0 && hi < lo -> { max.error = "Must be more than 'From'"; return@setOnClickListener }
            }
            val new = Exchange.Rate(if (rSlsh.isChecked) "SLSH" else "USD", lo, hi, r!!)
            if (new == old) { dlg.dismiss(); return@setOnClickListener }
            Exchange.overlap(ctx, new, ignore = old)?.let { clash ->
                min.error = "Overlaps: " + clash.label(); return@setOnClickListener
            }
            if (old == null) Exchange.addRate(ctx, new) else Exchange.updateRate(ctx, old, new)
            Toast.makeText(ctx, if (old == null) "Rate added" else "Rate changed — saved in history", Toast.LENGTH_SHORT).show()
            dlg.dismiss(); render()
        }
    }
}
