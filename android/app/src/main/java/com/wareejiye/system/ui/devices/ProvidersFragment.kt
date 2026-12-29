package com.wareejiye.system.ui.devices

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.wareejiye.system.R
import com.wareejiye.system.data.Providers
import com.wareejiye.system.ui.common.ListHeader
import java.time.Instant
import java.time.ZoneId

/**
 * Provider numbers: your own numbers that top up the main number when its balance runs low.
 * Money they send is logged as a top-up here — never a customer order and never paid out.
 */
class ProvidersFragment : Fragment() {
    private lateinit var list: LinearLayout

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = inflater.inflate(R.layout.layout_fab_host, container, false)
        val scroll = androidx.core.widget.NestedScrollView(requireContext())
        list = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(4), dp(12), dp(90)) }
        scroll.addView(list)
        root.findViewById<ViewGroup>(R.id.contentContainer).addView(scroll)
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        ListHeader.attach(this, view, "PROVIDER NUMBERS", onRefresh = { render() }, onQuery = { })
        view.findViewById<View>(R.id.listHeader)?.let { h ->
            h.findViewById<View>(R.id.btnFilter)?.visibility = View.GONE
            h.findViewById<View>(R.id.btnRefresh)?.visibility = View.GONE
        }
        view.findViewById<View>(R.id.fab).setOnClickListener { edit(null) }
        render()
    }

    override fun onResume() { super.onResume(); if (::list.isInitialized) render() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(requireContext(), id)
    private fun money(a: Double, cur: String) = if (cur.equals("USD", true)) "$" + "%,.2f".format(a) else "SLSH " + "%,.0f".format(a)

    private fun render() {
        val ctx = requireContext()
        list.removeAllViews()
        list.addView(text("Numbers you use to top up the main number. Money they send is a top-up: it is not a customer order and is not paid out.", 13f, R.color.hage_on_surface_variant).apply {
            setPadding(dp(4), dp(4), dp(4), dp(12))
        })
        val providers = Providers.all(ctx)
        val tops = Providers.topUps(ctx)
        val today = java.time.LocalDate.now()
        if (providers.isEmpty()) list.addView(text("No provider numbers yet. Tap + to add one.", 15f, R.color.hage_on_surface_variant).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(40), 0, dp(40))
        })
        providers.forEach { p ->
            val mine = tops.filter { Providers.key(it.phone) == Providers.key(p.phone) }
            val todayTops = mine.filter { runCatching { Instant.parse(it.at).atZone(ZoneId.systemDefault()).toLocalDate() == today }.getOrDefault(false) }
            val todayText = todayTops.groupBy { it.currency.uppercase() }.map { (c, l) -> money(l.sumOf { it.amount }, c) }.joinToString(" · ").ifBlank { "—" }
            val last = mine.firstOrNull()?.let { t ->
                "${money(t.amount, t.currency)} · " + runCatching {
                    Instant.parse(t.at).atZone(ZoneId.systemDefault()).toLocalDateTime().toString().replace('T', ' ').take(16) }.getOrDefault("")
            } ?: "No top-up yet"
            val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(16), dp(18), dp(16)) }
            body.addView(text(p.phone, 18f, R.color.hage_primary).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) })
            body.addView(text(p.name.ifBlank { "Provider" }, 14f, R.color.hage_on_surface_variant))
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0) }
            row.addView(field("Topped up today", todayText), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(field("Last top-up", last), LinearLayout.LayoutParams(0, -2, 1f))
            body.addView(row)
            val card = MaterialCardView(ctx).apply {
                radius = dp(16).toFloat(); cardElevation = 0f
                setCardBackgroundColor(color(R.color.hage_card)); strokeColor = color(R.color.hage_card_stroke); strokeWidth = dp(1)
                addView(body)
                setOnClickListener { edit(p) }
                setOnLongClickListener { confirmDelete(p); true }
            }
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
    }

    private fun text(s: String, size: Float, c: Int) = TextView(requireContext()).apply { text = s; textSize = size; setTextColor(color(c)) }
    private fun field(label: String, value: String) = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(label, 12f, R.color.hage_on_surface_variant))
        addView(text(value, 15f, R.color.hage_on_surface).apply { setPadding(0, dp(2), dp(8), 0) })
    }

    private fun edit(old: Providers.Provider?) {
        val ctx = requireContext()
        fun input(hint: String, v: String, type: Int) = TextInputLayout(ctx).apply {
            this.hint = hint
            addView(TextInputEditText(context).apply { setText(v); inputType = type })
        }
        val phone = input("Provider number", old?.phone.orEmpty(), InputType.TYPE_CLASS_PHONE)
        val name = input("Name (optional)", old?.name.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            addView(phone); addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }) }
        val d = com.wareejiye.system.ui.SoDialog(ctx)
            .setTitle(if (old == null) "Add provider number" else "Edit provider number")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create()
        d.setOnShowListener {
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val p = phone.editText?.text?.toString().orEmpty().filter { it.isDigit() }
                if (p.length < 7) { phone.error = "Enter the number"; return@setOnClickListener }
                Providers.put(ctx, Providers.Provider(p, name.editText?.text?.toString().orEmpty().trim()), old)
                d.dismiss(); render()
            }
        }
        d.show()
    }

    private fun confirmDelete(p: Providers.Provider) {
        com.wareejiye.system.ui.SoDialog(requireContext())
            .setTitle("Remove ${p.phone}?")
            .setMessage("Money from this number will count as a customer order again.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ -> Providers.remove(requireContext(), p); render() }
            .show()
    }
}
