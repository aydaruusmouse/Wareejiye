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
        // SIMs (the numbers this phone uses) and Providers (numbers that top up the main number).
        val tabs = listOf("SIMs", "Providers")
        val fragments = listOf<androidx.fragment.app.Fragment>(SimRoutesFragment(), ProvidersFragment())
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
