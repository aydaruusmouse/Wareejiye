package com.hage.system.ui.customers

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.hage.system.data.CustomerEntity
import com.hage.system.data.CustomerPackageEntity
import com.hage.system.databinding.ItemCustomerBinding
import com.hage.system.ui.StatusColors
import com.hage.system.ui.copyToClipboard
import com.hage.system.ussd.OperatorPrefs

class CustomerAdapter(
    private val onClick: (CustomerEntity) -> Unit = {},
    private val onLongPress: (CustomerEntity) -> Unit = {},
    private val onAutoSend: (CustomerPackageEntity, Boolean) -> Unit = { _, _ -> }
) : ListAdapter<CustomerEntity, CustomerAdapter.VH>(DIFF) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemCustomerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding, onClick, onLongPress, onAutoSend)
    }

    /** Sender phone → their package; set before submitList. */
    var packages: Map<String, CustomerPackageEntity> = emptyMap()
        set(value) { val changed = field != value; field = value; if (changed) notifyDataSetChanged() }

    fun packageFor(phone: String): CustomerPackageEntity? = packages[phone]

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = getItem(position)
        holder.bind(c, packages[c.phone])
    }

    class VH(
        private val binding: ItemCustomerBinding,
        private val onClick: (CustomerEntity) -> Unit,
        private val onLongPress: (CustomerEntity) -> Unit,
        private val onAutoSend: (CustomerPackageEntity, Boolean) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(c: CustomerEntity, pkg: CustomerPackageEntity?) {
            val ctx = binding.root.context
            val name = c.name?.takeIf { it.isNotBlank() } ?: c.phone
            binding.textName.text = name
            binding.textAvatar.text = name.filter { it.isLetterOrDigit() }.take(1).uppercase().ifBlank { "?" }
            binding.textStatusChip.text = c.status
            StatusColors.applyChip(binding.textStatusChip, if (c.status == "Active") "Successful" else "Blocked")
            binding.textSender.text = c.phone + "  →  " + c.recharge_number.ifBlank { "no recharge" }
            if (pkg != null) {
                binding.textService.text = pkg.service + " · " + "%,.0f".format(pkg.price) + " · SIM " + pkg.provider.ifBlank { "—" }
                binding.textService.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, com.hage.system.R.color.hage_muted))
            } else {
                binding.textService.text = "No package assigned"
                binding.textService.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, com.hage.system.R.color.status_pending))
            }
            binding.textBalance.isVisible = c.balance != 0.0
            binding.textBalance.text = (if (c.balance < 0) "Owes " else "Balance ") + "%,.0f".format(kotlin.math.abs(c.balance))
            binding.switchAutoSend.setOnCheckedChangeListener(null)
            binding.switchAutoSend.isEnabled = pkg != null
            binding.switchAutoSend.isChecked = pkg?.auto_send == true
            binding.switchAutoSend.setOnCheckedChangeListener { _, on -> pkg?.let { onAutoSend(it, on) } }
            binding.root.setOnClickListener { onClick(c) }
            binding.root.setOnLongClickListener { onLongPress(c); true }
            // Tap the number → all transactions + SMS for this customer.
            binding.textSender.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, com.hage.system.R.color.hage_primary))
            binding.textSender.setOnClickListener {
                (ctx as? androidx.fragment.app.FragmentActivity)?.supportFragmentManager?.fragments
                    ?.let { all -> all.flatMap { listOf(it) + it.childFragmentManager.fragments } }
                    ?.firstOrNull { it is CustomersFragment && it.isResumed }
                    ?.let { CustomerHistoryDialog.show(it, c.phone) }
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<CustomerEntity>() {
            override fun areItemsTheSame(a: CustomerEntity, b: CustomerEntity) = a.id == b.id
            override fun areContentsTheSame(a: CustomerEntity, b: CustomerEntity) = a == b
        }
    }
}
