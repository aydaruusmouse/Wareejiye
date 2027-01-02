package com.wareejiye.backend

import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.notInList
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.insertIgnore
import org.jetbrains.exposed.sql.SqlExpressionBuilder.less
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.jetbrains.exposed.sql.upsert
import org.mindrot.jbcrypt.BCrypt
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

private fun newId() = UUID.randomUUID().toString()
private fun now() = Instant.now().toString()
internal fun localDate(iso: String?): LocalDate? =
    iso?.let { runCatching { Instant.parse(it).atZone(ZoneId.systemDefault()).toLocalDate() }.getOrNull() }

/** Short readable password: 10 chars, no look-alike letters. */
private fun newPassword(): String {
    val chars = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKMNPQRSTUVWXYZ23456789"
    val r = java.security.SecureRandom()
    return (1..10).map { chars[r.nextInt(chars.length)] }.joinToString("")
}

class PortalError(message: String) : RuntimeException(message)

object Portal {
    const val EXPIRING_DAYS = 7L
    private const val ONLINE_MINUTES = 3L

    // ------------------------------------------------------------------ bootstrap

    fun bootstrap(cfg: Config) = transaction {
        if (Admins.selectAll().empty()) {
            Admins.insert {
                it[id] = newId(); it[username] = cfg.ownerUser.lowercase()
                it[passwordHash] = BCrypt.hashpw(cfg.ownerPassword, BCrypt.gensalt()); it[role] = "owner"; it[createdAt] = now()
            }
        }
        if (Plans.selectAll().empty()) {
            Plans.insert { it[id] = newId(); it[name] = "Standard"; it[yearlyPrice] = 120.0; it[maxDevices] = 1 }
        }
        Settings.upsert { it[key] = "collector_key"; it[value] = cfg.collectorKey }
    }

    fun audit(actor: String, action: String, businessId: String?, detail: String) = transaction {
        AuditLog.insert {
            it[id] = newId(); it[AuditLog.actor] = actor; it[AuditLog.action] = action
            it[AuditLog.businessId] = businessId; it[AuditLog.detail] = detail; it[at] = now()
        }
    }

    // ------------------------------------------------------------------ admin login

    // ------------------------------------------------------------------ two-step login

    /** Active authenticator secret for this admin, or null when two-step login is off. */
    fun adminTotp(username: String): String? = transaction {
        Admins.selectAll().where { Admins.username eq username.trim().lowercase() }.firstOrNull()?.get(Admins.totpSecret)
    }

    /** Starts setup: a new secret the admin adds to their authenticator app; active only after [totpEnable]. */
    fun totpSetup(username: String): Map<String, String> = transaction {
        val secret = Totp.newSecret()
        Admins.update({ Admins.username eq username }) { it[totpPending] = secret }
        mapOf("secret" to secret, "uri" to Totp.uri(username, secret))
    }

    fun totpEnable(username: String, code: String) = transaction {
        val row = Admins.selectAll().where { Admins.username eq username }.firstOrNull() ?: throw PortalError("Unknown admin")
        val pending = row[Admins.totpPending] ?: throw PortalError("Start the setup first")
        if (!Totp.verify(pending, code)) throw PortalError("Wrong code — check the phone's time and try the newest code")
        Admins.update({ Admins.username eq username }) { it[totpSecret] = pending; it[totpPending] = null }
        audit(username, "admin.2fa_on", null, "")
        mapOf("ok" to true)
    }

    fun totpDisable(username: String, code: String) = transaction {
        val secret = adminTotp(username) ?: throw PortalError("Two-step login is not on")
        if (!Totp.verify(secret, code)) throw PortalError("Wrong code")
        Admins.update({ Admins.username eq username }) { it[totpSecret] = null; it[totpPending] = null }
        audit(username, "admin.2fa_off", null, "")
        mapOf("ok" to true)
    }

    fun adminLogin(username: String, password: String): Pair<String, String>? = transaction {
        val row = Admins.selectAll().where { Admins.username eq username.trim().lowercase() }.firstOrNull() ?: return@transaction null
        if (!row[Admins.active] || !BCrypt.checkpw(password, row[Admins.passwordHash])) null else row[Admins.username] to row[Admins.role]
    }

    // ------------------------------------------------------------------ plans

    fun plans(): List<PlanDto> = transaction {
        Plans.selectAll().orderBy(Plans.yearlyPrice).map { PlanDto(it[Plans.id], it[Plans.name], it[Plans.yearlyPrice], it[Plans.maxDevices]) }
    }

    fun savePlan(p: PlanDto, actor: String): PlanDto = transaction {
        require(p.name.isNotBlank() && p.yearlyPrice > 0) { "Name and a yearly price above 0 are required" }
        val pid = p.id.ifBlank { newId() }
        migrateBilling()
        val oldYearly = Plans.selectAll().where { Plans.id eq pid }.firstOrNull()?.get(Plans.yearlyPrice)
        Plans.upsert { it[id] = pid; it[name] = p.name.trim(); it[yearlyPrice] = p.yearlyPrice; it[maxDevices] = p.maxDevices.coerceAtLeast(1) }
        audit(actor, "plan.save", null, "${p.name} ${p.yearlyPrice}/year, ${p.maxDevices} phone(s)")
        // Businesses on this plan follow the new price.
        if (oldYearly != null) Businesses.selectAll().where { Businesses.planId eq pid }.map { it[Businesses.id] }
            .forEach { repriceBill(it, oldYearly, p.yearlyPrice, actor) }
        p.copy(id = pid)
    }

    // ------------------------------------------------------------------ businesses

    private fun state(status: String, expiresAt: String): String {
        if (status == "suspended") return "suspended"
        if (status == "pending") return "pending"
        val exp = runCatching { Instant.parse(expiresAt) }.getOrNull() ?: return "expired"
        val now = Instant.now()
        return when {
            exp.plus(graceDays().toLong(), ChronoUnit.DAYS).isBefore(now) -> "expired"
            exp.isBefore(now) -> "grace"          // expired, still sending for the grace days

            Duration.between(now, exp).toDays() <= EXPIRING_DAYS -> "expiring"
            else -> "active"
        }
    }

    private fun daysLeft(expiresAt: String): Long =
        runCatching { ChronoUnit.DAYS.between(Instant.now(), Instant.parse(expiresAt)) }.getOrDefault(0)

    private fun ResultRow.toBusiness(): BusinessRow {
        val bid = this[Businesses.id]
        val plan = Plans.selectAll().where { Plans.id eq this@toBusiness[Businesses.planId] }.firstOrNull()
        val user = AppUsers.selectAll().where { AppUsers.businessId eq bid }.firstOrNull()
        val devices = Devices.selectAll().where { (Devices.businessId eq bid) and (Devices.revoked eq false) }.toList()
        val lastSync = devices.mapNotNull { it[Devices.lastSync] }.maxOrNull()
        val online = lastSync?.let { Duration.between(Instant.parse(it), Instant.now()).toMinutes() < ONLINE_MINUTES } ?: false
        return BusinessRow(
            id = bid, name = this[Businesses.name], ownerName = this[Businesses.ownerName], phone = this[Businesses.phone],
            payerPhones = this[Businesses.payerPhones], planId = this[Businesses.planId], email = this[Businesses.email],
            planName = plan?.get(Plans.name) ?: "—", yearlyPrice = plan?.get(Plans.yearlyPrice) ?: 0.0,
            status = this[Businesses.status], state = state(this[Businesses.status], this[Businesses.expiresAt]),
            expiresAt = this[Businesses.expiresAt], daysLeft = daysLeft(this[Businesses.expiresAt]),
            username = user?.get(AppUsers.username).orEmpty(), devices = devices.size, lastSync = lastSync, online = online,
            notes = this[Businesses.notes], createdAt = this[Businesses.createdAt],
            portalAccess = this[Businesses.portalAccess], bundleMode = this[Businesses.bundleMode], stepsVisible = this[Businesses.stepsVisible], minVisible = this[Businesses.minVisible], merchantVisible = this[Businesses.merchantVisible], allowedModes = normModes(this[Businesses.allowedModes]), minSlsh = this[Businesses.minSlsh], minUsd = this[Businesses.minUsd], minAt = this[Businesses.minAt], sendDelaySeconds = this[Businesses.sendDelaySeconds], exchangeRates = this[Businesses.exchangeRates], billedUsd = round2(this[Businesses.billedUsd]), paidUsd = round2(paidUsd(bid)), balanceUsd = round2(this[Businesses.billedUsd] - paidUsd(bid))
        )
    }

    private fun round2(d: Double) = Math.round(d * 100) / 100.0

    /** Everything this business has paid, in USD (SLSH converted at today's rate). */
    private fun paidUsd(bid: String): Double =
        Payments.selectAll().where { Payments.businessId eq bid }.sumOf { usdOf(it[Payments.amount], it[Payments.currency]) }

    /** Businesses made before billing existed start even: billed = what they have paid so far. Runs once. */
    private fun migrateBilling() {
        if (setting("billing_v1") == "done") return
        Businesses.selectAll().forEach { r -> val bid = r[Businesses.id]
            if (r[Businesses.billedUsd] == 0.0) Businesses.update({ Businesses.id eq bid }) { it[billedUsd] = paidUsd(bid) } }
        Settings.upsert { it[key] = "billing_v1"; it[value] = "done" }
    }

    /** Businesses that already set up a merchant login keep the Online setting when it became admin-gated;
     *  new ones start off (an admin grants it). Runs once. */
    private fun migrateMerchantVisible() {
        if (setting("merchant_visible_v1") == "done") return
        val configured = MerchantAccounts.selectAll().map { it[MerchantAccounts.businessId] }.toSet()
        configured.forEach { bid -> Businesses.update({ Businesses.id eq bid }) { it[merchantVisible] = true } }
        Settings.upsert { it[key] = "merchant_visible_v1"; it[value] = "done" }
    }

