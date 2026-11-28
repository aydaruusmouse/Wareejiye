import { useState } from 'react';
import { useLiveQuery } from 'dexie-react-hooks';
import { db } from '@/db/database';
import { formatDate } from '@/utils/helpers';

type Tab = 'sms' | 'updates' | 'alerts';

export function Messaging() {
  const [tab, setTab] = useState<Tab>('sms');

  const sms = useLiveQuery(() => db.smsMessages.orderBy('timestamp').reverse().limit(50).toArray(), []) ?? [];
  const alerts = useLiveQuery(() => db.businessAlerts.orderBy('created_at').reverse().toArray(), []) ?? [];

  return (
    <div>
      <h2 className="page-title">Messaging</h2>

      <div className="filter-tabs">
        {(['sms', 'updates', 'alerts'] as Tab[]).map((t) => (
          <button key={t} className={`filter-tab ${tab === t ? 'filter-tab--active' : ''}`} onClick={() => setTab(t)}>
            {t === 'sms' ? 'SMS' : t === 'updates' ? 'Updates' : 'Business Alerts'}
          </button>
        ))}
      </div>

      {tab === 'sms' && sms.map((s) => (
        <div key={s.id} className="card">
          <div className="tx-meta">
            <div>{s.direction === 'inbound' ? '↓ Inbound' : '↑ Outbound'} · {s.sim_type} · {s.phone}</div>
            <div style={{ margin: '0.35rem 0', whiteSpace: 'pre-wrap' }}>{s.body}</div>
            <div>{formatDate(s.timestamp)}</div>
          </div>
        </div>
      ))}

      {tab === 'updates' && (
        <div className="empty-state">Broadcast announcements will appear here.</div>
      )}

      {tab === 'alerts' && (
        alerts.length === 0 ? (
          <div className="empty-state">No alerts.</div>
        ) : (
          alerts.map((a) => (
            <div key={a.id} className={`card ${!a.read ? 'alert-banner' : ''}`}>
              <div style={{ fontSize: '0.75rem', color: 'var(--text-muted)' }}>{a.type}</div>
              <div style={{ margin: '0.25rem 0' }}>{a.message}</div>
              <div className="activity-time">{formatDate(a.created_at)}</div>
            </div>
          ))
        )
      )}
    </div>
  );
}
