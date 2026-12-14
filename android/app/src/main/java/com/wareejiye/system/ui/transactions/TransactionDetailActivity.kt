package com.wareejiye.system.ui.transactions

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.wareejiye.system.HageApplication
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.data.needsAssignment
import com.wareejiye.system.databinding.ActivityTransactionDetailBinding
import com.wareejiye.system.ui.StatusColors
import com.wareejiye.system.ui.formatMoney
import kotlinx.coroutines.launch
import org.json.JSONArray

class TransactionDetailActivity : AppCompatActivity() {
    private lateinit var binding: ActivityTransactionDetailBinding
    private lateinit var repo: HageRepository
    private var txId: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTransactionDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            title = "Order details"
        }

        txId = intent.getStringExtra("id").orEmpty()
        repo = HageRepository((application as HageApplication).db)

        binding.btnResend.setOnClickListener {
            lifecycleScope.launch { repo.resend(txId); load() }
        }
        binding.btnCancel.setOnClickListener {
            lifecycleScope.launch { repo.cancel(txId); load() }
        }
        binding.btnResolve.setOnClickListener {
            val recharge = binding.inputRecharge.text?.toString().orEmpty()
            val service = binding.inputService.text?.toString().orEmpty()
            lifecycleScope.launch {
                repo.assignCustomer(txId, recharge, service)
                load()
            }
        }

        load()
    }

    private fun load() {
        lifecycleScope.launch {
            val tx = repo.transaction(txId) ?: return@launch
            binding.textAmount.text = com.wareejiye.system.ui.formatPaid(tx.price, tx.currency)
            binding.textStatus.text = tx.status
            StatusColors.applyChip(binding.textStatus, tx.status)
            binding.textDetails.text = buildString {
                appendLine("Sender: ${tx.sender}")
                appendLine("Recharge: ${tx.recharge}")
                appendLine("Service: ${tx.service}")
                appendLine("Provider: ${tx.provider}")
                appendLine("SIM: ${tx.sim_no}")
                appendLine("Profit: $" + "%,.3f".format(com.wareejiye.system.data.Profit.orderProfit(this@TransactionDetailActivity, tx)))
                tx.failure_reason?.let { appendLine("Failure: $it") }
            }

            binding.layoutResolve.visibility = if (tx.needsAssignment()) View.VISIBLE else View.GONE
            binding.btnResend.visibility = if (tx.status == "Unsuccessful") View.VISIBLE else View.GONE
            binding.btnCancel.visibility =
                if (tx.status == "Unsuccessful" || tx.status == "Successful") View.VISIBLE else View.GONE

            val activity = JSONArray(tx.activity_json)
            val log = buildString {
                for (i in activity.length() - 1 downTo 0) {
                    val o = activity.getJSONObject(i)
                    appendLine(o.getString("message"))
                }
            }
            binding.textActivity.text = log.ifBlank { "No activity" }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
