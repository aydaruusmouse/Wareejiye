package com.wareejiye.system.ui

import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter

class HubPagerAdapter(
    parent: Fragment,
    private val fragments: List<Fragment>
) : FragmentStateAdapter(parent) {
    override fun getItemCount() = fragments.size
    override fun createFragment(position: Int) = fragments[position]
}
