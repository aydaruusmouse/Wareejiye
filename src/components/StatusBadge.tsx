import { STATUS_COLORS } from '@/utils/helpers';
import type { TransactionStatus } from '@/types';
import './StatusBadge.css';

interface StatusBadgeProps {
  status: TransactionStatus;
  size?: 'sm' | 'md';
}

export function StatusBadge({ status, size = 'sm' }: StatusBadgeProps) {
  return (
    <span
      className={`status-badge status-badge--${size}`}
      style={{ backgroundColor: STATUS_COLORS[status] }}
    >
      {status}
    </span>
  );
}
