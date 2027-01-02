package com.wareejiye.system.data.merchant

import android.content.Context
import com.wareejiye.system.data.BackendSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Phone-side client for the merchant session the BACKEND now holds (worker-style). The phone no
 * longer logs in to Telesom itself: it saves the credentials once, relays the OTP SMS, sends a
 * heartbeat, and reads status / the activity report from the server.
 *
 * Secrets rule: the password and OTP are sent to our own backend over the signed-in connection and
 * never logged here.
 */
object BackendMerchant {
    data class Balance(val symbol: String, val amount: String, val accountId: String)
    data class Status(
        val configured: Boolean, val state: String, val merchantName: String, val currency: String,
        val mode: String, val awaitingOtp: Boolean, val lastError: String?, val lastOkAtMs: Long, val balances: List<Balance>,
        val inState: String = "OFF", val inCurrency: String = "", val inSource: String = "SMS",
        val sendMode: String = "OFF")
    /** Result of a live merchant send. state: SENT | FAILED | UNKNOWN | DUP | NO_PIN | NO_RECEIVER | NOT_READY | BAD_INPUT. */
    data class SendResult(val state: String, val tix: String = "", val text: String = "")
    data class Row(
        val tix: String, val recipient: String, val counterparty: String,
        val debit: Double, val credit: Double, val at: String)

    private const val PREFS = "merchant_backend"
    /** Last OTP the phone relayed, kept only in memory for the on-screen field. Never logged/stored. */
    @Volatile var lastOtp: String? = null; private set

    /** Cached "merchant configured on the server" flag, so gating works without a network call. */
    fun isConfiguredCached(ctx: Context): Boolean = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("configured", false)
    private fun cacheConfigured(ctx: Context, v: Boolean) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("configured", v).apply()

    /** OFFLINE = the phone runs on SMS + USSD; ONLINE = it uses the server merchant loop. Derived
     *  from the money-in source (SMS = OFFLINE, MERCHANT/BOTH = ONLINE); kept cached for the badge. */
    fun modeCached(ctx: Context): String = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("mode", "OFFLINE") ?: "OFFLINE"
    private fun cacheMode(ctx: Context, v: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("mode", v).apply()

    /** The money-in source: SMS (offline), MERCHANT (report only) or BOTH. Default SMS (existing
     *  customers stay on the SMS + USSD path until an operator picks Verified or Full). */
    fun inSourceCached(ctx: Context): String = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("inSource", "SMS") ?: "SMS"
    private fun cacheInSource(ctx: Context, v: String) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prev = p.getString("inSource", "SMS") ?: "SMS"
        val e = p.edit().putString("inSource", v)
        // Back-fill guard: stamp the moment report-based money-in (Verified/Full) is switched on, so the
        // report reader can never reach BEHIND it and turn a whole day of past receipts into fresh payouts.
        // Cleared when the source returns to SMS, so a later re-enable stamps a new "online since".
        when {
            v == "SMS" -> e.putLong("onlineSince", 0L)
            prev == "SMS" || p.getLong("onlineSince", 0L) == 0L -> e.putLong("onlineSince", System.currentTimeMillis())
        }
        e.apply()
    }

    /** Epoch millis when report-based money-in was last switched on (0 in SMS mode). Report rows older
     *  than this are only used to verify existing orders, never to create a new paid one. */
    fun onlineSinceMs(ctx: Context): Long = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("onlineSince", 0L)

    /** IN-detection gate: merchant configured AND the source uses the report (MERCHANT or BOTH) — the
     *  phone reads the merchant report for incoming payments. */
    fun isOnline(ctx: Context): Boolean = isConfiguredCached(ctx) && inSourceCached(ctx) != "SMS"

    /** True when an incoming receive SMS should be turned into an order. False only in MERCHANT-only
     *  mode, where the report owns money-in (so the SMS must not create the order or claim its Tix). */
    fun smsCreatesOrders(ctx: Context): Boolean = inSourceCached(ctx) != "MERCHANT"

