package com.hage.system.moduleA

import android.util.Log
import com.hage.system.data.HOLD_AUTO_SEND_OFF
import com.hage.system.data.HOLD_KEPT_BALANCE
import com.hage.system.data.HOLD_TOPUP
import com.hage.system.data.HOLD_AWAITING_ASSIGNMENT
import com.hage.system.data.HageRoomDatabase
import com.hage.system.data.SeedData
import com.hage.system.data.SmsFingerprintEntity
import com.hage.system.data.SmsMessageEntity
import com.hage.system.data.TransactionEntity
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.regex.Pattern

/** Only the payer and the amount come from the payment SMS — recharge number and bundle never do. */
data class ParsedPayment(
    val senderNumber: String,
    val amount: Double,
    /** "USD" or "SLSH" — read from the SMS ("$1" / "SLSH1,000"), guessed from the amount otherwise. */
    val currency: String = "USD",
    val channel: String,
    val transactionId: String?
)

object SmsPaymentParser {
    private val sender = Pattern.compile("Adeegsadaha:\\s*(\\d+)", Pattern.CASE_INSENSITIVE)
    private val amount = Pattern.compile("Lacagta:\\s*\\$?([\\d,]+\\.?\\d*)", Pattern.CASE_INSENSITIVE)
    private val txnId = Pattern.compile("Transaction:\\s*(\\S+)", Pattern.CASE_INSENSITIVE)

    // ZAAD (222): "Tix: 16318080183, Waxaad SLSH1,000 ka heshay NAME (634411977) Tar: ..."
    private val zaadReceived = Pattern.compile(
        """Waxaad\s+(SLSH|SLS|USD|\$)?\s*([\d,]+(?:\.\d+)?)\s+ka\s*heshay[^(]*\((\d{6,})\)""",
        Pattern.CASE_INSENSITIVE
    )
    private val zaadTxn = Pattern.compile("""Tix:\s*(\d+)""", Pattern.CASE_INSENSITIVE)
    // ZAAD (222) from another network: "SLSH1,500 ayaad kaheshay NAME(252672044499) via Soltelco , Hadhaagaagu ..." (no Tix)
    private val zaadReceivedOther = Pattern.compile(
        """(SLSH|SLS|USD|\$)?\s*([\d,]+(?:\.\d+)?)\s+ayaad\s+ka\s*heshay[^(]*\((\d{6,})\)""",
        Pattern.CASE_INSENSITIVE
    )
    // English wording: "Ref:16441335469 confirmed. SLSH615,000 Received from NAME (634097961),Date: ..."
    private val zaadReceivedEn = Pattern.compile(
        """(SLSH|SLS|USD|\$)\s*([\d,]+(?:\.\d+)?)\s+Received\s+from[^(]*\((\d{6,})\)""",
        Pattern.CASE_INSENSITIVE
    )
    private val refTxn = Pattern.compile("""Ref\s*:\s*(\d{6,})""", Pattern.CASE_INSENSITIVE)
    /** 252672044499 / 00252… → 672044499 (stored numbers are the local 9 digits). */
    private fun local(n: String) = if (n.length > 9 && (n.startsWith("252") || n.startsWith("00252"))) n.takeLast(9) else n

    fun parse(body: String, shortCode: String = "eMoney"): ParsedPayment {
        fun m(p: Pattern) = p.matcher(body).let { if (it.find()) it.group(1) else null }
        listOf(zaadReceived, zaadReceivedOther, zaadReceivedEn).forEach { pattern -> pattern.matcher(body).let { z ->
            if (z.find()) {
                val amt = z.group(2)?.replace(",", "")?.toDoubleOrNull() ?: 0.0
                val cur = when (z.group(1)?.uppercase()) {
                    "SLSH", "SLS" -> "SLSH"
                    "USD", "$" -> "USD"
                    else -> Currency.guess(amt)
                }
                return ParsedPayment(
                    senderNumber = local(z.group(3).orEmpty()),
                    amount = amt,
                    currency = cur,
                    channel = "ZAAD",
                    transactionId = m(zaadTxn) ?: m(refTxn)
                )
            }
        } }
        val amountStr = m(amount)?.replace(",", "") ?: "0"
        val amt = amountStr.toDoubleOrNull() ?: 0.0
        return ParsedPayment(
            senderNumber = m(sender).orEmpty(),
            amount = amt,
            currency = if (Regex("""Lacagta:\s*\$""", RegexOption.IGNORE_CASE).containsMatchIn(body)) "USD" else Currency.guess(amt),
            channel = shortCode,
            transactionId = m(txnId)
        )
    }

