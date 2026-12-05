package com.hage.system

import android.app.Application
import com.hage.system.data.HageRoomDatabase
import com.hage.system.data.SeedData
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
        db = HageRoomDatabase.get(this)
        // One-time rollback of the 0-prefix change (0634411977 → 634411977), then resend failed automatic SMS once.
        val mig = getSharedPreferences("hage_migrations", MODE_PRIVATE)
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
                if (com.hage.system.data.SmsOut.send(this@HageApplication, db, strip(m.phone), m.body, telesom?.id, m.sim_type)) db.smsDao().delete(m.id)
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
