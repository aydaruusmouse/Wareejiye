package com.wareejiye.backend

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// ======================= Phone (business app) =======================

@Serializable
data class AppLoginRequest(val username: String, val password: String, @SerialName("device_name") val deviceName: String = "")

/** A new business signing up from the app. */
@Serializable
data class SignupRequest(
    @SerialName("business_name") val businessName: String = "",
    @SerialName("owner_name") val ownerName: String = "",
    val phone: String = "",
    val email: String = "",
    val password: String,
    @SerialName("device_name") val deviceName: String = "",
    @SerialName("referral_code") val referralCode: String = ""
)

/** What the phone needs to know about its account; cached so it works offline. */
@Serializable
data class AccountDto(
    @SerialName("business_id") val businessId: String,
    @SerialName("business_name") val businessName: String,
    val status: String,                       // active | suspended
    @SerialName("expires_at") val expiresAt: String,
    val plan: String,
    /** False when suspended or expired — the phone holds new bundle sends. */
    val allowed: Boolean,
    val message: String,
    @SerialName("owner_name") val ownerName: String = "",
    val phone: String = "",
    val username: String = "",
    @SerialName("payer_phones") val payerPhones: String = "",
    @SerialName("yearly_price") val yearlyPrice: Double = 0.0,
    @SerialName("max_devices") val maxDevices: Int = 1,
    @SerialName("grace_days") val graceDays: Int = 3,
    @SerialName("slsh_per_usd") val slshPerUsd: Double = 8500.0,
    @SerialName("bundle_mode") val bundleMode: String = "category",
    val renew: RenewInfo? = null,
    /** USSD steps set in the portal, by number type ("merchant" / "number") then key (steps_SLSH, steps_USD, bsteps_SLSH, bsteps_USD). */
    @SerialName("ussd_steps") val ussdSteps: Map<String, Map<String, List<String>>> = emptyMap(),
    @SerialName("ussd_steps_at") val ussdStepsAt: String = "",
    @SerialName("ussd_steps_show") val ussdStepsShow: Boolean = true,
    @SerialName("min_show") val minShow: Boolean = true,
    /** The business may open the Online setting (merchant login) and pick its money-in mode (SMS/Verified/Full). Admin-granted. */
    @SerialName("merchant_show") val merchantShow: Boolean = false,
    /** Operating modes the app's picker may offer, comma-joined subset of SMS,VERIFIED,FULL (admin allowlist). */
    @SerialName("allowed_modes") val allowedModes: String = "SMS,VERIFIED,FULL",
    @SerialName("support_phone") val supportPhone: String = "",
    @SerialName("support_whatsapp") val supportWhatsapp: String = "",
    @SerialName("support_email") val supportEmail: String = "",
    @SerialName("min_slsh") val minSlsh: Double = 0.0,
    @SerialName("min_usd") val minUsd: Double = 0.0,
    @SerialName("min_at") val minAt: String = "",
    /** Hold a received exchange order this many seconds before sending (0 = immediate). */
    @SerialName("send_delay_seconds") val sendDelaySeconds: Int = 0,
    /** Which exchange rates the app may set: "both" | "usd" (dollar) | "slsh" (shilling). */
    @SerialName("exchange_rates") val exchangeRates: String = "both"
)

@Serializable
data class UssdStepsDto(val steps: Map<String, Map<String, List<String>>>, @SerialName("updated_at") val updatedAt: String = "", val show: Boolean = true)

@Serializable
data class RenewOption(val label: String, val days: Int, val usd: Double, val slsh: Double)

@Serializable
data class RenewInfo(
    @SerialName("zaad_merchant") val zaadMerchant: String,
    @SerialName("edahab_merchant") val edahabMerchant: String,
    @SerialName("zaad_ussd") val zaadUssd: String,
    @SerialName("edahab_ussd") val edahabUssd: String,
    val options: List<RenewOption>,
    @SerialName("remind_days") val remindDays: Int = 5,
    @SerialName("remind_time") val remindTime: String = "09:00"
)

