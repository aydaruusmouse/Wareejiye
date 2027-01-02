package com.wareejiye.backend

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.transactions.transaction

/*
 * Multi-business data model.
 *  - Admin portal (you): Admins, Plans, Businesses, AppUsers, Devices, Payments, AuditLog, Settings.
 *  - Each business's phone uploads its own records, tagged with business_id.
 * SIM PINs are never uploaded.
 */

// ---------------- Portal / billing ----------------

object Admins : Table("admins") {
    val id = varchar("id", 64)
    val username = varchar("username", 64).uniqueIndex()
    val passwordHash = varchar("password_hash", 100)
    val role = varchar("role", 16)                 // owner | staff
    val createdAt = varchar("created_at", 40)
    /** Two-step login: active authenticator secret (null = off) and one being set up. */
    val totpSecret = varchar("totp_secret", 64).nullable()
    val totpPending = varchar("totp_pending", 64).nullable()
    val fullName = varchar("full_name", 64).nullable()
    val active = bool("active").default(true)
    val lastLogin = varchar("last_login", 40).nullable()
    /** JSON map permission -> grant|deny for this user only. */
    val permOverrides = text("perm_overrides").nullable()
    override val primaryKey = PrimaryKey(id)
}

object Plans : Table("plans") {
    val id = varchar("id", 64)
    val name = varchar("name", 64)
    val yearlyPrice = double("yearly_price")
    val maxDevices = integer("max_devices")
    override val primaryKey = PrimaryKey(id)
}

object Businesses : Table("businesses") {
    val id = varchar("id", 64)
    val name = varchar("name", 128)
    val ownerName = varchar("owner_name", 128)
    val phone = varchar("phone", 32)
    /** Sign-in email (businesses that signed up in the app); blank for portal-created ones. */
    val email = varchar("email", 128).default("")
    /** Numbers this business pays from (comma separated) — used to match ZAAD/EVC SMS. */
    val payerPhones = varchar("payer_phones", 256)
    val planId = varchar("plan_id", 64)
    val status = varchar("status", 16)             // active | suspended
    val expiresAt = varchar("expires_at", 40)       // ISO instant; service allowed until then
    val notes = text("notes")
    val createdAt = varchar("created_at", 40)
    /** Unique code this business shares; a new business that signs up with it earns this business a reward. */
    val referralCode = varchar("referral_code", 16).default("")
    /** Business id of the referrer (blank = none). */
    val referredBy = varchar("referred_by", 64).default("")
    /** Referral rewards waiting to be withdrawn (USD). */
    val walletUsd = double("wallet_usd").default(0.0)
    val payoutMethod = varchar("payout_method", 16).default("")
    val payoutNumber = varchar("payout_number", 32).default("")
    /** Total billed in USD (the plan price at registration plus every renewal billed). Balance = billed − paid. */
    val billedUsd = double("billed_usd").default(0.0)
    /** Business portal (/business) allowed — switched on by an admin. */
    val portalAccess = bool("portal_access").default(false)
    /** The business's own dollar rate (set in its app, sent with each sync); 0 = not sent yet. Used for its bundle sales. */
    val slshPerUsd = double("slsh_per_usd").default(0.0)
    /** How the app picks bundles: category (customer's preferred category) | amount (price ranges of all bundles) | both. */
    val bundleMode = varchar("bundle_mode", 16).default("category")
    /** The business sees its USSD step details in the app (off = Merchant / Normal number choice only). */
    val stepsVisible = bool("steps_visible").default(true)
    /** The business sees "Minimum to receive" in the app settings. */
    val minVisible = bool("min_visible").default(true)
    /** The business may open the Online setting (merchant login) and pick its money-in mode (SMS/Verified/Full).
     *  Off by default — an admin grants it per business (existing merchant users are back-filled on first run). */
    val merchantVisible = bool("merchant_visible").default(false)
    /** Which operating modes this business may pick, comma-joined subset of SMS,VERIFIED,FULL.
     *  Admin-set allowlist; blank/empty is treated as SMS only. Offered by the app's mode picker and
     *  enforced on every route that changes the mode. Verified / Full are ticked per business by an admin. */
    val allowedModes = varchar("allowed_modes", 40).default("SMS")
    /** Minimum received before an exchange is paid (set by admin; 0 = no minimum). [minAt] = when admin last changed it. */
    val minSlsh = double("min_slsh").default(0.0)
    val minUsd = double("min_usd").default(0.0)
    val minAt = varchar("min_at", 40).default("")
    /** Hold a received exchange order this many seconds before it is dialled (0 = send immediately). Set per business in the portal. */
    val sendDelaySeconds = integer("send_delay_seconds").default(0)
    /** Which exchange rates the app may set: "both" | "usd" (dollar: receive $ → pay SLSH) | "slsh" (shilling: receive SLSH → pay $). */
    val exchangeRates = varchar("exchange_rates", 8).default("both")
    override val primaryKey = PrimaryKey(id)
}

