package com.wareejiye.system.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "transactions")
data class TransactionEntity(
    @PrimaryKey val id: String,
    val business: String,
    val provider: String,
    val service: String,
    val sender: String,
    val recharge: String,
    val price: Double,
    val data: Double,
    val profit: Double,
    val channel: String,
    val account_no: String,
    val sim_no: String,
    val seller: String,
    val status: String,
    val process_time: String?,
    val created_at: String,
    val scheduled_at: String?,
    val activity_json: String,
    val audit_json: String,
    val sms_fingerprint: String?,
    val failure_reason: String?,
    /** Non-null keeps a Pending record out of Module B: [HOLD_AWAITING_ASSIGNMENT] or [HOLD_AUTO_SEND_OFF]. */
    val hold_reason: String? = null,
    /** Created as a pre-order (scheduled recharge) — kept after it executes so Pre-Orders can report outcomes. */
    @ColumnInfo(defaultValue = "0") val is_preorder: Boolean = false,
    /** Currency the customer paid in: "USD" or "SLSH" (from the payment SMS). */
    @ColumnInfo(defaultValue = "USD") val currency: String = "USD",
    /** Exchange orders ([SERVICE_EXCHANGE]): rate used, amount paid back to the sender and its currency, payout Tix. */
    @ColumnInfo(defaultValue = "0") val exchange_rate: Double = 0.0,
    @ColumnInfo(defaultValue = "0") val payout_amount: Double = 0.0,
    @ColumnInfo(defaultValue = "") val payout_currency: String = "",
    @ColumnInfo(defaultValue = "") val payout_ref: String = "",
    /** True once the real Telesom merchant report confirmed this order's money-in (Verified / Full merchant):
     *  the report confirmed a held SMS order's Tix, or the order originated from a report row. */
    @ColumnInfo(defaultValue = "0") val merchant_confirmed: Boolean = false
)

/** Service name of an exchange order: money received is paid back to the sender at the saved rate. */
const val SERVICE_EXCHANGE = "Exchange"
/** Exchange order whose money went out to the sender (ZAAD confirmed). */
const val STATUS_TRANSFERRED = "Transferred"

fun TransactionEntity.isExchange() = service == SERVICE_EXCHANGE

const val HOLD_AWAITING_ASSIGNMENT = "awaiting_assignment"
const val HOLD_AUTO_SEND_OFF = "auto_send_off"
/** Paid less than the package minimum — waits until the same number tops up. */
const val HOLD_TOPUP = "awaiting_topup"
/** Paid more than the package maximum — the money is kept on the customer's balance. */
const val HOLD_KEPT_BALANCE = "kept_as_balance"
/** Exchange payment no saved rate covers — waits until the operator adds a rate (Settings → Exchange). */
const val HOLD_NO_RATE = "no_exchange_rate"
/** Payout below the minimum transfer: kept in the customer's balance until they top up (or refunded). */
const val HOLD_BELOW_MIN = "below_minimum"
/** Waiting to be refunded to the sender from the receiving number. */
const val HOLD_REFUND = "refund_requested"
/** Merchant-online fraud guard: an incoming SMS order is held until the real Telesom merchant report
 *  confirms its Transfer Id (Tix). Keeps a possibly-fake SMS from ever triggering a payout. Cleared
 *  when the report confirms it; flips to a suspected-fake "Unsuccessful" if the report never does. */
const val HOLD_UNVERIFIED = "unverified"

/** A payout order created purely from a merchant-report row (no SMS backing it). It is NEVER paid
 *  automatically — it waits for the operator to approve ("Send now") or cancel it. This stops the
 *  report from originating a payout on its own (e.g. a whole day re-ingested when Online is switched on). */
const val HOLD_REPORT_REVIEW = "report_review"
const val STATUS_REFUNDED = "Refunded"

/** Operator must assign recharge number + bundle (new customer) or pick a service matching the amount (Invalid). */
fun TransactionEntity.needsAssignment() =
    status == "Invalid" || (status == "Pending" && hold_reason == HOLD_AWAITING_ASSIGNMENT)

@Entity(tableName = "customers")
data class CustomerEntity(
    @PrimaryKey val id: String,
    val phone: String,
    val recharge_number: String,
    val preferred_service: String,
    val preferred_provider: String,
    val name: String?,
    val created_at: String,
    val transaction_count: Int,
    @ColumnInfo(defaultValue = "Active") val status: String = "Active",
    @ColumnInfo(defaultValue = "") val notes: String = "",
    /** Money the customer has with us: excess payments and partial payments waiting for a top-up. */
    @ColumnInfo(defaultValue = "0") val balance: Double = 0.0,
    /** Phone of the customer who brought this customer (referral); blank = none. */
    @ColumnInfo(defaultValue = "") val referred_by: String = "",
    /** The referrer's bonus for this customer has been paid (once, on the first delivered order). */
    @ColumnInfo(defaultValue = "0") val referral_paid: Boolean = false
)

