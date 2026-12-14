package com.wareejiye.system.moduleB

import android.content.Context
import android.util.Log
import com.wareejiye.system.data.HOLD_AWAITING_ASSIGNMENT
import com.wareejiye.system.data.HageRoomDatabase
import com.wareejiye.system.data.SimRouteEntity
import com.wareejiye.system.data.TransactionEntity
import com.wareejiye.system.ussd.BalanceParser
import com.wareejiye.system.ussd.PlaceholderUssd
import com.wareejiye.system.ussd.SecurePrefs
import com.wareejiye.system.ussd.SendMoneyUssdInteractive
import com.wareejiye.system.ussd.UssdAccessibilityService
import com.wareejiye.system.ussd.UssdExecutor
import com.wareejiye.system.ussd.UssdPinBridge
import com.wareejiye.system.ussd.UssdResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.Instant

data class BundleDispatchResult(
    val success: Boolean,
    val reason: String? = null,
    val confirmationText: String? = null
)

object BundleUssdDispatcher {
    private const val TAG = "HageModuleB"

    const val BALANCE_USSD = "*999#"

    /** Answer sent to the reseller confirmation prompt ("1" = I agree). */
    const val CONFIRM_REPLY = "1"

    /**
     * Dials *999# on the route's SIM and returns (balance, raw reply). Balance is null when the
     * reply could not be read; the raw reply is logged so its wording can be added here.
     */
    suspend fun checkResellerBalance(context: Context, route: SimRouteEntity): Pair<Double?, String> =
        withContext(Dispatchers.IO) {
            val executor = UssdExecutor(context, route.subscription_id)
            val r = executor.sendOneStep(BALANCE_USSD)
            var text = (r as? UssdResult.Message)?.text.orEmpty()
            // API USSD can be refused by the carrier (code -1): open *999# in the phone popup and read it.
            if (text.isBlank() && UssdAccessibilityService.isEnabled(context)) {
                Log.w(TAG, "Balance check via API failed ($r) — reading *999# from the phone popup")
                text = withContext(Dispatchers.Main) {
                    if (executor.launchSystemUssdPopup(BALANCE_USSD)) UssdAccessibilityService.readUssdPopup() else ""
                }
            }
            Log.i(TAG, "Balance check SIM ${route.sim_no}: \"$text\" ($r)")
            parseResellerBalance(text) to text
        }

    /** Amount next to a balance word, else a $ amount, else the first decimal amount. */
    fun parseResellerBalance(text: String): Double? {
        if (text.isBlank()) return null
        // Somtel *999#: "2. Reseller: $1.05 - Active" — the reseller float, not "Hadhagaaga" (airtime).
        com.wareejiye.system.moduleA.ResellerSms.balance(text)?.let { return it }
        com.wareejiye.system.moduleA.BalanceSmsParser.parse(text)?.let { return it }
        Regex("""\$\s*([\d,]+(?:\.\d+)?)""").find(text)
            ?.let { return it.groupValues[1].replace(",", "").toDoubleOrNull() }
        Regex("""(?<!\d)(\d{1,7}(?:,\d{3})*\.\d{1,2})(?!\d)""").find(text)
            ?.let { return it.groupValues[1].replace(",", "").toDoubleOrNull() }
        return null
    }

    /** Carrier replies that mean the bundle was NOT sent. Add new wording here as it is seen. */
    private val REJECTION_PHRASES = listOf(
        "kama diwan gashan", "kama diiwaan gashan", "ma diiwaan", "lama ogola", "ma haysid",
        "khalad", "failed", "invalid", "not registered", "insufficient", "ku filna", "error"
    )

    /** Carrier replies that confirm the bundle was sent. */
    private val SUCCESS_PHRASES = listOf(
        "success", "waa la diray", "delivered", "waa lagu shubay", "shubtay", "u furtay", "u dirtay", "u wareejisay"
    )

    /**
     * Bundle USSD template — one step per line.
     * Placeholders: {PIN}, {RECHARGE}, {SERVICE_CODE}, {RECIPIENT}
     * Configure via SecurePrefs.bundleUssdSteps (defaults below).
     */
    fun defaultBundleSteps(): String =
        "*800#\n" +
            "{PIN}\n" +
            "3\n" +
            "{SERVICE_CODE}\n" +
            "{RECHARGE}\n" +
            "1"

