import type { TransactionStatus } from '@/types';

export const STATUS_COLORS: Record<TransactionStatus, string> = {
  Pending: '#eab308',
  Processing: '#3b82f6',
  Successful: '#22c55e',
  Unsuccessful: '#ef4444',
  Invalid: '#f97316',
  Scheduled: '#8b5cf6',
  Blocked: '#6b7280',
  Cancelled: '#9ca3af',
};

export function formatCurrency(amount: number): string {
  return `$${amount.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
}

export function formatDate(iso: string | null): string {
  if (!iso) return '—';
  return new Date(iso).toLocaleString('en-US', {
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  });
}

export function formatPhone(phone: string): string {
  if (!phone) return '—';
  return phone.replace(/(\d{3})(\d{3})(\d{3})/, '$1 $2 $3');
}

export const SAMPLE_SMS = `Adeegsadaha: 650123456
Lacagta: $5,500.00
Lambarka helaya: 657654321
Adeegga: Dhamays Unlimited
Transaction: TXN20260625001`;

export const SAMPLE_SMS_NEW_CUSTOMER = `Adeegsadaha: 650999888
Lacagta: $5,500.00
Transaction: TXN20260625002`;
