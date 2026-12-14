package com.wareejiye.system.ui.lookup

import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.data.TransactionEntity
import com.wareejiye.system.databinding.ItemTransactionBinding
import com.wareejiye.system.ui.common.Cards
import com.wareejiye.system.ui.formatTime
import com.wareejiye.system.ui.transactions.TransactionAdapter
import com.wareejiye.system.ui.transactions.TransactionDetailBottomSheet
import kotlinx.coroutines.launch
import org.json.JSONArray

/**
 * Customer lookup (7.3): search a phone number and see every transaction for it plus the carrier
 * messages for it, so support can confirm delivery even when a transaction's status is unclear.
 */
class CustomerLookupFragment : Fragment() {
    private lateinit var repo: HageRepository
    private lateinit var input: TextInputLayout
    private lateinit var results: LinearLayout

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val pad = Cards.px(ctx, R.dimen.space_lg)
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad * 3)
        }

        val searchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        input = TextInputLayout(ctx, null, R.style.HageDialogTextInput).apply {
            hint = "Phone number (sender or recharge)"
            startIconDrawable = ContextCompat.getDrawable(ctx, android.R.drawable.ic_menu_search)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextInputEditText(context).apply {
                inputType = InputType.TYPE_CLASS_PHONE
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                setOnEditorActionListener { _, action, event ->
                    val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                    if (action == EditorInfo.IME_ACTION_SEARCH || enter) { search(); true } else false
                }
            })
        }
        searchRow.addView(input)
        searchRow.addView(MaterialButton(ctx).apply {
            text = "Search"
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = Cards.px(ctx, R.dimen.space_sm) }
            setOnClickListener { search() }
        })
        column.addView(searchRow)

        results = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        results.addView(Cards.empty(ctx, "Enter a customer's number to see their transactions and carrier messages."))
        column.addView(results)

        return NestedScrollView(ctx).apply {
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_bg))
            addView(column)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        repo = HageRepository((requireActivity().application as HageApplication).db)
        arguments?.getString(ARG_NUMBER)?.takeIf { it.isNotBlank() }?.let {
            input.editText?.setText(it)
            search()
        }
    }

    private fun search() {
        val number = input.editText?.text?.toString()?.trim().orEmpty()
        (requireContext().getSystemService(InputMethodManager::class.java))
            ?.hideSoftInputFromWindow(input.windowToken, 0)
        if (number.length < 3) {
            input.error = "Enter at least 3 digits"
            return
        }
        input.error = null
        viewLifecycleOwner.lifecycleScope.launch {
            val txs = repo.transactionsForNumber(number)
            val sms = repo.smsForNumber(number)
            render(number, txs, sms)
        }
    }

    private fun render(number: String, txs: List<TransactionEntity>, sms: List<com.wareejiye.system.data.SmsMessageEntity>) {
        val ctx = requireContext()
        results.removeAllViews()

        results.addView(Cards.section(ctx, "TRANSACTIONS (${txs.size})"))
        if (txs.isEmpty()) {
            results.addView(Cards.empty(ctx, "No transactions for $number."))
        } else {
            txs.forEach { tx ->
                val binding = ItemTransactionBinding.inflate(layoutInflater, results, false)
                TransactionAdapter.VH(binding) {
                    TransactionDetailBottomSheet.newInstance(it.id).show(parentFragmentManager, "tx_detail")
                }.bind(tx, emptyList())
                results.addView(binding.root)
            }
        }

        // Carrier replies recorded by Module B on each dispatch to this number, plus stored SMS that mention it.
        val carrier = txs.flatMap { tx ->
            runCatching {
                val arr = JSONArray(tx.activity_json)
                (0 until arr.length()).map { arr.getJSONObject(it) }
                    .filter { it.optString("message").startsWith("Carrier response") }
                    .map { Triple(it.optString("timestamp"), "Carrier · ${tx.service.ifBlank { "bundle" }} → ${tx.recharge}", it.optString("message").removePrefix("Carrier response: ")) }
            }.getOrDefault(emptyList())
        }
        val stored = sms.map { Triple(it.timestamp, "${it.direction.replaceFirstChar { c -> c.uppercase() }} · ${it.phone}", it.body) }
        val messages = (carrier + stored).sortedByDescending { it.first }

        results.addView(Cards.section(ctx, "MESSAGES (${messages.size})"))
        if (messages.isEmpty()) {
            results.addView(Cards.empty(ctx, "No carrier confirmations or SMS for $number."))
        } else {
            messages.forEach { (time, from, body) ->
                results.addView(Cards.card(ctx) {
                    addView(Cards.headerRow(ctx, from))
                    addView(Cards.body(ctx, body).apply { setPadding(0, 8, 0, 8) })
                    addView(Cards.muted(ctx, formatTime(time)))
                })
            }
        }
    }

    companion object {
        private const val ARG_NUMBER = "number"
        fun newInstance(number: String? = null) = CustomerLookupFragment().apply {
            arguments = Bundle().apply { putString(ARG_NUMBER, number) }
        }
    }
}
