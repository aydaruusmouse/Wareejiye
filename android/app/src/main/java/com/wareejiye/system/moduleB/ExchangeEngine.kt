package com.wareejiye.system.moduleB

import android.content.Context
import android.util.Log
import com.wareejiye.system.data.Exchange
import com.wareejiye.system.data.HOLD_NO_RATE
import com.wareejiye.system.data.HOLD_BELOW_MIN
import com.wareejiye.system.data.HOLD_REFUND
import com.wareejiye.system.data.STATUS_REFUNDED
import com.wareejiye.system.data.Wallets
import com.wareejiye.system.data.HageRoomDatabase
import com.wareejiye.system.data.isExchange
import com.wareejiye.system.data.STATUS_TRANSFERRED
import com.wareejiye.system.data.SimRouteEntity
import com.wareejiye.system.data.TransactionEntity
import com.wareejiye.system.ussd.PlaceholderUssd
import com.wareejiye.system.ussd.SendMoneyUssdInteractive
import com.wareejiye.system.ussd.UssdExecutor
import com.wareejiye.system.ussd.UssdResult
import com.wareejiye.system.data.merchant.BackendMerchant
import com.wareejiye.system.data.merchant.MerchantLedger
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

/**
 * Pays exchange orders back to the sender with a two-step USSD on the Telesom SIM:
 *   step 1  dial the code, e.g. *220*{PHONE}*{AMOUNT}#
 *   step 2  answer the prompt, e.g. {PIN}
 *
 * Money rules: an order is dialled once (Pending → Processing). It becomes Transferred only when ZAAD's reply
 * confirms it. A clear refusal is Unsuccessful ("not sent"); an unclear reply is Unsuccessful with "check ZAAD
 * before resending" — never dialled again by itself, so a customer is never paid twice.
 */
class ExchangeEngine(private val db: HageRoomDatabase, private val context: Context) {
    private val tag = "WareejiyeExchange"

    private val AWAIT_MINUTES = 8
    private val DIAL_TIMEOUT_MS = 60_000L   // a normal send takes ≤ ~45 s (20 s prompt + 20 s reply + close)
    private val AWAIT_PAYOUT = "Awaiting ZAAD SMS (payout)"
    private val AWAIT_REFUND = "Awaiting ZAAD SMS (refund)"
    /** "Tix:16501979585, $ 0.5 ayaad u dirtay NAME(252636265990)" / "Tix: 1, SLSH 5,750 ayaad u dirtay NAME (2526…)". */
    private val SENT_SMS = Regex("""Tix\s*:?\s*(\d+)\s*,?\s*(\$|SLSH|SLS|SH)?\s*([\d][\d,]*(?:\.\d+)?)\s*(?:SLSH|SLS)?\s*ayaad\s+u\s+dirtay[^(]*\(\s*(\+?\d{6,})\s*\)""", RegexOption.IGNORE_CASE)
    private val SUCCESS = listOf("u dirtay", "u wareejisay", "waxaad dirtay", "la diray", "success", "guul", "sent", "transferred")
    // "kuguma filna" / "guma filna" = balance not enough; "ma laha ZAAD" / "waanu ka xunahay" = the
    // recipient has no ZAAD account. Both are failed sends seen on ZAAD's reply screen.
    private val FAILURE = listOf("khalad", "ma haysid", "kuma filna", "ku filna", "kuguma filna", "guma filna",
        "ma laha", "waanu ka xunahay", "failed", "incorrect", "invalid", "error",
        "ma guulaysan", "lama", "insufficient", "not registered", "ma diiwaan", "not sent", "unsuccessful")

    /** [afterEach] runs after every order is handled (not just after the whole batch), so a burst of
     *  payments can be captured and shown one-by-one while the queue is still draining. */
    suspend fun pollAndProcess(afterEach: suspend () -> Unit = {}) {
        expireAwaiting()
        if (!com.wareejiye.system.data.SendSwitch.isOn(context)) return
        releaseWhenRateAdded()
        for (tx in db.transactionDao().getByStatus("Pending").filter { it.isExchange() && it.hold_reason == HOLD_REFUND }) {
            if (!refund(tx)) break
            afterEach()
        }
        // The payout ledger is swept by the monitor once a minute. It is NOT swept here: the sweep reads every
        // SMS since 18 Dec and ran on every 3 s tick while an order waited, holding up each payout (the queue delay).
        val pending = db.transactionDao().getPendingExchange()
        // Keep the review ledger fresh around a payout burst (the money block is the pre-dial Tix guard,
        // which does not read the ledger — this only records payouts and flags doubles for review).
        if (pending.isNotEmpty()) runCatching { com.wareejiye.system.data.PayoutLedger.sweep(db, skipSlsh = BackendMerchant.payoutViaMerchant(context)) }
        for (tx in pending) {
            if (!process(tx)) break   // something blocks every order (no SIM / PIN / code) — try again next loop
            afterEach()
        }
    }

    /** Orders that arrived when no rate covered the amount: priced and queued as soon as the operator adds one. */
    private suspend fun releaseWhenRateAdded() {
        // When Merchant online is on, a now-priced order still must be confirmed by the report before payout,
        // so it re-enters verification (HOLD_UNVERIFIED) instead of going straight to payable. The next report
        // sweep clears it the moment its Tix is found (a report-origin order's Tix is always there).
        val reHold = if (BackendMerchant.isOnline(context)) com.wareejiye.system.data.HOLD_UNVERIFIED else null
        db.transactionDao().getByStatus("Pending").filter { it.isExchange() && it.hold_reason == HOLD_NO_RATE }.forEach { tx ->
            val q = Exchange.quote(context, tx.currency, tx.price, tx.sender) ?: return@forEach
            db.transactionDao().upsert(tx.copy(hold_reason = reHold, failure_reason = null, exchange_rate = q.rate,
                payout_amount = q.amount, payout_currency = q.currency))
            addActivity(tx.id, "Rate ${"%,.0f".format(q.rate)} added → pays ${Exchange.money(q.amount, q.currency)}" +
                (if (reHold != null) " (awaiting report confirmation)" else ""))
        }
    }

    /** Earlier payments of this sender kept below the minimum (same currency), oldest first. */
    private suspend fun heldFor(tx: TransactionEntity) = db.transactionDao().getByStatus("Pending").filter {
        it.id != tx.id && it.isExchange() && it.hold_reason == HOLD_BELOW_MIN && it.currency == tx.currency &&
            Exchange.dialNumber(it.sender) == Exchange.dialNumber(tx.sender)
    }.sortedBy { it.created_at }

