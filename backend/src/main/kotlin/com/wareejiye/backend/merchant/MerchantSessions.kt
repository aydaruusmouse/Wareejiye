package com.wareejiye.backend.merchant

import com.wareejiye.backend.Backups
import com.wareejiye.backend.Config
import com.wareejiye.backend.MerchantAccounts
import com.wareejiye.backend.MerchantSends
import org.jetbrains.exposed.sql.select
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.upsert
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

@Serializable data class MerchantCredsDto(
    val username: String, val password: String,
    val currency: String = MerchantApi.SLSH, val baseUrl: String = "https://mymerchant.telesom.com",
    val mode: String = "OFFLINE", val inSource: String = "SMS")
@Serializable data class MerchantModeDto(val mode: String)
@Serializable data class MerchantInSourceDto(val inSource: String)
@Serializable data class MerchantDrySendDto(val mobile: String, val amount: String, val type: String = "person", val orderId: String = "")
@Serializable data class MerchantSendResultDto(val state: String, val name: String = "", val text: String = "", val amount: String = "", val tix: String = "")
@Serializable data class MerchantOtpDto(val code: String, val smsAtMs: Long = 0L)
@Serializable data class MerchantHeartbeatDto(val online: Boolean = true, val smsAllowed: Boolean = true)
@Serializable data class MerchantBalanceDto(val symbol: String, val amount: String, val accountId: String)
@Serializable data class MerchantStatusDto(
    val configured: Boolean, val state: String, val merchantName: String, val currency: String,
    val mode: String, val awaitingOtp: Boolean, val lastError: String?, val lastOkAtMs: Long,
    val balances: List<MerchantBalanceDto>, val inState: String = "OFF", val inCurrency: String = "",
    val inSource: String = "SMS", val sendMode: String = "OFF", val offlineKeep: String = "GRACE")
@Serializable data class MerchantSendModeDto(val sendMode: String)
@Serializable data class MerchantOfflineKeepDto(val offlineKeep: String)
@Serializable data class MerchantLiveSendDto(val orderId: String, val mobile: String, val amount: String, val type: String = "person", val pin: String = "")
@Serializable data class MerchantRowDto(
    val tix: String, val recipient: String, val counterparty: String,
    val debit: Double, val credit: Double, val at: String)
@Serializable data class MerchantReportDto(val state: String, val rows: List<MerchantRowDto>)

/**
 * Holds one live Telesom portal session per business on the backend (worker-style), so the phone
 * never logs in itself: it relays the OTP and reads status/report here. A single background tick
 * keeps every session warm with a balance read every few seconds, tolerates a spurious "session
 * expired" (retries the same session before treating it as a real logout), and re-logs-in on a
 * schedule (2/5/10/15/30 min) paced by whether the phone is online — ignoring the burst of stale
 * OTP codes a phone dumps when it reconnects. Credentials and the session are stored encrypted; the
 * OTP is never stored.
 */
object MerchantSessions {
    private const val TICK_MS = 1_000L
    private const val POLL_MS = 4_000L                 // keep-alive balance read cadence (3–5s)
    private const val EXPIRED_CONFIRM = 3              // spurious-4005 tolerance
    private const val EXPIRED_RETRY_MS = 10_000L
    private const val LOGIN_TTL_MS = 3 * 60_000L       // a login waits this long for its OTP
    private const val RATE_LIMIT_BACKOFF_MS = 3 * 60_000L
    private const val AUTO_LOGIN_GAP_MS = 2 * 60_000L
    private val AUTO_LOGIN_ONLINE_GAPS_MS = longArrayOf(2, 5, 10, 15).map { it * 60_000L }
    private const val AUTO_LOGIN_OFFLINE_GAP_MS = 30 * 60_000L
    /** How long a GRACE session stays warm after switching to SMS, so a quick switch back needs no new OTP. */
    private const val OFFLINE_GRACE_MS = 30 * 60_000L
    private fun normKeep(v: String) = v.uppercase().let { if (it in setOf("GRACE", "KEEP", "DROP")) it else "GRACE" }
    /** Should an OFFLINE session stay logged in right now? KEEP always; GRACE within the window; DROP never. */
    private fun keepWarmWhileOffline(s: Session, now: Long) = when (s.offlineKeep) {
        "KEEP" -> true
        "DROP" -> false
        else -> s.offlineSince > 0L && now - s.offlineSince < OFFLINE_GRACE_MS   // GRACE
    }
    private const val AUTO_LOGIN_FAIL_MAX_GAP_MS = 30 * 60_000L
    private const val CODE_BURST_QUIET_MS = 30_000L
    private const val REPORT_CACHE_MS = 5_000L         // ~balance cadence: fresh for a ~3s phone sweep
    private const val REPORT_WARM_MS = 3_000L          // pre-warm "yesterday..today" into cache this often (ACTIVE)
    private const val ONLINE_WINDOW_MS = 90_000L       // a heartbeat newer than this means "online"

    private val sessions = ConcurrentHashMap<String, Session>()   // primary leg: the payout currency (SLSH)
    private val inLegs = ConcurrentHashMap<String, Session>()     // dollar-in leg: reads incoming CREDIT rows
    private var exec: ScheduledExecutorService? = null
    private lateinit var keyBytes: ByteArray

    /** The "money-in" currency is the opposite of the payout currency: a SLSH-payout business takes dollars. */
    private fun inCurrencyFor(primary: String) = if (primary == MerchantApi.USD) MerchantApi.SLSH else MerchantApi.USD