    /** SMS became the default allowed mode: businesses still on the old "all three" default move to SMS only,
     *  unless an admin already chose their modes. Runs once. */
    private fun migrateAllowedModes() {
        if (setting("allowed_modes_v1") == "done") return
        val chosen = AuditLog.selectAll().where { AuditLog.action eq "business.allowed_modes" }.map { it[AuditLog.businessId] }.toSet()
        Businesses.selectAll().where { Businesses.allowedModes eq "SMS,VERIFIED,FULL" }.map { it[Businesses.id] }
            .filter { it !in chosen }
            .forEach { bid -> Businesses.update({ Businesses.id eq bid }) { it[allowedModes] = "SMS" } }
        Settings.upsert { it[key] = "allowed_modes_v1"; it[value] = "done" }
    }

    /** Bills the business (a renewal): the plan's yearly price unless another amount is given. */
    fun charge(id: String, r: ChargeRequest, actor: String): BusinessRow = transaction {
        val b = business(id)
        val amt = r.amountUsd ?: b.yearlyPrice
        require(amt > 0) { "Amount must be above 0" }
        Businesses.update({ Businesses.id eq id }) { it[billedUsd] = b.billedUsd + amt }
        audit(actor, "business.charge", id, "Billed $" + "%.2f".format(amt) + (if (r.note.isNotBlank()) " — ${r.note}" else ""))
        business(id)
    }

    /** Starts this calendar year's billing: every business is billed one year at its plan price and
     *  anything still due from earlier years is erased. Payments made this year count towards this year's
     *  bill (billed = paid before this year + yearly), so running it again in the same year changes nothing. */
    fun resetBalancesFreshYear(actor: String): Map<String, String> = transaction {
        migrateBilling()
        val zone = java.time.ZoneId.systemDefault()
        val yearStart = java.time.LocalDate.now(zone).withDayOfYear(1).atStartOfDay(zone).toInstant()
        var count = 0
        Businesses.selectAll().toList().forEach { r ->
            val bid = r[Businesses.id]
            val yearly = Plans.selectAll().where { Plans.id eq r[Businesses.planId] }.firstOrNull()?.get(Plans.yearlyPrice) ?: 0.0
            val paidBefore = Payments.selectAll().where { Payments.businessId eq bid }
                .filter { p -> runCatching { Instant.parse(p[Payments.paidAt]).isBefore(yearStart) }.getOrDefault(false) }
                .sumOf { usdOf(it[Payments.amount], it[Payments.currency]) }
            Businesses.update({ Businesses.id eq bid }) { it[billedUsd] = round2(paidBefore + maxOf(0.0, yearly)) }
            count++
        }
        audit(actor, "billing.reset_fresh_year", null, "Erased old overdue; billed this year at plan price for $count business(es), this year's payments counted")
        mapOf("ok" to "true", "count" to count.toString())   // one value type: a mixed map cannot be serialized
    }

    /** The yearly price of a business changed (plan re-priced, or moved to another plan): an unpaid bill moves by
     *  the difference, never below what is already paid. A fully paid business keeps its bill until it renews. */
    private fun repriceBill(bid: String, oldYearly: Double, newYearly: Double, actor: String) {
        val billed = Businesses.selectAll().where { Businesses.id eq bid }.firstOrNull()?.get(Businesses.billedUsd) ?: return
        val paid = paidUsd(bid)
        if (Math.abs(newYearly - oldYearly) < 0.005 || billed - paid < 0.005) return
        val next = round2(maxOf(paid, billed + newYearly - oldYearly))
        Businesses.update({ Businesses.id eq bid }) { it[billedUsd] = next }
        audit(actor, "billing.reprice", bid, "Yearly price $" + "%.2f".format(oldYearly) + " → $" + "%.2f".format(newYearly) +
            "; now owes $" + "%.2f".format(next - paid) + " (was $" + "%.2f".format(billed - paid) + ")")
    }

    fun setPortalAccess(id: String, on: Boolean, actor: String): BusinessRow = transaction {
        business(id)
        Businesses.update({ Businesses.id eq id }) { it[portalAccess] = on }
        Alerts.raise(actor, if (on) "portal_on" else "portal_off", "Business portal ${if (on) "allowed" else "turned off"} for ${business(id).name}", id)
        business(id)
    }

    fun businesses(): List<BusinessRow> = transaction {
        migrateBilling(); migrateMerchantVisible(); migrateAllowedModes()
        Businesses.selectAll().orderBy(Businesses.name).map { it.toBusiness() }
    }

    fun business(id: String): BusinessRow = transaction {
        migrateBilling(); migrateMerchantVisible(); migrateAllowedModes()
        Businesses.selectAll().where { Businesses.id eq id }.firstOrNull()?.toBusiness() ?: throw PortalError("Business not found")
    }

    private fun normalizePhones(s: String) =
        s.split(',', ' ', ';').map { it.filter(Char::isDigit).takeLast(9) }.filter { it.length >= 6 }.distinct().joinToString(",")

    fun createBusiness(r: BusinessRequest, actor: String): CreatedBusiness = transaction {
        require(r.name.isNotBlank()) { "Business name is required" }
        Plans.selectAll().where { Plans.id eq r.planId }.firstOrNull() ?: throw PortalError("Choose a plan")
        val username = r.username.trim().lowercase().ifBlank { r.name.lowercase().filter(Char::isLetterOrDigit).take(16) }
        if (username.isBlank()) throw PortalError("Username is required")
        if (!AppUsers.selectAll().where { AppUsers.username eq username }.empty()) throw PortalError("Username \"$username\" is taken")
        val bid = newId()
        val password = newPassword()
        Businesses.insert {
            it[id] = bid; it[name] = r.name.trim(); it[ownerName] = r.ownerName.trim().ifBlank { r.name.trim() }; it[phone] = r.phone.trim()
            it[payerPhones] = normalizePhones(listOf(r.payerPhones, r.phone).joinToString(","))
            it[planId] = r.planId; it[status] = "active"; it[email] = r.email.trim().lowercase()
            // New business starts with its trial days (0 = must pay before sending).
            it[expiresAt] = Instant.now().plus(r.trialDays.toLong().coerceAtLeast(0), ChronoUnit.DAYS).toString()
            it[notes] = r.notes; it[createdAt] = now(); it[bundleMode] = bundleModeOf(r.bundleMode) ?: "category"
            // The plan is billed at registration: it shows as the balance to pay; paying more is kept as credit.
            it[billedUsd] = Plans.selectAll().where { Plans.id eq r.planId }.first()[Plans.yearlyPrice]
        }
        AppUsers.insert { it[id] = newId(); it[businessId] = bid; it[AppUsers.username] = username; it[passwordHash] = BCrypt.hashpw(password, BCrypt.gensalt()); it[mustChangePassword] = true }   // admin-made password: changed at first sign-in
        audit(actor, "business.create", bid, "${r.name} (user $username, trial ${r.trialDays} days)")
        CreatedBusiness(business(bid), Credentials(username, password))
    }

    private fun bundleModeOf(v: String): String? = v.trim().lowercase().takeIf { it in setOf("category", "amount", "both") }
    private fun rateModeLabel(v: String) = when (v) { "usd" -> "Dollar only"; "slsh" -> "Shilling only"; else -> "Both" }
    /** Normalize an allowed-modes allowlist to an ordered, de-duplicated subset of SMS,VERIFIED,FULL.
     *  Empty or all-invalid falls back to SMS, so a business is never locked out of every mode. */
    private fun normModes(v: String): String {
        val valid = listOf("SMS", "VERIFIED", "FULL")
        val picked = v.uppercase().split(",").map { it.trim() }.filter { it in valid }.distinct()
        return (picked.ifEmpty { listOf("SMS") }).sortedBy { valid.indexOf(it) }.joinToString(",")
    }
    /** True when the business may use a money-in source (SMS | BOTH = Verified | MERCHANT = Full). */
    fun sourceAllowed(businessId: String, inSource: String): Boolean =
        modeAllowed(businessId, when (inSource) { "MERCHANT" -> "FULL"; "BOTH" -> "VERIFIED"; else -> "SMS" })
    /** ONLINE (a live merchant session) needs Verified or Full; OFFLINE is always fine. */
    fun onlineAllowed(businessId: String, mode: String): Boolean =
        mode == "OFFLINE" || modeAllowed(businessId, "VERIFIED") || modeAllowed(businessId, "FULL")
    /** True when [opMode] (SMS | VERIFIED | FULL) is in the business's allowlist. */
    fun modeAllowed(businessId: String, opMode: String): Boolean = transaction {
        val row = Businesses.selectAll().where { Businesses.id eq businessId }.firstOrNull() ?: return@transaction true
        normModes(row[Businesses.allowedModes]).split(",").contains(opMode.uppercase())
    }

