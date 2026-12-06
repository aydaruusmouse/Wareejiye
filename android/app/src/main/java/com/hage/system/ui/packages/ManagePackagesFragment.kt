package com.hage.system.ui.packages

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.hage.system.HageApplication
import com.hage.system.R
import com.hage.system.data.HageRepository
import com.hage.system.data.PriceEntryEntity
import com.hage.system.data.SeedData
import com.hage.system.databinding.ItemPackageBinding
import com.hage.system.databinding.LayoutSectionHeaderBinding
import com.hage.system.ui.StatusColors
import com.hage.system.ui.common.DetailRow
import com.hage.system.ui.common.DetailSheet
import com.hage.system.ui.formatMoney
import com.hage.system.ussd.OperatorPrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Manage Packages (admin setup, done before operations): every bundle the system can send and the exact
 * price a customer must pay for it. Module A validates payments against the enabled entries here.
 */
class ManagePackagesFragment : Fragment(R.layout.layout_fab_host) {
    private lateinit var repo: HageRepository
    private val adapter = Adapter()
    private var serviceFilter: String? = null
    private lateinit var header: LayoutSectionHeaderBinding

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        repo = HageRepository((requireActivity().application as HageApplication).db)

        val column = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
        header = LayoutSectionHeaderBinding.inflate(layoutInflater, column, true)
        header.sectionTitle.text = "Manage Packages"
        header.btnRefresh.setOnClickListener { reload() }
        header.btnFilter.setOnClickListener { showFilter() }
        column.addView(com.google.android.material.button.MaterialButton(requireContext(), null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Categories"
            isAllCaps = false; textSize = 13f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(48, 8, 48, 8) }
            setOnClickListener { showCategories() }
        })
        column.addView(RecyclerView(requireContext()).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@ManagePackagesFragment.adapter
            setPadding(48, 0, 48, 240)
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        })
        view.findViewById<ViewGroup>(R.id.contentContainer).addView(column)
        view.findViewById<FloatingActionButton>(R.id.fab).setOnClickListener { showForm(null) }

        adapter.onToggle = { pkg, enabled ->
            viewLifecycleOwner.lifecycleScope.launch {
                repo.togglePrice(pkg.id, enabled)
                refresh()
            }
        }
        adapter.onClick = { showDetail(it) }

        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                refresh()
                delay(3000)
            }
        }
    }

    private fun reload() {
        viewLifecycleOwner.lifecycleScope.launch { refresh() }
    }

    private suspend fun refresh() {
        val all = repo.allPrices()
        adapter.catNames = com.hage.system.data.Categories.all(requireContext(), all)
        adapter.items = serviceFilter?.let { f -> all.filter { it.service == f } } ?: all
        adapter.notifyDataSetChanged()
        header.sectionTitle.text = serviceFilter?.let { "Manage Packages · $it" } ?: "Manage Packages"
    }

    private fun showFilter() {
        viewLifecycleOwner.lifecycleScope.launch {
            val services = listOf("All services") + repo.allPrices().map { it.service }.distinct().sorted()
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Filter by service")
                .setItems(services.toTypedArray()) { _, which ->
                    serviceFilter = if (which == 0) null else services[which]
                    reload()
                }
                .show()
        }
    }

    private fun showDetail(pkg: PriceEntryEntity) {
        DetailSheet.newInstance(
            title = com.hage.system.ussd.OperatorPrefs.DEFAULT_BUSINESS,
            status = if (pkg.enabled) "Active" else "Disabled",
            rows = listOf(
                DetailRow("Provider", pkg.provider),
                DetailRow("Service", com.hage.system.data.Categories.codeOf(pkg).let { c ->
                    com.hage.system.data.Categories.all(requireContext(), listOf(pkg))[c] } ?: pkg.service),
                DetailRow("Bundle name", pkg.service),
                DetailRow("Price", com.hage.system.ui.formatSlsh(pkg.amount)),
                DetailRow("Data", formatMoney(pkg.data_cost)),
                DetailRow("Auto Send", if (pkg.auto_send) "Yes" else "No — operator sends manually"),
                DetailRow("USSD service code", pkg.ussd_service_code)
            ),
            actions = listOf("Delete", "Edit"),
            destructive = setOf(0)
        ).apply {
            onAction = { which -> if (which == 0) confirmDelete(pkg) else showForm(pkg) }
        }.show(parentFragmentManager, "package_detail")
    }

    private fun confirmDelete(pkg: PriceEntryEntity) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Delete package?")
            .setMessage(
                "${pkg.service} at ${com.hage.system.ui.formatSlsh(pkg.amount)} will be removed. Payments of this amount for " +
                    "${pkg.service} will no longer match a package and will become Invalid."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    repo.deletePrice(pkg.id)
                    refresh()
                }
            }
            .show()
    }

    private fun showForm(existing: PriceEntryEntity?) {
        viewLifecycleOwner.lifecycleScope.launch {
            val prices = repo.allPrices()
            val businesses = (listOf(OperatorPrefs(requireContext()).business) + prices.map { it.business })
                .filter { it.isNotBlank() }.distinct()
            // Providers are the registered SIMs.
            val providers = repo.allSimRoutes().map { it.sim_no }.filter { it.isNotBlank() }.distinct()
            // Categories configured in Settings, plus any service already used by a package.
            val services = (OperatorPrefs(requireContext()).serviceCategories + prices.map { it.service })
                .filter { it.isNotBlank() }.distinct()

            PackageFormDialog.newInstance(
                existing = existing?.let {
                    PackageInput(it.business, it.provider, it.service, it.auto_send, it.amount, it.data_cost, it.ussd_service_code, it.bundle_value, it.min_amount, it.max_amount)
                },
                businesses = businesses,
                providers = providers,
                services = services
            ).apply {
                onSave = { input -> save(existing, input) }
            }.show(parentFragmentManager, "package_form")
        }
    }

    private fun save(existing: PriceEntryEntity?, input: PackageInput) {
        viewLifecycleOwner.lifecycleScope.launch {
            // Each price point is its own package; two entries with the same service + price would make matching ambiguous.
            val clash = repo.allPrices().any {
                it.id != existing?.id && it.service.equals(input.service, true) &&
                    it.provider.equals(input.provider, true) && it.amount == input.price
            }
            if (clash) {
                Toast.makeText(requireContext(), "${input.service} at ${com.hage.system.ui.formatSlsh(input.price)} already exists", Toast.LENGTH_LONG).show()
                return@launch
            }
            // Reuse the USSD code of the same service when none was entered.
            val ussd = input.ussdCode.ifBlank {
                repo.allPrices().firstOrNull { it.service == input.service }?.ussd_service_code.orEmpty()
            }
            repo.savePrice(
                PriceEntryEntity(
                    id = existing?.id ?: SeedData.newId(),
                    amount = input.price,
                    service = input.service,
                    provider = input.provider,
                    data_cost = input.data,
                    bundle_value = input.bundleValue,
                    min_amount = input.minAmount,
                    max_amount = input.maxAmount,
                    ussd_service_code = ussd,
                    enabled = existing?.enabled ?: true,
                    auto_send = input.autoSend,
                    business = com.hage.system.ussd.OperatorPrefs.DEFAULT_BUSINESS
                )
            )
            Toast.makeText(requireContext(), if (existing == null) "Package added" else "Package updated", Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    /** Category list: one row per category (name, USSD code, bundle count, chevron) and an Add button. */
    private fun showCategories() {
        viewLifecycleOwner.lifecycleScope.launch {
            val ctx = requireContext()
            val d = resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()
            val prices = repo.allPrices()
            val C = com.hage.system.data.Categories
            val cats = C.all(ctx, prices)
            var dialog: androidx.appcompat.app.AlertDialog? = null
            val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(4)) }
            cats.forEach { (code, name) ->
                val count = prices.count { C.codeOf(it) == code }
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_card); setPadding(dp(14), dp(10), dp(10), dp(10))
                    isClickable = true; isFocusable = true
                    foreground = androidx.core.content.ContextCompat.getDrawable(ctx, android.R.drawable.list_selector_background)
                    setOnClickListener { dialog?.dismiss(); editCategory(code, name) }
                }
                row.addView(TextView(ctx).apply {
                    text = name.take(1).uppercase(); textSize = 15f; gravity = android.view.Gravity.CENTER
                    setTypeface(typeface, android.graphics.Typeface.BOLD); setTextColor(ctx.getColor(R.color.hage_primary))
                    setBackgroundResource(R.drawable.bg_card)
                }, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(12) })
                val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                texts.addView(TextView(ctx).apply { text = name; textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD); setTextColor(ctx.getColor(R.color.hage_on_surface)) })
                texts.addView(TextView(ctx).apply { text = "USSD *$code#  ·  $count bundle" + (if (count == 1) "" else "s"); textSize = 12f; setTextColor(ctx.getColor(R.color.hage_muted)) })
                row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(TextView(ctx).apply { text = "›"; textSize = 22f; setTextColor(ctx.getColor(R.color.hage_muted)) })
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
            if (cats.isEmpty()) list.addView(TextView(ctx).apply { text = "No categories yet"; setTextColor(ctx.getColor(R.color.hage_muted)); setPadding(0, dp(12), 0, dp(12)) })
            dialog = MaterialAlertDialogBuilder(ctx)
                .setTitle("Package categories")
                .setView(android.widget.ScrollView(ctx).apply { addView(list) })
                .setPositiveButton("＋ Add category") { _, _ -> editCategory(null, null) }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun editCategory(code: String?, name: String?) {
        val ctx = requireContext()
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(56, 16, 56, 0) }
        val nameIn = android.widget.EditText(ctx).apply { hint = "Name (e.g. Casri)"; setText(name.orEmpty()) }
        val codeIn = android.widget.EditText(ctx).apply {
            hint = "USSD code (e.g. 134)"; setText(code.orEmpty()); inputType = android.text.InputType.TYPE_CLASS_NUMBER
            isEnabled = code == null
        }
        box.addView(nameIn); box.addView(codeIn)
        box.addView(TextView(ctx).apply {
            textSize = 12f
            text = "Bundles join a category through their USSD code: a package dialled as *134*{RECHARGE}*…# is in category 134."
        })
        com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle(if (code == null) "New category" else "Category *$code#")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val c = codeIn.text.toString().filter { it.isDigit() }
                val n = nameIn.text.toString().trim()
                if (c.isEmpty() || n.isEmpty()) { android.widget.Toast.makeText(ctx, "Enter a name and a USSD code", android.widget.Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                com.hage.system.data.Categories.save(ctx, c, n); reload()
            }.show()
    }


    private class Adapter : RecyclerView.Adapter<Adapter.VH>() {
        var catNames: Map<String, String> = emptyMap()
        var items = listOf<PriceEntryEntity>()
        var onToggle: (PriceEntryEntity, Boolean) -> Unit = { _, _ -> }
        var onClick: (PriceEntryEntity) -> Unit = {}

        class VH(val binding: ItemPackageBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemPackageBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val p = items[position]
            val b = holder.binding
            b.textTitle.text = com.hage.system.ussd.OperatorPrefs.DEFAULT_BUSINESS
            b.textProvider.text = p.provider
            b.textService.text = com.hage.system.data.Categories.codeOf(p).let { catNames[it] } ?: p.service
            b.textPrice.text = com.hage.system.ui.formatSlsh(p.amount)
            b.textData.text = formatMoney(p.data_cost)
            b.textAutoSend.visibility = View.GONE
            b.switchEnabled.setOnCheckedChangeListener(null)
            b.switchEnabled.isChecked = p.enabled
            b.switchEnabled.text = if (p.enabled) "Active" else "Inactive"
            b.switchEnabled.setTextColor(if (p.enabled) 0xFF1B8A3A.toInt() else 0xFF9E9E9E.toInt())
            b.switchEnabled.setOnCheckedChangeListener { _, checked -> onToggle(p, checked) }
            b.root.alpha = if (p.enabled) 1f else 0.6f
            b.root.setOnClickListener { onClick(p) }
        }

        private fun setPill(view: TextView, autoSend: Boolean) {
            view.text = if (autoSend) "AUTO" else "MANUAL"
            StatusColors.applyChip(view, if (autoSend) "Successful" else "Pending")
        }
    }
}