    fun fingerprint(sender: String, amount: Double, txnId: String?, timestamp: String): String {
        if (!txnId.isNullOrBlank()) return "txn:$txnId"
        return "sha:$sender:$amount:${timestamp.take(16)}"
    }
}

/**
 * Balance-update SMS the carrier sends to our Provider B SIM after each dispatch.
 * Carrier wording is unconfirmed — extend [balance] once the real format is known.
 */
object BalanceSmsParser {
    private val balance = Pattern.compile(
        "(haraag\\w*|baaqi\\w*|balance)\\D{0,25}?([\\d,]+(?:\\.\\d+)?)",
        Pattern.CASE_INSENSITIVE
    )

    fun parse(body: String): Double? {
        val m = balance.matcher(body)
        return if (m.find()) m.group(2)?.replace(",", "")?.toDoubleOrNull() else null
    }
}

/** Only payment SMS from these mobile-money short codes are accepted. */
val PAYMENT_SENDERS = setOf("222", "898")

fun isPaymentSender(from: String): Boolean = from.filter { it.isDigit() } in PAYMENT_SENDERS

class SmsPaymentReader(private val db: HageRoomDatabase) {
    private val tag = "HageModuleA"

    suspend fun processSms(sms: SmsMessageEntity): String? {
        if (sms.processed || sms.sim_type != "provider_a") return null
        if (isPaymentSender(sms.phone)) com.hage.system.data.SmsWake.markPayment(com.hage.system.HageApplication.instance)

        if (!isPaymentSender(sms.phone)) {
            Log.w(tag, "SMS from ${sms.phone} is not a payment short code $PAYMENT_SENDERS — ignored")
            db.smsDao().markProcessed(sms.id)
            return null
        }

        val parsed = SmsPaymentParser.parse(sms.body)
        if (parsed.senderNumber.isBlank() || parsed.amount <= 0) {
            Log.w(tag, "Not a payment SMS (from=${sms.phone}): payer='${parsed.senderNumber}' amount=${parsed.amount} — ignored")
            db.smsDao().markProcessed(sms.id)
            return null
        }

        val fp = SmsPaymentParser.fingerprint(
            parsed.senderNumber, parsed.amount, parsed.transactionId, sms.timestamp
        )
        if (db.fingerprintDao().exists(fp) != null) {
            Log.i(tag, "Duplicate payment $fp — ignored")
            db.smsDao().markProcessed(sms.id)
            return null
        }
        db.fingerprintDao().insert(SmsFingerprintEntity(fp, Instant.now().toString()))

        Log.i(tag, "Payment parsed: payer=${parsed.senderNumber} amount=${parsed.amount} txn=${parsed.transactionId}")
        val id = createFromPayment(parsed, fp)
        Log.i(tag, "Transaction created/updated id=$id")
        db.smsDao().markProcessed(sms.id)
        return id
    }

