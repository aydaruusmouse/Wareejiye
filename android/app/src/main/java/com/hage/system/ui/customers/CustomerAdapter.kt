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
            binding.textName.text = c.name?.takeIf { it.isNotBlank() }
                ?: OperatorPrefs.DEFAULT_BUSINESS
            binding.textStatusChip.text = c.status
            StatusColors.applyChip(binding.textStatusChip, if (c.status == "Active") "Successful" else "Blocked")
            binding.textSender.text = c.phone
            binding.textRecharge.text = c.recharge_number.ifBlank { "—" }
            binding.btnCopyRecharge.isVisible = c.recharge_number.isNotBlank()
            if (pkg != null) {
                binding.textService.text = "${pkg.service} · ${com.hage.system.ui.formatMoney(pkg.data_cost)}"
                binding.textProvider.text = "Price ${"%,.0f".format(pkg.price)} · SIM ${pkg.provider.ifBlank { "—" }}"
                binding.textService.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, com.hage.system.R.color.hage_on_surface))
            } else {
                binding.textService.text = "Not assigned"
                binding.textProvider.text = ""
                binding.textService.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, com.hage.system.R.color.status_pending))
            }
            binding.switchAutoSend.setOnCheckedChangeListener(null)
            binding.switchAutoSend.isEnabled = pkg != null
            binding.switchAutoSend.isChecked = pkg?.auto_send == true
            binding.switchAutoSend.setOnCheckedChangeListener { _, on -> pkg?.let { onAutoSend(it, on) } }
            binding.btnCopySender.setOnClickListener { copyToClipboard(ctx, "Sender", c.phone) }
            binding.btnCopyRecharge.setOnClickListener { copyToClipboard(ctx, "Recharge", c.recharge_number) }
            binding.root.setOnClickListener { onClick(c) }
            binding.root.setOnLongClickListener { onLongPress(c); true }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<CustomerEntity>() {
            override fun areItemsTheSame(a: CustomerEntity, b: CustomerEntity) = a.id == b.id
            override fun areContentsTheSame(a: CustomerEntity, b: CustomerEntity) = a == b
        }
    }
}