    fun updateBusiness(id: String, r: BusinessRequest, actor: String): BusinessRow = transaction {
        val old = business(id)
        // App username (sign-in name): changed by admin; must stay unique. The password is not touched.
        val newUser = r.username.trim().lowercase()
        if (newUser.isNotEmpty() && newUser != old.username) {
            if (!Regex("[a-z0-9._-]{3,32}").matches(newUser)) throw PortalError("Username: 3–32 letters, digits, . _ or -")
            if (!AppUsers.selectAll().where { AppUsers.username eq newUser }.empty()) throw PortalError("Username \"$newUser\" is taken")
            AppUsers.update({ AppUsers.businessId eq id }) { it[username] = newUser }
            audit(actor, "business.username", id, "${old.username} → $newUser")
        }
        Businesses.update({ Businesses.id eq id }) {
            it[name] = r.name.trim(); it[ownerName] = r.ownerName.trim().ifBlank { r.name.trim() }; it[phone] = r.phone.trim()
            // Payments are matched on the contact phone plus payer numbers remembered when assigning payments.
            it[payerPhones] = normalizePhones(listOf(old.payerPhones, r.payerPhones, r.phone).joinToString(","))
            it[planId] = r.planId; it[notes] = r.notes; it[email] = r.email.trim().lowercase()
            bundleModeOf(r.bundleMode)?.let { m -> it[bundleMode] = m }
            when (r.stepsVisible) { "show" -> it[stepsVisible] = true; "hide" -> it[stepsVisible] = false }
            when (r.minVisible) { "show" -> it[minVisible] = true; "hide" -> it[minVisible] = false }
            when (r.merchantVisible) { "show" -> it[merchantVisible] = true; "hide" -> it[merchantVisible] = false }
            if (r.allowedModes.isNotBlank()) it[allowedModes] = normModes(r.allowedModes)
            r.sendDelaySeconds?.let { d -> it[sendDelaySeconds] = d.coerceIn(0, 600) }
            r.exchangeRates?.takeIf { v -> v in listOf("both", "usd", "slsh") }?.let { v -> it[exchangeRates] = v }
        }
        if (r.planId != old.planId) Plans.selectAll().where { Plans.id eq r.planId }.firstOrNull()
            ?.let { repriceBill(id, old.yearlyPrice, it[Plans.yearlyPrice], actor) }
        r.sendDelaySeconds?.coerceIn(0, 600)?.takeIf { it != old.sendDelaySeconds }
            ?.let { audit(actor, "business.send_delay", id, "Send delay after payment: ${it}s (was ${old.sendDelaySeconds}s)") }
        r.exchangeRates?.takeIf { it in listOf("both", "usd", "slsh") && it != old.exchangeRates }
            ?.let { audit(actor, "business.exchange_rates", id, "Rates the app can set: ${rateModeLabel(it)} (was ${rateModeLabel(old.exchangeRates)})") }
        val ns = r.minSlsh?.coerceAtLeast(0.0) ?: old.minSlsh; val nu = r.minUsd?.coerceAtLeast(0.0) ?: old.minUsd
        if (ns != old.minSlsh || nu != old.minUsd) {
            Businesses.update({ Businesses.id eq id }) { it[minSlsh] = ns; it[minUsd] = nu; it[minAt] = now() }
            audit(actor, "business.minimum", id, "Minimum to receive: SLSH ${"%,.0f".format(ns)} · \$${"%.2f".format(nu)}")
        }
        val minVis = when (r.minVisible) { "show" -> true; "hide" -> false; else -> null }
        if (minVis != null && minVis != old.minVisible) audit(actor, "business.min_visible", id, if (minVis) "Minimum to receive shown" else "Minimum to receive hidden")
        val vis = when (r.stepsVisible) { "show" -> true; "hide" -> false; else -> null }
        if (vis != null && vis != old.stepsVisible) audit(actor, "business.steps_visible", id, if (vis) "USSD step details shown" else "USSD step details hidden")
        val mVis = when (r.merchantVisible) { "show" -> true; "hide" -> false; else -> null }
        if (mVis != null && mVis != old.merchantVisible) audit(actor, "business.merchant_visible", id, if (mVis) "Online/merchant setting shown" else "Online/merchant setting hidden")
        if (r.allowedModes.isNotBlank() && normModes(r.allowedModes) != old.allowedModes)
            audit(actor, "business.allowed_modes", id, "Modes the business may pick: ${normModes(r.allowedModes).replace(",", ", ")}")
        bundleModeOf(r.bundleMode)?.takeIf { it != old.bundleMode }?.let { audit(actor, "business.bundle_mode", id, "${old.bundleMode} → $it") }
        val day = r.expiresOn.trim()
        if (day.isNotEmpty()) {
            // A full date-time (ISO instant from the portal) sets the exact moment; a bare date means the end of that day.
            val exp = runCatching { Instant.parse(day).truncatedTo(ChronoUnit.MINUTES) }.getOrNull()
                ?: runCatching { java.time.LocalDate.parse(day) }.getOrNull()?.plusDays(1)?.atStartOfDay(java.time.ZoneId.systemDefault())?.toInstant()?.minusSeconds(1)
                ?: throw PortalError("Expiry date must be a valid date")
            if (exp.toString() != old.expiresAt) {
                Businesses.update({ Businesses.id eq id }) { it[expiresAt] = exp.toString() }
                audit(actor, "business.expiry", id, "${localDate(old.expiresAt)} → $day")
            }
        }
        audit(actor, "business.update", id, r.name)
        business(id)
    }

    fun setStatus(id: String, status: String, actor: String): BusinessRow = transaction {
        require(status == "active" || status == "suspended") { "Bad status" }
        val before = business(id)
        val approving = before.status == "pending" && status == "active"
        Businesses.update({ Businesses.id eq id }) {
            it[Businesses.status] = status
            if (approving) it[expiresAt] = Instant.now().plus(SIGNUP_TRIAL_DAYS.toLong(), ChronoUnit.DAYS).toString()
        }
        audit(actor, if (approving) "business.approved" else "business.$status", id, if (approving) "trial $SIGNUP_TRIAL_DAYS days" else "")
        business(id)
    }

    fun resetPassword(id: String, actor: String): Credentials = transaction {
        val user = AppUsers.selectAll().where { AppUsers.businessId eq id }.firstOrNull() ?: throw PortalError("No app user")
        val password = newPassword()
        AppUsers.update({ AppUsers.businessId eq id }) { it[passwordHash] = BCrypt.hashpw(password, BCrypt.gensalt()); it[mustChangePassword] = true }
        // Old sessions stop working: the phone must sign in again with the new password.
        Devices.update({ Devices.businessId eq id }) { it[revoked] = true }
        Sessions.revoke("biz", user[AppUsers.username])
        audit(actor, "business.reset_password", id, "phones and portal signed out")
        Credentials(user[AppUsers.username], password)
    }

    /** Phone user changes their own password (current one required). This phone stays signed in. */
    fun changePassword(businessId: String, current: String, new: String) = transaction {
        val user = AppUsers.selectAll().where { AppUsers.businessId eq businessId }.firstOrNull() ?: throw PortalError("No app user")
        if (!BCrypt.checkpw(current, user[AppUsers.passwordHash])) throw PortalError("Current password is wrong")
        LoginGuard.checkPassword(new, "New password")
        AppUsers.update({ AppUsers.businessId eq businessId }) { it[passwordHash] = BCrypt.hashpw(new, BCrypt.gensalt()); it[mustChangePassword] = false }
        Sessions.revoke("biz", user[AppUsers.username])
        audit("app", "business.change_password", businessId, "by phone")
        mapOf("ok" to true)
    }

    fun devices(id: String): List<DeviceRow> = transaction {
        Devices.selectAll().where { Devices.businessId eq id }.orderBy(Devices.createdAt, SortOrder.DESC).map {
            DeviceRow(it[Devices.id], it[Devices.name], it[Devices.appVersion], it[Devices.lastSync], it[Devices.revoked], it[Devices.createdAt])
        }
    }

    fun revokeDevice(businessId: String, deviceId: String, actor: String) = transaction {
        Devices.update({ (Devices.id eq deviceId) and (Devices.businessId eq businessId) }) { it[revoked] = true }
        audit(actor, "device.revoke", businessId, deviceId)
    }

    fun deleteBusiness(id: String, actor: String) = transaction {
        val b = business(id)
        Transactions.deleteWhere { businessId eq id }
        Customers.deleteWhere { businessId eq id }
        CustomerPackages.deleteWhere { businessId eq id }
        Packages.deleteWhere { businessId eq id }
        Sims.deleteWhere { businessId eq id }
        Payments.deleteWhere { businessId eq id }
        Devices.deleteWhere { businessId eq id }
        AppUsers.deleteWhere { businessId eq id }
        Businesses.deleteWhere { Businesses.id eq id }
        audit(actor, "business.delete", id, b.name)
    }

    // ------------------------------------------------------------------ phone login / sync

    // ------------------------------------------------------------------ renewal settings

    private val RENEW_DEFAULTS = mapOf(
        "renew_zaad_merchant" to "", "renew_edahab_merchant" to "",
        "renew_zaad_ussd" to "", "renew_edahab_ussd" to "",          // e.g. *223*{MERCHANT}*{AMOUNT}# — blank = show number only
        // Three configurable short plans (months + price %); the fourth is always 1 year at 100%.
        "renew_months_0" to "1", "renew_pct_0month" to "10",
        "renew_months_1" to "3", "renew_pct_month" to "30",
        "renew_months_2" to "6", "renew_pct_6month" to "55",
        "renew_grace_days" to "3",
        "renew_remind_days" to "5", "renew_remind_time" to "09:00",  // daily reminder: N days before expiry, at this local time
        "slsh_per_usd" to "8500",                                      // dollar rate: SLSH for $1 (portal + phones)
        // Support contacts shown on the app's Support page and "Need help?" popup (blank = hidden)
        "support_phone" to "+252639666639", "support_whatsapp" to "+252656265990", "support_email" to ""
    )
    fun setting(key: String): String = transaction {
        Settings.selectAll().where { Settings.key eq key }.firstOrNull()?.get(Settings.value) ?: RENEW_DEFAULTS[key].orEmpty()
    }
    fun graceDays(): Int = setting("renew_grace_days").toIntOrNull()?.coerceIn(0, 30) ?: 3
    // ------------------------------------------------------------------ USSD steps (portal → every phone)
    private val stepsJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    private val stepsSer = kotlinx.serialization.serializer<Map<String, Map<String, List<String>>>>()
    val STEP_TYPES = listOf("merchant", "number")
    val STEP_KEYS = listOf("steps_SLSH", "steps_USD", "bsteps_SLSH", "bsteps_USD")
    private val DEFAULT_STEPS = mapOf(
        "merchant" to mapOf("steps_SLSH" to listOf("*206*{PHONE}*{AMOUNT}*{ADMINPIN}#", "{PIN}"), "steps_USD" to listOf("*806*{PHONE}*{AMOUNT}*{ADMINPIN}#", "{PIN}"),
            "bsteps_SLSH" to listOf("*201#", "{PIN}"), "bsteps_USD" to listOf("*801#", "{PIN}")),
        "number" to mapOf("steps_SLSH" to listOf("*220*{PHONE}*{AMOUNT}#", "{PIN}"), "steps_USD" to emptyList(),
            "bsteps_SLSH" to listOf("*222#", "{PIN}", "1"), "bsteps_USD" to listOf("*888#", "{PIN}", "1")))

    /** USSD steps every business phone uses (set here, downloaded at sync; phones can't edit them). */
    fun ussdSteps(): UssdStepsDto = transaction {
        val saved = runCatching { stepsJson.decodeFromString(stepsSer, setting("ussd_steps")) }.getOrNull()
        UssdStepsDto(saved ?: DEFAULT_STEPS, setting("ussd_steps_at"), setting("ussd_steps_show") != "0")
    }