    private class Session(val businessId: String, val isInLeg: Boolean = false) {
        val lock = Any()
        @Volatile var configured = false
        @Volatile var mode = "OFFLINE"   // default SMS mode: no Telesom session; the phone runs on SMS + USSD
        @Volatile var inSource = "SMS"   // SMS | MERCHANT | BOTH — money-in source (drives mode); default SMS
        @Volatile var sendMode = "OFF"   // OFF | DRYRUN | LIVE — shilling payout channel
        @Volatile var offlineKeep = "GRACE"  // GRACE | KEEP | DROP — what happens to the session when offline (SMS)
        @Volatile var offlineSince = 0L      // when this session last went OFFLINE (for the GRACE window)
        var username = ""; var password = ""; var currency = MerchantApi.SLSH
        var baseUrl = "https://mymerchant.telesom.com"
        var api: MerchantApi? = null
        @Volatile var state = "OFF"      // OFF | NEEDS_LOGIN | RENEWING | NEEDS_OTP | ACTIVE
        @Volatile var lastError: String? = null
        @Volatile var lastOkAt = 0L
        @Volatile var merchantName = ""
        @Volatile var balances: List<MerchantBalanceDto> = emptyList()
        @Volatile var awaitingOtp = false
        var offeredOtp: String? = null
        var nextPollAt = 0L
        var nextReportWarmAt = 0L
        var nextTryAt = 0L
        var expiredStreak = 0
        var expiredRetryAt = 0L
        var goodSessionId: String? = null
        var goodCookies: Map<String, String> = emptyMap()
        var loginStartedAt = 0L
        var loginFailStreak = 0
        var onlineMisses = 0
        var nextLoginAt = 0L
        var quietUntil = 0L
        var lastSeenAt = 0L
        var wasOnline = false
        var smsAllowed = true
        val reportCache = HashMap<String, Pair<Long, List<MerchantRowDto>>>()
        // For the durable log: when the live session became ACTIVE, and running counts.
        var sessionStartedAt = 0L
        var loginCount = 0
        var expiredCount = 0
    }