/** App login for a business (one per business). */
object AppUsers : Table("app_users") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val username = varchar("username", 64).uniqueIndex()
    val passwordHash = varchar("password_hash", 100)
    /** Set by an admin password reset: the phone must choose a new password at its next sign-in. */
    val mustChangePassword = bool("must_change_password").default(false)
    override val primaryKey = PrimaryKey(id)
}

/** A phone signed in to a business; its token authenticates every sync. */
object Devices : Table("devices") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val tokenHash = varchar("token_hash", 100)
    val name = varchar("name", 128)
    val appVersion = varchar("app_version", 32)
    val lastSync = varchar("last_sync", 40).nullable()
    val revoked = bool("revoked")
    val createdAt = varchar("created_at", 40)
    override val primaryKey = PrimaryKey(id)
}

object Payments : Table("payments") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).nullable().index()   // null = unassigned (auto SMS, unknown payer)
    val amount = double("amount")
    val currency = varchar("currency", 8)          // USD | SLSH
    val method = varchar("method", 16)             // ZAAD | EVC | Cash | Bank
    val paySource = varchar("source", 8)           // sms | manual
    val payerPhone = varchar("payer_phone", 32)
    val reference = varchar("reference", 64)       // carrier transaction id (de-duplication)
    val daysAdded = integer("days_added")
    val note = text("note")
    val recordedBy = varchar("recorded_by", 64)
    val paidAt = varchar("paid_at", 40)
    override val primaryKey = PrimaryKey(id)
}

object AuditLog : Table("audit_log") {
    val id = varchar("id", 64)
    val actor = varchar("actor", 64)
    val action = varchar("action", 64)
    val businessId = varchar("business_id", 64).nullable()
    val detail = text("detail")
    val at = varchar("at", 40)
    override val primaryKey = PrimaryKey(id)
}

/** Key/value portal settings (e.g. the payment-collector key). */
object Settings : Table("settings") {
    val key = varchar("key", 64)
    val value = text("value")
    override val primaryKey = PrimaryKey(key)
}

// ---------------- Business data uploaded by phones ----------------

object Transactions : Table("transactions") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val sender = varchar("sender", 32)
    val recharge = varchar("recharge", 32)
    val service = varchar("service", 128)
    val price = double("price")
    val data = double("data")
    val status = varchar("status", 32)
    val provider = varchar("provider", 64)
    val simNo = varchar("sim_no", 32)
    val failureReason = text("failure_reason").nullable()
    val createdAt = varchar("created_at", 40)
    val processTime = varchar("process_time", 40).nullable()
    // Exchange orders: currency received, rate used, amount paid back and its currency, payout Tix.
    val currency = varchar("currency", 8).default("USD")
    val exchangeRate = double("exchange_rate").default(0.0)
    val payoutAmount = double("payout_amount").default(0.0)
    val payoutCurrency = varchar("payout_currency", 8).default("")
    val payoutRef = varchar("payout_ref", 64).default("")
    val holdReason = varchar("hold_reason", 64).default("")
    /** Pay-in reference: the received-money SMS's own Tix; two orders sharing it are the same payment. Blank = none. */
    val payInRef = varchar("pay_in_ref", 64).default("")
    /** True once the money-in was confirmed by the real Telesom merchant report (Verified / Full merchant),
     *  either by the report confirming an SMS order's Tix or by the order originating from a report row. */
    val merchantConfirmed = bool("merchant_confirmed").default(false)
    override val primaryKey = PrimaryKey(id)
}

