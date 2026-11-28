import {
  isAndroidApp,
  nativeCancelTransaction,
  nativeGetCustomers,
  nativeGetDevices,
  nativeGetPriceTable,
  nativeGetSimRoutes,
  nativeGetTransactionById,
  nativeGetTransactions,
  nativeResendTransaction,
  nativeResolveInvalidTransaction,
  nativeScheduleTransaction,
  nativeSimulatePayment,
} from '@/db/nativeBridge';
import { db } from '@/db/database';
import type { Customer, Device, PriceEntry, SimRoute, Transaction } from '@/types';

function mapNativeTx(row: Record<string, unknown>): Transaction {
  return {
    id: String(row.id),
    business: String(row.business ?? 'smartlink'),
    provider: String(row.provider ?? ''),
    service: String(row.service ?? ''),
    sender: String(row.sender ?? ''),
    recharge: String(row.recharge ?? ''),
    price: Number(row.price ?? 0),
    data: Number(row.data ?? 0),
    profit: Number(row.profit ?? 0),
    channel: String(row.channel ?? ''),
    account_no: String(row.account_no ?? ''),
    sim_no: String(row.sim_no ?? ''),
    seller: String(row.seller ?? 'System'),
    status: row.status as Transaction['status'],
    process_time: (row.process_time as string) ?? null,
    created_at: String(row.created_at ?? ''),
    scheduled_at: (row.scheduled_at as string) ?? null,
    activity: JSON.parse(String(row.activity_json ?? '[]')),
    audit: JSON.parse(String(row.audit_json ?? '[]')),
    sms_fingerprint: row.sms_fingerprint as string | undefined,
    failure_reason: row.failure_reason as string | undefined,
  };
}

function mapNativeCustomer(row: Record<string, unknown>): Customer {
  return {
    id: String(row.id),
    phone: String(row.phone),
    recharge_number: String(row.recharge_number),
    preferred_service: String(row.preferred_service),
    preferred_provider: String(row.preferred_provider),
    name: row.name as string | undefined,
    created_at: String(row.created_at),
    transaction_count: Number(row.transaction_count ?? 0),
  };
}

function mapNativeSimRoute(row: Record<string, unknown>): SimRoute {
  return {
    id: String(row.id),
    sim_no: String(row.sim_no),
    account_no: String(row.account_no),
    network: String(row.network),
    service: String(row.service),
    balance: Number(row.balance ?? 0),
    enabled: Boolean(row.enabled),
    sim_pin: String(row.sim_pin ?? ''),
    device_id: String(row.device_id ?? ''),
    min_balance: Number(row.min_balance ?? 0),
  };
}

export async function getTransactionsForUi(): Promise<Transaction[]> {
  if (isAndroidApp()) return (await nativeGetTransactions()).map(mapNativeTx);
  return db.transactions.orderBy('created_at').reverse().toArray();
}

export async function getTransactionById(id: string): Promise<Transaction | undefined> {
  if (isAndroidApp()) {
    const row = await nativeGetTransactionById(id);
    return row ? mapNativeTx(row) : undefined;
  }
  return db.transactions.get(id);
}

export async function getCustomersForUi(): Promise<Customer[]> {
  if (isAndroidApp()) return (await nativeGetCustomers()).map(mapNativeCustomer);
  return db.customers.toArray();
}

export async function getSimRoutesForUi(): Promise<SimRoute[]> {
  if (isAndroidApp()) return (await nativeGetSimRoutes()).map(mapNativeSimRoute);
  return db.simRoutes.toArray();
}

export async function getDevicesForUi(): Promise<Device[]> {
  if (isAndroidApp()) return (await nativeGetDevices()) as Device[];
  return db.devices.toArray();
}

export async function getPriceTableForUi(): Promise<PriceEntry[]> {
  if (isAndroidApp()) {
    return (await nativeGetPriceTable()).map((row) => ({
      id: String(row.id),
      amount: Number(row.amount ?? 0),
      service: String(row.service),
      provider: String(row.provider),
      data_cost: Number(row.data_cost ?? 0),
    }));
  }
  return db.priceTable.toArray();
}

export async function getPreOrdersForUi() {
  if (isAndroidApp()) return [];
  return db.preOrders.toArray();
}

export async function getAlertsForUi() {
  if (isAndroidApp()) return [];
  return db.businessAlerts.filter((a) => !a.read).toArray();
}

export async function getBlockedCustomersForUi() {
  if (isAndroidApp()) return [];
  return db.blockedCustomers.toArray();
}

export async function getCustomerPackagesForUi() {
  if (isAndroidApp()) return [];
  return db.customerPackages.toArray();
}

export async function getInvoicesForUi() {
  if (isAndroidApp()) return [];
  return db.invoices.toArray();
}

export async function getSmsMessagesForUi() {
  if (isAndroidApp()) return [];
  return db.smsMessages.orderBy('timestamp').reverse().limit(50).toArray();
}

export async function simulatePaymentSms(smsBody: string): Promise<string | null> {
  if (isAndroidApp()) return nativeSimulatePayment(smsBody);
  const { simulateIncomingPayment } = await import('@/modules/moduleA/smsReader');
  return simulateIncomingPayment(smsBody);
}

export async function resendTransaction(id: string) {
  if (isAndroidApp()) return nativeResendTransaction(id);
  const { resendTransaction: resend } = await import('@/db/repositories');
  return resend(id, '638860066');
}

export async function cancelTransaction(id: string) {
  if (isAndroidApp()) return nativeCancelTransaction(id);
  const { cancelTransaction: cancel } = await import('@/db/repositories');
  return cancel(id, '638860066');
}

export async function scheduleTransaction(id: string, scheduledAt: string) {
  if (isAndroidApp()) return nativeScheduleTransaction(id, scheduledAt);
  const { scheduleTransaction: schedule } = await import('@/db/repositories');
  return schedule(id, scheduledAt, '638860066');
}

export async function resolveInvalidTransaction(
  id: string, recharge: string, service: string, addToDirectory: boolean
) {
  if (isAndroidApp()) return nativeResolveInvalidTransaction(id, recharge, service, addToDirectory);
  const { resolveInvalidTransaction: resolve } = await import('@/db/repositories');
  return resolve(id, recharge, service, addToDirectory, '638860066');
}
