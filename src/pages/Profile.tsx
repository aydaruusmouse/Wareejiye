import { useLiveQuery } from 'dexie-react-hooks';
import { db } from '@/db/database';

export function Profile() {
  const user = useLiveQuery(() => db.users.get('1'), []);
  const settings = useLiveQuery(() => db.settings.get('default'), []);

  if (!user) return <div className="empty-state">Loading...</div>;

  return (
    <div>
      <h2 className="page-title">Profile & Settings</h2>

      <div className="card" style={{ textAlign: 'center', padding: '1.5rem' }}>
        <div style={{
          width: 64, height: 64, borderRadius: '50%', background: 'var(--accent)',
          display: 'flex', alignItems: 'center', justifyContent: 'center',
          fontSize: '1.5rem', fontWeight: 700, margin: '0 auto 0.75rem',
        }}>
          {user.first_name[0]}{user.last_name[0]}
        </div>
        <div style={{ fontWeight: 700, fontSize: '1.1rem' }}>{user.first_name} {user.last_name}</div>
        <div style={{ color: 'var(--text-muted)', fontSize: '0.85rem' }}>@{user.username}</div>
        <div style={{ marginTop: '0.5rem', fontSize: '0.8rem' }}>
          <span style={{ background: 'var(--accent)', padding: '0.15rem 0.5rem', borderRadius: '4px', marginRight: '0.25rem' }}>
            {user.role}
          </span>
          <span style={{ background: 'var(--bg-elevated)', padding: '0.15rem 0.5rem', borderRadius: '4px' }}>
            {user.ownership_role}
          </span>
        </div>
      </div>

      <div className="detail-section">
        <div className="detail-section-title">Account</div>
        <div className="card">
          {[
            ['Username', user.username],
            ['Business', user.business],
            ['Role', user.role],
            ['Ownership', user.ownership_role],
          ].map(([label, value]) => (
            <div key={label} className="detail-row">
              <span className="detail-label">{label}</span>
              <span className="detail-value">{value}</span>
            </div>
          ))}
        </div>
      </div>

      <div className="detail-section">
        <div className="detail-section-title">System Settings</div>
        <div className="card">
          {[
            ['Module A (SMS Reader)', settings?.module_a_enabled ? 'Enabled' : 'Disabled'],
            ['Module B (Bundle Transfer)', settings?.module_b_enabled ? 'Enabled' : 'Disabled'],
            ['Poll Interval', `${settings?.poll_interval_ms ?? 3000}ms`],
            ['Provider A SIM', settings?.provider_a_sim ?? '—'],
          ].map(([label, value]) => (
            <div key={label} className="detail-row">
              <span className="detail-label">{label}</span>
              <span className="detail-value">{value}</span>
            </div>
          ))}
        </div>
      </div>

      <button className="btn btn-secondary" style={{ width: '100%', marginBottom: '0.5rem' }}>
        Change Password
      </button>
      <button className="btn btn-secondary" style={{ width: '100%' }}>
        Settings
      </button>
    </div>
  );
}