/**
 * Every ZAAD payout seen on a phone ("… ayaad u dirtay …"), one row per Tix, synced from the app's
 * payout ledger. Lets the portal catch a double even when the second payout never became an order.
 */
/** Diagnostic log lines sent by each phone (stalls, waits, send results), shown under Business > Phone logs. */
object AppLogs : Table("app_logs") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val deviceId = varchar("device_id", 64)
    val at = varchar("at", 40).index()
    val level = varchar("level", 8)
    val message = varchar("message", 1000)
    override val primaryKey = PrimaryKey(id)
}

object Payouts : Table("payouts") {
    val tix = varchar("tix", 64)
    val businessId = varchar("business_id", 64).index()
    val recipient = varchar("recipient", 16)
    val amount = double("amount")
    val currency = varchar("currency", 8)
    val sentAt = varchar("sent_at", 40)
    /** The exchange order this payout settled, when known; blank = orphan (payout with no order). */
    val orderId = varchar("order_id", 64).default("")
    override val primaryKey = PrimaryKey(tix)
}

/**
 * Every incoming payment seen on a phone ("… ka heshay …" / EVC dollar received), one row per payment,
 * synced from the app's receipt ledger. Counted against [Payouts] to catch a shilling paid out more
 * times than the dollar came in (a double-send loss).
 */
object Receipts : Table("receipts") {
    /** The payment's fingerprint ("txn:<Tix>" or "sha:…") — the same key the order stores. */
    val ref = varchar("ref", 80)
    val businessId = varchar("business_id", 64).index()
    val tix = varchar("tix", 64).default("")
    val sender = varchar("sender", 16)
    val amount = double("amount")
    val currency = varchar("currency", 8)
    val receivedAt = varchar("received_at", 40)
    /** The exchange order this payment created, when matched; blank = not matched to an order. */
    val orderId = varchar("order_id", 64).default("")
    override val primaryKey = PrimaryKey(ref)
}

/** Top-up provider numbers synced from a phone: their payments/payouts are never counted as customer orders. */
object AppProviders : Table("app_providers") {
    val businessId = varchar("business_id", 64).index()
    /** Last 9 digits of the provider's number. */
    val phone = varchar("phone", 16)
    override val primaryKey = PrimaryKey(businessId, phone)
}

object Customers : Table("customers") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val phone = varchar("phone", 32)
    val name = varchar("name", 128).nullable()
    val recharge = varchar("recharge", 32)
    val status = varchar("status", 32)
    val notes = text("notes")
    val createdAt = varchar("created_at", 40)
    /** Customer category set on the phone (each has its own exchange rates); blank = not sent yet. */
    val category = varchar("category", 64).default("")
    override val primaryKey = PrimaryKey(id)
}

object CustomerPackages : Table("customer_packages") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val sender = varchar("sender", 32)
    val service = varchar("service", 128)
    val provider = varchar("provider", 64)
    val price = double("price")
    val dataCost = double("data_cost")
    val enabled = bool("enabled")
    val autoSend = bool("auto_send")
    override val primaryKey = PrimaryKey(id)
}

object Packages : Table("packages") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val service = varchar("service", 128)
    val provider = varchar("provider", 64)
    val amount = double("amount")
    val dataCost = double("data_cost")
    val ussd = varchar("ussd", 128)
    val enabled = bool("enabled")
    val autoSend = bool("auto_send")
    override val primaryKey = PrimaryKey(id)
}

object Sims : Table("sims") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val simNo = varchar("sim_no", 32)
    val service = varchar("service", 64)
    val balance = double("balance")
    val enabled = bool("enabled")
    val updatedAt = varchar("updated_at", 40)
    override val primaryKey = PrimaryKey(id)
}

