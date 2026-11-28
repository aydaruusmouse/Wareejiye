import { useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { useHageLiveQuery } from '@/hooks/useHageLiveQuery';
import {
  cancelTransaction,
  getPriceTableForUi,
  getTransactionById,
  resendTransaction,
  resolveInvalidTransaction,
  scheduleTransaction,
} from '@/db/platform';
import { StatusBadge } from '@/components/StatusBadge';
import { formatCurrency, formatDate } from '@/utils/helpers';

export function TransactionDetail() {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const [showSchedule, setShowSchedule] = useState(false);
  const [scheduleTime, setScheduleTime] = useState('');
  const [resolveRecharge, setResolveRecharge] = useState('');
  const [resolveService, setResolveService] = useState('');
  const [addToDirectory, setAddToDirectory] = useState(true);

  const tx = useHageLiveQuery(() => (id ? getTransactionById(id) : Promise.resolve(undefined)), [id]);
  const services = useHageLiveQuery(() => getPriceTableForUi(), []) ?? [];

  if (!tx) {
    return <div className="empty-state">Transaction not found.</div>;
  }

  const handleResend = async () => { await resendTransaction(tx.id); };
  const handleCancel = async () => { await cancelTransaction(tx.id); };
  const handleSchedule = async () => {
    if (!scheduleTime) return;
    await scheduleTransaction(tx.id, new Date(scheduleTime).toISOString());
    setShowSchedule(false);
  };
  const handleResolve = async () => {
    if (!resolveRecharge || !resolveService) return;
    await resolveInvalidTransaction(tx.id, resolveRecharge, resolveService, addToDirectory);
  };

  return (
    <div>
      <button className="detail-back" onClick={() => navigate(-1)}>← Back</button>

      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '1rem' }}>
        <h2 className="page-title" style={{ margin: 0 }}>{formatCurrency(tx.price)}</h2>
        <StatusBadge status={tx.status} size="md" />
      </div>

      <div className="detail-section">
        <div className="detail-section-title">Details</div>
        <div className="card">
          {[
            ['Sender', tx.sender],
            ['Recharge', tx.recharge || '—'],
            ['Service', tx.service],
            ['Provider', tx.provider],
            ['Channel', tx.channel],
            ['SIM No', tx.sim_no || '—'],
            ['Account', tx.account_no || '—'],
            ['Profit', formatCurrency(tx.profit)],
            ['Seller', tx.seller],
            ['Created', formatDate(tx.created_at)],
            ['Processed', formatDate(tx.process_time)],
          ].map(([label, value]) => (
            <div key={label} className="detail-row">
              <span className="detail-label">{label}</span>
              <span className="detail-value">{value}</span>
            </div>
          ))}
        </div>
      </div>

      {tx.status === 'Invalid' && (
        <div className="detail-section">
          <div className="detail-section-title">Resolve Invalid Transaction</div>
          <div className="card">
            <div className="form-group">
              <label className="form-label">Recharge Number (Provider B)</label>
              <input
                className="form-input"
                value={resolveRecharge}
                onChange={(e) => setResolveRecharge(e.target.value)}
                placeholder="657654321"
              />
            </div>
            <div className="form-group">
              <label className="form-label">Bundle / Service</label>
              <select
                className="form-input"
                value={resolveService}
                onChange={(e) => setResolveService(e.target.value)}
              >
                <option value="">Select service...</option>
                {services.map((s) => (
                  <option key={s.id} value={s.service}>{s.service} — {formatCurrency(s.amount)}</option>
                ))}
              </select>
            </div>
            <label style={{ display: 'flex', alignItems: 'center', gap: '0.5rem', fontSize: '0.85rem', marginBottom: '0.75rem' }}>
              <input type="checkbox" checked={addToDirectory} onChange={(e) => setAddToDirectory(e.target.checked)} />
              Add customer to directory
            </label>
            <button className="btn btn-primary" onClick={handleResolve}>Save & Dispatch</button>
          </div>
        </div>
      )}

      {(tx.status === 'Unsuccessful' || tx.status === 'Successful') && (
        <div className="btn-group">
          {tx.status === 'Unsuccessful' && (
            <button className="btn btn-primary btn-sm" onClick={handleResend}>reSend</button>
          )}
          <button className="btn btn-secondary btn-sm" onClick={() => setShowSchedule(!showSchedule)}>Schedule</button>
          <button className="btn btn-danger btn-sm" onClick={handleCancel}>Cancel</button>
        </div>
      )}

      {showSchedule && (
        <div className="card" style={{ marginTop: '0.75rem' }}>
          <div className="form-group">
            <label className="form-label">Schedule for</label>
            <input
              type="datetime-local"
              className="form-input"
              value={scheduleTime}
              onChange={(e) => setScheduleTime(e.target.value)}
            />
          </div>
          <button className="btn btn-primary btn-sm" onClick={handleSchedule}>Confirm Schedule</button>
        </div>
      )}

      {tx.failure_reason && (
        <div className="alert-banner" style={{ marginTop: '1rem' }}>
          Failure: {tx.failure_reason}
        </div>
      )}

      <div className="detail-section">
        <div className="detail-section-title">Activity</div>
        <div className="card">
          {tx.activity.slice().reverse().map((a) => (
            <div key={a.id} className="activity-item">
              <div>{a.message}</div>
              <div className="activity-time">{formatDate(a.timestamp)}</div>
            </div>
          ))}
        </div>
      </div>

      <div className="detail-section">
        <div className="detail-section-title">Audit</div>
        <div className="card">
          {tx.audit.slice().reverse().map((a) => (
            <div key={a.id} className="activity-item">
              <div><strong>{a.actor}</strong> — {a.action}</div>
              <div className="activity-time">{formatDate(a.timestamp)}</div>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}
