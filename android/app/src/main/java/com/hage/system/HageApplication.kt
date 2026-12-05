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
        // One-time: numbers to 0634411977 format, then resend the automatic SMS that failed.
        val prefs = getSharedPreferences("hage_migrations", MODE_PRIVATE)
        appScope.launch {
            com.hage.system.data.Phones.normalizeAll(db)
            if (!prefs.getBoolean("phones_0_resend", false)) {
                prefs.edit().putBoolean("phones_0_resend", true).apply()
                val n = com.hage.system.data.SmsOut.resendFailedAuto(this@HageApplication, db)
                android.util.Log.i("HageMigrate", "Numbers set to 0-format; resent $n failed automatic SMS")
            }
        }
        // No demo/sample data: a new install starts empty (sample rows used to come back whenever orders were cleared).
    }

    companion object {
        lateinit var instance: HageApplication
            private set
    }
}