    fun saveUssdSteps(steps: Map<String, Map<String, List<String>>>, show: Boolean, actor: String): UssdStepsDto = transaction {
        val clean = STEP_TYPES.associateWith { t -> STEP_KEYS.associateWith { k -> steps[t]?.get(k).orEmpty().map { it.trim() }.filter { it.isNotEmpty() } } }
        clean.forEach { (t, m) -> m.forEach { (k, l) ->
            if (l.isNotEmpty() && !l[0].startsWith("*")) throw PortalError("${if (t == "merchant") "Merchant" else "Normal number"}: step 1 must be a USSD code starting with *")
            if (k.startsWith("steps_") && l.isNotEmpty() && !(l.joinToString(" ").contains("{PHONE}") && l.joinToString(" ").contains("{AMOUNT}")))
                throw PortalError("Send steps must include {PHONE} and {AMOUNT}")
        } }
        val at = now()
        Settings.upsert { it[key] = "ussd_steps"; it[value] = stepsJson.encodeToString(stepsSer, clean) }
        Settings.upsert { it[key] = "ussd_steps_at"; it[value] = at }
        audit(actor, "config.ussd_steps", null, "USSD steps updated")
        UssdStepsDto(clean, at, show)
    }

    fun renewSettings(): Map<String, String> = transaction { RENEW_DEFAULTS.keys.associateWith { setting(it) } }
    fun saveRenewSettings(v: Map<String, String>, actor: String): Map<String, String> = transaction {
        v.filterKeys { it in RENEW_DEFAULTS }.forEach { (k, x) -> Settings.upsert { it[key] = k; it[value] = x.trim() } }
        audit(actor, "settings.renew", null, v.entries.joinToString { "${it.key}=${it.value}" })
        renewSettings()
    }

    /** Two configurable short plans + 1 year for this business (yearly price from its plan; shorter ones
     *  are a % of it, over a configurable number of months — e.g. 3 months and 6 months). */
    private fun renewOptions(b: BusinessRow): List<RenewOption> {
        if (b.yearlyPrice <= 0) return emptyList()
        fun opt(label: String, days: Int, pct: Double): RenewOption {
            // Whole dollars: the phone dialler drops a decimal point from a USSD pay code (22.14 would dial 2214).
            val usd = maxOf(1.0, Math.round(b.yearlyPrice * pct / 100).toDouble())
            return RenewOption(label, days, usd, Math.round(usd * SLSH_PER_USD / 100) * 100.0)
        }
        fun monthsLabel(m: Int) = if (m == 1) "1 month" else "$m months"
        fun daysFor(m: Int) = Math.round(m * 365.0 / 12).toInt()   // 1 → 30, 3 → 91, 6 → 182
        fun months(key: String, dflt: Int) = setting(key).toIntOrNull()?.coerceIn(1, 11) ?: dflt
        // Three short plans (shown shortest-first), then the full year. Each plan is hidden when its % is 0.
        val shorts = listOf(
            months("renew_months_0", 1) to "renew_pct_0month",
            months("renew_months_1", 3) to "renew_pct_month",
            months("renew_months_2", 6) to "renew_pct_6month"
        ).sortedBy { it.first }
            .mapNotNull { (m, key) -> setting(key).toDoubleOrNull()?.takeIf { it > 0 }?.let { opt(monthsLabel(m), daysFor(m), it) } }
        return shorts + opt("1 year", 365, 100.0)
    }

    /** Business says in the app "I paid from another number": saved as unassigned, admin confirms with Assign. */
    fun paymentClaim(businessId: String, r: PaymentClaimRequest) = transaction {
        val b = business(businessId)
        val ref = r.reference.trim()
        val payer = r.payerPhone.filter(Char::isDigit).takeLast(9)
        if (ref.length < 6) throw PortalError("Enter the transaction ID (Tix) from your payment SMS")
        if (payer.length < 9) throw PortalError("Enter the number you paid from")
        val note = "Claimed in app by ${b.name} [${b.id}] · ${r.period} · ${r.method}"
        val existing = Payments.selectAll().where { Payments.reference eq ref }.firstOrNull()
        if (existing != null) {
            if (existing[Payments.businessId] != null) throw PortalError("This payment is already added to an account")
            Payments.update({ Payments.id eq existing[Payments.id] }) { it[Payments.note] = note + " · " + existing[Payments.note] }
        } else Payments.insert {
            it[id] = newId(); it[Payments.businessId] = null; it[amount] = r.amount; it[currency] = r.currency
            it[method] = r.method; it[paySource] = "claim"; it[payerPhone] = payer; it[reference] = ref
            it[daysAdded] = 0; it[Payments.note] = note; it[recordedBy] = "app"; it[paidAt] = now()
        }
        audit("app", "payment.claim", businessId, "$ref from $payer ${r.amount} ${r.currency}")
        mapOf("ok" to "true", "message" to "Thanks — we will confirm your payment shortly")
    }

    fun account(businessId: String): AccountDto = transaction {
        val b = business(businessId)
        val allowed = b.state == "active" || b.state == "expiring" || b.state == "grace"
        AccountDto(
            businessId = b.id, businessName = b.name, status = b.status, expiresAt = b.expiresAt, plan = b.planName,
            allowed = allowed,
            ownerName = b.ownerName, phone = b.phone, username = b.username, payerPhones = b.payerPhones,
            yearlyPrice = b.yearlyPrice,
            maxDevices = Plans.selectAll().where { Plans.id eq b.planId }.firstOrNull()?.get(Plans.maxDevices) ?: 1,
            graceDays = graceDays(),
            slshPerUsd = SLSH_PER_USD,
            bundleMode = b.bundleMode,
            ussdSteps = ussdSteps().steps, ussdStepsAt = ussdSteps().updatedAt, ussdStepsShow = b.stepsVisible, minShow = b.minVisible, merchantShow = b.merchantVisible, allowedModes = b.allowedModes, supportPhone = setting("support_phone"), supportWhatsapp = setting("support_whatsapp"), supportEmail = setting("support_email"), minSlsh = b.minSlsh, minUsd = b.minUsd, minAt = b.minAt, sendDelaySeconds = b.sendDelaySeconds, exchangeRates = b.exchangeRates,
            renew = RenewInfo(setting("renew_zaad_merchant"), setting("renew_edahab_merchant"),
                setting("renew_zaad_ussd"), setting("renew_edahab_ussd"), renewOptions(b),
                setting("renew_remind_days").toIntOrNull()?.coerceIn(0, 30) ?: 5,
                setting("renew_remind_time").takeIf { Regex("""\d{1,2}:\d{2}""").matches(it) } ?: "09:00"),
            message = when (b.state) {
                "suspended" -> "Account suspended — contact Wareejiye admin"
                "pending" -> "Waiting for Wareejiye admin approval"
                "expired" -> "Subscription expired — pay ${b.yearlyPrice} to renew"
                "expiring" -> "Subscription ends in ${b.daysLeft} days"
                "grace" -> "Subscription expired — sending stops in ${graceDays() + b.daysLeft} day(s). Renew now"
                else -> "Active until ${localDate(b.expiresAt)}"
            }
        )
    }

    fun appLogin(username: String, password: String, deviceName: String): AppLoginResponse = transaction {
        val raw = username.trim().lowercase()
        val login = if (raw.isNotEmpty() && raw.all { it.isDigit() || it == '+' || it == ' ' }) raw.filter(Char::isDigit).takeLast(9) else raw
        val user = AppUsers.selectAll().where { AppUsers.username eq login }.firstOrNull()
            ?: (Businesses.selectAll().where { Businesses.email eq login }.firstOrNull()
                ?: login.takeIf { it.length >= 7 && it.all(Char::isDigit) }?.let { digits ->
                    // Phone sign-in for any business: match its contact phone (last 9 digits).
                    Businesses.selectAll().firstOrNull { it[Businesses.phone].filter(Char::isDigit).takeLast(9) == digits }
                })?.let { b ->
                AppUsers.selectAll().where { AppUsers.businessId eq b[Businesses.id] }.firstOrNull()
            }
            ?: throw PortalError("Wrong username/email or password")
        if (!BCrypt.checkpw(password, user[AppUsers.passwordHash])) throw PortalError("Wrong username or password")
        val bid = user[AppUsers.businessId]
        val b = business(bid)
        val plan = Plans.selectAll().where { Plans.id eq b.planId }.firstOrNull()
        val max = plan?.get(Plans.maxDevices) ?: 1
        val active = Devices.selectAll().where { (Devices.businessId eq bid) and (Devices.revoked eq false) }.toList()
        // Over the phone limit: the oldest phone is signed out so the newest can work.
        if (active.size >= max) {
            active.sortedBy { it[Devices.createdAt] }.take(active.size - max + 1).forEach { d ->
                Devices.update({ Devices.id eq d[Devices.id] }) { it[revoked] = true }
            }
        }
        val token = Config.secret(32)
        val did = newId()
        Devices.insert {
            it[id] = did; it[businessId] = bid; it[tokenHash] = sha256(token); it[name] = deviceName.ifBlank { "Phone" }
            it[appVersion] = ""; it[lastSync] = null; it[revoked] = false; it[createdAt] = now()
        }
        audit(user[AppUsers.username], "app.login", bid, deviceName)
        AppLoginResponse("$did.$token", account(bid), user[AppUsers.mustChangePassword])
    }

    /** Free trial for businesses that sign up themselves in the app. */
    const val SIGNUP_TRIAL_DAYS = 7

