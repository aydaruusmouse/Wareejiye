import { v4 as uuid } from 'uuid';
import { db } from '@/db/database';
import type {
  ActivityEvent,
  AuditEntry,
  Transaction,
  TransactionStatus,
} from '@/types';

function now(): string {
  return new Date().toISOString();
}

export async function createTransaction(
  data: Omit<Transaction, 'id' | 'created_at' | 'activity' | 'audit' | 'process_time' | 'scheduled_at'> & {
    activity?: ActivityEvent[];
    audit?: AuditEntry[];
  }
): Promise<Transaction> {
  const tx: Transaction = {
    ...data,
    id: uuid(),
    created_at: now(),
    process_time: null,
    scheduled_at: null,
    activity: data.activity ?? [
      {
        id: uuid(),
        timestamp: now(),
        message: `Transaction created with status ${data.status}`,
        type: 'status',
      },
    ],
    audit: data.audit ?? [
      {
        id: uuid(),
        timestamp: now(),
        actor: 'System',
        action: 'create',
        details: `Status: ${data.status}`,
      },
    ],
  };
  await db.transactions.add(tx);
  return tx;
}

export async function updateTransaction(
  id: string,
  updates: Partial<Transaction>,
  auditActor = 'System',
  auditAction = 'update'
): Promise<Transaction | undefined> {
  const existing = await db.transactions.get(id);
  if (!existing) return undefined;

  const audit: AuditEntry[] = [
    ...existing.audit,
    {
      id: uuid(),
      timestamp: now(),
      actor: auditActor,
      action: auditAction,
      details: JSON.stringify(updates),
    },
  ];

  await db.transactions.update(id, { ...updates, audit });
  return { ...existing, ...updates, audit };
}

export async function addActivity(
  id: string,
  message: string,
  type: ActivityEvent['type'] = 'info'
): Promise<void> {
  const tx = await db.transactions.get(id);
  if (!tx) return;
  const event: ActivityEvent = { id: uuid(), timestamp: now(), message, type };
  await db.transactions.update(id, { activity: [...tx.activity, event] });
}

export async function getTransactionsByStatus(status: TransactionStatus): Promise<Transaction[]> {
  return db.transactions.where('status').equals(status).toArray();
}

export async function getTodayTransactions(): Promise<Transaction[]> {
  const start = new Date();
  start.setHours(0, 0, 0, 0);
  const all = await db.transactions.orderBy('created_at').reverse().toArray();
  return all.filter((t) => new Date(t.created_at) >= start);
}

export async function getTransactionCounts(): Promise<Record<string, number>> {
  const all = await db.transactions.toArray();
  const counts: Record<string, number> = {
    total: all.length,
    Pending: 0,
    Processing: 0,
    Successful: 0,
    Unsuccessful: 0,
    Invalid: 0,
    Scheduled: 0,
    Blocked: 0,
    Cancelled: 0,
  };
  for (const t of all) {
    counts[t.status] = (counts[t.status] ?? 0) + 1;
  }
  return counts;
}

export async function isDuplicateFingerprint(fingerprint: string): Promise<boolean> {
  const existing = await db.smsFingerprints.get(fingerprint);
  return !!existing;
}

export async function saveFingerprint(fingerprint: string): Promise<void> {
  await db.smsFingerprints.put({ fingerprint, created_at: now() });
}

export async function getCustomerByPhone(phone: string) {
  return db.customers.where('phone').equals(phone).first();
}

export async function isBlocked(phone: string): Promise<boolean> {
  const blocked = await db.blockedCustomers.where('phone').equals(phone).first();
  return !!blocked;
}

export async function getPriceForAmount(amount: number) {
  return db.priceTable.where('amount').equals(amount).first();
}

export async function getAvailableSimRoute(provider: string, service: string) {
  const routes = await db.simRoutes
    .filter((r) => r.enabled && r.network === provider && r.service === service && r.balance >= r.min_balance)
    .toArray();

  for (const route of routes) {
    const device = await db.devices.get(route.device_id);
    if (device?.online) return route;
  }
  return null;
}

export async function resendTransaction(id: string, actor: string): Promise<Transaction | undefined> {
  const tx = await updateTransaction(id, { status: 'Pending', failure_reason: undefined }, actor, 'reSend');
  if (tx) await addActivity(id, 'Operator requested reSend → Pending', 'retry');
  return tx;
}

export async function scheduleTransaction(
  id: string,
  scheduledAt: string,
  actor: string
): Promise<Transaction | undefined> {
  const tx = await updateTransaction(id, { status: 'Scheduled', scheduled_at: scheduledAt }, actor, 'schedule');
  if (tx) await addActivity(id, `Scheduled for ${new Date(scheduledAt).toLocaleString()}`, 'info');
  return tx;
}

export async function cancelTransaction(id: string, actor: string): Promise<Transaction | undefined> {
  const tx = await updateTransaction(id, { status: 'Cancelled' }, actor, 'cancel');
  if (tx) await addActivity(id, 'Order cancelled by operator', 'status');
  return tx;
}

export async function resolveInvalidTransaction(
  id: string,
  recharge: string,
  service: string,
  addToDirectory: boolean,
  actor: string
): Promise<Transaction | undefined> {
  const tx = await db.transactions.get(id);
  if (!tx) return undefined;

  const priceEntry = await db.priceTable
    .filter((p) => p.service === service)
    .first();

  const updates: Partial<Transaction> = {
    recharge,
    service,
    status: 'Pending',
    provider: priceEntry?.provider ?? tx.provider,
    data: priceEntry?.data_cost ?? tx.data,
    profit: tx.price - (priceEntry?.data_cost ?? tx.data),
  };

  if (addToDirectory) {
    const existing = await getCustomerByPhone(tx.sender);
    if (!existing) {
      await db.customers.add({
        id: uuid(),
        phone: tx.sender,
        recharge_number: recharge,
        preferred_service: service,
        preferred_provider: priceEntry?.provider ?? tx.provider,
        created_at: now(),
        transaction_count: 1,
      });
    }
  }

  const result = await updateTransaction(id, updates, actor, 'resolve_invalid');
  if (result) await addActivity(id, 'Invalid transaction resolved → Pending', 'status');
  return result;
}
