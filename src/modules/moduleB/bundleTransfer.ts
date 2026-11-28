import { db } from '@/db/database';
import {
  addActivity,
  getAvailableSimRoute,
  updateTransaction,
} from '@/db/repositories';
import type { SimRoute, Transaction } from '@/types';

const CONFIRMATION_SUCCESS = /success|completed|delivered|waa la diray/i;
const CONFIRMATION_FAILURE = /failed|error|invalid|rejected|khalad/i;

export interface DispatchResult {
  success: boolean;
  reason?: string;
  confirmationSms?: string;
}

export async function executeUssdDispatch(
  route: SimRoute,
  recharge: string,
  service: string
): Promise<DispatchResult> {
  await new Promise((r) => setTimeout(r, 1500));

  if (route.balance < route.min_balance) {
    return { success: false, reason: 'Insufficient SIM balance' };
  }

  if (!recharge || recharge.length < 9) {
    return { success: false, reason: 'Invalid recharge number' };
  }

  const failChance = recharge.endsWith('0') ? 0.3 : 0.05;
  if (Math.random() < failChance) {
    return {
      success: false,
      reason: 'Carrier rejected send',
      confirmationSms: `Bundle transfer to ${recharge} FAILED. Insufficient network credit.`,
    };
  }

  const cost = await db.priceTable.filter((p) => p.service === service).first();
  const bundleCost = cost?.data_cost ?? 1000;

  await db.simRoutes.update(route.id, { balance: route.balance - bundleCost });

  return {
    success: true,
    confirmationSms: `Success! ${service} bundle delivered to ${recharge}. Ref: BDL${Date.now()}`,
  };
}

export function parseConfirmationSms(body: string): 'success' | 'failure' | 'unknown' {
  if (CONFIRMATION_SUCCESS.test(body)) return 'success';
  if (CONFIRMATION_FAILURE.test(body)) return 'failure';
  return 'unknown';
}

export async function processPendingTransaction(tx: Transaction): Promise<void> {
  if (!tx.recharge || !tx.service || tx.service === 'Unknown') {
    await updateTransaction(tx.id, { status: 'Unsuccessful', failure_reason: 'Missing recharge or service' });
    await addActivity(tx.id, 'Cannot dispatch: missing recharge or service', 'error');
    return;
  }

  const route = await getAvailableSimRoute(tx.provider, tx.service);
  if (!route) {
    await addActivity(tx.id, 'No available SIM route — waiting', 'info');
    return;
  }

  await updateTransaction(tx.id, {
    status: 'Processing',
    sim_no: route.sim_no,
    account_no: route.account_no,
  });
  await addActivity(tx.id, `Dispatch started via SIM ${route.sim_no}`, 'system');

  const result = await executeUssdDispatch(route, tx.recharge, tx.service);

  if (result.confirmationSms) {
    await db.smsMessages.add({
      id: `${Date.now()}-${Math.random().toString(36).slice(2)}`,
      phone: tx.provider,
      body: result.confirmationSms,
      direction: 'inbound',
      sim_type: 'provider_b',
      timestamp: new Date().toISOString(),
      processed: true,
    });
  }

  if (result.success) {
    await updateTransaction(tx.id, {
      status: 'Successful',
      process_time: new Date().toISOString(),
    });
    await addActivity(tx.id, 'Bundle delivered successfully', 'status');
  } else {
    await updateTransaction(tx.id, {
      status: 'Unsuccessful',
      failure_reason: result.reason,
    });
    await addActivity(tx.id, `Delivery failed: ${result.reason}`, 'error');
  }
}

export async function pollAndProcess(): Promise<void> {
  const pending = await db.transactions.where('status').equals('Pending').toArray();

  for (const tx of pending) {
    await processPendingTransaction(tx);
  }

  const scheduled = await db.transactions.where('status').equals('Scheduled').toArray();
  const now = new Date();
  for (const tx of scheduled) {
    if (tx.scheduled_at && new Date(tx.scheduled_at) <= now) {
      await updateTransaction(tx.id, { status: 'Pending', scheduled_at: null });
      await addActivity(tx.id, 'Scheduled time reached → Pending', 'status');
    }
  }
}

export async function checkSimBalances(): Promise<void> {
  const routes = await db.simRoutes.toArray();
  for (const route of routes) {
    if (route.balance < route.min_balance) {
      const existing = await db.businessAlerts
        .filter((a) => a.message.includes(route.sim_no) && !a.read)
        .first();
      if (!existing) {
        await db.businessAlerts.add({
          id: `${Date.now()}-${Math.random().toString(36).slice(2)}`,
          type: 'low_balance',
          message: `Low balance on SIM ${route.sim_no}: $${route.balance.toFixed(2)}`,
          read: false,
          created_at: new Date().toISOString(),
        });
      }
    }
  }
}
