import { db } from '@/db/database';

export async function seedDatabase(): Promise<void> {
  const count = await db.transactions.count();
  if (count > 0) return;

  const now = new Date().toISOString();

  await db.settings.add({
    id: 'default',
    module_a_enabled: true,
    module_b_enabled: true,
    poll_interval_ms: 3000,
    confirmation_timeout_ms: 30000,
    business: 'smartlink',
    provider_a_sim: '638860066',
    last_processed_sms_at: null,
  });

  await db.users.add({
    id: '1',
    username: '638860066',
    first_name: 'Operator',
    last_name: 'Admin',
    role: 'admin',
    ownership_role: 'OWNER',
    business: 'smartlink',
  });

  await db.devices.bulkAdd([
    { id: 'dev-a', name: 'Provider A Phone', sim_label: 'eMoney SIM', module: 'A', online: true, battery: 87, last_seen: now },
    { id: 'dev-b', name: 'Provider B Phone', sim_label: 'SOMTEL SIM', module: 'B', online: true, battery: 62, last_seen: now },
  ]);

  await db.simRoutes.bulkAdd([
    {
      id: 'route-1',
      sim_no: '657400040',
      account_no: 'SIM_638860066',
      network: 'SOMTEL_SL',
      service: 'Dhamays Unlimited',
      balance: 125000,
      enabled: true,
      sim_pin: '1234',
      device_id: 'dev-b',
      min_balance: 5000,
    },
    {
      id: 'route-2',
      sim_no: '657400041',
      account_no: 'SIM_638860067',
      network: 'SOMTEL_SL',
      service: 'Casri Bundle',
      balance: 45000,
      enabled: true,
      sim_pin: '5678',
      device_id: 'dev-b',
      min_balance: 3000,
    },
  ]);

  await db.priceTable.bulkAdd([
    { id: 'p1', amount: 5500, service: 'Dhamays Unlimited', provider: 'SOMTEL_SL', data_cost: 4200 },
    { id: 'p2', amount: 3000, service: 'Casri Bundle', provider: 'SOMTEL_SL', data_cost: 2400 },
    { id: 'p3', amount: 10000, service: 'Dhamays Unlimited', provider: 'SOMTEL_SL', data_cost: 7800 },
    { id: 'p4', amount: 2000, service: 'Casri Bundle', provider: 'SOMTEL_SL', data_cost: 1600 },
  ]);

  await db.customers.bulkAdd([
    {
      id: 'c1',
      phone: '650123456',
      recharge_number: '657654321',
      preferred_service: 'Dhamays Unlimited',
      preferred_provider: 'SOMTEL_SL',
      name: 'Ahmed Hassan',
      created_at: now,
      transaction_count: 12,
    },
    {
      id: 'c2',
      phone: '650987654',
      recharge_number: '657111222',
      preferred_service: 'Casri Bundle',
      preferred_provider: 'SOMTEL_SL',
      name: 'Fatima Ali',
      created_at: now,
      transaction_count: 5,
    },
  ]);

  await db.invoices.bulkAdd([
    {
      id: 'inv1',
      invoice_number: 'INV-2026-0612',
      amount: 500000,
      status: 'Due',
      due_date: '2026-07-15',
      paid_at: null,
      description: 'Data stock top-up — June 2026',
    },
    {
      id: 'inv2',
      invoice_number: 'INV-2026-0510',
      amount: 350000,
      status: 'Paid',
      due_date: '2026-06-10',
      paid_at: '2026-06-08',
      description: 'Data stock top-up — May 2026',
    },
  ]);

  await db.preOrders.bulkAdd([
    {
      id: 'po1',
      sender: '650555123',
      recharge: '657888999',
      service: 'Dhamays Unlimited',
      price: 5500,
      status: 'Waiting',
      created_at: now,
      expires_at: new Date(Date.now() + 8 * 60000).toISOString(),
    },
  ]);
}