    /** Self sign-up from the app: creates the business (default plan, free trial) and signs the phone in. */
    fun signup(r: SignupRequest): AppLoginResponse {
        val email = r.email.trim().lowercase()
        val phone = r.phone.filter(Char::isDigit).takeLast(9)
        val name = r.ownerName.trim().ifBlank { r.businessName.trim() }
        if (name.isBlank()) throw PortalError("Enter your full name")
        if (phone.length < 7) throw PortalError("Enter a valid phone number")
        if (email.isNotEmpty() && !Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""").matches(email)) throw PortalError("Enter a valid email")
        if (email.length > 64) throw PortalError("Email is too long")
        LoginGuard.checkPassword(r.password)
        transaction {
            val referrer = r.referralCode.trim().takeIf { it.isNotEmpty() }?.let {
                Referral.codeOwner(it) ?: throw PortalError("Referral code ${it.uppercase()} is not valid — check it or leave it empty")
            }
            // The phone number is the sign-in name; the email (optional) also works for sign-in.
            if (!AppUsers.selectAll().where { AppUsers.username eq phone }.empty()) throw PortalError("This phone number already has an account — sign in instead")
            if (email.isNotEmpty() && (!Businesses.selectAll().where { Businesses.email eq email }.empty() ||
                    !AppUsers.selectAll().where { AppUsers.username eq email }.empty())) throw PortalError("This email already has an account — sign in instead")
            val plan = Plans.selectAll().orderBy(Plans.yearlyPrice).firstOrNull() ?: throw PortalError("No plan available")
            val bid = newId()
            Businesses.insert {
                it[id] = bid; it[Businesses.name] = r.businessName.trim().ifBlank { name }; it[ownerName] = name; it[Businesses.phone] = phone
                it[Businesses.email] = email; it[payerPhones] = normalizePhones(phone)
                it[planId] = plan[Plans.id]; it[status] = "pending"
                // Trial days are given when the admin approves the account.
                it[expiresAt] = Instant.now().toString()
                it[notes] = "Signed up in the app"; it[createdAt] = now()
                it[referredBy] = referrer.orEmpty()
            }
            Referral.ensureCodes()
            AppUsers.insert { it[id] = newId(); it[businessId] = bid; it[username] = phone; it[passwordHash] = BCrypt.hashpw(r.password, BCrypt.gensalt()) }
            audit(phone, "app.signup", bid, "$name — waiting for approval")
        }
        return appLogin(phone, r.password, r.deviceName)
    }

    const val DEVICE_IDLE_DAYS = 90

    /** "deviceId.token" → businessId, or null if unknown / revoked. */
    fun deviceBusiness(bearer: String): Pair<String, String>? = transaction {
        val did = bearer.substringBefore('.', "")
        val token = bearer.substringAfter('.', "")
        if (did.isBlank() || token.isBlank()) return@transaction null
        val d = Devices.selectAll().where { Devices.id eq did }.firstOrNull() ?: return@transaction null
        if (d[Devices.revoked] || d[Devices.tokenHash] != sha256(token)) return@transaction null
        // A phone unused for 90 days is signed out.
        val last = runCatching { Instant.parse(d[Devices.lastSync] ?: d[Devices.createdAt]) }.getOrNull()
        if (last != null && last.isBefore(Instant.now().minusSeconds(DEVICE_IDLE_DAYS * 86400L))) {
            Devices.update({ Devices.id eq did }) { it[revoked] = true }
            audit("system", "device.expired", d[Devices.businessId], "unused $DEVICE_IDLE_DAYS days")
            return@transaction null
        }
        d[Devices.businessId] to did
    }

    fun sync(businessId: String, deviceId: String, req: SyncRequest): SyncResponse = transaction {
        if (req.slshPerUsd > 0) Businesses.update({ Businesses.id eq businessId }) { it[Businesses.slshPerUsd] = req.slshPerUsd }
        req.transactions.forEach { t ->
            Transactions.upsert {
                it[id] = t.id; it[Transactions.businessId] = businessId; it[sender] = t.sender; it[recharge] = t.recharge
                it[service] = t.service; it[price] = t.price; it[data] = t.data; it[status] = t.status; it[provider] = t.provider
                it[simNo] = t.simNo; it[failureReason] = t.failureReason; it[createdAt] = t.createdAt; it[processTime] = t.processTime
                it[currency] = t.currency.ifBlank { "USD" }; it[exchangeRate] = t.exchangeRate; it[payoutAmount] = t.payoutAmount
                it[payoutCurrency] = t.payoutCurrency; it[payoutRef] = t.payoutRef.take(64); it[holdReason] = t.holdReason.take(64)
                it[payInRef] = t.payInRef.take(64); it[merchantConfirmed] = t.merchantConfirmed
            }
        }
        req.logs.forEach { l ->
            if (l.id.isNotBlank()) AppLogs.insertIgnore {
                it[id] = l.id.take(64); it[AppLogs.businessId] = businessId; it[AppLogs.deviceId] = deviceId
                it[at] = l.at.take(40); it[level] = l.level.take(8); it[message] = l.message.take(1000)
            }
        }
        if (req.logs.isNotEmpty()) {
            val cutoff = java.time.Instant.now().minus(java.time.Duration.ofDays(30)).toString()
            AppLogs.deleteWhere { (AppLogs.businessId eq businessId) and (AppLogs.at less cutoff) }
        }
        req.payouts.forEach { p ->
            if (p.tix.isNotBlank()) Payouts.upsert {
                it[tix] = p.tix.take(64); it[Payouts.businessId] = businessId; it[recipient] = p.recipient.take(16)
                it[amount] = p.amount; it[currency] = p.currency.take(8); it[sentAt] = p.sentAt.take(40); it[orderId] = p.orderId.take(64)
            }
        }
        req.receipts.forEach { r ->
            if (r.ref.isNotBlank()) Receipts.upsert {
                it[ref] = r.ref.take(80); it[Receipts.businessId] = businessId; it[tix] = r.tix.take(64); it[sender] = r.sender.take(16)
                it[amount] = r.amount; it[currency] = r.currency.take(8); it[receivedAt] = r.receivedAt.take(40); it[orderId] = r.orderId.take(64)
            }
        }
        // Provider numbers are authoritative from the phone: replace the business's list each sync — but an
        // EMPTY list is ignored, so a freshly reinstalled phone (providers not re-added yet) never wipes them.
        val providerKeys = req.providers.map { it.filter(Char::isDigit).takeLast(9) }.filter { it.length >= 7 }.distinct()
        if (providerKeys.isNotEmpty()) {
            AppProviders.deleteWhere { AppProviders.businessId eq businessId }
            providerKeys.forEach { p -> AppProviders.insert { it[AppProviders.businessId] = businessId; it[phone] = p.take(16) } }
        }
        req.customers.forEach { c ->
            Customers.upsert {
                it[id] = c.id; it[Customers.businessId] = businessId; it[phone] = c.phone; it[name] = c.name
                it[recharge] = c.recharge; it[status] = c.status; it[notes] = c.notes; it[createdAt] = c.createdAt
                if (c.category.isNotBlank()) it[Customers.category] = c.category.take(64)
            }
        }
        req.customerPackages.forEach { p ->
            CustomerPackages.upsert {
                it[id] = p.id; it[CustomerPackages.businessId] = businessId; it[sender] = p.sender; it[service] = p.service
                it[provider] = p.provider; it[price] = p.price; it[dataCost] = p.dataCost; it[enabled] = p.enabled; it[autoSend] = p.autoSend
            }
        }
        req.packages.forEach { p ->
            Packages.upsert {
                it[id] = p.id; it[Packages.businessId] = businessId; it[service] = p.service; it[provider] = p.provider
                it[amount] = p.amount; it[dataCost] = p.dataCost; it[ussd] = p.ussd; it[enabled] = p.enabled; it[autoSend] = p.autoSend
            }
        }
        val ts = now()
        req.sims.forEach { s ->
            Sims.upsert {
                it[id] = s.id; it[Sims.businessId] = businessId; it[simNo] = s.simNo; it[service] = s.service
                it[balance] = s.balance; it[enabled] = s.enabled; it[updatedAt] = ts
            }
        }
        // The phone sends complete lists, so the server mirrors it: rows the phone no longer has are removed.
        // An empty list is ignored (e.g. a freshly installed phone must not wipe the business's data).
        fun <T : org.jetbrains.exposed.sql.Table> T.mirror(bizCol: org.jetbrains.exposed.sql.Column<String>, idCol: org.jetbrains.exposed.sql.Column<String>, ids: List<String>) {
            if (ids.isNotEmpty()) deleteWhere { (bizCol eq businessId) and (idCol notInList ids) }
        }
        // Orders and customers are the business's permanent record: the server keeps (upserts) them and NEVER
        // deletes one just because the phone dropped it (2-day TimedOut cleanup, a reinstall, a wipe). They
        // only ever change here when the phone sends a newer version of the same id. Config below still mirrors.
        CustomerPackages.mirror(CustomerPackages.businessId, CustomerPackages.id, req.customerPackages.map { it.id })
        Packages.mirror(Packages.businessId, Packages.id, req.packages.map { it.id })
        Sims.mirror(Sims.businessId, Sims.id, req.sims.map { it.id })
        Devices.update({ Devices.id eq deviceId }) { it[lastSync] = ts; it[appVersion] = req.appVersion }
        SyncResponse(true, account(businessId))
    }

    /**
     * The business's exchange orders, for a reinstalled phone to restore its own history. These are a record
     * of what already happened: the phone inserts them as-is and the app never re-dials a completed order.
     */
    fun ordersForApp(businessId: String): List<TxDto> = transaction {
        Transactions.selectAll().where { (Transactions.businessId eq businessId) and (Transactions.service eq EXCHANGE) }
            .orderBy(Transactions.createdAt, SortOrder.DESC).limit(5000).map { it.toTx() }
    }

    // ------------------------------------------------------------------ payments

    private fun ResultRow.toPayment(): PaymentRow {
        val bid = this[Payments.businessId]
        val bname = bid?.let { id -> Businesses.selectAll().where { Businesses.id eq id }.firstOrNull()?.get(Businesses.name) }
        return PaymentRow(
            this[Payments.id], bid, bname, this[Payments.amount], this[Payments.currency], this[Payments.method],
            this[Payments.paySource], this[Payments.payerPhone], this[Payments.reference], this[Payments.daysAdded],
            this[Payments.note], this[Payments.recordedBy], this[Payments.paidAt]
        )
    }

    fun payments(businessId: String? = null, unassignedOnly: Boolean = false): List<PaymentRow> = transaction {
        val q = when {
            unassignedOnly -> Payments.selectAll().where { Payments.businessId.isNull() }
            businessId != null -> Payments.selectAll().where { Payments.businessId eq businessId }
            else -> Payments.selectAll()
        }
        q.orderBy(Payments.paidAt, SortOrder.DESC).limit(500).map { it.toPayment() }
    }

    /** Days bought: amount / yearly price × 365 (USD). SLSH is converted at [SLSH_PER_USD]. */
    private fun daysFor(businessId: String, amount: Double, currency: String): Int {
        val b = business(businessId)
        if (b.yearlyPrice <= 0) return 0
        val usd = if (currency == "SLSH") amount / SLSH_PER_USD else amount
        // Exactly a month / 6 months / year price (±3%) → those days; otherwise proportional to the yearly price.
        renewOptions(b).firstOrNull { o -> kotlin.math.abs(usd - o.usd) <= o.usd * 0.03 }?.let { return it.days }
        return Math.round(usd / b.yearlyPrice * 365).toInt()
    }

    private fun usdOf(amount: Double, currency: String) = if (currency == "SLSH") amount / SLSH_PER_USD else amount

    /** Extends expiry from today or from the current expiry, whichever is later. */
    private fun extend(businessId: String, days: Int) {
        if (days <= 0) return
        val b = business(businessId)
        val base = maxOf(Instant.now(), runCatching { Instant.parse(b.expiresAt) }.getOrDefault(Instant.now()))
        Businesses.update({ Businesses.id eq businessId }) { it[expiresAt] = base.plus(days.toLong(), ChronoUnit.DAYS).toString() }
    }

    fun addPayment(r: PaymentRequest, actor: String): PaymentRow = transaction {
        require(r.amount > 0) { "Amount must be above 0" }
        business(r.businessId)
        val days = r.daysAdded ?: daysFor(r.businessId, r.amount, r.currency)
        val pid = newId()
        Payments.insert {
            it[id] = pid; it[businessId] = r.businessId; it[amount] = r.amount; it[currency] = r.currency
            it[method] = r.method; it[paySource] = "manual"; it[payerPhone] = ""; it[reference] = r.reference
            it[daysAdded] = days; it[note] = r.note; it[recordedBy] = actor; it[paidAt] = now()
        }
        extend(r.businessId, days)
        Referral.onPaid(r.businessId, usdOf(r.amount, r.currency))
        audit(actor, "payment.manual", r.businessId, "${r.amount} ${r.currency} ${r.method} → +$days days")
        Payments.selectAll().where { Payments.id eq pid }.first().toPayment()
    }

    fun assignPayment(paymentId: String, businessId: String, actor: String): PaymentRow = transaction {
        val p = Payments.selectAll().where { Payments.id eq paymentId }.firstOrNull() ?: throw PortalError("Payment not found")
        if (p[Payments.businessId] != null) throw PortalError("Payment already assigned")
        val days = daysFor(businessId, p[Payments.amount], p[Payments.currency])
        Payments.update({ Payments.id eq paymentId }) { it[Payments.businessId] = businessId; it[daysAdded] = days }
        extend(businessId, days)
        Referral.onPaid(businessId, usdOf(p[Payments.amount], p[Payments.currency]))
        // Remember this payer number for next time.
        val payer = p[Payments.payerPhone]
        if (payer.isNotBlank()) {
            val b = business(businessId)
            Businesses.update({ Businesses.id eq businessId }) { it[payerPhones] = normalizePhones(b.payerPhones + "," + payer) }
        }
        audit(actor, "payment.assign", businessId, "${p[Payments.amount]} ${p[Payments.currency]} → +$days days")
        Payments.selectAll().where { Payments.id eq paymentId }.first().toPayment()
    }

    fun deletePayment(paymentId: String, actor: String) = transaction {
        val p = Payments.selectAll().where { Payments.id eq paymentId }.firstOrNull() ?: throw PortalError("Payment not found")
        val bid = p[Payments.businessId]
        val exists = bid != null && !Businesses.selectAll().where { Businesses.id eq bid }.empty()
        if (exists && p[Payments.daysAdded] > 0) {
            // Undo the extension this payment gave.
            val b = business(bid!!)
            val exp = Instant.parse(b.expiresAt).minus(p[Payments.daysAdded].toLong(), ChronoUnit.DAYS)
            Businesses.update({ Businesses.id eq bid }) { it[expiresAt] = exp.toString() }
        }
        Payments.deleteWhere { id eq paymentId }
        audit(actor, "payment.delete", bid, "${p[Payments.amount]} ${p[Payments.currency]} ${p[Payments.reference]}")
    }

    // ZAAD / EVC "received money" SMS, e.g.
    // "[-ZAAD SERVICES-] Tix: 16318184191, Waxaad $100 ka heshay NAME (634411977) Tar: ..."
    // From another network (no Tix): "SLSH1,500 ayaad kaheshay NAME(252672044499) via Soltelco , ..."
    private val RECEIVED = Regex("""(?i)(?:Waxaad\s+|(?=(?:SLSH|SLS|USD|\$)?\s*[\d,]+(?:\.\d+)?\s+ayaad\s+ka\s*heshay))(SLSH|SLS|USD|\$)?\s*([\d,]+(?:\.\d+)?)\s+(?:ayaad\s+)?ka\s*heshay[^(]*\((\d{6,})\)""")
    private val REF = Regex("""(?i)(?:Tix|Tixraac|Ref|Transaction)\s*:?\s*(\w{6,})""")
    /** Dollar rate set by the admin (Renewal settings): SLSH for $1. Used for prices, days bought and income. */
    val SLSH_PER_USD: Double get() = setting("slsh_per_usd").replace(",", "").toDoubleOrNull()?.takeIf { it > 0 } ?: 8500.0

    fun collectorSms(r: CollectorSmsRequest): CollectorSmsResponse = transaction {
        val m = RECEIVED.find(r.body) ?: return@transaction CollectorSmsResponse(false, false, "Not a received-money SMS")
        val currency = if (m.groupValues[1].uppercase().startsWith("SL")) "SLSH" else "USD"
        val amount = m.groupValues[2].replace(",", "").toDoubleOrNull() ?: 0.0
        val payer = m.groupValues[3].takeLast(9)
        val ref = REF.find(r.body)?.groupValues?.get(1).orEmpty()
        if (ref.isNotBlank() && !Payments.selectAll().where { Payments.reference eq ref }.empty()) {
            return@transaction CollectorSmsResponse(false, false, "Already recorded ($ref)")
        }
        val method = when {
            r.body.contains("ZAAD", true) || r.from.endsWith("222") || r.from.endsWith("898") -> "ZAAD"
            r.body.contains("EVC", true) -> "EVC"
            else -> "Mobile"
        }
        val match = Businesses.selectAll().firstOrNull { row -> row[Businesses.payerPhones].split(',').any { it == payer } }
        val bid = match?.get(Businesses.id)
        val days = bid?.let { daysFor(it, amount, currency) } ?: 0
        Payments.insert {
            it[id] = newId(); it[businessId] = bid; it[Payments.amount] = amount; it[Payments.currency] = currency
            it[Payments.method] = method; it[paySource] = "sms"; it[payerPhone] = payer; it[reference] = ref
            it[daysAdded] = days; it[note] = r.body.take(300); it[recordedBy] = "collector"; it[paidAt] = now()
        }
        if (bid != null) { extend(bid, days); Referral.onPaid(bid, usdOf(amount, currency)) }
        audit("collector", "payment.sms", bid, "$amount $currency from $payer ${if (bid == null) "(unassigned)" else "→ +$days days"}")
        CollectorSmsResponse(true, bid != null, if (bid != null) "Payment added to ${match[Businesses.name]}" else "Saved as unassigned payment")
    }

    // ------------------------------------------------------------------ summaries

    fun overview(): Overview = transaction {
        val list = businesses()
        val month = LocalDate.now().withDayOfMonth(1)
        val year = LocalDate.now().withDayOfYear(1)
        val pays = payments()
        fun usd(p: PaymentRow) = if (p.currency == "SLSH") p.amount / SLSH_PER_USD else p.amount
        val today = LocalDate.now()
        val allTx = Transactions.selectAll().where { Transactions.service eq EXCHANGE }.map { it.toTx() }
        val todayTx = allTx.filter { localDate(it.createdAt) == today }
        val txToday = todayTx.map { it.status to it.createdAt }
        val done = todayTx.count { it.status in DONE || it.status in FAILED }
        val flow = flowOf(todayTx)
        Overview(
            businesses = list.size,
            active = list.count { it.state == "active" },
            expiring = list.count { it.state == "expiring" || it.state == "grace" },
            expired = list.count { it.state == "expired" },
            suspended = list.count { it.state == "suspended" },
            pending = list.count { it.state == "pending" },
            phonesOnline = list.count { it.online },
            incomeMonth = pays.filter { it.businessId != null && (localDate(it.paidAt) ?: today) >= month }.sumOf { usd(it) },
            incomeYear = pays.filter { it.businessId != null && (localDate(it.paidAt) ?: today) >= year }.sumOf { usd(it) },
            unassignedPayments = pays.count { it.businessId == null },
            transfersToday = txToday.size,
            successRateToday = if (done == 0) 0 else todayTx.count { it.status in DONE } * 100 / done,
            expiringSoon = list.filter { it.state == "pending" || it.state == "expiring" || it.state == "grace" || it.state == "expired" }.sortedBy { it.daysLeft }.take(8),
            recentPayments = pays.take(8),
            collectorKey = Settings.selectAll().where { Settings.key eq "collector_key" }.firstOrNull()?.get(Settings.value).orEmpty(),
            usdInToday = flow.usdIn, slshInToday = flow.slshIn, usdOutToday = flow.usdOut, slshOutToday = flow.slshOut,
            waitingNow = allTx.count { it.status in WAITING }
        )
    }

    private fun ResultRow.toTx() = TxDto(
        this[Transactions.id], this[Transactions.sender], this[Transactions.recharge], this[Transactions.service],
        this[Transactions.price], this[Transactions.data], this[Transactions.status], this[Transactions.provider],
        this[Transactions.simNo], this[Transactions.failureReason], this[Transactions.createdAt], this[Transactions.processTime],
        this[Transactions.currency], this[Transactions.exchangeRate], this[Transactions.payoutAmount],
        this[Transactions.payoutCurrency], this[Transactions.payoutRef], this[Transactions.holdReason],
        this[Transactions.payInRef], this[Transactions.merchantConfirmed]
    )

    /** Only exchange orders count; bundle-era records from the old system are ignored. */
    const val EXCHANGE = "Exchange"
    // Exchange statuses (bundle-era names still count, for old records).
    private val DONE = setOf("Transferred", "Successful")
    private val FAILED = setOf("Unsuccessful", "TimedOut")
    private val WAITING = setOf("Pending", "Processing", "Scheduled", "PreOrder")
    private fun TxDto.usdIn() = if (currency == "SLSH") 0.0 else price
    private fun TxDto.slshIn() = if (currency == "SLSH") price else 0.0
    /** Order value in dollars: $ received, or the $ paid out for SLSH received. */
    private fun TxDto.usdValue() = when {
        currency != "SLSH" -> price
        payoutCurrency == "USD" -> payoutAmount
        exchangeRate > 0 -> price / exchangeRate
        else -> price / SLSH_PER_USD
    }
    private fun TxDto.held() = status == "Pending" && holdReason == "below_minimum"

    private fun flowOf(txs: List<TxDto>): ExchangeFlow {
        val done = txs.filter { it.status in DONE }
        val buy = done.filter { it.currency != "SLSH" && it.exchangeRate > 0 }
        val sell = done.filter { it.currency == "SLSH" && it.exchangeRate > 0 }
        return ExchangeFlow(
            usdIn = done.sumOf { it.usdIn() }, slshIn = done.sumOf { it.slshIn() },
            usdOut = done.filter { it.payoutCurrency == "USD" }.sumOf { it.payoutAmount },
            slshOut = done.filter { it.payoutCurrency == "SLSH" }.sumOf { it.payoutAmount },
            usdHeld = txs.filter { it.held() }.sumOf { it.usdIn() }, slshHeld = txs.filter { it.held() }.sumOf { it.slshIn() },
            usdRefunded = txs.filter { it.status == "Refunded" }.sumOf { it.usdIn() },
            slshRefunded = txs.filter { it.status == "Refunded" }.sumOf { it.slshIn() },
            avgBuyRate = if (buy.isEmpty()) 0.0 else buy.sumOf { it.exchangeRate * it.price } / buy.sumOf { it.price },
            avgSellRate = if (sell.isEmpty()) 0.0 else sell.sumOf { it.price } / sell.sumOf { it.price / it.exchangeRate }
        )
    }

    private fun txIn(businessId: String, from: LocalDate, to: LocalDate): List<TxDto> =
        Transactions.selectAll().where { (Transactions.businessId eq businessId) and (Transactions.service eq EXCHANGE) }
            .orderBy(Transactions.createdAt, SortOrder.DESC).map { it.toTx() }
            .filter { t -> localDate(t.createdAt)?.let { !it.isBefore(from) && !it.isAfter(to) } ?: false }

    /** One ZAAD payout: its Tix, who was paid, how much, when, and the order it settled (null = orphan). */
    private data class PayEvent(val tix: String, val recipient: String, val amount: Double, val currency: String,
                                val at: String, val order: TxDto?)

    /** One incoming payment: its Tix, who paid, how much, when. */
    private data class RcptEvent(val ref: String, val tix: String, val sender: String, val amount: Double,
                                 val currency: String, val at: String)

    /**
     * Suspected double-sends, counted the way the operator checks a ZAAD statement: per customer, how many
     * shilling payouts went OUT against how many dollar payments came IN. The payouts come from the app's
     * payout ledger (every "… ayaad u dirtay …" SMS, so an orphan with no order is still seen); the payments
     * come from the receipt ledger (every "… ka heshay …"). Both are grouped by customer + whole-dollar
     * value and the counts compared: a payout beyond the payments received is the loss — the shilling sent
     * twice while the dollar came in only once. Each is paired to its payment by time; the leftover payouts
     * show "No $ received". A legitimate repeat (or a manual send with its payment) pairs up and is not flagged.
     *
     * Detection needs the receipt ledger: with no payments-in to compare against (an app too old to sync it)
     * nothing is flagged, rather than calling every payout a loss.
     */
    fun duplicates(businessId: String, from: LocalDate, to: LocalDate): List<DuplicateGroup> = transaction {
        // All exchange orders for the business, by id — to resolve a payout's order, sender and $ value.
        val orderById = Transactions.selectAll()
            .where { (Transactions.businessId eq businessId) and (Transactions.service eq EXCHANGE) }
            .map { it.toTx() }.associateBy { it.id }

        // Representative SLSH-per-$ rate for this business, used only to bucket a shilling amount by its
        // dollar value: the rate used on most of its orders, else the global rate.
        val rate = orderById.values.map { it.exchangeRate }.filter { it > 0 }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: SLSH_PER_USD
        fun usd(amount: Double, currency: String) = if (currency.equals("USD", true)) amount else if (rate > 0) amount / rate else amount / SLSH_PER_USD
        fun inRange(at: String) = localDate(at)?.let { !it.isBefore(from) && !it.isAfter(to) } ?: false
        fun cust(n: String) = n.filter { it.isDigit() }.takeLast(9)
        // Match a payment to a payout by dollar value within this tolerance (absorbs rate rounding, e.g.
        // $12.5 received vs SLSH 148,125 ≈ $12.48 paid), rather than brittle whole-dollar buckets.
        fun tol(pu: Double) = maxOf(0.5, pu * 0.05)
        fun amtKey(e: PayEvent) = e.currency.uppercase() + ":" + Math.round(e.amount)
        // Provider (top-up) numbers are not customers — their payments and payouts are excluded.
        val providerKeys = AppProviders.selectAll().where { AppProviders.businessId eq businessId }
            .map { it[AppProviders.phone] }.toSet()

        // Payouts OUT: the ledger is the record; fall back to completed orders only if the ledger is empty.
        val ledger = Payouts.selectAll().where { Payouts.businessId eq businessId }.map { r ->
            PayEvent(r[Payouts.tix], r[Payouts.recipient], r[Payouts.amount], r[Payouts.currency],
                r[Payouts.sentAt], orderById[r[Payouts.orderId]])
        }
        val payouts = (ledger.ifEmpty {
            orderById.values.filter { it.status in DONE && it.payoutAmount > 0 && it.payoutRef.isNotBlank() && it.payoutRef.all(Char::isDigit) }
                .map { o -> PayEvent(o.payoutRef, cust(o.recharge.ifBlank { o.sender }), o.payoutAmount, o.payoutCurrency, o.processTime ?: o.createdAt, o) }
        }).filter { inRange(it.at) }.filterNot { cust(it.recipient) in providerKeys }

        // Payments IN: the receipt ledger. No receipts at all → no evidence to judge by, so flag nothing.
        val receipts = Receipts.selectAll().where { Receipts.businessId eq businessId }.map { r ->
            RcptEvent(r[Receipts.ref], r[Receipts.tix], r[Receipts.sender], r[Receipts.amount], r[Receipts.currency], r[Receipts.receivedAt])
        }.filter { inRange(it.at) }.filterNot { cust(it.sender) in providerKeys }
        if (receipts.isEmpty()) return@transaction emptyList()

        val receiptsByCust = receipts.groupBy { cust(it.sender) }
        // One payout classified: the genuine payment behind it (opposite currency), or the return that
        // brought it back (same currency, exact amount, no exchange payout used it), or neither (lost).
        class Classified(val e: PayEvent) { var payment: RcptEvent? = null; var ret: RcptEvent? = null }
        fun sameAmount(a: Double, b: Double, currency: String) = kotlin.math.abs(a - b) <= (if (currency.equals("USD", true)) 0.01 else 1.0)

        val amountBased = payouts.groupBy { cust(it.recipient) }.flatMap { (customer, custOuts) ->
            val all = receiptsByCust[customer] ?: emptyList()
            val usdIn = all.filter { it.currency.equals("USD", true) }.toMutableList()   // dollars paid to buy
            val slshIn = all.filter { !it.currency.equals("USD", true) }.toMutableList()  // shillings in (exchange input or a return)
            val rows = custOuts.map { Classified(it) }
            // 1) Genuine exchange: a payout is justified by an OPPOSITE-currency payment of matching value.
            //    Done first, so the shillings that justify a $-payout are used up before returns are considered.
            rows.sortedBy { it.e.at }.forEach { c ->
                val pu = usd(c.e.amount, c.e.currency)
                val pool = if (c.e.currency.equals("USD", true)) slshIn else usdIn
                c.payment = pool.filter { kotlin.math.abs(usd(it.amount, it.currency) - pu) <= tol(pu) }
                    .minByOrNull { kotlin.math.abs(usd(it.amount, it.currency) - pu) }?.also { pool.remove(it) }
            }
            // 2) Return (rule C): an unmatched payout whose EXACT amount came back as a SAME-currency payment
            //    that no exchange payout consumed — the over-paid money was sent back.
            rows.filter { it.payment == null }.sortedBy { it.e.at }.forEach { c ->
                val pool = if (c.e.currency.equals("USD", true)) usdIn else slshIn
                c.ret = pool.firstOrNull { sameAmount(it.amount, c.e.amount, c.e.currency) }?.also { pool.remove(it) }
            }
            // 3) Show each double (same amount paid 2+ times) that has at least one extra payout — whether the
            //    extra was returned or lost — so a recovered double is visible, not hidden.
            rows.groupBy { amtKey(it.e) }.entries.sortedByDescending { it.value.first().e.amount }
                .mapNotNull inner@{ (_, g) ->
                    if (g.size < 2) return@inner null                       // one payout = a normal exchange
                    val extras = g.filter { it.payment == null }
                    if (extras.isEmpty()) return@inner null                 // every payout had a real payment = a repeat
                    val lostCount = extras.count { it.ret == null }
                    val returnedCount = extras.count { it.ret != null }
                    // Value each payout in USD at the REAL payment behind the double, not a shilling amount
                    // back-converted at the average rate — so a $5 double shows $5 lost, not $4.97.
                    val head = g.first().e
                    val pu = if (head.currency.equals("USD", true)) head.amount
                        else g.firstNotNullOfOrNull { c -> c.payment?.takeIf { it.currency.equals("USD", true) }?.amount }
                            ?: g.firstNotNullOfOrNull { it.e.order?.usdValue() }
                            ?: usd(head.amount, head.currency)
                    val lines = g.sortedBy { it.e.at }.map { c ->
                        DuplicateOrder(
                            id = c.e.order?.id ?: "", createdAt = c.e.at,
                            status = when { c.payment != null -> c.e.order?.status ?: "Matched"; c.ret != null -> "Returned"; else -> "No $ received" },
                            payoutRef = c.e.tix, payInRef = c.payment?.tix ?: "",
                            returnRef = c.ret?.tix ?: "", returned = c.ret != null,
                            received = c.payment?.amount ?: 0.0, receivedCurrency = c.payment?.currency ?: "",
                            payoutAmount = c.e.amount, payoutCurrency = c.e.currency
                        )
                    }
                    DuplicateGroup(
                        sender = g.firstNotNullOfOrNull { it.e.order?.sender } ?: g.first().e.recipient,
                        recipient = g.first().e.recipient,
                        received = round2(pu), currency = "USD",
                        payoutAmount = g.first().e.amount, payoutCurrency = g.first().e.currency,
                        count = g.size, lostUsd = round2(lostCount * pu), recoveredUsd = round2(returnedCount * pu),
                        orders = lines
                    )
                }
        }
        // --- Additive pass: the same incoming payment (pay_in_ref = the received dollar Tix) paid out on
        // 2+ orders IS a double — caught across different days and rate changes, and without needing the
        // receipt ledger. This is the deterministic signal the amount-vs-receipt pass above can miss (it
        // buckets by shilling amount and needs the window to hold both sides). Groups already shown are skipped.
        val seen = amountBased.flatMap { grp -> grp.orders.mapNotNull { it.id.ifBlank { null } } }.toSet()
        val byPayIn = orderById.values
            .filter { it.payInRef.isNotBlank() }
            .groupBy { it.payInRef }
            .filter { (_, g) -> g.count { it.status in DONE && it.payoutAmount > 0 } >= 2 && g.any { inRange(it.processTime ?: it.createdAt) } }
            .mapNotNull dup@{ (ref, g) ->
                val paid = g.filter { it.status in DONE && it.payoutAmount > 0 }.sortedBy { it.processTime ?: it.createdAt }
                if (paid.all { it.id in seen }) return@dup null          // already listed by the amount pass
                val head = paid.first()
                if (cust(head.sender) in providerKeys) return@dup null   // provider top-up, not a customer
                val pu = usd(head.price, head.currency)                  // dollars the customer actually paid
                DuplicateGroup(
                    sender = head.sender,
                    recipient = cust(head.recharge.ifBlank { head.sender }),
                    received = round2(pu), currency = "USD",
                    payoutAmount = head.payoutAmount, payoutCurrency = head.payoutCurrency,
                    count = paid.size, lostUsd = round2((paid.size - 1) * pu), recoveredUsd = 0.0,
                    orders = paid.map { o ->
                        DuplicateOrder(
                            id = o.id, createdAt = o.processTime ?: o.createdAt, status = o.status,
                            payoutRef = o.payoutRef, payInRef = ref, returnRef = "", returned = false,
                            received = usd(o.price, o.currency), receivedCurrency = "USD",
                            payoutAmount = o.payoutAmount, payoutCurrency = o.payoutCurrency)
                    })
            }
        (amountBased + byPayIn)
            .sortedByDescending { it.lostUsd + it.recoveredUsd * 0.001 }
    }

    fun summary(businessId: String, from: LocalDate, to: LocalDate): BusinessSummary = transaction {
        val txs = txIn(businessId, from, to)
        val paid = txs.filter { it.status in DONE }
        val sims = Sims.selectAll().where { Sims.businessId eq businessId }
            .map { SimDto(it[Sims.id], it[Sims.simNo], it[Sims.service], it[Sims.balance], it[Sims.enabled]) }
        BusinessSummary(
            from = from.toString(), to = to.toString(),
            sales = paid.sumOf { it.usdValue() },
            // Registered customers (same list as the Customers tab); senders in the period are reported separately.
            customers = Customers.selectAll().where { Customers.businessId eq businessId }.count().toInt(),
            activeCustomers = txs.map { it.sender }.distinct().size,
            counts = txs.groupingBy { it.status }.eachCount(),
            resellerBalance = sims.filter { it.enabled }.sumOf { it.balance },
            sims = sims,
            dailySales = paid.groupBy { localDate(it.createdAt).toString() }.toSortedMap()
                .map { (d, l) -> DayAmount(d, l.sumOf { it.usdValue() }, l.size) },
            // Order sizes (in $) — which amounts customers exchange most.
            topPackages = paid.groupBy { v -> val u = v.usdValue(); when { u < 10 -> "Under $10"; u < 50 -> "$10 – $49"; u < 100 -> "$50 – $99"; u < 200 -> "$100 – $199"; else -> "$200 and more" } }
                .map { (s, l) -> DayAmount(s, l.sumOf { it.usdValue() }, l.size) }.sortedByDescending { it.count },
            statusAmounts = txs.groupBy { it.status }.mapValues { (_, l) -> l.sumOf { it.usdValue() } },
            flow = flowOf(txs),
            customerStats = txs.groupBy { it.sender }.map { (sender, l) ->
                CustomerStat(
                    sender = sender,
                    recharge = l.map { it.recharge }.filter { it.isNotBlank() }.distinct().joinToString(", "),
                    bundles = "",
                    count = l.size,
                    total = l.filter { it.status in DONE }.sumOf { it.usdValue() },
                    usdIn = l.filter { it.status in DONE }.sumOf { it.usdIn() },
                    slshIn = l.filter { it.status in DONE }.sumOf { it.slshIn() },
                    successful = l.count { it.status in DONE },
                    unsuccessful = l.count { it.status in FAILED },
                    pending = l.count { it.status in WAITING },
                    lastAt = l.maxOf { it.createdAt }
                )
            }.sortedByDescending { it.total }
        )
    }

    /** Sales of every business in a period, best first. */
    fun salesByBusiness(from: LocalDate, to: LocalDate): List<BusinessSales> {
        val list = businesses()
        return transaction {
            list.map { b ->
                val txs = txIn(b.id, from, to)
                BusinessSales(
                    id = b.id, name = b.name, state = b.state,
                    sales = txs.filter { it.status in DONE }.sumOf { it.usdValue() },
                    transfers = txs.size,
                    customers = txs.map { it.sender }.distinct().size,
                    usdIn = txs.filter { it.status in DONE }.sumOf { it.usdIn() },
                    slshIn = txs.filter { it.status in DONE }.sumOf { it.slshIn() },
                    successful = txs.count { it.status in DONE },
                    unsuccessful = txs.count { it.status in FAILED },
                    pending = txs.count { it.status in WAITING }
                )
            }.sortedByDescending { it.sales }
        }
    }

    fun transactions(businessId: String, from: LocalDate, to: LocalDate, status: String?, q: String?): List<TxDto> = transaction {
        txIn(businessId, from, to)
            .filter { status.isNullOrBlank() || status == "All" || it.status == status }
            .filter { t -> q.isNullOrBlank() || listOf(t.sender, t.recharge, t.payoutRef, t.failureReason.orEmpty()).any { it.contains(q, true) } }
            .take(1000)
            .let { list ->
                val cat = Customers.selectAll().where { Customers.businessId eq businessId }.associate { it[Customers.phone] to it[Customers.category] }
                list.map { it.copy(category = cat[it.sender].orEmpty()) }
            }
    }

    /** Customers with what they exchanged: orders, $ and SLSH received, money kept in their wallet. */
    fun customers(businessId: String): List<Map<String, String?>> = transaction {
        val bySender = Transactions.selectAll().where { (Transactions.businessId eq businessId) and (Transactions.service eq EXCHANGE) }.map { it.toTx() }.groupBy { it.sender }
        Customers.selectAll().where { Customers.businessId eq businessId }.orderBy(Customers.createdAt, SortOrder.DESC).map { c ->
            val l = bySender[c[Customers.phone]].orEmpty()
            val done = l.filter { it.status in DONE }
            val held = l.filter { it.held() }
            mapOf(
                "name" to c[Customers.name], "phone" to c[Customers.phone], "recharge" to c[Customers.recharge], "category" to c[Customers.category],
                "status" to c[Customers.status], "orders" to l.size.toString(),
                "usd_in" to done.sumOf { it.usdIn() }.toString(), "slsh_in" to done.sumOf { it.slshIn() }.toString(),
                "usd_held" to held.sumOf { it.usdIn() }.toString(), "slsh_held" to held.sumOf { it.slshIn() }.toString(),
                "last_at" to l.maxOfOrNull { it.createdAt },
                // Rate this business gave the customer on their latest transferred orders (each business sets its own rates).
                "usd_rate" to done.filter { it.currency != "SLSH" && it.exchangeRate > 0 }.maxByOrNull { it.createdAt }?.exchangeRate?.toString(),
                "slsh_rate" to done.filter { it.currency == "SLSH" && it.exchangeRate > 0 }.maxByOrNull { it.createdAt }?.exchangeRate?.toString(), "created_at" to c[Customers.createdAt]
            )
        }
    }

    /** The phones' diagnostic log for one business, newest first. */
    fun appLogs(businessId: String): List<AppLogRow> = transaction {
        val names = Devices.selectAll().where { Devices.businessId eq businessId }.associate { it[Devices.id] to it[Devices.name] }
        AppLogs.selectAll().where { AppLogs.businessId eq businessId }.orderBy(AppLogs.at, SortOrder.DESC).limit(1000).map {
            AppLogRow(it[AppLogs.at], it[AppLogs.level], it[AppLogs.message], names[it[AppLogs.deviceId]] ?: it[AppLogs.deviceId].take(8))
        }
    }

    fun auditLog(businessId: String?): List<AuditRow> = transaction {
        val q = if (businessId != null) AuditLog.selectAll().where { AuditLog.businessId eq businessId } else AuditLog.selectAll()
        q.orderBy(AuditLog.at, SortOrder.DESC).limit(200).map {
            AuditRow(it[AuditLog.actor], it[AuditLog.action], it[AuditLog.businessId], it[AuditLog.detail], it[AuditLog.at])
        }
    }

    private fun sha256(s: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
