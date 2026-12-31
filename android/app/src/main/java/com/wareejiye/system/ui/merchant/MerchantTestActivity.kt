package com.wareejiye.system.ui.merchant

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.wareejiye.system.data.merchant.MerchantApi
import com.wareejiye.system.data.merchant.MerchantCreds
import com.wareejiye.system.data.merchant.MerchantOtp
import com.wareejiye.system.data.merchant.MerchantSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime

/**
 * A throwaway test screen for the mymerchant browserless API: log in on this phone's network, let
 * the app read the OTP from the inbox, then read the Activity Report and balance. It proves whether
 * the portal is reachable from the phone and the whole flow works, before we wire it into the app.
 *
 * Nothing here is persisted and the password/OTP are never logged.
 */
class MerchantTestActivity : AppCompatActivity() {
    private var api: MerchantApi? = null
    private lateinit var logView: TextView
    private lateinit var baseUrl: EditText
    private lateinit var username: EditText
    private lateinit var password: EditText
    private lateinit var otp: EditText
    private lateinit var currency: RadioGroup
    private var loginAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }

        fun label(t: String) = TextView(this).apply { text = t; setPadding(0, pad / 2, 0, 4) }
        fun input(hint: String, pwd: Boolean = false) = EditText(this).apply {
            this.hint = hint; setSingleLine()
            if (pwd) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        col.addView(TextView(this).apply { text = "mymerchant API test"; textSize = 20f; setPadding(0, 0, 0, pad) })
        baseUrl = input("https://mymerchant.telesom.com").apply { setText("https://mymerchant.telesom.com") }
        username = input("Username")
        password = input("Password", pwd = true)
        col.addView(label("Portal URL")); col.addView(baseUrl)
        col.addView(label("Username")); col.addView(username)
        col.addView(label("Password")); col.addView(password)

        col.addView(label("Wallet"))
        currency = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbUsd = RadioButton(this).apply { id = View.generateViewId(); text = "Dollar" }
        val rbSlsh = RadioButton(this).apply { id = View.generateViewId(); text = "Shilling" }
        currency.addView(rbUsd); currency.addView(rbSlsh); currency.check(rbUsd.id)
        col.addView(currency)

        fun button(t: String, onClick: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { onClick() } }
        col.addView(button("1 · Login") { doLogin(if (currency.checkedRadioButtonId == rbSlsh.id) MerchantApi.SLSH else MerchantApi.USD) })

        otp = input("OTP (auto-read from SMS, or type it)").apply { inputType = InputType.TYPE_CLASS_NUMBER }
        col.addView(label("OTP")); col.addView(otp)
        col.addView(button("2 · Submit OTP") { doOtp() })
        col.addView(button("3 · Read today's activity") { doActivity() })
        col.addView(button("Balance") { doBalance() })

        col.addView(TextView(this).apply { text = "Auto-confirm (shilling out)"; setPadding(0, pad, 0, 4); textSize = 16f })
        col.addView(button("Save these credentials for auto-confirm") { saveForAutoConfirm() })
        col.addView(button("Turn auto-confirm off") { turnOff() })

        logView = TextView(this).apply {
            setTextIsSelectable(true); textSize = 12f; typeface = android.graphics.Typeface.MONOSPACE
            setPadding(0, pad, 0, pad)
        }
        col.addView(logView)

        setContentView(ScrollView(this).apply { addView(col) })
        val on = MerchantCreds(this).isConfigured
        log("Ready. Enter the merchant credentials, pick the wallet, tap Login.")
        log(if (on) "Auto-confirm is ON — the app confirms shilling payouts from the report."
            else "Auto-confirm is OFF — still using the ZAAD SMS to confirm.")
    }

    /** Store the entered login (as SHILLING) so the background service confirms the "out" from the report. */
    private fun saveForAutoConfirm() {
        val u = username.text.toString().trim()
        val p = password.text.toString()
        if (u.isBlank() || p.isBlank()) { log("Enter username and password first"); return }
        MerchantCreds(this).save(u, p, MerchantApi.SLSH, baseUrl.text.toString().trim())
        MerchantSession.reset()
        log("Saved ✓ Auto-confirm is ON. The app will now confirm shilling payouts from the merchant report and flag doubles/returns.")
    }

    private fun turnOff() {
        MerchantCreds(this).clear()
        MerchantSession.reset()
        log("Auto-confirm is OFF — back to confirming from the ZAAD SMS.")
    }

    private fun log(msg: String) {
        android.util.Log.i("MerchantTest", msg)   // mirrored to logcat so a result survives leaving the screen
        runOnUiThread {
            logView.append((if (logView.text.isNotEmpty()) "\n" else "") +
                LocalTime.now().withNano(0).toString() + "  " + msg)
        }
    }

    /** Runs [block] off the main thread; reports any error to the log. */
    private fun bg(block: suspend () -> Unit) = lifecycleScope.launch {
        try { withContext(Dispatchers.IO) { block() } }
        catch (e: Exception) { log("ERROR: ${e.message}") }
    }

    private fun doLogin(currencyCode: String) {
        val u = username.text.toString().trim()
        val p = password.text.toString()
        if (u.isBlank() || p.isBlank()) { log("Enter username and password first"); return }
        val client = MerchantApi(baseUrl.text.toString().trim())
        api = client
        otp.setText("")                               // a new login needs a fresh code, not the last one
        loginAt = System.currentTimeMillis()
        log("Login… (${if (currencyCode == MerchantApi.SLSH) "Shilling" else "Dollar"})")
        bg {
            val r = client.login(u, p, currencyCode)
            when {
                !r.ok -> log("Login failed: ${r.error}")
                r.otpRequired -> { log("Logged in — OTP required. Session: ${client.sessionId?.take(6)}…"); autoReadOtp() }
                else -> log("Logged in — no OTP needed.")
            }
        }
    }

    /** Polls the inbox for the Telesom OTP for ~2 min and submits it automatically when it arrives. */
    private fun autoReadOtp() = lifecycleScope.launch {
        repeat(60) {
            if (api?.sessionId == null) return@launch
            // Only a code that arrived AFTER this login — never the previous wallet's OTP.
            val code = withContext(Dispatchers.IO) { MerchantOtp.fromInbox(this@MerchantTestActivity, System.currentTimeMillis() - loginAt) }
            if (code != null) {
                runOnUiThread { otp.setText(code) }
                log("OTP read from SMS — submitting…")
                doOtp(code)
                return@launch
            }
            delay(2_000)
        }
        log("No OTP SMS found automatically — type it and tap Submit OTP.")
    }

    private fun doOtp(code: String? = null) {
        val client = api ?: run { log("Login first"); return }
        val c = (code ?: otp.text.toString()).trim()
        if (!Regex("^\\d{4,8}$").matches(c)) { log("OTP must be 4–8 digits"); return }
        bg {
            val r = client.submitOtp(c)
            if (r.ok) log("OTP accepted ✓  Merchant: ${client.merchantName.ifBlank { "(name not returned)" }}")
            else log("OTP rejected: ${r.error}")
        }
    }

    private fun doActivity() {
        val client = api ?: run { log("Login first"); return }
        val today = LocalDate.now().toString()
        log("Activity report $today …")
        bg {
            val rows: JSONArray = client.activityReport(today, today)
            log("Got ${rows.length()} row(s):")
            for (i in 0 until rows.length()) {
                val r = rows.optJSONObject(i) ?: continue
                log("#${r.optString("TRANSFERID")}  ${r.optString("TRANSFERDATE")}  " +
                    "other=${r.optString("OTHERPARTYACCOUNT")}  D=${r.optString("DEBIT")} C=${r.optString("CREDIT")}  " +
                    r.optString("DESCRIPTION").take(60))
            }
            if (rows.length() == 0) log("(no rows today — try after a transaction, or widen the dates in code)")
        }
    }

    private fun doBalance() {
        val client = api ?: run { log("Login first"); return }
        bg {
            val res: JSONObject = client.balance()
            val accounts = res.optJSONArray("accounts") ?: JSONArray().put(res)
            for (i in 0 until accounts.length()) {
                val a = accounts.optJSONObject(i) ?: continue
                log("Balance: ${a.optString("currencySymbol")}${a.optString("currentBalance")}  (acct ${a.optString("accountId")})")
            }
        }
    }
}