@Serializable
data class PaymentClaimRequest(
    val method: String, @SerialName("payer_phone") val payerPhone: String, val reference: String,
    val amount: Double = 0.0, val currency: String = "SLSH", val period: String = ""
)

@Serializable
data class AppLoginResponse(val token: String, val account: AccountDto, @SerialName("must_change_password") val mustChangePassword: Boolean)

@Serializable
data class TxDto(
    val id: String,
    val sender: String = "",
    val recharge: String = "",
    val service: String = "",
    val price: Double = 0.0,
    val data: Double = 0.0,
    val status: String = "",
    val provider: String = "",
    @SerialName("sim_no") val simNo: String = "",
    @SerialName("failure_reason") val failureReason: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("process_time") val processTime: String? = null,
    val currency: String = "USD",
    @SerialName("exchange_rate") val exchangeRate: Double = 0.0,
    @SerialName("payout_amount") val payoutAmount: Double = 0.0,
    @SerialName("payout_currency") val payoutCurrency: String = "",
    @SerialName("payout_ref") val payoutRef: String = "",
    @SerialName("hold_reason") val holdReason: String = "",
    @SerialName("pay_in_ref") val payInRef: String = "",
    /** True once the Telesom merchant report confirmed this order's money-in (Verified / Full merchant). */
    @SerialName("merchant_confirmed") val merchantConfirmed: Boolean = false,
    /** Sender's customer category (filled by the portal when listing orders; not sent by the phone). */
    val category: String = ""
)

/** One ZAAD payout from the app's payout ledger (every "… ayaad u dirtay …" SMS), one per Tix. */
@Serializable
data class AppPayoutDto(
    val tix: String = "",
    val recipient: String = "",
    val amount: Double = 0.0,
    val currency: String = "",
    @SerialName("sent_at") val sentAt: String = "",
    @SerialName("order_id") val orderId: String = ""
)

/** One incoming payment from the app's receipt ledger (every "… ka heshay …" SMS), one per payment. */
@Serializable
data class AppReceiptDto(
    val ref: String = "",
    val tix: String = "",
    val sender: String = "",
    val amount: Double = 0.0,
    val currency: String = "",
    @SerialName("received_at") val receivedAt: String = "",
    @SerialName("order_id") val orderId: String = ""
)

/** A set of paid orders that look like the same payout sent more than once (possible double-send). */
@Serializable
data class DuplicateGroup(
    val sender: String = "",
    val recipient: String = "",
    val received: Double = 0.0,
    val currency: String = "USD",
    @SerialName("payout_amount") val payoutAmount: Double = 0.0,
    @SerialName("payout_currency") val payoutCurrency: String = "",
    val count: Int = 0,
    /** Money likely lost = extra payouts that were never paid for and not returned, in USD. */
    @SerialName("lost_usd") val lostUsd: Double = 0.0,
    /** Money recovered = extra payouts the customer sent back, in USD. */
    @SerialName("recovered_usd") val recoveredUsd: Double = 0.0,
    val orders: List<DuplicateOrder> = emptyList()
)

@Serializable
data class DuplicateOrder(
    val id: String = "",
    /** The payout time. */
    @SerialName("created_at") val createdAt: String = "",
    val status: String = "",
    /** The payout (shilling-side) Tix. */
    @SerialName("payout_ref") val payoutRef: String = "",
    /** The received (dollar-side) Tix: same value on two payouts = the same payment paid twice; blank = orphan. */
    @SerialName("pay_in_ref") val payInRef: String = "",
    /** This extra payout was sent back by the customer (recovered, not lost). */
    val returned: Boolean = false,
    /** The Tix of the return SMS that brought this payout back; blank unless returned. */
    @SerialName("return_ref") val returnRef: String = "",
    /** The money received for this payout (0 = orphan: a payout with no matching pay-in). */
    val received: Double = 0.0,
    @SerialName("received_currency") val receivedCurrency: String = "",
    @SerialName("payout_amount") val payoutAmount: Double = 0.0,
    @SerialName("payout_currency") val payoutCurrency: String = ""
)

