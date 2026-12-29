package com.wareejiye.system.ui.customers

import com.wareejiye.system.ui.common.ListHeader
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.CustomerEntity
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.databinding.FragmentCustomersBinding
import com.wareejiye.system.ui.common.DetailRow
import com.wareejiye.system.ui.common.DetailSheet
import com.wareejiye.system.ui.dialogs.DialogForms
import com.wareejiye.system.ui.formatTime
import com.wareejiye.system.ussd.OperatorPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CustomersFragment : Fragment(R.layout.layout_fab_host) {
    private lateinit var adapter: CustomerAdapter
    private lateinit var repo: HageRepository
    private var query = ""
    private var shown = PAGE
    private val footer = PageFooter { shown += PAGE; viewLifecycleOwner.lifecycleScope.launch { refresh() } }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        repo = HageRepository((requireActivity().application as HageApplication).db)
        adapter = CustomerAdapter(
            onClick = { c -> showDetail(c) },
            onLongPress = { c -> showOptions(c) },
            onAutoSend = { pkg, on ->
                viewLifecycleOwner.lifecycleScope.launch {
                    repo.saveCustomerPackage(pkg.copy(auto_send = on)); refresh()
                }
            }
        )
        val recycler = androidx.recyclerview.widget.RecyclerView(requireContext()).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = androidx.recyclerview.widget.ConcatAdapter(this@CustomersFragment.adapter, footer)
            setPadding(30, 12, 30, 120)
            clipToPadding = false
        }
        view.findViewById<ViewGroup>(R.id.contentContainer).addView(recycler)
        ListHeader.attach(this, view, "CUSTOMERS",
            onRefresh = { viewLifecycleOwner.lifecycleScope.launch { refresh() } },
            onQuery = { q -> query = q; shown = PAGE; viewLifecycleOwner.lifecycleScope.launch { refresh() } })
        view.findViewById<FloatingActionButton>(R.id.fab).setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                DialogForms.addCustomer(repo, packageChoices(), providerChoices()) {
                    viewLifecycleOwner.lifecycleScope.launch { refresh() }
                }.show(parentFragmentManager, "add_customer")
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            runCatching { repo.backfillExchangeCustomers() }   // senders of earlier orders (incl. cancelled) become customers
            while (isActive) {
                refresh()
                delay(3000)
            }
        }
    }

    /** Customer detail sheet: Sender, Recharge, Status, Notes, Date & Time, with Edit (and Deactivate). */
    private fun showDetail(c: CustomerEntity) {
        val acts = if (c.balance > 0 || adapter.wallets[c.phone] != null) listOf("Block", "Edit", "Refund balance", "Category") else listOf("Block", "Edit", "Category")
        DetailSheet.newInstance(
            title = c.name?.takeIf { it.isNotBlank() } ?: OperatorPrefs.DEFAULT_BUSINESS,
            status = c.status,
            rows = listOf(
                DetailRow("Sender", c.phone, copyable = true),
                DetailRow("Receive number", c.recharge_number, copyable = true),
                DetailRow("Status", c.status),
                DetailRow("Category", com.wareejiye.system.data.CustomerCategories.of(requireContext(), c.phone)),
                DetailRow("Wallet", adapter.wallets[c.phone]?.let { kept -> if (c.balance != 0.0) "$kept · SLSH " + "%,.0f".format(c.balance) else kept } ?: when {
                    c.balance > 0 -> "SLSH " + "%,.0f".format(c.balance)
                    c.balance < 0 -> "Owes SLSH " + "%,.0f".format(-c.balance)
                    else -> "SLSH 0"
                }),
                DetailRow("Notes", c.notes),
                DetailRow("Date & Time", formatTime(c.created_at))
            ),
            // Customers can't be deleted from the app — only blocked (and unblocked from the Blocked tab).
            actions = acts,
            destructive = setOf(0)
        ).apply {
            onAction = { which ->
                val host = this@CustomersFragment
                val label = acts.getOrNull(which)
                when {
                    label == "Category" -> host.chooseCategory(c)
                    which == 0 -> host.confirmDeactivate(c)
                    which == 2 -> host.confirmClearBalance(c)
                    else -> host.viewLifecycleOwner.lifecycleScope.launch {
                        // Scope to this screen, not the (already dismissed) detail sheet.
                        val pkg = adapter.packageFor(c.phone)
                        val choices = packageChoices()
                        // Pre-select the exact package the customer has (same service + price).
                        val all = repo.allPrices()
                        val current = (all.firstOrNull { pkg != null && it.service == pkg.service && it.amount == pkg.price }
                            ?: all.firstOrNull { pkg != null && it.service == pkg.service })
                            ?.let { p -> com.wareejiye.system.data.Categories.codeOf(p) }
                            ?.let { code -> com.wareejiye.system.data.Categories.all(host.requireContext(), all)[code] }
                            ?.takeIf { it in choices.keys }.orEmpty()
                        DialogForms.editCustomer(repo, c, current, pkg?.provider.orEmpty(), pkg?.auto_send ?: true, choices, providerChoices()) {
                            host.viewLifecycleOwner.lifecycleScope.launch { refresh() }
                        }.show(host.parentFragmentManager, "edit_customer")
                    }
                }
            }
        }.show(parentFragmentManager, "customer_detail")
    }

    /**
     * Refund everything held for the customer, from the receiving number with the send steps in Settings
     * (normal number or merchant): money kept from exchange orders goes back through the order refund
     * (waits for ZAAD's SMS), and the old Shilling wallet through WalletRefund.
     */
    private fun confirmClearBalance(c: CustomerEntity) {
        viewLifecycleOwner.lifecycleScope.launch {
            val app = requireActivity().application as com.wareejiye.system.HageApplication
            val ctx = requireContext().applicationContext
            val kept = app.db.transactionDao().getByStatus("Pending").filter {
                it.service == com.wareejiye.system.data.SERVICE_EXCHANGE && it.hold_reason == com.wareejiye.system.data.HOLD_BELOW_MIN &&
                    it.sender == c.phone
            }
            val ex = com.wareejiye.system.data.Exchange
            val parts = kept.groupBy { it.currency }.map { (cur, l) -> ex.money(l.sumOf { it.price }, cur) } +
                listOfNotNull(c.balance.takeIf { it > 0 }?.let { "SLSH " + "%,.0f".format(it) })
            if (parts.isEmpty()) return@launch
            val type = com.wareejiye.system.data.Wallets.receiveType(ctx)
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Refund balance of ${c.phone}?")
                .setMessage("Send " + parts.joinToString(" + ") + " back to ${c.phone} from the receiving number " +
                    "(${com.wareejiye.system.data.Wallets.label(type)}, using its send steps in Settings). " +
                    "The balance becomes 0 when ZAAD's SMS confirms the refund.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Refund balance") { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        kept.forEach { repo.cancelExchange(it.id, "refund") }   // the exchange engine sends these
                        val msg = if (c.balance > 0) {
                            android.widget.Toast.makeText(ctx, "Dialling ZAAD refund…", android.widget.Toast.LENGTH_SHORT).show()
                            val r = com.wareejiye.system.moduleB.WalletRefund.refund(ctx, app.db, c.phone)
                            if (r.ok) "✓ ${r.message}" else "Refund not done: ${r.message}"
                        } else "Refund queued — sent from the receiving number"
                        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                        if (isAdded) refresh()
                    }
                }
                .show()
        }
    }

    private fun confirmDeactivate(c: CustomerEntity) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Block ${c.phone}?")
            .setMessage("The customer moves to Blocked Customers. Their next payment becomes a Blocked transaction and no bundle is sent.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Block") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        repo.deactivateCustomer(c.id, OperatorPrefs(requireContext()).displayName)
                    }
                    refresh()
                }
            }
            .show()
    }

    /**
     * Package categories (Casri Bundle *134#, Dhamays Unlimited *137#, VIP bundle *136# …): label -> id of the category's
     * cheapest bundle (shilling first). The amount the customer pays later picks the exact bundle inside the category.
     */
    private suspend fun packageChoices(): Map<String, String> {
        val all = repo.allPrices()
        val on = all.filter { it.enabled }
        val C = com.wareejiye.system.data.Categories
        return C.active(requireContext(), all).entries.mapNotNull { (code, name) ->
            val b = C.cheapest(on, code, 1000.0) ?: C.cheapest(on, code, 1.0)
                ?: all.filter { C.codeOf(it) == code }.minByOrNull { it.amount } ?: return@mapNotNull null
            C.label(code, name) to b.id
        }.toMap()
    }

    /** Providers are the registered SIM numbers. */
    private suspend fun providerChoices(): List<String> =
        repo.allSimRoutes().map { it.sim_no }.filter { it.isNotBlank() }.distinct()

    private fun confirmDelete(c: CustomerEntity) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Delete ${c.phone}?")
            .setMessage("The customer and their package are removed. Their next payment will need manual assignment.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        adapter.packageFor(c.phone)?.let { repo.deleteCustomerPackage(it.id) }
                        repo.deleteCustomer(c.id)
                    }
                    refresh()
                }
            }
            .show()
    }

    /** Move the customer to another category (each category has its own exchange rates). */
    private fun chooseCategory(c: CustomerEntity) {
        val ctx = requireContext()
        val cc = com.wareejiye.system.data.CustomerCategories
        val cats = cc.all(ctx)
        val now = cats.indexOf(cc.of(ctx, c.phone)).coerceAtLeast(0)
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Category for ${c.name?.takeIf { it.isNotBlank() } ?: c.phone}")
            .setSingleChoiceItems(cats.toTypedArray(), now) { d, w ->
                cc.set(ctx, c.phone, cats[w])
                android.widget.Toast.makeText(ctx, "${c.phone} → ${cats[w]} (its rates apply from the next payment)", android.widget.Toast.LENGTH_SHORT).show()
                d.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showOptions(c: CustomerEntity) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(c.name ?: c.phone)
            .setItems(arrayOf("Block (move to Blocked)")) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        repo.deactivateCustomer(c.id, OperatorPrefs(requireContext()).displayName)
                    }
                    refresh()
                }
            }
            .show()
    }

    // Inactive customers live on the Blocked Customers tab.
    private suspend fun refresh() {
        val rows = repo.customerRows().filter { (c, p) -> ListHeader.matches(c, query) || (p != null && ListHeader.matches(p, query)) }
            .sortedByDescending { it.first.created_at }   // newest customers first
        val prices = repo.allPrices()
        val ctx = requireContext()
        adapter.categoryOf = { p -> com.wareejiye.system.data.Categories.nameFor(ctx, prices, p.service, p.price) }
        adapter.packages = rows.mapNotNull { (c, p) -> p?.let { c.phone to it } }.toMap()
        // Money kept for each sender: exchange orders held in their balance (below minimum, or cancelled → keep).
        val db = (requireActivity().application as com.wareejiye.system.HageApplication).db
        val newWallets = db.transactionDao().getByStatus("Pending")
            .filter { it.service == com.wareejiye.system.data.SERVICE_EXCHANGE && it.hold_reason == com.wareejiye.system.data.HOLD_BELOW_MIN }
            .groupBy { it.sender }
            .mapValues { (_, txs) -> txs.groupBy { it.currency }.entries.sortedBy { if (it.key == "USD") 0 else 1 }
                .joinToString(" · ") { (cur, l) -> com.wareejiye.system.data.Exchange.money(l.sumOf { it.price }, cur) } }
        val changed = newWallets != adapter.wallets
        adapter.wallets = newWallets
        adapter.submitList(rows.take(shown).map { it.first })
        if (changed) adapter.notifyDataSetChanged()
        footer.update(minOf(shown, rows.size), rows.size)
    }

    companion object { const val PAGE = 10 }

    /** "10 / 429" and a Load more button under the list. */
    private class PageFooter(val onMore: () -> Unit) : androidx.recyclerview.widget.RecyclerView.Adapter<PageFooter.VH>() {
        private var showing = 0; private var total = 0
        class VH(v: android.widget.LinearLayout) : androidx.recyclerview.widget.RecyclerView.ViewHolder(v)
        fun update(showing: Int, total: Int) { this.showing = showing; this.total = total; notifyItemChanged(0) }
        override fun getItemCount() = 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context; val d = ctx.resources.displayMetrics.density
            val box = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
                setPadding(0, (12 * d).toInt(), 0, (12 * d).toInt())
                layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(-1, -2)
            }
            box.addView(android.widget.TextView(ctx).apply { textSize = 13f; setTextColor(ctx.getColor(R.color.hage_muted)) })
            box.addView(com.google.android.material.button.MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "⌄  Load more"; isAllCaps = false; cornerRadius = (20 * d).toInt()
            }, android.widget.LinearLayout.LayoutParams(-2, (42 * d).toInt()).apply { topMargin = (6 * d).toInt() })
            return VH(box)
        }
        override fun onBindViewHolder(holder: VH, position: Int) {
            val box = holder.itemView as android.widget.LinearLayout
            (box.getChildAt(0) as android.widget.TextView).text = "$showing / $total"
            box.getChildAt(1).apply { visibility = if (showing < total) View.VISIBLE else View.GONE; setOnClickListener { onMore() } }
            box.visibility = if (total == 0) View.GONE else View.VISIBLE
        }
    }
}
