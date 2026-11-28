import { useState } from 'react';
import { useHageLiveQuery } from '@/hooks/useHageLiveQuery';
import { getSimRoutesForUi } from '@/db/platform';
import { formatCurrency } from '@/utils/helpers';

type Tab = 'devices' | 'routes' | 'register';

export function Devices() {
  const [tab, setTab] = useState<Tab>('devices');

  const routes = useHageLiveQuery(() => getSimRoutesForUi(), []) ?? [];

  return (
    <div>
      <h2 className="page-title">Devices & SIMs</h2>

      <div className="filter-tabs">
        {(['devices', 'routes', 'register'] as Tab[]).map((t) => (
          <button
            key={t}
            className={`filter-tab ${tab === t ? 'filter-tab--active' : ''}`}
            onClick={() => setTab(t)}
          >
            {t === 'devices' ? 'Devices' : t === 'routes' ? 'SIM Routes' : 'Register SIM'}
          </button>
        ))}
      </div>

      {tab === 'devices' && devices.map((d) => (
        <div key={d.id} className="card">
          <div className="card-header">
            <span style={{ fontWeight: 600 }}>{d.name}</span>
            <span className="device-status">
              <span className={`device-status-dot device-status-dot--${d.online ? 'online' : 'offline'}`} />
              {d.online ? 'Online' : 'Offline'}
            </span>
          </div>
          <div className="tx-meta">
            {d.sim_label} · Module {d.module} · 🔋 {d.battery}%
          </div>
        </div>
      ))}

      {tab === 'routes' && routes.map((r) => (
        <div key={r.id} className="card">
          <div className="card-header">
            <span style={{ fontWeight: 600 }}>SIM {r.sim_no}</span>
            <span style={{ color: r.enabled ? 'var(--success)' : 'var(--text-muted)', fontSize: '0.75rem' }}>
              {r.enabled ? 'Enabled' : 'Disabled'}
            </span>
          </div>
          <div className="tx-meta">
            <div>{r.network} · {r.service}</div>
            <div>Balance: {formatCurrency(r.balance)} · Account: {r.account_no}</div>
            <div className="progress-bar">
              <div
                className="progress-bar-fill"
                style={{ width: `${Math.min(100, (r.balance / 200000) * 100)}%` }}
              />
            </div>
          </div>
        </div>
      ))}

      {tab === 'register' && (
        <div className="card">
          <p style={{ fontSize: '0.85rem', color: 'var(--text-secondary)', marginBottom: '1rem' }}>
            Register a new SIM to add it to the dispatch pool.
          </p>
          <div className="form-group">
            <label className="form-label">SIM Number</label>
            <input className="form-input" placeholder="657400042" />
          </div>
          <div className="form-group">
            <label className="form-label">Network</label>
            <select className="form-input">
              <option>SOMTEL_SL</option>
            </select>
          </div>
          <div className="form-group">
            <label className="form-label">SIM PIN</label>
            <input className="form-input" type="password" placeholder="****" />
          </div>
          <button className="btn btn-primary">Register SIM</button>
        </div>
      )}
    </div>
  );
}