@Serializable
data class CustomerDto(
    val id: String,
    val phone: String = "",
    val name: String? = null,
    @SerialName("recharge_number") val recharge: String = "",
    val status: String = "Active",
    val notes: String = "",
    @SerialName("created_at") val createdAt: String = "",
    val category: String = ""
)

@Serializable
data class CustomerPackageDto(
    val id: String,
    val sender: String = "",
    val service: String = "",
    val provider: String = "",
    val price: Double = 0.0,
    @SerialName("data_cost") val dataCost: Double = 0.0,
    val enabled: Boolean = true,
    @SerialName("auto_send") val autoSend: Boolean = true
)

@Serializable
data class PackageDto(
    val id: String,
    val service: String = "",
    val provider: String = "",
    val amount: Double = 0.0,
    @SerialName("data_cost") val dataCost: Double = 0.0,
    @SerialName("ussd_service_code") val ussd: String = "",
    val enabled: Boolean = true,
    @SerialName("auto_send") val autoSend: Boolean = true
)

/** SIM routes without the PIN. */
@Serializable
data class SimDto(
    val id: String,
    @SerialName("sim_no") val simNo: String = "",
    val service: String = "",
    val balance: Double = 0.0,
    val enabled: Boolean = true
)

@Serializable
data class SyncRequest(
    @SerialName("app_version") val appVersion: String = "",
    val transactions: List<TxDto> = emptyList(),
    val payouts: List<AppPayoutDto> = emptyList(),
    val receipts: List<AppReceiptDto> = emptyList(),
    /** Top-up provider numbers — excluded from double-send detection. */
    val providers: List<String> = emptyList(),
    val customers: List<CustomerDto> = emptyList(),
    @SerialName("customer_packages") val customerPackages: List<CustomerPackageDto> = emptyList(),
    val packages: List<PackageDto> = emptyList(),
    val sims: List<SimDto> = emptyList(),
    @SerialName("slsh_per_usd") val slshPerUsd: Double = 0.0,
    /** Diagnostic log lines (the phone's last ~300); stored once each by id. */
    val logs: List<AppLogDto> = emptyList()
)

@Serializable
data class AppLogDto(val id: String = "", val at: String = "", val level: String = "", val message: String = "")

@Serializable
data class AppLogRow(val at: String, val level: String, val message: String, val phone: String)

@Serializable
data class SyncResponse(val ok: Boolean, val account: AccountDto)

/** Your payment-collector phone forwards ZAAD/EVC "received money" SMS here. */
@Serializable
data class CollectorSmsRequest(val from: String, val body: String, @SerialName("received_at") val receivedAt: String = "")

@Serializable
data class CollectorSmsResponse(val recorded: Boolean, val matched: Boolean, val message: String)

// ======================= Admin portal =======================

@Serializable
data class LoginRequest(val username: String, val password: String, val code: String = "")

@Serializable
data class LoginResponse(val token: String, val name: String, val role: String)

@Serializable
data class PlanDto(
    val id: String = "",
    val name: String,
    @SerialName("yearly_price") val yearlyPrice: Double,
    @SerialName("max_devices") val maxDevices: Int = 1
)

@Serializable
data class BusinessRow(
    val id: String,
    val name: String,
    @SerialName("owner_name") val ownerName: String,
    val phone: String,
    @SerialName("payer_phones") val payerPhones: String,
    @SerialName("plan_id") val planId: String,
    val email: String = "",
    @SerialName("plan_name") val planName: String,
    @SerialName("yearly_price") val yearlyPrice: Double,
    val status: String,
    /** active | expiring | expired | suspended */
    val state: String,
    @SerialName("expires_at") val expiresAt: String,
    @SerialName("days_left") val daysLeft: Long,
    val username: String,
    val devices: Int,
    @SerialName("last_sync") val lastSync: String?,
    val online: Boolean,
    val notes: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("billed_usd") val billedUsd: Double = 0.0,
    @SerialName("paid_usd") val paidUsd: Double = 0.0,
    /** billed − paid: above 0 = outstanding (owes), below 0 = paid in advance (credit). */
    @SerialName("balance_usd") val balanceUsd: Double = 0.0,
    @SerialName("portal_access") val portalAccess: Boolean = false,
    @SerialName("bundle_mode") val bundleMode: String = "category",
    @SerialName("steps_visible") val stepsVisible: Boolean = true,
    @SerialName("min_visible") val minVisible: Boolean = true,
    @SerialName("merchant_visible") val merchantVisible: Boolean = false,
    @SerialName("allowed_modes") val allowedModes: String = "SMS,VERIFIED,FULL",
    @SerialName("min_slsh") val minSlsh: Double = 0.0,
    @SerialName("min_usd") val minUsd: Double = 0.0,
    @SerialName("min_at") val minAt: String = "",
    @SerialName("send_delay_seconds") val sendDelaySeconds: Int = 0,
    @SerialName("exchange_rates") val exchangeRates: String = "both"
)

