package com.hage.system.ui.customers

import com.hage.system.ui.common.ListHeader
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.switchmaterial.SwitchMaterial
import com.hage.system.HageApplication
import com.hage.system.R
import com.hage.system.data.CustomerPackageEntity
import com.hage.system.data.HageRepository
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hage.system.ui.common.DetailRow
import com.hage.system.ui.common.DetailSheet
import com.hage.system.ui.dialogs.DialogForms
import com.hage.system.ui.formatMoney
import com.hage.system.ui.formatTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PackagesFragment : Fragment() {
    private lateinit var recycler: RecyclerView
    private lateinit var fab: FloatingActionButton
    private val adapter = PackageAdapter()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = inflater.inflate(R.layout.layout_fab_host, container, false)
        recycler = RecyclerView(requireContext()).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@PackagesFragment.adapter
            setPadding(30, 12, 30, 120)
            clipToPadding = false
        }
        root.findViewById<ViewGroup>(R.id.contentContainer).addView(recycler)
        fab = root.findViewById(R.id.fab)
        fab.setOnClickListener { showAdd() }
        return root
    }

    private var query = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val headerRepo = HageRepository((requireActivity().application as HageApplication).db)
        ListHeader.attach(this, view, "CUSTOMER PACKAGES",
            onRefresh = { viewLifecycleOwner.lifecycleScope.launch { refresh(headerRepo) } },
            onQuery = { q -> query = q; viewLifecycleOwner.lifecycleScope.launch { refresh(headerRepo) } })
        val repo = HageRepository((requireActivity().application as HageApplication).db)
        adapter.onToggle = { id, enabled ->
            viewLifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) { repo.toggleCustomerPackage(id, enabled) }
            }
        }
        adapter.onClick = { pkg -> showDetail(repo, pkg) }
        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                refresh(repo)
                delay(3000)
            }
        }
    }

    private fun showAdd() {
        val repo = HageRepository((requireActivity().application as HageApplication).db)
        viewLifecycleOwner.lifecycleScope.launch {
            val (services, providers) = choices(repo)
            DialogForms.addCustomerPackage(repo, null, services, providers) {
                viewLifecycleOwner.lifecycleScope.launch { refresh(repo) }
            }.show(parentFragmentManager, "add_cp")
        }
    }

    /** Package detail sheet (Provider, Service, Sender, Date & Time) with Delete / Edit. */
    private fun showDetail(repo: HageRepository, pkg: CustomerPackageEntity) {
        DetailSheet.newInstance(
            title = com.hage.system.ussd.OperatorPrefs.DEFAULT_BUSINESS,
            status = if (pkg.enabled) "Active" else "Disabled",
            rows = listOf(
                DetailRow("Provider", pkg.provider),
                DetailRow("Service", pkg.service),
                DetailRow("Sender", pkg.sender, copyable = true),
                DetailRow("Price", com.hage.system.ui.formatSlsh(pkg.price)),
                DetailRow("Date & Time", formatTime(pkg.created_at))
            ),
            actions = listOf("Delete", "Edit"),
            destructive = setOf(0)
        ).apply {
            onAction = { which -> if (which == 0) confirmDelete(repo, pkg) else showEdit(pkg) }
        }.show(parentFragmentManager, "cp_detail")
    }

    private fun confirmDelete(repo: HageRepository, pkg: CustomerPackageEntity) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Delete package?")
            .setMessage(
                "The system will no longer auto-resolve orders from ${pkg.sender}. Their next payment will need " +
                    "manual assignment by an operator. Only delete if the customer has changed service or left."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { repo.deleteCustomerPackage(pkg.id) }
                    refresh(repo)
                }
            }
            .show()
    }

    private fun showEdit(pkg: CustomerPackageEntity) {
        val repo = HageRepository((requireActivity().application as HageApplication).db)
        viewLifecycleOwner.lifecycleScope.launch {
            val (services, providers) = choices(repo)
            DialogForms.addCustomerPackage(repo, pkg, services, providers) {
                viewLifecycleOwner.lifecycleScope.launch { refresh(repo) }
            }.show(parentFragmentManager, "edit_cp")
        }
    }

    /** Package names and providers (= registered SIMs) for the form dropdowns. */
    private suspend fun choices(repo: HageRepository): Pair<List<String>, List<String>> =
        repo.allPrices().map { it.service }.filter { it.isNotBlank() }.distinct().sorted() to
            repo.allSimRoutes().map { it.sim_no }.filter { it.isNotBlank() }.distinct()

    private suspend fun refresh(repo: HageRepository) {
        adapter.items = repo.allCustomerPackages().filter { ListHeader.matches(it, query) }.sortedBy { it.price }
        adapter.notifyDataSetChanged()
    }

    private class PackageAdapter : RecyclerView.Adapter<PackageVH>() {
        var items = listOf<CustomerPackageEntity>()
        var onToggle: (String, Boolean) -> Unit = { _, _ -> }
        var onClick: (CustomerPackageEntity) -> Unit = {}

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PackageVH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_customer_package, parent, false)
            return PackageVH(v)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: PackageVH, position: Int) {
            val p = items[position]
            holder.title.text = com.hage.system.ussd.OperatorPrefs.DEFAULT_BUSINESS
            holder.provider.text = p.provider
            holder.service.text = p.service
            holder.sender.text = p.sender
            holder.date.text = formatTime(p.created_at)
            holder.toggle.setOnCheckedChangeListener(null)
            holder.toggle.isChecked = p.enabled
            holder.toggle.setOnCheckedChangeListener { _: CompoundButton, checked -> onToggle(p.id, checked) }
            holder.itemView.setOnClickListener { onClick(p) }
        }
    }

    private class PackageVH(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.textTitle)
        val provider: TextView = view.findViewById(R.id.textProvider)
        val service: TextView = view.findViewById(R.id.textService)
        val sender: TextView = view.findViewById(R.id.textSender)
        val date: TextView = view.findViewById(R.id.textDate)
        val toggle: SwitchMaterial = view.findViewById(R.id.switchEnabled)
    }
}
