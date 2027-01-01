package com.wareejiye.system.data

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

/**
 * Connection to the Hage admin portal.
 *  - Business login (username/password issued by the admin) → device token.
 *  - Every 20 s: upload this phone's new and changed data, receive the account status (active / suspended / expiry).
 *  - The account status is cached, so the phone keeps working offline and still stops sending
 *    when the subscription runs out.
 *  - Payment-collector mode (admin's own phone): forwards ZAAD/EVC "received money" SMS.
 * SIM PINs are never sent.
 */
object BackendSync {

    /**
     * Turns a network exception into a message the operator can act on.
     * A TLS/certificate failure (very often a wrong phone clock) is reported separately from a plain
     * no-internet failure, so "my internet works but it still won't connect" is diagnosable.
     */
    private fun connError(e: Throwable): String {
        var c: Throwable? = e
        while (c != null) {
            val n = c.javaClass.name
            if (c is javax.net.ssl.SSLException || c is java.security.cert.CertificateException ||
                c is javax.net.ssl.SSLHandshakeException || c is javax.net.ssl.SSLPeerUnverifiedException ||
                n.contains("SSL") || n.contains("Certificate") || n.contains("Pin") || n.contains("Trust")) {
                return "Secure connection failed. On the phone, set Date & time to Automatic (a wrong clock blocks it), then try again."
            }
            c = c.cause
        }
        return "No connection to the ${brand()} cloud — check your internet and try again"
    }
    /** The app's brand name (app_name), so each flavour shows its own name in messages. */
    private fun brand(): String =
        com.wareejiye.system.HageApplication.instance.getString(com.wareejiye.system.R.string.app_name)
    private const val TAG = "HageSync"
    private const val PREFS = "hage_backend"
    private const val KEY_URL = "url"
    private const val KEY_MUST_CHANGE = "must_change_password"
    private const val KEY_TOKEN = "token"
    private const val KEY_ACCOUNT = "account"
    private const val KEY_LAST_OK = "last_ok"
    private const val KEY_LAST_ERROR = "last_error"
    private const val KEY_COLLECTOR_ON = "collector_on"
    private const val KEY_COLLECTOR_KEY = "collector_key"
    private const val KEY_COLLECTOR_QUEUE = "collector_queue"
    private const val KEY_ORDERS_RESTORED = "orders_restored_v1"
    private const val MIN_INTERVAL_MS = 20_000L

    private var lastRun = 0L
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- state

    /** Built-in cloud address (set in app/build.gradle.kts); a custom one can still be saved for testing. */
    fun serverUrl(ctx: Context): String {
        val saved = prefs(ctx).getString(KEY_URL, "").orEmpty().trim().trimEnd('/')
        // Older builds saved the built-in address at sign-in; treat those as "use the current built-in address".
        // Older builds saved the PC's Wi-Fi address (http://192.168…:8080); the live server replaces any such address.
        if (saved.isBlank() || saved in LEGACY_DEFAULTS || (!saved.startsWith("https://") && !com.wareejiye.system.BuildConfig.DEBUG)) return com.wareejiye.system.BuildConfig.DEFAULT_SERVER
        return saved
    }

    /** Built-in addresses used by earlier versions of the app. */
    private val LEGACY_DEFAULTS = setOf("http://10.44.116.87:8090", "http://10.44.116.87:8080", "http://192.168.8.142:8080", "http://127.0.0.1:8095")
    fun isSignedIn(ctx: Context) = prefs(ctx).getString(KEY_TOKEN, null) != null
    /** The signed-in device token, for other backend calls (e.g. the merchant session relay). */
    fun token(ctx: Context): String? = prefs(ctx).getString(KEY_TOKEN, null)
    fun lastOk(ctx: Context) = prefs(ctx).getString(KEY_LAST_OK, null)
    fun lastError(ctx: Context) = prefs(ctx).getString(KEY_LAST_ERROR, null)

