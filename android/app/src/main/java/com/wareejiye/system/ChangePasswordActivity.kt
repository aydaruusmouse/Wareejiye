package com.wareejiye.system

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.wareejiye.system.data.BackendSync
import com.wareejiye.system.databinding.ActivityChangePasswordBinding
import kotlinx.coroutines.launch

/**
 * Full page after an admin password reset: new password + confirm (and the temporary one when the app was
 * reopened). Can't be skipped — only "Sign out". Errors stay on the page so the user can correct and retry.
 */
class ChangePasswordActivity : AppCompatActivity() {
    private lateinit var b: ActivityChangePasswordBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityChangePasswordBinding.inflate(layoutInflater)
        setContentView(b.root)
        val known = intent.getStringExtra(EXTRA_CURRENT)
        b.layoutCurrent.isVisible = known == null
        val brand = getString(R.string.app_name)
        b.textBusiness.text = BackendSync.account(this)?.businessName?.ifBlank { null }?.let { "$it · $brand" } ?: brand
        b.btnSupport.setOnClickListener { com.wareejiye.system.ui.more.SupportDialog.show(this) }
        b.btnSignOut.setOnClickListener {
            BackendSync.signOut(this)
            startActivity(Intent(this, LoginActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
        b.btnSave.setOnClickListener { save(known) }
    }

    private fun save(known: String?) {
        listOf(b.layoutCurrent, b.layoutNew, b.layoutConfirm).forEach { it.error = null }
        b.textError.text = ""
        val old = known ?: b.inputCurrent.text?.toString().orEmpty()
        val new = b.inputNew.text?.toString().orEmpty()
        val conf = b.inputConfirm.text?.toString().orEmpty()
        when {
            old.isEmpty() -> { b.layoutCurrent.error = "Enter the temporary password"; return }
            new.let { (it.length < 8 || it.none(Char::isLetter) || it.none(Char::isDigit)) } -> { b.layoutNew.error = "At least 8 characters with letters and numbers"; return }
            new != conf -> { b.layoutConfirm.error = "Passwords do not match — type them again"; return }
            new == old -> { b.layoutNew.error = "Choose a different password from the temporary one"; return }
        }
        b.btnSave.isEnabled = false; b.btnSave.text = "Saving…"
        lifecycleScope.launch {
            val err = BackendSync.changePassword(this@ChangePasswordActivity, old, new)
            b.btnSave.isEnabled = true; b.btnSave.text = "Save and continue"
            when {
                err == null -> {
                    BackendSync.clearMustChangePassword(this@ChangePasswordActivity)
                    Toast.makeText(this@ChangePasswordActivity, "Password changed", Toast.LENGTH_LONG).show()
                    val next = if (PermissionsActivity.allDone(this@ChangePasswordActivity)) MainActivity::class.java else PermissionsActivity::class.java
                    startActivity(Intent(this@ChangePasswordActivity, next).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
                    finish()
                }
                err.contains("Current password", true) ->
                    if (known == null) b.layoutCurrent.error = "Temporary password is wrong — try again"
                    else b.textError.text = "The temporary password was not accepted — sign out and sign in again."
                else -> b.textError.text = "$err — try again"
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { moveTaskToBack(true) }   // can't go back into the app without a new password

    companion object {
        private const val EXTRA_CURRENT = "current"
        fun start(ctx: Context, current: String?) {
            ctx.startActivity(Intent(ctx, ChangePasswordActivity::class.java)
                .putExtra(EXTRA_CURRENT, current)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
