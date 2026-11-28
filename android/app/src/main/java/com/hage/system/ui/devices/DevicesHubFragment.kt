package com.hage.system.ui.devices

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import com.google.android.material.tabs.TabLayoutMediator
import com.hage.system.R
import com.hage.system.databinding.FragmentHubBinding
import com.hage.system.ui.HubPagerAdapter

class DevicesHubFragment : Fragment(R.layout.fragment_hub) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = FragmentHubBinding.bind(view)
        val tabs = listOf("Devices", "SIM Routes")
        val fragments = listOf(
            DevicesFragment(),
            SimRoutesFragment()
        )
        binding.viewPager.adapter = HubPagerAdapter(this, fragments)
        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, pos ->
            tab.text = tabs[pos]
        }.attach()
        binding.viewPager.setCurrentItem(arguments?.getInt(ARG_TAB, 0) ?: 0, false)
    }

    companion object {
        private const val ARG_TAB = "tab"
        fun newInstance(tab: Int) = DevicesHubFragment().apply {
            arguments = Bundle().apply { putInt(ARG_TAB, tab) }
        }
    }
}
