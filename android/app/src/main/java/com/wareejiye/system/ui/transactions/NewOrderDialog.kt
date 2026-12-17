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
        binding.dialogSubtitle.text = "Search the sender — existing customers fill in the receive number"
        binding.dialogSubtitle.isVisible = true
        binding.dialogIcon.setImageResource(R.drawable.ic_form_order)
        binding.btnSave.text = "Send now"
        binding.btnCancel.text = "Save as pending"
        binding.btnClose.setOnClickListener { dismiss() }

        viewLifecycleOwner.lifecycleScope.launch { build() }
    }

    /** Exchange order: sender, receive number (where the payout goes), amount and currency → paid at the rate in use. */
    private suspend fun build() {
        val c = binding.fieldsContainer
        val ctx = requireContext()
        val ex = com.wareejiye.system.data.Exchange
        val customers = repo.allCustomers().filter { it.status != "Inactive" }

        // Sender: type a number, or pick an existing customer ("634411977 — khalis").
        val senderOptions = customers.map { cu -> cu.phone + (cu.name?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: "") }
        val sender = FormDialogUi.addDropdown(c, "Sender", senderOptions, "", searchable = true)
        (sender.editText)?.inputType = InputType.TYPE_CLASS_PHONE
        val name = FormDialogUi.addField(c, layoutInflater, "Customer name (new customers)")
        val receive = FormDialogUi.addField(c, layoutInflater, "Receive number", inputType = InputType.TYPE_CLASS_PHONE)
        receive.helperText = "Where the money is sent (blank = sender)"
        val currencies = listOf("Dollar ($) → pay SLSH", "Shilling (SLSH) → pay $")
        val cur = FormDialogUi.addDropdown(c, "Customer sent", currencies, currencies[0])
        (cur.editText as? android.widget.AutoCompleteTextView)?.apply { inputType = InputType.TYPE_NULL; keyListener = null; isCursorVisible = false }
        val amount = FormDialogUi.addField(c, layoutInflater, "Amount received",
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        FormDialogUi.pairRow(c, sender, receive)
        FormDialogUi.pairRow(c, cur, amount)

        fun currency() = if (cur.text().startsWith("Shilling")) "SLSH" else "USD"
        fun amt() = amount.text().replace(",", "").toDoubleOrNull()
        fun showQuote() {
            val a = amt()
            amount.helperText = if (a == null || a <= 0) null else ex.quote(ctx, currency(), a)
                ?.let { q -> "Pays ${ex.money(q.amount, q.currency)} at ${"%,.0f".format(q.rate)}" } ?: "No rate covers this amount"
        }
        (cur.editText as? android.widget.AutoCompleteTextView)?.setOnItemClickListener { _, _, _, _ -> showQuote() }
        amount.editText?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, cnt: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, cnt: Int) {}
            override fun afterTextChanged(e: Editable?) = showQuote()
        })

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
                    val (cust, _) = repo.orderPrefill(number)
                    if (cust != null) {
                        sender.helperText = "Existing customer" + (cust.name?.let { " · $it" } ?: "")
                        (name.parent as? View)?.isVisible = false; name.isVisible = false
                        if (receive.text().isBlank() || receive.tag == "auto") {
                            receive.editText?.setText(cust.recharge_number); receive.tag = "auto"
                        }
                    } else {
                        sender.helperText = "New customer — will be saved"
                        (name.parent as? View)?.isVisible = true; name.isVisible = true
                        if (receive.tag == "auto") { receive.editText?.setText(""); receive.tag = null }
                    }
                }
            }
        })

        fun submit(sendNow: Boolean) {
            val number = senderNumber()
            val a = amt()
            val to = receive.text().filter { it.isDigit() }
            val error = when {
                number.length < 6 -> "Enter the sender number"
                to.isNotEmpty() && to.length < 6 -> "Check the receive number"
                a == null || a <= 0 -> "Enter the amount"
                else -> null
            }
            if (error != null) { Toast.makeText(ctx, error, Toast.LENGTH_SHORT).show(); return }
            binding.btnSave.isEnabled = false; binding.btnCancel.isEnabled = false
            val app = ctx.applicationContext
            requireActivity().lifecycleScope.launch {
                runCatching { repo.createExchangeOrder(app, number, to, name.text(), a!!, currency(), sendNow) }
                    .onSuccess {
                        Toast.makeText(app, if (sendNow) "Order sent for processing" else "Order saved as Pending", Toast.LENGTH_SHORT).show()
                        onDone()
                    }
                    .onFailure { Toast.makeText(app, it.message ?: "Could not save the order", Toast.LENGTH_LONG).show() }
                if (isAdded) dismiss()
            }
        }
        binding.btnSave.setOnClickListener { submit(sendNow = true) }
        binding.btnCancel.setOnClickListener { submit(sendNow = false) }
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
