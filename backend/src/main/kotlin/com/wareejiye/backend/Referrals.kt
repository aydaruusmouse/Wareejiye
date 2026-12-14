package com.wareejiye.backend

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.transactions.transaction
import java.security.SecureRandom
import java.time.Instant
import java.time.temporal.ChronoUnit

/** A reward a business earned because a business it referred paid for the first time. */
object ReferralRewards : Table("referral_rewards") {
    val id = varchar("id", 64)
    val referrerId = varchar("referrer_id", 64).index()
    val friendId = varchar("friend_id", 64).uniqueIndex()     // one reward per referred business
    val amountUsd = double("amount_usd")
    val friendPaidUsd = double("friend_paid_usd")
    val createdAt = varchar("created_at", 40)
    override val primaryKey = PrimaryKey(id)
}

/** A business asks for its referral wallet to be sent to its ZAAD / eDahab; the admin sends it and marks it paid. */
object ReferralPayouts : Table("referral_payouts") {
    val id = varchar("id", 64)
    val businessId = varchar("business_id", 64).index()
    val amountUsd = double("amount_usd")
    val method = varchar("method", 16)            // ZAAD | eDahab
    val number = varchar("number", 32)
    val status = varchar("status", 16)            // requested | paid | rejected
    val reference = varchar("reference", 64).default("")
    val note = text("note").default("")
    val createdAt = varchar("created_at", 40)
    val doneAt = varchar("done_at", 40).default("")
    val doneBy = varchar("done_by", 64).default("")
    override val primaryKey = PrimaryKey(id)
}

@Serializable data class ReferralSettings(
    val enabled: Boolean = false,
    /** "fixed" = bonus_usd per friend, "percent" = bonus_percent of the friend's first payment. */
    @SerialName("bonus_type") val bonusType: String = "fixed",
    @SerialName("bonus_usd") val bonusUsd: Double = 5.0,
    @SerialName("bonus_percent") val bonusPercent: Double = 10.0,
    /** The friend's first payment must be at least this (USD) to earn the reward. */
    @SerialName("min_friend_payment_usd") val minFriendPaymentUsd: Double = 0.0,
    /** Extra subscription days the new business gets for signing up with a code. */
    @SerialName("friend_bonus_days") val friendBonusDays: Int = 0,
    /** Smallest wallet that can be withdrawn. */
    @SerialName("min_payout_usd") val minPayoutUsd: Double = 5.0,
    /** Max rewards per referrer per calendar month (0 = no limit). */
    @SerialName("max_per_month") val maxPerMonth: Int = 0
)

@Serializable data class ReferralFriend(val name: String, val joined: String, val status: String, val reward: Double)
@Serializable data class PayoutDto(
    val id: String, @SerialName("business_id") val businessId: String, @SerialName("business_name") val businessName: String,
    @SerialName("amount_usd") val amountUsd: Double, val method: String, val number: String, val status: String,
    val reference: String, val note: String, @SerialName("created_at") val createdAt: String, @SerialName("done_at") val doneAt: String
)
@Serializable data class MyReferral(
    val enabled: Boolean, val code: String, @SerialName("offer") val offer: String,
    @SerialName("wallet_usd") val walletUsd: Double, @SerialName("earned_usd") val earnedUsd: Double,
    @SerialName("min_payout_usd") val minPayoutUsd: Double,
    @SerialName("payout_method") val payoutMethod: String, @SerialName("payout_number") val payoutNumber: String,
    val friends: List<ReferralFriend>, val payouts: List<PayoutDto>
)
@Serializable data class ReferrerRow(
    @SerialName("business_id") val businessId: String, val name: String, val code: String,
    @SerialName("referred_by") val referredBy: String,
    val referred: Int, val converted: Int, @SerialName("earned_usd") val earnedUsd: Double,
    @SerialName("wallet_usd") val walletUsd: Double, @SerialName("paid_usd") val paidUsd: Double
)
@Serializable data class ReferralOverview(
    val settings: ReferralSettings, val referrers: List<ReferrerRow>, val payouts: List<PayoutDto>
)
@Serializable data class PayoutRequest(val method: String, val number: String)
@Serializable data class PayoutDecision(val reference: String = "", val note: String = "")

