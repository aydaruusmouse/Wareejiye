package com.wareejiye.system.moduleA

import android.util.Log
import com.wareejiye.system.data.HOLD_AUTO_SEND_OFF
import com.wareejiye.system.data.HOLD_KEPT_BALANCE
import com.wareejiye.system.data.HOLD_TOPUP
import com.wareejiye.system.data.HOLD_AWAITING_ASSIGNMENT
import com.wareejiye.system.data.HageRoomDatabase
import com.wareejiye.system.data.SeedData
import com.wareejiye.system.data.SmsFingerprintEntity
import com.wareejiye.system.data.SmsMessageEntity
import com.wareejiye.system.data.TransactionEntity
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
    private val zaadTxn = Pattern.compile("""Tix(?:raac)?\s*:?\s*(\d{6,})""", Pattern.CASE_INSENSITIVE)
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
    private fun local(n: String) = com.wareejiye.system.data.Exchange.dialNumber(n)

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
    /** How long an SMS order waits for the merchant report to confirm its Tix before it's a suspected fake. */
    private val VERIFY_TIMEOUT_MIN = 10L

    suspend fun processSms(sms: SmsMessageEntity): String? {
        if (sms.processed || sms.sim_type != "provider_a") return null
        // OFF (silent): payment SMS are not captured (no order, no balance change).
        // OFF (record only) keeps capturing — the order is recorded as Pending but nothing is dialled.
        if (!com.wareejiye.system.data.SendSwitch.captureOn(com.wareejiye.system.HageApplication.instance)) {
            Log.i(tag, "Switched OFF (silent) — SMS from ${sms.phone} not captured")
            db.smsDao().markProcessed(sms.id)
            return null
        }
        if (isPaymentSender(sms.phone)) com.wareejiye.system.data.SmsWake.markPayment(com.wareejiye.system.HageApplication.instance)
        // Every 222 / 898 SMS (received or sent) carries the new wallet balance: Dollar and/or Shilling.
        if (isPaymentSender(sms.phone)) runCatching {
            com.wareejiye.system.data.WalletBalance.updateFrom(com.wareejiye.system.HageApplication.instance, sms.body, "SMS ${sms.phone}",
                Currency.ofChannel(sms.phone))
        }

        // Only the 222/898 short codes are trusted. A "received money" SMS from any other sender is
        // rejected — it could be a spoofed message, so it must never create an order.
        if (!isPaymentSender(sms.phone)) {
            Log.w(tag, "SMS from ${sms.phone} is not a payment short code $PAYMENT_SENDERS — ignored")
            db.smsDao().markProcessed(sms.id)
            return null
        }

        // 222 = Shilling channel, 898 = Dollar channel: the channel decides the currency, never the amount.
        val parsed = SmsPaymentParser.parse(sms.body).let { p ->
            Currency.ofChannel(sms.phone)?.let { p.copy(currency = it, channel = sms.phone.filter { c -> c.isDigit() }) } ?: p
        }
        if (parsed.senderNumber.isBlank() || parsed.amount <= 0) {
            // "… ayaad u dirtay …" = money we sent: confirms a payout or refund that was waiting for it.
            // A late failure reply ("kuguma filna" / "ma laha ZAAD") instead marks it Unsuccessful with
            // that exact cause, rather than letting it time out with the generic "no confirmation" note.
            val engine = com.wareejiye.system.moduleB.ExchangeEngine(db, com.wareejiye.system.HageApplication.instance)
            val used = runCatching { engine.confirmFromSms(sms.body, Currency.ofChannel(sms.phone)) }.getOrDefault(false) ||
                runCatching { engine.failFromSms(sms.body) }.getOrDefault(false)
            if (used) { db.smsDao().markProcessed(sms.id); return null }
            Log.w(tag, "Not a payment SMS (from=${sms.phone}): payer='${parsed.senderNumber}' amount=${parsed.amount} — ignored")
            db.smsDao().markProcessed(sms.id)
            return null
        }

        // Money-in = "Merchant only": the merchant report owns incoming orders. An incoming receive
        // SMS must not create one here — and must not claim the shared "txn:<Tix>" fingerprint, or the
        // report would dedup against it and create nothing. Payout/refund confirmations are handled
        // above (blank payer / amount<=0), so only a real incoming receive reaches this point.
        if (!com.wareejiye.system.data.merchant.BackendMerchant.smsCreatesOrders(com.wareejiye.system.HageApplication.instance)) {
            Log.i(tag, "Money-in = Merchant only: SMS receive not turned into an order (report owns it) — txn=${parsed.transactionId}")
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
        // A provider number topping up the main number: not a customer, no order, no payout.
        val appCtx = com.wareejiye.system.HageApplication.instance
        com.wareejiye.system.data.Providers.find(appCtx, parsed.senderNumber)?.let { p ->
            com.wareejiye.system.data.Providers.recordTopUp(appCtx, com.wareejiye.system.data.Providers.TopUp(
                Instant.now().toString(), p.phone, parsed.amount, parsed.currency, parsed.transactionId.orEmpty()))
            Log.i(tag, "Top-up from provider ${p.phone} (${parsed.amount} ${parsed.currency}) — not a customer order")
            db.smsDao().markProcessed(sms.id)
            return null
        }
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

        // Exchange mode: pay the sender back in the other currency at the saved rate — no bundle logic.
        if (com.wareejiye.system.data.Exchange.enabled(com.wareejiye.system.HageApplication.instance)) {
            // When Merchant online is on, an SMS alone must not pay: hold it until the real report confirms it.
            val needsVerify = com.wareejiye.system.data.merchant.BackendMerchant.isOnline(com.wareejiye.system.HageApplication.instance)
            val id = createExchangeTx(parsed, fp, needsVerify)
            // Every sender is a customer: new ones are saved (receive number = their own number).
            if (customer != null) db.customerDao().upsert(customer.copy(transaction_count = customer.transaction_count + 1))
            else com.wareejiye.system.data.HageRepository(db).ensureCustomer(parsed.senderNumber)
            return id
        }

        val pkg = db.customerPackageDao().getEnabledBySender(parsed.senderNumber)
        val recharge = customer?.recharge_number.orEmpty()
        val service = pkg?.service.orEmpty()
        val provider = pkg?.provider ?: customer?.preferred_provider ?: (db.simRouteDao().getEnabled().firstOrNull()?.sim_no ?: "")

        // Dollar payment: the amount is the bundle's dollar value (package "Data", e.g. 0.12 / 0.25 / 0.5 / 1).
        if (parsed.currency == "USD" && recharge.isNotBlank()) {
            val all = db.priceDao().getAll().filter { it.enabled && kotlin.math.abs(it.data_cost - parsed.amount) < 0.0001 }
            // Same Data in several categories (0.5, 1): the customer's preferred category. Only one has it (0.12, 0.25): that one.
            val C = com.wareejiye.system.data.Categories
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
            val cat = regPkg?.let { com.wareejiye.system.data.Categories.codeOf(it) }.orEmpty()
            val family = if (cat.isNotEmpty()) enabled.filter { com.wareejiye.system.data.Categories.codeOf(it) == cat }
                else enabled.filter { it.service.trim().substringBefore(' ').equals(pkg.service.trim().substringBefore(' '), true) }
            // Amounts both categories have stay in the customer's category: a Casri (*134*) customer paying 0.5 gets Casri 0.5.
            val sameService = if (cat.isNotEmpty()) sameServiceAll.filter { com.wareejiye.system.data.Categories.codeOf(it) == cat } else sameServiceAll
            val total = parsed.amount + customer.balance
            fun covers(p: com.wareejiye.system.data.PriceEntryEntity): Boolean {
                val min = if (p.min_amount > 0) p.min_amount else p.amount
                val cap = if (p.max_amount > 0) p.max_amount else p.amount   // max amount sent automatically
                return total in min..cap
            }
            fun pick(list: List<com.wareejiye.system.data.PriceEntryEntity>) =
                list.firstOrNull { it.amount == total }
                    ?: list.filter { total in (if (it.min_amount > 0) it.min_amount else it.amount)..it.amount }.maxByOrNull { it.amount }  // price range
                    ?: list.filter { covers(it) }.maxByOrNull { it.amount }                                                            // up to max amount
            // 1) A bundle of the customer's own service the money pays for.
            // 2) Else a bundle of the same family (e.g. a 0.5/1 customer who sends the price of the 0.12 or 0.25 bundle).
            // 3) Else wait for a top-up towards the cheapest bundle of the family.
            // 3) Else a bundle of another category the money buys (0.12 / 0.25 exist only in Casri: a Dhamays customer
            //    paying 1,500 gets Casri 0.12). Amounts both categories have (0.5, 1) stay in the customer's category.
            // 4) Else wait for a top-up towards the cheapest bundle (any category — the next payment completes it).
            // 5) Nothing fits (a gap such as 5,000 when Dhamays 0.5 starts at 5,900, or 8,000 below the 1 bundle):
            //    wait for a top-up towards the customer's next package in their own category — the customer gets
            //    the top-up SMS and the next payment completes it. Only above every bundle is the money kept as balance.
            fun minOf(p: com.wareejiye.system.data.PriceEntryEntity) = if (p.min_amount > 0) p.min_amount else p.amount
            //    Other categories only for sizes the customer's category does not have (0.12 / 0.25 exist only in Casri):
            //    a Dhamays customer paying 5,500–5,899 does NOT get Casri 0.5 — they wait for a top-up to Dhamays 0.5.
            val own = sameService.ifEmpty { family }
            val candidates = own + enabled.filter { e -> own.none { kotlin.math.abs(it.data_cost - e.data_cost) < 0.0001 } }
            val next = candidates.filter { minOf(it) > total }.minByOrNull { minOf(it) }
            pick(sameService) ?: pick(family) ?: pick(candidates) ?: next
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
        parsed: ParsedPayment, fp: String, customer: com.wareejiye.system.data.CustomerEntity, pkgAutoSend: Boolean,
        p: com.wareejiye.system.data.PriceEntryEntity, recharge: String, registeredOn: String? = null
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
        val app = com.wareejiye.system.HageApplication.instance
        val bundleName = p.service + " (SLSH " + fmt(p.amount) + ")"
        when {
            total < min -> com.wareejiye.system.data.SmsOut.auto(app, db, com.wareejiye.system.data.SmsOut.AUTO_TOPUP, parsed.senderNumber,
                com.wareejiye.system.data.SmsOut.topupText(bundleName, total, min - total))
            total <= max && total > p.amount -> com.wareejiye.system.data.SmsOut.auto(app, db, com.wareejiye.system.data.SmsOut.AUTO_EXTRA, parsed.senderNumber,
                com.wareejiye.system.data.SmsOut.extraText(bundleName, total - p.amount, newBalance))
        }
        Log.i(tag, "Balance rules: sender=${parsed.senderNumber} paid=${parsed.amount} total=$total min=$min max=$max → balance=$newBalance")
        return id
    }

    private val KEPT_ON_CANCEL = Regex("""cancelled by operator — SLSH ([\d,]+(?:\.\d+)?) kept""")

    /** Customer money the order records still back (see createFromPayment). */
    private suspend fun walletFromRecords(phone: String): Double {
        val refunded = com.wareejiye.system.moduleB.WalletRefund.REFUND_MARK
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

    /**
     * Exchange order: sender, amount, currency, time and Tix from the SMS; payout = amount × rate (USD → SLSH)
     * or amount ÷ rate (SLSH → USD). Paid to the same number by ExchangeEngine. No rate for the amount → held.
     */
    private suspend fun createExchangeTx(parsed: ParsedPayment, fp: String, needsVerify: Boolean = false, heldForReview: Boolean = false): String {
        val ex = com.wareejiye.system.data.Exchange
        val q = ex.quote(com.wareejiye.system.HageApplication.instance, parsed.currency, parsed.amount, parsed.senderNumber)
        val received = ex.money(parsed.amount, parsed.currency)
        // Merchant-online fraud guard: an SMS order is held UNVERIFIED (no payout) until the real merchant
        // report confirms its Tix. A no-rate order is held for the rate first; it then re-enters verification.
        // A report-only order (no SMS) is held for the operator to approve — never auto-paid.
        val hold = when {
            q == null -> com.wareejiye.system.data.HOLD_NO_RATE
            heldForReview -> com.wareejiye.system.data.HOLD_REPORT_REVIEW
            needsVerify -> com.wareejiye.system.data.HOLD_UNVERIFIED
            else -> null
        }
        val note = if (q != null) "Exchange: received $received" + (parsed.transactionId?.let { " (Tix $it)" } ?: "") +
            " → pays ${ex.money(q.amount, q.currency)} to ${parsed.senderNumber} at rate ${"%,.0f".format(q.rate)}" +
            (if (heldForReview) " — found only in the merchant report (no SMS); approve or cancel before it pays"
             else if (needsVerify) " — waiting for the merchant report to confirm" else "")
            else "No exchange rate covers $received — add one in Settings → Exchange; it is paid then"
        val id = createTx(parsed, "Pending", hold, parsed.senderNumber,
            com.wareejiye.system.data.SERVICE_EXCHANGE, "", parsed.amount, fp, note)
        if (q != null) db.transactionDao().getById(id)?.let {
            db.transactionDao().upsert(it.copy(exchange_rate = q.rate, payout_amount = q.amount, payout_currency = q.currency, failure_reason = null))
        }
        // A report-only order came from the real merchant report itself → confirmed by merchant by origin.
        if (heldForReview) db.transactionDao().getById(id)?.let {
            db.transactionDao().upsert(it.copy(merchant_confirmed = true))
        }
        return id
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
            HOLD_AWAITING_ASSIGNMENT -> "Transaction created — awaiting receiver number + bundle assignment"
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
                business = com.wareejiye.system.ussd.OperatorPrefs.DEFAULT_BUSINESS,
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

    /**
     * One incoming (CREDIT) row of the merchant Activity Report — the real Telesom record. This is the
     * verify-before-pay heart of Merchant Online:
     *   • If an SMS already created an order with this Tix and it is held UNVERIFIED → the report confirms
     *     it: clear the hold so it can be paid. A fake SMS whose Tix never appears here is never released.
     *   • If no order carries this Tix → the money landed in the merchant account with no SMS (or the phone
     *     is Merchant-only) → create the order straight from the report; it is real by origin.
     * Dedup is by the Transfer Id (Tix) alone — the one field unique per transaction — so two genuine
     * same-amount payments (different Tix) each get their own order. Returns the order id, or null.
     */
    suspend fun verifyOrCreateFromReportRow(sender: String, amount: Double, currency: String, tix: String, at: String, allowCreate: Boolean): String? {
        if (sender.isBlank() || amount <= 0.0) return null
        val appCtx = com.wareejiye.system.HageApplication.instance
        if (!com.wareejiye.system.data.Exchange.enabled(appCtx)) return null
        val fp = SmsPaymentParser.fingerprint(sender, amount, tix.ifBlank { null }, at)

        // Does an order already carry this Tix? (The SMS path stores the same "txn:<Tix>" fingerprint.)
        val existing = if (tix.isNotBlank()) db.transactionDao().getByFingerprint(fp) else null
        if (existing != null) {
            if (existing.hold_reason == com.wareejiye.system.data.HOLD_UNVERIFIED &&
                kotlin.math.abs(existing.price - amount) < 0.0001) {
                // Confirmed by the real report → release it for payout (restore the no-rate hold if unpriced).
                val newHold = if (existing.payout_amount > 0.0) null else com.wareejiye.system.data.HOLD_NO_RATE
                db.transactionDao().upsert(existing.copy(
                    hold_reason = newHold,
                    merchant_confirmed = true,
                    failure_reason = if (newHold == null) null else existing.failure_reason,
                    activity_json = appendEvent(existing.activity_json, "Confirmed in the merchant report (Tix $tix) → released for payout")))
                Log.i(tag, "Verified order ${existing.id} against merchant report Tix $tix")
            }
            return existing.id   // already known — verified above, or already live/paid
        }

        // No order for this Tix: a merchant-account receive with no SMS, or Merchant-only mode.
        // Back-fill guard: a row received BEFORE report-based money-in was switched on was already
        // handled on the SMS path (and likely paid). Never originate a payout for it.
        if (!allowCreate) { Log.i(tag, "Report row pre-dates online-enabled watermark — not creating (sender=$sender tix=$tix)"); return null }
        if (db.fingerprintDao().exists(fp) != null) return null
        if (com.wareejiye.system.data.Providers.find(appCtx, sender) != null) return null   // provider top-up, not a customer
        db.fingerprintDao().insert(SmsFingerprintEntity(fp, Instant.now().toString()))
        val parsed = ParsedPayment(
            senderNumber = sender, amount = amount, currency = currency,
            channel = if (currency == "USD") "898" else "222", transactionId = tix.ifBlank { null })
        // A report-only order is NEVER auto-paid — it is held for the operator to approve or cancel.
        val id = createExchangeTx(parsed, fp, needsVerify = false, heldForReview = true)
        db.customerDao().getByPhone(sender)?.let { db.customerDao().upsert(it.copy(transaction_count = it.transaction_count + 1)) }
            ?: com.wareejiye.system.data.HageRepository(db).ensureCustomer(sender)
        Log.i(tag, "Exchange order from report row: sender=$sender amount=$amount $currency tix=$tix id=$id")
        return id
    }

    /**
     * An SMS order held UNVERIFIED whose Tix never appeared in the report ([presentTix]) after
     * [VERIFY_TIMEOUT_MIN] is a suspected fake SMS: mark it Unsuccessful and hold it for review — it is
     * never paid. Only call this while the dollar leg is ACTIVE, so an outage never mislabels a real one.
     */
    suspend fun flagUnverifiedFakes(presentTix: Set<String>) {
        val cutoff = Instant.now().minus(VERIFY_TIMEOUT_MIN, ChronoUnit.MINUTES)
        db.transactionDao().getByStatus("Pending")
            .filter { it.service == com.wareejiye.system.data.SERVICE_EXCHANGE && it.hold_reason == com.wareejiye.system.data.HOLD_UNVERIFIED }
            .forEach { tx ->
                val fpr = tx.sms_fingerprint.orEmpty()
                val tix = if (fpr.startsWith("txn:")) fpr.removePrefix("txn:") else ""
                if (tix.isBlank() || tix in presentTix) return@forEach
                val created = runCatching { Instant.parse(tx.created_at) }.getOrNull() ?: return@forEach
                if (created.isBefore(cutoff)) {
                    db.transactionDao().upsert(tx.copy(
                        status = "Unsuccessful", hold_reason = null,
                        failure_reason = "Not found in the merchant report within $VERIFY_TIMEOUT_MIN min — possible fake SMS (held for review, not paid)",
                        activity_json = appendEvent(tx.activity_json, "Not confirmed by the merchant report → suspected fake SMS, not paid")))
                    Log.w(tag, "Unverified order ${tx.id} (Tix $tix) absent from report after timeout → suspected fake")
                }
            }
    }

    private fun appendEvent(json: String, message: String, type: String = "system"): String =
        JSONArray(json).put(JSONObject().apply {
            put("id", SeedData.newId())
            put("timestamp", Instant.now().toString())
            put("message", message)
            put("type", type)
        }).toString()
}