/**
 * One Telesom merchant account per business, so the backend holds its portal session (worker-style).
 * Username / password / the live session (sessionId + cookies) are stored AES-256-GCM encrypted
 * (never in the clear); the OTP is never stored. The phone relays the OTP and reads status here.
 */
object MerchantAccounts : Table("merchant_accounts") {
    val businessId = varchar("business_id", 64)
    val encUsername = text("enc_username")           // AES-GCM, base64
    val encPassword = text("enc_password")           // AES-GCM, base64
    val currency = varchar("currency", 8).default("706")   // 840 = USD, 706 = SLSH
    val baseUrl = varchar("base_url", 128).default("https://mymerchant.telesom.com")
    /** OFFLINE = the phone runs on SMS + USSD (no Telesom session); ONLINE = the backend holds the
     *  session and runs the dollar-in / shilling-send / shilling-confirm loop. Existing customers default
     *  OFFLINE (SMS mode): online / verified / full is opt-in per business, never assumed, so no one is
     *  put on the live merchant path (or its report-confirm hold) unless an operator turns it on. */
    val mode = varchar("mode", 8).default("OFFLINE")
    /** Money-in source chosen in the app/portal: SMS (offline), MERCHANT (report only) or BOTH.
     *  Derives mode (SMS = OFFLINE, MERCHANT/BOTH = ONLINE). Existing customers default SMS so detection
     *  stays on the proven SMS + USSD path until an operator picks Verified or Full. */
    val inSource = varchar("in_source", 8).default("SMS")
    /** Shilling payout channel: OFF = USSD dials (current); DRYRUN = USSD dials AND the merchant API is
     *  dry-run-logged for each payout (no money); LIVE = the merchant API (b2p/b2b) pays, USSD stops. */
    val sendMode = varchar("send_mode", 8).default("OFF")
    /** What happens to the live Telesom session when the business switches to SMS (offline):
     *  GRACE = keep it warm ~30 min then release (quick switch back needs no new OTP); KEEP = stay
     *  logged in always; DROP = tear it down at once (every switch back re-logs in, a fresh OTP). */
    val offlineKeep = varchar("offline_keep", 8).default("GRACE")
    /** The live session (sessionId + cookies) encrypted; reused on restart so no new OTP is needed. */
    val encSession = text("enc_session").nullable()
    /** Same, for the dollar-in leg (the 840 session that reads incoming dollar CREDIT rows). */
    val encSessionIn = text("enc_session_in").nullable()
    val merchantName = varchar("merchant_name", 128).default("")
    val updatedAt = varchar("updated_at", 40).default("")
    override val primaryKey = PrimaryKey(businessId)
}

/** One row per live payout the merchant API was asked to make — the idempotency guard that a given
 *  order is NEVER sent twice. SENDING is written before the call (crash-safe); SENT/FAILED/UNKNOWN after. */
object MerchantSends : Table("merchant_sends") {
    val orderId = varchar("order_id", 64)
    val businessId = varchar("business_id", 64).index()
    val state = varchar("state", 16)          // SENDING | SENT | FAILED | UNKNOWN
    val tix = varchar("tix", 32).default("")
    val at = varchar("at", 40).default("")
    override val primaryKey = PrimaryKey(orderId)
}

object Db {
    fun init(cfg: Config) {
        val ds = HikariDataSource(HikariConfig().apply {
            jdbcUrl = cfg.dbUrl
            username = cfg.dbUser
            password = cfg.dbPassword
            maximumPoolSize = 5
        })
        Database.connect(ds)
        transaction {
            SchemaUtils.createMissingTablesAndColumns(
                Admins, Plans, Businesses, AppUsers, Devices, Payments, AuditLog, Settings,
                Transactions, Payouts, Receipts, AppLogs, AppProviders, Customers, CustomerPackages, Packages, Sims, ReferralRewards, ReferralPayouts,
                MerchantAccounts, MerchantSends, AppReleases
            )
            Referral.ensureCodes()
        }
        Books.init()
    }
}