object Referral {
    private val rnd = SecureRandom()
    private const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"   // no 0/O/1/I/L

    private fun newCode(): String = "TT" + (1..5).map { ALPHABET[rnd.nextInt(ALPHABET.length)] }.joinToString("")

    /** Every business has a unique code (made once, never changes). Call inside a transaction. */
    fun ensureCodes() {
        val used = Businesses.selectAll().map { it[Businesses.referralCode] }.filter { it.isNotBlank() }.toMutableSet()
        Businesses.selectAll().filter { it[Businesses.referralCode].isBlank() }.forEach { row ->
            var c = newCode(); while (c in used) c = newCode(); used += c
            Businesses.update({ Businesses.id eq row[Businesses.id] }) { it[referralCode] = c }
        }
    }

    fun codeOwner(code: String): String? = code.trim().uppercase().takeIf { it.isNotBlank() }?.let { c ->
        Businesses.selectAll().where { Businesses.referralCode eq c }.firstOrNull()?.get(Businesses.id)
    }

    // ---------------- settings (admin)

    private const val KEY = "referral_settings"
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun settings(): ReferralSettings = transaction {
        Settings.selectAll().where { Settings.key eq KEY }.firstOrNull()?.get(Settings.value)
            ?.let { runCatching { json.decodeFromString(ReferralSettings.serializer(), it) }.getOrNull() } ?: ReferralSettings()
    }

    fun saveSettings(s: ReferralSettings, actor: String): ReferralSettings = transaction {
        val clean = s.copy(
            bonusType = if (s.bonusType == "percent") "percent" else "fixed",
            bonusUsd = s.bonusUsd.coerceIn(0.0, 10_000.0), bonusPercent = s.bonusPercent.coerceIn(0.0, 100.0),
            minFriendPaymentUsd = s.minFriendPaymentUsd.coerceAtLeast(0.0), friendBonusDays = s.friendBonusDays.coerceIn(0, 365),
            minPayoutUsd = s.minPayoutUsd.coerceAtLeast(0.0), maxPerMonth = s.maxPerMonth.coerceAtLeast(0)
        )
        Settings.upsert { it[key] = KEY; it[value] = json.encodeToString(ReferralSettings.serializer(), clean) }
        Portal.audit(actor, "settings.referral", null, json.encodeToString(ReferralSettings.serializer(), clean))
        clean
    }

    fun offerText(s: ReferralSettings): String = when {
        !s.enabled -> "Referral rewards are off right now"
        s.bonusType == "percent" -> "Earn ${fmt(s.bonusPercent)}% of each new business's first payment"
        else -> "Earn $${fmt(s.bonusUsd)} for each new business that pays"
    } + if (s.enabled && s.friendBonusDays > 0) " · they get ${s.friendBonusDays} extra days" else ""

    private fun fmt(v: Double) = if (v % 1.0 == 0.0) "%.0f".format(v) else "%.2f".format(v)

    // ---------------- the reward

    /** After a business's payment is added (inside a transaction): reward its referrer once, on its first qualifying payment. */
    fun onPaid(friendId: String, paidUsd: Double) {
        val s = settings()
        if (!s.enabled || paidUsd <= 0) return
        val friend = Businesses.selectAll().where { Businesses.id eq friendId }.firstOrNull() ?: return
        val referrerId = friend[Businesses.referredBy].takeIf { it.isNotBlank() && it != friendId } ?: return
        if (!ReferralRewards.selectAll().where { ReferralRewards.friendId eq friendId }.empty()) return
        if (paidUsd + 1e-9 < s.minFriendPaymentUsd) return
        val referrer = Businesses.selectAll().where { Businesses.id eq referrerId }.firstOrNull() ?: return
        if (referrer[Businesses.status] == "suspended") return
        if (s.maxPerMonth > 0) {
            val month = Instant.now().toString().take(7)
            val n = ReferralRewards.selectAll().where { ReferralRewards.referrerId eq referrerId }.count { it[ReferralRewards.createdAt].startsWith(month) }
            if (n >= s.maxPerMonth) return
        }
        val reward = Math.round((if (s.bonusType == "percent") paidUsd * s.bonusPercent / 100 else s.bonusUsd) * 100) / 100.0
        if (reward <= 0) return
        ReferralRewards.insert {
            it[id] = java.util.UUID.randomUUID().toString(); it[ReferralRewards.referrerId] = referrerId; it[ReferralRewards.friendId] = friendId
            it[amountUsd] = reward; it[friendPaidUsd] = paidUsd; it[createdAt] = Instant.now().toString()
        }
        Businesses.update({ Businesses.id eq referrerId }) { it[walletUsd] = referrer[Businesses.walletUsd] + reward }
        // The new business's welcome days.
        if (s.friendBonusDays > 0) {
            val base = maxOf(Instant.now(), runCatching { Instant.parse(friend[Businesses.expiresAt]) }.getOrDefault(Instant.now()))
            Businesses.update({ Businesses.id eq friendId }) { it[expiresAt] = base.plus(s.friendBonusDays.toLong(), ChronoUnit.DAYS).toString() }
        }
        Portal.audit("referral", "referral.reward", referrerId, "$$reward for ${friend[Businesses.name]} (paid $$paidUsd)")
    }

