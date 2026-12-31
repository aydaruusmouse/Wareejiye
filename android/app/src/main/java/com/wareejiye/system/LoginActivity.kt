package com.wareejiye.system

import android.content.Intent
import android.os.Bundle
import android.util.Patterns
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.wareejiye.system.data.BackendSync
import com.wareejiye.system.databinding.ActivityLoginBinding
import kotlinx.coroutines.launch

/**
 * Hage cloud sign-in and sign-up. The server address is built into the app
 * (long-press the logo to point at another server for testing).
 * "Collector" mode is for the admin's own phone that forwards ZAAD/EVC payment SMS.
 */
class LoginActivity : AppCompatActivity() {
    private enum class Mode { SIGN_IN, SIGN_UP, COLLECTOR }

    private lateinit var binding: ActivityLoginBinding
    private var mode = Mode.SIGN_IN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnSupport.setOnClickListener { com.wareejiye.system.ui.more.SupportDialog.show(this) }
        binding.inputServer.setText(BackendSync.serverUrl(this))

        // Hidden admin tools: long-press the logo for payment-collector setup.
        // The editable server field is a debug-only convenience; release builds are locked to the built-in address.
        binding.layoutServer.isVisible = false
        binding.textLogo.setOnLongClickListener {
            val show = !binding.btnCollectorMode.isVisible
            binding.btnCollectorMode.isVisible = show
            binding.btnMerchantTest.isVisible = show
            if (BuildConfig.DEBUG) binding.layoutServer.isVisible = show
            true
        }
        binding.btnMerchantTest.setOnClickListener {
            startActivity(android.content.Intent(this, com.wareejiye.system.ui.merchant.MerchantTestActivity::class.java))
        }
        binding.btnSwitchMode.setOnClickListener { setMode(if (mode == Mode.SIGN_IN) Mode.SIGN_UP else Mode.SIGN_IN) }
        binding.btnCollectorMode.setOnClickListener { setMode(if (mode == Mode.COLLECTOR) Mode.SIGN_IN else Mode.COLLECTOR) }
        binding.btnLogin.setOnClickListener { submit() }
        // Accounts are created on the admin portal only — the app signs in, it does not sign up.
        setMode(Mode.SIGN_IN)
    }

    private fun setMode(m: Mode) {
        mode = m
        val signUp = m == Mode.SIGN_UP
        binding.layoutBusiness.isVisible = false
        binding.layoutOwner.isVisible = signUp
        binding.layoutPhone.isVisible = signUp
        binding.layoutEmail.isVisible = signUp
        binding.layoutReferral.isVisible = false   // referrals removed
        binding.layoutConfirm.isVisible = signUp
        binding.textTrial.isVisible = signUp
        binding.layoutUser.isVisible = m == Mode.SIGN_IN
        binding.layoutPassword.hint = if (m == Mode.COLLECTOR) "Collector key (from the admin portal)" else "Password"
        binding.btnSwitchMode.isVisible = false   // no sign-up in the app; accounts are created on the portal
        binding.btnSwitchMode.text = if (signUp) "Already have an account? Sign in" else "New to ${Brand.name}? Create an account"
        binding.btnCollectorMode.text = if (m == Mode.COLLECTOR) "Back to sign in" else "Admin: set up this phone as payment collector"
        binding.textLoginTitle.text = when (m) { Mode.SIGN_IN -> "Welcome back"; Mode.SIGN_UP -> "Create your account"; Mode.COLLECTOR -> "Payment collector" }
        binding.textLoginSubtitle.text = when (m) {
            Mode.SIGN_IN -> "Sign in to your ${Brand.name} business account"
            Mode.SIGN_UP -> "Set up ${Brand.name} for your business in a minute"
            Mode.COLLECTOR -> "Forward ZAAD/EVC payments to the ${Brand.name} portal"
        }
        binding.btnLogin.text = buttonText()
        binding.textLoginError.text = ""
    }

    private fun buttonText() = when (mode) { Mode.SIGN_IN -> "Sign in"; Mode.SIGN_UP -> "Create account"; Mode.COLLECTOR -> "Save collector" }

    private fun submit() {
        // Release builds are locked to the built-in address; only debug may use a typed one.
        val url = if (BuildConfig.DEBUG) binding.inputServer.text.toString().trim() else BuildConfig.DEFAULT_SERVER
        val user = binding.inputUser.text.toString().trim()
        val pass = binding.inputPassword.text.toString()
        val err = binding.textLoginError
        err.text = ""

        if (mode == Mode.COLLECTOR) {
            if (pass.isBlank()) { err.text = "Enter the collector key"; return }
            BackendSync.saveCollector(this, true, url.ifBlank { BuildConfig.DEFAULT_SERVER }, pass)
            openApp(); return
        }
        if (mode == Mode.SIGN_UP) {
            val email = binding.inputEmail.text.toString().trim()
            when {
                binding.inputOwner.text.toString().isBlank() -> { err.text = "Enter your full name"; return }
                binding.inputPhone.text.toString().count { it.isDigit() } < 7 -> { err.text = "Enter a valid phone number"; return }
                email.isNotEmpty() && !Patterns.EMAIL_ADDRESS.matcher(email).matches() -> { err.text = "Enter a valid email"; return }
                pass.let { (it.length < 8 || it.none(Char::isLetter) || it.none(Char::isDigit)) } -> { err.text = "Password must be at least 8 characters with letters and numbers"; return }
                pass != binding.inputConfirm.text.toString() -> { err.text = "Passwords do not match"; return }
            }
        } else if (user.isBlank() || pass.isBlank()) {
            err.text = "Enter your phone or email and password"; return
        }

        binding.btnLogin.isEnabled = false
        binding.btnLogin.text = if (mode == Mode.SIGN_UP) "Creating account…" else "Signing in…"
        lifecycleScope.launch {
            val result = if (mode == Mode.SIGN_UP) {
                BackendSync.signup(this@LoginActivity, url, "", binding.inputOwner.text.toString(),
                    binding.inputPhone.text.toString(), binding.inputEmail.text.toString(), pass,
                    binding.inputReferral.text.toString())
            } else {
                BackendSync.login(this@LoginActivity, url, user, pass)
            }
            var res = result
            // Server not reachable (PC address changed / new phone): look for it on this Wi-Fi and try once more.
            if (res != null && mode == Mode.SIGN_IN) {
                binding.btnLogin.text = "Finding server…"
                val found = BackendSync.discoverServer(this@LoginActivity)
                if (found != null && found != url) {
                    binding.inputServer.setText(found)
                    res = BackendSync.login(this@LoginActivity, found, user, pass)
                }
            }
            binding.btnLogin.isEnabled = true
            binding.btnLogin.text = buttonText()
            if (res != null) err.text = res
            else {
                if (mode == Mode.SIGN_UP) Toast.makeText(this@LoginActivity, "Account created — waiting for admin approval. You'll be able to send once approved.", Toast.LENGTH_LONG).show()
                if (BackendSync.mustChangePassword(this@LoginActivity)) {
                    ChangePasswordActivity.start(this@LoginActivity, pass); finish()
                } else openApp()
            }
        }
    }

    private fun openApp() {
        // First page after login: permissions (SMS, phone, notifications, accessibility) until all are on.
        val next = if (PermissionsActivity.allDone(this)) MainActivity::class.java else PermissionsActivity::class.java
        startActivity(Intent(this, next).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    companion object {
        const val EXTRA_SIGN_UP = "sign_up"
    }
}
