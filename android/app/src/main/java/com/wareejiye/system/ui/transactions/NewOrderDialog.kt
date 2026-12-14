package com.wareejiye.system.ui.transactions

import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.TextInputLayout
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.databinding.DialogFormSheetBinding
import com.wareejiye.system.ui.dialogs.FormDialogUi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * New order: pick an existing customer by sender number (recharge + package fill in) or type a new one
 * (saved as a customer). "Save" keeps it Pending without sending; "Send now" processes it right away.
 * Payment: Paid or Debit (customer pays later).
 */
class NewOrderDialog : androidx.appcompat.app.AppCompatDialogFragment() {
    var onDone: () -> Unit = {}
    /** Pre-order mode: adds "Send at", no Paid/Debit, one "Save pre-order" button. */
    private val preOrder get() = arguments?.getBoolean(ARG_PREORDER) == true

    companion object {
        private const val ARG_PREORDER = "preorder"
        fun newPreOrder() = NewOrderDialog().apply { arguments = Bundle().apply { putBoolean(ARG_PREORDER, true) } }
    }

    private var _binding: DialogFormSheetBinding? = null
    private val binding get() = _binding!!
    private lateinit var repo: HageRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.HageFormDialog)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogFormSheetBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (savedInstanceState != null) { dismiss(); return }
        repo = HageRepository((requireActivity().application as HageApplication).db)

        binding.dialogTitle.text = if (preOrder) "New pre-order" else "New order"
        binding.dialogSubtitle.text = "Search the sender — existing customers fill in automatically"
        binding.dialogSubtitle.isVisible = true
        binding.dialogIcon.setImageResource(R.drawable.ic_form_order)
        binding.btnSave.text = if (preOrder) "Save pre-order" else "Send now"
        binding.btnCancel.text = if (preOrder) "Cancel" else "Save as pending"
        binding.btnClose.setOnClickListener { dismiss() }

        viewLifecycleOwner.lifecycleScope.launch { build() }
    }

    private suspend fun build() {
        val c = binding.fieldsContainer
        val customers = repo.allCustomers().filter { it.status != "Inactive" }
        val allPkgs = repo.allPrices()
        val cats = com.wareejiye.system.data.Categories.active(requireContext(), allPkgs)
        val catByLabel = cats.entries.associate { (code, n) -> com.wareejiye.system.data.Categories.label(code, n) to code }

        // Sender: type a number, or pick an existing customer ("634411977 — khalis").
        val senderOptions = customers.map { cu -> cu.phone + (cu.name?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: "") }
        val sender = FormDialogUi.addDropdown(c, "Sender", senderOptions, "", searchable = true)
        (sender.editText)?.inputType = InputType.TYPE_CLASS_PHONE
        val name = FormDialogUi.addField(c, layoutInflater, "Customer name (new customers)")
        val recharge = FormDialogUi.addField(c, layoutInflater, "Recharge", inputType = InputType.TYPE_CLASS_PHONE)
        val pkg = FormDialogUi.addDropdown(c, "Package category", catByLabel.keys.toList(), "")
        val amount = FormDialogUi.addField(c, layoutInflater, "Amount (SLSH or \$)",
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        // Bundle chosen from category + amount, shown under the amount.
        fun chosen(): com.wareejiye.system.data.PriceEntryEntity? {
            val code = catByLabel[pkg.text()] ?: return null
            val a = amount.text().replace(",", "").toDoubleOrNull() ?: return null
            return com.wareejiye.system.data.Categories.bundleFor(allPkgs, code, a)
        }
        fun showChosen() {
            val b = chosen()
            amount.helperText = when {
                pkg.text().isBlank() || amount.text().isBlank() -> null
                b == null -> "No bundle in this category for that amount"
                else -> null
            }
        }
        (pkg.editText as? android.widget.AutoCompleteTextView)?.setOnItemClickListener { _, _, _, _ -> showChosen() }
        amount.editText?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, cnt: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, cnt: Int) {}
            override fun afterTextChanged(e: Editable?) = showChosen()
        })
        val payment = FormDialogUi.addDropdown(c, "Payment", listOf("Paid", "Debit"), "Paid")
        // Selection only (no typing) for Payment and Package category.
        listOf(payment, pkg).forEach { (it.editText as? android.widget.AutoCompleteTextView)?.apply { inputType = InputType.TYPE_NULL; keyListener = null; isCursorVisible = false } }
        FormDialogUi.pairRow(c, sender, recharge)
        // Package category on its own row; Payment | Amount (pre-orders have no Payment, so Amount stays alone).
        if (!preOrder) FormDialogUi.pairRow(c, payment, amount)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        val sendAt = if (preOrder) FormDialogUi.addDateTime(c, "Send at (date & time)", fmt.format(java.time.LocalDateTime.now().plusMinutes(10)), childFragmentManager) else null
        if (preOrder) (payment.parent as? View)?.visibility = View.GONE
        if (sendAt != null) FormDialogUi.pairRow(c, amount, sendAt)   // pre-order: Amount | Send at

        fun senderNumber() = sender.text().substringBefore(" — ").filter { it.isDigit() }

        var lookup: Job? = null
        sender.editText?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, cnt: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, cnt: Int) {}
            override fun afterTextChanged(e: Editable?) {
                lookup?.cancel()
                lookup = viewLifecycleOwner.lifecycleScope.launch {
                    delay(250)
                    val number = senderNumber()
                    if (number.length < 6) { sender.helperText = null; return@launch }
                    val (cust, cp) = repo.orderPrefill(number)
                    if (cust != null) {
                        sender.helperText = "Existing customer" + (cust.name?.let { " · $it" } ?: "")
                        name.isVisible = false
                        (name.parent as? View)?.isVisible = false
                        if (recharge.text().isBlank() || recharge.tag == "auto") {
                            recharge.editText?.setText(cust.recharge_number); recharge.tag = "auto"
                        }
                        if (cp != null) {
                            val match = allPkgs.firstOrNull { it.service == cp.service && it.amount == cp.price }
                                ?: allPkgs.firstOrNull { it.service == cp.service }
                            val code = match?.let { com.wareejiye.system.data.Categories.codeOf(it) }
                            cats[code]?.let { n -> (pkg.editText as? android.widget.AutoCompleteTextView)?.setText(com.wareejiye.system.data.Categories.label(code!!, n), false) }
                            if (amount.text().isBlank() && match != null) amount.editText?.setText("%.0f".format(match.amount).let { if (match.amount < 100) match.amount.toString() else it })
                            showChosen()
                        }
                    } else {
                        sender.helperText = "New customer — will be saved"
                        (name.parent as? View)?.isVisible = true
                        name.isVisible = true
                        if (recharge.tag == "auto") { recharge.editText?.setText(""); recharge.tag = null }
                    }
                }
            }
        })

        fun submit(sendNow: Boolean) {
            val number = senderNumber()
            val priceId = chosen()?.id
            val error = when {
                number.length < 6 -> "Enter the sender number"
                recharge.text().filter { it.isDigit() }.length < 6 -> "Enter the recharge number"
                pkg.text().isBlank() -> "Choose a package category"
                amount.text().isBlank() -> "Enter the amount"
                priceId == null -> "No bundle in this category for that amount"
                !preOrder && payment.text() !in listOf("Paid", "Debit") -> "Choose Paid or Debit"
                else -> null
            }
            if (error != null) { Toast.makeText(requireContext(), error, Toast.LENGTH_SHORT).show(); return }
            binding.btnSave.isEnabled = false; binding.btnCancel.isEnabled = false
            val ctx = requireContext().applicationContext
            requireActivity().lifecycleScope.launch {
                runCatching {
                    if (preOrder) {
                        val at = runCatching {
                            java.time.LocalDateTime.parse(sendAt!!.text(), fmt).atZone(java.time.ZoneId.systemDefault()).toInstant().toString()
                        }.getOrNull()
                        repo.createNewPreOrder(number, recharge.text(), name.text(), priceId!!, at)
                    } else repo.createNewOrder(number, recharge.text(), name.text(), priceId!!, payment.text(), sendNow)
                }
                    .onSuccess {
                        Toast.makeText(ctx, when { preOrder -> "Pre-order saved — sent when the customer pays"; sendNow -> "Order sent for processing"; else -> "Order saved as Pending" }, Toast.LENGTH_SHORT).show()
                        onDone()
                    }
                    .onFailure { Toast.makeText(ctx, it.message ?: "Could not save the order", Toast.LENGTH_LONG).show() }
                if (isAdded) dismiss()
            }
        }
        binding.btnSave.setOnClickListener { submit(sendNow = true) }
        binding.btnCancel.setOnClickListener { if (preOrder) dismiss() else submit(sendNow = false) }
    }

    private fun TextInputLayout.text() = editText?.text?.toString()?.trim().orEmpty()

    override fun onStart() {
        super.onStart()
        FormDialogUi.sizeWindow(dialog)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
