import { useLiveQuery } from 'dexie-react-hooks';
import { db } from '@/db/database';
import { formatCurrency } from '@/utils/helpers';

export function Reports() {
  const transactions = useLiveQuery(() => db.transactions.toArray(), []) ?? [];

  let totalSales = 0;
  let totalProfit = 0;
  let successful = 0;
  let unsuccessful = 0;
  const byService: Record<string, { count: number; revenue: number }> = {};

  for (const t of transactions) {
    if (t.status === 'Successful') {
      successful++;
      totalSales += t.price;
      totalProfit += t.profit;
      const key = t.service || 'Unknown';
      if (!byService[key]) byService[key] = { count: 0, revenue: 0 };
      byService[key].count++;
      byService[key].revenue += t.price;
    }
    if (t.status === 'Unsuccessful') unsuccessful++;
  }

  const successRate = successful + unsuccessful > 0
    ? ((successful / (successful + unsuccessful)) * 100).toFixed(1)
    : '0';

  return (
    <div>
      <h2 className="page-title">Reports</h2>

      <div className="kpi-grid" style={{ gridTemplateColumns: 'repeat(2, 1fr)' }}>
        <div className="kpi-card kpi-card--success">
          <div className="kpi-value">{formatCurrency(totalSales)}</div>
          <div className="kpi-label">Total Sales</div>
        </div>
        <div className="kpi-card">
          <div className="kpi-value">{formatCurrency(totalProfit)}</div>
          <div className="kpi-label">Total Profit</div>
        </div>
        <div className="kpi-card kpi-card--info">
          <div className="kpi-value">{successRate}%</div>
          <div className="kpi-label">Success Rate</div>
        </div>
        <div className="kpi-card">
          <div className="kpi-value">{successful}</div>
          <div className="kpi-label">Successful Orders</div>
        </div>
      </div>

      <div className="detail-section">
        <div className="detail-section-title">Per-Service Breakdown</div>
        {Object.entries(byService).map(([service, data]) => (
          <div key={service} className="card">
            <div className="card-header">
              <span style={{ fontWeight: 600 }}>{service}</span>
              <span>{data.count} orders</span>
            </div>
            <div className="tx-meta">Revenue: {formatCurrency(data.revenue)}</div>
            <div className="progress-bar">
              <div
                className="progress-bar-fill"
                style={{ width: `${totalSales > 0 ? (data.revenue / totalSales) * 100 : 0}%` }}
              />
            </div>
          </div>
        ))}
        {Object.keys(byService).length === 0 && (
          <div className="empty-state">No completed transactions yet.</div>
        )}
      </div>
    </div>
  );
}
