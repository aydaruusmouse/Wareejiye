import { useHageLiveQuery } from '@/hooks/useHageLiveQuery';
import { Link } from 'react-router-dom';
import {
  getAlertsForUi,
  getCustomersForUi,
  getDevicesForUi,
  getPreOrdersForUi,
  getSimRoutesForUi,
  getTransactionsForUi,
} from '@/db/platform';
import { formatCurrency } from '@/utils/helpers';

export function Dashboard() {
  const transactions = useHageLiveQuery(() => getTransactionsForUi(), []) ?? [];
  const customers = useHageLiveQuery(async () => (await getCustomersForUi()).length, []) ?? 0;
  const simRoutes = useHageLiveQuery(() => getSimRoutesForUi(), []) ?? [];
  const devices = useHageLiveQuery(() => getDevicesForUi(), []) ?? [];
  const alerts = useHageLiveQuery(() => getAlertsForUi(), []) ?? [];
  const preOrders = useHageLiveQuery(() => getPreOrdersForUi(), []) ?? [];

  const counts = { Pending: 0, Processing: 0, Successful: 0, Unsuccessful: 0, Invalid: 0, Blocked: 0 };
  let totalSales = 0;
  for (const t of transactions) {
    if (t.status in counts) counts[t.status as keyof typeof counts]++;
    if (t.status === 'Successful') totalSales += t.price;
  }

  const totalBalance = simRoutes.reduce((s, r) => s + r.balance, 0);

  return (
    <div>
      <h2 className="page-title">Dashboard</h2>

      {alerts.map((a) => (
        <div key={a.id} className="alert-banner">{a.message}</div>
      ))}

      <div className="sim-balance-card">
        <div className="sim-balance-label">Total SIM Balance</div>
        <div className="sim-balance-value">{formatCurrency(totalBalance)}</div>
        <div style={{ fontSize: '0.75rem', color: 'var(--text-muted)', marginTop: '0.25rem' }}>
          {simRoutes.length} active routes
        </div>
      </div>

      <div className="kpi-grid">
        <div className="kpi-card"><div className="kpi-value">{customers}</div><div className="kpi-label">Customers</div></div>
        <div className="kpi-card kpi-card--success"><div className="kpi-value">{formatCurrency(totalSales)}</div><div className="kpi-label">Total Sales</div></div>
        <div className="kpi-card kpi-card--danger"><div className="kpi-value">{counts.Unsuccessful}</div><div className="kpi-label">Unsuccessful</div></div>
        <div className="kpi-card kpi-card--info"><div className="kpi-value">{counts.Processing}</div><div className="kpi-label">Processing</div></div>
        <div className="kpi-card kpi-card--warning"><div className="kpi-value">{counts.Invalid}</div><div className="kpi-label">Invalid</div></div>
        <div className="kpi-card"><div className="kpi-value">{counts.Pending}</div><div className="kpi-label">Pending</div></div>
        <div className="kpi-card"><div className="kpi-value">{counts.Blocked}</div><div className="kpi-label">Blocked</div></div>
        <div className="kpi-card"><div className="kpi-value">{preOrders.filter((p) => p.status === 'Waiting').length}</div><div className="kpi-label">Pre-Orders</div></div>
      </div>

      <div className="detail-section">
        <div className="detail-section-title">Devices</div>
        {devices.map((d) => (
          <div key={d.id} className="card">
            <div className="card-header">
              <span className="card-title">{d.name}</span>
              <span className="device-status">
                <span className={`device-status-dot device-status-dot--${d.online ? 'online' : 'offline'}`} />
                {d.online ? 'Online' : 'Offline'}
              </span>
            </div>
            <div className="tx-meta">{d.sim_label} · Module {d.module} · 🔋 {d.battery}%</div>
          </div>
        ))}
      </div>

      <Link to="/transactions" className="btn btn-primary" style={{ width: '100%' }}>View All Transactions</Link>
    </div>
  );
}
