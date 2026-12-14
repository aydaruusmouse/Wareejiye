package com.wareejiye.system.ui.invoices

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.data.InvoiceEntity
import com.wareejiye.system.databinding.FragmentInvoicesBinding
import com.wareejiye.system.ui.StatusColors
import com.wareejiye.system.ui.dialogs.DialogForms
import com.wareejiye.system.ui.formatMoney
import com.wareejiye.system.ui.formatTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class InvoicesFragment : Fragment(R.layout.fragment_invoices) {
    private var _binding: FragmentInvoicesBinding? = null
    private val binding get() = _binding!!
    private lateinit var repo: HageRepository
    private val adapter = InvoiceAdapter()
    private var tab = "Due"
    private var query = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentInvoicesBinding.bind(view)
        repo = HageRepository((requireActivity().application as HageApplication).db)

        binding.recyclerInvoices.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerInvoices.adapter = adapter

        listOf("Due", "Paid", "All").forEach { binding.tabInvoices.addTab(binding.tabInvoices.newTab().setText("$it")) }
        binding.tabInvoices.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                this@InvoicesFragment.tab = tab.text?.toString()?.substringBefore(" ") ?: "All"
                viewLifecycleOwner.lifecycleScope.launch { refresh() }
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        binding.inputSearch.addTextChangedListener {
            query = it?.toString().orEmpty()
            viewLifecycleOwner.lifecycleScope.launch { refresh() }
        }

        adapter.onMarkPaid = { id ->
            viewLifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) { repo.markInvoicePaid(id) }
                refresh()
            }
        }

        binding.fabAdd.setOnClickListener {
            DialogForms.addInvoice(repo) {
                viewLifecycleOwner.lifecycleScope.launch { refresh() }
            }.show(parentFragmentManager, "add_inv")
        }

        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                refresh()
                delay(5000)
            }
        }
    }

    private suspend fun refresh() {
        var list = repo.allInvoices()
        if (tab != "All") list = list.filter { it.status == tab }
        if (query.isNotBlank()) {
            val q = query.lowercase()
            list = list.filter { it.title.lowercase().contains(q) || it.reference.contains(q) }
        }
        adapter.items = list
        adapter.notifyDataSetChanged()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private class InvoiceAdapter : RecyclerView.Adapter<InvoiceVH>() {
        var items = listOf<InvoiceEntity>()
        var onMarkPaid: (String) -> Unit = {}

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): InvoiceVH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_invoice, parent, false)
            return InvoiceVH(v)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: InvoiceVH, position: Int) {
            val inv = items[position]
            holder.title.text = inv.title
            holder.meta.text = "#${inv.reference} · ${formatTime(inv.created_at)}"
            holder.amount.text = formatMoney(inv.amount)
            holder.status.text = inv.status.uppercase()
            StatusColors.applyChip(holder.status, if (inv.status == "Paid") "Successful" else "Pending")
            holder.itemView.setOnClickListener {
                if (inv.status == "Due") onMarkPaid(inv.id)
            }
        }
    }

    private class InvoiceVH(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.textTitle)
        val meta: TextView = view.findViewById(R.id.textMeta)
        val status: TextView = view.findViewById(R.id.textStatus)
        val amount: TextView = view.findViewById(R.id.textAmount)
    }
}