    /** Shilling payout channel, set in the portal: OFF (USSD) | DRYRUN (USSD + dry-run log) | LIVE. */
    fun sendModeCached(ctx: Context): String = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("sendMode", "OFF") ?: "OFF"
    private fun cacheSendMode(ctx: Context, v: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("sendMode", v).apply()

    /** Dry-run a real payout on the backend: it resolves the recipient and logs what it WOULD send.
     *  No money moves. [type] is "person" (b2p) or "merchant" (b2b). Returns the result state, or null. */
    suspend fun drySend(ctx: Context, orderId: String, recipient: String, amount: String, type: String): String? =
        post(ctx, "/api/app/merchant/drysend", JSONObject()
            .put("mobile", recipient).put("amount", amount).put("type", type).put("orderId", orderId))
            ?.optString("state")

    /** OUT gate: the shilling payout goes through the merchant API (b2p/b2b) instead of USSD. True only
     *  when the portal set the payout channel to LIVE; then the report (not the 222 SMS) owns the payout. */
    fun payoutViaMerchant(ctx: Context): Boolean = sendModeCached(ctx) == "LIVE"

    /** Ask the backend to make the LIVE payout for [orderId]. [pin] is the phone's AdminPin, used
     *  transiently by the backend (never stored/logged). Idempotent server-side; timeout = UNKNOWN. */
    suspend fun liveSend(ctx: Context, orderId: String, recipient: String, amount: String, type: String, pin: String): SendResult? {
        val o = post(ctx, "/api/app/merchant/send", JSONObject()
            .put("orderId", orderId).put("mobile", recipient).put("amount", amount).put("type", type).put("pin", pin)) ?: return null
        return SendResult(o.optString("state"), o.optString("tix"), o.optString("text"))
    }

    /** Flip the server between OFFLINE/ONLINE without re-entering credentials. */
    suspend fun setMode(ctx: Context, mode: String): Status? {
        cacheMode(ctx, if (mode == "OFFLINE") "OFFLINE" else "ONLINE")   // optimistic; status confirms
        return post(ctx, "/api/app/merchant/mode", JSONObject().put("mode", mode))?.let { cacheFrom(ctx, parseStatus(it)) }
    }

    // After a local mode change, a status poll can still briefly carry the server's OLD value. These hold the
    // phone's pending choice so the poll can't revert it (or reset the online-since watermark) before it lands.
    @Volatile private var pendingInSource: String? = null
    @Volatile private var pendingUntil = 0L

    /** Set the money-in source (SMS | MERCHANT | BOTH). The server derives online/offline from it. */
    suspend fun setInSource(ctx: Context, inSource: String): Status? {
        pendingInSource = inSource; pendingUntil = System.currentTimeMillis() + 8_000L
        cacheInSource(ctx, inSource); cacheMode(ctx, if (inSource == "SMS") "OFFLINE" else "ONLINE")   // optimistic
        return post(ctx, "/api/app/merchant/insource", JSONObject().put("inSource", inSource))?.let { cacheFrom(ctx, parseStatus(it)) }
    }

    /** Persist the non-secret flags a status carries, so gating works offline. Returns the status. */
    private fun cacheFrom(ctx: Context, s: Status): Status {
        cacheConfigured(ctx, s.configured)
        // Two-master guard: keep the phone's just-chosen mode until the server echoes it or the window passes,
        // so a stale poll neither flickers the mode back nor resets the watermark.
        val pend = pendingInSource
        val keepLocal = pend != null && System.currentTimeMillis() < pendingUntil && s.inSource != pend
        if (pend != null && (s.inSource == pend || System.currentTimeMillis() >= pendingUntil)) pendingInSource = null
        if (!keepLocal) { cacheMode(ctx, s.mode); cacheInSource(ctx, s.inSource) }
        cacheSendMode(ctx, s.sendMode); return s
    }

    /** The username is not a secret: cache it locally so the Online setting form can prefill it. */
    fun cachedUsername(ctx: Context): String = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("username", "").orEmpty()

    private fun base(ctx: Context) = BackendSync.serverUrl(ctx)

    /** Reconnect using the login already saved on the server — no username/password re-entry.
     *  The server re-signs in from its stored credentials; the phone just relays the new OTP. */
    suspend fun reconnect(ctx: Context): Status? =
        post(ctx, "/api/app/merchant/reconnect", JSONObject())?.let { cacheFrom(ctx, parseStatus(it)) }

    /** Save credentials to the server; it starts holding the session. Returns the status, or null offline. */
    suspend fun saveCreds(ctx: Context, username: String, password: String, currency: String, inSource: String = "SMS"): Status? {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("username", username).apply()
        return post(ctx, "/api/app/merchant/creds", JSONObject()
            .put("username", username).put("password", password).put("currency", currency).put("inSource", inSource))
            ?.let { cacheFrom(ctx, parseStatus(it)) }
    }

    /** Relay an OTP code the phone read from the Telesom SMS. Fire-and-forget. */
    suspend fun relayOtp(ctx: Context, code: String, smsAtMs: Long = 0L): Boolean {
        lastOtp = code
        return post(ctx, "/api/app/merchant/otp", JSONObject().put("code", code).put("smsAtMs", smsAtMs)) != null
    }

    /** Tell the server this phone is online (so it paces renewals and OTP correctly). */
    suspend fun heartbeat(ctx: Context, online: Boolean = true, smsAllowed: Boolean = true): Status? =
        post(ctx, "/api/app/merchant/heartbeat", JSONObject().put("online", online).put("smsAllowed", smsAllowed))
            ?.let { cacheFrom(ctx, parseStatus(it)) }

    suspend fun status(ctx: Context): Status? = get(ctx, "/api/app/merchant/status")?.let { cacheFrom(ctx, parseStatus(it)) }

    /** Activity report rows for [start]..[end] ("YYYY-MM-DD"). [currency] blank = the payout leg; 840 = dollar-in leg. */
    suspend fun report(ctx: Context, start: String, end: String, currency: String = ""): Pair<String, List<Row>>? {
        var q = "/api/app/merchant/report?start=" + enc(start) + "&end=" + enc(end)
        if (currency.isNotBlank()) q += "&currency=" + enc(currency)
        val o = get(ctx, q) ?: return null
        val arr = o.optJSONArray("rows") ?: JSONArray()
        val rows = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map {
            Row(it.optString("tix"), it.optString("recipient"), it.optString("counterparty"),
                it.optDouble("debit", 0.0), it.optDouble("credit", 0.0), it.optString("at"))
        }
        return o.optString("state", "OFF") to rows
    }

    // --- internals ------------------------------------------------------------------------------

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun parseStatus(o: JSONObject): Status {
        val arr = o.optJSONArray("balances") ?: JSONArray()
        val bals = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map {
            Balance(it.optString("symbol"), it.optString("amount"), it.optString("accountId"))
        }
        return Status(
            configured = o.optBoolean("configured", false),
            state = o.optString("state", "OFF"),
            merchantName = o.optString("merchantName", ""),
            currency = o.optString("currency", MerchantApi.SLSH),
            mode = o.optString("mode", "OFFLINE"),
            awaitingOtp = o.optBoolean("awaitingOtp", false),
            lastError = o.optString("lastError", "").ifBlank { null },
            lastOkAtMs = o.optLong("lastOkAtMs", 0L),
            balances = bals,
            inState = o.optString("inState", "OFF"),
            inCurrency = o.optString("inCurrency", ""),
            inSource = o.optString("inSource", "SMS"),
            sendMode = o.optString("sendMode", "OFF"))
    }

    private suspend fun get(ctx: Context, path: String): JSONObject? = withContext(Dispatchers.IO) {
        val token = BackendSync.token(ctx) ?: return@withContext null
        request(base(ctx) + path, "GET", null, token)
    }

    private suspend fun post(ctx: Context, path: String, body: JSONObject): JSONObject? = withContext(Dispatchers.IO) {
        val token = BackendSync.token(ctx) ?: return@withContext null
        request(base(ctx) + path, "POST", body.toString(), token)
    }

    private fun request(url: String, method: String, payload: String?, token: String): JSONObject? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000; readTimeout = 30_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $token")
            if (method == "POST") {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        return try {
            if (payload != null) conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val raw = (if (code in 200..399) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299 || raw.isBlank()) null else runCatching { JSONObject(raw) }.getOrNull()
        } catch (e: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
