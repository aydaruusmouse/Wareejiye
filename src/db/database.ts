import Dexie, { type Table } from 'dexie';
import type {
  AppSettings,
  BlockedCustomer,
  BusinessAlert,
  Customer,
  CustomerPackage,
  Device,
  Invoice,
  PreOrder,
  PriceEntry,
  SimRoute,
  SmsMessage,
  Transaction,
  User,
} from '@/types';

export class HageDatabase extends Dexie {
  transactions!: Table<Transaction, string>;
  customers!: Table<Customer, string>;
  blockedCustomers!: Table<BlockedCustomer, string>;
  customerPackages!: Table<CustomerPackage, string>;
  simRoutes!: Table<SimRoute, string>;
  devices!: Table<Device, string>;
  preOrders!: Table<PreOrder, string>;
  invoices!: Table<Invoice, string>;
  priceTable!: Table<PriceEntry, string>;
  smsMessages!: Table<SmsMessage, string>;
  businessAlerts!: Table<BusinessAlert, string>;
  users!: Table<User, string>;
  settings!: Table<AppSettings, string>;
  smsFingerprints!: Table<{ fingerprint: string; created_at: string }, string>;

  constructor() {
    super('HageSystemDB');

    this.version(1).stores({
      transactions: 'id, status, sender, recharge, created_at, business, scheduled_at',
      customers: 'id, phone, recharge_number',
      blockedCustomers: 'id, phone',
      customerPackages: 'id, customer_number, active',
      simRoutes: 'id, sim_no, network, service, device_id, enabled',
      devices: 'id, online, module',
      preOrders: 'id, status, created_at, expires_at',
      invoices: 'id, status, invoice_number',
      priceTable: 'id, amount, service, provider',
      smsMessages: 'id, phone, sim_type, processed, timestamp',
      businessAlerts: 'id, type, read, created_at',
      users: 'id, username',
      settings: 'id',
      smsFingerprints: 'fingerprint, created_at',
    });
  }
}

export const db = new HageDatabase();