    data class Account(
        val businessName: String,
        val status: String,
        val expiresAt: String,
        val plan: String,
        val allowedByServer: Boolean,
        val message: String,
        val ownerName: String = "",
        val phone: String = "",
        val username: String = "",
        val payerPhones: String = "",
        val yearlyPrice: Double = 0.0,
        val maxDevices: Int = 1,
        val graceDays: Int = 3,
        val renew: Renew? = null
    ) {
        /** Days until expiry, computed on the phone so it stays right offline. */
        val daysLeft: Long
            get() = runCatching { java.time.Duration.between(Instant.now(), Instant.parse(expiresAt)).toDays() }.getOrDefault(0)

        /** Allowed if the server said so AND the cached expiry has not passed (works offline). */
        val allowed: Boolean
            get() = allowedByServer && status != "suspended" && status != "pending" &&
                runCatching { Instant.parse(expiresAt).plus(java.time.Duration.ofDays(graceDays.toLong())).isAfter(Instant.now()) }.getOrDefault(false)

        /** Expired but still in the grace days (sending continues). */
        val inGrace: Boolean
            get() = runCatching { Instant.parse(expiresAt).isBefore(Instant.now()) }.getOrDefault(false) && allowed

        /** Days before expiry when reminders start (set in the admin portal). */
        val remindDays: Int get() = renew?.remindDays ?: 5

        /** In the reminder days, in grace, or expired → show renew prompts. */
        val needsRenewal: Boolean
            get() = status != "pending" && (!allowed || inGrace || daysLeft < remindDays)
    }

    data class RenewOption(val label: String, val days: Int, val usd: Double, val slsh: Double)
    data class Renew(val zaadMerchant: String, val edahabMerchant: String, val zaadUssd: String, val edahabUssd: String,
                     val options: List<RenewOption>, val remindDays: Int = 5, val remindTime: String = "09:00")

    fun account(ctx: Context): Account? = prefs(ctx).getString(KEY_ACCOUNT, null)?.let { raw ->
        runCatching {
            val o = JSONObject(raw)
            Account(o.optString("business_name"), o.optString("status"), o.optString("expires_at"),
                o.optString("plan"), o.optBoolean("allowed"), o.optString("message"),
                o.optString("owner_name"), o.optString("phone"), o.optString("username"),
                o.optString("payer_phones"), o.optDouble("yearly_price", 0.0), o.optInt("max_devices", 1),
                o.optInt("grace_days", 3),
                o.optJSONObject("renew")?.let { r ->
                    val arr = r.optJSONArray("options")
                    Renew(r.optString("zaad_merchant"), r.optString("edahab_merchant"), r.optString("zaad_ussd"), r.optString("edahab_ussd"),
                        (0 until (arr?.length() ?: 0)).map { i -> arr!!.getJSONObject(i).let { x ->
                            RenewOption(x.optString("label"), x.optInt("days"), x.optDouble("usd"), x.optDouble("slsh")) } },
                        r.optInt("remind_days", 5), r.optString("remind_time", "09:00"))
                })
        }.getOrNull()
    }

    /** True when bundles may be sent. Not signed in → false (the app requires a business login). */
    /** Offline-first: a phone that never signed in works fully; a signed-in one follows its (cached) subscription. */
    fun sendingAllowed(ctx: Context): Boolean = account(ctx)?.allowed ?: true

    fun blockedReason(ctx: Context): String {
        val a = account(ctx) ?: return "Not signed in to a business account"
        if (a.status == "suspended") return "Account suspended — contact ${brand()} admin"
        if (a.status == "pending") return "Account waiting for ${brand()} admin approval — sending starts once approved"
        if (a.inGrace) return ""
        return if (!a.allowed) "Subscription expired — renew to continue sending" else ""
    }

    // ---------------------------------------------------------------- login

    /** Returns null on success, else an error message. */
    suspend fun login(ctx: Context, url: String, username: String, password: String): String? =
        authenticate(ctx, url, "/api/app/login", JSONObject().put("username", username.trim()).put("password", password))

    /** Creates a new business account (free trial) and signs this phone in. */
    suspend fun signup(ctx: Context, url: String, businessName: String, ownerName: String, phone: String, email: String, password: String,
                       referralCode: String = ""): String? =
        authenticate(ctx, url, "/api/app/signup", JSONObject().put("business_name", businessName.trim()).put("owner_name", ownerName.trim())
            .put("phone", phone.trim()).put("email", email.trim()).put("password", password).put("referral_code", referralCode.trim().uppercase()))

