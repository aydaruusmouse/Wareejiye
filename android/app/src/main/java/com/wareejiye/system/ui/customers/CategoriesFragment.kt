package com.wareejiye.system.ui.customers

import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.textfield.TextInputEditText
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.Exchange
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.ui.common.ListHeader
import kotlinx.coroutines.launch

/** Customers → Categories tab: create / rename / delete customer rate categories (rates set in Exchange rates). */
class CategoriesFragment : Fragment(R.layout.layout_fab_host) {
    private val repo by lazy { HageRepository((requireActivity().application as HageApplication).db) }
    private lateinit var container: LinearLayout

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // contentContainer is a FrameLayout — put a scrolling vertical list inside it.
        val host = view.findViewById<ViewGroup>(R.id.contentContainer)
        container = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(90)) }
        host.addView(androidx.core.widget.NestedScrollView(requireContext()).apply {
            isFillViewport = true; addView(container)
        }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        ListHeader.attach(this, view, "CATEGORIES", onRefresh = { render() }, onQuery = {})
        view.findViewById<FloatingActionButton>(R.id.fab).setOnClickListener { addDialog() }
        render()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun c(id: Int) = ContextCompat.getColor(requireContext(), id)
    private fun dlg() = MaterialAlertDialogBuilder(requireContext())
    private fun toast(m: String) = android.widget.Toast.makeText(requireContext(), m, android.widget.Toast.LENGTH_SHORT).show()

    private fun render() {
        val ctx = requireContext()
        container.removeAllViews()
        container.addView(TextView(ctx).apply {
            text = "Each category can have its own exchange rates — set them in Exchange rates. Customers are put in a category when you add or edit them."
            setTextColor(c(R.color.hage_muted)); textSize = 13f; setPadding(dp(20), dp(14), dp(20), dp(8))
        })
        Exchange.categories(ctx).forEach { key ->
            val isDefault = key.equals(Exchange.DEFAULT_CATEGORY, true)
            val label = Exchange.categoryLabel(ctx, key)
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat(); setColor(c(R.color.hage_card)); setStroke(dp(1), c(R.color.hage_card_stroke))
                }
                setPadding(dp(16), dp(14), dp(8), dp(14))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(ctx).apply { text = label; textSize = 15f; setTextColor(c(R.color.hage_on_surface)); setTypeface(typeface, android.graphics.Typeface.BOLD) })
                    if (isDefault) addView(TextView(ctx).apply { text = "Base rate · can be renamed, not removed"; textSize = 12f; setTextColor(c(R.color.hage_muted)) })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(iconBtn(android.R.drawable.ic_menu_edit, "Rename") { renameDialog(key) })      // default is renameable
                if (!isDefault) addView(iconBtn(android.R.drawable.ic_menu_delete, "Delete") { deleteConfirm(key) })
            }
            container.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(16); rightMargin = dp(16); topMargin = dp(8)
            })
        }
    }

    private fun iconBtn(icon: Int, desc: String, onClick: () -> Unit) = android.widget.ImageButton(requireContext()).apply {
        setImageResource(icon); contentDescription = desc; background = null
        imageTintList = android.content.res.ColorStateList.valueOf(c(R.color.hage_muted))
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        setOnClickListener { onClick() }
    }

    private fun input(prefill: String = "") = TextInputEditText(requireContext()).apply {
        hint = "e.g. VIP, Wholesale"; setText(prefill); setPadding(dp(20), dp(16), dp(20), dp(8))
    }

    private fun addDialog() {
        val ctx = requireContext(); val field = input()
        dlg().setTitle("New category").setView(field).setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ ->
                val n = field.text?.toString()?.trim().orEmpty()
                if (Exchange.addCategory(ctx, n)) { toast("“$n” added — set its rates in Exchange rates"); render() }
                else toast("Enter a new, unique name")
            }.show()
    }

    private fun renameDialog(oldKey: String) {
        val ctx = requireContext()
        val isDefault = oldKey.equals(Exchange.DEFAULT_CATEGORY, true)
        val field = input(Exchange.categoryLabel(ctx, oldKey))
        dlg().setTitle("Rename “${Exchange.categoryLabel(ctx, oldKey)}”").setView(field).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val n = field.text?.toString()?.trim().orEmpty()
                if (Exchange.renameCategory(ctx, oldKey, n)) {
                    // The base keeps its key "Default" (no customer move); others change key, so move their customers.
                    if (isDefault) render() else viewLifecycleOwner.lifecycleScope.launch { repo.setCategoryForCustomers(oldKey, n); render() }
                    toast("Renamed to “$n”")
                } else toast("Enter a new, unique name")
            }.show()
    }

    private fun deleteConfirm(name: String) {
        val ctx = requireContext()
        dlg().setTitle("Delete “$name”?")
            .setMessage("Its rates are removed and customers in it move to Default.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                Exchange.deleteCategory(ctx, name)
                viewLifecycleOwner.lifecycleScope.launch { repo.setCategoryForCustomers(name, Exchange.DEFAULT_CATEGORY); render() }
                toast("“$name” deleted")
            }.show()
    }
}
