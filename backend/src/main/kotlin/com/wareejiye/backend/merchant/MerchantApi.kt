package com.wareejiye.backend.merchant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

/**
 * Browserless client for the Telesom merchant portal (mymerchant.telesom.com), the backend copy of
 * the phone's MerchantApi / the worker's api-client.js. The portal is an AngularJS site whose own
 * code talks to a plain JSON API; we call the same endpoints directly — no browser.
 *
 * Session = a cookie the server sets (primed by the first GET) + a sessionId returned by login, both
 * sent on every later call. Login needs an OTP (Telesom SMS) submitted to /api/account/2auth; the
 * phone relays that code to us.
 *
 * Secrets rule: this never logs the password or the OTP. Callers must not either.
 */
class MerchantApi(baseUrl: String = "https://mymerchant.telesom.com") {
    private val baseUrl = baseUrl.trimEnd('/')
    // LinkedHashMap keeps a stable order; the cookie value is the live session binding.
    private val cookies = linkedMapOf<String, String>()
    var sessionId: String? = null; private set
    var merchantName: String = ""; private set
    var accountId: String? = null; private set

    companion object {
        const val USD = "840"
        const val SLSH = "706"
        private const val UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36"
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        /** A reply text that clearly means "retry" or is otherwise non-committal — the money MAY still
         *  have left the wallet. Telesom's "Fadlan isku day markale" ("please try again") is the case
         *  that caused real double payouts: it is NOT a guarantee that nothing moved. */
        private val AMBIGUOUS = Regex("isku day|mar ?kale|markale|try again|timeout|time out|unavailable|try later", RegexOption.IGNORE_CASE)
        /** Phrases that reject the request BEFORE any money is debited, so nothing left the wallet and a
         *  resend is safe: wrong PIN, not enough balance, bad/blocked receiver, amount out of limits. */
        private val DEFINITE_FAIL = listOf(
            "insufficient", "not enough", "kuma filna", "ma filna", "hadhaag", "balance",   // not enough funds
            "pin", "sir", "furaha", "password",                                             // wrong PIN / secret
            "invalid", "khalad", "not found", "lama helin", "wrong",                         // invalid input / receiver
            "limit", "xad", "maximum", "minimum", "ugu badnaan", "ugu yaraan", "too ",        // amount limits
            "block", "xanniban", "suspend", "jooji", "closed", "xiran"                        // blocked / closed account
        )

        /**
         * Classify a NON-2001 money-transfer reply. Returns true only when the reply is a DEFINITE
         * pre-debit rejection (nothing left the wallet → safe to resend). A generic "please try again",
         * an unknown code, or a blank reply returns false → the caller must treat it as UNKNOWN (money
         * MAY have left) and reconcile via the shilling report, NEVER resend.
         */
        fun isDefiniteFailure(code: String, text: String): Boolean {
            val t = text.lowercase().trim()
            if (t.isEmpty() || AMBIGUOUS.containsMatchIn(t)) return false
            return DEFINITE_FAIL.any { it in t }
        }
    }

    class ApiException(message: String, val rateLimited: Boolean = false, val sessionExpired: Boolean = false) : Exception(message)
    data class LoginResult(val ok: Boolean, val otpRequired: Boolean, val error: String? = null)

    /** Re-use a session persisted earlier (sessionId + cookies), so a restart needs no OTP. */
    fun useSession(sessionId: String?, cookies: Map<String, String>) {
        this.sessionId = sessionId?.takeIf { it.isNotBlank() }
        this.cookies.clear(); this.cookies.putAll(cookies)
    }

    fun cookieMap(): Map<String, String> = LinkedHashMap(cookies)

    // --- JSON helpers -----------------------------------------------------------------------
    private fun JsonObject.str(key: String): String = when (val e = this[key]) {
        is JsonPrimitive -> e.contentOrNull ?: ""
        null -> ""
        else -> e.toString()
    }
    private fun JsonObject.arr(key: String): JsonArray? = (this[key] as? JsonArray)
    private fun JsonElement.obj(): JsonObject? = this as? JsonObject

    private fun success(res: JsonObject): Boolean {
        val rc = res.str("resultCode")
        return rc == "2001" || res.str("replyMessage").trim().equals("success", true)
    }

