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
        // No demo/sample data: a new install starts empty (sample rows used to come back whenever orders were cleared).
    }

    companion object {
        lateinit var instance: HageApplication
            private set
    }
}
