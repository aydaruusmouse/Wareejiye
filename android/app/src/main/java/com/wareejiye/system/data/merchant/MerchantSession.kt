package com.wareejiye.system.data.merchant

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Keeps one logged-in Telesom merchant session alive in the background so the app can read the
 * Activity Report on its own: logs in with the stored [MerchantCreds], reads the OTP from this
 * phone's inbox and submits it, and logs in again when the session expires (resultCode 4005).
 *
 * It never logs or stores the password or the OTP. A failed login backs off for [BACKOFF_SECONDS]
 * so a wrong password or a rate-limit does not loop and spam OTP texts.
 *
 * Phase 1: SHILLING login only — the report then confirms the "out" and flags doubles/returns.
 */
object MerchantSession {
    private const val TAG = "WareejiyeMerchant"
    private const val BACKOFF_SECONDS = 180L        // after a failed login, wait before trying again
    private const val OTP_WAIT_MS = 30_000L         // how long to wait for the OTP SMS to arrive
    private const val OTP_POLL_MS = 2_000L

    private val mutex = Mutex()
    @Volatile private var api: MerchantApi? = null
    @Volatile private var nextTryAt: Instant = Instant.EPOCH

    /** For a status line: last outcome, last successful read, merchant name. Never a secret. */
    @Volatile var lastError: String? = null; private set
    @Volatile var lastOkAt: Instant? = null; private set
    @Volatile var merchantName: String = ""; private set

    /** Live session state for the UI badge. OFF = not connected / needs setup or internet;
     *  RENEWING = signing in or re-reading the OTP; ACTIVE = signed in and reading. */
    enum class State { OFF, RENEWING, ACTIVE }
    @Volatile var state: State = State.OFF; private set
    /** The most recent login code, kept only in memory for the on-screen field; never logged or stored. */
    @Volatile var lastOtp: String? = null; private set
    /** True while a login is waiting for a code — the live SMS receiver only feeds one then. */
    @Volatile var awaitingOtp: Boolean = false; private set
    @Volatile private var offeredOtp: String? = null

    /** When the current session became READY (for measuring how long it holds). 0 = none live. */
    @Volatile private var sessionStartedAt: Long = 0L
    /** When the last login attempt began (to time how long renewal takes). */
    @Volatile private var loginStartedAt: Long = 0L

    /** Feed a login code captured live from an incoming SMS (worker-style: instant, no polling wait). */
    fun offerOtp(code: String?) { if (!code.isNullOrBlank() && awaitingOtp) { offeredOtp = code; lastOtp = code } }

    data class Row(
        val tix: String,
        val recipient: String,      // last 9 digits of the other party's number
        val counterparty: String,   // name text, for display
        val debit: Double,          // > 0 = money left the merchant (a payout out)
        val credit: Double,         // > 0 = money came into the merchant
        val at: String              // ISO-8601, best effort from TRANSFERDATE
    )

    data class Balance(val symbol: String, val amount: String, val accountId: String)

    /** Force a fresh login next call (after the credentials change). */
    fun reset() { api = null; nextTryAt = Instant.EPOCH; lastError = null; lastOtp = null; state = State.OFF }

    /** Current account balances, logging in if needed; null when it cannot be read right now. */
    suspend fun balances(ctx: Context): List<Balance>? = mutex.withLock {
        val creds = MerchantCreds(ctx)
        if (!creds.isConfigured) { state = State.OFF; return null }
        if (Instant.now().isBefore(nextTryAt)) return null
        return try {
            val client = ensureLoggedIn(ctx, creds) ?: return null
            val res = withContext(Dispatchers.IO) { client.balance() }
            lastError = null; lastOkAt = Instant.now(); state = State.ACTIVE
            val accounts = res.optJSONArray("accounts") ?: org.json.JSONArray().put(res)
            (0 until accounts.length()).mapNotNull { accounts.optJSONObject(it) }.map {
                Balance(it.optString("currencySymbol"), it.optString("currentBalance"), it.optString("accountId"))
            }
        } catch (e: MerchantApi.ApiException) {
            if (e.sessionExpired) {
                if (sessionStartedAt > 0L) {
                    MerchantSessionLog.add(ctx, "EXPIRED (4005) — session held " +
                        MerchantSessionLog.held(sessionStartedAt, System.currentTimeMillis()))
                    sessionStartedAt = 0L
                }
                api = null
            }
            lastError = e.message; state = State.RENEWING; null
        } catch (e: Exception) { lastError = e.message; state = State.RENEWING; null }
    }

    /**
     * Shilling Activity Report rows for [startDate]..[endDate] ("YYYY-MM-DD"), logging in if needed.
     * Returns null when the report cannot be read right now (not configured, backing off, OTP not yet
     * in the inbox, offline, rate-limited) — the caller then changes nothing and tries again later.
     */
    suspend fun rows(ctx: Context, startDate: String, endDate: String): List<Row>? = mutex.withLock {
        val creds = MerchantCreds(ctx)
        if (!creds.isConfigured) { state = State.OFF; return null }
        if (Instant.now().isBefore(nextTryAt)) return null

        return try {
            val client = ensureLoggedIn(ctx, creds) ?: return null
            val raw = withContext(Dispatchers.IO) { client.activityReport(startDate, endDate) }
            lastError = null; lastOkAt = Instant.now(); state = State.ACTIVE
            parse(raw)
        } catch (e: MerchantApi.ApiException) {
            when {
                e.sessionExpired -> {
                    // Session gone — drop it and try one clean re-login on this same call.
                    if (sessionStartedAt > 0L) {
                        MerchantSessionLog.add(ctx, "EXPIRED (4005) — session held " +
                            MerchantSessionLog.held(sessionStartedAt, System.currentTimeMillis()))
                        sessionStartedAt = 0L
                    }
                    api = null; state = State.RENEWING
                    try {
                        val client = ensureLoggedIn(ctx, creds) ?: return null
                        val raw = withContext(Dispatchers.IO) { client.activityReport(startDate, endDate) }
                        lastError = null; lastOkAt = Instant.now(); state = State.ACTIVE
                        parse(raw)
                    } catch (e2: Exception) {
                        fail(ctx, "report after re-login: ${e2.message}"); null
                    }
                }
                e.rateLimited -> { lastError = "rate-limited"; state = State.RENEWING; null }   // no backoff: a read, not a login
                else -> { lastError = e.message; state = State.RENEWING; null }
            }
        } catch (e: Exception) {
            lastError = e.message; state = State.RENEWING; null   // offline / timeout: leave the session, retry later
        }
    }