    private suspend fun createFromPayment(parsed: ParsedPayment, fp: String): String {
        val now = Instant.now()

        // A pre-order is confirmed by its payment arriving within 10 minutes; it then waits for its scheduled time.
        db.transactionDao().findOpenPreOrder(
            parsed.senderNumber, parsed.amount, now.minus(10, ChronoUnit.MINUTES).toString()
        )?.let { pre ->
            db.transactionDao().upsert(
                pre.copy(
                    status = "Scheduled",
                    scheduled_at = pre.scheduled_at ?: now.toString(),
                    sms_fingerprint = fp,
                    activity_json = appendEvent(pre.activity_json, "Payment received — pre-order confirmed")
                )
            )
            return pre.id
        }

        // Wallet = only money the records still back: unrefunded extras and payments still waiting (not refunded,
        // cancelled or already used). A refund, even one ZAAD did not confirm in the app, never counts as balance again.
        val customer = db.customerDao().getByPhone(parsed.senderNumber)?.let { c ->
            val w = walletFromRecords(c.phone)
            if (w < c.balance - 0.5) { Log.i(tag, "Wallet ${c.phone}: stored ${c.balance} but records back only $w — using $w"); c.copy(balance = w) } else c
        }
        if (db.blockedDao().getByPhone(parsed.senderNumber) != null || (customer != null && customer.status != "Active")) {
            return createTx(parsed, "Blocked", null, "", "", "", 0.0, fp, null)
        }

        val pkg = db.customerPackageDao().getEnabledBySender(parsed.senderNumber)
        val recharge = customer?.recharge_number.orEmpty()
        val service = pkg?.service.orEmpty()
        val provider = pkg?.provider ?: customer?.preferred_provider ?: (db.simRouteDao().getEnabled().firstOrNull()?.sim_no ?: "")

        // Dollar payment: the amount is the bundle's dollar value (package "Data", e.g. 0.12 / 0.25 / 0.5 / 1).
        if (parsed.currency == "USD" && recharge.isNotBlank()) {
            val all = db.priceDao().getAll().filter { it.enabled && kotlin.math.abs(it.data_cost - parsed.amount) < 0.0001 }
            // Same Data in several categories (0.5, 1): the customer's preferred category. Only one has it (0.12, 0.25): that one.
            val C = com.hage.system.data.Categories
            val prefCode = pkg?.let { cp -> db.priceDao().getAll().firstOrNull { it.service.equals(cp.service, true) && it.amount == cp.price }
                ?: db.priceDao().getAll().firstOrNull { it.service.equals(cp.service, true) } }?.let { C.codeOf(it) }.orEmpty()
            val usdMatch = all.firstOrNull { prefCode.isNotEmpty() && C.codeOf(it) == prefCode }
                ?: all.firstOrNull { pkg != null && it.service.equals(pkg.service, true) } ?: all.firstOrNull()
            val id = if (usdMatch != null) {
                val hold = if (usdMatch.auto_send && pkg?.auto_send != false) null else HOLD_AUTO_SEND_OFF
                createTx(parsed, "Pending", hold, recharge, usdMatch.service, usdMatch.provider, usdMatch.data_cost, fp, null)
            } else {
                createTx(parsed, "Invalid", null, recharge, service, provider, 0.0, fp,
                    "USD ${parsed.amount} does not match any bundle value (package Data)")
            }
            if (customer != null) db.customerDao().upsert(customer.copy(transaction_count = customer.transaction_count + 1))
            return id
        }

        // Customer with an assigned package: apply the package's min/max range and the customer balance.
        // Package for the rules: exact price first; otherwise the customer's service (the package whose
        // min–max covers the amount, else the cheapest of that service) — so a changed price still works.
        val exact = if (customer != null && pkg != null && recharge.isNotBlank()) {
            // Only bundles priced in the payment's currency (shilling prices are 100+, dollar prices are small).
            val enabled = db.priceDao().getAll().filter { it.enabled && (it.amount >= 100) == (parsed.currency == "SLSH") }
            val sameServiceAll = enabled.filter { it.service.equals(pkg.service, ignoreCase = true) }
            // Family = same category = same USSD code (*134* Casri, *137* Unlimited/Dhamays …), whatever the names.
            val regPkg = db.priceDao().getAll().firstOrNull { it.service.equals(pkg.service, true) && it.amount == pkg.price }
                ?: db.priceDao().getAll().firstOrNull { it.service.equals(pkg.service, true) }
            val cat = regPkg?.let { com.hage.system.data.Categories.codeOf(it) }.orEmpty()
            val family = if (cat.isNotEmpty()) enabled.filter { com.hage.system.data.Categories.codeOf(it) == cat }
                else enabled.filter { it.service.trim().substringBefore(' ').equals(pkg.service.trim().substringBefore(' '), true) }
            // Amounts both categories have stay in the customer's category: a Casri (*134*) customer paying 0.5 gets Casri 0.5.
            val sameService = if (cat.isNotEmpty()) sameServiceAll.filter { com.hage.system.data.Categories.codeOf(it) == cat } else sameServiceAll
            val total = parsed.amount + customer.balance
            fun covers(p: com.hage.system.data.PriceEntryEntity): Boolean {
                val min = if (p.min_amount > 0) p.min_amount else p.amount
                val cap = if (p.max_amount > 0) p.max_amount else p.amount   // max amount sent automatically
                return total in min..cap
            }
            fun pick(list: List<com.hage.system.data.PriceEntryEntity>) =
                list.firstOrNull { it.amount == total }
                    ?: list.filter { total in (if (it.min_amount > 0) it.min_amount else it.amount)..it.amount }.maxByOrNull { it.amount }  // price range
                    ?: list.filter { covers(it) }.maxByOrNull { it.amount }                                                            // up to max amount
            // 1) A bundle of the customer's own service the money pays for.
            // 2) Else a bundle of the same family (e.g. a 0.5/1 customer who sends the price of the 0.12 or 0.25 bundle).
            // 3) Else wait for a top-up towards the cheapest bundle of the family.
            // 3) Else a bundle of another category the money buys (0.12 / 0.25 exist only in Casri: a Dhamays customer
            //    paying 1,500 gets Casri 0.12). Amounts both categories have (0.5, 1) stay in the customer's category.
            // 4) Else wait for a top-up towards the cheapest bundle (any category — the next payment completes it).
            pick(sameService) ?: pick(family) ?: pick(enabled)
                ?: enabled.minByOrNull { it.amount } ?: family.minByOrNull { it.amount } ?: sameService.minByOrNull { it.amount }
        } else null
        if (exact != null) Log.i(tag, "Balance rules package: ${exact.service} price=${exact.amount} min=${exact.min_amount} max=${exact.max_amount}")
        else if (customer != null) Log.w(tag, "Balance rules skipped for ${parsed.senderNumber}: no enabled package for service '${pkg?.service}' (recharge='${recharge}')")
        if (customer != null && pkg != null && exact != null) {
            val registeredOn = if (exact.service != pkg.service || exact.amount != pkg.price)
                "Registered on ${pkg.service} (" + "%,.0f".format(pkg.price) + ") — amount fits ${exact.service} " + "%,.0f".format(exact.amount) else null
            return applyBalanceRules(parsed, fp, customer, pkg.auto_send, exact, recharge, registeredOn)
        }

        val id = if (recharge.isBlank() || service.isBlank()) {
            // New customer (or no enabled package): operator assigns recharge number + bundle in Module C.
            val hint = db.priceDao().getByAmount(parsed.amount)
            createTx(parsed, "Pending", HOLD_AWAITING_ASSIGNMENT, recharge, service, provider, hint?.data_cost ?: 0.0, fp, null)
        } else {
            val match = db.priceDao().getMatch(service, parsed.amount)
            if (match == null) {
                createTx(
                    parsed, "Invalid", null, recharge, service, provider, 0.0, fp,
                    "Amount ${parsed.amount} does not match any $service package price"
                )
            } else {
                val hold = if (match.auto_send && pkg?.auto_send != false) null else HOLD_AUTO_SEND_OFF
                createTx(parsed, "Pending", hold, recharge, service, match.provider, match.data_cost, fp, null)
            }
        }

        if (customer != null) {
            db.customerDao().upsert(customer.copy(transaction_count = customer.transaction_count + 1))
        }
        return id
    }

