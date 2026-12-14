package com.wareejiye.system.ui.customers

import com.wareejiye.system.ui.common.ListHeader
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.BlockedCustomerEntity
import com.wareejiye.system.data.HageRepository
import android.widget.Toast
import com.wareejiye.system.databinding.ItemCustomerBinding
import com.wareejiye.system.ui.StatusColors
import com.wareejiye.system.ui.common.DetailRow
import com.wareejiye.system.ui.common.DetailSheet
import com.wareejiye.system.ui.copyToClipboard
import com.wareejiye.system.ui.dialogs.DialogForms
import com.wareejiye.system.ui.formatTime
import com.wareejiye.system.ussd.OperatorPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BlockedCustomersFragment : Fragment() {
    private lateinit var recycler: RecyclerView
    private lateinit var fab: FloatingActionButton
    private val adapter = BlockedAdapter()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = inflater.inflate(R.layout.layout_fab_host, container, false)
        recycler = RecyclerView(requireContext()).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@BlockedCustomersFragment.adapter
            setPadding(30, 12, 30, 120)
            clipToPadding = false
        }
        root.findViewById<ViewGroup>(R.id.contentContainer).addView(recycler)
        fab = root.findViewById(R.id.fab)
        fab.setOnClickListener { showBlockDialog() }
        return root
    }

    private var query = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val headerRepo = HageRepository((requireActivity().application as HageApplication).db)
        ListHeader.attach(this, view, "BLOCKED CUSTOMERS",
            onRefresh = { viewLifecycleOwner.lifecycleScope.launch { refresh(headerRepo) } },
            onQuery = { q -> query = q; viewLifecycleOwner.lifecycleScope.launch { refresh(headerRepo) } })
        val repo = HageRepository((requireActivity().application as HageApplication).db)
        adapter.onClick = { b -> showDetail(repo, b) }
        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                refresh(repo)
                delay(3000)
            }
        }
    }

    /** Reactivation: removing the number from the block list moves the customer back to Mobile Customers. */
    private fun showDetail(repo: HageRepository, b: BlockedCustomerEntity) {
        DetailSheet.newInstance(
            title = b.phone,
            status = "Blocked",
            rows = listOf(
                DetailRow("Sender", b.phone, copyable = true),
                DetailRow("Reason", b.reason),
                DetailRow("Blocked by", b.blocked_by),
                DetailRow("Date & Time", formatTime(b.blocked_at))
            ),
            actions = listOf("Unblock")
        ).apply {
            onAction = {
                val host = this@BlockedCustomersFragment
                host.viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { repo.unblockCustomer(b.id) }
                    Toast.makeText(host.requireContext(), "${b.phone} unblocked", Toast.LENGTH_SHORT).show()
                    refresh(repo)
                }
            }
        }.show(parentFragmentManager, "blocked_detail")
    }

    private fun showBlockDialog() {
        val repo = HageRepository((requireActivity().application as HageApplication).db)
        val op = OperatorPrefs(requireContext())
        DialogForms.blockCustomer(repo, op) {
            viewLifecycleOwner.lifecycleScope.launch { refresh(repo) }
        }.show(parentFragmentManager, "block")
    }

    private suspend fun refresh(repo: HageRepository) {
        adapter.items = repo.allBlocked().filter { ListHeader.matches(it, query) }
        adapter.notifyDataSetChanged()
    }

    private class BlockedAdapter : RecyclerView.Adapter<BlockedAdapter.VH>() {
        var items = listOf<BlockedCustomerEntity>()
        var onClick: (BlockedCustomerEntity) -> Unit = {}

        class VH(val binding: ItemCustomerBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemCustomerBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val b = items[position]
            val v = holder.binding
            v.textName.text = OperatorPrefs.DEFAULT_BUSINESS
            v.textStatusChip.text = "Blocked"
            StatusColors.applyChip(v.textStatusChip, "Blocked")
            v.textSender.text = b.phone
            v.btnCopySender.setOnClickListener { copyToClipboard(v.root.context, "Sender", b.phone) }
            v.labelRecharge.text = "Date & time"
            v.labelService.text = "Blocked by"
            v.labelNotes.text = "Reason"
            v.textRecharge.text = formatTime(b.blocked_at)
            v.btnCopyRecharge.visibility = View.GONE
            v.textService.text = b.blocked_by
            v.textNotes.text = b.reason
            v.root.setOnClickListener { onClick(b) }
        }
    }
}