    // ---------------- the business (app)

    private fun payoutDto(r: ResultRow, names: Map<String, String>) = PayoutDto(
        r[ReferralPayouts.id], r[ReferralPayouts.businessId], names[r[ReferralPayouts.businessId]].orEmpty(), r[ReferralPayouts.amountUsd],
        r[ReferralPayouts.method], r[ReferralPayouts.number], r[ReferralPayouts.status], r[ReferralPayouts.reference],
        r[ReferralPayouts.note], r[ReferralPayouts.createdAt], r[ReferralPayouts.doneAt]
    )

    fun mine(businessId: String): MyReferral = transaction {
        ensureCodes()
        val s = settings()
        val b = Businesses.selectAll().where { Businesses.id eq businessId }.firstOrNull() ?: throw PortalError("Account not found")
        val rewards = ReferralRewards.selectAll().where { ReferralRewards.referrerId eq businessId }.associateBy { it[ReferralRewards.friendId] }
        val friends = Businesses.selectAll().where { Businesses.referredBy eq businessId }.orderBy(Businesses.createdAt, SortOrder.DESC).map { f ->
            val r = rewards[f[Businesses.id]]
            ReferralFriend(f[Businesses.name], f[Businesses.createdAt],
                when { r != null -> "rewarded"; f[Businesses.status] == "pending" -> "waiting approval"; else -> "waiting first payment" },
                r?.get(ReferralRewards.amountUsd) ?: 0.0)
        }
        val names = mapOf(businessId to b[Businesses.name])
        MyReferral(
            s.enabled, b[Businesses.referralCode], offerText(s), b[Businesses.walletUsd],
            rewards.values.sumOf { it[ReferralRewards.amountUsd] }, s.minPayoutUsd,
            b[Businesses.payoutMethod].ifBlank { "ZAAD" }, b[Businesses.payoutNumber].ifBlank { b[Businesses.phone] },
            friends,
            ReferralPayouts.selectAll().where { ReferralPayouts.businessId eq businessId }
                .orderBy(ReferralPayouts.createdAt, SortOrder.DESC).limit(50).map { payoutDto(it, names) }
        )
    }

    /** The whole wallet is held for the payout; it comes back if the admin rejects it. */
    fun requestPayout(businessId: String, r: PayoutRequest): MyReferral {
        transaction {
            val s = settings()
            val b = Businesses.selectAll().where { Businesses.id eq businessId }.firstOrNull() ?: throw PortalError("Account not found")
            val method = when (r.method.trim().lowercase()) { "zaad" -> "ZAAD"; "edahab" -> "eDahab"; else -> throw PortalError("Choose ZAAD or eDahab") }
            val number = r.number.filter(Char::isDigit).takeLast(9)
            if (number.length < 9) throw PortalError("Enter the full $method number")
            val amount = b[Businesses.walletUsd]
            if (amount <= 0) throw PortalError("Your wallet is empty")
            if (amount + 1e-9 < s.minPayoutUsd) throw PortalError("You can withdraw from $${fmt(s.minPayoutUsd)}")
            if (!ReferralPayouts.selectAll().where { (ReferralPayouts.businessId eq businessId) and (ReferralPayouts.status eq "requested") }.empty())
                throw PortalError("You already have a withdrawal waiting")
            ReferralPayouts.insert {
                it[id] = java.util.UUID.randomUUID().toString(); it[ReferralPayouts.businessId] = businessId; it[amountUsd] = amount
                it[ReferralPayouts.method] = method; it[ReferralPayouts.number] = number; it[status] = "requested"; it[createdAt] = Instant.now().toString()
            }
            Businesses.update({ Businesses.id eq businessId }) { it[walletUsd] = 0.0; it[payoutMethod] = method; it[payoutNumber] = number }
            Portal.audit("app", "referral.payout.request", businessId, "$$amount to $method $number")
        }
        return mine(businessId)
    }

