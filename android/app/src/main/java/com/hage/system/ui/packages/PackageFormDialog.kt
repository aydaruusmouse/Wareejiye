package com.hage.system.ui.packages

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import com.hage.system.R
import com.hage.system.databinding.DialogFormSheetBinding
import com.hage.system.ui.dialogs.FormDialogUi

/** Values entered in the Add / Edit Package form. */
data class PackageInput(
    val business: String,
    val provider: String,
    val service: String,
    val autoSend: Boolean,
    val price: Double,
    val data: Double,
    val ussdCode: String,
    /** USD taken from the reseller balance for this bundle. */
    val bundleValue: Double = 0.0,
    val minAmount: Double = 0.0,
    val maxAmount: Double = 0.0
)

/**
 * Manage Packages → Add / Edit Package. Business, Provider and Service are dropdowns of known values
 * (a new value can be typed); Auto Send decides whether Module B dispatches matching orders on its own.
 */
class PackageFormDialog : androidx.appcompat.app.AppCompatDialogFragment() {
    var onSave: (PackageInput) -> Unit = {}

    private var _binding: DialogFormSheetBinding? = null
    private val binding get() = _binding!!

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
        val args = requireArguments()
        val editing = args.getBoolean(ARG_EDITING)

        binding.dialogTitle.text = if (editing) "Edit Package" else "Add Package"
        binding.dialogSubtitle.text = "Bundle price used to validate customer payments"
        binding.dialogSubtitle.isVisible = true
        binding.dialogIcon.setImageResource(R.drawable.ic_form_package)
        binding.btnSave.text = "Save"

        val container = binding.fieldsContainer
        val provider = addDropdown(container, "Provider", args.getStringArray(ARG_PROVIDERS).orEmpty(), args.getString(ARG_PROVIDER).orEmpty())
        // Service: dropdown of the package categories (Casri Bundle, Dhamays Unlimited, VIP bundle …) plus names in use.
        // Service = one of the package categories only (created on Packages → Categories). The category sets the USSD code.
        val cats = com.hage.system.data.Categories.known(requireContext())          // code → name
        val existingCode = USSD_TEMPLATE.find(args.getString(ARG_USSD).orEmpty())?.groupValues?.get(1)
        val startName = existingCode?.let { cats[it] }
            ?: cats.values.firstOrNull { it.equals(args.getString(ARG_SERVICE).orEmpty(), true) }.orEmpty()
        val service = addDropdown(container, "Service", cats.values.toTypedArray(), startName)
        (service.editText as? android.widget.AutoCompleteTextView)?.apply { inputType = InputType.TYPE_NULL; keyListener = null }


        val data = FormDialogUi.addField(
            container, layoutInflater, "Data (ex: 12)",
            value = args.getString(ARG_DATA).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        val minAmount = FormDialogUi.addField(
            container, layoutInflater, "Min price",
            value = args.getString(ARG_MIN)?.takeIf { (it.toDoubleOrNull() ?: 0.0) > 0 } ?: args.getString(ARG_PRICE).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        val maxAmount = FormDialogUi.addField(
            container, layoutInflater, "Max price",
            value = args.getString(ARG_PRICE).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        // Rows: Provider | Service, Min | Max price.
        FormDialogUi.pairRow(container, provider, service)
        FormDialogUi.pairRow(container, minAmount, maxAmount)
        minAmount.helperText = "Below min → ask top-up"
        maxAmount.helperText = "Min–max: bundle sent, no extra"
        // Max amount sent automatically: above the max price up to this, the bundle is sent and the rest goes to the wallet.
        val capAmount = FormDialogUi.addField(
            container, layoutInflater, "Max amount (auto send)",
            value = args.getString(ARG_MAX).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        capAmount.helperText = "Up to this: send + rest to wallet. Above: Pending"
        // Provider = the data SIM (the enabled non-Telesom SIM that sends bundles), picked automatically.
        // Not selectable: always the data SIM created on SIM Routes.
        (provider.editText as? android.widget.AutoCompleteTextView)?.apply {
            isEnabled = false; setAdapter(null); keyListener = null
        }
        provider.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_NONE
        provider.helperText = "Data SIM"
        viewLifecycleOwner.lifecycleScope.launch {
            val sim = com.hage.system.HageApplication.instance.db.simRouteDao().getAll()
                .firstOrNull { it.enabled && !it.network.equals("Telesom", true) }?.sim_no
            (provider.editText as? android.widget.AutoCompleteTextView)?.setText(sim ?: provider.text().ifBlank { "" }, false)
            if (sim == null) provider.helperText = "No data SIM — add one on SIM Routes"
        }
        // USSD is a fixed template: *CODE*{RECHARGE}*AMOUNT*{PIN}# — only CODE and AMOUNT are typed.
        val existingUssd = args.getString(ARG_USSD).orEmpty()
        val parts = USSD_TEMPLATE.find(existingUssd)?.groupValues
        val ussdCode = FormDialogUi.addField(
            container, layoutInflater, "USSD code",
            value = cats.entries.firstOrNull { it.value == startName }?.key ?: parts?.get(1).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER
        )
        // Read-only: comes from the chosen category.
        ussdCode.editText?.apply { isFocusable = false; isCursorVisible = false; keyListener = null }
        ussdCode.helperText = "Set by the Service category"
        (service.editText as? android.widget.AutoCompleteTextView)?.setOnItemClickListener { _, _, _, _ ->
            val code = cats.entries.firstOrNull { it.value == service.text() }?.key.orEmpty()
            ussdCode.editText?.setText(code)
        }
        val ussdAmount = FormDialogUi.addField(
            container, layoutInflater, "USSD amount (ex: 12)",
            value = parts?.get(2).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER
        )
        FormDialogUi.pairRow(container, ussdCode, ussdAmount)
        fun buildUssd() = "*${ussdCode.text()}*{RECHARGE}*${ussdAmount.text()}*{PIN}#"
        fun showPreview() { ussdAmount.helperText = "Dials: ${buildUssd()}" }
        showPreview()
        ussdCode.editText?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = showPreview()
        })
        ussdAmount.editText?.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = showPreview()
        })

