package com.wareejiye.system.ui.customers

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import com.google.android.material.tabs.TabLayoutMediator
import com.wareejiye.system.R
import com.wareejiye.system.databinding.FragmentHubBinding
import com.wareejiye.system.ui.HubPagerAdapter

/** Customers page: customers, their categories (each with its own exchange rates), and blocked numbers. */
class CustomersHubFragment : Fragment(R.layout.fragment_hub) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = FragmentHubBinding.bind(view)
        val tabs = listOf("Customers", "Category", "Blocked")
        val fragments = listOf(
            CustomersFragment(),
            CategoriesFragment(),
            BlockedCustomersFragment()
        )
        binding.viewPager.adapter = HubPagerAdapter(this, fragments)
        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, pos ->
            tab.text = tabs[pos]
        }.attach()
    }
}