    private fun check(res: JsonObject) {
        val msg = res.str("replyMessage")
        if (Regex("(?i)too many request").containsMatchIn(msg)) throw ApiException(msg, rateLimited = true)
        val rc = res.str("resultCode")
        if (rc == "4005" || Regex("(?i)session.*expire").containsMatchIn(msg)) {
            throw ApiException(msg.ifBlank { "session expired" }, sessionExpired = true)
        }
    }

    /** Username + password + currency code (USD/SLSH). otpRequired = a code must be submitted next. */
    fun login(username: String, password: String, currency: String = USD): LoginResult {
        // Prime the session cookie (the browser does a GET before login; without it 2auth failed).
        runCatching { request("GET", "/api/account/currencies", null) }
        val res = post("/api/account/login", buildJsonObject {
            put("type", "MERCHANT"); put("username", username); put("currency", currency); put("password", password)
        })
        sessionId = res.str("sessionId").ifBlank { null }
        if (sessionId == null) return LoginResult(false, false, res.str("replyMessage").ifBlank { "login failed" })
        val rc = res.str("resultCode")
        return when {
            rc == "1001" -> LoginResult(true, otpRequired = true)
            success(res) -> LoginResult(true, otpRequired = false)
            else -> LoginResult(false, false, res.str("replyMessage").ifBlank { "login failed" })
        }
    }

    fun submitOtp(code: String): LoginResult {
        val res = post("/api/account/2auth", buildJsonObject { put("code", code) })
        res.str("sessionId").ifBlank { null }?.let { sessionId = it }
        if (!success(res)) return LoginResult(false, false, res.str("replyMessage").ifBlank { "wrong or expired code" })
        merchantName = res.str("name").trim()
        val accounts = res.arr("accountInformation")
        val def = accounts?.mapNotNull { it.obj() }?.firstOrNull { it.str("isDefaultAccount").equals("true", true) }
        accountId = def?.str("accountId")?.ifBlank { null } ?: res.str("defaultAccount").ifBlank { accountId }
        return LoginResult(true, otpRequired = false)
    }

    /** Activity Report rows between two days ("YYYY-MM-DD", inclusive), each row a JsonObject with
     *  TRANSFERID, TRANSFERDATE, DESCRIPTION, OTHERPARTYACCOUNT, DEBIT, CREDIT, BALANCE. */
    fun activityReport(startDate: String, endDate: String): List<JsonObject> {
        val res = post("/api/report/activity", buildJsonObject { put("startDate", startDate); put("endDate", endDate) })
        check(res)
        return res.arr("activityReport")?.mapNotNull { it.obj() } ?: emptyList()
    }

    data class FindResult(val ok: Boolean, val name: String, val isInterNetwork: JsonElement?, val error: String? = null)

    /** Look up a payout recipient by mobile number: returns the NAME + the raw ISINTERNETWORKRECEIVER
     *  flag, which MUST be passed back to b2p verbatim (Telesom sends it as the text "0"/"1"). */
    fun findReceiver(mobileNo: String): FindResult {
        val res = post("/api/account/find", buildJsonObject { put("type", "internetwork"); put("mobileNo", mobileNo) })
        check(res)
        val info = res["ReceiverInfo"] as? JsonObject
        val name = info?.str("NAME")?.trim().orEmpty()
        if (name.isBlank()) return FindResult(false, "", null, res.str("replyMessage").ifBlank { "receiver not found" })
        return FindResult(true, name, info?.get("ISINTERNETWORKRECEIVER"))
    }

    /** A REPLY arrived. ok = money left (resultCode 2001). !ok does NOT by itself mean nothing moved:
     *  the caller must run [isDefiniteFailure] on (code,text) — only a definite pre-debit rejection is a
     *  safe FAILED; anything ambiguous ("try again", unknown code, blank) is UNKNOWN (money may have left). */
    data class TransferResult(val ok: Boolean, val code: String, val text: String)

    /**
     * Customer Fund Transfer (b2p). Returns a [TransferResult] when a reply arrives — resultCode 2001 =
     * sent; any other code = nothing left the wallet. THROWS on timeout / no reply, which is the UNKNOWN
     * case: the money MAY have left, so the caller must never auto-retry — reconcile via the report.
     * [isInterNetwork] is the value from [findReceiver], passed through unchanged.
     */
    fun transfer(receiverMobile: String, receiverName: String, pin: String, amountText: String,
                 description: String, isInterNetwork: JsonElement?): TransferResult {
        val res = post("/api/money/b2p", buildJsonObject {
            put("receiverMobile", receiverMobile); put("receiverName", receiverName); put("pin", pin)
            put("amount", amountText); put("description", description.ifBlank { "Transfer" })
            isInterNetwork?.let { put("isInterNetwork", it) }
        })
        val code = res.str("resultCode")
        val ok = code == "2001" || res.str("replyMessage").trim().equals("success", true)
        return TransferResult(ok, code, res.str("replyMessage").ifBlank { if (ok) "success" else "failed" })
    }