        binding.btnSave.setOnClickListener {
            val input = PackageInput(
                business = com.hage.system.ussd.OperatorPrefs.DEFAULT_BUSINESS,
                provider = provider.text(),
                service = service.text(),
                autoSend = true,   // auto send is set per customer (Customer form), not per package
                price = maxAmount.text().toDoubleOrNull() ?: minAmount.text().toDoubleOrNull() ?: 0.0,   // charged = max price
                data = data.text().toDoubleOrNull() ?: 0.0,
                ussdCode = if (ussdCode.text().isBlank() || ussdAmount.text().isBlank()) "" else buildUssd(),
                bundleValue = args.getString(ARG_BUNDLE_VALUE)?.toDoubleOrNull() ?: 0.0,
                minAmount = minAmount.text().toDoubleOrNull() ?: 0.0,
                maxAmount = capAmount.text().toDoubleOrNull() ?: 0.0
            )
            val error = when {
                input.provider.isBlank() -> "Choose a provider"
                input.service.isBlank() -> "Choose a service"
                input.minAmount <= 0 -> "Enter the min price"
                input.price < input.minAmount -> "Max price must be at least the min price"
                input.maxAmount > 0 && input.maxAmount < input.price -> "Max amount must be at least the max price"
                input.minAmount > 0 && input.maxAmount > 0 && input.maxAmount < input.minAmount -> "Maximum must be more than minimum"
                else -> null
            }
            if (error != null) {
                Toast.makeText(requireContext(), error, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            onSave(input)
            dismiss()
        }
        binding.btnCancel.setOnClickListener { dismiss() }
        binding.btnClose.setOnClickListener { dismiss() }
    }

    private fun TextInputLayout.text() = editText?.text?.toString()?.trim().orEmpty()

    private fun addDropdown(container: LinearLayout, hint: String, options: Array<out String>, value: String): TextInputLayout =
        FormDialogUi.addDropdown(container, hint, options.toList(), value)

    private fun addAutoSendSwitch(container: LinearLayout, checked: Boolean): SwitchMaterial {
        val ctx = container.context
        // Compact one-line switch.
        val gap = resources.getDimensionPixelSize(R.dimen.space_sm)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_field)
            setPadding(gap * 2, 0, gap, 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = gap }
        }
        val toggle = SwitchMaterial(ctx).apply {
            text = "Auto Send"
            textSize = 14f
            isChecked = checked
            minHeight = 0
            minimumHeight = (40 * resources.displayMetrics.density).toInt()
            setTextColor(ContextCompat.getColor(ctx, R.color.hage_on_surface))
        }
        box.addView(toggle)
        container.addView(box)
        return toggle
    }

    override fun onStart() {
        super.onStart()
        FormDialogUi.sizeWindow(dialog)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_EDITING = "editing"
        private const val ARG_BUSINESSES = "businesses"
        private const val ARG_PROVIDERS = "providers"
        private const val ARG_SERVICES = "services"
        private const val ARG_BUSINESS = "business"
        private const val ARG_PROVIDER = "provider"
        private const val ARG_SERVICE = "service"
        private const val ARG_AUTO_SEND = "auto_send"
        private const val ARG_PRICE = "price"
        private const val ARG_DATA = "data"
        private const val ARG_BUNDLE_VALUE = "bundle_value"
        private const val ARG_MIN = "min_amount"
        private const val ARG_MAX = "max_amount"
        private const val ARG_USSD = "ussd"
        /** Matches a saved code like *134*{RECHARGE}*12*{PIN}# → (code, amount). */
        private val USSD_TEMPLATE = Regex("""^\*(\d+)\*\{RECHARGE\}\*(\d+)\*\{PIN\}#$""")

        fun newInstance(
            existing: PackageInput?,
            businesses: List<String>,
            providers: List<String>,
            services: List<String>
        ) = PackageFormDialog().apply {
            arguments = bundleOf(
                ARG_EDITING to (existing != null),
                ARG_BUSINESSES to businesses.toTypedArray(),
                ARG_PROVIDERS to providers.toTypedArray(),
                ARG_SERVICES to services.toTypedArray(),
                ARG_BUSINESS to (existing?.business ?: businesses.firstOrNull().orEmpty()),
                ARG_PROVIDER to (existing?.provider ?: providers.firstOrNull().orEmpty()),
                ARG_SERVICE to existing?.service.orEmpty(),
                ARG_AUTO_SEND to (existing?.autoSend ?: true),
                ARG_PRICE to existing?.price?.let { trim(it) }.orEmpty(),
                ARG_DATA to existing?.data?.let { trim(it) }.orEmpty(),
                ARG_BUNDLE_VALUE to existing?.bundleValue?.takeIf { it > 0 }?.let { trim(it) }.orEmpty(),
                ARG_MIN to existing?.minAmount?.takeIf { it > 0 }?.let { trim(it) }.orEmpty(),
                ARG_MAX to existing?.maxAmount?.takeIf { it > 0 }?.let { trim(it) }.orEmpty(),
                ARG_USSD to existing?.ussdCode.orEmpty()
            )
        }

        private fun trim(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
    }
}
