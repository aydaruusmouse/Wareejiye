export type TransactionStatus =
  | 'Pending'
  | 'Processing'
  | 'Successful'
  | 'Unsuccessful'
  | 'Invalid'
  | 'Scheduled'
  | 'Blocked'
  | 'Cancelled';

export interface ActivityEvent {
  id: string;
  timestamp: string;
  message: string;
  type: 'status' | 'retry' | 'system' | 'error' | 'info';
}

export interface AuditEntry {
  id: string;
  timestamp: string;
  actor: string;
  action: string;
  details?: string;
}

export interface Transaction {
  id: string;
  business: string;
  provider: string;
  service: string;
  sender: string;
  recharge: string;
  price: number;
  data: number;
  profit: number;
  channel: string;
  account_no: string;
  sim_no: string;
  seller: string;
  status: TransactionStatus;
  process_time: string | null;
  created_at: string;
  scheduled_at: string | null;
  activity: ActivityEvent[];
  audit: AuditEntry[];
  sms_fingerprint?: string;
  failure_reason?: string;
}

export interface Customer {
  id: string;
  phone: string;
  recharge_number: string;
  preferred_service: string;
  preferred_provider: string;
  name?: string;
  created_at: string;
  transaction_count: number;
}

export interface BlockedCustomer {
  id: string;
  phone: string;
  reason: string;
  blocked_at: string;
  blocked_by: string;
}

export interface CustomerPackage {
  id: string;
  customer_number: string;
  provider: string;
  service: string;
  price: number;
  active: boolean;
  schedule: 'daily' | 'weekly' | 'monthly';
  next_run: string | null;
  created_at: string;
}

export interface SimRoute {
  id: string;
  sim_no: string;
  account_no: string;
  network: string;
  service: string;
  balance: number;
  enabled: boolean;
  sim_pin: string;
  device_id: string;
  min_balance: number;
}

export interface Device {
  id: string;
  name: string;
  sim_label: string;
  module: 'A' | 'B' | 'both';
  online: boolean;
  battery: number;
  last_seen: string;
}

export interface PreOrder {
  id: string;
  sender: string;
  recharge: string;
  service: string;
  price: number;
  status: 'Waiting' | 'Completed' | 'Failed' | 'Expired';
  created_at: string;
  expires_at: string;
}

export interface Invoice {
  id: string;
  invoice_number: string;
  amount: number;
  status: 'Due' | 'Paid';
  due_date: string;
  paid_at: string | null;
  description: string;
}

export interface PriceEntry {
  id: string;
  amount: number;
  service: string;
  provider: string;
  data_cost: number;
}

export interface SmsMessage {
  id: string;
  phone: string;
  body: string;
  direction: 'inbound' | 'outbound';
  sim_type: 'provider_a' | 'provider_b';
  timestamp: string;
  processed: boolean;
}

export interface BusinessAlert {
  id: string;
  type: 'low_balance' | 'device_offline' | 'batch_failure' | 'info';
  message: string;
  read: boolean;
  created_at: string;
}

export interface User {
  id: string;
  username: string;
  first_name: string;
  last_name: string;
  role: 'admin' | 'operator';
  ownership_role: 'OWNER' | 'MEMBER';
  business: string;
}

export interface AppSettings {
  id: string;
  module_a_enabled: boolean;
  module_b_enabled: boolean;
  poll_interval_ms: number;
  confirmation_timeout_ms: number;
  business: string;
  provider_a_sim: string;
  last_processed_sms_at: string | null;
}
