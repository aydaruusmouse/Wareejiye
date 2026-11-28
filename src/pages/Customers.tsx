import { useState } from 'react';
import { useHageLiveQuery } from '@/hooks/useHageLiveQuery';
import {
  getBlockedCustomersForUi,
  getCustomerPackagesForUi,
  getCustomersForUi,
} from '@/db/platform';
import { formatDate } from '@/utils/helpers';

type Tab = 'mobile' | 'blocked' | 'packages';

export function Customers() {
  const [tab, setTab] = useState<Tab>('mobile');
  const [search, setSearch] = useState('');

  const customers = useHageLiveQuery(() => getCustomersForUi(), []) ?? [];
  const blocked = useHageLiveQuery(() => getBlockedCustomersForUi(), []) ?? [];
  const packages = useHageLiveQuery(() => getCustomerPackagesForUi(), []) ?? [];

  const filteredCustomers = customers.filter(
    (c) => !search || c.phone.includes(search) || c.name?.toLowerCase().includes(search.toLowerCase())
  );

  return (
    <div>
      <h2 className="page-title">Customers</h2>

      <input
        className="search-bar"
        placeholder="Search by phone number..."
        value={search}
        onChange={(e) => setSearch(e.target.value)}
      />

      <div className="filter-tabs">
        {(['mobile', 'blocked', 'packages'] as Tab[]).map((t) => (
          <button
            key={t}
            className={`filter-tab ${tab === t ? 'filter-tab--active' : ''}`}
            onClick={() => setTab(t)}
          >
            {t === 'mobile' ? 'Mobile Customers' : t === 'blocked' ? 'Blocked' : 'Packages'}
          </button>
        ))}
      </div>

      {tab === 'mobile' && (
        filteredCustomers.length === 0 ? (
          <div className="empty-state">No customers found.</div>
        ) : (
          filteredCustomers.map((c) => (
            <div key={c.id} className="card">
              <div className="card-header">
                <span style={{ fontWeight: 600 }}>{c.name ?? c.phone}</span>
                <span style={{ fontSize: '0.75rem', color: 'var(--text-muted)' }}>{c.transaction_count} orders</span>
              </div>
              <div className="tx-meta">
                <div>📱 {c.phone}</div>
                <div>→ {c.recharge_number} ({c.preferred_provider})</div>
                <div>Bundle: {c.preferred_service}</div>
              </div>
            </div>
          ))
        )
      )}

      {tab === 'blocked' && (
        blocked.length === 0 ? (
          <div className="empty-state">No blocked customers.</div>
        ) : (
          blocked.map((b) => (
            <div key={b.id} className="card">
              <div style={{ fontWeight: 600 }}>{b.phone}</div>
              <div className="tx-meta">{b.reason} · Blocked {formatDate(b.blocked_at)}</div>
            </div>
          ))
        )
      )}

      {tab === 'packages' && (
        packages.length === 0 ? (
          <div className="empty-state">No standing packages configured.</div>
        ) : (
          packages.map((p) => (
            <div key={p.id} className="card">
              <div className="card-header">
                <span style={{ fontWeight: 600 }}>{p.customer_number}</span>
                <span style={{ color: p.active ? 'var(--success)' : 'var(--text-muted)', fontSize: '0.75rem' }}>
                  {p.active ? 'Active' : 'Inactive'}
                </span>
              </div>
              <div className="tx-meta">
                {p.service} · {p.provider} · {p.schedule}
              </div>
            </div>
          ))
        )
      )}
    </div>
  );
}
