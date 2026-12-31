package com.wareejiye.system

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.wareejiye.system.ussd.AccessibilityPermissionHelper
import com.wareejiye.system.ussd.UssdAccessibilityService

/** First screen after login: allow SMS, phone, notifications and the USSD accessibility service, then continue. */
class PermissionsActivity : AppCompatActivity() {

    private data class Item(val title: String, val sub: String, val perms: Array<String>)

    private val items = listOfNotNull(
        Item("SMS", "Read payment SMS and send customer SMS",
            arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS)),
        Item("Phone", "Dial the send-money USSD on the right SIM",
            arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE)),
        if (Build.VERSION.SDK_INT >= 33) Item("Notifications", "Show order and sending alerts",
            arrayOf(Manifest.permission.POST_NOTIFICATIONS)) else null,
    )
    private val buttons = mutableMapOf<String, MaterialButton>()
    private lateinit var accBtn: MaterialButton
    private var restrictedBtn: MaterialButton? = null
    /** Android 13+ blocks accessibility for apps installed from a file/link until "Allow restricted settings". */
    private fun needsRestricted() = AccessibilityPermissionHelper.requiresRestrictedSettingsStep(this)

    private val launcher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(48), dp(24), dp(24))
            setBackgroundColor(getColor(R.color.hage_bg))
        }
        root.addView(TextView(this).apply {
            text = "Allow permissions"; textSize = 22f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.hage_on_surface))
        })
        root.addView(TextView(this).apply {
            text = "${Brand.name} needs these to read payments and pay customers back."; textSize = 14f
            setTextColor(getColor(R.color.hage_muted)); setPadding(0, dp(6), 0, dp(20))
        })
        fun row(title: String, sub: String, onAllow: () -> Unit): MaterialButton {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_card); setPadding(dp(16), dp(12), dp(12), dp(12))
            }
            val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            t.addView(TextView(this).apply { text = title; textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD); setTextColor(getColor(R.color.hage_on_surface)) })
            t.addView(TextView(this).apply { text = sub; textSize = 12f; setTextColor(getColor(R.color.hage_muted)) })
            r.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
            val b = MaterialButton(this).apply { isAllCaps = false; setOnClickListener { onAllow() } }
            r.addView(b, LinearLayout.LayoutParams(-2, dp(40)))
            root.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
            return b
        }
        items.forEach { it -> buttons[it.title] = row(it.title, it.sub) { launcher.launch(it.perms) } }
        // Sideloaded APK on Android 13+: guided steps — open Accessibility (Android says "denied"), come back,
        // open App info → ⋮ → Allow restricted settings, come back, then turn Accessibility ON.
        if (needsRestricted() || AccessibilityPermissionHelper.isSideloadedInstall(this) && Build.VERSION.SDK_INT >= 33)
            restrictedBtn = row("Restricted settings", "Needed on Android 13+ for apps installed outside Play Store") {
                AccessibilityPermissionHelper.promptEnable(this)
            }
        accBtn = row("Accessibility service", "Reads and answers the USSD screens automatically") {
            AccessibilityPermissionHelper.promptEnable(this)
        }
        root.addView(MaterialButton(this).apply {
            text = "Continue"; isAllCaps = false
            setOnClickListener { finishToApp() }
        }, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(16) })
        root.addView(TextView(this).apply {
            text = "Need help? Contact support"; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(getColor(R.color.hage_primary)); setPadding(0, dp(14), 0, dp(8))
            setOnClickListener { com.wareejiye.system.ui.more.SupportDialog.show(this@PermissionsActivity) }
        }, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        AccessibilityPermissionHelper.onHostResume(this)   // moves the guide to its next step
        refresh()
    }

    private fun refresh() {
        items.forEach { i ->
            val ok = i.perms.all { granted(this, it) }
            buttons[i.title]?.apply { text = if (ok) "Allowed ✓" else "Allow"; isEnabled = !ok }
        }
        val acc = UssdAccessibilityService.isEnabled(this)
        val restrictedOk = acc || !needsRestricted()
        restrictedBtn?.apply { text = if (restrictedOk) "Allowed ✓" else "Allow"; isEnabled = !restrictedOk }
        accBtn.text = if (acc) "On ✓" else "Turn on"; accBtn.isEnabled = !acc
        accBtn.alpha = if (acc || restrictedOk) 1f else 0.55f   // greyed until restricted settings are allowed
    }

    private fun finishToApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    companion object {
        private fun granted(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

        /** True when every permission and the accessibility service are on. */
        fun allDone(ctx: Context): Boolean {
            val perms = mutableListOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS,
                Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE)
            if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
            return perms.all { granted(ctx, it) } && UssdAccessibilityService.isEnabled(ctx)
        }
    }
}