    /**
     * Balance rules for a known customer + package (all amounts in the payment's currency):
     *  total = customer balance + this payment
     *  total < min  → order waits (Pending, awaiting top-up); total is kept as balance
     *  total > max  → nothing sent; total is kept as balance (refund or send manually)
     *  otherwise    → send ONE bundle; balance = total − package price; earlier waiting payments are combined
     * min defaults to the package price; max 0 = no maximum.
     */
    private suspend fun applyBalanceRules(
        parsed: ParsedPayment, fp: String, customer: com.hage.system.data.CustomerEntity, pkgAutoSend: Boolean,
        p: com.hage.system.data.PriceEntryEntity, recharge: String, registeredOn: String? = null
    ): String {
        val total = customer.balance + parsed.amount
        val min = if (p.min_amount > 0) p.min_amount else p.amount
        // Price range min..price (e.g. 1500–2000): bundle sent, no extra. Price..max amount (e.g. 2001–2599): bundle sent,
        // total − price goes to the customer's wallet. Above max amount (e.g. 3000) with no bundle matching: Pending.
        val max = if (p.max_amount > 0) maxOf(p.max_amount, p.amount) else p.amount
        fun fmt(v: Double) = "%,.0f".format(v)
        val waiting = db.transactionDao().getAll().filter { it.sender == parsed.senderNumber && it.status == "Pending" && (it.hold_reason == HOLD_TOPUP || it.hold_reason == HOLD_KEPT_BALANCE) }
        // Customer owes money (a bundle was sent on credit): this payment first pays the debt. When it does not go
        // beyond the debt, it is recorded on the order it paid for (status Combined), not as a new order.
        if (customer.balance < 0 && total <= 0.5) {
            val owedOn = db.transactionDao().getAll()
                .filter { it.sender == parsed.senderNumber && it.status == "Successful" && it.activity_json.contains("sent from balance") }
                .maxByOrNull { it.created_at }
            val ref = owedOn?.id?.take(8)
            val id = createTx(parsed, "Combined", null, recharge, p.service, p.provider, p.data_cost, fp,
                "Paid ${fmt(parsed.amount)} of ${fmt(-customer.balance)} owed" + (ref?.let { " — combined into order $it" } ?: ""))
            db.customerDao().upsert(customer.copy(balance = total, transaction_count = customer.transaction_count + 1))
            Log.i(tag, "Debt payment: sender=${parsed.senderNumber} paid=${parsed.amount} → balance=$total")
            return id
        }
        val (id, newBalance) = when {
            total < min -> createTx(parsed, "Pending", HOLD_TOPUP, recharge, p.service, p.provider, p.data_cost, fp,
                "Waiting for top-up: has ${fmt(total)} of minimum ${fmt(min)}") to total
            // No bundle fits the amount: don't label it with a bundle it will not get — operator assigns one.
            total > max -> createTx(parsed, "Pending", HOLD_KEPT_BALANCE, recharge, "Unknown", p.provider, 0.0, fp,
                "Above max amount ${fmt(max)} and no bundle range matches — ${fmt(total)} kept as customer balance (send manually or refund)") to total
            else -> {
                val hold = if (p.auto_send && pkgAutoSend) null else HOLD_AUTO_SEND_OFF
                val excess = maxOf(0.0, total - p.amount)
                val note = listOfNotNull(registeredOn, if (excess > 0) "Excess ${fmt(excess)} kept as customer balance" else null)
                    .joinToString(" · ").ifBlank { null }
                val newId = createTx(parsed, "Pending", hold, recharge, p.service, p.provider, p.data_cost, fp, note)
                // Earlier partial payments are now part of this order.
                waiting.forEach { w ->
                    db.transactionDao().upsert(w.copy(status = "Combined", hold_reason = null,
                        failure_reason = "Combined with a later payment into order ${newId.take(8)}",
                        activity_json = appendEvent(w.activity_json, "Top-up received — combined into order ${newId.take(8)}")))
                }
                newId to maxOf(0.0, excess)
            }
        }
        db.customerDao().upsert(customer.copy(balance = newBalance, transaction_count = customer.transaction_count + 1))
        // Automatic SMS to the customer.
        val app = com.hage.system.HageApplication.instance
        val bundleName = p.service + " (SLSH " + fmt(p.amount) + ")"
        when {
            total < min -> com.hage.system.data.SmsOut.auto(app, db, com.hage.system.data.SmsOut.AUTO_TOPUP, parsed.senderNumber,
                com.hage.system.data.SmsOut.topupText(bundleName, total, min - total))
            total <= max && total > p.amount -> com.hage.system.data.SmsOut.auto(app, db, com.hage.system.data.SmsOut.AUTO_EXTRA, parsed.senderNumber,
                com.hage.system.data.SmsOut.extraText(bundleName, total - p.amount, newBalance))
        }
        Log.i(tag, "Balance rules: sender=${parsed.senderNumber} paid=${parsed.amount} total=$total min=$min max=$max → balance=$newBalance")
        return id
    }

