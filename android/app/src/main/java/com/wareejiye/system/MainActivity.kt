package com.wareejiye.system

import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import com.wareejiye.system.databinding.ActivityMainBinding
import com.wareejiye.system.ui.customers.CustomersHubFragment
import com.wareejiye.system.ui.dashboard.DashboardFragment
import com.wareejiye.system.ui.devices.DevicesHubFragment
import com.wareejiye.system.ui.invoices.InvoicesFragment
import com.wareejiye.system.ui.lookup.CustomerLookupFragment
import com.wareejiye.system.ui.messaging.MessagingHubFragment
import com.wareejiye.system.ui.reports.ReportsFragment
import com.wareejiye.system.ui.more.SettingsFragment
import com.wareejiye.system.ui.more.SupportFragment
import com.wareejiye.system.ui.profile.ProfileFragment
import com.wareejiye.system.ui.transactions.TransactionsFragment
import com.wareejiye.system.ussd.AccessibilityPermissionHelper
import com.wareejiye.system.ussd.OperatorPrefs
import com.wareejiye.system.ussd.UssdAccessibilityService
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var drawerToggle: ActionBarDrawerToggle

    companion object { /** Check for an app update once per process, not on every rotation. */ private var updateChecked = false }

    private val permissions = arrayOf(
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.CALL_PHONE,
        Manifest.permission.RECEIVE_SMS,
        Manifest.permission.READ_SMS,
        Manifest.permission.SEND_SMS,
        Manifest.permission.POST_NOTIFICATIONS,
    )

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.any { !it }) {
            Toast.makeText(this, R.string.toast_permissions, Toast.LENGTH_LONG).show()
        } else {
            startServices()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyLanguage(OperatorPrefs(this).language)
        super.onCreate(savedInstanceState)
        // First launch only: connect this phone to its business in the cloud. After that it works offline.
        if (!com.wareejiye.system.data.BackendSync.isSignedIn(this) && !com.wareejiye.system.data.BackendSync.collectorEnabled(this)) {
            val first = if (OnboardingActivity.seen(this)) LoginActivity::class.java else OnboardingActivity::class.java
            startActivity(android.content.Intent(this, first))
            finish()
            return
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)

        drawerToggle = ActionBarDrawerToggle(
            this, binding.drawerLayout, binding.toolbar,
            R.string.nav_open, R.string.nav_close
        )
        binding.drawerLayout.addDrawerListener(drawerToggle)
        drawerToggle.syncState()
        drawerToggle.drawerArrowDrawable.color = android.graphics.Color.WHITE
        supportActionBar?.setDisplayShowTitleEnabled(false)
        setupPullToRefresh()
        setupSendSwitch()
        setupDialLock()
        fillDrawerHeader()
        // Refill whenever the menu starts to open, so a renewal shows without restarting the app.
        binding.drawerLayout.addDrawerListener(object : androidx.drawerlayout.widget.DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerStateChanged(newState: Int) {
                if (newState != androidx.drawerlayout.widget.DrawerLayout.STATE_IDLE) { fillDrawerHeader(); applyMerchantVisibility() }
            }
        })

        binding.navView.setNavigationItemSelectedListener { item ->
            if (item.itemId == R.id.nav_logout) {
                confirmLogout()
                return@setNavigationItemSelectedListener true
            }
            val (fragment, title, crumb) = when (item.itemId) {
                R.id.nav_dashboard -> Triple(DashboardFragment(), "Dashboard", "Home / Dashboard")
                R.id.nav_rates -> Triple(com.wareejiye.system.ui.rates.ExchangeRatesFragment(), "Exchange rates", "Home / Exchange rates")
                R.id.nav_online_setting -> Triple(com.wareejiye.system.ui.merchant.OnlineSettingFragment(), "Online setting", "Online setting")
                R.id.nav_transactions -> Triple(TransactionsFragment(), "All Transactions", "Home / All")
                R.id.nav_lookup -> Triple(CustomerLookupFragment.newInstance(), "Customer Lookup", "Home / Customer Lookup")
                R.id.nav_customers -> Triple(CustomersHubFragment(), "Customers", "Home / Customers")
                R.id.nav_devices -> Triple(DevicesHubFragment(), "SIM Setting", "SIM Setting")
                R.id.nav_messaging -> Triple(MessagingHubFragment(), "Messaging", "Home / Messaging")
                R.id.nav_reports -> Triple(ReportsFragment(), "Reports", "Home / Reports")
                R.id.nav_profile -> Triple(ProfileFragment(), "Profile", "Home / Profile")
                R.id.nav_settings -> Triple(SettingsFragment(), "Settings", "Home / Settings")
                R.id.nav_support -> Triple(SupportFragment(), "Support", "Home / Support")
                else -> Triple(DashboardFragment(), "Dashboard", "Home / Dashboard")
            }
            navigateTo(fragment, title, crumb)
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            true
        }

        if (savedInstanceState == null) {
            navigateTo(DashboardFragment(), "Home", "Home")
            binding.navView.setCheckedItem(R.id.nav_dashboard)
        }

        setupHeader()
        setupBottomNav()
        applyMerchantVisibility()
        // Somali: translate menus, the shell and every page/form as it appears.
        com.wareejiye.system.ui.SomaliText.translateMenu(binding.bottomNav.menu, this)
        com.wareejiye.system.ui.SomaliText.translateMenu(binding.navView.menu, this)
        // No customer-SMS messaging hub in the drawer (both brands).
        runCatching { binding.navView.menu.findItem(R.id.nav_messaging)?.isVisible = false }
        com.wareejiye.system.ui.SomaliText.keepTranslated(binding.root)
        supportFragmentManager.registerFragmentLifecycleCallbacks(object :
            androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentViewCreated(
                fm: androidx.fragment.app.FragmentManager, f: Fragment, v: android.view.View, savedInstanceState: Bundle?
            ) {
                com.wareejiye.system.ui.SomaliText.keepTranslated(v)
            }
        }, true)
        // Back to an earlier page: restore its title and bottom tab.
        supportFragmentManager.addOnBackStackChangedListener {
            supportFragmentManager.findFragmentById(R.id.fragmentContainer)?.let { f ->
                binding.textBreadcrumb.text = pageTitle(f)
                syncBottomTab(f)
            }
        }
        requestPermissionsIfNeeded()
        checkForUpdate()
    }

    /** Once per app start: ask the server if a newer signed APK of this brand is published, and offer it. */
    private fun checkForUpdate() {
        if (updateChecked) return
        updateChecked = true
        lifecycleScope.launch {
            val rel = com.wareejiye.system.data.AppUpdate.check(this@MainActivity) ?: return@launch
            if (isFinishing || isDestroyed) return@launch
            showUpdateDialog(rel)
        }
    }

    private fun showUpdateDialog(rel: com.wareejiye.system.data.AppUpdate.Release) {
        val msg = buildString {
            append("Version ${rel.versionName} is available.")
            if (rel.notes.isNotBlank()) append("\n\n${rel.notes}")
            if (rel.mandatory) append("\n\nThis update is required to keep using the app.")
        }
        val builder = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Update available")
            .setMessage(msg)
            .setCancelable(!rel.mandatory)
            .setPositiveButton("Update now", null)
        if (!rel.mandatory) builder.setNegativeButton("Later", null)
        val dlg = builder.create()
        dlg.setOnShowListener {
            dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener { startUpdate(rel, dlg) }
        }
        dlg.show()
    }

    private fun startUpdate(rel: com.wareejiye.system.data.AppUpdate.Release, dlg: androidx.appcompat.app.AlertDialog) {
        val ctx = this
        if (!com.wareejiye.system.data.AppUpdate.canInstall(ctx)) {
            Toast.makeText(ctx, "Allow installing updates, then tap Update again", Toast.LENGTH_LONG).show()
            com.wareejiye.system.data.AppUpdate.openInstallPermission(ctx)
            return
        }
        val pos = dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
        pos.isEnabled = false; pos.text = "Downloading\u2026"; dlg.setCancelable(false)
        lifecycleScope.launch {
            val file = com.wareejiye.system.data.AppUpdate.download(ctx, rel) { p -> runOnUiThread { pos.text = "Downloading\u2026 $p%" } }
            if (file == null) {
                pos.isEnabled = true; pos.text = "Retry"; dlg.setCancelable(!rel.mandatory)
                Toast.makeText(ctx, "Download failed \u2014 check the connection and try again", Toast.LENGTH_LONG).show()
                return@launch
            }
            com.wareejiye.system.data.AppUpdate.install(ctx, file)
            pos.isEnabled = true; pos.text = "Update now"
            if (!rel.mandatory) runCatching { dlg.dismiss() }
        }
    }

    /** The Online setting (merchant login + SMS/Verified/Full choice) and the Merchant tab are shown only
     *  when an admin has granted this business the merchant feature (account.merchant_show, cached on sync). */
    private fun applyMerchantVisibility() {
        val show = getSharedPreferences("wareejiye_exchange", MODE_PRIVATE).getBoolean("merchant_show", false)
        runCatching { binding.navView.menu.findItem(R.id.nav_online_setting)?.isVisible = show }
        runCatching { binding.bottomNav.menu.findItem(R.id.tab_merchant)?.isVisible = show }
    }

    /** Bottom tabs for the main pages; "More" opens the drawer with everything else. */
    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.tab_home -> navigateTo(DashboardFragment(), "Home", "Home")
                R.id.tab_orders -> navigateTo(TransactionsFragment(), "Transactions", "Transactions")
                R.id.tab_customers -> navigateTo(CustomersHubFragment(), "Customers", "Customers")
                R.id.tab_merchant -> navigateTo(com.wareejiye.system.ui.merchant.MerchantFragment(), "Merchant", "Merchant")
                R.id.tab_more -> {
                    binding.drawerLayout.openDrawer(GravityCompat.START)
                    return@setOnItemSelectedListener false
                }
            }
            true
        }
    }

    private fun pageTitle(f: Fragment): String = when (f) {
        is DashboardFragment -> "Home"
        is TransactionsFragment -> "Transactions"
        is CustomersHubFragment -> "Customers"
        is com.wareejiye.system.ui.merchant.MerchantFragment -> "Merchant"
        is com.wareejiye.system.ui.merchant.OnlineSettingFragment -> "Online setting"
        is DevicesHubFragment -> "SIM Setting"
        is com.wareejiye.system.ui.rates.ExchangeRatesFragment -> "Exchange rates"
        is InvoicesFragment -> "Invoices"
        is ReportsFragment -> "Reports"
        is SettingsFragment -> "Settings"
        is ProfileFragment -> "Profile"
        else -> binding.textBreadcrumb.text.toString()
    }

    /** Keeps the bottom tab highlighted for pages opened from elsewhere (drawer, dashboard). */
    private fun syncBottomTab(fragment: Fragment) {
        val id = when (fragment) {
            is DashboardFragment -> R.id.tab_home
            is TransactionsFragment -> R.id.tab_orders
            is CustomersHubFragment -> R.id.tab_customers
            is com.wareejiye.system.ui.merchant.MerchantFragment -> R.id.tab_merchant
            else -> return
        }
        val item = binding.bottomNav.menu.findItem(id)
        if (!item.isChecked) item.isChecked = true
    }

    /** Header actions: settings, language toggle, profile avatar menu. */
    private fun setupHeader() {
        val op = OperatorPrefs(this)
        // Avatar follows the account (business) name shown in the greeting, e.g. "Araabi Exchange" → "A",
        // not the operator/device name; falls back to the operator name only when there is no account.
        val avatarName = com.wareejiye.system.data.BackendSync.account(this)?.businessName?.takeIf { it.isNotBlank() }
            ?: op.displayName
        binding.btnHeaderAvatar.text = avatarName.firstOrNull()?.uppercaseChar()?.toString() ?: "D"
        // Settings is in the bottom bar now; the left menu (☰) holds everything else.
        binding.btnHeaderSettings.visibility = android.view.View.GONE
        binding.btnHeaderLanguage.setOnClickListener {
            val next = if (op.language == "so") "en" else "so"
            Toast.makeText(this, if (next == "so") "Af-Soomaali" else "English", Toast.LENGTH_SHORT).show()
            applyLanguageAndRecreate(next)
        }
        binding.btnHeaderAvatar.setOnClickListener { anchor ->
            val popup = android.widget.PopupMenu(this, anchor)
            popup.menu.add(0, 2, 1, "My Profile")
            popup.menu.add(0, 3, 2, "Settings")
            popup.menu.add(0, 4, 3, "Logout")
            com.wareejiye.system.ui.SomaliText.translateMenu(popup.menu, this)
            popup.setOnMenuItemClickListener {
                when (it.itemId) {
                    2 -> openPage(R.id.nav_profile)
                    3 -> openPage(R.id.nav_settings)
                    4 -> confirmLogout()
                }
                true
            }
            popup.show()
        }
    }

    private fun openPage(id: Int) {
        when (id) {
            R.id.nav_profile -> navigateTo(ProfileFragment(), "Profile", "Profile")
            R.id.nav_settings -> navigateTo(SettingsFragment(), "Settings", "Settings")
            R.id.nav_support -> navigateTo(SupportFragment(), "Support", "Support")
            else -> binding.navView.menu.performIdentifierAction(id, 0)
        }
    }

    /** Lock card over the whole app while a transfer is dialled; removed automatically when the dial ends. */
    /** Closes every open dialog / bottom sheet, also ones opened from inside a page. */
    private fun closeOpenDialogs(fm: androidx.fragment.app.FragmentManager) {
        if (fm.isStateSaved) return
        fm.fragments.forEach { f ->
            if (f is androidx.fragment.app.DialogFragment && f.dialog?.isShowing == true) f.dismissAllowingStateLoss()
            else if (f.isAdded) closeOpenDialogs(f.childFragmentManager)
        }
    }

    private fun setupDialLock() {
        val overlay = layoutInflater.inflate(R.layout.overlay_ussd_running, null)
        addContentView(overlay, android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        val title = overlay.findViewById<android.widget.TextView>(R.id.textLockTitle)
        val detail = overlay.findViewById<android.widget.TextView>(R.id.textLockDetail)
        lifecycleScope.launch {
            com.wareejiye.system.data.DialLock.state.collect { s ->
                // When the system overlay (over other apps) is allowed, OverlayLock shows it everywhere;
                // this in-app overlay is only the fallback for when that permission isn't granted.
                if (s != null && !com.wareejiye.system.ui.OverlayLock.canOverlay(this@MainActivity)) {
                    title.text = s.title; detail.text = s.detail; overlay.bringToFront()
                    closeOpenDialogs(supportFragmentManager)   // a pop-up (order details …) would cover the lock
                    overlay.visibility = android.view.View.VISIBLE
                } else overlay.visibility = android.view.View.GONE
            }
        }
        ensureOverlayPermission()
    }

    /** Ask once for "display over other apps" so the Sending… lock can show over any app and wake the screen. */
    private fun ensureOverlayPermission() {
        if (android.provider.Settings.canDrawOverlays(this)) return
        val p = getSharedPreferences("overlay_prompt", MODE_PRIVATE)
        if (p.getBoolean("asked", false)) return
        p.edit().putBoolean("asked", true).apply()
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Lock the screen when sending")
            .setMessage("Allow ${Brand.name} to display over other apps, so the \u201CSending\u2026\u201D lock shows and the screen wakes while a payout dials \u2014 even from a locked screen.")
            .setNegativeButton("Later", null)
            .setPositiveButton("Allow") { _, _ ->
                runCatching { startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:$packageName"))) }
            }.show()
    }

    /** Header ON/OFF pill: stops/starts automatic dialling; locked OFF while the subscription is not active. */
    private fun setupSendSwitch() {
        val pill = binding.btnSendSwitch
        val sw = com.wareejiye.system.data.SendSwitch
        fun paint() {
            val on = sw.isOn(this)
            pill.text = if (on) "● ON" else if (!sw.subscriptionOk(this)) "🔒 OFF" else "● OFF"
            com.wareejiye.system.ui.StatusColors.applyChip(pill, if (on) "Successful" else "Unsuccessful")
        }
        paint()
        // Re-check every few seconds (subscription renewals arrive with the sync).
        lifecycleScope.launch {
            while (true) {
                kotlinx.coroutines.delay(5000)
                if (sw.noteSubscription(this@MainActivity)) {
                    // Renewed: sending turns ON by itself and the orders kept while expired are sent.
                    Toast.makeText(this@MainActivity, "Account active again — sending is ON", Toast.LENGTH_LONG).show()
                }
                paint()
            }
        }
        pill.setOnClickListener {
            if (!sw.subscriptionOk(this)) {
                com.wareejiye.system.ui.SoDialog(this)
                    .setTitle("Sending is locked")
                    .setMessage(sw.offReason(this) + "\n\nPayments are still recorded as Pending orders. Sending turns ON automatically after the renewal.")
                    .setPositiveButton("OK", null).show()
                return@setOnClickListener
            }
            val on = sw.manualOn(this)
            if (!on) {
                // Turning ON goes direct — no popup.
                sw.setManual(this, true); paint()
                Toast.makeText(this, "${Brand.name} is ON", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // Turning OFF: payment SMS are still recorded as Pending orders, but nothing is dialled until ON.
            com.wareejiye.system.ui.SoDialog(this)
                .setTitle("Turn ${Brand.name} OFF?")
                .setMessage("Payment SMS are still recorded as Pending orders, but nothing is dialled until you turn it ON again.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Turn OFF") { _, _ ->
                    sw.setManual(this, false, capture = true); paint()
                    Toast.makeText(this, "${Brand.name} is OFF", Toast.LENGTH_SHORT).show()
                }.show()
        }
    }

    /** Orders that arrived while sending was off: send them all, or keep them pending (held). */
    private fun offerQueued(afterOn: Boolean = false) {
        val sw = com.wareejiye.system.data.SendSwitch
        val db = (application as HageApplication).db
        lifecycleScope.launch {
            val since = sw.offSince(this@MainActivity)
            val queued = db.transactionDao().getDispatchable().filter { since == null || it.created_at >= since }
            if (queued.isEmpty()) { if (afterOn) sw.setManual(this@MainActivity, true); return@launch }
            com.wareejiye.system.ui.SoDialog(this@MainActivity)
                .setTitle("${queued.size} order(s) came in while sending was off")
                .setMessage("Send them now, or keep them pending to send one by one from Orders?")
                .setNegativeButton("Keep pending") { _, _ ->
                    lifecycleScope.launch {
                        queued.forEach { db.transactionDao().upsert(it.copy(hold_reason = com.wareejiye.system.data.HOLD_AUTO_SEND_OFF)) }
                        if (afterOn) sw.setManual(this@MainActivity, true)
                    }
                }
                .setPositiveButton("Send all") { _, _ -> if (afterOn) sw.setManual(this@MainActivity, true) }
                .setCancelable(false)
                .show()
        }
    }

    /** Drawer header: signed-in name, phone and account status (from the cached cloud account). */
    private fun fillDrawerHeader() {
        val h = binding.navView.getHeaderView(0) ?: return
        val a = com.wareejiye.system.data.BackendSync.account(this)
        val name = a?.ownerName?.ifBlank { null } ?: a?.businessName?.ifBlank { null } ?: OperatorPrefs(this).displayName
        h.findViewById<android.widget.TextView>(R.id.navName).text = name
        h.findViewById<android.widget.TextView>(R.id.navAvatar).text = ""
        h.findViewById<android.widget.TextView>(R.id.navPhone).text = a?.phone?.ifBlank { null } ?: "Offline account"
        val status = h.findViewById<android.widget.TextView>(R.id.navStatus)
        val (label, st) = when {
            a == null -> "Offline" to "Blocked"
            a.status == "suspended" -> "Suspended" to "Unsuccessful"
            a.status == "pending" -> "Pending" to "Processing"
            !a.allowed -> "Expired" to "Unsuccessful"
            a.daysLeft <= 14 -> "${a.daysLeft}d left" to "Pending"
            else -> "Active" to "Successful"
        }
        status.text = label
        com.wareejiye.system.ui.StatusColors.applyChip(status, st)
        // Expired / few days left / suspended: tapping the chip opens Renew.
        val renew = a != null && a.status != "pending" && (!a.allowed || a.inGrace || a.daysLeft <= 14)
        status.setOnClickListener(if (renew) android.view.View.OnClickListener {
            binding.drawerLayout.closeDrawers()
            startActivity(android.content.Intent(this, RenewActivity::class.java))
        } else null)
    }

    /** Pull down on any page: sync with the cloud (when signed in) and reload the page. */
    private fun setupPullToRefresh() {
        val swipe = binding.swipeRefresh
        swipe.setColorSchemeResources(R.color.hage_primary)
        // Only when the page is already at the top (lists / scroll views inside the fragment).
        swipe.setOnChildScrollUpCallback { _, _ ->
            val root = supportFragmentManager.findFragmentById(R.id.fragmentContainer)?.view
            root != null && canAnyScrollUp(root)
        }
        swipe.setOnRefreshListener {
            // Reload the page right away from the phone's own data; the server sync runs in the background.
            fun reloadPage() = supportFragmentManager.findFragmentById(R.id.fragmentContainer)?.let { f ->
                supportFragmentManager.beginTransaction().detach(f).commitNow()
                supportFragmentManager.beginTransaction().attach(f).commitNow()
            }
            reloadPage()
            swipe.isRefreshing = false
            if (com.wareejiye.system.data.BackendSync.isSignedIn(this@MainActivity)) lifecycleScope.launch {
                runCatching { com.wareejiye.system.data.BackendSync.sync(this@MainActivity, (application as HageApplication).db) }
            }
        }
    }

    private fun canAnyScrollUp(v: android.view.View): Boolean {
        if (!v.isShown) return false
        if (v.canScrollVertically(-1)) return true
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) if (canAnyScrollUp(v.getChildAt(i))) return true
        return false
    }

    fun confirmLogout() {
        binding.drawerLayout.closeDrawer(GravityCompat.START)
        com.wareejiye.system.ui.SoDialog(this)
            .setTitle("Sign out?")
            .setMessage("You will need to sign in to the cloud again (internet needed) before using the app.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Sign out") { _, _ ->
                com.wareejiye.system.data.BackendSync.signOut(this)
                com.wareejiye.system.data.BackendSync.saveCollector(this, false, "", "")
                startActivity(android.content.Intent(this, LoginActivity::class.java))
                finish()
            }
            .show()
    }

    fun openDashboard() {
        navigateTo(DashboardFragment(), "Home", "Home")
        binding.navView.setCheckedItem(R.id.nav_dashboard)
    }

    /** Dashboard KPI cards drill into the transaction list filtered by [status]. */
    fun openTransactions(status: String, from: java.time.LocalDate? = null, to: java.time.LocalDate? = null, label: String? = null) {
        navigateTo(TransactionsFragment.newInstance(status, from, to, label), "Transactions", "Transactions · $status")
        binding.navView.setCheckedItem(R.id.nav_transactions)
    }

    fun openRates() {
        navigateTo(com.wareejiye.system.ui.rates.ExchangeRatesFragment(), "Exchange rates", "Home / Exchange rates")
        binding.navView.setCheckedItem(R.id.nav_rates)
    }

    fun openDevices(tab: Int = 0) {
        navigateTo(DevicesHubFragment.newInstance(tab), "SIM Setting", "SIM Setting")
        binding.navView.setCheckedItem(R.id.nav_devices)
    }

    fun openSupport() {
        navigateTo(SupportFragment(), "Support", "Support")
    }


    fun applyLanguageAndRecreate(code: String) {
        OperatorPrefs(this).language = code
        applyLanguage(code)
        recreate()
    }

    private fun navigateTo(fragment: Fragment, title: String, crumb: String) {
        binding.toolbar.title = ""
        syncBottomTab(fragment)
        binding.textBreadcrumb.text = crumb.substringAfterLast("/").trim().ifEmpty { title }
        binding.breadcrumbIcon.setImageResource(
            when (fragment) {
                is TransactionsFragment -> R.drawable.ic_nav_transactions
                is com.wareejiye.system.ui.rates.ExchangeRatesFragment -> R.drawable.ic_refresh
                is CustomersHubFragment -> R.drawable.ic_nav_customers
                is DevicesHubFragment -> R.drawable.ic_nav_devices
                is InvoicesFragment -> R.drawable.ic_form_invoice
                is ProfileFragment, is CustomerLookupFragment -> R.drawable.ic_form_person
                is SettingsFragment -> R.drawable.ic_settings
                else -> R.drawable.ic_nav_dashboard
            }
        )
        supportFragmentManager.commit {
            replace(R.id.fragmentContainer, fragment)
            // Drill-downs from the dashboard return to it with Back.
            if (supportFragmentManager.findFragmentById(R.id.fragmentContainer) is DashboardFragment &&
                fragment !is DashboardFragment
            ) addToBackStack(null)
        }
    }

    private fun applyLanguage(code: String) {
        val locale = if (code == "so") Locale("so") else Locale.ENGLISH
        Locale.setDefault(locale)
        val config = Configuration(resources.configuration)
        config.setLocale(locale)
        resources.updateConfiguration(config, resources.displayMetrics)
    }

    private fun requestPermissionsIfNeeded() {
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startServices()
        else permissionLauncher.launch(missing.toTypedArray())
    }

    override fun onResume() {
        super.onResume()
        // Password was reset by admin and not changed yet (e.g. app reopened): the new-password page first.
        if (com.wareejiye.system.data.BackendSync.mustChangePassword(this)) { ChangePasswordActivity.start(this, null); finish() }
        AccessibilityPermissionHelper.onHostResume(this)
    }

    private fun startServices() {
        HageMonitorService.start(this)
        if (!UssdAccessibilityService.isEnabled(this)) {
            Toast.makeText(this, R.string.toast_enable_accessibility, Toast.LENGTH_LONG).show()
            AccessibilityPermissionHelper.promptEnable(this)   // guided: restricted settings first when needed
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        } else {
            super.onBackPressed()
        }
    }
}