@Serializable
data class ChargeRequest(@SerialName("amount_usd") val amountUsd: Double? = null, val note: String = "")

@Serializable
data class BusinessRequest(
    val name: String,
    @SerialName("owner_name") val ownerName: String = "",
    val phone: String = "",
    @SerialName("payer_phones") val payerPhones: String = "",
    @SerialName("plan_id") val planId: String,
    val username: String = "",
    @SerialName("trial_days") val trialDays: Int = 0,
    val notes: String = "",
    val email: String = "",
    /** Optional new expiry date (yyyy-MM-dd, end of that day); blank = unchanged. */
    @SerialName("expires_on") val expiresOn: String = "",
    /** category | amount | both; blank = unchanged (category for a new business). */
    @SerialName("bundle_mode") val bundleMode: String = "",
    /** "show" | "hide"; blank = unchanged. */
    @SerialName("steps_visible") val stepsVisible: String = "",
    /** "show" | "hide"; blank = unchanged. */
    @SerialName("min_visible") val minVisible: String = "",
    /** "show" | "hide"; blank = unchanged — lets the business use the Online/merchant setting + mode choice. */
    @SerialName("merchant_visible") val merchantVisible: String = "",
    /** Comma-joined subset of SMS,VERIFIED,FULL the business may pick; blank = unchanged. */
    @SerialName("allowed_modes") val allowedModes: String = "",
    /** Minimum received (null = unchanged). */
    @SerialName("min_slsh") val minSlsh: Double? = null,
    @SerialName("min_usd") val minUsd: Double? = null,
    /** Seconds to hold a received order before sending (null = unchanged). */
    @SerialName("send_delay_seconds") val sendDelaySeconds: Int? = null,
    /** Which exchange rates the app may set: "both" | "usd" | "slsh"; blank/null = unchanged. */
    @SerialName("exchange_rates") val exchangeRates: String? = null
)

/** Shown once after create / reset. */
@Serializable
data class Credentials(val username: String, val password: String)

@Serializable
data class CreatedBusiness(val business: BusinessRow, val credentials: Credentials)

@Serializable
data class DeviceRow(
    val id: String,
    val name: String,
    @SerialName("app_version") val appVersion: String,
    @SerialName("last_sync") val lastSync: String?,
    val revoked: Boolean,
    @SerialName("created_at") val createdAt: String
)

@Serializable
data class PaymentRow(
    val id: String,
    @SerialName("business_id") val businessId: String?,
    @SerialName("business_name") val businessName: String?,
    val amount: Double,
    val currency: String,
    val method: String,
    val source: String,
    @SerialName("payer_phone") val payerPhone: String,
    val reference: String,
    @SerialName("days_added") val daysAdded: Int,
    val note: String,
    @SerialName("recorded_by") val recordedBy: String,
    @SerialName("paid_at") val paidAt: String
)

@Serializable
data class PaymentRequest(
    @SerialName("business_id") val businessId: String,
    val amount: Double,
    val currency: String = "USD",
    val method: String = "Cash",
    val reference: String = "",
    val note: String = "",
    /** Optional override; otherwise days = amount / yearly price × 365. */
    @SerialName("days_added") val daysAdded: Int? = null
)

