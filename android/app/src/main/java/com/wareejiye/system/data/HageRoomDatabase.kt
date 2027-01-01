package com.wareejiye.system.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TransactionEntity::class,
        CustomerEntity::class,
        SimRouteEntity::class,
        SmsMessageEntity::class,
        SmsFingerprintEntity::class,
        BlockedCustomerEntity::class,
        PriceEntryEntity::class,
        CustomerPackageEntity::class,
        DeviceEntity::class,
        InvoiceEntity::class,
        PayoutLedgerEntity::class,
        ReceiptLedgerEntity::class,
    ],
    version = 11,
    exportSchema = false
)
abstract class HageRoomDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun customerDao(): CustomerDao
    abstract fun simRouteDao(): SimRouteDao
    abstract fun smsDao(): SmsDao
    abstract fun fingerprintDao(): FingerprintDao
    abstract fun blockedDao(): BlockedDao
    abstract fun priceDao(): PriceDao
    abstract fun customerPackageDao(): CustomerPackageDao
    abstract fun deviceDao(): DeviceDao
    abstract fun invoiceDao(): InvoiceDao
    abstract fun payoutLedgerDao(): PayoutLedgerDao
    abstract fun receiptLedgerDao(): ReceiptLedgerDao

    companion object {
        /** Customer status/notes, transaction hold_reason, and a package for every directory customer. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE customers ADD COLUMN status TEXT NOT NULL DEFAULT 'Active'")
                db.execSQL("ALTER TABLE customers ADD COLUMN notes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transactions ADD COLUMN hold_reason TEXT")
                // Old rule created new-customer orders as Invalid; new rule is Pending awaiting assignment.
                db.execSQL(
                    "UPDATE transactions SET status = 'Pending', hold_reason = '$HOLD_AWAITING_ASSIGNMENT' " +
                        "WHERE status IN ('Pending', 'Invalid') AND (recharge = '' OR service IN ('', 'Unknown'))"
                )
                // Module A now resolves the bundle from customer_packages only, so keep existing customers auto-resolving.
                db.execSQL(
                    "INSERT INTO customer_packages (id, business, provider, service, sender, enabled, auto_send, price, data_cost, created_at) " +
                        "SELECT 'mig-' || c.id, 'smartlink', c.preferred_provider, c.preferred_service, c.phone, 1, 1, " +
                        "COALESCE((SELECT amount FROM price_table p WHERE p.service = c.preferred_service LIMIT 1), 0), " +
                        "COALESCE((SELECT data_cost FROM price_table p WHERE p.service = c.preferred_service LIMIT 1), 0), " +
                        "c.created_at FROM customers c " +
                        "WHERE c.preferred_service != '' AND c.phone NOT IN (SELECT sender FROM customer_packages)"
                )
            }
        }

        /** Package business (tenant) and the pre-order flag. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE price_table ADD COLUMN business TEXT NOT NULL DEFAULT 'smartlink'")
                db.execSQL("ALTER TABLE transactions ADD COLUMN is_preorder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE transactions SET is_preorder = 1 WHERE status IN ('PreOrder', 'TimedOut')")
            }
        }

        /** Payment currency on orders and the bundle value (reseller balance used) on packages — for profit. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN currency TEXT NOT NULL DEFAULT 'USD'")
                // Older orders: big amounts (e.g. 2,500) were Somaliland shillings.
                db.execSQL("UPDATE transactions SET currency = 'SLSH' WHERE price >= 100")
                db.execSQL("ALTER TABLE price_table ADD COLUMN bundle_value REAL NOT NULL DEFAULT 0")
            }
        }

        /** Package min/max payment range and the customer balance (excess / partial payments). */
        /** Customer referrals. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE customers ADD COLUMN referred_by TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE customers ADD COLUMN referral_paid INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE price_table ADD COLUMN min_amount REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE price_table ADD COLUMN max_amount REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE customers ADD COLUMN balance REAL NOT NULL DEFAULT 0")
            }
        }

        /** Exchange orders: rate, amount paid back to the sender, its currency and the payout reference. */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN exchange_rate REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transactions ADD COLUMN payout_amount REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transactions ADD COLUMN payout_currency TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE transactions ADD COLUMN payout_ref TEXT NOT NULL DEFAULT ''")
            }
        }

        /** Payout ledger: a record of every ZAAD payout SMS, for review and double-send detection. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS payout_ledger (" +
                        "tix TEXT NOT NULL PRIMARY KEY, " +
                        "recipient TEXT NOT NULL, " +
                        "amount REAL NOT NULL, " +
                        "currency TEXT NOT NULL, " +
                        "sent_at TEXT NOT NULL, " +
                        "sms_id TEXT NOT NULL, " +
                        "order_id TEXT, " +
                        "is_double INTEGER NOT NULL DEFAULT 0, " +
                        "created_at TEXT NOT NULL)"
                )
            }
        }

        /** Receipt ledger: a record of every incoming payment SMS, to count payments against payouts. */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS receipt_ledger (" +
                        "ref TEXT NOT NULL PRIMARY KEY, " +
                        "tix TEXT NOT NULL, " +
                        "sender TEXT NOT NULL, " +
                        "amount REAL NOT NULL, " +
                        "currency TEXT NOT NULL, " +
                        "received_at TEXT NOT NULL, " +
                        "sms_id TEXT NOT NULL, " +
                        "order_id TEXT, " +
                        "created_at TEXT NOT NULL)"
                )
            }
        }

        /** Exchange orders: remember when the money-in was confirmed by the real merchant report. */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN merchant_confirmed INTEGER NOT NULL DEFAULT 0")
            }
        }

        @Volatile private var instance: HageRoomDatabase? = null

        fun get(context: Context): HageRoomDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    HageRoomDatabase::class.java,
                    "hage_system.db"
                )
                    .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
                    .fallbackToDestructiveMigration()
                    .build().also { instance = it }
            }
    }
}
