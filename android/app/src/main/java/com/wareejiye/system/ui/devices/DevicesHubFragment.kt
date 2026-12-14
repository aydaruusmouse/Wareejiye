package com.wareejiye.system.ui.devices

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import com.google.android.material.tabs.TabLayoutMediator
import com.wareejiye.system.R
import com.wareejiye.system.databinding.FragmentHubBinding
import com.wareejiye.system.ui.HubPagerAdapter

class DevicesHubFragment : Fragment(R.layout.fragment_hub) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = FragmentHubBinding.bind(view)
        // Devices are no longer shown — only the SIMs (routes).
        val tabs = listOf("SIMs")
        val fragments = listOf<androidx.fragment.app.Fragment>(SimRoutesFragment())
        binding.tabLayout.visibility = View.GONE
        binding.viewPager.adapter = HubPagerAdapter(this, fragments)
        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, pos ->
            tab.text = tabs[pos]
        }.attach()
        binding.viewPager.setCurrentItem(0, false)
    }

    companion object {
        private const val ARG_TAB = "tab"
        fun newInstance(tab: Int) = DevicesHubFragment().apply {
            arguments = Bundle().apply { putInt(ARG_TAB, tab) }
        }
    }
}