    /** Refer & earn: this business's code, offer, wallet, referred businesses and withdrawals. Returns (json, error). */
    suspend fun referral(ctx: Context): Pair<JSONObject?, String?> = withContext(Dispatchers.IO) {
        val token = prefs(ctx).getString(KEY_TOKEN, null) ?: return@withContext null to "Not signed in"
        try {
            val conn = (URL("${serverUrl(ctx)}/api/app/referral").openConnection() as HttpURLConnection).apply {
                connectTimeout = 4_000; readTimeout = 20_000; setRequestProperty("Authorization", "Bearer $token") }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (code in 200..299) JSONObject(text) to null
            else null to (runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null } ?: "Request failed ($code)")
        } catch (e: Exception) { null to "Server not reachable" }
    }

    /**
     * One-time restore of this business's orders from the server after a reinstall, so the phone can show
     * and search its 18/19 (and all) history again. Restored orders are COMPLETED records: any still-in-flight
     * status (Pending/Processing/Scheduled/PreOrder) is skipped, so the engine can never re-dial or re-pay.
     * A local order of the same id is kept (never overwritten). Self-gated; retries each loop until it succeeds.
     */
    suspend fun restoreOrdersOnce(ctx: Context, db: HageRoomDatabase) = withContext(Dispatchers.IO) {
        val p = prefs(ctx)
        if (p.getBoolean(KEY_ORDERS_RESTORED, false)) return@withContext
        val token = p.getString(KEY_TOKEN, null) ?: return@withContext   // not signed in yet — try again next loop
        try {
            val conn = (URL("${serverUrl(ctx)}/api/app/orders").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000; readTimeout = 30_000; setRequestProperty("Authorization", "Bearer $token") }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()
            if (code !in 200..299) { Log.w(TAG, "Order restore failed ($code) — will retry"); return@withContext }
            val arr = JSONArray(text)
            val skip = setOf("Pending", "Processing", "Scheduled", "PreOrder")   // never restore work-in-progress
            var n = 0
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("id"); if (id.isBlank()) continue
                val status = o.optString("status")
                if (status in skip) continue
                if (db.transactionDao().getById(id) != null) continue       // keep any local copy
                val payIn = o.optString("pay_in_ref").trim()
                db.transactionDao().upsert(TransactionEntity(
                    id = id,
                    business = com.wareejiye.system.ussd.OperatorPrefs.DEFAULT_BUSINESS,
                    provider = o.optString("provider"),
                    service = o.optString("service").ifBlank { "Exchange" },
                    sender = o.optString("sender"),
                    recharge = o.optString("recharge"),
                    price = o.optDouble("price", 0.0),
                    data = o.optDouble("data", 0.0),
                    profit = 0.0,
                    channel = "",
                    account_no = "",
                    sim_no = o.optString("sim_no"),
                    seller = "Restored",
                    status = status,
                    process_time = o.optString("process_time").ifBlank { null },
                    created_at = o.optString("created_at"),
                    scheduled_at = null,
                    activity_json = "[]",
                    audit_json = "[]",
                    sms_fingerprint = if (payIn.isNotEmpty()) "txn:$payIn" else null,
                    failure_reason = o.optString("failure_reason").ifBlank { null },
                    hold_reason = o.optString("hold_reason").ifBlank { null },
                    currency = o.optString("currency").ifBlank { "USD" },
                    exchange_rate = o.optDouble("exchange_rate", 0.0),
                    payout_amount = o.optDouble("payout_amount", 0.0),
                    payout_currency = o.optString("payout_currency"),
                    payout_ref = o.optString("payout_ref")
                ))
                n++
            }
            p.edit().putBoolean(KEY_ORDERS_RESTORED, true).apply()
            Log.i(TAG, "Order restore: inserted $n orders from server")
        } catch (e: Exception) { Log.w(TAG, "Order restore error — will retry", e) }
    }

    /** Ask for the whole referral wallet to be sent to this ZAAD / eDahab number. */
    suspend fun referralPayout(ctx: Context, method: String, number: String): Pair<JSONObject?, String?> = withContext(Dispatchers.IO) {
        val token = prefs(ctx).getString(KEY_TOKEN, null) ?: return@withContext null to "Not signed in"
        try {
            val (code, text) = post("${serverUrl(ctx)}/api/app/referral/payout", JSONObject().put("method", method).put("number", number),
                mapOf("Authorization" to "Bearer $token"))
            if (code in 200..299) JSONObject(text) to null
            else null to (runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null } ?: "Request failed ($code)")
        } catch (e: Exception) { null to "Server not reachable" }
    }

    private suspend fun authenticate(ctx: Context, url: String, path: String, body: JSONObject): String? = withContext(Dispatchers.IO) {
        try {
            val base = url.trim().trimEnd('/').ifBlank { com.wareejiye.system.BuildConfig.DEFAULT_SERVER }
            body.put("device_name", "${Build.MANUFACTURER} ${Build.MODEL}")
            val (code, text) = post("$base$path", body, emptyMap())
            if (code !in 200..299) return@withContext runCatching { JSONObject(text).optString("error") }.getOrNull()
                ?.ifBlank { null } ?: "Request failed ($code)"
            val r = JSONObject(text)
            prefs(ctx).edit()
                .putString(KEY_URL, base)
                .putString(KEY_TOKEN, r.getString("token"))
                .putString(KEY_ACCOUNT, r.getJSONObject("account").also { runCatching { Exchange.applyPortalSteps(ctx, it) } }.toString())
                .putBoolean(KEY_MUST_CHANGE, r.optBoolean("must_change_password", false))
                .remove(KEY_LAST_ERROR)
                .apply()
            runCatching { SubscriptionNotice.check(ctx) }
            null
        } catch (e: Exception) {
            Log.w(TAG, "connect failed: ${e.javaClass.simpleName}: ${e.message}")
            connError(e)
        }
    }

    /** Changes this business's password on the server. Returns null on success, else the error. */
    suspend fun changePassword(ctx: Context, current: String, new: String): String? = withContext(Dispatchers.IO) {
        val token = prefs(ctx).getString(KEY_TOKEN, null) ?: return@withContext "Not signed in"
        try {
            val (code, text) = post("${serverUrl(ctx)}/api/app/change-password",
                JSONObject().put("current", current).put("new", new), mapOf("Authorization" to "Bearer $token"))
            if (code in 200..299) null
            else runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null } ?: "Request failed ($code)"
        } catch (e: Exception) {
            Log.w(TAG, "connect failed: ${e.javaClass.simpleName}: ${e.message}")
            connError(e)
        }
    }

    /** True after an admin reset until the user picks a new password. */
    fun mustChangePassword(ctx: Context) = isSignedIn(ctx) && prefs(ctx).getBoolean(KEY_MUST_CHANGE, false)
    fun clearMustChangePassword(ctx: Context) = prefs(ctx).edit().remove(KEY_MUST_CHANGE).apply()

    /** "I paid from another number": the admin confirms it in the portal. Returns null on success, else the error. */
    suspend fun paymentClaim(ctx: Context, method: String, payer: String, reference: String, amount: Double, period: String): String? =
        withContext(Dispatchers.IO) {
            val token = prefs(ctx).getString(KEY_TOKEN, null) ?: return@withContext "Not signed in"
            try {
                val body = JSONObject().put("method", method).put("payer_phone", payer).put("reference", reference)
                    .put("amount", amount).put("currency", "SLSH").put("period", period)
                val (code, text) = post("${serverUrl(ctx)}/api/app/payment-claim", body, mapOf("Authorization" to "Bearer $token"))
                if (code in 200..299) null
                else runCatching { JSONObject(text).optString("error") }.getOrNull()?.ifBlank { null } ?: "Request failed ($code)"
            } catch (e: Exception) {
                Log.w(TAG, "connect failed: ${e.javaClass.simpleName}: ${e.message}")
                connError(e)
            }
        }

    fun signOut(ctx: Context) {
        prefs(ctx).edit().remove(KEY_TOKEN).remove(KEY_ACCOUNT).remove(KEY_LAST_OK).apply()
    }

    // ---------------------------------------------------------------- sync

    private var dueJob: kotlinx.coroutines.Job? = null

    /** The upload runs in [scope], never in the caller: a slow network must not hold up the sending queue. */
    suspend fun syncIfDue(ctx: Context, db: HageRoomDatabase, scope: kotlinx.coroutines.CoroutineScope) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRun < MIN_INTERVAL_MS) return
        lastRun = now
        flushCollectorQueue(ctx)
        if (isSignedIn(ctx) && dueJob?.isActive != true) dueJob = scope.launch { runCatching { sync(ctx, db) } }
    }

    /** Saves the account (status, expiry, plan…) from a sync answer and updates the subscription notice. */
    private fun saveAccount(ctx: Context, text: String) {
        JSONObject(text).optJSONObject("account")?.let {
            prefs(ctx).edit().putString(KEY_ACCOUNT, it.toString()).apply()
            runCatching { Exchange.applyPortalSteps(ctx, it) }
        }
        runCatching { SubscriptionNotice.check(ctx) }
    }

    /** One upload at a time; a second caller waits and then has little or nothing left to send. */
    private val uploadLock = kotlinx.coroutines.sync.Mutex()

    /** One sync. Returns null on success, else the error message. */
    suspend fun sync(ctx: Context, db: HageRoomDatabase): String? = withContext(Dispatchers.IO) {
        val token = prefs(ctx).getString(KEY_TOKEN, null) ?: return@withContext "Not signed in"
        try {
            // Account first, with a tiny request (the server ignores empty lists): a renewal must reach the phone
            // even when uploading its data is slow or fails.
            try { saveAccount(ctx, send(ctx, token, JSONObject())) }
            catch (e: java.io.IOException) {
                // Saved server not reachable (e.g. the Wi-Fi changed): look for it again on this network, then retry once.
                if (discoverServer(ctx) == null) throw e
                saveAccount(ctx, send(ctx, token, JSONObject()))
            }
            uploadLock.withLock { upload(ctx, db, token) }
            prefs(ctx).edit().putString(KEY_LAST_OK, Instant.now().toString()).remove(KEY_LAST_ERROR).apply()
            null
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            Log.w(TAG, "Sync failed: $msg")
            prefs(ctx).edit().putString(KEY_LAST_ERROR, msg).apply()
            msg
        }
    }

    /** Posts one sync request; returns the answer or throws. */
    private fun send(ctx: Context, token: String, body: JSONObject, readTimeoutMs: Int = 20_000): String {
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()
        val (code, text) = post(serverUrl(ctx) + "/api/app/sync", body.put("app_version", version),
            mapOf("Authorization" to "Bearer $token"), readTimeoutMs)
        if (code == 401) {
            // Password was reset or the phone was signed out by the admin (unless it signed in again meanwhile).
            if (prefs(ctx).getString(KEY_TOKEN, null) == token) signOut(ctx)
            error("Signed out by admin — log in again")
        }
        if (code !in 200..299) error("Server error $code")
        return text
    }

    /**
     * Uploads new and changed rows in small batches. Each confirmed batch is remembered, so after a failure
     * the next sync continues where this one stopped.
     */
    private suspend fun upload(ctx: Context, db: HageRoomDatabase, token: String) {
        val sent = ctx.getSharedPreferences("hage_sync_sent", Context.MODE_PRIVATE)
        // A new sign-in may be another business: send everything again.
        val owner = token.substringBefore('.')
        if (sent.getString(KEY_SENT_OWNER, null) != owner) sent.edit().clear().putString(KEY_SENT_OWNER, owner).apply()
        val data = buildPayload(ctx, db)
        val rows = ArrayList<SyncPlan.Row>()
        for ((section, idField) in ROW_SECTIONS) {
            val arr = data.getJSONArray(section)
            val list = (0 until arr.length()).map { arr.getJSONObject(it) }.map { SyncPlan.Row("$section:${it.optString(idField)}", it.toString()) }
            rows += list
            for (batch in SyncPlan.pending(list, sent.all)) {
                send(ctx, token, JSONObject().put(section, JSONArray(batch.map { JSONObject(it.json) })), 60_000)
                sent.edit().apply { batch.forEach { putInt(it.key, it.hash) } }.apply()
            }
        }
        // The server mirrors these lists (removes what is missing), so each goes whole, and only when it changed.
        for (section in WHOLE_SECTIONS) {
            val list = data.getJSONArray(section)
            val row = SyncPlan.Row("$section:*", list.toString())
            rows += row
            if (list.length() == 0 || sent.all[row.key] == row.hash) continue
            send(ctx, token, JSONObject().put(section, list), 120_000)
            sent.edit().putInt(row.key, row.hash).apply()
        }
        val stale = SyncPlan.stale(rows, sent.all.keys - KEY_SENT_OWNER)
        if (stale.isNotEmpty()) sent.edit().apply { stale.forEach { remove(it) } }.apply()
    }

    private const val KEY_SENT_OWNER = "owner"
    private val ROW_SECTIONS = listOf("logs" to "id", "transactions" to "id", "payouts" to "tix", "receipts" to "ref", "customers" to "id")
    private val WHOLE_SECTIONS = listOf("providers", "sims", "packages", "customer_packages")

    private var lastDiscovery = 0L

    /**
     * Finds the Hage server on the phone's Wi-Fi (same /24 network, port 8080, GET /api/health → {"ok":true}).
     * Saves the address and returns it, or null. Runs at most once a minute.
     */
    suspend fun discoverServer(ctx: Context): String? = withContext(Dispatchers.IO) {
        // The live server has a fixed https address: no Wi-Fi search.
        if (com.wareejiye.system.BuildConfig.DEFAULT_SERVER.startsWith("https://")) return@withContext null
        val now = SystemClock.elapsedRealtime()
        if (now - lastDiscovery < 60_000) return@withContext null
        lastDiscovery = now
        val current = runCatching { URL(serverUrl(ctx)) }.getOrNull()
        val port = current?.port?.takeIf { it > 0 } ?: 8080
        val myIp = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is java.net.Inet4Address }?.hostAddress
        }.getOrNull() ?: return@withContext null
        val prefix = myIp.substringBeforeLast('.')
        fun healthy(host: String): Boolean = runCatching {
            val c = URL("http://$host:$port/api/health").openConnection() as HttpURLConnection
            c.connectTimeout = 700; c.readTimeout = 1500
            try { c.responseCode == 200 && c.inputStream.bufferedReader().readText().contains("\"ok\"") } finally { c.disconnect() }
        }.getOrDefault(false)
        val found = kotlinx.coroutines.coroutineScope {
            (1..254).map { i -> "$prefix.$i" }.filter { it != myIp }.chunked(32).firstNotNullOfOrNull { batch ->
                batch.map { h -> async { if (healthy(h)) h else null } }.awaitAll().firstOrNull { it != null }
            }
        } ?: return@withContext null
        val url = "http://$found:$port"
        prefs(ctx).edit().putString(KEY_URL, url).apply()
        Log.i(TAG, "Server found on Wi-Fi: $url")
        url
    }

    private suspend fun buildPayload(ctx: Context, db: HageRoomDatabase): JSONObject {
        db.customerDao().deleteBlank()   // drop customers with no phone number (also removes them from the portal)
        return JSONObject()
            .put("logs", DiagLog.all())
            .put("transactions", JSONArray(db.transactionDao().getAll().map { t ->
                JSONObject().put("id", t.id).put("sender", t.sender).put("recharge", t.recharge)
                    .put("service", t.service).put("price", t.price).put("data", t.data).put("status", t.status)
                    .put("provider", t.provider).put("sim_no", t.sim_no).put("failure_reason", t.failure_reason)
                    .put("created_at", t.created_at).put("process_time", t.process_time)
                    .put("currency", t.currency).put("exchange_rate", t.exchange_rate).put("payout_amount", t.payout_amount)
                    .put("payout_currency", t.payout_currency).put("payout_ref", t.payout_ref).put("hold_reason", t.hold_reason.orEmpty())
                    // Pay-in reference: the received-money SMS's own Tix ("txn:<Tix>"), so the portal can tell
                    // two genuine payments apart from the same payment paid twice. Blank when the pay-in had none.
                    .put("pay_in_ref", t.sms_fingerprint?.takeIf { it.startsWith("txn:") }?.removePrefix("txn:").orEmpty())
                    .put("merchant_confirmed", t.merchant_confirmed)
            }))
            // Every ZAAD payout seen on this phone (payout ledger) — lets the portal catch a double even
            // when the second payout never became an order (an orphan payout).
            .put("payouts", JSONArray(db.payoutLedgerDao().getAll().map { p ->
                JSONObject().put("tix", p.tix).put("recipient", p.recipient).put("amount", p.amount)
                    .put("currency", p.currency).put("sent_at", p.sent_at).put("order_id", p.order_id.orEmpty())
            }))
            // Every incoming payment seen on this phone (receipt ledger) — so the portal can count a
            // customer's payments IN against their payouts OUT and catch "shilling paid twice, dollar once".
            .put("receipts", JSONArray(db.receiptLedgerDao().getAll().map { r ->
                JSONObject().put("ref", r.ref).put("tix", r.tix).put("sender", r.sender).put("amount", r.amount)
                    .put("currency", r.currency).put("received_at", r.received_at).put("order_id", r.order_id.orEmpty())
            }))
            // Top-up provider numbers — so the portal excludes them from double-send detection.
            .put("providers", JSONArray(Providers.all(ctx).map { it.phone }))
            .put("customers", JSONArray(db.customerDao().getAll().map { c ->
                JSONObject().put("id", c.id).put("phone", c.phone).put("name", c.name)
                    .put("recharge_number", c.recharge_number).put("status", c.status).put("notes", c.notes)
                    .put("created_at", c.created_at)
                    .put("category", CustomerCategories.of(ctx, c.phone))   // its exchange-rate category
            }))
            .put("customer_packages", JSONArray(db.customerPackageDao().getAll().map { p ->
                JSONObject().put("id", p.id).put("sender", p.sender).put("service", p.service).put("provider", p.provider)
                    .put("price", p.price).put("data_cost", p.data_cost).put("enabled", p.enabled).put("auto_send", p.auto_send)
            }))
            .put("packages", JSONArray(db.priceDao().getAll().map { p ->
                JSONObject().put("id", p.id).put("service", p.service).put("provider", p.provider).put("amount", p.amount)
                    .put("data_cost", p.data_cost).put("ussd_service_code", p.ussd_service_code)
                    .put("enabled", p.enabled).put("auto_send", p.auto_send)
            }))
            // SIM routes WITHOUT the PIN.
            .put("sims", JSONArray(db.simRouteDao().getAll().map { s ->
                JSONObject().put("id", s.id).put("sim_no", s.sim_no).put("service", s.service)
                    .put("balance", s.balance).put("enabled", s.enabled)
            }))
    }

    // ---------------------------------------------------------------- payment collector (admin phone)

    fun collectorEnabled(ctx: Context) = prefs(ctx).getBoolean(KEY_COLLECTOR_ON, false)
    fun collectorKey(ctx: Context) = prefs(ctx).getString(KEY_COLLECTOR_KEY, "").orEmpty()

    fun saveCollector(ctx: Context, enabled: Boolean, url: String, key: String) {
        prefs(ctx).edit().putBoolean(KEY_COLLECTOR_ON, enabled).putString(KEY_COLLECTOR_KEY, key.trim())
            .apply { if (url.isNotBlank()) putString(KEY_URL, url.trim().trimEnd('/')) }.apply()
    }

    /** Queues a received-money SMS for the portal; sent now if possible, otherwise on the next sync. */
    suspend fun forwardPaymentSms(ctx: Context, from: String, body: String) {
        if (!collectorEnabled(ctx)) return
        val q = JSONArray(prefs(ctx).getString(KEY_COLLECTOR_QUEUE, "[]"))
        q.put(JSONObject().put("from", from).put("body", body).put("received_at", Instant.now().toString()))
        prefs(ctx).edit().putString(KEY_COLLECTOR_QUEUE, q.toString()).apply()
        flushCollectorQueue(ctx)
    }

    private suspend fun flushCollectorQueue(ctx: Context) = withContext(Dispatchers.IO) {
        if (!collectorEnabled(ctx) || serverUrl(ctx).isBlank()) return@withContext
        val q = JSONArray(prefs(ctx).getString(KEY_COLLECTOR_QUEUE, "[]"))
        if (q.length() == 0) return@withContext
        val left = JSONArray()
        for (i in 0 until q.length()) {
            val item = q.getJSONObject(i)
            val sent = runCatching {
                val (code, text) = post(serverUrl(ctx) + "/api/collector/sms", item, mapOf("X-Collector-Key" to collectorKey(ctx)))
                Log.i(TAG, "Collector SMS → $code $text")
                code in 200..299 || code == 401   // 401 = wrong key; drop rather than retry forever
            }.getOrDefault(false)
            if (!sent) left.put(item)
        }
        prefs(ctx).edit().putString(KEY_COLLECTOR_QUEUE, left.toString()).apply()
    }

    // ---------------------------------------------------------------- http

    private fun post(url: String, body: JSONObject, headers: Map<String, String>, readTimeoutMs: Int = 20_000): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        conn.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
        conn.disconnect()
        return code to text
    }
}
