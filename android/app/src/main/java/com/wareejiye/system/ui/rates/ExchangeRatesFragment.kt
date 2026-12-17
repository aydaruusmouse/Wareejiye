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
    private lateinit var scroll: NestedScrollView
    /** 0 = Rates, 1 = History. */
    private var tab = 0
    // History filters
    private var histType = "All"
    private var histPeriod = "All time"

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val pad = (16 * resources.displayMetrics.density).toInt()
        content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, pad * 2) }
        val tabs = com.google.android.material.tabs.TabLayout(ctx).apply {
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_card))
            addTab(newTab().setText("Rates"))
            addTab(newTab().setText("Change history"))
            tabMode = com.google.android.material.tabs.TabLayout.MODE_FIXED
            setSelectedTabIndicatorColor(ContextCompat.getColor(ctx, R.color.hage_primary))
            setTabTextColors(ContextCompat.getColor(ctx, R.color.hage_muted), ContextCompat.getColor(ctx, R.color.hage_primary))
            addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
                override fun onTabSelected(t: com.google.android.material.tabs.TabLayout.Tab) { tab = t.position; render(); scroll.scrollTo(0, 0) }
                override fun onTabUnselected(t: com.google.android.material.tabs.TabLayout.Tab) {}
                override fun onTabReselected(t: com.google.android.material.tabs.TabLayout.Tab) {}
            })
        }
        scroll = NestedScrollView(ctx).apply { addView(content) }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_bg))
            addView(tabs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        render()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun c(id: Int) = ContextCompat.getColor(requireContext(), id)
    private fun fmt0(v: Double) = "%,.0f".format(v)
    private fun fmtD(v: Double) = if (v % 1.0 == 0.0) "%,.0f".format(v) else "%,.2f".format(v)
    private fun rounded(color: Int, radiusDp: Int, stroke: Int? = null) = android.graphics.drawable.GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat(); stroke?.let { setStroke(dp(1), it) }
    }
    private fun tv(text: String, sp: Float, color: Int, bold: Boolean = false) = TextView(requireContext()).apply {
        this.text = text; textSize = sp; setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
    private fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top); bottomMargin = dp(bottom) }

    /** Section title with a small coloured marker. */
    private fun sectionTitle(text: String, sub: String, accent: Int) = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(18), dp(4), dp(8))
        addView(View(context).apply { background = rounded(accent, 3) }, LinearLayout.LayoutParams(dp(4), dp(28)).apply { rightMargin = dp(10) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv(text, 16f, c(R.color.hage_on_surface), bold = true))
            addView(tv(sub, 12f, c(R.color.hage_muted)))
        })
    }

    private fun render() {
        val ctx = requireContext()
        content.removeAllViews()
        if (tab == 1) { renderHistory(); return }
        val rates = Exchange.rates(ctx)
        val buy = rates.filter { it.from == "USD" && it.rate > 0 }.sortedBy { it.min }
        val sell = rates.filter { (it.from == "USD" && it.sell > 0) || it.from == "SLSH" }.sortedBy { it.min }
        val history = Exchange.history(ctx)
        val green = c(R.color.status_success)
        val blue = 0xFF2563EB.toInt()

        // ---------- Hero: today's rates at a glance ----------
        content.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(c(R.color.hero_start), c(R.color.hero_end))
            ).apply { cornerRadius = dp(22).toFloat() }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                addView(tv("TODAY'S RATES", 12f, c(R.color.hero_text_muted), bold = true).apply { letterSpacing = 0.12f },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(tv(history.firstOrNull()?.let { "Updated " + formatTime(it.at) } ?: "Not set yet", 11f, c(R.color.hero_text_muted)).apply {
                    background = rounded(c(R.color.hero_pill), 20); setPadding(dp(10), dp(4), dp(10), dp(4))
                })
            })
            fun side(label: String, sub: String, v: Double?) = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(tv(label, 12f, c(R.color.hero_text_muted)))
                addView(tv(v?.let { fmt0(it) } ?: "—", 30f, android.graphics.Color.WHITE, bold = true).apply { setPadding(0, dp(2), 0, 0) })
                addView(tv(sub, 11f, c(R.color.hero_text_muted)))
            }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, 0)
                addView(side("Receive $ → pay SLSH", "SLSH per \$1", buy.firstOrNull()?.rate), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(View(ctx).apply { setBackgroundColor(c(R.color.hero_pill)) }, LinearLayout.LayoutParams(dp(1), dp(64)).apply { rightMargin = dp(16) })
                val s = sell.firstOrNull()?.let { if (it.from == "SLSH") it.rate else it.sell }
                addView(side("Receive SLSH → pay $", "SLSH per \$1", s), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
            val b0 = buy.firstOrNull()?.rate; val s0 = sell.firstOrNull()?.let { if (it.from == "SLSH") it.rate else it.sell }
            if (b0 != null && s0 != null) addView(tv("Margin  ${fmt0(s0 - b0)} SLSH per \$1", 12f, android.graphics.Color.WHITE, bold = true).apply {
                background = rounded(c(R.color.hero_pill), 20); setPadding(dp(12), dp(6), dp(12), dp(6))
            }, lp(ViewGroup.LayoutParams.WRAP_CONTENT, top = 14))
        }, lp(bottom = 4))

        // ---------- Rate tiers, one block per direction ----------
        fun tier(r: Exchange.Rate, rateValue: Double, accent: Int, special: Boolean, example: String) = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            background = rounded(c(R.color.hage_card), 16, c(R.color.hage_card_stroke))
            setPadding(0, 0, dp(6), 0)
            addView(View(ctx).apply { background = rounded(accent, 3) }, LinearLayout.LayoutParams(dp(5), dp(64)).apply { leftMargin = dp(10); rightMargin = dp(12) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, dp(12), 0, dp(12))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    val range = if (r.from == "SLSH") rangeText(r).substringAfter(" · ")
                        else if (r.max > 0) "\$${fmtD(r.min)} – \$${fmtD(r.max)}" else "\$${fmtD(r.min)} and above"
                    addView(tv(range, 14f, c(R.color.hage_on_surface), bold = true))
                    if (special) addView(tv("★ SPECIAL", 10f, accent, bold = true).apply {
                        background = rounded((accent and 0x00FFFFFF) or 0x22000000, 10); setPadding(dp(8), dp(2), dp(8), dp(2))
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
                })
                addView(tv(example, 12f, c(R.color.hage_muted)).apply { setPadding(0, dp(3), 0, 0) })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.END
                addView(tv(fmt0(rateValue), 20f, accent, bold = true).apply { gravity = android.view.Gravity.END })
                addView(tv("SLSH / \$1", 10f, c(R.color.hage_muted)).apply { gravity = android.view.Gravity.END })
            })
            addView(iconButton(android.R.drawable.ic_menu_edit, "Change rate", R.color.hage_muted) { rateDialog(r) })
            addView(iconButton(android.R.drawable.ic_menu_delete, "Delete rate", R.color.status_failed) { confirmDelete(r) })
            setOnClickListener { rateDialog(r) }
        }
        fun emptyTier(text: String) = tv(text, 13f, c(R.color.hage_muted)).apply {
            gravity = android.view.Gravity.CENTER; setPadding(dp(16), dp(18), dp(16), dp(18))
            background = rounded(c(R.color.hage_bg), 16, c(R.color.hage_card_stroke))
        }

        content.addView(sectionTitle("Receive \$  →  Pay SLSH", "Customer sends dollars on 898, gets shillings on 222", green))
        if (buy.isEmpty()) content.addView(emptyTier("No rate yet — dollars received wait for the operator"), lp(bottom = 8))
        buy.forEachIndexed { i, r ->
            content.addView(tier(r, r.rate, green, i > 0, "\$10 → SLSH ${fmt0(Math.floor(10 * r.rate))}"), lp(bottom = 8))
        }

        content.addView(sectionTitle("Receive SLSH  →  Pay \$", "Customer sends shillings on 222, gets dollars on 898", blue))
        if (sell.isEmpty()) content.addView(emptyTier("No rate yet — shillings received wait for the operator"), lp(bottom = 8))
        sell.forEachIndexed { i, r ->
            val rt = if (r.from == "SLSH") r.rate else r.sell
            content.addView(tier(r, rt, blue, i > 0, "SLSH 100,000 → \$${"%,.2f".format(Math.floor(100000 / rt * 100) / 100)}"), lp(bottom = 8))
        }

        content.addView(MaterialButton(ctx).apply {
            text = "+  Add rate"; isAllCaps = false; textSize = 15f
            cornerRadius = dp(14); setPadding(0, dp(14), 0, dp(14))
            setOnClickListener { rateDialog(null) }
        }, lp(top = 8))
        content.addView(tv("Each rate covers a dollar range and sets both directions at once. Give bigger amounts a special rate " +
            "(e.g. \$200 and above). Every order keeps the rate it was paid with.", 12f, c(R.color.hage_muted)).apply {
            setPadding(dp(4), dp(8), dp(4), 0)
        })

    }

    /** Change history tab: filter by kind of change and period, newest first, as a timeline. */
    private fun renderHistory() {
        val ctx = requireContext()
        val green = c(R.color.status_success)
        val all = Exchange.history(ctx)
        fun chips(options: List<String>, selected: String, onPick: (String) -> Unit) =
            android.widget.HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(com.google.android.material.chip.ChipGroup(ctx).apply {
                    isSingleSelection = true; isSingleLine = true
                    options.forEach { o ->
                        addView(com.google.android.material.chip.Chip(ctx).apply {
                            text = o; isCheckable = true; isChecked = o == selected
                            setOnClickListener { onPick(o); render() }
                        })
                    }
                })
            }
        content.addView(sectionTitle("Change history", "Every rate change: what, when and who", c(R.color.hage_primary)))
        content.addView(tv("Type", 12f, c(R.color.hage_muted), bold = true).apply { setPadding(dp(4), 0, 0, 0) })
        content.addView(chips(listOf("All", "Added", "Changed", "Deleted", "By admin"), histType) { histType = it })
        content.addView(tv("Period", 12f, c(R.color.hage_muted), bold = true).apply { setPadding(dp(4), dp(6), 0, 0) })
        content.addView(chips(listOf("All time", "Today", "7 days", "30 days"), histPeriod) { histPeriod = it })

        val now = java.time.Instant.now()
        val zone = java.time.ZoneId.systemDefault()
        val from: java.time.Instant? = when (histPeriod) {
            "Today" -> java.time.LocalDate.now().atStartOfDay(zone).toInstant()
            "7 days" -> now.minus(java.time.Duration.ofDays(7))
            "30 days" -> now.minus(java.time.Duration.ofDays(30))
            else -> null
        }
        val list = all.filter { h ->
            val typeOk = when (histType) {
                "All" -> true
                "By admin" -> h.by.equals("Admin", true) || h.action.contains("admin", true)
                else -> h.action.equals(histType, true)
            }
            val at = runCatching { java.time.Instant.parse(h.at) }.getOrNull()
            typeOk && (from == null || (at != null && !at.isBefore(from)))
        }
        content.addView(tv("${list.size} of ${all.size} changes", 12f, c(R.color.hage_muted)).apply { setPadding(dp(4), dp(10), 0, dp(6)) })

        content.addView(Cards.card(ctx) {
            if (list.isEmpty()) addView(Cards.empty(ctx, if (all.isEmpty()) "No changes yet." else "No changes match these filters."))
            val shown = list.take(100)
            shown.forEachIndexed { i, h ->
                val dot = when {
                    h.action == "Added" -> green
                    h.action == "Deleted" -> c(R.color.status_failed)
                    h.action.contains("admin", true) -> 0xFF2563EB.toInt()
                    else -> c(R.color.status_pending)
                }
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
                        addView(View(ctx).apply { background = rounded(dot, 6) }, LinearLayout.LayoutParams(dp(12), dp(12)).apply { topMargin = dp(4) })
                        if (i < shown.size - 1) addView(View(ctx).apply { setBackgroundColor(c(R.color.hage_card_stroke)) },
                            LinearLayout.LayoutParams(dp(2), ViewGroup.LayoutParams.MATCH_PARENT))
                    }, LinearLayout.LayoutParams(dp(14), ViewGroup.LayoutParams.MATCH_PARENT).apply { rightMargin = dp(12) })
                    addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(14))
                        addView(LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            addView(tv(h.action, 14f, dot, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                            addView(tv(formatTime(h.at), 11f, c(R.color.hage_muted)))
                        })
                        if (h.before.isNotBlank()) addView(tv((if (h.after.isNotBlank()) "Before:  " else "") + h.before, 12f, c(R.color.hage_muted)))
                        if (h.after.isNotBlank()) addView(tv((if (h.before.isNotBlank()) "After:     " else "") + h.after, 12f, c(R.color.hage_on_surface)))
                        addView(tv("by " + h.by, 11f, c(R.color.hage_muted)))
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                })
            }
            if (list.size > 100) addView(Cards.muted(ctx, "Showing the newest 100 — narrow the filters to see older ones."))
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
        fun num(hint: String, v: Double?) = TextInputLayout(ctx).apply {
            this.hint = hint
            addView(TextInputEditText(context).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                v?.takeIf { it > 0 }?.let { setText(if (it % 1.0 == 0.0) it.toLong().toString() else it.toString()) }
            })
        }
        val legacySlsh = old?.from == "SLSH"
        fun heading(t: String, sub: String) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, dp(2))
            addView(tv(t, 14f, c(R.color.hage_on_surface), bold = true))
            addView(tv(sub, 12f, c(R.color.hage_muted)))
        }
        val min = num("From \$", old?.min)
        val max = num("Up to \$ (blank = no limit)", old?.max)
        val rate = num("SLSH you pay for each \$1", if (legacySlsh) null else old?.rate)
        val sellRate = num("SLSH the customer pays for each \$1", if (legacySlsh) old?.rate else old?.sell)
        val summary = tv("", 13f, c(R.color.hage_on_surface)).apply {
            background = rounded(c(R.color.hage_bg), 12, c(R.color.hage_card_stroke)); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        fun refreshSummary() {
            fun v(l: TextInputLayout) = l.editText?.text?.toString()?.replace(",", "")?.toDoubleOrNull()
            val lo = v(min) ?: 0.0; val hi = v(max) ?: 0.0; val r = v(rate) ?: 0.0; val sl = v(sellRate) ?: 0.0
            val who = if (hi > 0) "\$${fmtD(lo)} to \$${fmtD(hi)}" else "\$${fmtD(lo)} or more"
            val ex = if (lo > 0) lo else 1.0
            val lines = mutableListOf("For customers sending $who:")
            lines += if (r > 0) "• Sends \$${fmtD(ex)} → gets SLSH ${fmt0(Math.floor(ex * r))}" else "• Sending dollars: not offered in this range"
            lines += if (sl > 0) "• Sends SLSH ${fmt0(ex * sl)} → gets \$${fmtD(ex)}" else "• Sending shillings: not offered in this range"
            summary.text = lines.joinToString("\n")
        }
        listOf(min, max, rate, sellRate).forEach { l -> l.editText?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) = refreshSummary()
        }) }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0)
            addView(heading("1. Which amounts?", "This rate is used when the customer sends an amount in this range (in dollars)."))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(min, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
                addView(max, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
            addView(heading("2. Customer sends Dollar → you pay Shilling", "How many shillings you pay for each dollar received."))
            addView(rate)
            addView(heading("3. Customer sends Shilling → you pay Dollar", "How many shillings the customer must send for each dollar. Leave blank if you don't offer it."))
            addView(sellRate)
            addView(heading("Preview", "What customers will get with this rate."))
            addView(summary)
        }
        refreshSummary()
        val dlg = MaterialAlertDialogBuilder(ctx)
            .setTitle(if (old == null) "Add exchange rate" else "Change exchange rate")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .show()
        // Validate without closing the dialog on a mistake.
        dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            fun v(l: TextInputLayout) = l.editText?.text?.toString()?.replace(",", "")?.toDoubleOrNull()
            val r = v(rate) ?: 0.0; val sl = v(sellRate) ?: 0.0; val lo = v(min) ?: 0.0; val hi = v(max) ?: 0.0
            when {
                r <= 0 && sl <= 0 -> { rate.error = "Enter at least one rate (step 2 or 3)"; return@setOnClickListener }
                hi > 0 && hi < lo -> { max.error = "Must be more than 'From'"; return@setOnClickListener }
            }
            val new = Exchange.Rate("USD", lo, hi, r, sl)
            if (new == old) { dlg.dismiss(); return@setOnClickListener }
            fun save() {
                if (old == null) Exchange.addRate(ctx, new) else Exchange.updateRate(ctx, old, new)
                Toast.makeText(ctx, if (old == null) "Rate added" else "Rate changed — saved in history", Toast.LENGTH_SHORT).show()
                dlg.dismiss(); render()
            }
            val clashes = Exchange.rates(ctx).filter { it != old && it.from == "USD" &&
                new.min <= (if (it.max > 0) it.max else Double.MAX_VALUE) && (if (new.max > 0) new.max else Double.MAX_VALUE) >= it.min }
            if (clashes.isEmpty()) { save(); return@setOnClickListener }
            // Same range already has a rate: ask to replace it instead of silently refusing.
            MaterialAlertDialogBuilder(ctx)
                .setTitle("Range already has a rate")
                .setMessage("This overlaps:\n" + clashes.joinToString("\n") { "• " + it.label() } + "\n\nReplace with the new rate?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Replace") { _, _ -> clashes.forEach { Exchange.deleteRate(ctx, it) }; save() }
                .show()
        }
    }
}