    /** Not enough to send: keep it in the customer's balance with a reminder SMS, or refund it (Settings → Exchange). */
    private suspend fun belowMinimum(tx: TransactionEntity, total: Double, q: Exchange.Quote, min: Double) {
        val minText = Exchange.money(min, tx.currency)
        if (Exchange.belowMinAction(context) == Exchange.BELOW_MIN_REFUND) {
            db.transactionDao().upsert(tx.copy(hold_reason = HOLD_REFUND, failure_reason = "Below the minimum $minText — refunding"))
            addActivity(tx.id, "Received ${Exchange.money(total, tx.currency)}, below the minimum $minText → refund ${Exchange.money(tx.price, tx.currency)}")
            return
        }
        // What the customer still has to send, in the currency they pay with.
        val missing = if (tx.currency == "USD") kotlin.math.ceil((min - total) * 100 - 1e-6) / 100 else kotlin.math.ceil(min - total - 1e-6)
        val totalText = Exchange.money(total, tx.currency)
        db.transactionDao().upsert(tx.copy(hold_reason = HOLD_BELOW_MIN, exchange_rate = q.rate, payout_amount = q.amount,
            payout_currency = q.currency, failure_reason = "Below the minimum $minText — kept in the customer's balance ($totalText)"))
        addActivity(tx.id, "Below the minimum $minText: balance $totalText → ${Exchange.money(q.amount, q.currency)}. " +
            "Waits for a top-up of ${Exchange.money(missing, tx.currency)} (or refund it)")
        runCatching {
            com.wareejiye.system.data.SmsOut.auto(context, db, com.wareejiye.system.data.SmsOut.AUTO_BELOW_MIN, tx.sender,
                com.wareejiye.system.data.SmsOut.belowMinText(Exchange.money(tx.price, tx.currency), minText, totalText, Exchange.money(missing, tx.currency)))
        }
    }

    /** One send: route, codes for that number type, PIN. Null [Dial.wait] = dialled. */
    private class Dial(val wait: String? = null, val text: String = "", val failed: UssdResult.Failure? = null, val route: SimRouteEntity? = null)

    private suspend fun dial(txId: String, route: SimRouteEntity?, type: String, currency: String, phone: String, amountValue: Double,
                             what: String, before: suspend (SimRouteEntity) -> Unit): Dial {
        route ?: return Dial("Waiting — no enabled SIM; add one in SIMs")
        val steps = Exchange.steps(context, currency, type, route.network)
        if (steps.isEmpty()) return Dial("Waiting — set the ${route.network} ${Wallets.label(type)} $currency send steps in Settings → Exchange")
        val pin = com.wareejiye.system.data.SimPins.forRoute(context, route)
        if (pin.isBlank() && steps.any { it.contains("{PIN}") }) return Dial("Waiting — set the ServicePin in Settings → Security pins")
        val admin = com.wareejiye.system.data.SimPins.adminFor(context, route)
        if (admin.isBlank() && steps.any { it.contains("{ADMINPIN}") }) return Dial("Waiting — set the AdminPin in Settings → Security pins")
        if (phoneBusy()) return Dial("Waiting — phone is on a call; sends when the call ends")
        val amount = Exchange.ussdAmount(amountValue, currency)
        val pinDigits = PlaceholderUssd.resolvePinDigitsForUssd(pin)
        fun fill(s: String) = s.replace("{PHONE}", phone).replace("{RECIPIENT}", phone).replace("{AMOUNT}", amount).replace("{ADMINPIN}", PlaceholderUssd.resolvePinDigitsForUssd(admin)).replace("{PIN}", pinDigits)

        before(route)   // claimed as Processing before dialling: never sent twice
        // Fresh per-send cause for the phone log. The accessibility layer fills it in if a PIN step
        // can't be completed; a preflight note covers the case where the service is off entirely.
        com.wareejiye.system.data.SendDiag.reset()
        if (steps.any { it.contains("{PIN}") || it.contains("{ADMINPIN}") } &&
            !com.wareejiye.system.ussd.UssdAccessibilityService.isEnabled(context)) {
            com.wareejiye.system.data.SendDiag.note(
                "Accessibility is OFF — the app can't type the ZAAD PIN (turn on ${com.wareejiye.system.Brand.name} in Settings → Accessibility)")
        }
        val money = Exchange.money(amountValue, currency)
        addActivity(txId, "$what $money to $phone from ${route.sim_no} (${Wallets.label(type)})")
        com.wareejiye.system.data.LoopHealth.beat("dialling ${txId.take(8)}")
        val tLock = android.os.SystemClock.elapsedRealtime()
        var tDial = tLock
        val results = com.wareejiye.system.data.DialLock.during("Sending…", "$money → $phone") {
            tDial = android.os.SystemClock.elapsedRealtime()   // lock acquired: the USSD starts now
            // Hard limit: a USSD screen that never finishes must not hold the queue (and the USSD lock) forever.
            // Timing out is treated as "no ZAAD confirmation — check ZAAD": never dialled again by itself, and a late
            // ZAAD SMS still marks it Transferred.
            kotlinx.coroutines.withTimeoutOrNull(DIAL_TIMEOUT_MS) {
                SendMoneyUssdInteractive.dialThenReplies(context, UssdExecutor(context, route.subscription_id), fill(steps[0]), steps.drop(1).map { fill(it) })
            } ?: run {
                Log.w(tag, "$what ${txId.take(8)}: USSD did not finish in ${DIAL_TIMEOUT_MS / 1000}s — closing the popup")
                com.wareejiye.system.data.DiagLog.error("Order ${txId.take(8)}: USSD did not finish in ${DIAL_TIMEOUT_MS / 1000}s — popup closed, order marked to check on ZAAD" + com.wareejiye.system.data.SendDiag.suffix())
                runCatching { com.wareejiye.system.ussd.UssdAccessibilityService.forceDismissDialog() }
                listOf(UssdResult.Failure(-7, "USSD did not finish in ${DIAL_TIMEOUT_MS / 1000} s" + com.wareejiye.system.data.SendDiag.suffix()))
            }
        }
        com.wareejiye.system.data.LoopHealth.beat("dialled ${txId.take(8)}")
        val tEnd = android.os.SystemClock.elapsedRealtime()
        lastTiming = "USSD ${"%.1f".format((tEnd - tDial) / 1000.0)}s" +
            (if (tDial - tLock >= 500) ", waited ${"%.1f".format((tDial - tLock) / 1000.0)}s for another USSD" else "")
        // ZAAD's last screen can echo what was typed: never store or log the PINs.
        val text = results.filterIsInstance<UssdResult.Message>().joinToString("\n") { it.text }
            .let { t -> listOf(pinDigits, PlaceholderUssd.resolvePinDigitsForUssd(admin)).filter { it.length >= 4 }.fold(t) { acc, p -> acc.replace(p, "****") } }
        if (text.isNotBlank()) addActivity(txId, "ZAAD reply: " + BundleUssdDispatcher.cleanCarrierText(text))
        runCatching { com.wareejiye.system.data.WalletBalance.updateFrom(context, text, "ZAAD reply after send", currency) }
        Log.i(tag, "$what ${txId.take(8)} reply: ${text.take(200)}")
        return Dial(null, text, results.filterIsInstance<UssdResult.Failure>().firstOrNull(), route)
    }

