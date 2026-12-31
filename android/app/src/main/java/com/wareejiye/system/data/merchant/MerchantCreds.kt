package com.wareejiye.system.data.merchant

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Encrypted store for the Telesom merchant-portal login the app uses to read the Activity Report
 * (source of truth for shilling payouts). Kept in its own encrypted file, separate from the ZAAD
 * PINs in [com.wareejiye.system.ussd.SecurePrefs].
 *
 * High security: values are encrypted with AES-256 (GCM values, SIV keys) under a master key held in
 * the Android hardware keystore, under a dedicated alias and backed by the device's StrongBox secure
 * element when the hardware has one (with a safe fallback when it does not). The password never leaves
 * this encrypted file — it is NEVER logged, shown or synced. The OTP is never stored at all: it is read
 * from the inbox and submitted straight away.
 *
 * Phase 1 uses the SHILLING login (currency 706): a payout to a customer leaves the merchant as a
 * DEBIT row in the shilling report, which is what confirms the "out" and detects doubles/returns.
 */
class MerchantCreds(context: Context) {

    private val prefs: SharedPreferences = openEncrypted(context.applicationContext)

    var username: String
        get() = prefs.getString(KEY_USER, "").orEmpty()
        set(v) = prefs.edit().putString(KEY_USER, v.trim()).apply()

    /** Never logged, never synced. */
    var password: String
        get() = prefs.getString(KEY_PASS, "").orEmpty()
        set(v) = prefs.edit().putString(KEY_PASS, v).apply()

    var baseUrl: String
        get() = prefs.getString(KEY_BASE, DEFAULT_BASE)?.ifBlank { DEFAULT_BASE } ?: DEFAULT_BASE
        set(v) = prefs.edit().putString(KEY_BASE, v.trim().ifBlank { DEFAULT_BASE }).apply()

    /** Login currency code for the report. Phase 1 confirms shilling ("out"), so SLSH (706). */
    var currency: String
        get() = prefs.getString(KEY_CUR, MerchantApi.SLSH)?.ifBlank { MerchantApi.SLSH } ?: MerchantApi.SLSH
        set(v) = prefs.edit().putString(KEY_CUR, v).apply()

    /** On → the Activity Report confirms shilling payouts and flags doubles/returns, not the SMS. */
    val isConfigured: Boolean get() = username.isNotBlank() && password.isNotBlank()

    fun save(username: String, password: String, currency: String, baseUrl: String? = null) {
        this.username = username
        this.password = password
        this.currency = currency
        if (baseUrl != null) this.baseUrl = baseUrl
    }

    fun clear() {
        prefs.edit().remove(KEY_USER).remove(KEY_PASS).remove(KEY_CUR).apply()
    }

    companion object {
        const val DEFAULT_BASE = "https://mymerchant.telesom.com"
        private const val FILE = "merchant_secure"
        private const val KEY_ALIAS = "wareejiye_merchant_master_key"
        private const val KEY_USER = "m_user"
        private const val KEY_PASS = "m_pass"
        private const val KEY_BASE = "m_base"
        private const val KEY_CUR = "m_cur"

        /**
         * Opens the encrypted store, preferring a StrongBox-backed master key and falling back to a
         * normal hardware-keystore key when StrongBox is absent. If the stored file cannot be opened
         * with either key (key lost / corrupt), it is dropped and recreated — the user re-enters the
         * login once rather than the app crashing on an unreadable secret.
         */
        private fun openEncrypted(ctx: Context): SharedPreferences {
            for (strongBox in booleanArrayOf(true, false)) {
                runCatching { return create(ctx, strongBox) }
            }
            runCatching { ctx.deleteSharedPreferences(FILE) }
            return runCatching { create(ctx, true) }.getOrElse { create(ctx, false) }
        }

        private fun create(ctx: Context, strongBox: Boolean): SharedPreferences {
            val key = MasterKey.Builder(ctx, KEY_ALIAS)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .apply { if (strongBox) setRequestStrongBoxBacked(true) }
                .build()
            return EncryptedSharedPreferences.create(
                ctx, FILE, key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
    }
}
