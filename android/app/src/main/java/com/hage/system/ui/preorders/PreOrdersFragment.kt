package com.hage.system.ui.preorders

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.hage.system.HageApplication
import com.hage.system.R
import com.hage.system.data.HageRepository
import com.hage.system.databinding.FragmentPreordersBinding
import com.hage.system.ui.dialogs.DialogForms
import com.hage.system.ui.transactions.TransactionAdapter
import com.hage.system.ui.transactions.TransactionDetailBottomSheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class PreOrdersFragment : Fragment(R.layout.fragment_preorders) {
    private var _binding: FragmentPreordersBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: TransactionAdapter

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentPreordersBinding.bind(view)
        val repo = HageRepository((requireActivity().application as HageApplication).db)

        adapter = TransactionAdapter { tx ->
            TransactionDetailBottomSheet.newInstance(tx.id).show(parentFragmentManager, "tx_detail")
        }
        binding.recyclerPreorders.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerPreorders.adapter = adapter
        binding.sectionHeader.sectionTitle.text = "Pre-Orders"
        binding.sectionHeader.btnRefresh.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch { refresh(repo) }
        }
        // This header button adds a pre-order, so it shows "+" (not the filter icon).
        binding.sectionHeader.btnFilter.setImageResource(R.drawable.ic_add)
        binding.sectionHeader.btnFilter.contentDescription = "New pre-order"
        binding.sectionHeader.btnFilter.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                DialogForms.preOrder(repo, repo.packageChoices()) {
                    viewLifecycleOwner.lifecycleScope.launch { refresh(repo) }
                }.show(parentFragmentManager, "new_preorder")
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                refresh(repo)
                delay(3000)
            }
        }
    }

    private suspend fun refresh(repo: HageRepository) {
        // All counts are scoped to pre-orders only, not the whole transaction table.
        val preOrders = repo.preOrders()
        binding.kpiTotal.text = preOrders.size.toString()
        binding.kpiWaiting.text = preOrders.count { it.status == "PreOrder" || it.status == "Scheduled" }.toString()
        binding.kpiCompleted.text = preOrders.count { it.status == "Successful" }.toString()
        binding.kpiFailed.text = preOrders.count { it.status == "Unsuccessful" || it.status == "TimedOut" }.toString()
        adapter.submitList(preOrders)
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
