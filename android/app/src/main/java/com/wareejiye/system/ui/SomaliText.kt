package com.wareejiye.system.ui

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.textfield.TextInputLayout
import com.wareejiye.system.ussd.OperatorPrefs

/**
 * Somali UI text. Most screen text is written in English inside layouts and code, so instead of
 * a strings file per screen this swaps known English labels for Somali on every visible view
 * whenever the operator's language is "so". Add new labels to [WORDS] as screens change.
 */
object SomaliText {
    private val WORDS: Map<String, String> = mapOf(
        // Navigation
        "Home" to "Hoyga", "Orders" to "Dalabaad", "Customers" to "Macaamiil", "Packages" to "Xirmooyin",
        "More" to "Wax kale", "Transactions" to "Dhaqdhaqaaqyo", "Pre-Orders" to "Dalab hore",
        "Reports" to "Warbixino", "Invoices" to "Biilal", "SMS" to "Fariimo", "Devices & SIMs" to "Qalab & SIM",
        "Devices" to "Qalab", "SIM Routes" to "Waddooyinka SIM", "Settings" to "Dejinta", "Support" to "Taageero",
        "Profile" to "Astaan", "My Profile" to "Astaankayga", "Logout" to "Ka bax",
        "OVERVIEW" to "GUUD", "ORDERS" to "DALABAAD", "REPORTS" to "WARBIXINO", "BILLING" to "BIILASHA",
        "MESSAGING" to "FARIIMAHA", "SYSTEM" to "NIDAAMKA", "Dashboard" to "Guddiga",
        // Dashboard
        "Reseller balance" to "Haraaga iibiyaha", "Today" to "Maanta", "Yesterday" to "Shalay",
        "Last 7 days" to "7-dii maalmood ee la soo dhaafay", "This month" to "Bishan", "Last month" to "Bishii hore",
        "Pick a day or range…" to "Dooro maalin ama muddo…", "Sales" to "Iibka", "Pending" to "Sugaya",
        "Processing" to "Socda", "Unsuccessful" to "Ma guulaysan", "Invalid" to "Khaldan", "Blocked" to "Xannibay",
        "Successful" to "Guulaystay", "Transferred" to "La wareejiyay", "Refunded" to "La celiyay", "Exchange" to "Sarif", "Scheduled" to "La qorsheeyay", "All" to "Dhammaan",
        // Lists & cards
        "Sender" to "Diraha", "Recharge" to "Lambarka shubka", "Price" to "Qiimaha", "Service" to "Adeegga",
        "Package" to "Xirmo", "Auto send" to "Dir si toos ah", "Lookup" to "Raadi", "Status" to "Xaaladda",
        "Notes" to "Qoraal", "Balance" to "Haraaga", "Network" to "Shabakadda", "SIM PIN" to "PIN-ka SIM",
        "No records" to "Wax diiwaan ah ma jiro", "Not assigned" to "Lama qoondayn", "Active" to "Firfircoon",
        "Online" to "Khadka ku jira", "Offline" to "Khadka ka maqan", "Password" to "Furaha sirta",
        "Type" to "Nooca", "Battery" to "Batari", "Provider" to "Bixiye",
        "Filters below narrow today's payments." to "Shaandhooyinka hoose waxay soo koobayaan lacag-bixinta maanta.",
        // Forms & actions
        "Save" to "Kaydi", "Cancel" to "Jooji", "Edit" to "Wax ka beddel", "Delete" to "Tirtir",
        "Deactivate" to "Joogsii", "Unblock" to "Ka qaad xannibaadda", "Apply" to "Codso", "Search" to "Raadi",
        "Name" to "Magaca", "Sender phone" to "Lambarka diraha", "Recharge number" to "Lambarka shubka",
        "Provider (SIM)" to "Bixiye (SIM)", "Add customer" to "Ku dar macmiil", "Edit customer" to "Wax ka beddel macmiilka",
        "New order" to "Dalab cusub", "New pre-order" to "Dalab hore oo cusub", "Register SIM" to "Diiwaangeli SIM",
        "Edit SIM route" to "Wax ka beddel waddada SIM", "Register device" to "Diiwaangeli qalab",
        "Edit device" to "Wax ka beddel qalabka", "Re-send" to "Dib u dir", "Send now" to "Hadda dir",
        "Activity" to "Dhaqdhaqaaq", "Audit" to "Hubin", "Manage" to "Maaree", "Resolve" to "Xalli",
        "Change Password" to "Beddel furaha sirta", "Change password" to "Beddel furaha sirta"
    )

    private fun enabled(view: View) = OperatorPrefs(view.context).language == "so"

    /**
     * Somaliland Somali for every screen text, from assets/somali.tsv ("English<TAB>Somali" per line). That file is
     * built from tools/somali/Wareejiye-Somali.xlsx — edit the Excel, not this code. It overrides [WORDS].
     */
    private val ALL: Map<String, String> by lazy {
        val m = HashMap(WORDS)
        runCatching {
            com.wareejiye.system.HageApplication.instance.assets.open("somali.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.forEach { l -> val i = l.indexOf('\t'); if (i > 0) l.substring(i + 1).trim().takeIf { it.isNotEmpty() }?.let { m[l.substring(0, i).trim()] = it } }
            }
        }
        m
    }

    fun translate(text: String): String {
        ALL[text]?.let { return it }
        val trimmed = text.trim().trimEnd(' ', '▾')
        ALL[trimmed]?.let { return text.replace(trimmed, it) }
        if (text.startsWith("Hello, ")) return "Salaan, " + text.removePrefix("Hello, ")
        return text
    }

    /** Translates every TextView / hint under [root] (no-op unless Somali is selected). */
    fun apply(root: View) {
        if (!enabled(root)) return
        walk(root)
    }

    private fun walk(v: View) {
        when (v) {
            is TextInputLayout -> {
                v.hint?.toString()?.let { h -> translate(h).takeIf { it != h }?.let { v.hint = it } }
                v.placeholderText?.toString()?.let { p -> translate(p).takeIf { it != p }?.let { v.placeholderText = it } }
            }
            is TextView -> {
                val t = v.text?.toString().orEmpty()
                if (t.isNotEmpty()) translate(t).takeIf { it != t }?.let { v.text = it }
                v.hint?.toString()?.let { h -> translate(h).takeIf { it != h }?.let { v.hint = it } }
            }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }

    /** Re-translate whenever [root] lays out again, so text set later (live refresh) also changes. */
    fun keepTranslated(root: View) {
        if (!enabled(root)) return
        walk(root)
        root.viewTreeObserver.addOnGlobalLayoutListener { walk(root) }
    }

    fun translateMenu(menu: android.view.Menu, context: android.content.Context) {
        if (OperatorPrefs(context).language != "so") return
        for (i in 0 until menu.size()) {
            val item = menu.getItem(i)
            item.title?.toString()?.let { item.title = translate(it) }
            item.subMenu?.let { translateMenu(it, context) }
        }
    }
}
