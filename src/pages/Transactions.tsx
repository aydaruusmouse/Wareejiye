import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useHageLiveQuery } from '@/hooks/useHageLiveQuery';
import { getTransactionsForUi } from '@/db/platform';
import { StatusBadge } from '@/components/StatusBadge';
import { formatCurrency, formatDate } from '@/utils/helpers';
import type { TransactionStatus } from '@/types';

const FILTERS: (TransactionStatus | 'All')[] = [
  'All', 'Unsuccessful', 'Pending', 'Invalid', 'Processing', 'Scheduled',
];

export function Transactions() {
  const [filter, setFilter] = useState<TransactionStatus | 'All'>('All');
  const navigate = useNavigate();

  const transactions = useHageLiveQuery(async () => {
    const all = await getTransactionsForUi();
    const start = new Date();
    start.setHours(0, 0, 0, 0);
    return all.filter((t) => new Date(t.created_at) >= start);
  }, []) ?? [];

  const filtered = filter === 'All'
    ? transactions
    : transactions.filter((t) => t.status === filter);

  return (
    <div>
      <h2 className="page-title">Transactions</h2>

      <div className="filter-tabs">
        {FILTERS.map((f) => (
          <button
            key={f}
            className={`filter-tab ${filter === f ? 'filter-tab--active' : ''}`}
            onClick={() => setFilter(f)}
          >
            {f}
          </button>
        ))}
      </div>

      {filtered.length === 0 ? (
        <div className="empty-state">No transactions found for today.</div>
      ) : (
        filtered.map((tx) => (
          <div key={tx.id} className="tx-card" onClick={() => navigate(`/transaction/${tx.id}`)}>
            <div className="tx-card-top">
              <span className="tx-amount">{formatCurrency(tx.price)}</span>
              <StatusBadge status={tx.status} />
            </div>
            <div className="tx-meta">
              <div>{tx.sender} → {tx.recharge || '—'}</div>
              <div>{tx.service || 'Unknown service'} · {tx.channel}</div>
              <div>{formatDate(tx.created_at)}</div>
            </div>
          </div>
        ))
      )}
    </div>
  );
}