    fun expandBundleSteps(
        raw: String,
        pin: String,
        recharge: String,
        serviceCode: String
    ): List<String> {
        val pinDigits = PlaceholderUssd.resolvePinDigitsForUssd(pin)
        return raw.lines()
            .map { line ->
                line.trim()
                    .replace("{PIN}", pinDigits)
                    .replace("{RECHARGE}", recharge.trim())
                    .replace("{RECIPIENT}", recharge.trim())
                    .replace("{SERVICE_CODE}", serviceCode.trim())
            }
            .filter { it.isNotEmpty() }
    }

    /** Carrier popup text as an order note: no button labels, single line, not too long. */
    fun cleanCarrierText(t: String): String = t.lines().map { it.trim() }
        .filter { it.isNotBlank() && !it.equals("OK", true) && !it.equals("Cancel", true) && !it.equals("Send", true) && !it.equals("Dismiss", true) }
        .joinToString(" ").replace(Regex("\\s+"), " ").take(220)

    suspend fun dispatch(
        context: Context,
        route: SimRouteEntity,
        recharge: String,
        serviceCode: String
    ): BundleDispatchResult = withContext(Dispatchers.IO) {
        val prefs = SecurePrefs(context)
        UssdPinBridge.applyRuntimeUssdTimings(prefs)

        if (recharge.length < 9) {
            return@withContext BundleDispatchResult(false, "Invalid recharge number")
        }

        val pin = com.wareejiye.system.data.SimPins.forRoute(context, route)
        // Never dial a bundle code without the PIN: the carrier answers "not registered" and the order fails.
        if (pin.isBlank() && (serviceCode.contains("{PIN}") || prefs.bundleUssdSteps.ifBlank { defaultBundleSteps() }.contains("{PIN}"))) {
            return@withContext BundleDispatchResult(false, "Reseller PIN not set — enter it in Settings → Security, then resend")
        }
        // A package code that is a full USSD (e.g. *134*{RECHARGE}*50*{PIN}#) is sent as one stacked dial.
        val steps = if (serviceCode.trim().startsWith("*")) {
            expandBundleSteps(serviceCode, pin, recharge, "")
        } else {
            expandBundleSteps(prefs.bundleUssdSteps.ifBlank { defaultBundleSteps() }, pin, recharge, serviceCode)
        }
        if (steps.isEmpty()) {
            return@withContext BundleDispatchResult(false, "No USSD steps configured")
        }

        val executor = UssdExecutor(context, route.subscription_id)
        Log.i(TAG, "Dispatching bundle via SIM ${route.sim_no} steps=${steps.size}")

        // One-line reseller code: dial it, then answer "1" (I agree) on the confirmation prompt.
        val oneLineCode = serviceCode.trim().startsWith("*") && steps.size == 1
        var results = if (oneLineCode) {
            SendMoneyUssdInteractive.dialThenReply(context, executor, steps.first(), CONFIRM_REPLY)
        } else if (prefs.useAccessibilityUssdPin) {
            SendMoneyUssdInteractive.runSendChain(
                context = context,
                executor = executor,
                steps = steps,
                stepDelayMs = prefs.stepDelayMs,
                prefs = prefs
            )
        } else {
            executor.sendChain(steps, prefs.stepDelayMs)
        }

        // Code -1 is often "session busy" right after another USSD popup: wait and dial once more.
        if (!oneLineCode && results.any { it is UssdResult.Failure } && results.none { it is UssdResult.Message }) {
            Log.w(TAG, "USSD failed — retrying once in 5s")
            kotlinx.coroutines.delay(5000)
            results = executor.sendChain(steps, prefs.stepDelayMs)
        }

        val combined = results.filterIsInstance<UssdResult.Message>().joinToString("\n") { it.text }
        val failed = results.filterIsInstance<UssdResult.Failure>().firstOrNull()

        if (failed != null) {
            return@withContext BundleDispatchResult(
                success = false,
                // Carrier / system message when there is one (e.g. "Haraagaagu kuma filna"), else the code.
                reason = failed.message?.trim()?.takeIf { it.isNotBlank() && it != "confirmation prompt not answered" }
                    ?.let { cleanCarrierText(it) } ?: "USSD failed code=${failed.code}",
                confirmationText = combined.ifBlank { null }
            )
        }

        // "mahadsanid" (thank you) ends rejections too, so it is not a success signal.
        val failure = REJECTION_PHRASES.any { combined.contains(it, true) } ||
            BalanceParser.looksLikeUssdFailureWithoutBalanceLine(combined)

        val success = !failure && SUCCESS_PHRASES.any { combined.contains(it, true) }

        when {
            failure -> BundleDispatchResult(false, reason = cleanCarrierText(combined), confirmationText = combined)
            success -> BundleDispatchResult(true, confirmationText = combined)
            // Never assume success: the operator reads the carrier text in Activity before reSending.
            combined.isNotBlank() -> BundleDispatchResult(false, reason = cleanCarrierText(combined), confirmationText = combined)
            else -> BundleDispatchResult(false, reason = "No USSD confirmation received")
        }
    }
}

