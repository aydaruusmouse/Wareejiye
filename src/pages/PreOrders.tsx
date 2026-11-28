import { useState } from 'react';
import { useLiveQuery } from 'dexie-react-hooks';
import { db } from '@/db/database';
import { formatCurrency, formatDate } from '@/utils/helpers';

export function PreOrders() {
  const [filter, setFilter] = useState<string>('All');
  const preOrders = useLiveQuery(() => db.preOrders.orderBy('created_at').reverse().toArray(), []) ?? [];

  const counts = { Total: preOrders.length, Waiting: 0, Completed: 0, Failed: 0, Expired: 0 };
  for (const p of preOrders) counts[p.status as keyof typeof counts]++;

  const filtered = filter === 'All' ? preOrders : preOrders.filter((p) => p.status === filter);

  return (
    <div>
      <h2 className="page-title">Pre-Orders</h2>

      <div className="kpi-grid" style={{ gridTemplateColumns: 'repeat(4, 1fr)' }}>
        {(['Total', 'Waiting', 'Completed', 'Failed'] as const).map((k) => (
          <div key={k} className="kpi-card" onClick={() => setFilter(k === 'Total' ? 'All' : k)} style={{ cursor: 'pointer' }}>
            <div className="kpi-value">{counts[k]}</div>
            <div className="kpi-label">{k}</div>
          </div>
        ))}
      </div>

      {filtered.length === 0 ? (
        <div className="empty-state">No pre-orders.</div>
      ) : (
        filtered.map((p) => (
          <div key={p.id} className="card">
            <div className="card-header">
              <span style={{ fontWeight: 600 }}>{formatCurrency(p.price)}</span>
              <span style={{
                fontSize: '0.7rem',
                padding: '0.15rem 0.5rem',
                borderRadius: '999px',
                background: p.status === 'Waiting' ? 'var(--warning)' : p.status === 'Completed' ? 'var(--success)' : 'var(--danger)',
                color: 'white',
              }}>{p.status}</span>
            </div>
            <div className="tx-meta">
              <div>{p.sender} → {p.recharge}</div>
              <div>{p.service}</div>
              <div>Expires: {formatDate(p.expires_at)}</div>
            </div>
          </div>
        ))
      )}
    </div>
  );
}
