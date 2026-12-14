package com.wareejiye.system.ui.dialogs

import androidx.lifecycle.lifecycleScope
import com.wareejiye.system.data.CustomerEntity
import com.wareejiye.system.data.CustomerPackageEntity
import com.wareejiye.system.data.DeviceEntity
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.data.InvoiceEntity
import com.wareejiye.system.data.SeedData
import com.wareejiye.system.data.SimRouteEntity
import com.wareejiye.system.data.TransactionFilter
import com.wareejiye.system.ussd.OperatorPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

object DialogForms {

    fun blockCustomer(repo: HageRepository, operator: OperatorPrefs, onDone: () -> Unit): FormDialogFragment =
        FormDialogFragment.newInstance("Block customer", listOf("Phone number", "Reason")).apply {
            onSave = { values ->
                requireActivity().lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        repo.blockCustomer(values[0], values.getOrElse(1) { "" }, operator.displayName)
                    }
                    onDone()
                }
            }
        }

    /**
     * New customer + their package in one form. [packages] maps dropdown label -> price entry id
     * (one entry per exact package/price); [providers] = registered SIM numbers.
     */
    fun addCustomer(
        repo: HageRepository,
        packages: Map<String, String>,
        providers: List<String>,
        onDone: () -> Unit
    ): FormDialogFragment =
        FormDialogFragment.newInstance(
            "Add customer",
            listOf("Name", "Sender phone", "Recharge number", "Auto send", "Provider (SIM)", "Package category"),
            listOf("", "", "", "On", providers.firstOrNull().orEmpty(), ""),
            dropdowns = buildMap {
                put(3, listOf("On", "Off"))
                if (providers.isNotEmpty()) put(4, providers)
                if (packages.isNotEmpty()) put(5, packages.keys.toList())
            }
        ).apply {
            onSave = { v ->
                requireActivity().lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val sender = v[1].trim()
                        repo.addCustomer(
                            CustomerEntity(
                                id = SeedData.newId(),
                                phone = sender,
                                recharge_number = v[2].trim(),
                                preferred_service = "",
                                preferred_provider = v[4],
                                name = v[0].ifBlank { null },
                                created_at = Instant.now().toString(),
                                transaction_count = 0,
                                notes = ""
                            )
                        )
                        repo.setCustomerPackageExact(sender, packages[v[5]], v[4], v[3] != "Off")
                    }
                    onDone()
                }
            }
        }

    /** Edit customer and their exact package + provider together. */
    fun editCustomer(
        repo: HageRepository,
        existing: CustomerEntity,
        currentPackage: String,
        currentProvider: String,
        currentAutoSend: Boolean,
        packages: Map<String, String>,
        providers: List<String>,
        onDone: () -> Unit
    ): FormDialogFragment =
        FormDialogFragment.newInstance(
            "Edit customer",
            listOf("Name", "Recharge number", "Auto send", "Provider (SIM)", "Package category", "Notes", "Referred by (phone)"),
            listOf(existing.name.orEmpty(), existing.recharge_number, if (currentAutoSend) "On" else "Off",
                currentProvider.ifBlank { providers.firstOrNull().orEmpty() }, currentPackage, existing.notes, existing.referred_by),
            dropdowns = buildMap {
                put(2, listOf("On", "Off"))
                if (providers.isNotEmpty()) put(3, providers)
                if (packages.isNotEmpty()) put(4, packages.keys.toList())
            }
        ).apply {
            onSave = { v ->
                requireActivity().lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        repo.saveCustomer(
                            existing.copy(
                                name = v[0].ifBlank { null },
                                recharge_number = v[1].trim(),
                                preferred_provider = v[3],
                                notes = v.getOrElse(5) { "" },
                                // A customer cannot refer themselves; changing the referrer after the bonus is paid is not allowed.
                                referred_by = v.getOrElse(6) { "" }.filter(Char::isDigit).takeLast(9)
                                    .takeIf { it.length >= 7 && it != existing.phone.filter(Char::isDigit).takeLast(9) && !existing.referral_paid }
                                    ?: existing.referred_by.takeIf { existing.referral_paid }.orEmpty()
                            )
                        )
                        repo.setCustomerPackageExact(existing.phone, packages[v[4]], v[3], v[2] != "Off")
                    }
                    onDone()
                }
            }
        }

    fun addCustomerPackage(
        repo: HageRepository,
        existing: CustomerPackageEntity? = null,
        services: List<String> = emptyList(),
        providers: List<String> = emptyList(),
        onDone: () -> Unit
    ): FormDialogFragment =
        FormDialogFragment.newInstance(
            if (existing == null) "Add customer package" else "Edit package mapping",
            listOf("Sender phone", "Service", "Provider", "Price"),
            existing?.let { listOf(it.sender, it.service, it.provider, it.price.toString()) },
            dropdowns = buildMap {
                if (services.isNotEmpty()) put(1, services)
                if (providers.isNotEmpty()) put(2, providers)
            }
        ).apply {
            onSave = { values ->
                requireActivity().lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val pe = repo.allPrices().find { it.service == values[1] }
                        repo.saveCustomerPackage(
                            CustomerPackageEntity(
                                id = existing?.id ?: SeedData.newId(),
                                business = OperatorPrefs.DEFAULT_BUSINESS,
                                provider = values[2],
                                service = values[1],
                                sender = values[0],
                                enabled = existing?.enabled ?: true,
                                auto_send = existing?.auto_send ?: true,
                                price = values[3].toDoubleOrNull() ?: 0.0,
                                data_cost = pe?.data_cost ?: 0.0,
                                created_at = existing?.created_at ?: Instant.now().toString()
                            )
                        )
                    }
                    onDone()
                }
            }
        }

    /** Register SIM: the account is picked from the SIMs in this phone, which also sets its subscription. */
    fun registerSim(ctx: android.content.Context, repo: HageRepository, onDone: () -> Unit): FormDialogFragment = simForm(ctx, repo, null, onDone)

    /** SIM 1 / SIM 2 dropdown choices: the SIM cards in this phone (number, else slot label). */
    private fun simChoices(ctx: android.content.Context): List<String> =
        listOf("") + com.wareejiye.system.ussd.PhoneSims.list(ctx).map { it.number.ifBlank { it.label } }

    fun registerDevice(ctx: android.content.Context, repo: HageRepository, onDone: () -> Unit): FormDialogFragment =
        FormDialogFragment.newInstance(
            "Register device",
            listOf("Device name", "Subtitle", "Password", "Type (data/evc)", "SIM 1", "SIM 2"),
            dropdowns = mapOf(4 to simChoices(ctx), 5 to simChoices(ctx))
        ).apply {
            onSave = { values ->
                requireActivity().lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        repo.saveDevice(
                            DeviceEntity(
                                id = SeedData.newId(),
                                name = values[0],
                                subtitle = values[1],
                                password = values[2],
                                device_type = values[3],
                                battery_percent = 100,
                                online = true,
                                sim1 = values[4],
                                sim2 = values.getOrElse(5) { "" }
                            )
                        )
                    }
                    onDone()
                }
            }
        }

    fun editDevice(ctx: android.content.Context, repo: HageRepository, d: DeviceEntity, onDone: () -> Unit): FormDialogFragment =
        FormDialogFragment.newInstance(
            "Edit device",
            listOf("Device name", "Subtitle", "Password", "Type (data/evc)", "SIM 1", "SIM 2", "Battery %", "Online (yes/no)"),
            listOf(d.name, d.subtitle, d.password, d.device_type, d.sim1, d.sim2,
                d.battery_percent.toString(), if (d.online) "yes" else "no"),
            dropdowns = mapOf(4 to simChoices(ctx), 5 to simChoices(ctx))
        ).apply {
            onSave = { v ->
                requireActivity().lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        repo.saveDevice(
                            d.copy(
                                name = v[0], subtitle = v[1], password = v[2], device_type = v[3],
                                sim1 = v[4], sim2 = v[5],
                                battery_percent = v[6].toIntOrNull()?.coerceIn(0, 100) ?: d.battery_percent,
                                online = v[7].trim().lowercase() in setOf("yes", "y", "true", "1", "online")
                            )
                        )
                    }
                    onDone()
                }
            }
        }

    fun editSimRoute(ctx: android.content.Context, repo: HageRepository, r: SimRouteEntity, onDone: () -> Unit): FormDialogFragment = simForm(ctx, repo, r, onDone)

    private fun simForm(ctx: android.content.Context, repo: HageRepository, existing: SimRouteEntity?, onDone: () -> Unit): FormDialogFragment {
        val sims = com.wareejiye.system.ussd.PhoneSims.list(ctx)
        val current = existing?.let { com.wareejiye.system.ussd.PhoneSims.bySubscription(ctx, it.subscription_id)?.label }
        val hints = mutableListOf("SIM number", "Account (phone SIM)", "SIM phone", "Service type")   // PINs: Settings → Security
        val defaults = mutableListOf(
            existing?.sim_no.orEmpty(), current.orEmpty(),
            if (existing?.network.equals("Telesom", true)) "Telesom" else "Somtel",
            existing?.service ?: "Bundle"
        )
        // Balance and min balance are not editable: balance comes from *999# / Somtel SMS.
        return FormDialogFragment.newInstance(
            if (existing == null) "Register SIM" else "Edit SIM route",
            hints, defaults,
            dropdowns = mapOf(
                1 to sims.map { it.label }.ifEmpty { listOf("No SIM detected — allow Phone permission") },
                // Somtel = sends bundles; Telesom = receives ZAAD payments and sends wallet refunds.
                2 to listOf("Somtel", "Telesom")
            )
        ).apply {
            onSave = { v ->
                val picked = sims.firstOrNull { it.label == v[1] }
                requireActivity().lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val base = existing ?: SimRouteEntity(
                            id = SeedData.newId(), sim_no = "", account_no = "", network = "", service = "",
                            balance = 0.0, enabled = true, sim_pin = "", device_id = "", min_balance = 0.0
                        )
                        repo.saveSimRoute(
                            base.copy(
                                sim_no = v[0].ifBlank { picked?.number.orEmpty() },
                                account_no = picked?.let { "SIM ${it.slot + 1}" } ?: base.account_no,
                                network = if (v[2].equals("Telesom", true)) "Telesom" else "Somtel",
                                service = v[3],
                                sim_pin = "",
                                subscription_id = picked?.subscriptionId ?: base.subscription_id,
                                balance = v.getOrNull(5)?.toDoubleOrNull() ?: base.balance,
                                min_balance = v.getOrNull(6)?.toDoubleOrNull() ?: base.min_balance
                            )
                        )
                    }
                    onDone()
                }
            }
        }
    }

    /** Manual order: sender, recharge and one exact package (its service + price fill in automatically). */
    fun manualOrder(repo: HageRepository, packages: Map<String, String>, onDone: () -> Unit): FormDialogFragment =
        orderForm("New order", repo, packages) { sender, recharge, service, price ->
            repo.createManualOrder(sender, recharge, service, price)
        }.apply { onFormDone = onDone }

    /** Pre-order: the bundle is sent at "Send at" once the customer has paid. */
    fun preOrder(repo: HageRepository, packages: Map<String, String>, onDone: () -> Unit): FormDialogFragment {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        val defaultAt = fmt.format(java.time.LocalDateTime.now().plusMinutes(10))
        return FormDialogFragment.newInstance(
            "New pre-order",
            listOf("Sender", "Recharge", "Package", "Send at (date & time)"),
            listOf("", "", "", defaultAt),
            dropdowns = if (packages.isEmpty()) emptyMap() else mapOf(2 to packages.keys.toList())
        ).apply {
            onSave = { v ->
                requireActivity().lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val pkg = packages[v[2]]?.let { id -> repo.allPrices().firstOrNull { it.id == id } }
                        val at = runCatching {
                            java.time.LocalDateTime.parse(v[3], fmt).atZone(java.time.ZoneId.systemDefault()).toInstant().toString()
                        }.getOrNull()
                        if (pkg != null) repo.createPreOrder(v[0].trim(), v[1].trim(), pkg.service, pkg.amount, at)
                    }
                    onDone()
                }
            }
        }
    }

    private fun orderForm(
        title: String,
        repo: HageRepository,
        packages: Map<String, String>,
        create: suspend (sender: String, recharge: String, service: String, price: Double) -> Unit
    ): FormDialogFragment =
        FormDialogFragment.newInstance(
            title,
            listOf("Sender", "Recharge", "Package"),
            dropdowns = if (packages.isEmpty()) emptyMap() else mapOf(2 to packages.keys.toList())
        ).apply {
            onSave = { v ->
                val done = onFormDone
                requireActivity().lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val pkg = packages[v[2]]?.let { id -> repo.allPrices().firstOrNull { it.id == id } }
                        if (pkg != null) create(v[0].trim(), v[1].trim(), pkg.service, pkg.amount)
                    }
                    done()
                }
            }
        }

    fun changePassword(onDone: () -> Unit): ChangePasswordDialogFragment =
        ChangePasswordDialogFragment().apply { onSuccess = onDone }

    fun addInvoice(repo: HageRepository, onDone: () -> Unit): FormDialogFragment =
        FormDialogFragment.newInstance("Add invoice", listOf("Title", "Amount", "Reference")).apply {
            onSave = { values ->
                requireActivity().lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        repo.saveInvoice(
                            InvoiceEntity(
                                id = SeedData.newId(),
                                reference = values[2],
                                title = values[0],
                                amount = values[1].toDoubleOrNull() ?: 0.0,
                                status = "Due",
                                created_at = Instant.now().toString(),
                                due_date = Instant.now().toString(),
                                paid_date = null
                            )
                        )
                    }
                    onDone()
                }
            }
        }

    fun filterTransactions(current: TransactionFilter, callback: (TransactionFilter) -> Unit): FilterTransactionsDialogFragment =
        FilterTransactionsDialogFragment.newInstance(current).apply { onApply = callback }
}
