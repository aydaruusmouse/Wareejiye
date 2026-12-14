package com.wareejiye.system.ui.transactions

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.wareejiye.system.data.TransactionEntity
import com.wareejiye.system.databinding.ItemTransactionBinding
import com.wareejiye.system.ui.StatusColors
import com.wareejiye.system.ui.copyToClipboard
import com.wareejiye.system.ui.formatMoney

class TransactionAdapter(
    private val onClick: (TransactionEntity) -> Unit
) : ListAdapter<TransactionEntity, TransactionAdapter.VH>(DIFF) {
    /** Packages, to show the extra a customer paid over the bundle price. */
    var packages: List<com.wareejiye.system.data.PriceEntryEntity> = emptyList()
    /** Earlier payments combined into an order (order id prefix → total), shown as part of what was paid. */
    var combined: Map<String, Double> = emptyMap()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemTransactionBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding, onClick)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(getItem(position), packages, combined[getItem(position).id.take(8)] ?: 0.0)

    class VH(
        private val binding: ItemTransactionBinding,
        private val onClick: (TransactionEntity) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(tx: TransactionEntity, packages: List<com.wareejiye.system.data.PriceEntryEntity>, earlier: Double = 0.0) {
            val ctx = binding.root.context
            val service = tx.service.takeUnless { it.isBlank() || it == "Unknown" } ?: "Unassigned"
            // Category + the bundle it was sent as, e.g. "Casri Bundle · $0.5"
            // The bundle recorded on the order (its Data) wins; price matching is only a fallback.
            val bundle = packages.firstOrNull { it.service.equals(tx.service, true) && tx.data > 0 && kotlin.math.abs(it.data_cost - tx.data) < 0.0001 }
                ?: packages.firstOrNull { it.service.equals(tx.service, true) && it.amount == tx.price }
                ?: packages.firstOrNull { it.service.equals(tx.service, true) && com.wareejiye.system.data.Profit.bundlePrice(tx, packages) == it.amount }
                ?: packages.firstOrNull { it.service.equals(tx.service, true) }
            val cat = bundle?.let { b -> com.wareejiye.system.data.Categories.codeOf(b).takeIf { it.isNotEmpty() }
                ?.let { com.wareejiye.system.data.Categories.all(ctx, packages)[it] } }
            binding.textService.text = if (service == "Unassigned" || bundle == null) service
                else (cat ?: service) + " · " + formatMoney(bundle.data_cost)
            binding.textSender.text = tx.sender
            binding.textRecharge.text = tx.recharge.ifBlank { "—" }
            binding.textMeta.text = listOfNotNull(
                com.wareejiye.system.ui.formatTime(tx.created_at),
                tx.channel.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            val extra = com.wareejiye.system.data.Profit.extraPaid(tx, packages)
            val main = if (tx.currency == "SLSH" && earlier > 0) "SLSH " + "%,.0f".format(tx.price + earlier)
                else if (tx.currency == "SLSH" && extra > 0) "SLSH " + "%,.0f".format(com.wareejiye.system.data.Profit.bundlePrice(tx, packages))
                else if (tx.currency == "SLSH") "SLSH " + "%,.0f".format(tx.price) else formatMoney(tx.price)
            binding.textPrice.isSingleLine = false
            binding.textPrice.maxLines = 1
            binding.textPrice.gravity = android.view.Gravity.END
            binding.textPrice.text = if (extra <= 0) main else android.text.SpannableStringBuilder(main).apply {
                append("  ")
                val start = length
                append("+" + "%,.0f".format(extra) + " extra")
                setSpan(android.text.style.RelativeSizeSpan(0.72f), start, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(android.text.style.ForegroundColorSpan(androidx.core.content.ContextCompat.getColor(ctx, com.wareejiye.system.R.color.hage_primary)),
                    start, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            binding.textStatus.text = tx.status
            StatusColors.applyChip(binding.textStatus, tx.status)
            // Coloured status dot with the bundle's first letter.
            binding.textAvatar.background.mutate().setTint(androidx.core.content.ContextCompat.getColor(ctx, StatusColors.textRes(tx.status)))
            binding.root.setOnLongClickListener { copyToClipboard(ctx, "Recharge", tx.recharge.ifBlank { tx.sender }); true }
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
