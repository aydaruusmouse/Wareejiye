package com.hage.system.ui.transactions

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.hage.system.data.TransactionEntity
import com.hage.system.databinding.ItemTransactionBinding
import com.hage.system.ui.StatusColors
import com.hage.system.ui.copyToClipboard
import com.hage.system.ui.formatMoney

class TransactionAdapter(
    private val onClick: (TransactionEntity) -> Unit
) : ListAdapter<TransactionEntity, TransactionAdapter.VH>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemTransactionBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding, onClick)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(getItem(position))

    class VH(
        private val binding: ItemTransactionBinding,
        private val onClick: (TransactionEntity) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(tx: TransactionEntity) {
            binding.textProvider.text = com.hage.system.ussd.OperatorPrefs.DEFAULT_BUSINESS
            binding.textStatus.text = tx.status
            StatusColors.applySolid(binding.textStatus, tx.status)
            binding.textSender.text = tx.sender
            binding.textRecharge.text = tx.recharge.ifBlank { "—" }
            binding.textPrice.text = formatMoney(tx.price)
            binding.textService.text = tx.service.takeUnless { it.isBlank() || it == "Unknown" } ?: "Unassigned"
            binding.btnCopyRecharge.visibility = if (tx.recharge.isBlank()) android.view.View.GONE else android.view.View.VISIBLE
            binding.btnCopySender.setOnClickListener {
                copyToClipboard(binding.root.context, "Sender", tx.sender)
            }
            binding.btnCopyRecharge.setOnClickListener {
                copyToClipboard(binding.root.context, "Recharge", tx.recharge)
            }
            binding.root.setOnClickListener { onClick(tx) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<TransactionEntity>() {
            override fun areItemsTheSame(a: TransactionEntity, b: TransactionEntity) = a.id == b.id
            override fun areContentsTheSame(a: TransactionEntity, b: TransactionEntity) = a == b
        }
    }
}
