package com.wareejiye.system.data

import com.wareejiye.system.ussd.OperatorPrefs
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

data class TransactionFilter(
    val status: String = "All",
    val query: String = "",
    val provider: String = "",
    val todayOnly: Boolean = true
)

class HageRepository(private val db: HageRoomDatabase) {

    suspend fun allTransactions() = db.transactionDao().getAll()

    /** Earlier payments combined into an order: order id (first 8 chars) → their total. */
    suspend fun combinedPaid(): Map<String, Double> {
        val rx = Regex("""into order ([0-9a-f]{8})""")
        return db.transactionDao().getAll().filter { it.status == "Combined" }
            .mapNotNull { t -> rx.find(t.failure_reason.orEmpty() + " " + t.activity_json)?.groupValues?.get(1)?.let { it to t.price } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
    }
    suspend fun transaction(id: String) = db.transactionDao().getById(id)
    suspend fun allCustomers() = db.customerDao().getAll()
    suspend fun customer(id: String) = db.customerDao().getAll().find { it.id == id }
    suspend fun allSimRoutes() = db.simRouteDao().getAll()
    suspend fun allBlocked() = db.blockedDao().getAll()
    suspend fun allPrices() = db.priceDao().getAll()
    suspend fun allCustomerPackages() = db.customerPackageDao().getAll()
    suspend fun allDevices() = db.deviceDao().getAll()
    suspend fun allInvoices() = db.invoiceDao().getAll()

    suspend fun filterTransactions(filter: TransactionFilter): List<TransactionEntity> {
        var list = db.transactionDao().getAll()
        if (filter.todayOnly) list = list.filter { isToday(it.created_at) }
        if (filter.status != "All") list = list.filter { it.status == filter.status }
        if (filter.provider.isNotBlank()) list = list.filter { it.provider.contains(filter.provider, true) }
        if (filter.query.isNotBlank()) {
            val q = filter.query.lowercase()
            list = list.filter {
                it.sender.contains(q, true) || it.recharge.contains(q, true) ||
                    it.service.contains(q, true) || it.id.contains(q, true)
            }
        }
        return list
    }

    /** Pre-orders (any outcome) plus orders currently scheduled for a later time. */
    suspend fun preOrders() = db.transactionDao().getAll().filter {
        it.is_preorder || it.status == "Scheduled" || it.status == "PreOrder" || (it.status == "Pending" && it.scheduled_at != null)
    }

    suspend fun allSms() = db.smsDao().getAll()

    /** Customer lookup: every transaction where the number is the sender or the recharge number. */
    suspend fun transactionsForNumber(number: String): List<TransactionEntity> {
        val q = number.trim()
        if (q.isEmpty()) return emptyList()
        return db.transactionDao().getAll().filter { it.sender.contains(q) || it.recharge.contains(q) }
    }

    /** Customer lookup: stored SMS that came from or mention the number (carrier confirmations). */
    suspend fun smsForNumber(number: String): List<SmsMessageEntity> {
        val q = number.trim()
        if (q.isEmpty()) return emptyList()
        return db.smsDao().getAll().filter { it.phone.contains(q) || it.body.contains(q) }
    }

    /** Campaign record: name in "phone", its group kind in "sim_type" (messages share it). */
    suspend fun saveBroadcast(body: String, campaign: String, kind: String) {
        db.smsDao().insert(
            SmsMessageEntity(
                id = UUID.randomUUID().toString(),
                phone = campaign,
                body = body,
                direction = "broadcast",
                sim_type = kind,
                timestamp = Instant.now().toString(),
                processed = true
            )
        )
    }

    suspend fun blockCustomer(phone: String, reason: String, blockedBy: String) {
        db.blockedDao().upsert(
            BlockedCustomerEntity(
                id = UUID.randomUUID().toString(),
                phone = phone.trim(),
                reason = reason.ifBlank { "Blocked by operator" },
                blocked_at = Instant.now().toString(),
                blocked_by = blockedBy
            )
        )
    }

    /** Removing a number from the block list moves its directory record back to Active. */
    suspend fun unblockCustomer(id: String) {
        val entry = db.blockedDao().getAll().find { it.id == id } ?: return
        db.blockedDao().delete(id)
        reactivate(entry.phone)
    }

    suspend fun unblockByPhone(phone: String) {
        db.blockedDao().deleteByPhone(phone)
        reactivate(phone)
    }

    private suspend fun reactivate(phone: String) {
        val customer = db.customerDao().getByPhone(phone) ?: return
        db.customerDao().upsert(customer.copy(status = "Active"))
    }

    /** Deactivating moves the customer to the Blocked tab; their next payment becomes a Blocked transaction. */
    suspend fun deactivateCustomer(id: String, blockedBy: String) {
        val customer = customer(id) ?: return
        db.customerDao().upsert(customer.copy(status = "Inactive"))
        if (db.blockedDao().getByPhone(customer.phone) == null) {
            blockCustomer(customer.phone, "Deactivated from Mobile Customers", blockedBy)
        }
    }

    /** Active customers; Service shows the attached customer package when the customer record has none. */
    suspend fun activeCustomers(): List<CustomerEntity> {
        val packages = db.customerPackageDao().getAll().filter { it.enabled }.associateBy { it.sender }
        return db.customerDao().getAll().filter { it.status == "Active" }.map { c ->
            val pkg = packages[c.phone]
            if (pkg != null && pkg.service.isNotBlank()) c.copy(preferred_service = pkg.service) else c
        }
    }

    suspend fun saveCustomer(customer: CustomerEntity) = db.customerDao().upsert(customer)

    /** New directory customer plus the customer package Module A resolves their bundle from. */
    suspend fun addCustomer(customer: CustomerEntity) {
        db.customerDao().upsert(customer)
        ensurePackage(customer.phone, customer.preferred_service, customer.preferred_provider)
    }

    private suspend fun ensurePackage(sender: String, service: String, provider: String) {
        if (service.isBlank() || db.customerPackageDao().getAnyBySender(sender) != null) return
        val price = db.priceDao().getByService(service)
        db.customerPackageDao().upsert(
            CustomerPackageEntity(
                id = UUID.randomUUID().toString(),
                business = OperatorPrefs.DEFAULT_BUSINESS,
                provider = provider,
                service = service,
                sender = sender,
                enabled = true,
                auto_send = true,
                price = price?.amount ?: 0.0,
                data_cost = price?.data_cost ?: 0.0,
                created_at = Instant.now().toString()
            )
        )
    }
    suspend fun deleteCustomer(id: String) = db.customerDao().delete(id)

    /** Each active customer with their package (null = not assigned yet). */
    suspend fun customerRows(): List<Pair<CustomerEntity, CustomerPackageEntity?>> {
        val packages = db.customerPackageDao().getAll().associateBy { it.sender }
        return activeCustomers().map { it to packages[it.phone] }
    }

    /** Dropdown label for one package price point, e.g. "Casri Bundle · $0.12 · price 2,000". */
    fun packageLabel(p: PriceEntryEntity): String =
        "${p.service} · ${com.wareejiye.system.ui.formatMoney(p.data_cost)} · price ${"%,.0f".format(p.amount)}"

    /** Every enabled package price point for dropdowns: label -> price entry id. */
    suspend fun packageChoices(): Map<String, String> =
        db.priceDao().getAll().filter { it.enabled && it.service.isNotBlank() }
            .sortedWith(compareBy({ it.amount }, { it.service }))
            .associate { packageLabel(it) to it.id }

    /** Sets the sender's package to one exact price entry and its provider (SIM number). */
    suspend fun setCustomerPackageExact(sender: String, priceId: String?, provider: String, autoSend: Boolean? = null) {
        val price = priceId?.let { db.priceDao().getById(it) } ?: return
        val existing = db.customerPackageDao().getAnyBySender(sender)
        db.customerPackageDao().upsert(
            (existing ?: CustomerPackageEntity(
                id = UUID.randomUUID().toString(), business = OperatorPrefs.DEFAULT_BUSINESS, provider = "",
                service = price.service, sender = sender, enabled = true, auto_send = true,
                price = 0.0, data_cost = 0.0, created_at = Instant.now().toString()
            )).copy(
                service = price.service,
                provider = provider.ifBlank { existing?.provider.orEmpty() },
                price = price.amount,
                data_cost = price.data_cost,
                auto_send = autoSend ?: existing?.auto_send ?: true
            )
        )
        db.customerDao().getByPhone(sender)?.let { db.customerDao().upsert(it.copy(preferred_service = price.service)) }
    }

    /** Sets (or creates) the sender's package to [service]; blank service leaves it unchanged. */
    suspend fun setCustomerPackage(sender: String, service: String) {
        if (service.isBlank()) return
        val price = db.priceDao().getByService(service)
        val existing = db.customerPackageDao().getAnyBySender(sender)
        db.customerPackageDao().upsert(
            (existing ?: CustomerPackageEntity(
                id = UUID.randomUUID().toString(), business = OperatorPrefs.DEFAULT_BUSINESS, provider = "",
                service = service, sender = sender, enabled = true, auto_send = true,
                price = 0.0, data_cost = 0.0, created_at = Instant.now().toString()
            )).copy(
                service = service,
                provider = price?.provider ?: existing?.provider.orEmpty(),
                price = price?.amount ?: existing?.price ?: 0.0,
                data_cost = price?.data_cost ?: existing?.data_cost ?: 0.0
            )
        )
        db.customerDao().getByPhone(sender)?.let { db.customerDao().upsert(it.copy(preferred_service = service)) }
    }

    suspend fun savePrice(entry: PriceEntryEntity) = db.priceDao().upsert(entry)
    suspend fun deletePrice(id: String) = db.priceDao().delete(id)
    suspend fun togglePrice(id: String, enabled: Boolean) {
        val entry = db.priceDao().getById(id) ?: return
        db.priceDao().upsert(entry.copy(enabled = enabled))
    }

    suspend fun saveCustomerPackage(pkg: CustomerPackageEntity) = db.customerPackageDao().upsert(pkg)
    suspend fun deleteCustomerPackage(id: String) = db.customerPackageDao().delete(id)
    suspend fun toggleCustomerPackage(id: String, enabled: Boolean) {
        val pkg = db.customerPackageDao().getById(id) ?: return
        db.customerPackageDao().upsert(pkg.copy(enabled = enabled))
    }

    suspend fun saveSimRoute(route: SimRouteEntity) = db.simRouteDao().upsert(route)
    suspend fun deleteSimRoute(id: String) = db.simRouteDao().delete(id)
    suspend fun toggleSimRoute(id: String, enabled: Boolean) {
        val route = db.simRouteDao().getById(id) ?: return
        db.simRouteDao().upsert(route.copy(enabled = enabled))
    }

    suspend fun saveDevice(device: DeviceEntity) = db.deviceDao().upsert(device)
    suspend fun deleteDevice(id: String) = db.deviceDao().delete(id)

    suspend fun saveInvoice(invoice: InvoiceEntity) = db.invoiceDao().upsert(invoice)
    suspend fun deleteInvoice(id: String) = db.invoiceDao().delete(id)
    suspend fun markInvoicePaid(id: String) {
        val inv = db.invoiceDao().getAll().find { it.id == id } ?: return
        db.invoiceDao().upsert(inv.copy(status = "Paid", paid_date = Instant.now().toString()))
    }

    suspend fun createManualOrder(
        sender: String,
        recharge: String,
        service: String,
        price: Double,
        provider: String = "",
        status: String = "Pending"
    ): String = createTransaction(
        sender = sender, recharge = recharge, service = service, price = price,
        provider = provider.ifBlank { defaultProvider() }, status = status, scheduledAt = null
    )

    /** The reseller SIM used when nothing else is chosen: the first registered (enabled) SIM. */
    private suspend fun defaultProvider(): String = db.simRouteDao().getEnabled().firstOrNull()?.sim_no.orEmpty()

    /** What we already know about a sender: the customer and their package (for the New order form). */
    suspend fun orderPrefill(sender: String): Pair<CustomerEntity?, CustomerPackageEntity?> {
        val phone = sender.trim()
        if (phone.isBlank()) return null to null
        return db.customerDao().getByPhone(phone) to db.customerPackageDao().getAnyBySender(phone)
    }

    /**
     * New order from the app. Saves a new customer (with their package) when the sender is unknown.
     * [sendNow] = false → kept as Pending (not sent) until the operator taps "Send now" on the order.
     * [payment] = "Paid" or "Debit" (customer will pay later) — shown on the order's channel.
     */
    suspend fun createNewOrder(
        sender: String,
        recharge: String,
        customerName: String,
        priceId: String,
        payment: String,
        sendNow: Boolean
    ): String {
        val pkg = db.priceDao().getAll().firstOrNull { it.id == priceId } ?: error("Choose a package")
        val phone = sender.trim()
        val provider = pkg.provider.ifBlank { defaultProvider() }
        if (db.customerDao().getByPhone(phone) == null) {
            db.customerDao().upsert(
                CustomerEntity(
                    id = UUID.randomUUID().toString(),
                    phone = phone,
                    recharge_number = recharge.trim(),
                    preferred_service = pkg.service,
                    preferred_provider = provider,
                    name = customerName.trim().ifBlank { null },
                    created_at = Instant.now().toString(),
                    transaction_count = 0
                )
            )
        }
        if (db.customerPackageDao().getAnyBySender(phone) == null) setCustomerPackageExact(phone, pkg.id, provider)
        val id = createTransaction(
            sender = phone, recharge = recharge.trim(), service = pkg.service, price = pkg.amount,
            provider = provider, status = "Pending", scheduledAt = null
        )
        val tx = db.transactionDao().getById(id) ?: return id
        db.transactionDao().upsert(
            tx.copy(
                data = pkg.data_cost, profit = pkg.amount - pkg.data_cost,
                channel = "Manual · $payment",
                hold_reason = if (sendNow) null else HOLD_AUTO_SEND_OFF
            )
        )
        addActivity(id, if (sendNow) "New order ($payment) → sending now" else "New order ($payment) saved as Pending — tap Send now to process")
        return id
    }

    /**
     * New exchange order from the app: [sender] paid [amount] [currency]; the payout (at the rate in use) goes to
     * [receive] (blank = the sender). Saves a new customer when the sender is unknown.
     * [sendNow] = false → kept Pending until the operator taps "Send now".
     */
    suspend fun createExchangeOrder(
        ctx: android.content.Context,
        sender: String,
        receive: String,
        customerName: String,
        amount: Double,
        currency: String,
        sendNow: Boolean
    ): String {
        val phone = sender.trim()
        val to = receive.trim().ifBlank { phone }
        if (db.customerDao().getByPhone(phone) == null) {
            db.customerDao().upsert(
                CustomerEntity(
                    id = UUID.randomUUID().toString(), phone = phone, recharge_number = to,
                    preferred_service = SERVICE_EXCHANGE, preferred_provider = "",
                    name = customerName.trim().ifBlank { null }, created_at = Instant.now().toString(), transaction_count = 0
                )
            )
        }
        val q = Exchange.quote(ctx, currency, amount)
        val id = UUID.randomUUID().toString()
        val now = Instant.now().toString()
        val received = Exchange.money(amount, currency)
        val note = if (q != null) "Manual order: received $received → pays ${Exchange.money(q.amount, q.currency)} to $to at rate ${"%,.0f".format(q.rate)}"
            else "No exchange rate covers $received — add one in Exchange rates; it is paid then"
        db.transactionDao().upsert(
            TransactionEntity(
                id = id, business = OperatorPrefs.DEFAULT_BUSINESS, provider = "", service = SERVICE_EXCHANGE,
                sender = phone, recharge = to, price = amount, currency = currency, data = 0.0, profit = 0.0,
                channel = "Manual", account_no = "", sim_no = "", seller = "App", status = "Pending",
                process_time = null, created_at = now, scheduled_at = null,
                activity_json = JSONArray().put(jsonEvent(note, "status")).toString(),
                audit_json = JSONArray().put(jsonAudit("create", "Manual exchange order")).toString(),
                sms_fingerprint = null, failure_reason = if (q == null) note else null,
                hold_reason = when { q == null -> HOLD_NO_RATE; !sendNow -> HOLD_AUTO_SEND_OFF; else -> null },
                exchange_rate = q?.rate ?: 0.0, payout_amount = q?.amount ?: 0.0, payout_currency = q?.currency ?: ""
            )
        )
        addActivity(id, if (sendNow) "New order → sending now" else "New order saved as Pending — tap Send now to process")
        return id
    }

    /** New pre-order from the form: saves a new customer (and package) like a new order, then schedules it. */
    suspend fun createNewPreOrder(sender: String, recharge: String, customerName: String, priceId: String, scheduledAt: String?): String {
        val pkg = db.priceDao().getAll().firstOrNull { it.id == priceId } ?: error("Choose a package")
        val phone = sender.trim()
        val provider = pkg.provider.ifBlank { defaultProvider() }
        if (db.customerDao().getByPhone(phone) == null) {
            db.customerDao().upsert(
                CustomerEntity(
                    id = UUID.randomUUID().toString(), phone = phone, recharge_number = recharge.trim(),
                    preferred_service = pkg.service, preferred_provider = provider,
                    name = customerName.trim().ifBlank { null }, created_at = Instant.now().toString(), transaction_count = 0
                )
            )
        }
        if (db.customerPackageDao().getAnyBySender(phone) == null) setCustomerPackageExact(phone, pkg.id, provider)
        val id = createPreOrder(phone, recharge.trim(), pkg.service, pkg.amount, scheduledAt)
        db.transactionDao().getById(id)?.let { tx ->
            db.transactionDao().upsert(tx.copy(data = pkg.data_cost, profit = pkg.amount - pkg.data_cost, provider = provider))
        }
        return id
    }

    suspend fun createPreOrder(
        sender: String,
        recharge: String,
        service: String,
        price: Double,
        scheduledAt: String?
    ): String = createTransaction(
        sender = sender, recharge = recharge, service = service, price = price,
        provider = defaultProvider(), status = "PreOrder",
        scheduledAt = scheduledAt ?: Instant.now().plus(10, ChronoUnit.MINUTES).toString(),
        isPreOrder = true
    )

    suspend fun cleanupPreOrders() {
        val now = Instant.now()
        val all = preOrders()
        all.forEach { tx ->
            val created = parseInstant(tx.created_at) ?: return@forEach
            if (tx.status == "PreOrder" && created.isBefore(now.minus(10, ChronoUnit.MINUTES))) {
                db.transactionDao().upsert(tx.copy(status = "TimedOut", failure_reason = "Unpaid after 10 minutes"))
            }
        }
        db.transactionDao().deleteOlderThan("TimedOut", now.minus(2, ChronoUnit.DAYS).toString())
    }

    suspend fun resend(id: String) {
        val tx = db.transactionDao().getById(id) ?: return
        db.transactionDao().upsert(tx.copy(status = "Pending", failure_reason = null, hold_reason = null))
        addActivity(id, "Operator requested reSend → Pending")
        addAudit(id, "resend", "Order re-queued")
    }

    /**
     * The operator paid this exchange order by hand (worked manually instead of through the system). Settle it
     * WITHOUT dialling: mark it Transferred with a "manual" payout ref so Module B never pays it again. No money
     * leaves the phone — this only updates the order's record. Nothing is matched; the operator confirms.
     */
    suspend fun markSentManually(id: String) {
        val tx = db.transactionDao().getById(id) ?: return
        if (!tx.isExchange() || tx.hold_reason == HOLD_REFUND) return
        db.transactionDao().upsert(tx.copy(status = STATUS_TRANSFERRED, hold_reason = null, failure_reason = null,
            payout_ref = "manual", process_time = java.time.Instant.now().toString()))
        addActivity(id, "Marked as already sent manually by the operator (paid outside the system — not dialled)")
        addAudit(id, "manual_settle", "Settled manually (no USSD)")
    }

    /** Settles several Pending/Unsuccessful exchange orders as sent-by-hand. Returns how many were settled. */
    suspend fun markSentManuallyAll(ids: List<String>): Int {
        var n = 0
        ids.forEach { id ->
            val tx = db.transactionDao().getById(id) ?: return@forEach
            if (tx.isExchange() && tx.hold_reason != HOLD_REFUND && tx.status in listOf("Pending", "Unsuccessful")) {
                markSentManually(id); n++
            }
        }
        return n
    }

    /**
     * Cancel an exchange order that was not paid out:
     *  "refund" → refunded from the receiving number (ExchangeEngine, ends as Refunded);
     *  "keep"   → kept in the customer's balance and paid together with their next payment (same as below-minimum);
     *  else     → cancelled, no money back (e.g. an order entered by mistake).
     */
    /** Saves [phone] as a customer when it is not one yet (receive number = [receive], else the phone itself). */
    suspend fun ensureCustomer(phone: String, receive: String = "") {
        if (phone.isBlank() || db.customerDao().getByPhone(phone) != null) return
        db.customerDao().upsert(CustomerEntity(
            id = UUID.randomUUID().toString(), phone = phone, recharge_number = receive.ifBlank { phone },
            preferred_service = SERVICE_EXCHANGE, preferred_provider = "", name = null,
            created_at = Instant.now().toString(), transaction_count = 1
        ))
    }

    /** Every sender of an exchange order (including cancelled ones) is a customer: saves the ones missing. */
    suspend fun backfillExchangeCustomers() {
        val known = db.customerDao().getAll().map { it.phone }.toHashSet()
        db.transactionDao().getAll().filter { it.isExchange() && it.sender.isNotBlank() && it.sender !in known }
            .groupBy { it.sender }.forEach { (phone, txs) ->
                val first = txs.minByOrNull { it.created_at } ?: return@forEach
                db.customerDao().upsert(CustomerEntity(
                    id = UUID.randomUUID().toString(), phone = phone, recharge_number = first.recharge.ifBlank { phone },
                    preferred_service = SERVICE_EXCHANGE, preferred_provider = "", name = null,
                    created_at = first.created_at, transaction_count = txs.size
                ))
            }
    }

    suspend fun cancelExchange(id: String, mode: String) {
        val tx = db.transactionDao().getById(id) ?: return
        ensureCustomer(tx.sender, tx.recharge)   // a cancelled order's sender is still a customer
        val money = Exchange.money(tx.price, tx.currency)
        when (mode) {
            "refund" -> {
                db.transactionDao().upsert(tx.copy(status = "Pending", hold_reason = HOLD_REFUND, failure_reason = "Cancelled — refunding $money"))
                addActivity(id, "Cancelled by operator → refund $money to ${tx.sender}")
                addAudit(id, "cancel", "Cancelled, refund $money")
            }
            "keep" -> {
                db.transactionDao().upsert(tx.copy(status = "Pending", hold_reason = HOLD_BELOW_MIN,
                    failure_reason = "Cancelled — $money kept in the customer's balance; paid with their next payment"))
                addActivity(id, "Cancelled by operator → $money kept in ${tx.sender}'s balance (paid with their next payment, or refund it)")
                addAudit(id, "cancel", "Cancelled, $money kept as balance")
            }
            else -> cancel(id)
        }
    }

    /** Move every customer in category [from] to [to] (used when a category is renamed or deleted). */
    suspend fun setCategoryForCustomers(from: String, to: String) {
        db.customerDao().getAll().filter { it.category.equals(from, true) }.forEach { db.customerDao().upsert(it.copy(category = to)) }
    }

    suspend fun cancel(id: String) {
        val tx = db.transactionDao().getById(id) ?: return
        db.transactionDao().upsert(tx.copy(status = "Cancelled"))
        addActivity(id, "Order cancelled by operator")
        addAudit(id, "cancel", "Order cancelled")
    }

    /**
     * Cancels an order whose bundle was not sent and keeps the money for the sender: the sender is saved as a customer
     * (with [recharge] when given) and the amount goes to their wallet, so it can be refunded or used for a later bundle.
     * Returns the amount now held for them (0 when nothing was kept).
     */
    suspend fun cancelKeepMoney(id: String, recharge: String): Double {
        val tx = db.transactionDao().getById(id) ?: return 0.0
        val alreadyInWallet = tx.status == "Pending" && (tx.hold_reason == HOLD_TOPUP || tx.hold_reason == HOLD_KEPT_BALANCE)
        // "Send from balance" took the bundle price from the wallet; cancelling gives that back (the payment itself is
        // already in the wallet then). Otherwise the payment goes to the wallet.
        val sentFromBalance = Regex("""sent from balance[^"]*?price ([\d,]+(?:\.\d+)?)""").find(tx.activity_json)
            ?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()
        val add = when {
            tx.currency != "SLSH" -> 0.0
            sentFromBalance != null -> sentFromBalance
            alreadyInWallet -> 0.0
            else -> tx.price
        }
        val rc = recharge.filter { it.isDigit() }.ifBlank { tx.recharge }
        val existing = db.customerDao().getByPhone(tx.sender)
        val customer = (existing ?: CustomerEntity(
            id = UUID.randomUUID().toString(), phone = tx.sender, recharge_number = rc, preferred_service = "",
            preferred_provider = "", name = null, created_at = Instant.now().toString(), transaction_count = 1
        )).let { it.copy(recharge_number = it.recharge_number.ifBlank { rc }, balance = it.balance + add) }
        db.customerDao().upsert(customer)
        db.transactionDao().upsert(tx.copy(status = "Cancelled", hold_reason = null))
        addActivity(id, "Order cancelled by operator — SLSH " + "%,.0f".format(tx.price) + " kept as customer balance")
        addAudit(id, "cancel", "Cancelled, money kept for ${tx.sender}")
        return customer.balance
    }

    /** Operator sends a Pending order held because Auto Send is off. */
    suspend fun sendNow(id: String) {
        val tx = db.transactionDao().getById(id) ?: return
        db.transactionDao().upsert(tx.copy(hold_reason = null))
        addActivity(id, "Operator sent manually → Module B")
        addAudit(id, "send", "Manual send")
    }

    /**
     * Operator sends an order that was waiting for a top-up or kept as balance. The package price is taken from
     * the customer's balance (it can go below 0 = the customer owes), other waiting top-ups from the same number
     * are combined, and the [reference] is recorded on the order.
     */
    suspend fun sendNowFromBalance(id: String, reference: String) {
        val tx = db.transactionDao().getById(id) ?: return
        // Price of the bundle this order actually sends (its category + Data, e.g. Casri $0.12 → 2,000) — never the
        // customer's attached package (a Dhamays 6,000 package made 2,900 − 6,000 = −3,100 "owed" for a 2,000 bundle).
        val all = db.priceDao().getAll().filter { it.enabled && tx.service.isNotBlank() && it.service.equals(tx.service, true) }
        val price = (all.firstOrNull { tx.data > 0 && kotlin.math.abs(it.data_cost - tx.data) < 0.0001 }
            ?: all.firstOrNull { db.customerPackageDao().getAnyBySender(tx.sender)?.price == it.amount }
            ?: all.singleOrNull())?.amount ?: 0.0
        val customer = db.customerDao().getByPhone(tx.sender)
        val before = customer?.balance ?: 0.0
        val after = before - price
        customer?.let { db.customerDao().upsert(it.copy(balance = after)) }
        db.transactionDao().getAll()
            .filter { it.id != id && it.sender == tx.sender && it.status == "Pending" && (it.hold_reason == HOLD_TOPUP || it.hold_reason == HOLD_KEPT_BALANCE) }
            .forEach { w ->
                db.transactionDao().upsert(w.copy(status = "Combined", hold_reason = null,
                    failure_reason = "Combined into order ${id.take(8)} (sent manually)"))
            }
        val ref = reference.trim().ifBlank { "—" }
        db.transactionDao().upsert(tx.copy(hold_reason = null,
            failure_reason = "Sent manually · ref $ref · balance " + "%,.0f".format(before) + " → " + "%,.0f".format(after)))
        addActivity(id, "Operator sent from balance (ref $ref): price " + "%,.0f".format(price) +
            ", customer balance " + "%,.0f".format(before) + " → " + "%,.0f".format(after))
        addAudit(id, "send_from_balance", "ref=$ref price=$price balance $before -> $after")
    }

    /**
     * Above every bundle range (e.g. 2,500 between 0.12 and 0.25): send the biggest bundle the customer's balance
     * covers — their own category first — now or at [at]; the rest stays in the wallet. Returns an error or null.
     */
    suspend fun sendAboveRange(id: String, at: Instant?): String? {
        val tx = db.transactionDao().getById(id) ?: return "Order not found"
        val customer = db.customerDao().getByPhone(tx.sender) ?: return "Customer not found"
        val total = customer.balance
        val fits = db.priceDao().getAll().filter { it.enabled && it.amount <= total }
        val chosen = fits.filter { it.service.equals(customer.preferred_service, ignoreCase = true) }.maxByOrNull { it.amount }
            ?: fits.maxByOrNull { it.amount } ?: return "Balance ${"%,.0f".format(total)} does not cover any bundle"
        val excess = total - chosen.amount
        fun f(v: Double) = "%,.0f".format(v)
        db.transactionDao().getAll()
            .filter { it.id != id && it.sender == tx.sender && it.status == "Pending" && (it.hold_reason == HOLD_TOPUP || it.hold_reason == HOLD_KEPT_BALANCE) }
            .forEach { w -> db.transactionDao().upsert(w.copy(status = "Combined", hold_reason = null,
                failure_reason = "Combined into order ${id.take(8)}")) }
        db.customerDao().upsert(customer.copy(balance = excess))
        val note = "${chosen.service} ${chosen.data_cost} (SLSH ${f(chosen.amount)}) from balance ${f(total)}" +
            (if (excess > 0) " · Excess ${f(excess)} kept as customer balance" else "")
        db.transactionDao().upsert(tx.copy(service = chosen.service, data = chosen.data_cost, provider = chosen.provider,
            status = if (at != null) "Scheduled" else "Pending", scheduled_at = at?.toString(), hold_reason = null, failure_reason = note))
        addActivity(id, (if (at != null) "Operator scheduled for $at: " else "Operator sent: ") + note)
        addAudit(id, "send_above_range", note)
        return null
    }

    /** Above-range order: keep waiting; the next payment is added and sends the bundle the new total matches. */
    suspend fun waitForTopupAboveRange(id: String) {
        val tx = db.transactionDao().getById(id) ?: return
        db.transactionDao().upsert(tx.copy(hold_reason = HOLD_TOPUP, failure_reason = "Waiting for top-up towards the next bundle"))
        addActivity(id, "Operator chose: wait for top-up — next payment is added and the matching bundle is sent")
    }

    /** A scheduled order is sent right away instead of waiting for its time. */
    suspend fun sendScheduledNow(id: String) {
        val tx = db.transactionDao().getById(id) ?: return
        db.transactionDao().upsert(tx.copy(status = "Pending", scheduled_at = null, hold_reason = null))
        addActivity(id, "Operator sent the scheduled order now → Module B")
        addAudit(id, "send_now", "Scheduled order sent now")
    }

    suspend fun schedule(id: String, at: Instant) {
        val tx = db.transactionDao().getById(id) ?: return
        db.transactionDao().upsert(tx.copy(status = "Scheduled", scheduled_at = at.toString(), hold_reason = null))
        addActivity(id, "Scheduled for $at")
        addAudit(id, "schedule", "scheduled_at=$at")
    }

    /**
     * Assigns recharge number + bundle (new customer, or Invalid amount), saves both to the directory
     * so future payments auto-resolve, then runs price validation: match → Pending, no match → Invalid.
     */
    /**
     * Assign an unassigned / invalid order to one exact bundle. Valid when the amount paid is within the bundle's
     * min–max (min = price when blank); any amount above the price goes to the customer's wallet.
     */
    /**
     * [thenAttachCategory]: category code (e.g. "137" Dhamays) attached to a NEW customer after this order,
     * used when the operator chose no category and the amount picked Casri 0.12 / 0.25 by itself.
     */
    suspend fun assignPackage(id: String, recharge: String, priceId: String, thenAttachCategory: String? = null) {
        val tx = db.transactionDao().getById(id) ?: return
        val chosen = db.priceDao().getAll().firstOrNull { it.id == priceId } ?: return
        // The chosen category is the customer's preference. The order gets the bundle the money buys in that category,
        // else in another category (e.g. 1,500 → Casri 0.12 even for a Dhamays customer, Dhamays has no 0.12).
        val C = com.wareejiye.system.data.Categories
        val enabled = db.priceDao().getAll().filter { it.enabled }
        val code = C.codeOf(chosen)
        // Dollar payment (898): the amount is the bundle's Data (0.12 / 0.25 / 0.5 / 1) — chosen category first.
        val usd = if (tx.currency == "USD") enabled.filter { kotlin.math.abs(it.data_cost - tx.price) < 0.0001 } else emptyList()
        val p = usd.firstOrNull { C.codeOf(it) == code } ?: usd.firstOrNull()
            ?: C.bundleFor(enabled, code, tx.price)
            ?: enabled.map { C.codeOf(it) }.filter { it.isNotEmpty() && it != code }.distinct()
                .firstNotNullOfOrNull { C.bundleFor(enabled, it, tx.price) }
            ?: enabled.filter { (it.amount >= 100) == (tx.price >= 100) }.minByOrNull { it.amount }   // too little: top up towards the cheapest
            ?: chosen
        val min = if (p.min_amount > 0) p.min_amount else p.amount
        val max = if (p.max_amount > 0) p.max_amount else Double.MAX_VALUE
        val ok = (usd.isNotEmpty()) || tx.price in min..max
        // Below the minimum: wait for a top-up (the money is kept and a later payment is added to it).
        // Above the maximum: keep the money as balance (send manually or refund). Never "Invalid".
        if (tx.currency == "USD" && usd.isEmpty()) {
            // Dollar amount that is no bundle's Data: nothing to send.
            db.transactionDao().upsert(tx.copy(recharge = recharge, status = "Invalid", hold_reason = null,
                failure_reason = "USD ${tx.price} does not match any bundle value (package Data)"))
            addActivity(id, "Assigned — USD ${tx.price} matches no bundle Data → Invalid")
            return
        }
        val hold = when { tx.currency == "USD" -> null; tx.price < min -> HOLD_TOPUP; !ok -> HOLD_KEPT_BALANCE; else -> null }
        val extra = if (ok && tx.currency != "USD") tx.price - p.amount else 0.0
        val kept = if (ok) maxOf(0.0, extra) else tx.price
        val provider = p.provider.ifBlank { tx.provider }
        fun f(v: Double) = "%,.0f".format(v)
        db.transactionDao().upsert(
            tx.copy(
                recharge = recharge, service = p.service, provider = provider, data = p.data_cost, profit = tx.price - p.data_cost,
                status = "Pending", hold_reason = hold,
                failure_reason = when (hold) {
                    HOLD_TOPUP -> "Waiting for top-up: has ${f(tx.price)} of minimum ${f(min)}"
                    HOLD_KEPT_BALANCE -> "Above max amount ${f(max)} — ${f(tx.price)} kept as customer balance (send manually or refund)"
                    else -> null
                }
            )
        )
        val existing = db.customerDao().getByPhone(tx.sender)
        if (existing == null) {
            db.customerDao().upsert(CustomerEntity(
                id = UUID.randomUUID().toString(), phone = tx.sender, recharge_number = recharge, preferred_service = chosen.service,
                preferred_provider = provider, name = null, created_at = Instant.now().toString(), transaction_count = 1,
                balance = kept))
        } else {
            db.customerDao().upsert(existing.copy(recharge_number = recharge, preferred_service = chosen.service,
                balance = existing.balance + kept))
        }
        val hadPackage = db.customerPackageDao().getAnyBySender(tx.sender) != null
        setCustomerPackageExact(tx.sender, chosen.id, provider)   // preferred category stays the one chosen
        // New customer, no category chosen: this order is Casri, but the customer's own package becomes Dhamays.
        if (thenAttachCategory != null && !hadPackage) {
            val sameCurrency = enabled.filter { C.codeOf(it) == thenAttachCategory && (it.amount >= 100) == (tx.price >= 100) }
            val attach = sameCurrency.minByOrNull { it.amount } ?: enabled.filter { C.codeOf(it) == thenAttachCategory }.minByOrNull { it.amount }
            if (attach != null) {
                setCustomerPackageExact(tx.sender, attach.id, attach.provider.ifBlank { provider })
                db.customerDao().getByPhone(tx.sender)?.let { db.customerDao().upsert(it.copy(preferred_service = attach.service)) }
                addActivity(id, "New customer — ${attach.service} attached as the customer's package")
            }
        }
        if (ok && extra > 0) addActivity(id, "Excess " + f(extra) + " kept as customer balance")
        addActivity(id, when (hold) {
            HOLD_TOPUP -> "Assigned to ${p.service} — waiting for top-up of ${f(min - tx.price)}"
            HOLD_KEPT_BALANCE -> "Assigned to ${p.service} — above max amount, kept as customer balance"
            else -> "Assigned to ${p.service} (" + f(p.amount) + ") → Pending"
        })
        if (hold == HOLD_TOPUP) com.wareejiye.system.data.SmsOut.auto(com.wareejiye.system.HageApplication.instance, db,
            com.wareejiye.system.data.SmsOut.AUTO_TOPUP, tx.sender, com.wareejiye.system.data.SmsOut.topupText(p.service + " (SLSH " + f(p.amount) + ")", tx.price, min - tx.price))
        addAudit(id, "assign", "Recharge=$recharge package=${p.service} ${p.amount}")
    }

    suspend fun assignCustomer(id: String, recharge: String, service: String) {
        val tx = db.transactionDao().getById(id) ?: return
        val match = db.priceDao().getMatch(service, tx.price)
        val provider = match?.provider ?: db.priceDao().getByService(service)?.provider ?: tx.provider
        val data = match?.data_cost ?: 0.0
        db.transactionDao().upsert(
            tx.copy(
                recharge = recharge,
                service = service,
                provider = provider,
                status = if (match != null) "Pending" else "Invalid",
                hold_reason = null,
                failure_reason = if (match != null) null else "Amount ${tx.price} does not match any $service package price",
                data = data,
                profit = tx.price - data
            )
        )

        val existing = db.customerDao().getByPhone(tx.sender)
        if (existing == null) {
            db.customerDao().upsert(
                CustomerEntity(
                    id = UUID.randomUUID().toString(),
                    phone = tx.sender,
                    recharge_number = recharge,
                    preferred_service = service,
                    preferred_provider = provider,
                    name = null,
                    created_at = Instant.now().toString(),
                    transaction_count = 1
                )
            )
        } else if (existing.recharge_number != recharge) {
            db.customerDao().upsert(existing.copy(recharge_number = recharge))
        }
        ensurePackage(tx.sender, service, provider)

        addActivity(id, if (match != null) "Customer assigned → Pending" else "Customer assigned — amount does not match $service price → Invalid")
        addAudit(id, "assign", "Recharge=$recharge service=$service")
    }

    private suspend fun createTransaction(
        sender: String,
        recharge: String,
        service: String,
        price: Double,
        provider: String,
        status: String,
        scheduledAt: String?,
        isPreOrder: Boolean = false
    ): String {
        // Exact bundle: same service and price; only fall back when the service has a single bundle.
        val priceEntry = db.priceDao().getMatch(service, price)
            ?: db.priceDao().getAll().filter { it.service == service }.singleOrNull()
            ?: db.priceDao().getByAmount(price)
        val dataCost = priceEntry?.data_cost ?: 0.0
        val id = UUID.randomUUID().toString()
        val now = Instant.now().toString()
        val activity = JSONArray().put(jsonEvent("Transaction created with status $status", "status"))
        val audit = JSONArray().put(jsonAudit("create", "Manual order status=$status"))
        db.transactionDao().upsert(
            TransactionEntity(
                id = id,
                business = OperatorPrefs.DEFAULT_BUSINESS,
                provider = provider,
                service = service,
                sender = sender,
                recharge = recharge,
                price = price,
                currency = com.wareejiye.system.moduleA.Currency.guess(price),
                data = dataCost,
                profit = price - dataCost,
                channel = "Manual",
                account_no = db.simRouteDao().getEnabled().firstOrNull()?.account_no ?: "",
                sim_no = db.simRouteDao().getEnabled().firstOrNull()?.sim_no ?: "",
                seller = "Operator",
                status = status,
                process_time = null,
                created_at = now,
                scheduled_at = scheduledAt,
                activity_json = activity.toString(),
                audit_json = audit.toString(),
                sms_fingerprint = null,
                failure_reason = null,
                is_preorder = isPreOrder
            )
        )
        return id
    }

    suspend fun addActivity(txId: String, message: String) {
        val tx = db.transactionDao().getById(txId) ?: return
        val arr = JSONArray(tx.activity_json)
        arr.put(jsonEvent(message, "system"))
        db.transactionDao().upsert(tx.copy(activity_json = arr.toString()))
    }

    suspend fun addAudit(txId: String, action: String, details: String) {
        val tx = db.transactionDao().getById(txId) ?: return
        val arr = JSONArray(tx.audit_json)
        arr.put(jsonAudit(action, details))
        db.transactionDao().upsert(tx.copy(audit_json = arr.toString()))
    }

    fun formatAuditLog(json: String): String = try {
        val arr = JSONArray(json)
        buildString {
            for (i in arr.length() - 1 downTo 0) {
                val o = arr.getJSONObject(i)
                appendLine("${o.optString("timestamp").take(19)} · ${o.optString("actor", "System")}")
                appendLine("  ${o.optString("action")}: ${o.optString("details")}")
                if (i > 0) appendLine()
            }
        }.ifBlank { "No audit entries" }
    } catch (_: Exception) {
        json.ifBlank { "No audit entries" }
    }

    private fun jsonEvent(message: String, type: String) = JSONObject().apply {
        put("id", UUID.randomUUID().toString())
        put("timestamp", Instant.now().toString())
        put("message", message)
        put("type", type)
    }

    private fun jsonAudit(action: String, details: String) = JSONObject().apply {
        put("id", UUID.randomUUID().toString())
        put("timestamp", Instant.now().toString())
        put("actor", "Operator")
        put("action", action)
        put("details", details)
    }

    private fun isToday(iso: String): Boolean = try {
        val day = Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        day == java.time.LocalDate.now()
    } catch (_: Exception) {
        true
    }

    private fun parseInstant(iso: String): Instant? = try {
        Instant.parse(iso)
    } catch (_: Exception) {
        null
    }
}