    /** Look up a payout MERCHANT by its id (the "To Merchant ID" field). Returns its name, or fails.
     *  The portal accepts identity types 10 and 18 only; anything else is "not a merchant". */
    fun findMerchant(merchantId: String): FindResult {
        val res = post("/api/account/partner", buildJsonObject { put("partnerId", merchantId) })
        check(res)
        val info = res["PartnerInfo"] as? JsonObject
        val idType = info?.str("IDENTITYTYPEID")?.toIntOrNull()
        val name = info?.str("NAME")?.trim().orEmpty()
        if (info == null || idType == null || idType !in intArrayOf(10, 18) || name.isBlank()) {
            return FindResult(false, "", null, if (info != null) "$merchantId is not a merchant" else res.str("replyMessage").ifBlank { "merchant not found" })
        }
        return FindResult(true, name, null)
    }

    /** Merchant Fund Transfer (b2b: wallet → another merchant). Same reply/timeout rules as [transfer]. */
    fun merchantTransfer(merchant: String, receiverName: String, pin: String, amountText: String, description: String): TransferResult {
        val res = post("/api/money/b2b", buildJsonObject {
            put("merchant", merchant); put("receiverName", receiverName); put("pin", pin)
            put("amount", amountText); put("description", description.ifBlank { "Transfer" })
        })
        val code = res.str("resultCode")
        val ok = code == "2001" || res.str("replyMessage").trim().equals("success", true)
        return TransferResult(ok, code, res.str("replyMessage").ifBlank { if (ok) "success" else "failed" })
    }

    /** Account balances: list of (currencySymbol, currentBalance, accountId). */
    fun balances(): List<Triple<String, String, String>> {
        val res = post("/api/account/balance", buildJsonObject {})
        check(res)
        val accounts = res.arr("accounts")?.mapNotNull { it.obj() } ?: listOf(res)
        return accounts.map { Triple(it.str("currencySymbol"), it.str("currentBalance"), it.str("accountId")) }
    }

    // --- internals ---------------------------------------------------------------------------

    private fun post(route: String, body: JsonObject): JsonObject {
        val payload = buildJsonObject {
            put("userNature", "MERCHANT")
            sessionId?.let { put("sessionId", it) }
            for ((k, v) in body) put(k, v)
        }
        return request("POST", route, payload.toString())
    }

    private fun cookieHeader() = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    private fun captureCookies(conn: HttpURLConnection) {
        val fields = conn.headerFields ?: return
        for ((k, v) in fields) {
            if (k == null || !k.equals("Set-Cookie", true)) continue
            for (c in v) {
                val pair = c.substringBefore(';')
                val eq = pair.indexOf('=')
                if (eq > 0) cookies[pair.substring(0, eq).trim()] = pair.substring(eq + 1).trim()
            }
        }
    }

    private fun request(method: String, route: String, payload: String?): JsonObject {
        val conn = (URL(baseUrl + route).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 25_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Referer", "$baseUrl/")
            // A fresh connection each time (the worker's rule): reusing a kept-open connection makes
            // Telesom's proxy answer login/2auth with an instant 504 and reject otherwise-valid codes.
            setRequestProperty("Connection", "close")
            if (cookies.isNotEmpty()) setRequestProperty("Cookie", cookieHeader())
            if (method == "POST") {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Origin", baseUrl)
            }
        }
        try {
            if (payload != null) conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            captureCookies(conn)
            val raw = (if (code in 200..399) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (raw.isBlank()) return JsonObject(emptyMap())
            return try {
                JSON.parseToJsonElement(raw).obj() ?: JsonObject(emptyMap())
            } catch (e: Exception) {
                if (code >= 500) throw ApiException("Telesom portal not responding (HTTP $code)")
                throw ApiException("non-JSON reply from $route (HTTP $code): ${raw.take(80)}")
            }
        } finally {
            conn.disconnect()
        }
    }
}
