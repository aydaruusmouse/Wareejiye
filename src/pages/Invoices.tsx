import { useState } from 'react';
import { useLiveQuery } from 'dexie-react-hooks';
import { db } from '@/db/database';
import { formatCurrency, formatDate } from '@/utils/helpers';

export function Invoices() {
  const [tab, setTab] = useState<'Due' | 'Paid' | 'All'>('Due');
  const invoices = useLiveQuery(() => db.invoices.toArray(), []) ?? [];

  const filtered = tab === 'All' ? invoices : invoices.filter((i) => i.status === tab);

  return (
    <div>
      <h2 className="page-title">Invoices & Billing</h2>

      <div className="filter-tabs">
        {(['Due', 'Paid', 'All'] as const).map((t) => (
          <button key={t} className={`filter-tab ${tab === t ? 'filter-tab--active' : ''}`} onClick={() => setTab(t)}>
            {t}
          </button>
        ))}
      </div>

      {filtered.map((inv) => (
        <div key={inv.id} className="card">
          <div className="card-header">
            <span style={{ fontWeight: 600 }}>{inv.invoice_number}</span>
            <span style={{
              fontSize: '0.7rem', padding: '0.15rem 0.5rem', borderRadius: '999px',
              background: inv.status === 'Due' ? 'var(--warning)' : 'var(--success)', color: 'white',
            }}>{inv.status}</span>
          </div>
          <div className="tx-meta">
            <div>{inv.description}</div>
            <div style={{ fontSize: '1.1rem', fontWeight: 700, margin: '0.25rem 0' }}>{formatCurrency(inv.amount)}</div>
            <div>Due: {formatDate(inv.due_date)}</div>
          </div>
          {inv.status === 'Due' && (
            <button className="btn btn-secondary btn-sm" style={{ marginTop: '0.5rem' }}>Support</button>
          )}
        </div>
      ))}
    </div>
  );
}