    private val KEPT_ON_CANCEL = Regex("""cancelled by operator — SLSH ([\d,]+(?:\.\d+)?) kept""")

    /** Customer money the order records still back (see createFromPayment). */
    private suspend fun walletFromRecords(phone: String): Double {
        val refunded = com.hage.system.moduleB.WalletRefund.REFUND_MARK
        val excessRx = Regex("""Excess ([\d,]+(?:\.\d+)?) kept""")
        return db.transactionDao().getAll().filter { it.sender == phone && !it.activity_json.contains(refunded) && !it.activity_json.contains("Refunded") }
            .sumOf { t ->
                when {
                    t.status == "Pending" && (t.hold_reason == HOLD_TOPUP || t.hold_reason == HOLD_KEPT_BALANCE) -> t.price
                    t.status == "Cancelled" -> KEPT_ON_CANCEL.find(t.activity_json)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: 0.0
                    else -> excessRx.find(t.activity_json)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: 0.0
                }
            }
    }

    /** Updates the SIM route balance from a Provider B balance SMS; returns true if a balance was read. */
    suspend fun processProviderBSms(sms: SmsMessageEntity, subscriptionId: Int): Boolean {
        val balance = BalanceSmsParser.parse(sms.body)
        val route = db.simRouteDao().getAll().firstOrNull { it.subscription_id == subscriptionId }
        if (balance != null && route != null) {
            db.simRouteDao().update(route.copy(balance = balance))
            Log.i(tag, "SIM ${route.sim_no} balance updated to $balance from SMS")
        }
        db.smsDao().markProcessed(sms.id)
        return balance != null && route != null
    }

