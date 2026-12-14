package com.wareejiye.system.data

import java.time.Instant
import java.util.UUID

object SeedData {
    suspend fun seedIfEmpty(db: HageRoomDatabase) {
        if (db.transactionDao().getAll().isNotEmpty()) return
        val now = Instant.now().toString()

        db.priceDao().upsert(
            PriceEntryEntity("p1", 5500.0, "Dhamays Unlimited", "SOMTEL_SL", 4200.0, "1", true, true)
        )
        db.priceDao().upsert(
            PriceEntryEntity("p2", 3000.0, "Casri Bundle", "SOMTEL_SL", 2400.0, "2", true, true)
        )

        db.customerDao().upsert(
            CustomerEntity(
                id = "c1",
                phone = "650123456",
                recharge_number = "657654321",
                preferred_service = "Dhamays Unlimited",
                preferred_provider = "SOMTEL_SL",
                name = "Ahmed Hassan",
                created_at = now,
                transaction_count = 0
            )
        )

        db.simRouteDao().upsert(
            SimRouteEntity(
                id = "route-1",
                sim_no = "657400040",
                account_no = "SIM_638860066",
                network = "SOMTEL_SL",
                service = "Dhamays Unlimited",
                balance = 125000.0,
                enabled = true,
                sim_pin = "0000",
                device_id = "somtel",
                min_balance = 5000.0,
                subscription_id = -1
            )
        )

        db.simRouteDao().upsert(
            SimRouteEntity(
                id = "route-2",
                sim_no = "252657400040",
                account_no = "SIM_638860066",
                network = "ZAAD",
                service = "evc",
                balance = 5.18,
                enabled = true,
                sim_pin = "0000",
                device_id = "zaad",
                min_balance = 1.0,
                subscription_id = -1
            )
        )

        db.deviceDao().upsert(
            DeviceEntity(
                id = "somtel",
                name = "SOMTEL",
                subtitle = "smart2",
                password = "0000",
                device_type = "data",
                battery_percent = 85,
                online = true,
                sim1 = "252638860066",
                sim2 = "252657400040"
            )
        )
        db.deviceDao().upsert(
            DeviceEntity(
                id = "zaad",
                name = "Zaad",
                subtitle = "smart1",
                password = "0000",
                device_type = "evc",
                battery_percent = 72,
                online = true,
                sim1 = "252638860066",
                sim2 = ""
            )
        )

        db.customerPackageDao().upsert(
            CustomerPackageEntity(
                id = "cp0",
                business = "smartlink",
                provider = "SOMTEL_SL",
                service = "Dhamays Unlimited",
                sender = "650123456",
                enabled = true,
                auto_send = true,
                price = 5500.0,
                data_cost = 4200.0,
                created_at = now
            )
        )
        db.customerPackageDao().upsert(
            CustomerPackageEntity(
                id = "cp1",
                business = "smartlink",
                provider = "SOMTEL_SL",
                service = "Dhamays Unlimited",
                sender = "633063426",
                enabled = true,
                auto_send = true,
                price = 5500.0,
                data_cost = 4200.0,
                created_at = now
            )
        )

        db.invoiceDao().upsert(
            InvoiceEntity(
                id = "inv1",
                reference = "11384",
                title = "Smartlink Data",
                amount = 300.0,
                status = "Paid",
                created_at = now,
                due_date = now,
                paid_date = now
            )
        )
    }

    fun newId(): String = UUID.randomUUID().toString()
}
