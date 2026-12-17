package com.wareejiye.system

import android.app.Application
import com.wareejiye.system.data.HageRoomDatabase
import com.wareejiye.system.data.SeedData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class HageApplication : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var db: HageRoomDatabase
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Tamper check: a release build re-signed by someone else refuses to start.
        if (!com.wareejiye.system.security.AppIntegrity.isTrusted(this)) {
            android.os.Process.killProcess(android.os.Process.myPid())
            return
        }
        db = HageRoomDatabase.get(this)
        // One-time rollback of the 0-prefix change (0634411977 → 634411977), then resend failed automatic SMS once.
        val mig = getSharedPreferences("hage_migrations", MODE_PRIVATE)
        appScope.launch { com.wareejiye.system.data.SimPins.migrate(this@HageApplication, db) }
        // One-time customer import: files/import_customers.csv (sender,recharge,bundle,price,status,notes — Dire export).
        // Customer gets the package category of its bundle (Casri Bundle *134#, Dhamays Unlimited *137#, VIP bundle *136#).
        java.io.File(filesDir, "import_customers.csv").takeIf { it.exists() }?.let { f -> appScope.launch {
            // Packages copied from another phone first: files/import_packages.tsv (one bundle per line, tab separated).
            java.io.File(filesDir, "import_packages.tsv").takeIf { it.exists() }?.let { pf ->
                var n = 0
                pf.readLines().filter { it.isNotBlank() }.forEach { l ->
                    val v = l.split("	")
                    if (v.size < 11) return@forEach
                    db.priceDao().upsert(com.wareejiye.system.data.PriceEntryEntity(
                        id = v[0], amount = v[1].toDouble(), service = v[2], provider = v[3], data_cost = v[4].toDouble(),
                        ussd_service_code = v[5], enabled = v[6] == "1", auto_send = v[7] == "1",
                        bundle_value = v[8].toDoubleOrNull() ?: 0.0, min_amount = v[9].toDoubleOrNull() ?: 0.0, max_amount = v[10].toDoubleOrNull() ?: 0.0))
                    n++
                }
                pf.renameTo(java.io.File(filesDir, "import_packages.done.tsv"))
                android.util.Log.i("HageImport", "Imported packages: $n")
            }
            val prices = db.priceDao().getAll()
            val codeByName = mapOf("casri bundle" to "134", "dhamays unlimited" to "137", "vip bundle" to "136")
            val now = java.time.Instant.now().toString()
            var added = 0; var withPkg = 0
            f.readLines().drop(1).map { it.trimStart('﻿') }.filter { it.isNotBlank() }.forEach { line ->
                val c = line.split(",")
                val sender = c.getOrNull(0).orEmpty().filter { it.isDigit() }.takeLast(9)
                if (sender.length < 9) return@forEach
                val recharge = c.getOrNull(1).orEmpty().filter { it.isDigit() }.takeLast(9)
                val bundle = c.getOrNull(2).orEmpty().trim()
                val price = c.getOrNull(3)?.trim()?.toDoubleOrNull() ?: 0.0
                val status = c.getOrNull(4)?.trim()?.ifBlank { null } ?: "Active"
                val notes = c.drop(5).joinToString(",").trim()
                val existing = db.customerDao().getAll().firstOrNull { it.phone.takeLast(9) == sender }
                val code = codeByName[bundle.lowercase()]
                val pkg = code?.let { k -> com.wareejiye.system.data.Categories.bundleFor(prices, k, price)
                    ?: com.wareejiye.system.data.Categories.cheapest(prices, k, if (price > 0) price else 1000.0) }
                db.customerDao().upsert((existing ?: com.wareejiye.system.data.CustomerEntity(
                    id = java.util.UUID.randomUUID().toString(), phone = sender, recharge_number = recharge,
                    preferred_service = bundle, preferred_provider = "", name = null, created_at = now, transaction_count = 0
                )).copy(recharge_number = recharge.ifBlank { existing?.recharge_number.orEmpty() }, status = status,
                    notes = notes.ifBlank { existing?.notes.orEmpty() },
                    preferred_service = pkg?.service ?: bundle.ifBlank { existing?.preferred_service.orEmpty() }))
                if (existing == null) added++
                if (pkg != null) { com.wareejiye.system.data.HageRepository(db).setCustomerPackageExact(sender, pkg.id, pkg.provider); withPkg++ }
            }
            // Keep the file until packages exist so the categories get linked on a later start (re-import is safe).
            if (prices.isNotEmpty()) f.renameTo(java.io.File(filesDir, "import_customers.done.csv"))
            android.util.Log.i("HageImport", "Imported customers: $added new, $withPkg with a package category, ${prices.size} packages on phone")
        } }
        if (!mig.getBoolean("phones_0_rollback", false)) appScope.launch {
            fun strip(p: String) = if (p.length == 10 && p[0] == '0' && p.all { it.isDigit() }) p.substring(1) else p
            db.customerDao().getAll().forEach { c ->
                val ph = strip(c.phone); val rc = strip(c.recharge_number)
                if (ph != c.phone || rc != c.recharge_number) db.customerDao().upsert(c.copy(phone = ph, recharge_number = rc))
            }
            db.customerPackageDao().getAll().forEach { p -> strip(p.sender).let { if (it != p.sender) db.customerPackageDao().upsert(p.copy(sender = it)) } }
            db.blockedDao().getAll().forEach { b -> strip(b.phone).let { if (it != b.phone) db.blockedDao().upsert(b.copy(phone = it)) } }
            mig.edit().putBoolean("phones_0_rollback", true).apply()
            val telesom = db.simRouteDao().getAll().firstOrNull { it.enabled && it.network.equals("Telesom", ignoreCase = true) }
            val failed = db.smsDao().getAll().filter { it.direction == "outbound-failed" && it.sim_type.startsWith("auto_") }
            failed.forEach { m ->
                if (com.wareejiye.system.data.SmsOut.send(this@HageApplication, db, strip(m.phone), m.body, telesom?.id, m.sim_type)) db.smsDao().delete(m.id)
            }
            android.util.Log.i("HageMigrate", "0-prefix rolled back; resent ${failed.size} failed automatic SMS")
        }
        // No demo/sample data: a new install starts empty (sample rows used to come back whenever orders were cleared).
    }

    companion object {
        lateinit var instance: HageApplication
            private set
    }
}
