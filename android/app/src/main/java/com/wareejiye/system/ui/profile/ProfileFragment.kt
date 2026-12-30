package com.wareejiye.system.ui.profile

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.wareejiye.system.HageApplication
import com.wareejiye.system.MainActivity
import com.wareejiye.system.R
import com.wareejiye.system.data.BackendSync
import com.wareejiye.system.databinding.FragmentProfileBinding
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Business profile from the cloud account (cached on the phone, so it also shows offline). */
class ProfileFragment : Fragment(R.layout.fragment_profile) {
    private var _b: FragmentProfileBinding? = null
    private val b get() = _b!!

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _b = FragmentProfileBinding.bind(view)
        render()
        b.btnSync.setOnClickListener {
            b.btnSync.isEnabled = false; b.btnSync.text = "Syncing…"
            viewLifecycleOwner.lifecycleScope.launch {
                val err = BackendSync.sync(requireContext(), (requireActivity().application as HageApplication).db)
                _b ?: return@launch
                b.btnSync.isEnabled = true; b.btnSync.text = "Sync now"
                Toast.makeText(requireContext(), err?.let { "Sync failed: $it" } ?: "Synced with the cloud", Toast.LENGTH_LONG).show()
                render()
            }
        }
        b.btnChangePassword.setOnClickListener { askChangePassword() }
        b.btnRenew.setOnClickListener { startActivity(android.content.Intent(requireContext(), com.wareejiye.system.RenewActivity::class.java)) }
        b.btnLogout.visibility = View.GONE
        // Fresh account from the portal every time the page opens (subscription, plan, contact…); cached copy shows meanwhile.
        if (BackendSync.isSignedIn(requireContext())) viewLifecycleOwner.lifecycleScope.launch {
            runCatching { BackendSync.sync(requireContext(), (requireActivity().application as HageApplication).db) }
            if (_b != null) render()
        }
    }

    private fun render() {
        val ctx = requireContext()
        val a = BackendSync.account(ctx)
        val name = a?.ownerName?.ifBlank { null } ?: a?.businessName?.ifBlank { null }
            ?: if (BackendSync.collectorEnabled(ctx)) "Payment collector" else "Wareejiye account"
        b.textName.text = name
        b.textAvatar.text = name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }
        b.textOwner.text = a?.phone.orEmpty()
        b.textOwner.visibility = if (a?.phone.isNullOrBlank()) View.GONE else View.VISIBLE

        val (label, fg, bg) = when {
            a == null -> Triple("Collector mode", R.color.brand_plum, R.color.hage_surface)
            a.status == "suspended" -> Triple("Suspended", R.color.status_failed, R.color.status_failed_bg)
            a.status == "pending" -> Triple("Pending approval", R.color.status_processing, R.color.status_processing_bg)
            !a.allowed -> Triple("Expired", R.color.status_failed, R.color.status_failed_bg)
            a.daysLeft <= 14 -> Triple("Expiring soon", R.color.status_pending, R.color.status_pending_bg)
            else -> Triple("Active", R.color.status_success, R.color.status_success_bg)
        }
        b.textStatus.text = "●  $label"
        b.textStatus.setTextColor(ContextCompat.getColor(ctx, fg))
        b.textStatus.background.mutate().setTint(ContextCompat.getColor(ctx, bg))

        b.statDays.text = a?.let { maxOf(0, it.daysLeft).toString() } ?: "—"
        b.statPlan.text = a?.plan?.ifBlank { null } ?: "—"
        b.statPhones.text = a?.maxDevices?.toString() ?: "—"

        fill(b.boxBusiness, listOf(
            "Business" to (a?.businessName ?: ""),
            "Owner" to (a?.ownerName ?: ""),
            "Contact phone" to (a?.phone ?: ""),
            "Pays from" to (a?.payerPhones ?: ""),
            "App username" to (a?.username ?: ""),
        ))
        fill(b.boxSubscription, listOf(
            "Status" to (a?.message ?: ""),
            "Plan" to (a?.plan ?: ""),
            "Yearly price" to (a?.let { if (it.yearlyPrice > 0) "$" + "%,.2f".format(it.yearlyPrice) else "" } ?: ""),
            "Phones allowed" to (a?.maxDevices?.toString() ?: ""),
            "Expires" to (a?.expiresAt?.let { fmtDate(it) } ?: ""),
            "Grace after expiry" to (a?.let { "${it.graceDays} day(s)" } ?: ""),
        ))
        fill(b.boxSync, listOf(
            "App version" to com.wareejiye.system.BuildConfig.VERSION_NAME,
            "Last sync" to (BackendSync.lastOk(ctx)?.let { com.wareejiye.system.ui.formatTime(it) } ?: "Not yet"),
            "Last error" to (BackendSync.lastError(ctx) ?: ""),
        ))
        b.btnSync.visibility = if (a == null) View.GONE else View.VISIBLE
        b.btnChangePassword.visibility = b.btnSync.visibility; b.labelSecurity.visibility = b.btnSync.visibility
        b.btnRenew.visibility = b.btnSync.visibility
    }

    private fun fmtDate(iso: String) = runCatching {
        DateTimeFormatter.ofPattern("d MMM yyyy").withZone(ZoneId.systemDefault()).format(Instant.parse(iso))
    }.getOrDefault(iso)

    /** One label/value row per entry, with thin dividers between rows. */
    private fun fill(box: LinearLayout, rows: List<Pair<String, String>>) {
        box.removeAllViews()
        val ctx = box.context
        val dp = resources.displayMetrics.density
        rows.filter { it.second.isNotBlank() || it.first != "Last error" }.forEachIndexed { i, (label, value) ->
            if (i > 0) box.addView(View(ctx).apply {
                setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_card_stroke))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
            })
            box.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (14 * dp).toInt(), 0, (14 * dp).toInt())
                addView(TextView(ctx).apply {
                    text = label; textSize = 14f
                    setTextColor(ContextCompat.getColor(ctx, R.color.hage_muted))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(TextView(ctx).apply {
                    text = value.ifBlank { "—" }; textSize = 14f; gravity = Gravity.END
                    setTextColor(if (label == "Last error") ContextCompat.getColor(ctx, R.color.status_failed) else ContextCompat.getColor(ctx, R.color.hage_on_surface))
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f)
                })
            })
        }
        if (box.childCount == 0) box.setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }

    /** Current password · new password (6+) · confirm — changed on the server; this phone stays signed in. */
    private fun askChangePassword() {
        val ctx = requireContext()
        val pad = (20 * resources.displayMetrics.density).toInt()
        fun box(hint: String) = com.google.android.material.textfield.TextInputLayout(ctx).apply {
            this.hint = hint
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
            addView(com.google.android.material.textfield.TextInputEditText(context).apply {
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            })
        }
        val cur = box("Current password"); val new = box("New password (8+ letters and numbers)"); val conf = box("Confirm new password")
        val col = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0)
            listOf(cur, new, conf).forEach { addView(it) }
        }
        fun v(l: com.google.android.material.textfield.TextInputLayout) = l.editText?.text?.toString().orEmpty()
        val dlg = com.wareejiye.system.ui.SoDialog(ctx)
            .setTitle("Change password").setView(col)
            .setNegativeButton("Cancel", null).setPositiveButton("Save", null).create()
        dlg.setOnShowListener {
            dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener { btn ->
                listOf(cur, new, conf).forEach { it.error = null }
                when {
                    v(cur).isEmpty() -> { cur.error = "Enter your current password"; return@setOnClickListener }
                    v(new).let { (it.length < 8 || it.none(Char::isLetter) || it.none(Char::isDigit)) } -> { new.error = "At least 8 characters with letters and numbers"; return@setOnClickListener }
                    v(new) != v(conf) -> { conf.error = "Passwords do not match"; return@setOnClickListener }
                    v(new) == v(cur) -> { new.error = "Choose a different password"; return@setOnClickListener }
                }
                btn.isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch {
                    val err = com.wareejiye.system.data.BackendSync.changePassword(ctx, v(cur), v(new))
                    btn.isEnabled = true
                    if (err == null) {
                        dlg.dismiss()
                        android.widget.Toast.makeText(ctx, "Password changed", android.widget.Toast.LENGTH_LONG).show()
                    } else if (err.contains("Current password", true)) cur.error = err
                    else android.widget.Toast.makeText(ctx, err, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
        dlg.show()
    }
}
