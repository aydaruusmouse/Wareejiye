package com.hage.system.ui.more

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import com.hage.system.R
import com.hage.system.databinding.FragmentSupportBinding
import androidx.fragment.app.Fragment

class SupportFragment : Fragment(R.layout.fragment_support) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = FragmentSupportBinding.bind(view)
        val phone = "+252610770101"
        val email = "support@adwaar.com"

        binding.btnWhatsapp.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/${phone.removePrefix("+")}")))
        }
        binding.btnCall.setOnClickListener {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
        }
        binding.btnEmail.setOnClickListener {
            startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$email")))
        }
    }
}
