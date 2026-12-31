package com.wareejiye.system.data.merchant

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Browserless client for the Telesom merchant portal (mymerchant.telesom.com), ported from the
 * worker's api-client.js. The portal is an AngularJS site, but its own code talks to a plain JSON
 * API; we call the same endpoints directly — no browser.
 *
 * Session = a cookie the server sets (primed by the first GET) + a sessionId returned by login,
 * both sent on every later call. Login needs an OTP (Telesom SMS) submitted to /api/account/2auth.
 *
 * Secrets rule: this never logs the password or the OTP. The caller must not either.
 */
class MerchantApi(baseUrl: String = "https://mymerchant.telesom.com") {
    private val baseUrl = baseUrl.trimEnd('/')
    private val cookies = linkedMapOf<String, String>()
    var sessionId: String? = null; private set
    var merchantName: String = ""; private set
    var accountId: String? = null; private set

    /** PORTAL_CURRENCY → login currency code (worker sweeper.js): DOLLAR = 840, SHILLING = 706. */
    companion object {
        const val USD = "840"
        const val SLSH = "706"
        private const val UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36"
    }

    class ApiException(message: String, val rateLimited: Boolean = false, val sessionExpired: Boolean = false) : Exception(message)
    data class LoginResult(val ok: Boolean, val otpRequired: Boolean, val error: String? = null)

    private fun success(res: JSONObject): Boolean {
        val rc = res.opt("resultCode")?.toString()
        return rc == "2001" || res.optString("replyMessage").trim().equals("success", true)
    }

    private fun check(res: JSONObject) {
        val msg = res.optString("replyMessage")
        if (Regex("(?i)too many request").containsMatchIn(msg)) throw ApiException(msg, rateLimited = true)
        val rc = res.opt("resultCode")?.toString()
        if (rc == "4005" || Regex("(?i)session.*expire").containsMatchIn(msg)) {
            throw ApiException(msg.ifBlank { "session expired" }, sessionExpired = true)
        }
    }

    /** Username + password + currency code (USD/SLSH). otpRequired = a code must be submitted next. */
    fun login(username: String, password: String, currency: String = USD): LoginResult {
        // Prime the session cookie (the browser does a GET before login; without it 2auth failed).
        runCatching { request("GET", "/api/account/currencies", null) }
        val res = post("/api/account/login", JSONObject()
            .put("type", "MERCHANT").put("username", username).put("currency", currency).put("password", password))
        sessionId = res.optString("sessionId").ifBlank { null }
        if (sessionId == null) return LoginResult(false, false, res.optString("replyMessage").ifBlank { "login failed" })
        val rc = res.opt("resultCode")?.toString()
        return when {
            rc == "1001" -> LoginResult(true, otpRequired = true)
            success(res) -> LoginResult(true, otpRequired = false)
            else -> LoginResult(false, false, res.optString("replyMessage").ifBlank { "login failed" })
        }
    }

    fun submitOtp(code: String): LoginResult {
        val res = post("/api/account/2auth", JSONObject().put("code", code))
        res.optString("sessionId").ifBlank { null }?.let { sessionId = it }
        if (!success(res)) return LoginResult(false, false, res.optString("replyMessage").ifBlank { "wrong or expired code" })
        merchantName = res.optString("name").trim()
        val accounts = res.optJSONArray("accountInformation") ?: JSONArray()
        val def = (0 until accounts.length()).map { accounts.getJSONObject(it) }
            .firstOrNull { it.optBoolean("isDefaultAccount", false) }
        accountId = def?.optString("accountId")?.ifBlank { null } ?: res.optString("defaultAccount").ifBlank { accountId }
        return LoginResult(true, otpRequired = false)
    }

    /** Activity Report rows between two days ("YYYY-MM-DD", inclusive): TRANSFERID, TRANSFERDATE,
     *  DESCRIPTION, OTHERPARTYACCOUNT, DEBIT, CREDIT, BALANCE. */
    fun activityReport(startDate: String, endDate: String): JSONArray {
        val res = post("/api/report/activity", JSONObject().put("startDate", startDate).put("endDate", endDate))
        check(res)
        return res.optJSONArray("activityReport") ?: JSONArray()
    }

    /** The raw balance reply (accounts[].currentBalance / currencySymbol). */
    fun balance(): JSONObject {
        val res = post("/api/account/balance", JSONObject())
        check(res)
        return res
    }

    // --- internals ---------------------------------------------------------------------------

    private fun post(route: String, body: JSONObject): JSONObject {
        val payload = JSONObject().put("userNature", "MERCHANT")
        sessionId?.let { payload.put("sessionId", it) }
        val keys = body.keys()
        while (keys.hasNext()) { val k = keys.next(); payload.put(k, body.get(k)) }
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

    private fun request(method: String, route: String, payload: String?): JSONObject {
        val conn = (URL(baseUrl + route).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 25_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Referer", "$baseUrl/")
            setRequestProperty("Connection", "close")   // a fresh connection each time (worker's rule)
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
            if (raw.isBlank()) return JSONObject()
            return try {
                JSONObject(raw)
            } catch (e: Exception) {
                if (code >= 500) throw ApiException("Telesom portal not responding (HTTP $code)")
                throw ApiException("non-JSON reply from $route (HTTP $code): ${raw.take(80)}")
            }
        } finally {
            conn.disconnect()
        }
    }
}
