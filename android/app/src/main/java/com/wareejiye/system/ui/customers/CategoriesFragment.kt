package com.wareejiye.system.ui.customers

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.wareejiye.system.R
import com.wareejiye.system.data.CustomerCategories
import com.wareejiye.system.data.Exchange
import com.wareejiye.system.ui.SoDialog
import com.wareejiye.system.ui.common.ListHeader

/**
 * Customers → Category: the customer categories. + adds one, the pencil renames it, the bin deletes it. The same list
 * is used by the Exchange rates screen (each category has its own rates) and by the Category dropdown in Add / Edit
 * customer.
 */
class CategoriesFragment : Fragment() {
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
        ListHeader.attach(this, view, "CATEGORIES", onRefresh = { render() }, onQuery = { })
        view.findViewById<View>(R.id.listHeader)?.let { h ->
            h.findViewById<View>(R.id.btnFilter)?.visibility = View.GONE
            h.findViewById<View>(R.id.btnRefresh)?.visibility = View.GONE
        }
        view.findViewById<View>(R.id.fab).setOnClickListener { nameDialog(null) }
        render()
    }

    override fun onResume() { super.onResume(); if (::list.isInitialized) render() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(requireContext(), id)
    private fun text(t: String, sp: Float, colorId: Int, bold: Boolean = false) = TextView(requireContext()).apply {
        text = t; textSize = sp; setTextColor(color(colorId)); if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun render() {
        val ctx = requireContext()
        list.removeAllViews()
        list.addView(text("Each category has its own exchange rates (Exchange rates). Choose a customer's category in Add / Edit customer.",
            13f, R.color.hage_on_surface_variant).apply { setPadding(dp(4), dp(4), dp(4), dp(12)) })
        val counts = CustomerCategories.counts(ctx)
        CustomerCategories.all(ctx).forEachIndexed { i, name ->
            val isDefault = i == 0
            val rates = Exchange.rates(ctx, name)
            val usd = rates.count { it.from == "USD" }
            val slsh = rates.count { it.from == "SLSH" }
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(6), dp(14))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(color(R.color.hage_card)); cornerRadius = dp(16).toFloat(); setStroke(dp(1), color(R.color.hage_card_stroke))
                }
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                        addView(text(name, 16f, R.color.hage_on_surface, bold = true))
                        if (isDefault) addView(text("Default", 11f, R.color.hage_primary, bold = true).apply {
                            setPadding(dp(8), dp(2), dp(8), dp(2))
                            background = android.graphics.drawable.GradientDrawable().apply {
                                setColor((color(R.color.hage_primary) and 0x00FFFFFF) or 0x22000000); cornerRadius = dp(10).toFloat()
                            }
                        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
                    })
                    val who = if (isDefault) "Every customer not in another category" else "${counts[name] ?: 0} customers"
                    addView(text(who, 13f, R.color.hage_on_surface_variant).apply { setPadding(0, dp(3), 0, 0) })
                    addView(text(if (usd + slsh == 0) "No rates yet" + (if (isDefault) "" else " — uses the ${CustomerCategories.default(ctx)} rates")
                        else "Rates: $usd dollar · $slsh shilling", 12f, R.color.hage_muted).apply { setPadding(0, dp(2), 0, 0) })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(icon(android.R.drawable.ic_menu_edit, "Edit", R.color.hage_muted) { nameDialog(name) })
                if (!isDefault) addView(icon(android.R.drawable.ic_menu_delete, "Delete", R.color.status_failed) { confirmDelete(name) })
            }
            list.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }
    }

    private fun icon(res: Int, desc: String, colorId: Int, onClick: () -> Unit) = ImageButton(requireContext()).apply {
        setImageResource(res); contentDescription = desc; background = null
        setColorFilter(color(colorId)); setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
    }

    /** Add ([old] null) or rename a category; its customers and rates move with a rename. */
    private fun nameDialog(old: String?) {
        val ctx = requireContext()
        val input = TextInputLayout(ctx).apply {
            hint = "Category name"
            addView(TextInputEditText(context).apply { setText(old.orEmpty()); setSingleLine() })
        }
        val dlg = SoDialog(ctx).setTitle(if (old == null) "New category" else "Edit category")
            .setView(LinearLayout(ctx).apply { setPadding(dp(20), dp(4), dp(20), 0); addView(input) })
            .setNegativeButton("Cancel", null).setPositiveButton("Save", null).show()
        dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val name = input.editText?.text?.toString().orEmpty().trim()
            val err = if (old == null) CustomerCategories.add(ctx, name) else CustomerCategories.rename(ctx, old, name)
            if (err != null) { input.error = err; return@setOnClickListener }
            Toast.makeText(ctx, if (old == null) "Category added" else "Category saved", Toast.LENGTH_SHORT).show()
            dlg.dismiss(); render()
        }
    }

    private fun confirmDelete(name: String) {
        val ctx = requireContext()
        SoDialog(ctx).setTitle("Delete category?")
            .setMessage("'$name' is removed with its rates. Its customers go back to '${CustomerCategories.default(ctx)}'.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ -> CustomerCategories.delete(ctx, name); render() }
            .show()
    }
}