    fun start(cfg: Config) {
        // Telesom's proxy rejects login/2auth sent on a reused socket (504, or "try again" on a right
        // code). The worker opened a fresh connection each time; on the JVM we disable HTTP keep-alive
        // so every request is its own connection. This process only makes outbound calls to Telesom.
        System.setProperty("http.keepAlive", "false")
        keyBytes = Base64.getUrlDecoder().decode(cfg.backupKey)
        loadAll()
        exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "merchant-sessions").apply { isDaemon = true } }
        exec!!.scheduleAtFixedRate({ tickAll() }, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS)
    }

    private fun loadAll() {
        transaction {
            MerchantAccounts.selectAll().forEach { row ->
                val bid = row[MerchantAccounts.businessId]
                val s = Session(bid)
                s.configured = true
                runCatching {
                    s.username = dec(row[MerchantAccounts.encUsername])
                    s.password = dec(row[MerchantAccounts.encPassword])
                }.onFailure { s.configured = false }   // key changed / unreadable → needs re-entry
                s.currency = row[MerchantAccounts.currency]
                s.baseUrl = row[MerchantAccounts.baseUrl]
                s.merchantName = row[MerchantAccounts.merchantName]
                s.mode = row[MerchantAccounts.mode]
                s.inSource = row[MerchantAccounts.inSource]
                s.sendMode = row[MerchantAccounts.sendMode]
                s.offlineKeep = normKeep(row[MerchantAccounts.offlineKeep])
                if (s.mode != "ONLINE") s.offlineSince = System.currentTimeMillis()
                if (!s.configured) return@forEach
                // Restore each leg's live session so a backend restart needs no OTP — only for ONLINE.
                if (s.mode == "ONLINE") restoreLiveSession(s, row[MerchantAccounts.encSession])
                sessions[bid] = s
                if (s.mode == "ONLINE") {
                    val leg = Session(bid, isInLeg = true).apply {
                        configured = true; mode = "ONLINE"; username = s.username; password = s.password
                        currency = inCurrencyFor(s.currency); baseUrl = s.baseUrl; merchantName = s.merchantName
                    }
                    restoreLiveSession(leg, row[MerchantAccounts.encSessionIn])
                    inLegs[bid] = leg
                }
            }
        }
    }

    /** Re-attach a persisted (sessionId + cookies) blob to [s], leaving it in RENEWING to re-verify. */
    private fun restoreLiveSession(s: Session, enc: String?) {
        enc ?: return
        runCatching {
            val obj = Json.parseToJsonElement(dec(enc)).jsonObject
            s.goodSessionId = (obj["sessionId"] as? JsonPrimitive)?.contentOrNull
            val ck = (obj["cookies"] as? JsonObject)?.mapValues { (it.value as JsonPrimitive).content } ?: emptyMap()
            s.goodCookies = ck
            if (s.goodSessionId != null) {
                val c = MerchantApi(s.baseUrl); c.useSession(s.goodSessionId, s.goodCookies)
                s.api = c; s.state = "RENEWING"
            }
        }
    }

    /** Create or refresh the dollar-in leg to mirror the primary's credentials; drop it when OFFLINE. */
    private fun syncInLeg(p: Session) {
        // Keep the dollar-in leg whenever the primary is live OR kept warm (KEEP / GRACE), so a switch back
        // to Verified/Full needs no fresh OTP on this leg either. A GRACE window that ends drops it (via tick).
        val warm = p.mode == "ONLINE" || keepWarmWhileOffline(p, System.currentTimeMillis())
        if (!p.configured || !warm) { dropInLeg(p.businessId); return }
        val leg = inLegs.getOrPut(p.businessId) { Session(p.businessId, isInLeg = true) }
        synchronized(leg.lock) {
            leg.configured = true; leg.mode = "ONLINE"
            leg.username = p.username; leg.password = p.password
            leg.currency = inCurrencyFor(p.currency); leg.baseUrl = p.baseUrl
            if (leg.merchantName.isBlank()) leg.merchantName = p.merchantName
            if (leg.api == null && !leg.awaitingOtp) { leg.state = "RENEWING"; leg.nextLoginAt = 0L; leg.lastError = null }
        }
    }

    private fun dropInLeg(businessId: String) {
        val leg = inLegs.remove(businessId) ?: return
        synchronized(leg.lock) {
            leg.api = null; leg.goodSessionId = null; leg.goodCookies = emptyMap()
            leg.awaitingOtp = false; leg.offeredOtp = null; leg.state = "OFF"; leg.configured = false
            leg.balances = emptyList(); leg.reportCache.clear(); leg.sessionStartedAt = 0L
        }
        runCatching { transaction { MerchantAccounts.update({ MerchantAccounts.businessId eq businessId }) { it[encSessionIn] = null } } }
    }

    // --- phone-facing operations ----------------------------------------------------------------

    fun setCreds(businessId: String, dto: MerchantCredsDto) {
        val s = sessions.getOrPut(businessId) { Session(businessId) }
        synchronized(s.lock) {
            s.username = dto.username.trim(); s.password = dto.password
            s.currency = dto.currency.ifBlank { MerchantApi.SLSH }
            s.baseUrl = dto.baseUrl.ifBlank { "https://mymerchant.telesom.com" }
            s.inSource = normSrc(dto.inSource)
            s.mode = if (s.inSource == "SMS") "OFFLINE" else "ONLINE"
            s.configured = s.username.isNotBlank() && s.password.isNotBlank()
            s.api = null; s.goodSessionId = null; s.goodCookies = emptyMap()
            s.awaitingOtp = false; s.offeredOtp = null
            s.state = if (s.configured && s.mode == "ONLINE") "RENEWING" else "OFF"
            s.nextLoginAt = 0L; s.nextTryAt = 0L; s.expiredStreak = 0; s.loginFailStreak = 0; s.onlineMisses = 0
            s.lastError = null; s.reportCache.clear()
        }
        transaction {
            MerchantAccounts.upsert {
                it[MerchantAccounts.businessId] = businessId
                it[encUsername] = enc(s.username)
                it[encPassword] = enc(s.password)
                it[currency] = s.currency
                it[baseUrl] = s.baseUrl
                it[mode] = s.mode
                it[inSource] = s.inSource
                it[sendMode] = s.sendMode
                it[encSession] = null
                it[encSessionIn] = null
                it[merchantName] = s.merchantName
                it[updatedAt] = Instant.now().toString()
            }
        }
        syncInLeg(s)   // start (or drop) the dollar-in leg to match the new credentials/mode
    }

    private fun normSrc(x: String) = when (x) { "SMS", "MERCHANT", "BOTH" -> x; else -> "SMS" }

    /** In-memory effect of switching a session to [m]: OFFLINE tears the live session down (so no OTP
     *  is burned while off); ONLINE starts renewing again if credentials are present. The caller holds
     *  s.lock, and persists mode + runs syncInLeg afterwards. */
    private fun applyMode(s: Session, m: String) {
        if (m == "OFFLINE") {
            s.offlineSince = System.currentTimeMillis()
            if (keepWarmWhileOffline(s, s.offlineSince)) {
                // KEEP / GRACE: leave the live session warm so a switch back to Verified/Full needs no new
                // OTP. tick() keeps renewing it, and releases it when a GRACE window ends. Nothing moves:
                // money-in/out is gated on the phone (inSource = SMS); the session only reads balances/report.
                MerchantSessionLog.add(s.businessId, "MODE → OFFLINE — session kept warm (${s.offlineKeep})")
                s.lastError = null
            } else {
                teardownOffline(s)
            }
        } else {
            MerchantSessionLog.add(s.businessId, "MODE → ONLINE")
            s.state = if (s.configured) "RENEWING" else "OFF"
            s.nextLoginAt = 0L; s.nextTryAt = 0L; s.expiredStreak = 0; s.loginFailStreak = 0; s.onlineMisses = 0
            s.lastError = null
        }
    }

    /** Release the live session when offline (DROP, or a GRACE window that has ended). */
    private fun teardownOffline(s: Session) {
        MerchantSessionLog.add(s.businessId, "MODE → OFFLINE — session held " +
            MerchantSessionLog.held(s.sessionStartedAt, System.currentTimeMillis()))
        s.api = null; s.goodSessionId = null; s.goodCookies = emptyMap()
        s.awaitingOtp = false; s.offeredOtp = null; s.state = "OFF"
        s.balances = emptyList(); s.reportCache.clear(); s.lastError = null; s.sessionStartedAt = 0L
        clearPersistedSession(s)
    }

    /** Flip OFFLINE/ONLINE without re-entering credentials. OFFLINE tears the live session down
     *  (so no OTP is burned while off); ONLINE starts renewing again if credentials are present. */
    fun setMode(businessId: String, mode: String) {
        val m = if (mode == "OFFLINE") "OFFLINE" else "ONLINE"
        val s = sessions[businessId] ?: run {
            // No account yet: remember the choice so a later setCreds keeps it (rare path).
            transaction { MerchantAccounts.update({ MerchantAccounts.businessId eq businessId }) { it[MerchantAccounts.mode] = m } }
            return
        }
        synchronized(s.lock) {
            if (s.mode == m) return
            s.mode = m
            applyMode(s, m)
        }
        transaction { MerchantAccounts.update({ MerchantAccounts.businessId eq businessId }) { it[MerchantAccounts.mode] = m } }
        syncInLeg(s)   // ONLINE → start the dollar-in leg; OFFLINE → drop it
    }

    /** Set the money-in source — the single control the app/portal show. SMS = offline (no Telesom
     *  session); MERCHANT = online, but the phone must NOT turn an incoming receive SMS into an order
     *  (the report owns it); BOTH = online, both detect (deduped by the Telesom Tix). Mode is derived. */
    fun setInSource(businessId: String, inSource: String) {
        val src = normSrc(inSource)
        val m = if (src == "SMS") "OFFLINE" else "ONLINE"
        val s = sessions[businessId] ?: run {
            transaction { MerchantAccounts.update({ MerchantAccounts.businessId eq businessId }) {
                it[MerchantAccounts.inSource] = src; it[MerchantAccounts.mode] = m } }
            return
        }
        synchronized(s.lock) {
            s.inSource = src
            if (s.mode != m) { s.mode = m; applyMode(s, m) }
        }
        transaction { MerchantAccounts.update({ MerchantAccounts.businessId eq businessId }) {
            it[MerchantAccounts.inSource] = src; it[MerchantAccounts.mode] = m } }
        syncInLeg(s)
    }

    /**
     * One admin "operating mode" per business, which sets the money-in source and payout channel together:
     *   FULL     = report-only money-in (MERCHANT) + merchant-API payout (LIVE).
     *   VERIFIED = SMS detects + report confirms money-in (BOTH) + USSD payout (OFF).
     *   SMS      = SMS only, USSD, no verification (SMS + OFF).
     */
    fun setOpMode(businessId: String, mode: String) {
        when (mode.uppercase()) {
            "FULL" -> { setInSource(businessId, "MERCHANT"); setSendMode(businessId, "LIVE") }
            "SMS" -> { setSendMode(businessId, "OFF"); setInSource(businessId, "SMS") }
            else -> { setInSource(businessId, "BOTH"); setSendMode(businessId, "OFF") }   // VERIFIED
        }
    }

    /** Set the shilling payout channel: OFF (USSD) | DRYRUN (USSD + dry-run log) | LIVE (merchant API). */
    fun setSendMode(businessId: String, mode: String) {
        val m = when (mode) { "DRYRUN", "LIVE" -> mode; else -> "OFF" }
        val s = sessions[businessId]
        if (s != null) s.sendMode = m
        transaction { MerchantAccounts.update({ MerchantAccounts.businessId eq businessId }) { it[sendMode] = m } }
        MerchantSessionLog.add(businessId, "SEND MODE → $m")
    }

    /** A code the phone relayed from the Telesom SMS. Kept only in memory, never stored or logged. */
    fun offerOtp(businessId: String, dto: MerchantOtpDto) {
        val code = dto.code.trim()
        if (!code.matches(Regex("\\d{4,8}"))) return
        // At most one leg of a business is ever awaiting a code (logins are serialized); feed that one.
        val s = listOfNotNull(sessions[businessId], inLegs[businessId]).firstOrNull { it.awaitingOtp } ?: return
        synchronized(s.lock) {
            if (!s.awaitingOtp) return
            // Ignore a code whose SMS clearly predates this login — a stale code from an earlier
            // attempt's burst (2 min of slack for phone/server clock skew). 0 = time unknown, accept.
            if (dto.smsAtMs > 0L && dto.smsAtMs < s.loginStartedAt - 120_000L) return
            s.offeredOtp = code
        }
    }

    fun heartbeat(businessId: String, dto: MerchantHeartbeatDto): MerchantStatusDto {
        val s = sessions[businessId]
        if (s != null) synchronized(s.lock) {
            val now = System.currentTimeMillis()
            if (dto.online && !s.wasOnline) s.quietUntil = now + CODE_BURST_QUIET_MS   // burst of old SMS incoming
            s.wasOnline = dto.online; s.smsAllowed = dto.smsAllowed; s.lastSeenAt = now
            // A phone that just came online shortens an offline wait: try again now.
            if (dto.online && s.api == null && s.configured && s.nextLoginAt > now + AUTO_LOGIN_GAP_MS) s.nextLoginAt = now + CODE_BURST_QUIET_MS
        }
        return status(businessId)
    }

    fun status(businessId: String): MerchantStatusDto {
        val s = sessions[businessId]
            ?: return MerchantStatusDto(false, "OFF", "", MerchantApi.SLSH, "OFFLINE", false, null, 0L, emptyList(), inSource = "SMS")
        val inLeg = inLegs[businessId]
        return MerchantStatusDto(
            configured = s.configured, state = s.state, merchantName = s.merchantName, currency = s.currency,
            mode = s.mode, awaitingOtp = s.awaitingOtp, lastError = s.lastError, lastOkAtMs = s.lastOkAt, balances = s.balances,
            inState = inLeg?.state ?: "OFF", inCurrency = inLeg?.currency ?: "", inSource = s.inSource,
            sendMode = s.sendMode, offlineKeep = s.offlineKeep)
    }

    /** Reconnect using the saved login (no credential re-entry). If the business is online (Verified/Full)
     *  but the session dropped (e.g. a test logout), force a fresh login from the stored username/password;
     *  it yields a new OTP the phone relays. A warm session (api present) simply resumes with no code. */
    fun reconnect(businessId: String): MerchantStatusDto {
        val s = sessions[businessId] ?: return status(businessId)
        synchronized(s.lock) {
            if (s.configured && s.mode == "ONLINE") {
                s.state = "RENEWING"; s.nextLoginAt = 0L; s.nextTryAt = 0L
                s.expiredStreak = 0; s.loginFailStreak = 0; s.onlineMisses = 0; s.lastError = null
            }
        }
        inLegs[businessId]?.let { leg -> synchronized(leg.lock) {
            if (leg.configured && leg.mode == "ONLINE") { leg.state = "RENEWING"; leg.nextLoginAt = 0L; leg.nextTryAt = 0L; leg.lastError = null }
        } }
        MerchantSessionLog.add(businessId, "RECONNECT (saved login) — signing in again")
        return status(businessId)
    }

    /** What happens to the live session when the business is on SMS: GRACE | KEEP | DROP. */
    fun setOfflineKeep(businessId: String, value: String) {
        val v = normKeep(value)
        val s = sessions[businessId]
        if (s != null) synchronized(s.lock) {
            val was = s.offlineKeep; s.offlineKeep = v
            // If we just switched an offline session from DROP to warm, start its grace/keep window now.
            if (s.mode != "ONLINE" && was == "DROP" && v != "DROP") { s.offlineSince = System.currentTimeMillis(); syncInLeg(s) }
        }
        transaction { MerchantAccounts.update({ MerchantAccounts.businessId eq businessId }) { it[offlineKeep] = v } }
    }

    /** Activity report rows for [startDate]..[endDate] ("YYYY-MM-DD") from the live session (cached briefly). */
    fun report(businessId: String, currency: String, startDate: String, endDate: String): MerchantReportDto {
        val primary = sessions[businessId] ?: return MerchantReportDto("OFF", emptyList())
        // Blank or the payout currency → the primary leg; the money-in currency → the dollar-in leg.
        val s = if (currency.isBlank() || currency == primary.currency) primary
            else inLegs[businessId] ?: return MerchantReportDto("OFF", emptyList())
        synchronized(s.lock) {
            val now = System.currentTimeMillis()
            val key = "$startDate|$endDate"
            s.reportCache[key]?.let { if (now - it.first < REPORT_CACHE_MS) return MerchantReportDto("ACTIVE", it.second) }
            val api = s.api
            if (api == null || s.state == "NEEDS_OTP") return MerchantReportDto(s.state, s.reportCache[key]?.second ?: emptyList())
            return try {
                val rows = api.activityReport(startDate, endDate).map { parseRow(it) }
                s.reportCache[key] = now to rows
                s.lastOkAt = now; s.state = "ACTIVE"; s.lastError = null; s.expiredStreak = 0
                MerchantReportDto("ACTIVE", rows)
            } catch (e: MerchantApi.ApiException) {
                handleReadError(s, e, now)
                MerchantReportDto(s.state, s.reportCache[key]?.second ?: emptyList())
            } catch (e: Exception) {
                s.lastError = e.message; MerchantReportDto(s.state, s.reportCache[key]?.second ?: emptyList())
            }
        }
    }

    /**
     * Dry-run a shilling payout (Stage 3, Phase 3a): resolve the recipient on the live payout (shilling)
     * session and log what it WOULD send. No b2p is called, so NO money moves — this only verifies the
     * send path (find-receiver, the resolved name, the inter-network flag, amount formatting).
     */
    /** The portal's "To Subscription ID" is the LOCAL format: 0 + the 9-digit number. Normalize any
     *  input (252636265990, 636265990, 0636265990) to that, as the real b2p form expects. */
    fun localMobile(raw: String): String? {
        val d = raw.filter { it.isDigit() }
        val nine = d.takeLast(9)
        return if (nine.length == 9) "0$nine" else null
    }

    fun dryRunSend(businessId: String, mobile: String, amountText: String, type: String = "person", orderId: String = ""): MerchantSendResultDto {
        val s = sessions[businessId] ?: return MerchantSendResultDto("NOT_READY", text = "no session")
        val merchant = type == "merchant"
        // Person (b2p): local 0+9-digit mobile. Merchant (b2b): the merchant id as entered (digits only).
        val target = if (merchant) mobile.filter { it.isDigit() }.ifBlank { null } else localMobile(mobile)
        target ?: return MerchantSendResultDto("BAD_INPUT", text = if (merchant) "need a merchant id" else "need a 9-digit number")
        val amt = amountText.replace(",", "").trim()
        if (amt.toDoubleOrNull() == null || amt.toDouble() <= 0.0) return MerchantSendResultDto("BAD_INPUT", text = "bad amount")
        synchronized(s.lock) {
            val api = s.api
            if (api == null || s.state != "ACTIVE") return MerchantSendResultDto("NOT_READY", text = "payout session is ${s.state}")
            val f = runCatching { if (merchant) api.findMerchant(target) else api.findReceiver(target) }.getOrElse {
                return MerchantSendResultDto("NO_RECEIVER", text = it.message ?: "find failed")
            }
            if (!f.ok) return MerchantSendResultDto("NO_RECEIVER", text = f.error ?: "receiver not found")
            val how = if (merchant) "merchant $target (b2b)" else "$target (b2p)"
            val tag = if (orderId.isNotBlank()) " [order ${orderId.take(8)}]" else ""
            MerchantSessionLog.add(businessId, "DRY-RUN would send SLSH $amt to $how — ${f.name}${if (!merchant) " inter=${f.isInterNetwork}" else ""} — no money moved$tag")
            return MerchantSendResultDto("WOULD_SEND", name = f.name, text = "No money moved (dry run)", amount = amt)
        }
    }

    private fun sendState(orderId: String): String? =
        transaction { MerchantSends.select { MerchantSends.orderId eq orderId }.firstOrNull()?.get(MerchantSends.state) }

    private fun recordSend(businessId: String, orderId: String, state: String, tix: String = "") {
        transaction {
            MerchantSends.upsert {
                it[MerchantSends.orderId] = orderId; it[MerchantSends.businessId] = businessId
                it[MerchantSends.state] = state; if (tix.isNotBlank()) it[MerchantSends.tix] = tix
                it[at] = Instant.now().toString()
            }
        }
    }

    private val TIX_RX = Regex("""Tix[:\s]*?(\d{4,})""", RegexOption.IGNORE_CASE)

    /**
     * LIVE shilling payout via the merchant API (b2p person / b2b merchant). Money-critical guards:
     *   • **Idempotent per order** — a SENDING/SENT/UNKNOWN record for [orderId] is never sent again (DUP).
     *     Checked again under the session lock, so two simultaneous requests cannot both pay.
     *   • **Only when sendMode is LIVE** — enforced here, whatever the phone's cached mode says.
     *   • **SENDING is written BEFORE the call**, so a crash mid-send cannot become a resend.
     *   • **Timeout / no reply → UNKNOWN**: the money may have left, so it is NEVER resent — the shilling
     *     report reconciles it. A reply with resultCode 2001 = SENT; any other code = FAILED (nothing left).
     */
    fun send(businessId: String, orderId: String, mobile: String, amountText: String, type: String, pin: String): MerchantSendResultDto {
        // Idempotency first: never touch an order that was already attempted (unless it cleanly FAILED).
        sendState(orderId)?.let { st -> if (st != "FAILED") return MerchantSendResultDto("DUP", text = "already $st") }
        val s = sessions[businessId] ?: return MerchantSendResultDto("NOT_READY", text = "no session")
        // The PIN is the phone's AdminPin, sent per request over the signed connection. Never stored or logged.
        if (pin.filter { it.isDigit() }.isBlank()) return MerchantSendResultDto("NO_PIN", text = "no AdminPin set on the phone")
        val merchant = type == "merchant"
        val target = if (merchant) mobile.filter { it.isDigit() }.ifBlank { null } else localMobile(mobile)
        target ?: return MerchantSendResultDto("BAD_INPUT", text = if (merchant) "need a merchant id" else "need a 9-digit number")
        val amt = amountText.replace(",", "").trim()
        if (amt.toDoubleOrNull() == null || amt.toDouble() <= 0.0) return MerchantSendResultDto("BAD_INPUT", text = "bad amount")
        val short = orderId.take(8)
        synchronized(s.lock) {
            // Re-check under the lock: a simultaneous request for this order may have sent it while we waited.
            sendState(orderId)?.let { st -> if (st != "FAILED") return MerchantSendResultDto("DUP", text = "already $st") }
            if (s.sendMode != "LIVE") return MerchantSendResultDto("NOT_READY", text = "payout channel is ${s.sendMode}, not LIVE")
            val api = s.api
            if (api == null || s.state != "ACTIVE") return MerchantSendResultDto("NOT_READY", text = "payout session is ${s.state}")
            val f = runCatching { if (merchant) api.findMerchant(target) else api.findReceiver(target) }
                .getOrElse { return MerchantSendResultDto("NO_RECEIVER", text = it.message ?: "find failed") }
            if (!f.ok) return MerchantSendResultDto("NO_RECEIVER", text = f.error ?: "receiver not found")
            // Last look before money moves: the admin may have switched LIVE off during the lookup.
            if (s.sendMode != "LIVE") return MerchantSendResultDto("NOT_READY", text = "payout channel is ${s.sendMode}, not LIVE")
            // Crash-safe: mark SENDING before the money call. A SENDING left behind blocks any resend.
            recordSend(businessId, orderId, "SENDING")
            val r = try {
                if (merchant) api.merchantTransfer(target, f.name, pin, amt, "Wareejiye")
                else api.transfer(target, f.name, pin, amt, "Wareejiye", f.isInterNetwork)
            } catch (e: Exception) {
                recordSend(businessId, orderId, "UNKNOWN")
                MerchantSessionLog.add(businessId, "SEND UNKNOWN (no reply) SLSH $amt to $target [order $short] — reconcile via report, NOT resent")
                return MerchantSendResultDto("UNKNOWN", text = e.message ?: "no reply")
            }
            if (r.ok) {
                val tix = TIX_RX.find(r.text)?.groupValues?.get(1).orEmpty()
                recordSend(businessId, orderId, "SENT", tix)
                MerchantSessionLog.add(businessId, "SENT SLSH $amt to ${if (merchant) "merchant " else ""}$target (${f.name}) [order $short]${if (tix.isNotBlank()) " Tix $tix" else ""}")
                return MerchantSendResultDto("SENT", name = f.name, text = r.text, amount = amt, tix = tix)
            }
            // A non-2001 reply is a safe FAILED (nothing left, resendable) ONLY when it is a definite
            // pre-debit rejection. A generic "please try again" / unknown code is UNKNOWN: the money may
            // already have left, so we record it as attempted and NEVER let it be resent — the shilling
            // report reconciles it. This is what stops "Fadlan isku day markale" from double-paying.
            if (MerchantApi.isDefiniteFailure(r.code, r.text)) {
                recordSend(businessId, orderId, "FAILED")
                MerchantSessionLog.add(businessId, "SEND FAILED SLSH $amt to $target: ${r.text} — nothing left the wallet [order $short]")
                return MerchantSendResultDto("FAILED", name = f.name, text = r.text)
            }
            recordSend(businessId, orderId, "UNKNOWN")
            MerchantSessionLog.add(businessId, "SEND UNKNOWN (ambiguous reply '${r.text}') SLSH $amt to $target [order $short] — money MAY have left, reconcile via report, NOT resent")
            return MerchantSendResultDto("UNKNOWN", name = f.name, text = r.text)
        }
    }

    /** Test logout like the worker: drop the live session; the tick then renews it (asks a new OTP). */
    fun logout(businessId: String) {
        val s = sessions[businessId] ?: return
        synchronized(s.lock) {
            s.api = null; s.goodSessionId = null; s.goodCookies = emptyMap()
            s.awaitingOtp = false; s.offeredOtp = null; s.state = "NEEDS_LOGIN"
            s.nextLoginAt = 0L; s.expiredStreak = 0; s.reportCache.clear(); s.lastError = "logged out (test)"
            MerchantSessionLog.add(businessId, "LOGOUT (test) — session had held " +
                MerchantSessionLog.held(s.sessionStartedAt, System.currentTimeMillis()))
            s.sessionStartedAt = 0L
        }
        // Drop the dollar-in leg's live session too, but keep it renewing (so the test covers both).
        inLegs[businessId]?.let { leg -> synchronized(leg.lock) {
            leg.api = null; leg.goodSessionId = null; leg.goodCookies = emptyMap()
            leg.awaitingOtp = false; leg.offeredOtp = null; leg.state = "NEEDS_LOGIN"
            leg.nextLoginAt = 0L; leg.expiredStreak = 0; leg.reportCache.clear(); leg.sessionStartedAt = 0L
        } }
        transaction { MerchantAccounts.update({ MerchantAccounts.businessId eq businessId }) { it[encSession] = null; it[encSessionIn] = null } }
    }

    /** The durable session log for this business (admin view). */
    fun log(businessId: String): String = MerchantSessionLog.dump(businessId)

    // --- the tick ------------------------------------------------------------------------------

    private fun tickAll() {
        // Primary legs first so they win the OTP when both a primary and its in-leg want to log in.
        for (s in sessions.values) runCatching { synchronized(s.lock) { tick(s) } }
        for (s in inLegs.values) runCatching { synchronized(s.lock) { tick(s) } }
    }

    /** True while the other leg of this business is waiting for an OTP: this leg must not log in yet,
     *  so a business is never waiting for two codes at once (each login triggers its own SMS). */
    private fun siblingAwaitingOtp(s: Session): Boolean {
        val sib = if (s.isInLeg) sessions[s.businessId] else inLegs[s.businessId]
        return sib != null && sib.awaitingOtp
    }

    private fun tick(s: Session) {
        val now = System.currentTimeMillis()
        if (!s.configured) { s.state = "OFF"; return }
        if (s.mode != "ONLINE") {
            if (s.isInLeg) { s.api = null; s.state = "OFF"; return }   // the in-leg only lives while its primary does
            // OFFLINE: keep the session warm per the business's choice (KEEP / GRACE) so a switch back needs
            // no new OTP; otherwise (DROP, or a GRACE window that ended) release it. The phone runs on SMS.
            if (!keepWarmWhileOffline(s, now)) {
                if (s.api != null || s.goodSessionId != null) { teardownOffline(s); dropInLeg(s.businessId) }
                s.state = "OFF"; return
            }
            // else fall through and maintain the live session exactly as if online (login / poll / persist).
        }
        if (now < s.nextTryAt) return
        val api = s.api
        if (api == null) {
            if (now >= s.nextLoginAt && !siblingAwaitingOtp(s)) startLogin(s, now)
            return
        }
        if (s.awaitingOtp) { handleOtpWait(s, api, now); return }
        if (now < s.nextPollAt || now < s.expiredRetryAt) return
        try {
            val bals = api.balances()
            s.balances = bals.map { MerchantBalanceDto(it.first, it.second, it.third) }
            s.lastOkAt = now; s.state = "ACTIVE"; s.lastError = null
            s.expiredStreak = 0; s.loginFailStreak = 0; s.onlineMisses = 0
            s.goodSessionId = api.sessionId; s.goodCookies = api.cookieMap(); persistSession(s)
            s.nextPollAt = now + POLL_MS
            // Pre-warm "yesterday..today" into the cache so the phone (merchant page + verify/confirm) reads it
            // instantly, with no extra Telesom call on the phone side — the page shows activity at once.
            if (now >= s.nextReportWarmAt) {
                runCatching {
                    val today = java.time.LocalDate.now(PORTAL_ZONE)
                    val start = today.minusDays(1)
                    s.reportCache["$start|$today"] = now to api.activityReport(start.toString(), today.toString()).map { parseRow(it) }
                }
                s.nextReportWarmAt = now + REPORT_WARM_MS
            }
        } catch (e: MerchantApi.ApiException) {
            handleReadError(s, e, now)
        } catch (e: Exception) {
            s.lastError = e.message; s.state = "RENEWING"; s.nextPollAt = now + POLL_MS   // transient/offline: keep session
        }
    }

    private fun handleOtpWait(s: Session, api: MerchantApi, now: Long) {
        val code = s.offeredOtp
        if (code != null && now >= s.quietUntil && now - s.loginStartedAt < LOGIN_TTL_MS) {
            s.offeredOtp = null
            val r = runCatching { api.submitOtp(code) }.getOrElse { MerchantApi.LoginResult(false, false, it.message) }
            if (r.ok) { MerchantSessionLog.add(s.businessId, "OTP accepted"); onLoginSuccess(s, api, now); return }
            s.lastError = r.error   // wrong/expired code: keep waiting for another until the TTL
            MerchantSessionLog.add(s.businessId, "OTP rejected: ${r.error ?: "try again"}")
        }
        if (now - s.loginStartedAt > LOGIN_TTL_MS) failLogin(s, now, s.lastError ?: "no OTP in time", noCode = true)
    }

    private fun startLogin(s: Session, now: Long) {
        s.state = "RENEWING"; s.loginStartedAt = now; s.awaitingOtp = false; s.offeredOtp = null
        s.loginCount++
        MerchantSessionLog.add(s.businessId, "LOGIN start #${s.loginCount} (currency=${if (s.currency == MerchantApi.USD) "DOLLAR" else "SHILLING"})")
        val c = MerchantApi(s.baseUrl)
        val r = runCatching { c.login(s.username, s.password, s.currency) }
            .getOrElse { MerchantApi.LoginResult(false, false, it.message) }
        if (!r.ok) { failLogin(s, now, r.error ?: "login failed", noCode = false); return }
        if (r.otpRequired) {
            s.api = c; s.awaitingOtp = true; s.state = "NEEDS_OTP"; s.lastError = null
            MerchantSessionLog.add(s.businessId, "password accepted — waiting for the OTP SMS")
        } else onLoginSuccess(s, c, now)
    }

    private fun onLoginSuccess(s: Session, c: MerchantApi, now: Long) {
        s.api = c; s.awaitingOtp = false; s.offeredOtp = null
        s.state = "ACTIVE"; s.lastOkAt = now; s.lastError = null
        if (c.merchantName.isNotBlank()) s.merchantName = c.merchantName
        s.expiredStreak = 0; s.loginFailStreak = 0; s.onlineMisses = 0
        s.goodSessionId = c.sessionId; s.goodCookies = c.cookieMap(); persistSession(s)
        s.nextPollAt = now + POLL_MS
        s.sessionStartedAt = now
        val took = if (s.loginStartedAt > 0) MerchantSessionLog.held(s.loginStartedAt, now) else "?"
        MerchantSessionLog.add(s.businessId, "READY" + (if (s.merchantName.isNotBlank()) " (${s.merchantName})" else "") + " — login took $took")
    }

    private fun failLogin(s: Session, now: Long, why: String, noCode: Boolean) {
        s.api = null; s.awaitingOtp = false; s.offeredOtp = null; s.state = "NEEDS_LOGIN"; s.lastError = why
        if (noCode) {
            s.onlineMisses++
            val online = now - s.lastSeenAt < ONLINE_WINDOW_MS && s.smsAllowed
            s.nextLoginAt = now + if (online) AUTO_LOGIN_ONLINE_GAPS_MS[minOf(s.onlineMisses - 1, AUTO_LOGIN_ONLINE_GAPS_MS.size - 1)]
                else AUTO_LOGIN_OFFLINE_GAP_MS
        } else {
            s.loginFailStreak++
            val gap = minOf(AUTO_LOGIN_GAP_MS shl minOf(s.loginFailStreak - 1, 6), AUTO_LOGIN_FAIL_MAX_GAP_MS)
            s.nextLoginAt = now + gap
        }
        MerchantSessionLog.add(s.businessId, "FAIL: $why — next try in ${MerchantSessionLog.held(now, s.nextLoginAt)}")
    }

    /** Spurious-4005 tolerance / rate-limit handling, shared by the keep-alive poll and report(). */
    private fun handleReadError(s: Session, e: MerchantApi.ApiException, now: Long) {
        when {
            e.sessionExpired -> {
                s.expiredStreak++
                if (s.expiredStreak < EXPIRED_CONFIRM && s.goodSessionId != null) {
                    s.api?.useSession(s.goodSessionId, s.goodCookies)   // undo any cookie the error reply changed
                    s.expiredRetryAt = now + EXPIRED_RETRY_MS; s.state = "RENEWING"
                    s.lastError = "session check ${s.expiredStreak}x — retrying same session"
                } else {
                    s.expiredCount++
                    MerchantSessionLog.add(s.businessId, "EXPIRED #${s.expiredCount} — session held " +
                        MerchantSessionLog.held(s.sessionStartedAt, now) + " — logging in again")
                    s.sessionStartedAt = 0L
                    s.expiredStreak = 0; s.api = null; s.state = "NEEDS_LOGIN"; s.balances = emptyList()
                    s.nextLoginAt = now; clearPersistedSession(s); s.lastError = "session expired — logging in again"
                }
            }
            e.rateLimited -> { s.nextTryAt = now + RATE_LIMIT_BACKOFF_MS; s.state = "RENEWING"; s.lastError = "rate-limited" }
            else -> { s.lastError = e.message; s.state = "RENEWING"; s.nextPollAt = now + POLL_MS }
        }
    }

    // --- persistence / crypto ------------------------------------------------------------------

    private fun persistSession(s: Session) {
        val sid = s.goodSessionId ?: return
        val blob = buildJsonObject {
            put("sessionId", sid)
            put("cookies", buildJsonObject { for ((k, v) in s.goodCookies) put(k, v) })
        }.toString()
        runCatching {
            transaction {
                MerchantAccounts.update({ MerchantAccounts.businessId eq s.businessId }) {
                    if (s.isInLeg) it[encSessionIn] = enc(blob) else it[encSession] = enc(blob)
                    if (s.merchantName.isNotBlank()) it[merchantName] = s.merchantName
                    it[updatedAt] = Instant.now().toString()
                }
            }
        }
    }

    private fun clearPersistedSession(s: Session) {
        runCatching { transaction { MerchantAccounts.update({ MerchantAccounts.businessId eq s.businessId }) {
            if (s.isInLeg) it[encSessionIn] = null else it[encSession] = null
        } } }
    }

    private fun enc(plain: String): String = Base64.getEncoder().encodeToString(Backups.encrypt(keyBytes, plain.toByteArray(Charsets.UTF_8)))
    private fun dec(b64: String): String = String(Backups.decrypt(keyBytes, Base64.getDecoder().decode(b64)), Charsets.UTF_8)

    // --- report row parsing (Somali/EAT time, not zero-padded) ---------------------------------

    private val IN_FORMAT = DateTimeFormatter.ofPattern("yyyy/M/d H:m:s")
    private val PORTAL_ZONE: ZoneId = ZoneId.of("Africa/Mogadishu")

    private fun parseRow(o: JsonObject): MerchantRowDto {
        fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""
        val party = str("OTHERPARTYACCOUNT")
        return MerchantRowDto(
            tix = str("TRANSFERID").trim(),
            recipient = party.filter { it.isDigit() }.takeLast(9),
            counterparty = party.substringBefore('(').trim(),
            debit = str("DEBIT").replace(",", "").toDoubleOrNull() ?: 0.0,
            credit = str("CREDIT").replace(",", "").toDoubleOrNull() ?: 0.0,
            at = parseDate(str("TRANSFERDATE")))
    }

    private fun parseDate(s: String): String = runCatching {
        LocalDateTime.parse(s.trim(), IN_FORMAT).atZone(PORTAL_ZONE).toInstant().toString()
    }.getOrElse { Instant.now().toString() }
}