    // ---------------- the admin

    fun overview(): ReferralOverview = transaction {
        ensureCodes()
        val all = Businesses.selectAll().toList()
        val names = all.associate { it[Businesses.id] to it[Businesses.name] }
        val rewards = ReferralRewards.selectAll().toList().groupBy { it[ReferralRewards.referrerId] }
        val payouts = ReferralPayouts.selectAll().orderBy(ReferralPayouts.createdAt, SortOrder.DESC).limit(500).toList()
        val paid = payouts.filter { it[ReferralPayouts.status] == "paid" }.groupBy { it[ReferralPayouts.businessId] }
        val referredBy = all.groupBy { it[Businesses.referredBy] }
        val rows = all.map { b ->
            val bid = b[Businesses.id]
            ReferrerRow(bid, b[Businesses.name], b[Businesses.referralCode], names[b[Businesses.referredBy]].orEmpty(),
                referredBy[bid].orEmpty().size, rewards[bid].orEmpty().size, rewards[bid].orEmpty().sumOf { it[ReferralRewards.amountUsd] },
                b[Businesses.walletUsd], paid[bid].orEmpty().sumOf { it[ReferralPayouts.amountUsd] })
        }.sortedWith(compareByDescending<ReferrerRow> { it.earnedUsd }.thenByDescending { it.referred }.thenBy { it.name })
        ReferralOverview(settings(), rows, payouts.map { payoutDto(it, names) })
    }

    fun decide(payoutId: String, paid: Boolean, d: PayoutDecision, actor: String): ReferralOverview {
        transaction {
            val p = ReferralPayouts.selectAll().where { ReferralPayouts.id eq payoutId }.firstOrNull() ?: throw PortalError("Withdrawal not found")
            if (p[ReferralPayouts.status] != "requested") throw PortalError("Already ${p[ReferralPayouts.status]}")
            if (paid && d.reference.trim().length < 4) throw PortalError("Enter the transaction ID (Tix) of the money you sent")
            ReferralPayouts.update({ ReferralPayouts.id eq payoutId }) {
                it[status] = if (paid) "paid" else "rejected"; it[reference] = d.reference.trim(); it[note] = d.note.trim()
                it[doneAt] = Instant.now().toString(); it[doneBy] = actor
            }
            val bid = p[ReferralPayouts.businessId]
            if (!paid) Businesses.selectAll().where { Businesses.id eq bid }.firstOrNull()?.let { b ->
                Businesses.update({ Businesses.id eq bid }) { it[walletUsd] = b[walletUsd] + p[ReferralPayouts.amountUsd] }
            }
            Portal.audit(actor, if (paid) "referral.payout.paid" else "referral.payout.rejected", bid,
                "$${p[ReferralPayouts.amountUsd]} ${p[ReferralPayouts.method]} ${p[ReferralPayouts.number]} ${d.reference}".trim())
        }
        return overview()
    }

    /** Admin sets/clears who referred a business (by code). Not allowed once the reward was given. */
    fun setReferrer(businessId: String, code: String, actor: String) = transaction {
        if (!ReferralRewards.selectAll().where { ReferralRewards.friendId eq businessId }.empty()) throw PortalError("The reward for this business was already given")
        val ref = if (code.isBlank()) "" else codeOwner(code) ?: throw PortalError("No business has the code ${code.uppercase()}")
        if (ref == businessId) throw PortalError("A business cannot refer itself")
        Businesses.update({ Businesses.id eq businessId }) { it[referredBy] = ref }
        Portal.audit(actor, "referral.set", businessId, code.uppercase())
    }
}