    private fun confirmed(d: Dial) = d.failed == null && !refused(d) && SUCCESS.any { d.text.contains(it, true) }
    private fun refused(d: Dial) = FAILURE.any { d.text.contains(it, true) || d.failed?.message?.contains(it, true) == true }
    private fun notSent(d: Dial) = refused(d) || d.failed?.code == UssdResult.FAILURE_USSD_LAUNCH
    private fun tixOf(text: String) =
        Regex("""(?:Tix|Tixraac|Ref)\s*:?\s*(\d{6,})""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1).orEmpty()
    private fun reasonOf(d: Dial): String {
        val lc = (d.text + " " + d.failed?.message.orEmpty()).lowercase()
        val clean = BundleUssdDispatcher.cleanCarrierText(d.failed?.message?.takeIf { it.isNotBlank() } ?: d.text).trim().take(90)
        return when {
            listOf("kuguma filna", "guma filna").any { lc.contains(it) } -> "Not sent — the balance is not enough. $clean"
            listOf("ma laha", "waanu ka xunahay").any { lc.contains(it) } -> "Not sent — the recipient has no ZAAD account. $clean"
            notSent(d) -> "Not sent: " + (d.failed?.message?.takeIf { it.isNotBlank() } ?: BundleUssdDispatcher.cleanCarrierText(d.text))
            else -> "No ZAAD confirmation — check the ZAAD statement before resending" + (d.failed?.message?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: com.wareejiye.system.data.SendDiag.suffix())
        }
    }

    /** Returns false when nothing can be sent right now (the order stays Pending). */
    private suspend fun process(incoming: TransactionEntity): Boolean {
        val tStart = android.os.SystemClock.elapsedRealtime()
        // Per-business send delay (portal): a freshly received order stays Pending this long before it is
        // sent, giving the operator time to cancel. A resend is not delayed — its created_at is already past.
        val delay = Exchange.sendDelaySeconds(context)
        if (delay > 0) runCatching { Instant.parse(incoming.created_at).plusSeconds(delay.toLong()) }.getOrNull()?.let { due ->
            if (Instant.now().isBefore(due)) {
                addActivityOnce(incoming.id, "Holding ${delay}s before sending (portal setting) — sends automatically after the delay")
                return true
            }
        }
        // Per-customer payout override: some customers pay us FROM a merchant account, so the sender number
        // has no ZAAD account and the normal payout fails. Once the operator fixes such an order (or corrects
        // the payout number), the choice is remembered per sender and applied here automatically. The number
        // is written onto the order (recharge) so confirmation and ledger matching use the real payout number.
        val override = com.wareejiye.system.data.MerchantPay.get(context, incoming.sender)
        // A new order is created with recharge = the sender's own number, so "not changed by hand" means blank OR
        // the sender itself. (Checking only blank meant the saved number was never used after the first order, and a
        // merchant customer was then dialled on *205* with their own number — which fails.)
        fun last9(n: String) = Exchange.dialNumber(n)
        val untouched = incoming.recharge.isBlank() || last9(incoming.recharge) == last9(incoming.sender)
        val tx0 = if (untouched && !override?.number.isNullOrBlank() && last9(incoming.recharge) != last9(override!!.number)) {
            db.transactionDao().getById(incoming.id)?.let { db.transactionDao().upsert(it.copy(recharge = override!!.number)) }
            val how = if (override!!.asMerchant) "as a merchant (*205*)" else "to the saved number"
            addActivity(incoming.id, "Saved payout for ${incoming.sender}: paying ${override.number} $how")
            com.wareejiye.system.data.DiagLog.info("Order ${incoming.id.take(8)}: saved payout for ${incoming.sender} → ${override.number} $how")
            incoming.copy(recharge = override.number)
        } else incoming
        // Merchant USSD only when paying the saved merchant number (not if the operator typed another number on this order).
        val asMerchant = override?.asMerchant == true && last9(tx0.recharge) == last9(override.number)
        val phone = Exchange.dialNumber(tx0.recharge.ifBlank { tx0.sender })
        // A merchant number is 6 digits; a normal number is 8 or 9.
        val okLen = if (asMerchant) phone.length == Exchange.MERCHANT_LEN else phone.length in Exchange.NORMAL_MIN..Exchange.NORMAL_MAX
        if (!okLen) { fail(tx0, "Not sent: invalid number '$phone' (" +
            (if (asMerchant) "a merchant number has ${Exchange.MERCHANT_LEN} digits" else "a normal number has 8 or 9 digits") + ")"); return true }

        // Earlier small payments kept in the customer's balance are paid together with this one.
        val held = heldFor(tx0)
        val total = tx0.price + held.sumOf { it.price }
        val q = Exchange.quote(context, tx0.currency, total, tx0.sender)
            ?: if (held.isEmpty() && tx0.payout_amount > 0) Exchange.Quote(tx0.exchange_rate, tx0.payout_amount, tx0.payout_currency) else null
        if (q == null || q.amount <= 0) { fail(tx0, "Not sent: no rate covers ${Exchange.money(total, tx0.currency)}"); return true }
        val min = Exchange.minPayout(context, tx0.currency)   // minimum the customer must send (received currency)
        if (min > 0 && total < min - 1e-9) { belowMinimum(tx0, total, q, min); return true }

        val tx = tx0.copy(exchange_rate = q.rate, payout_amount = q.amount, payout_currency = q.currency)
        if (held.isNotEmpty()) addActivity(tx.id, "Includes the customer's balance: " +
            held.joinToString(" + ") { Exchange.money(it.price, it.currency) } + " → total ${Exchange.money(total, tx.currency)}")

        // Never pay twice: if this order already went out once (it was awaiting ZAAD's SMS) and that
        // confirmation is now in the inbox — a slow SMS that arrived after the timeout, then the order
        // was resent — mark it Transferred from the SMS instead of dialling a second time.
        if (tx0.payout_ref.orEmpty().startsWith("await:")) alreadyPaid(phone, q.amount, q.currency, tx0.sender)?.let { tix ->
            db.transactionDao().getById(tx.id)?.let {
                db.transactionDao().upsert(it.copy(status = STATUS_TRANSFERRED, process_time = Instant.now().toString(),
                    failure_reason = null, payout_ref = tix, exchange_rate = q.rate, payout_amount = q.amount, payout_currency = q.currency))
            }
            addActivity(tx.id, "Already paid — ZAAD Tix $tix (${Exchange.money(q.amount, q.currency)} to $phone) is already in the inbox; not dialled again to avoid a double payout")
            Log.w(tag, "Resend blocked for ${tx.id.take(8)}: ZAAD Tix $tix already confirms this payout")
            return true
        }

        // Stop a double send: if this exact payout (same recipient + amount + currency) was already paid
        // moments ago, don't dial. Mark it Unsuccessful for the operator to check — no money leaves.
        doubleGuard(tx, phone, q)?.let { reason -> fail(tx, reason); return true }

        // Stage 3b: LIVE payout channel → pay this shilling order through the merchant API (b2p/b2b),
        // not USSD. The backend is idempotent per order; a no-reply is reconciled via the report, never resent.
        if (q.currency == "SLSH" && BackendMerchant.sendModeCached(context) == "LIVE") {
            return merchantSend(tx, phone, q, asMerchant, held)
        }

        val type = if (asMerchant) Wallets.PAY_MERCHANT else Wallets.sendType(context)
        val d = dial(tx.id, Wallets.sendRoute(context, db), type, q.currency, phone, q.amount, "Paying") { route ->
            db.transactionDao().getById(tx.id)?.let {
                db.transactionDao().upsert(it.copy(status = "Processing", sim_no = route.sim_no, account_no = route.account_no,
                    exchange_rate = q.rate, payout_amount = q.amount, payout_currency = q.currency))
            }
            held.forEach { h -> db.transactionDao().upsert(h.copy(status = "Processing", hold_reason = null)) }
        }
        d.wait?.let {
            addActivityOnce(tx.id, it)
            com.wareejiye.system.data.DiagLog.once("wait", "warn", "Queue held (${db.transactionDao().getPendingExchange().size} pending): $it")
            return false
        }
        com.wareejiye.system.data.DiagLog.clearOnce("wait")

        val current = db.transactionDao().getById(tx.id) ?: return true
        val payout = Exchange.money(q.amount, q.currency)
        com.wareejiye.system.data.DiagLog.info("Order ${tx.id.take(8)} $payout → $phone: " + when {
            confirmed(d) -> "confirmed on screen"
            notSent(d) -> reasonOf(d).take(160)
            d.text.isBlank() -> "no reply — ${reasonOf(d).take(120)}"
            else -> "dialled, waiting for ZAAD SMS"
        } + " | $lastTiming, order total ${"%.1f".format((android.os.SystemClock.elapsedRealtime() - tStart) / 1000.0)}s" +
            ", waited in queue ${runCatching { java.time.Duration.between(Instant.parse(tx.created_at), Instant.now()).seconds }.getOrNull()?.let { "${it}s" } ?: "?"}")
        if (!confirmed(d) && !notSent(d) && d.failed?.code != UssdResult.FAILURE_USSD_LAUNCH && d.text.isNotBlank()) {
            // ZAAD confirms by SMS after the PIN: wait for it (SentSms.confirm) instead of guessing.
            await(current, AWAIT_PAYOUT)
            held.forEach { h -> db.transactionDao().getById(h.id)?.let {
                db.transactionDao().upsert(it.copy(failure_reason = "Awaiting ZAAD SMS with order ${tx.id.take(8)}")) } }
            return true
        }
        val ok = confirmed(d)
        if (ok) {
            val tix = tixOf(d.text)
            db.transactionDao().upsert(current.copy(status = STATUS_TRANSFERRED, process_time = Instant.now().toString(), failure_reason = null, payout_ref = tix))
            addActivity(tx.id, "Transferred $payout to $phone" + (if (tix.isNotEmpty()) " (Tix $tix)" else ""))
        } else fail(current, reasonOf(d))
        held.forEach { h ->
            db.transactionDao().getById(h.id)?.let {
                if (ok) db.transactionDao().upsert(it.copy(status = STATUS_TRANSFERRED, payout_amount = 0.0, payout_currency = q.currency,
                    process_time = Instant.now().toString(), failure_reason = null, payout_ref = "with order ${tx.id.take(8)}"))
                else db.transactionDao().upsert(it.copy(status = "Unsuccessful", failure_reason = "Paid together with order ${tx.id.take(8)}: " + reasonOf(d)))
            }
            addActivity(h.id, if (ok) "Paid together with order ${tx.id.take(8)} ($payout)" else "Payment together with order ${tx.id.take(8)} failed")
        }
        return true
    }

    /**
     * LIVE shilling payout via the backend merchant API (Stage 3b). The order is claimed Processing with
     * payout_ref "await:merchant" BEFORE the call, so the loop never sends it twice (the backend is also
     * idempotent per order). SENT → Transferred; FAILED → Unsuccessful (nothing left); UNKNOWN/DUP → stays
     * awaiting, reconciled by the shilling report, NEVER resent; NOT_READY/NO_PIN → back to Pending to retry.
     */
    private suspend fun merchantSend(tx: TransactionEntity, phone: String, q: Exchange.Quote, asMerchant: Boolean, held: List<TransactionEntity>): Boolean {
        val type = if (asMerchant) "merchant" else "person"
        val recipient = if (asMerchant) tx.recharge.ifBlank { tx.sender } else phone
        val amt = if (q.amount == Math.floor(q.amount)) q.amount.toLong().toString() else "%.2f".format(q.amount)
        val payout = Exchange.money(q.amount, q.currency)

        // Claim as Processing + await:merchant before the network call — the resend guard.
        db.transactionDao().getById(tx.id)?.let {
            db.transactionDao().upsert(it.copy(status = "Processing", exchange_rate = q.rate, payout_amount = q.amount,
                payout_currency = q.currency, payout_ref = "await:merchant", failure_reason = null))
        }
        held.forEach { h -> db.transactionDao().getById(h.id)?.let { db.transactionDao().upsert(it.copy(status = "Processing", hold_reason = null)) } }
        addActivity(tx.id, "Paying $payout to $recipient via the merchant API (${if (asMerchant) "b2b" else "b2p"})")

        // The merchant-API PIN is the AdminPin from Settings → Security pins (sent per request, never stored).
        val route = com.wareejiye.system.data.Wallets.sendRoute(context, db)
        val admin = if (route != null) com.wareejiye.system.data.SimPins.adminFor(context, route) else ""
        val pin = com.wareejiye.system.ussd.PlaceholderUssd.resolvePinDigitsForUssd(admin)
        val r = BackendMerchant.liveSend(context, tx.id, recipient, amt, type, pin)
        if (r == null) {
            addActivityOnce(tx.id, "Merchant send: no response from the server — awaiting report confirmation, not resent")
            return true   // stays Processing/await:merchant; confirmOutFromReport reconciles it
        }
        when (r.state) {
            "SENT" -> {
                db.transactionDao().getById(tx.id)?.let {
                    db.transactionDao().upsert(it.copy(status = STATUS_TRANSFERRED, process_time = Instant.now().toString(),
                        failure_reason = null, payout_ref = r.tix.ifBlank { "merchant" }))
                }
                addActivity(tx.id, "Transferred $payout to $recipient via the merchant API" + (if (r.tix.isNotBlank()) " (Tix ${r.tix})" else ""))
                held.forEach { h -> db.transactionDao().getById(h.id)?.let {
                    db.transactionDao().upsert(it.copy(status = STATUS_TRANSFERRED, payout_amount = 0.0, payout_currency = q.currency,
                        process_time = Instant.now().toString(), failure_reason = null, payout_ref = "with order ${tx.id.take(8)}")) }
                    addActivity(h.id, "Paid together with order ${tx.id.take(8)} ($payout)") }
            }
            "UNKNOWN", "DUP" -> addActivityOnce(tx.id, "Merchant send ${r.state}" + (r.text.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "") +
                ": the money may already have left — awaiting the shilling report to confirm. NOT resent. If nothing shows in the report, check ZAAD before refunding or resending by hand.")
            "FAILED", "NO_RECEIVER", "BAD_INPUT" -> {
                db.transactionDao().getById(tx.id)?.let { db.transactionDao().upsert(it.copy(status = "Unsuccessful", payout_ref = "", failure_reason = "Merchant send ${r.state}: ${r.text}")) }
                held.forEach { h -> db.transactionDao().getById(h.id)?.let { db.transactionDao().upsert(it.copy(status = "Unsuccessful", failure_reason = "Paid together with order ${tx.id.take(8)}: ${r.text}")) } }
                addActivity(tx.id, "Merchant send ${r.state}: ${r.text} — nothing left the wallet")
            }
            else -> {   // NO_PIN / NOT_READY → back to Pending to retry (no money moved, no server record)
                if (r.state == "NO_PIN") addActivityOnce(tx.id, "Merchant payout needs the AdminPin — set it in Settings → Security pins")
                db.transactionDao().getById(tx.id)?.let { db.transactionDao().upsert(it.copy(status = "Pending", payout_ref = "", failure_reason = null)) }
                held.forEach { h -> db.transactionDao().getById(h.id)?.let { db.transactionDao().upsert(it.copy(status = "Pending", hold_reason = com.wareejiye.system.data.HOLD_BELOW_MIN)) } }
            }
        }
        return true
    }

    /** Sends the received money back to the sender from the receiving number (minimum not reached, or Refund tapped). */
    private suspend fun refund(tx: TransactionEntity): Boolean {
        val phone = Exchange.dialNumber(tx.sender)
        if (phone.length < Exchange.NORMAL_MIN || tx.price <= 0) { fail(tx, "Refund not sent: invalid number '$phone'"); return true }
        val type = Wallets.receiveType(context)
        val d = dial(tx.id, Wallets.receiveRoute(context, db), type, tx.currency, phone, tx.price, "Refunding") { route ->
            db.transactionDao().getById(tx.id)?.let {
                db.transactionDao().upsert(it.copy(status = "Processing", hold_reason = null, sim_no = route.sim_no, account_no = route.account_no))
            }
        }
        d.wait?.let { addActivityOnce(tx.id, it); return false }
        val current = db.transactionDao().getById(tx.id) ?: return true
        val money = Exchange.money(tx.price, tx.currency)
        if (!confirmed(d) && !notSent(d) && d.failed?.code != UssdResult.FAILURE_USSD_LAUNCH && d.text.isNotBlank()) {
            await(current, AWAIT_REFUND); return true
        }
        if (confirmed(d)) {
            val tix = tixOf(d.text)
            db.transactionDao().upsert(current.copy(status = STATUS_REFUNDED, process_time = Instant.now().toString(), failure_reason = null,
                payout_amount = tx.price, payout_currency = tx.currency, payout_ref = tix))
            addActivity(tx.id, "Refunded $money to $phone" + (if (tix.isNotEmpty()) " (Tix $tix)" else ""))
            runCatching {
                val out = com.wareejiye.system.data.SmsOut
                out.auto(context, db, out.AUTO_REFUND, tx.sender, out.template(context, out.AUTO_REFUND).replace("{amount}", money))
            }
        } else fail(current, reasonOf(d).replace("Not sent", "Refund not sent"))
        return true
    }

    private suspend fun await(tx: TransactionEntity, kind: String) {
        db.transactionDao().upsert(tx.copy(status = "Processing", failure_reason = kind, payout_ref = "await:" + Instant.now().toString()))
        addActivity(tx.id, "Dialled — waiting for ZAAD's SMS to confirm (up to ${AWAIT_MINUTES} min). Do not resend.")
    }

    /** No SMS in time: Unsuccessful (a late SMS still marks it done — see [confirmFromSms]). */
    private suspend fun expireAwaiting() {
        // An order claimed for sending ("Processing") but never dialled to the end — the app was killed or the loop
        // froze mid-send. Outside a send nothing should be in this state; it would sit there forever. Mark it for
        // the operator to check on ZAAD (never re-dialled by itself; a late ZAAD SMS still confirms it).
        if (!com.wareejiye.system.ussd.UssdSession.lock.isLocked) {
            db.transactionDao().getByStatus("Processing").filter {
                it.isExchange() && !it.payout_ref.orEmpty().startsWith("await:") && !it.failure_reason.orEmpty().contains("with order")
            }.forEach { tx ->
                val reason = "Send was interrupted (no ZAAD confirmation) — check the ZAAD statement before resending"
                com.wareejiye.system.data.DiagLog.warn("Order ${tx.id.take(8)} was left half-sent (app killed or frozen mid-send) — marked to check on ZAAD")
                db.transactionDao().upsert(tx.copy(status = "Unsuccessful", failure_reason = reason))
                addActivity(tx.id, reason)
            }
        }
        val cutoff = Instant.now().minusSeconds(AWAIT_MINUTES * 60L)
        db.transactionDao().getByStatus("Processing").filter { it.isExchange() && it.payout_ref.orEmpty().startsWith("await:") }.forEach { tx ->
            val since = runCatching { Instant.parse(tx.payout_ref!!.removePrefix("await:")) }.getOrNull() ?: return@forEach
            if (since.isAfter(cutoff)) return@forEach
            val reason = "No ZAAD SMS confirmation in $AWAIT_MINUTES min — check the ZAAD statement before resending or refunding"
            db.transactionDao().upsert(tx.copy(status = "Unsuccessful", failure_reason = reason))
            addActivity(tx.id, reason)
            heldWith(tx).forEach { h -> db.transactionDao().upsert(h.copy(status = "Unsuccessful", failure_reason = "Paid together with order ${tx.id.take(8)}: $reason")) }
        }
    }

    private suspend fun heldWith(tx: TransactionEntity) = db.transactionDao().getByStatus("Processing")
        .filter { it.id != tx.id && it.failure_reason.orEmpty().contains("with order ${tx.id.take(8)}") }

    /**
     * ZAAD's "sent" SMS ("Tix:123, $ 0.5 ayaad u dirtay NAME(252636265990) …"): marks the matching order
     * (waiting, or recently timed out) Transferred / Refunded. Each SMS confirms one order only. Returns true when used.
     */
    suspend fun confirmFromSms(body: String, channelCurrency: String?): Boolean {
        val m = SENT_SMS.find(body) ?: return false
        val tix = m.groupValues[1]
        val cur = when { m.groupValues[2].contains("$") -> "USD"; m.groupValues[2].isNotBlank() -> "SLSH"; else -> channelCurrency ?: return false }
        val amount = m.groupValues[3].replace(",", "").toDoubleOrNull() ?: return false
        val to = Exchange.dialNumber(m.groupValues[4])
        if (db.transactionDao().getAll().any { it.payout_ref == tix }) return true   // already used
        val recent = Instant.now().minusSeconds(60L * 60)
        val candidates = (db.transactionDao().getByStatus("Processing") + db.transactionDao().getByStatus("Unsuccessful") +
            db.transactionDao().getByStatus(STATUS_TRANSFERRED)).filter { tx ->
            tx.isExchange() && (tx.status == "Processing" && tx.payout_ref.orEmpty().startsWith("await:") ||
                tx.status == "Unsuccessful" && tx.failure_reason.orEmpty().contains("ZAAD") &&
                    runCatching { Instant.parse(tx.created_at).isAfter(recent) }.getOrDefault(false) ||
                // Already Transferred (confirmed from the USSD reply) but with no Tix yet: attach this SMS's Tix as the record.
                tx.status == STATUS_TRANSFERRED && tx.payout_ref.isNullOrBlank() &&
                    runCatching { Instant.parse(tx.created_at).isAfter(recent) }.getOrDefault(false))
        }
        fun same(a: Double, b: Double) = kotlin.math.abs(a - b) < 0.005
        val refund = candidates.firstOrNull { tx -> (tx.failure_reason.orEmpty().contains(AWAIT_REFUND) || tx.failure_reason.orEmpty().contains("Refund not sent") || tx.failure_reason.orEmpty().contains("refund", true)) &&
            tx.currency == cur && same(tx.price, amount) && Exchange.dialNumber(tx.sender).takeLast(9) == to }
        // ZAAD names the account holder: a payout to a customer's MERCHANT number (*205*) comes back as
        // "… u dirtay NAME (252<customer's own number>)", not the merchant number dialled. So the SMS matches
        // either the payout number or the sender. Orders still waiting are preferred over ones already failed.
        fun paidTo(tx: TransactionEntity) = Exchange.dialNumber(tx.recharge.ifBlank { tx.sender }).takeLast(9) == to || Exchange.dialNumber(tx.sender).takeLast(9) == to
        // Only when the payout is SENT through the merchant API does the report own its confirmation
        // (the SMS misses merchant-account sends). While we pay by USSD, the 222 SMS confirms here.
        val reportOwnsPayout = cur == "SLSH" && BackendMerchant.payoutViaMerchant(context)
        val payout = if (reportOwnsPayout) null else candidates.filter { tx -> tx.payout_currency == cur && same(tx.payout_amount, amount) && paidTo(tx) }
            .minByOrNull { if (it.status == "Processing") 0 else 1 }
        val tx = (if (refund != null && refund.failure_reason.orEmpty().contains(AWAIT_REFUND)) refund else payout ?: refund)
            ?: return WalletRefund.confirmFromSms(context, db, to, amount, cur, tix)
        val isRefund = tx == refund
        val now = Instant.now().toString()
        if (isRefund) {
            db.transactionDao().upsert(tx.copy(status = STATUS_REFUNDED, process_time = now, failure_reason = null,
                payout_amount = tx.price, payout_currency = tx.currency, payout_ref = tix))
            addActivity(tx.id, "ZAAD SMS confirmed: refunded ${Exchange.money(amount, cur)} to $to (Tix $tix)")
            runCatching {
                val out = com.wareejiye.system.data.SmsOut
                out.auto(context, db, out.AUTO_REFUND, tx.sender, out.template(context, out.AUTO_REFUND).replace("{amount}", Exchange.money(amount, cur)))
            }
        } else {
            // Keep the original transfer time if the order was already Transferred (we are only attaching its Tix now).
            db.transactionDao().upsert(tx.copy(status = STATUS_TRANSFERRED, process_time = tx.process_time ?: now, failure_reason = null, payout_ref = tix))
            addActivity(tx.id, "ZAAD SMS confirmed: transferred ${Exchange.money(amount, cur)} to $to (Tix $tix)")
            heldWith(tx).forEach { h ->
                db.transactionDao().upsert(h.copy(status = STATUS_TRANSFERRED, payout_amount = 0.0, process_time = now,
                    failure_reason = null, payout_ref = "with order ${tx.id.take(8)}"))
                addActivity(h.id, "Paid together with order ${tx.id.take(8)} (Tix $tix)")
            }
        }
        Log.i(tag, "Sent SMS Tix $tix confirmed order ${tx.id.take(8)} (${if (isRefund) "refund" else "payout"})")
        return true
    }

    /**
     * Confirms shilling payouts (the "out") from the Telesom merchant Activity Report instead of the
     * ZAAD SMS — the report lists every payout as a DEBIT row, including the merchant-account sends the
     * SMS misses. It also records the report into the review ledger and flags doubles / returns.
     *
     * Read-only: it never dials. It only flips a waiting (or recently timed-out) order to Transferred
     * once the money is seen to have left, so no customer is paid twice. Does nothing until the merchant
     * login is set up, or when the report cannot be read right now (the order simply stays waiting).
     */
    /** How far back the report window may reach for a still-pending order (phone-off / midnight catch-up). */
    private val REPORT_LOOKBACK_DAYS = 3L

    /**
     * Dollar-in leg of Merchant Online, and the verify-before-pay fraud guard. Reads the incoming (CREDIT)
     * rows of the real dollar Activity Report and, for each:
     *   • releases the matching SMS order that was held UNVERIFIED (the report confirms it is real), or
     *   • creates a fresh order when the money came in with no SMS (merchant account) or in Merchant-only mode.
     * Then any SMS order still UNVERIFIED past the timeout, whose Tix never appeared here, is flagged a
     * suspected fake and never paid. Only acts on a live dollar session (ACTIVE), so an outage mislabels nothing.
     */
    suspend fun createInFromReport() {
        if (!BackendMerchant.isOnline(context)) return
        val zone = java.time.ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val start = today.minusDays(1)   // today + yesterday, so an overnight receive is still caught
        val reported = BackendMerchant.report(context, start.toString(), today.toString(),
            com.wareejiye.system.data.merchant.MerchantApi.USD) ?: return
        if (reported.first != "ACTIVE") return   // only trust a live dollar session
        val reader = com.wareejiye.system.moduleA.SmsPaymentReader(db)
        val present = reported.second.filter { it.credit > 0.0 && it.recipient.length >= 5 }.sortedBy { it.at }
        // Back-fill guard: only rows received AFTER report money-in was switched on may originate a new
        // (held) order; earlier rows can still verify existing orders, but never create one. A row whose
        // timestamp can't be parsed is treated as pre-watermark (no create) — fail safe, never pay.
        val onlineSince = BackendMerchant.onlineSinceMs(context)
        fun afterWatermark(at: String): Boolean =
            onlineSince > 0L && runCatching { Instant.parse(at).toEpochMilli() >= onlineSince }.getOrDefault(false)
        val presentTix = HashSet<String>()
        present.forEach { r ->
            if (r.tix.isNotBlank()) presentTix.add(r.tix)
            runCatching { reader.verifyOrCreateFromReportRow(r.recipient, r.credit, "USD", r.tix, r.at, allowCreate = afterWatermark(r.at)) }
                .onFailure { Log.e(tag, "Verify/create from report row failed", it) }
        }
        // Anything the report never confirmed, past the timeout → suspected fake SMS, held for review.
        runCatching { reader.flagUnverifiedFakes(presentTix) }.onFailure { Log.e(tag, "Flag-unverified failed", it) }
    }

    /**
     * Stage 3 Phase 3a-2: for each real shilling payout, ask the backend to DRY-RUN the merchant-API
     * send — resolve the recipient (b2p person / b2b merchant) and log what it WOULD send. No money
     * moves (no b2p/b2b is called). Each order is dry-run once; runs only when sendMode = DRYRUN.
     */
    suspend fun dryRunRecentPayouts() {
        if (BackendMerchant.sendModeCached(context) != "DRYRUN" || !BackendMerchant.isConfiguredCached(context)) return
        val prefs = context.getSharedPreferences("merchant_backend", android.content.Context.MODE_PRIVATE)
        val done = HashSet(prefs.getStringSet("dryDone", emptySet()) ?: emptySet())
        val cutoff = Instant.now().minusSeconds(15 * 60)
        val recent = db.transactionDao().getByStatus(com.wareejiye.system.data.STATUS_TRANSFERRED).filter { tx ->
            tx.isExchange() && tx.payout_currency == "SLSH" && tx.payout_amount > 0.0 && tx.id !in done &&
                runCatching { Instant.parse(tx.created_at).isAfter(cutoff) }.getOrDefault(false)
        }
        for (tx in recent) {
            val recipient = tx.recharge.ifBlank { tx.sender }
            val asMerchant = runCatching { com.wareejiye.system.data.MerchantPay.get(context, tx.sender)?.asMerchant == true }.getOrDefault(false)
            val type = if (asMerchant) "merchant" else "person"
            val amt = if (tx.payout_amount == Math.floor(tx.payout_amount)) tx.payout_amount.toLong().toString() else "%.2f".format(tx.payout_amount)
            runCatching { BackendMerchant.drySend(context, tx.id, recipient, amt, type) }
                .onSuccess { state -> if (state == "WOULD_SEND" || state == "NO_RECEIVER" || state == "BAD_INPUT") done.add(tx.id) }
                .onFailure { Log.e(tag, "Dry-run send failed for ${tx.id}", it) }
        }
        val trimmed = if (done.size > 300) done.toList().takeLast(300).toSet() else done
        prefs.edit().putStringSet("dryDone", trimmed).apply()
    }

    suspend fun confirmOutFromReport() {
        if (!BackendMerchant.isOnline(context)) return
        val zone = java.time.ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val capStart = today.minusDays(REPORT_LOOKBACK_DAYS)

        // Orders still awaiting a shilling confirmation: Processing (dialed, "await:") and Unsuccessful
        // (dialed but a ZAAD issue / no SMS — it may actually have gone out through the merchant account).
        val awaiting = (db.transactionDao().getByStatus("Processing") + db.transactionDao().getByStatus("Unsuccessful"))
            .filter { tx ->
                tx.isExchange() && tx.payout_currency == "SLSH" &&
                    (tx.status == "Processing" && tx.payout_ref.orEmpty().startsWith("await:") ||
                        tx.status == "Unsuccessful" && tx.failure_reason.orEmpty().contains("ZAAD"))
            }

        // Window follows the oldest order we still owe a confirmation for, clamped to the 3-day cap;
        // just today when nothing is pending. So a phone that was off over midnight reconciles on boot.
        val oldestDay = awaiting.mapNotNull {
            runCatching { Instant.parse(it.created_at).atZone(zone).toLocalDate() }.getOrNull()
        }.minOrNull()
        val startDate = (oldestDay ?: today).let { if (it.isBefore(capStart)) capStart else it }

        val reported = BackendMerchant.report(context, startDate.toString(), today.toString()) ?: return
        val rows = reported.second

        runCatching { MerchantLedger.record(db, rows) }.onFailure { Log.e(tag, "Merchant ledger record failed", it) }

        if (awaiting.isEmpty()) return

        val usedTix = db.transactionDao().getAll().mapNotNull { it.payout_ref?.takeIf { r -> r.isNotBlank() } }.toHashSet()
        fun same(a: Double, b: Double) = kotlin.math.abs(a - b) < 0.005
        val now = Instant.now().toString()
        val claimed = HashSet<String>()   // order ids paired in this pass (so one row can't claim two)

        // Oldest payout first, so an earlier payout pairs with the earlier matching order.
        val debits = rows.filter { it.debit > 0.0 && it.recipient.length >= 5 && it.tix !in usedTix }
            .sortedBy { it.at }

        for (r in debits) {
            val rowAt = runCatching { Instant.parse(r.at) }.getOrNull() ?: continue
            // A row is this order's only if the payout happened at/after the order's pay-in SMS time.
            // A row before that belongs to an earlier order that already went out — never this one.
            val tx = awaiting.filter { tx ->
                tx.id !in claimed && same(tx.payout_amount, r.debit) &&
                    Exchange.dialNumber(tx.recharge.ifBlank { tx.sender }).takeLast(9) == r.recipient &&
                    runCatching { !Instant.parse(tx.created_at).isAfter(rowAt) }.getOrDefault(false)
            }.minByOrNull { it.created_at } ?: continue   // oldest matching order first

            usedTix.add(r.tix); claimed.add(tx.id)
            db.transactionDao().upsert(tx.copy(status = STATUS_TRANSFERRED, process_time = tx.process_time ?: now,
                failure_reason = null, payout_ref = r.tix))
            addActivity(tx.id, "Merchant report confirmed: transferred ${Exchange.money(r.debit, "SLSH")} to ${r.recipient} (Tix ${r.tix})")
            heldWith(tx).forEach { h ->
                db.transactionDao().upsert(h.copy(status = STATUS_TRANSFERRED, payout_amount = 0.0, process_time = now,
                    failure_reason = null, payout_ref = "with order ${tx.id.take(8)}"))
                addActivity(h.id, "Paid together with order ${tx.id.take(8)} (Tix ${r.tix})")
            }
            Log.i(tag, "Report Tix ${r.tix} confirmed order ${tx.id.take(8)} (shilling payout)")
        }
    }

    /**
     * ZAAD failure replies that arrive as an SMS AFTER the dial ended (not on the dial screen):
     *   "… kuguma filna …"                         the balance is not enough
     *   "… ma laha ZAAD" / "waanu ka xunahay …"     the recipient has no ZAAD account
     * Marks the awaiting payout/refund Unsuccessful at once with this exact cause, so the order's top
     * note shows what really happened instead of the generic "no confirmation in $AWAIT_MINUTES min".
     * USSD is sent one at a time and an order waits for its SMS right after dialling, so the newest
     * awaiting order is the one this reply is about. Returns true when it settled an order.
     */
    suspend fun failFromSms(body: String): Boolean {
        val snippet = BundleUssdDispatcher.cleanCarrierText(body).trim().take(90)
        val reason = when {
            listOf("kuguma filna", "guma filna").any { body.contains(it, true) } ->
                "Not sent — the balance is not enough. $snippet"
            listOf("ma laha", "waanu ka xunahay").any { body.contains(it, true) } ->
                "Not sent — the recipient has no ZAAD account. $snippet"
            else -> return false
        }
        val awaiting = db.transactionDao().getByStatus("Processing")
            .filter { it.isExchange() && it.payout_ref.orEmpty().startsWith("await:") }
            .maxByOrNull { it.payout_ref.orEmpty() }   // payout_ref = "await:<ISO time>" → newest first
            ?: return false
        db.transactionDao().upsert(awaiting.copy(status = "Unsuccessful", failure_reason = reason))
        addActivity(awaiting.id, reason)
        heldWith(awaiting).forEach { h ->
            db.transactionDao().getById(h.id)?.let {
                db.transactionDao().upsert(it.copy(status = "Unsuccessful",
                    failure_reason = "Paid together with order ${awaiting.id.take(8)}: $reason"))
            }
        }
        Log.w(tag, "ZAAD failure SMS → order ${awaiting.id.take(8)} unsuccessful: $reason")
        return true
    }

    /**
     * Looks in the recent inbox for ZAAD's "… ayaad u dirtay …" confirmation of THIS exact payout
     * (same currency, amount and recipient) whose Tix no order has claimed yet, and returns that Tix.
     * Guards a resend: if ZAAD already confirms the money went out, the order is marked done instead
     * of being paid a second time. Each Tix is used once, so two genuine identical sends still work.
     */
    private suspend fun alreadyPaid(phone: String, amount: Double, currency: String, sender: String = ""): String? {
        val to = Exchange.dialNumber(phone)
        val alsoTo = Exchange.dialNumber(sender)   // a merchant payout's SMS names the customer's own number
        if (to.length < 5) return null   // covers a 6-digit merchant number as well as an 8/9-digit normal one
        val usedTix = db.transactionDao().getAll().mapNotNull { it.payout_ref?.takeIf { r -> r.isNotBlank() } }.toHashSet()
        val cutoff = Instant.now().minusSeconds(6L * 60 * 60)   // only confirmations from the last 6 hours
        for (sms in db.smsDao().getAll()) {                     // newest first
            if (runCatching { Instant.parse(sms.timestamp).isBefore(cutoff) }.getOrDefault(false)) break
            val m = SENT_SMS.find(sms.body) ?: continue
            val tix = m.groupValues[1]
            if (tix.isBlank() || tix in usedTix) continue
            val cur = when {
                m.groupValues[2].contains("$") -> "USD"
                m.groupValues[2].isNotBlank() -> "SLSH"
                else -> when (sms.phone.filter { it.isDigit() }) { "898" -> "USD"; "222" -> "SLSH"; else -> continue }
            }
            val amt = m.groupValues[3].replace(",", "").toDoubleOrNull() ?: continue
            val smsTo = Exchange.dialNumber(m.groupValues[4])
            if (cur == currency && kotlin.math.abs(amt - amount) < 0.005 && (smsTo == to || (alsoTo.isNotEmpty() && smsTo == alsoTo))) return tix
        }
        return null
    }

    /** Minutes a no-id (e.g. Soltelco) pay-in is matched against a recent payout — the only fallback window. */
    private val FALLBACK_DOUBLE_MINUTES = 10L

    /** The received-money SMS's own transaction id, kept on the order as "txn:<Tix>"; null when the pay-in had none. */
    private fun payInRef(tx: TransactionEntity): String? =
        tx.sms_fingerprint?.takeIf { it.startsWith("txn:") }?.removePrefix("txn:")?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Blocks a double payout before dialling (order → Unsuccessful, no money sent). The rule is one
     * payout per incoming payment: a payment is identified by the Tix/Tixraac on its received-money SMS.
     *
     *  - Pay-in has a Tix (the normal case): refuse only if another order for the SAME pay-in Tix was
     *    already paid or is being paid. A different pay-in Tix — even same number and amount — is new
     *    money and is paid normally, with no time window, so genuine repeats are never blocked.
     *  - Pay-in has no Tix (some Soltelco pay-ins): nothing to match on, so fall back to a short
     *    number + amount + currency window against other no-id orders only.
     */
    private suspend fun doubleGuard(tx: TransactionEntity, phone: String, q: Exchange.Quote): String? {
        val to = Exchange.dialNumber(phone)
        val payout = Exchange.money(q.amount, q.currency)
        fun same(a: Double, b: Double) = kotlin.math.abs(a - b) < 0.005
        fun inFlight(o: TransactionEntity) = o.status == "Processing" && o.payout_ref.orEmpty().startsWith("await:")

        val myRef = payInRef(tx)
        if (myRef != null) {
            val sibling = (db.transactionDao().getByStatus(STATUS_TRANSFERRED) +
                db.transactionDao().getByStatus(STATUS_REFUNDED) +
                db.transactionDao().getByStatus("Processing")).firstOrNull { o ->
                    o.id != tx.id && o.isExchange() && payInRef(o) == myRef &&
                        (o.status != "Processing" || inFlight(o))
                }
            sibling?.let {
                return "Possible double payout: this ${Exchange.money(tx.price, tx.currency)} (Tix $myRef) was already " +
                    "paid by order ${it.id.take(8)}. The same payment is paid once — not sent again; check ZAAD."
            }
            return null   // new money (its own pay-in Tix) — pay it
        }

        // No pay-in Tix: compare only against other no-id orders within a short window (needs a full 9-digit
        // number to tell recipients apart; a short merchant number always carries a pay-in Tix, handled above).
        if (to.length < Exchange.NORMAL_MIN) return null
        val recent = Instant.now().minusSeconds(FALLBACK_DOUBLE_MINUTES * 60)
        (db.transactionDao().getByStatus("Processing") + db.transactionDao().getByStatus(STATUS_TRANSFERRED)).firstOrNull { o ->
            o.id != tx.id && o.isExchange() && payInRef(o) == null && o.payout_currency == q.currency && same(o.payout_amount, q.amount) &&
                Exchange.dialNumber(o.recharge.ifBlank { o.sender }) == to &&
                (inFlight(o) || o.status == STATUS_TRANSFERRED &&
                    runCatching { Instant.parse(o.process_time ?: o.created_at).isAfter(recent) }.getOrDefault(false))
        }?.let {
            return "Possible double payout: order ${it.id.take(8)} already paid $payout to $to in the last " +
                "$FALLBACK_DOUBLE_MINUTES min, and this payment has no transaction id to tell them apart. " +
                "Not sent automatically — check ZAAD and resend only if this is a separate order."
        }
        return null
    }

    private var lastCallSeen = 0L
    /** Timing of the last dial, for the Phone log ("USSD 23.4s"). */
    private var lastTiming = ""
    private var busySince = 0L
    private fun phoneBusy(): Boolean {
        val inCall = runCatching { context.getSystemService(android.telecom.TelecomManager::class.java)?.isInCall == true }.getOrDefault(false)
        val now = android.os.SystemClock.elapsedRealtime()
        if (inCall) {
            if (busySince == 0L) busySince = now
            val mins = (now - busySince) / 60_000
            if (mins >= 3) {
                com.wareejiye.system.data.DiagLog.once("incall", "error",
                    "Phone has reported 'in a call' for $mins+ min — no order can be sent until it clears. Closing any stuck USSD popup.")
                if (mins == 3L) runCatching { com.wareejiye.system.ussd.UssdAccessibilityService.forceDismissDialog() }
            }
            lastCallSeen = now; return true
        }
        if (busySince != 0L) {
            val secs = (now - busySince) / 1000
            if (secs >= 60) com.wareejiye.system.data.DiagLog.warn("Phone 'in a call' state cleared after ${secs}s — sending resumes")
            busySince = 0L; com.wareejiye.system.data.DiagLog.clearOnce("incall")
        }
        return now - lastCallSeen < 3_000L
    }

    private suspend fun fail(tx: TransactionEntity, reason: String) {
        db.transactionDao().upsert(tx.copy(status = "Unsuccessful", failure_reason = reason))
        addActivity(tx.id, reason)
        Log.w(tag, "Exchange ${tx.id.take(8)} unsuccessful: $reason")
    }

    private suspend fun addActivityOnce(txId: String, message: String) {
        val tx = db.transactionDao().getById(txId) ?: return
        val arr = JSONArray(tx.activity_json)
        if (arr.length() > 0 && arr.getJSONObject(arr.length() - 1).optString("message") == message) return
        addActivity(txId, message)
    }

    private suspend fun addActivity(txId: String, message: String) {
        val tx = db.transactionDao().getById(txId) ?: return
        val arr = JSONArray(tx.activity_json).put(JSONObject().apply {
            put("id", java.util.UUID.randomUUID().toString())
            put("timestamp", Instant.now().toString())
            put("message", message)
            put("type", "system")
        })
        db.transactionDao().upsert(tx.copy(activity_json = arr.toString()))
    }
}