class BundleTransferEngine(private val db: HageRoomDatabase, private val context: Context) {
    private var lastBlockedReason: String? = null
    private val tag = "HageModuleB"
    private var lastCallSeen = 0L

    suspend fun pollAndProcess() {
        // Subscription check (cached, so it also applies offline): payments stay Pending until renewed.
        com.wareejiye.system.data.SendSwitch.markIfBlocked(context)
        if (!com.wareejiye.system.data.SendSwitch.isOn(context)) {
            val reason = com.wareejiye.system.data.SendSwitch.offReason(context) ?: "off"
            if (reason != lastBlockedReason) Log.w(tag, "Sending paused: $reason")
            lastBlockedReason = reason
            return
        }
        lastBlockedReason = null
        // Held records (awaiting assignment / Auto Send off) are never picked up here.
        for (tx in db.transactionDao().getDispatchable()) {
            processTransaction(tx)
        }

        val scheduled = db.transactionDao().getByStatus("Scheduled")
        val now = Instant.now()
        for (tx in scheduled) {
            val at = tx.scheduled_at?.let { runCatching { Instant.parse(it) }.getOrNull() }
            if (at != null && !at.isAfter(now)) {
                db.transactionDao().upsert(tx.copy(status = "Pending", scheduled_at = null, hold_reason = null))
                addActivity(tx.id, "Scheduled time reached → Pending")
            }
        }
    }

    /** True while a call is ringing/active, and for 3 s after it ends (line needs a moment to free up). */
    private fun phoneBusy(): Boolean {
        val inCall = runCatching {
            context.getSystemService(android.telecom.TelecomManager::class.java)?.isInCall == true
        }.getOrDefault(false)
        val now = android.os.SystemClock.elapsedRealtime()
        if (inCall) { lastCallSeen = now; return true }
        return now - lastCallSeen < 3_000L
    }

