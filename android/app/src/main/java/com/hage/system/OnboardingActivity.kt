package com.hage.system

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.hage.system.databinding.ActivityOnboardingBinding

/** First-launch introduction: what Hage does and which permissions it will ask for. */
class OnboardingActivity : AppCompatActivity() {
    private data class Slide(val icon: Int, val title: String, val body: String, val needs: String)

    private val slides = listOf(
        Slide(R.drawable.ic_form_package, "Welcome to T-Transfer",
            "Sell data bundles automatically. Your customer pays, T-Transfer sends the bundle — no typing USSD codes by hand.",
            "Made for Somtel resellers"),
        Slide(R.drawable.ic_nav_transactions, "Reads ZAAD & EVC payments",
            "When a customer pays you, T-Transfer reads the payment SMS from 222 and 898, finds the matching package and creates the order.",
            "Needs: SMS permission"),
        Slide(R.drawable.ic_send, "Sends bundles for you",
            "T-Transfer dials the reseller USSD on the SIM you choose and answers the confirmation for you, then records the result and your balance.",
            "Needs: Phone permission + Accessibility"),
        Slide(R.drawable.ic_nav_devices, "Works offline, syncs to the cloud",
            "Everything runs on this phone, even without internet. Sign in once — your sales and customers sync to your T-Transfer account whenever you're online.",
            "Needs: internet only for sign-in and sync"),
    )
    private var index = 0
    private lateinit var b: ActivityOnboardingBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnNext.setOnClickListener { if (index < slides.lastIndex) show(index + 1) else finishIntro(signUp = true) }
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
        b.btnNext.text = if (last) "Create an account" else "Next"
        b.btnHaveAccount.isVisible = last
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
