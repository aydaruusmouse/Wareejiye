package com.wareejiye.system

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.wareejiye.system.databinding.ActivityOnboardingBinding

/** First-launch introduction: what Hage does and which permissions it will ask for. */
class OnboardingActivity : AppCompatActivity() {
    private data class Slide(val icon: Int, val title: String, val body: String, val needs: String)

    private val slides = listOf(
        Slide(R.drawable.ic_refresh, "Welcome to ${Brand.name}",
            "Automatic money exchange. A customer sends you money, ${Brand.name} pays them back in the other currency at your rate — no typing USSD codes by hand.",
            "Dollar ⇄ Shilling"),
        Slide(R.drawable.ic_nav_transactions, "Reads every payment",
            "When a customer pays your number or merchant, ${Brand.name} reads the 898 / 222 SMS: who sent it, how much, the time and the Tix.",
            "Needs: SMS permission"),
        Slide(R.drawable.ic_send, "Pays back at your rate",
            "Example: $10 at 11,500 → SLSH 115,000 to the same number, with two USSD steps. The order is marked Transferred when ZAAD confirms.",
            "Needs: Phone permission + Accessibility"),
        Slide(R.drawable.ic_nav_devices, "Rates, balances and history",
            "Set several rates; every change is saved with its time. Your Dollar and Shilling balances show on Home.",
            "Needs: internet only for sign-in and sync"),
    )
    private var index = 0
    private lateinit var b: ActivityOnboardingBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(b.root)
        // Accounts are created on the admin portal; the app only signs in.
        b.btnNext.setOnClickListener { if (index < slides.lastIndex) show(index + 1) else finishIntro(signUp = false) }
        b.btnHaveAccount.setOnClickListener { finishIntro(signUp = false) }
        b.btnSkip.setOnClickListener { show(slides.lastIndex) }
        show(0)
    }

    private fun show(i: Int) {
        index = i
        val s = slides[i]
        b.imgSlide.setImageResource(s.icon)
        b.textSlideTitle.text = s.title
        b.textSlideBody.text = s.body
        b.textSlideNeeds.text = s.needs
        val last = i == slides.lastIndex
        b.btnNext.text = if (last) "Sign in" else "Next"
        b.btnHaveAccount.isVisible = false   // sign-up removed; the single button goes to sign in
        b.btnSkip.visibility = if (last) View.INVISIBLE else View.VISIBLE
        // Last slide has two buttons: smaller banner + circle so both fit on screen.
        val px = resources.displayMetrics.density
        (b.header.layoutParams as LinearLayout.LayoutParams).weight = if (last) 0.6f else 1.15f
        b.circle.layoutParams = b.circle.layoutParams.apply { val c = ((if (last) 104 else 150) * px).toInt(); width = c; height = c }
        b.imgSlide.layoutParams = b.imgSlide.layoutParams.apply { val c = ((if (last) 52 else 72) * px).toInt(); width = c; height = c }
        b.header.requestLayout()
        b.dots.removeAllViews()
        val dp = resources.displayMetrics.density
        slides.indices.forEach { d ->
            b.dots.addView(View(this).apply {
                setBackgroundResource(R.drawable.bg_chip)
                background.mutate().setTint(ContextCompat.getColor(this@OnboardingActivity, if (d == i) R.color.hage_primary else R.color.hage_card_stroke))
                layoutParams = LinearLayout.LayoutParams(((if (d == i) 22 else 8) * dp).toInt(), (8 * dp).toInt()).apply { marginEnd = (6 * dp).toInt() }
            })
        }
        listOf(b.imgSlide, b.textSlideTitle, b.textSlideBody, b.textSlideNeeds).forEach {
            it.alpha = 0f; it.animate().alpha(1f).setDuration(220).start()
        }
    }

    private fun finishIntro(signUp: Boolean) {
        markSeen(this)
        startActivity(Intent(this, LoginActivity::class.java).putExtra(LoginActivity.EXTRA_SIGN_UP, signUp))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (index > 0) show(index - 1) else super.onBackPressed()
    }

    companion object {
        private const val PREFS = "hage_intro"
        fun seen(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("seen", false)
        fun markSeen(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("seen", true).apply()
    }
}