    suspend fun pollUnprocessed() {
        db.smsDao().getUnprocessedProviderA().forEach { processSms(it) }
    }

    private suspend fun createTx(
        parsed: ParsedPayment,
        status: String,
        hold: String?,
        recharge: String,
        service: String,
        provider: String,
        data: Double,
        fp: String,
        reason: String?
    ): String {
        val id = SeedData.newId()
        val now = Instant.now().toString()
        val message = when (hold) {
            HOLD_AWAITING_ASSIGNMENT -> "Transaction created — awaiting recharge number + bundle assignment"
            HOLD_AUTO_SEND_OFF -> "Transaction created — Auto Send is off, waiting for operator to send"
            else -> reason?.let { "Transaction created with status $status: $it" } ?: "Transaction created with status $status"
        }
        val audit = JSONArray().put(JSONObject().apply {
            put("id", SeedData.newId())
            put("timestamp", now)
            put("actor", "System")
            put("action", "create")
            put("details", "Status: $status")
        })
        db.transactionDao().upsert(
            TransactionEntity(
                id = id,
                business = com.hage.system.ussd.OperatorPrefs.DEFAULT_BUSINESS,
                provider = provider,
                service = service,
                sender = parsed.senderNumber,
                recharge = recharge,
                price = parsed.amount,
                currency = parsed.currency,
                data = data,
                profit = parsed.amount - data,
                channel = parsed.channel,
                account_no = "SIM_638860066",
                sim_no = "",
                seller = "System",
                status = status,
                process_time = null,
                created_at = now,
                scheduled_at = null,
                activity_json = appendEvent("[]", message, "status"),
                audit_json = audit.toString(),
                sms_fingerprint = fp,
                failure_reason = reason,
                hold_reason = hold
            )
        )
        Log.i(tag, "Created transaction $id status=$status hold=$hold sender=${parsed.senderNumber}")
        return id
    }

    private fun appendEvent(json: String, message: String, type: String = "system"): String =
        JSONArray(json).put(JSONObject().apply {
            put("id", SeedData.newId())
            put("timestamp", Instant.now().toString())
            put("message", message)
            put("type", type)
        }).toString()
}
