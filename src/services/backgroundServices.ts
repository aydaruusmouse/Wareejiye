import { pollUnprocessedSms } from '@/modules/moduleA/smsReader';
import { checkSimBalances, pollAndProcess } from '@/modules/moduleB/bundleTransfer';
import { db } from '@/db/database';

let moduleAInterval: ReturnType<typeof setInterval> | null = null;
let moduleBInterval: ReturnType<typeof setInterval> | null = null;
let preOrderInterval: ReturnType<typeof setInterval> | null = null;

export async function startBackgroundServices(): Promise<void> {
  const settings = await db.settings.get('default');
  const pollMs = settings?.poll_interval_ms ?? 3000;

  stopBackgroundServices();

  if (settings?.module_a_enabled !== false) {
    moduleAInterval = setInterval(() => {
      pollUnprocessedSms().catch(console.error);
    }, pollMs);
  }

  if (settings?.module_b_enabled !== false) {
    moduleBInterval = setInterval(() => {
      pollAndProcess().catch(console.error);
      checkSimBalances().catch(console.error);
    }, pollMs);
  }

  preOrderInterval = setInterval(() => {
    cleanupPreOrders().catch(console.error);
  }, 60000);
}

export function stopBackgroundServices(): void {
  if (moduleAInterval) clearInterval(moduleAInterval);
  if (moduleBInterval) clearInterval(moduleBInterval);
  if (preOrderInterval) clearInterval(preOrderInterval);
  moduleAInterval = null;
  moduleBInterval = null;
  preOrderInterval = null;
}

async function cleanupPreOrders(): Promise<void> {
  const now = new Date();
  const preOrders = await db.preOrders.toArray();

  for (const po of preOrders) {
    if (po.status === 'Waiting' && new Date(po.expires_at) < now) {
      await db.preOrders.update(po.id, { status: 'Expired' });
    }
    if (po.status === 'Expired') {
      const expiredDays = (now.getTime() - new Date(po.expires_at).getTime()) / (1000 * 60 * 60 * 24);
      if (expiredDays > 2) {
        await db.preOrders.delete(po.id);
      }
    }
  }
}
