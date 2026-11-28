package com.hage.system.ui.packages

import android.os.Bundle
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
        // Service is typed freely (e.g. "Casri Bundle"); other forms pick packages from dropdowns.
        val service = FormDialogUi.addField(
            container, layoutInflater, "Service",
            value = args.getString(ARG_SERVICE).orEmpty()
        )

        val autoSend = addAutoSendSwitch(container, args.getBoolean(ARG_AUTO_SEND, true))

        val price = FormDialogUi.addField(
            container, layoutInflater, "Price (ex: 2000)",
            value = args.getString(ARG_PRICE).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        val data = FormDialogUi.addField(
            container, layoutInflater, "Data (ex: 12)",
            value = args.getString(ARG_DATA).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        val minAmount = FormDialogUi.addField(
            container, layoutInflater, "Minimum payment (blank = price)",
            value = args.getString(ARG_MIN).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        minAmount.helperText = "Less than this → order waits for the customer to top up"
        val maxAmount = FormDialogUi.addField(
            container, layoutInflater, "Maximum payment (blank = no limit)",
            value = args.getString(ARG_MAX).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        maxAmount.helperText = "More than this → kept as customer balance. Excess over the price is always kept as balance"
        // USSD is a fixed template: *CODE*{RECHARGE}*AMOUNT*{PIN}# — only CODE and AMOUNT are typed.
        val existingUssd = args.getString(ARG_USSD).orEmpty()
        val parts = USSD_TEMPLATE.find(existingUssd)?.groupValues
        // Limited bundles dial *134*…, Unlimited *137*… — Limited is the default.
        val type = addDropdown(container, "Bundle type", arrayOf("Limited", "Unlimited"),
            if (parts?.get(1) == UNLIMITED_CODE) "Unlimited" else "Limited")
        val ussdCode = FormDialogUi.addField(
            container, layoutInflater, "USSD code (ex: 134)",
            value = parts?.get(1) ?: "134",
            inputType = InputType.TYPE_CLASS_NUMBER
        )
        val ussdAmount = FormDialogUi.addField(
            container, layoutInflater, "USSD amount (ex: 12)",
            value = parts?.get(2).orEmpty(),
            inputType = InputType.TYPE_CLASS_NUMBER
        )
        (type.editText as? android.widget.AutoCompleteTextView)?.setOnItemClickListener { _, _, pos, _ ->
            ussdCode.editText?.setText(if (pos == 1) UNLIMITED_CODE else LIMITED_CODE)
        }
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
                autoSend = autoSend.isChecked,
                price = price.text().toDoubleOrNull() ?: 0.0,
                data = data.text().toDoubleOrNull() ?: 0.0,
                ussdCode = if (ussdCode.text().isBlank() || ussdAmount.text().isBlank()) "" else buildUssd(),
                bundleValue = args.getString(ARG_BUNDLE_VALUE)?.toDoubleOrNull() ?: 0.0,
                minAmount = minAmount.text().toDoubleOrNull() ?: 0.0,
                maxAmount = maxAmount.text().toDoubleOrNull() ?: 0.0
            )
            val error = when {
                input.provider.isBlank() -> "Choose a provider"
                input.service.isBlank() -> "Choose a service"
                input.price <= 0 -> "Enter the price the customer must pay"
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
        val gap = resources.getDimensionPixelSize(R.dimen.space_md)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_field)
            setPadding(gap, gap, gap, gap)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = gap }
        }
        val toggle = SwitchMaterial(ctx).apply {
            text = "Auto Send?"
            isChecked = checked
            setTextColor(ContextCompat.getColor(ctx, R.color.hage_on_surface))
        }
        box.addView(toggle)
        box.addView(TextView(ctx).apply {
            text = "When enabled, the system can send using this package's route automatically where applicable. " +
                "Turn off if you send manually only."
            textSize = 12f
            setTextColor(ContextCompat.getColor(ctx, R.color.hage_muted))
        })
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
        private const val LIMITED_CODE = "134"
        private const val UNLIMITED_CODE = "137"
        private const val ARG_USSD = "ussd"
        /** Matches a saved code like *134*{RECHARGE}*12*{PIN}# → (code, amount). */
        private val USSD_TEMPLATE = Regex("""^\*(\d+)\*\{RECHARGE\}\*([\d.]+)\*\{PIN\}#$""")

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