@Entity(tableName = "sim_routes")
data class SimRouteEntity(
    @PrimaryKey val id: String,
    val sim_no: String,
    val account_no: String,
    val network: String,
    val service: String,
    val balance: Double,
    val enabled: Boolean,
    val sim_pin: String,
    val device_id: String,
    val min_balance: Double,
    val subscription_id: Int = -1
)

@Entity(tableName = "sms_messages")
data class SmsMessageEntity(
    @PrimaryKey val id: String,
    val phone: String,
    val body: String,
    val direction: String,
    val sim_type: String,
    val timestamp: String,
    val processed: Boolean
)

@Entity(tableName = "sms_fingerprints")
data class SmsFingerprintEntity(
    @PrimaryKey val fingerprint: String,
    val created_at: String
)

@Entity(tableName = "blocked_customers")
data class BlockedCustomerEntity(
    @PrimaryKey val id: String,
    val phone: String,
    val reason: String,
    val blocked_at: String,
    val blocked_by: String
)

@Entity(tableName = "price_table")
data class PriceEntryEntity(
    @PrimaryKey val id: String,
    val amount: Double,
    val service: String,
    val provider: String,
    val data_cost: Double,
    val ussd_service_code: String = "",
    val enabled: Boolean = true,
    val auto_send: Boolean = true,
    @ColumnInfo(defaultValue = "smartlink") val business: String = "smartlink",
    /** Bundle value in USD taken from the reseller balance when this package is sent (cost = value ÷ reseller rate). */
    @ColumnInfo(defaultValue = "0") val bundle_value: Double = 0.0,
    /** Accepted payment range: below min → wait for top-up; above max → kept as balance. 0 = use the price / no maximum. */
    @ColumnInfo(defaultValue = "0") val min_amount: Double = 0.0,
    @ColumnInfo(defaultValue = "0") val max_amount: Double = 0.0
)

@Entity(tableName = "customer_packages")
data class CustomerPackageEntity(
    @PrimaryKey val id: String,
    val business: String,
    val provider: String,
    val service: String,
    val sender: String,
    val enabled: Boolean,
    val auto_send: Boolean,
    val price: Double,
    val data_cost: Double,
    val created_at: String
)

@Entity(tableName = "devices")
data class DeviceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val subtitle: String,
    val password: String,
    val device_type: String,
    val battery_percent: Int,
    val online: Boolean,
    val sim1: String,
    val sim2: String
)

@Entity(tableName = "invoices")
data class InvoiceEntity(
    @PrimaryKey val id: String,
    val reference: String,
    val title: String,
    val amount: Double,
    val status: String,
    val created_at: String,
    val due_date: String?,
    val paid_date: String?
)

/**
 * Every outgoing ZAAD payout we see on the phone ("… ayaad u dirtay …"), one row per Tix.
 * Built by sweeping the last 48 h of SMS ([PayoutLedger]): lets the operator review payouts and
 * catches a double send — the same recipient paid the same amount, same currency, under two Tix.
 */
@Entity(tableName = "payout_ledger")
data class PayoutLedgerEntity(
    @PrimaryKey val tix: String,
    /** Last 9 digits of the number that was paid. */
    val recipient: String,
    val amount: Double,
    /** "USD" or "SLSH". */
    val currency: String,
    /** ISO-8601, taken from the SMS. */
    val sent_at: String,
    val sms_id: String,
    /** The exchange order this payout settled, when its Tix is known. */
    val order_id: String? = null,
    /** Same recipient + amount + currency seen under 2+ Tix in the window — a likely double. */
    @ColumnInfo(defaultValue = "0") val is_double: Boolean = false,
    val created_at: String
)

/**
 * Every incoming payment SMS we see on the phone ("… ka heshay …" / EVC dollar received), one row per
 * payment. Built by [ReceiptLedger] from the same SMS the orders come from, but independent of them, so
 * the portal can count how many real payments a customer made and compare it to how many payouts went
 * out — the shilling sent twice while the dollar came in once is the loss.
 *
 * [ref] is the payment's own fingerprint ("txn:<Tix>" when the SMS carries a Tix, else "sha:…"), the
 * same key the order stores in `sms_fingerprint`, so a receipt links straight to its order.
 */
@Entity(tableName = "receipt_ledger")
data class ReceiptLedgerEntity(
    @PrimaryKey val ref: String,
    /** The incoming Tix, or "" when the SMS had none (e.g. a cross-network Soltelco transfer). */
    val tix: String,
    /** Last 9 digits of the number that paid. */
    val sender: String,
    val amount: Double,
    /** "USD" (898) or "SLSH" (222). */
    val currency: String,
    /** ISO-8601, taken from the SMS. */
    val received_at: String,
    val sms_id: String,
    /** The exchange order this payment created, once matched. */
    val order_id: String? = null,
    val created_at: String
)
