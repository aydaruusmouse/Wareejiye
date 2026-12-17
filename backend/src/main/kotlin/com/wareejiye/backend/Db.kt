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
    /** Minimum received before an exchange is paid (set by admin; 0 = no minimum). [minAt] = when admin last changed it. */
    val minSlsh = double("min_slsh").default(0.0)
    val minUsd = double("min_usd").default(0.0)
    val minAt = varchar("min_at", 40).default("")
    // Live gauges kept up to date by each sync (the server no longer stores per-order/customer detail).
    val liveWaiting = integer("live_waiting").default(0)     // orders currently waiting on the phone
    val liveCustomers = integer("live_customers").default(0) // registered customers on the phone
    override val primaryKey = PrimaryKey(id)
}

/**
 * Per-business, per-day roll-up of exchange orders. This replaces storing every order/customer row
 * on the server: the phone keeps the detail, the server keeps only these daily totals.
 * Weighted rate sums let the portal show average buy/sell rates without the underlying rows.
 */
object DailyStats : Table("daily_stats") {
    val businessId = varchar("business_id", 64)
    val day = varchar("day", 10)                       // yyyy-MM-dd (local)
    val orders = integer("orders").default(0)
    val successful = integer("successful").default(0)
    val unsuccessful = integer("unsuccessful").default(0)
    val pending = integer("pending").default(0)
    val activeSenders = integer("active_senders").default(0)
    val salesUsd = double("sales_usd").default(0.0)
    val usdIn = double("usd_in").default(0.0)
    val slshIn = double("slsh_in").default(0.0)
    val usdOut = double("usd_out").default(0.0)
    val slshOut = double("slsh_out").default(0.0)
    val usdHeld = double("usd_held").default(0.0)
    val slshHeld = double("slsh_held").default(0.0)
    val usdRefunded = double("usd_refunded").default(0.0)
    val slshRefunded = double("slsh_refunded").default(0.0)
    val buyRateWsum = double("buy_rate_wsum").default(0.0)   // sum(rate*price) for $ received
    val buyPriceSum = double("buy_price_sum").default(0.0)   // sum(price)      for $ received
    val sellPriceSum = double("sell_price_sum").default(0.0) // sum(price)      for SLSH received
    val sellUsdSum = double("sell_usd_sum").default(0.0)     // sum(price/rate) for SLSH received
    override val primaryKey = PrimaryKey(businessId, day)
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
    override val primaryKey = PrimaryKey(id)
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
                Transactions, Customers, CustomerPackages, Packages, Sims, ReferralRewards, ReferralPayouts, DailyStats
            )
            Referral.ensureCodes()
        }
        // One-time switch to summary-only storage (WAREEJIYE_PURGE_DETAIL=1): roll up then delete order/customer detail.
        Portal.purgeDetailIfRequested()
        Books.init()
    }
}