    private suspend fun processTransaction(tx: TransactionEntity) {
        if (tx.recharge.isBlank() || tx.service.isBlank() || tx.service == "Unknown") {
            db.transactionDao().upsert(tx.copy(hold_reason = HOLD_AWAITING_ASSIGNMENT))
            addActivity(tx.id, "Missing recharge number or bundle — awaiting operator assignment")
            return
        }

        val route = selectRoute(tx) ?: run {
            addActivityOnce(tx.id, "No enabled SIM route — waiting")
            return
        }

        // Dual-SIM standby: no USSD while any call is on. Stay Pending; the next loop after the call ends sends it.
        if (phoneBusy()) {
            addActivityOnce(tx.id, "Waiting — phone is on a call; sends automatically when the call ends")
            return
        }

        // The exact bundle chosen for this order: same service AND same Data value (set when the payment was matched).
        // Never guess between several bundles of a service — a wrong guess sends a dearer bundle.
        val sameService = db.priceDao().getAll().filter { it.enabled && it.service.equals(tx.service, ignoreCase = true) }
        val pkg = sameService.firstOrNull { tx.data > 0 && kotlin.math.abs(it.data_cost - tx.data) < 0.0001 }
            ?: sameService.firstOrNull { it.amount == tx.price }
            ?: sameService.singleOrNull()
        if (pkg == null || pkg.ussd_service_code.isBlank()) {
            db.transactionDao().upsert(tx.copy(status = "Invalid", hold_reason = null,
                failure_reason = "Cannot tell which ${tx.service} bundle to send (data ${tx.data}, paid ${tx.price}) — assign the package and resend"))
            addActivity(tx.id, "Not sent: no exact bundle match for service '${tx.service}' data=${tx.data}")
            return
        }
        val serviceCode = pkg.ussd_service_code
        Log.i(tag, "Bundle for ${tx.id.take(8)}: ${pkg.service} data=${pkg.data_cost} price=${pkg.amount} ussd=${pkg.ussd_service_code.replace(Regex("\\{PIN\\}"), "****")}")
        db.transactionDao().upsert(
            tx.copy(status = "Processing", sim_no = route.sim_no, account_no = route.account_no)
        )
        addActivity(tx.id, "Dispatch started via SIM ${route.sim_no}")

        // The app is locked (white card over a dimmed screen) while the bundle is dialled.
        val result = com.wareejiye.system.data.DialLock.during("Sending bundle…", "${pkg.service} → ${tx.recharge}") {
            BundleUssdDispatcher.dispatch(context, route, tx.recharge, serviceCode)
        }
        result.confirmationText?.let { addActivity(tx.id, "Carrier response: $it") }

        // Re-read so the activity entries written above are not overwritten by the stale snapshot.
        val current = db.transactionDao().getById(tx.id) ?: return
        if (result.success) {
            // Record the SIM balance: the carrier's figure from the confirmation when present,
            // otherwise old balance minus this bundle (a later balance SMS corrects it).
            val reported = result.confirmationText?.let { com.wareejiye.system.moduleA.BalanceSmsParser.parse(it) }
                ?: runCatching { BundleUssdDispatcher.checkResellerBalance(context, route).first }.getOrNull()
            val newBalance = reported ?: (route.balance - tx.data).coerceAtLeast(0.0)
            db.simRouteDao().update(route.copy(balance = newBalance))
            addActivity(tx.id, "SIM ${route.sim_no} balance recorded: $newBalance" + if (reported == null) " (estimated — *999# reply not readable)" else "")
            db.transactionDao().upsert(
                current.copy(
                    status = "Successful",
                    process_time = Instant.now().toString(),
                    failure_reason = null
                )
            )
            addActivity(tx.id, "Bundle delivered successfully")
            runCatching { com.wareejiye.system.data.Referrals.onDelivered(context, db, tx.sender) }.getOrNull()?.let { addActivity(tx.id, it) }
        } else {
            markUnsuccessful(current, result.reason ?: "Unknown")
        }
    }

    /** A route qualifies when it is enabled, its device is online, and its float covers this bundle. */
    private suspend fun selectRoute(tx: TransactionEntity): SimRouteEntity? =
        // Bundles go out on a Somtel SIM; the Telesom SIM is only for ZAAD payments / wallet refunds.
        db.simRouteDao().getEnabled().firstOrNull { !it.network.equals("Telesom", true) }

    private suspend fun markUnsuccessful(tx: TransactionEntity, reason: String) {
        db.transactionDao().upsert(tx.copy(status = "Unsuccessful", failure_reason = reason))
        addActivity(tx.id, "Delivery failed: $reason")
        Log.w(tag, "Transaction ${tx.id} failed: $reason")
    }

    /** Avoids repeating the same waiting message on every 3-second poll. */
    private suspend fun addActivityOnce(txId: String, message: String) {
        val tx = db.transactionDao().getById(txId) ?: return
        val arr = JSONArray(tx.activity_json)
        if (arr.length() > 0 && arr.getJSONObject(arr.length() - 1).optString("message") == message) return
        addActivity(txId, message)
    }

    private suspend fun addActivity(txId: String, message: String) {
        val tx = db.transactionDao().getById(txId) ?: return
        val arr = JSONArray(tx.activity_json)
        arr.put(JSONObject().apply {
            put("id", java.util.UUID.randomUUID().toString())
            put("timestamp", Instant.now().toString())
            put("message", message)
            put("type", "system")
        })
        db.transactionDao().upsert(tx.copy(activity_json = arr.toString()))
    }
}
