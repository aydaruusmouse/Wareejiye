package com.wareejiye.system.ussd

import android.content.Context
import java.security.MessageDigest

/** Local operator profile — no server login in v1. */
class OperatorPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var displayName: String
        get() = (prefs.getString(KEY_NAME, "Khalid") ?: "Khalid").let { if (it == "Operator") "Khalid" else it }
        set(v) = prefs.edit().putString(KEY_NAME, v).apply()

    var username: String
        get() = (prefs.getString(KEY_USERNAME, "634411977") ?: "634411977").let { if (it == "638860066") "634411977" else it }
        set(v) = prefs.edit().putString(KEY_USERNAME, v).apply()

    var role: String
        get() = prefs.getString(KEY_ROLE, "admin") ?: "admin"
        set(v) = prefs.edit().putString(KEY_ROLE, v).apply()

    var business: String
        get() = (prefs.getString(KEY_BUSINESS, DEFAULT_BUSINESS) ?: DEFAULT_BUSINESS)
            .let { if (it.equals("smartlink", true)) DEFAULT_BUSINESS else it }
        set(v) = prefs.edit().putString(KEY_BUSINESS, v).apply()

    /** Package service categories shown in the Package form (editable in Settings). */
    var serviceCategories: List<String>
        get() = prefs.getString(KEY_CATEGORIES, null)?.split("\n")?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: DEFAULT_CATEGORIES
        set(v) = prefs.edit().putString(KEY_CATEGORIES, v.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")).apply()

    var language: String
        get() = prefs.getString(KEY_LANG, "so") ?: "so"   // Somali (Somaliland) unless English was chosen
        set(v) = prefs.edit().putString(KEY_LANG, v).apply()

    fun verifyPassword(plain: String): Boolean {
        val stored = prefs.getString(KEY_PASSWORD_HASH, DEFAULT_HASH) ?: DEFAULT_HASH
        return hash(plain) == stored
    }

    fun changePassword(current: String, newPassword: String): Boolean {
        if (!verifyPassword(current)) return false
        prefs.edit().putString(KEY_PASSWORD_HASH, hash(newPassword)).apply()
        return true
    }

    private fun hash(plain: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(plain.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val DEFAULT_BUSINESS = "Wareejiye"
        private const val KEY_CATEGORIES = "service_categories"
        val DEFAULT_CATEGORIES = listOf("Casri Bundle", "Casri Bundle Monthly", "Unlimited", "Cupped Bundle")
        private const val PREFS = "hage_operator"
        private const val KEY_NAME = "name"
        private const val KEY_USERNAME = "username"
        private const val KEY_ROLE = "role"
        private const val KEY_BUSINESS = "business"
        private const val KEY_LANG = "lang"
        private const val KEY_PASSWORD_HASH = "password_hash"
        private val DEFAULT_HASH = MessageDigest.getInstance("SHA-256")
            .digest("admin123".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