@Serializable
data class AssignPaymentRequest(@SerialName("business_id") val businessId: String)

@Serializable
data class AuditRow(val actor: String, val action: String, @SerialName("business_id") val businessId: String?, val detail: String, val at: String)

@Serializable
data class Overview(
    val businesses: Int,
    val active: Int,
    val expiring: Int,
    val expired: Int,
    val suspended: Int,
    val pending: Int = 0,
    @SerialName("phones_online") val phonesOnline: Int,
    @SerialName("income_month") val incomeMonth: Double,
    @SerialName("income_year") val incomeYear: Double,
    @SerialName("unassigned_payments") val unassignedPayments: Int,
    @SerialName("transfers_today") val transfersToday: Int,
    @SerialName("success_rate_today") val successRateToday: Int,
    @SerialName("expiring_soon") val expiringSoon: List<BusinessRow>,
    @SerialName("recent_payments") val recentPayments: List<PaymentRow>,
    @SerialName("collector_key") val collectorKey: String,
    @SerialName("usd_in_today") val usdInToday: Double = 0.0,
    @SerialName("slsh_in_today") val slshInToday: Double = 0.0,
    @SerialName("usd_out_today") val usdOutToday: Double = 0.0,
    @SerialName("slsh_out_today") val slshOutToday: Double = 0.0,
    @SerialName("waiting_now") val waitingNow: Int = 0
)

@Serializable
data class BusinessSummary(
    val from: String,
    val to: String,
    val sales: Double,
    val customers: Int,
    @SerialName("active_customers") val activeCustomers: Int = 0,
    val counts: Map<String, Int>,
    @SerialName("reseller_balance") val resellerBalance: Double,
    val sims: List<SimDto>,
    @SerialName("daily_sales") val dailySales: List<DayAmount>,
    @SerialName("top_packages") val topPackages: List<DayAmount>,
    @SerialName("status_amounts") val statusAmounts: Map<String, Double> = emptyMap(),
    @SerialName("customer_stats") val customerStats: List<CustomerStat> = emptyList(),
    val flow: ExchangeFlow = ExchangeFlow()
)

/** Money that came in and went out through exchange orders in a period. */
@Serializable
data class ExchangeFlow(
    @SerialName("usd_in") val usdIn: Double = 0.0,
    @SerialName("slsh_in") val slshIn: Double = 0.0,
    @SerialName("usd_out") val usdOut: Double = 0.0,
    @SerialName("slsh_out") val slshOut: Double = 0.0,
    @SerialName("usd_held") val usdHeld: Double = 0.0,
    @SerialName("slsh_held") val slshHeld: Double = 0.0,
    @SerialName("usd_refunded") val usdRefunded: Double = 0.0,
    @SerialName("slsh_refunded") val slshRefunded: Double = 0.0,
    @SerialName("avg_buy_rate") val avgBuyRate: Double = 0.0,
    @SerialName("avg_sell_rate") val avgSellRate: Double = 0.0
)

/** One customer (sender) of a business in a period: what they bought and how the transfers went. */
@Serializable
data class CustomerStat(
    val sender: String,
    val recharge: String,
    val bundles: String,
    val count: Int,
    val total: Double,
    @SerialName("usd_in") val usdIn: Double = 0.0,
    @SerialName("slsh_in") val slshIn: Double = 0.0,
    val successful: Int,
    val unsuccessful: Int,
    val pending: Int,
    @SerialName("last_at") val lastAt: String
)

/** Sales of one business in a period (portal dashboard table). */
@Serializable
data class BusinessSales(
    val id: String,
    val name: String,
    val state: String,
    val sales: Double,
    val transfers: Int,
    val customers: Int,
    @SerialName("usd_in") val usdIn: Double = 0.0,
    @SerialName("slsh_in") val slshIn: Double = 0.0,
    val successful: Int,
    val unsuccessful: Int,
    val pending: Int
)

@Serializable
data class DayAmount(val day: String, val amount: Double, val count: Int)

@Serializable
data class ChangePasswordRequest(val current: String, val new: String)