    /** A valid logged-in client, or null if login is not possible right now (sets backoff on failure). */
    private suspend fun ensureLoggedIn(ctx: Context, creds: MerchantCreds): MerchantApi? {
        api?.let { if (it.sessionId != null) return it }

        state = State.RENEWING
        val client = MerchantApi(creds.baseUrl)
        val loginAt = System.currentTimeMillis()
        loginStartedAt = loginAt
        val curName = if (creds.currency == MerchantApi.USD) "DOLLAR" else "SHILLING"
        MerchantSessionLog.add(ctx, "LOGIN start (currency=$curName)")
        val r = withContext(Dispatchers.IO) { client.login(creds.username, creds.password, creds.currency) }
        if (!r.ok) { fail(ctx, "login failed"); return null }   // r.error may hold detail; not logged (could echo input)

        if (r.otpRequired) {
            val code = waitForOtp(ctx, loginAt) ?: run { fail(ctx, "no OTP SMS in time"); return null }
            MerchantSessionLog.add(ctx, "OTP received — submitting")   // code itself never written
            val a = withContext(Dispatchers.IO) { client.submitOtp(code) }
            if (!a.ok) { fail(ctx, "OTP rejected"); return null }
        }
        merchantName = client.merchantName
        api = client
        lastError = null
        sessionStartedAt = System.currentTimeMillis()
        val renewMs = sessionStartedAt - loginStartedAt
        MerchantSessionLog.add(ctx, "READY" + (if (merchantName.isNotBlank()) " ($merchantName)" else "") +
            " — login took ${MerchantSessionLog.held(loginStartedAt, sessionStartedAt)}" +
            (if (r.otpRequired) " (with OTP)" else " (no OTP)"))
        Log.i(TAG, "Merchant session ready" + (if (merchantName.isNotBlank()) " ($merchantName)" else "") + " in ${renewMs}ms")
        return client
    }

    private suspend fun waitForOtp(ctx: Context, loginAt: Long): String? {
        awaitingOtp = true; offeredOtp = null
        try {
            val deadline = System.currentTimeMillis() + OTP_WAIT_MS
            while (System.currentTimeMillis() < deadline) {
                offeredOtp?.let { return it }   // the live SMS receiver fed it — no wait
                // Also sweep the inbox, for a code that landed before the receiver was ready.
                val since = System.currentTimeMillis() - loginAt
                MerchantOtp.fromInbox(ctx, since)?.let { lastOtp = it; return it }
                delay(OTP_POLL_MS)
            }
            return null
        } finally { awaitingOtp = false }
    }

    private fun fail(ctx: Context, reason: String) {
        lastError = reason
        nextTryAt = Instant.now().plusSeconds(BACKOFF_SECONDS)
        api = null
        state = State.OFF
        sessionStartedAt = 0L
        MerchantSessionLog.add(ctx, "FAIL: $reason — backing off ${BACKOFF_SECONDS}s")
        Log.w(TAG, "Merchant session: $reason — backing off ${BACKOFF_SECONDS}s")
    }

    // --- parsing ---------------------------------------------------------------------------------

    // The report's TRANSFERDATE is Somali time (EAT) and not zero-padded, e.g. "2026/1/5 9:3:7".
    private val IN_FORMAT = DateTimeFormatter.ofPattern("yyyy/M/d H:m:s")
    private val PORTAL_ZONE: ZoneId = ZoneId.of("Africa/Mogadishu")

    private fun parse(raw: JSONArray): List<Row> {
        val out = ArrayList<Row>(raw.length())
        for (i in 0 until raw.length()) {
            val o = raw.optJSONObject(i) ?: continue
            val tix = o.optString("TRANSFERID").trim()
            if (tix.isBlank()) continue
            val party = o.optString("OTHERPARTYACCOUNT")
            val recipient = party.filter { it.isDigit() }.takeLast(9)
            val name = party.substringBefore('(').trim()
            out.add(Row(
                tix = tix,
                recipient = recipient,
                counterparty = name,
                debit = o.optString("DEBIT").replace(",", "").toDoubleOrNull() ?: 0.0,
                credit = o.optString("CREDIT").replace(",", "").toDoubleOrNull() ?: 0.0,
                at = parseDate(o.optString("TRANSFERDATE"))
            ))
        }
        return out
    }

    /** Report date (Somali/EAT time) → ISO-8601 instant; falls back to now on a bad value. */
    private fun parseDate(s: String): String = runCatching {
        LocalDateTime.parse(s.trim(), IN_FORMAT).atZone(PORTAL_ZONE).toInstant().toString()
    }.getOrElse { Instant.now().toString() }
}
