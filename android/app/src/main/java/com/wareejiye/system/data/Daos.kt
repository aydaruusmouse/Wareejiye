package com.wareejiye.system.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions ORDER BY created_at DESC")
    suspend fun getAll(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE status = :status ORDER BY created_at ASC")
    suspend fun getByStatus(status: String): List<TransactionEntity>

    /** Bundle orders ready to dial. Exchange orders are paid out by ExchangeEngine, never here. */
    @Query("SELECT * FROM transactions WHERE status = 'Pending' AND hold_reason IS NULL AND service != 'Exchange' ORDER BY created_at ASC")
    suspend fun getDispatchable(): List<TransactionEntity>

    /** Exchange orders waiting to be paid back to the sender. */
    @Query("SELECT * FROM transactions WHERE status = 'Pending' AND hold_reason IS NULL AND service = 'Exchange' ORDER BY created_at ASC")
    suspend fun getPendingExchange(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE status = 'PreOrder' AND sender = :sender AND price = :amount AND created_at >= :since ORDER BY created_at ASC LIMIT 1")
    suspend fun findOpenPreOrder(sender: String, amount: Double, since: String): TransactionEntity?

    /** The order that carries this exact payment fingerprint ("txn:<Tix>"), to match a merchant-report
     *  row back to the SMS order it belongs to (verify-before-pay). */
    @Query("SELECT * FROM transactions WHERE sms_fingerprint = :fp ORDER BY created_at DESC LIMIT 1")
    suspend fun getByFingerprint(fp: String): TransactionEntity?

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM transactions WHERE status = :status AND created_at < :before")
    suspend fun deleteOlderThan(status: String, before: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(tx: TransactionEntity)

    @Update
    suspend fun update(tx: TransactionEntity)
}

@Dao
interface CustomerDao {
    @Query("SELECT * FROM customers WHERE phone = :phone LIMIT 1")
    suspend fun getByPhone(phone: String): CustomerEntity?

    /** Customers without a phone number are never shown or synced. */
    @Query("SELECT * FROM customers WHERE TRIM(COALESCE(phone, '')) != ''")
    suspend fun getAll(): List<CustomerEntity>

    @Query("DELETE FROM customers WHERE TRIM(COALESCE(phone, '')) = ''")
    suspend fun deleteBlank()

    @Query("DELETE FROM customers WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(customer: CustomerEntity)
}

@Dao
interface SimRouteDao {
    @Query("SELECT * FROM sim_routes WHERE enabled = 1")
    suspend fun getEnabled(): List<SimRouteEntity>

    @Query("SELECT * FROM sim_routes")
    suspend fun getAll(): List<SimRouteEntity>

    @Query("SELECT * FROM sim_routes WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SimRouteEntity?

    @Query("DELETE FROM sim_routes WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(route: SimRouteEntity)

    @Update
    suspend fun update(route: SimRouteEntity)
}

@Dao
interface SmsDao {
    @Query("SELECT * FROM sms_messages WHERE processed = 0 AND sim_type = 'provider_a'")
    suspend fun getUnprocessedProviderA(): List<SmsMessageEntity>

    @Query("SELECT * FROM sms_messages ORDER BY timestamp DESC")
    suspend fun getAll(): List<SmsMessageEntity>

    /** SMS from [since] onward, newest first — what a ledger sweep reads instead of the whole inbox. */
    @Query("SELECT * FROM sms_messages WHERE timestamp >= :since ORDER BY timestamp DESC")
    suspend fun getSince(since: String): List<SmsMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(sms: SmsMessageEntity)

    @Query("UPDATE sms_messages SET processed = 1 WHERE id = :id")
    suspend fun markProcessed(id: String)

    /** Delivery report for an outgoing SMS: outbound (sent) / outbound-delivered / outbound-failed. */
    @Query("UPDATE sms_messages SET direction = :direction WHERE id = :id")
    suspend fun setDirection(id: String, direction: String)

    @Query("DELETE FROM sms_messages WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface FingerprintDao {
    @Query("SELECT fingerprint FROM sms_fingerprints WHERE fingerprint = :fp LIMIT 1")
    suspend fun exists(fp: String): String?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(fp: SmsFingerprintEntity)
}

@Dao
interface BlockedDao {
    @Query("SELECT * FROM blocked_customers WHERE phone = :phone LIMIT 1")
    suspend fun getByPhone(phone: String): BlockedCustomerEntity?

    @Query("SELECT * FROM blocked_customers ORDER BY blocked_at DESC")
    suspend fun getAll(): List<BlockedCustomerEntity>

    @Query("DELETE FROM blocked_customers WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM blocked_customers WHERE phone = :phone")
    suspend fun deleteByPhone(phone: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: BlockedCustomerEntity)
}

@Dao
interface PriceDao {
    @Query("SELECT * FROM price_table WHERE amount = :amount LIMIT 1")
    suspend fun getByAmount(amount: Double): PriceEntryEntity?

    @Query("SELECT * FROM price_table WHERE service = :service LIMIT 1")
    suspend fun getByService(service: String): PriceEntryEntity?

    /** Price validation: the enabled package for this bundle whose price equals the amount paid. */
    @Query("SELECT * FROM price_table WHERE service = :service AND amount = :amount AND enabled = 1 LIMIT 1")
    suspend fun getMatch(service: String, amount: Double): PriceEntryEntity?

    @Query("SELECT * FROM price_table WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): PriceEntryEntity?

    @Query("SELECT * FROM price_table ORDER BY amount, service")
    suspend fun getAll(): List<PriceEntryEntity>

    @Query("DELETE FROM price_table WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: PriceEntryEntity)
}

@Dao
interface CustomerPackageDao {
    @Query("SELECT * FROM customer_packages ORDER BY created_at DESC")
    suspend fun getAll(): List<CustomerPackageEntity>

    @Query("SELECT * FROM customer_packages WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CustomerPackageEntity?

    @Query("SELECT * FROM customer_packages WHERE sender = :sender AND enabled = 1 ORDER BY created_at DESC LIMIT 1")
    suspend fun getEnabledBySender(sender: String): CustomerPackageEntity?

    @Query("SELECT * FROM customer_packages WHERE sender = :sender LIMIT 1")
    suspend fun getAnyBySender(sender: String): CustomerPackageEntity?

    @Query("DELETE FROM customer_packages WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: CustomerPackageEntity)
}

@Dao
interface DeviceDao {
    @Query("SELECT * FROM devices")
    suspend fun getAll(): List<DeviceEntity>

    @Query("SELECT * FROM devices WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DeviceEntity?

    @Query("DELETE FROM devices WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(device: DeviceEntity)
}

@Dao
interface PayoutLedgerDao {
    @Query("SELECT * FROM payout_ledger ORDER BY sent_at DESC")
    suspend fun getAll(): List<PayoutLedgerEntity>

    @Query("SELECT * FROM payout_ledger WHERE sent_at >= :since ORDER BY sent_at DESC")
    suspend fun getSince(since: String): List<PayoutLedgerEntity>

    /** A payout's Tix is unique, so re-sweeping the same SMS never duplicates a row or loses its flag. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfNew(entry: PayoutLedgerEntity)

    @Query("UPDATE payout_ledger SET order_id = :orderId WHERE tix = :tix")
    suspend fun linkOrder(tix: String, orderId: String?)

    @Query("UPDATE payout_ledger SET is_double = :flag WHERE tix = :tix")
    suspend fun setDouble(tix: String, flag: Boolean)

    @Query("DELETE FROM payout_ledger WHERE sent_at < :before")
    suspend fun deleteOlderThan(before: String)
}

@Dao
interface ReceiptLedgerDao {
    @Query("SELECT * FROM receipt_ledger ORDER BY received_at DESC")
    suspend fun getAll(): List<ReceiptLedgerEntity>

    @Query("SELECT * FROM receipt_ledger WHERE received_at >= :since ORDER BY received_at DESC")
    suspend fun getSince(since: String): List<ReceiptLedgerEntity>

    /** A payment's ref is unique, so re-sweeping the same SMS never duplicates a row. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfNew(entry: ReceiptLedgerEntity)

    @Query("UPDATE receipt_ledger SET order_id = :orderId WHERE ref = :ref")
    suspend fun linkOrder(ref: String, orderId: String?)

    @Query("DELETE FROM receipt_ledger WHERE received_at < :before")
    suspend fun deleteOlderThan(before: String)
}

@Dao
interface InvoiceDao {
    @Query("SELECT * FROM invoices ORDER BY created_at DESC")
    suspend fun getAll(): List<InvoiceEntity>

    @Query("SELECT * FROM invoices WHERE status = :status ORDER BY created_at DESC")
    suspend fun getByStatus(status: String): List<InvoiceEntity>

    @Query("DELETE FROM invoices WHERE id = :id")
    suspend fun delete(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(invoice: InvoiceEntity)
}
