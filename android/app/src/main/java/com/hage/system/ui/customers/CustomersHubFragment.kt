package com.hage.system.ui.customers

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import com.google.android.material.tabs.TabLayoutMediator
import com.hage.system.R
import com.hage.system.databinding.FragmentHubBinding
import com.hage.system.ui.HubPagerAdapter
import com.hage.system.ui.lookup.CustomerLookupFragment

/** Customers page: customers with their packages, lookup by number, and blocked numbers. */
class CustomersHubFragment : Fragment(R.layout.fragment_hub) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = FragmentHubBinding.bind(view)
        val tabs = listOf("Customers", "Lookup", "Blocked")
        val fragments = listOf(
            CustomersFragment(),
            CustomerLookupFragment.newInstance(),
            BlockedCustomersFragment()
        )
        binding.viewPager.adapter = HubPagerAdapter(this, fragments)
        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, pos ->
            tab.text = tabs[pos]
        }.attach()
    }
}
