package com.wareejiye.system.ui.customers

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.wareejiye.system.data.CustomerEntity
import com.wareejiye.system.data.CustomerPackageEntity
import com.wareejiye.system.databinding.ItemCustomerBinding
import com.wareejiye.system.ui.StatusColors
import com.wareejiye.system.ui.copyToClipboard
import com.wareejiye.system.ussd.OperatorPrefs

class CustomerAdapter(
    private val onClick: (CustomerEntity) -> Unit = {},
    private val onLongPress: (CustomerEntity) -> Unit = {},
    private val onAutoSend: (CustomerPackageEntity, Boolean) -> Unit = { _, _ -> }
) : ListAdapter<CustomerEntity, CustomerAdapter.VH>(DIFF) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemCustomerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding, onClick, onLongPress, onAutoSend, { wallets[it] }) { categoryOf(it) }
    }

    /** Sender phone → their package; set before submitList. */
    var packages: Map<String, CustomerPackageEntity> = emptyMap()
        set(value) { val changed = field != value; field = value; if (changed) notifyDataSetChanged() }

    /** Category name of a customer package (set by the screen). */
    var categoryOf: (CustomerPackageEntity) -> String? = { null }

    fun packageFor(phone: String): CustomerPackageEntity? = packages[phone]

    /** Sender phone → money we hold for them ("$4.50 · SLSH 20,000"); set before submitList. */
    var wallets: Map<String, String> = emptyMap()

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = getItem(position)
        holder.bind(c, packages[c.phone])
    }

    class VH(
        private val binding: ItemCustomerBinding,
        private val onClick: (CustomerEntity) -> Unit,
        private val onLongPress: (CustomerEntity) -> Unit,
        private val onAutoSend: (CustomerPackageEntity, Boolean) -> Unit,
        private val wallet: (String) -> String?,
        private val categoryOf: (CustomerPackageEntity) -> String?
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
                binding.textService.text = categoryOf(pkg) ?: pkg.service
                binding.textProvider.text = ""
                binding.textService.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, com.wareejiye.system.R.color.hage_on_surface))
            } else {
                binding.textService.text = "Not assigned"
                binding.textProvider.text = ""
                binding.textService.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, com.wareejiye.system.R.color.status_pending))
            }
            binding.switchAutoSend.setOnCheckedChangeListener(null)
            binding.switchAutoSend.isEnabled = pkg != null
            binding.switchAutoSend.isChecked = pkg?.auto_send == true
            binding.switchAutoSend.setOnCheckedChangeListener { _, on -> pkg?.let { onAutoSend(it, on) } }
            // Exchange app: no bundles, so no package or auto-send on the card.
            binding.switchAutoSend.visibility = android.view.View.GONE
            binding.labelNotes.visibility = android.view.View.GONE
            // The old package slot shows the customer's category (its exchange rates apply to them).
            (binding.textService.parent as? android.view.View)?.visibility = android.view.View.VISIBLE
            binding.labelService.text = "Category"
            val cat = com.wareejiye.system.data.CustomerCategories.of(ctx, c.phone)
            binding.textService.text = cat
            binding.textProvider.text = ""
            binding.textService.setTextColor(androidx.core.content.ContextCompat.getColor(ctx,
                if (com.wareejiye.system.data.CustomerCategories.isDefault(ctx, cat)) com.wareejiye.system.R.color.hage_on_surface
                else com.wareejiye.system.R.color.hage_primary))
            binding.btnCopySender.setOnClickListener { copyToClipboard(ctx, "Sender", c.phone) }
            binding.btnCopyRecharge.setOnClickListener { copyToClipboard(ctx, "Receive number", c.recharge_number) }
            binding.root.setOnClickListener { onClick(c) }
            binding.root.setOnLongClickListener { onLongPress(c); true }
            // Wallet under the sender number: money kept for them (below minimum / cancelled-keep) + old SLSH wallet.
            val w = wallet(c.phone)?.let { e -> if (c.balance != 0.0) "$e · " + (if (c.balance < 0) "owes " else "") + "SLSH " + "%,.0f".format(kotlin.math.abs(c.balance)) else e }
                ?: c.balance.takeIf { it != 0.0 }?.let { (if (it < 0) "Owes " else "") + "SLSH " + "%,.0f".format(kotlin.math.abs(it)) }
            binding.textWallet.text = w?.let { "Wallet: $it" }.orEmpty()
            binding.textWallet.isVisible = w != null
            binding.textWallet.setTextColor(androidx.core.content.ContextCompat.getColor(ctx,
                if (c.balance < 0) com.wareejiye.system.R.color.status_failed else com.wareejiye.system.R.color.status_success))
            // Tap the number → all transactions + SMS for this customer.
            binding.textSender.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, com.wareejiye.system.R.color.hage_primary))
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
