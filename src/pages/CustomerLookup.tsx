import { useState } from 'react';
import { useLiveQuery } from 'dexie-react-hooks';
import { db } from '@/db/database';
import { StatusBadge } from '@/components/StatusBadge';
import { formatCurrency, formatDate } from '@/utils/helpers';

export function CustomerLookup() {
  const [phone, setPhone] = useState('');
  const [searched, setSearched] = useState('');

  const transactions = useLiveQuery(
    () => searched
      ? db.transactions.filter((t) => t.sender === searched || t.recharge === searched).toArray()
      : [],
    [searched]
  ) ?? [];

  const smsMessages = useLiveQuery(
    () => searched ? db.smsMessages.where('phone').equals(searched).toArray() : [],
    [searched]
  ) ?? [];

  const handleSearch = () => setSearched(phone);

  return (
    <div>
      <h2 className="page-title">Customer Lookup</h2>

      <div style={{ display: 'flex', gap: '0.5rem', marginBottom: '1rem' }}>
        <input
          className="search-bar"
          style={{ margin: 0, flex: 1 }}
          placeholder="Enter phone number..."
          value={phone}
          onChange={(e) => setPhone(e.target.value)}
          onKeyDown={(e) => e.key === 'Enter' && handleSearch()}
        />
        <button className="btn btn-primary" onClick={handleSearch}>Search</button>
      </div>

      {searched && (
        <>
          <div className="detail-section">
            <div className="detail-section-title">Transactions for {searched}</div>
            {transactions.length === 0 ? (
              <div className="empty-state">No transactions found.</div>
            ) : (
              transactions.map((tx) => (
                <div key={tx.id} className="card">
                  <div className="card-header">
                    <span>{formatCurrency(tx.price)}</span>
                    <StatusBadge status={tx.status} />
                  </div>
                  <div className="tx-meta">{tx.service} · {formatDate(tx.created_at)}</div>
                </div>
              ))
            )}
          </div>

          <div className="detail-section">
            <div className="detail-section-title">SMS Messages</div>
            {smsMessages.length === 0 ? (
              <div className="empty-state">No SMS messages found.</div>
            ) : (
              smsMessages.map((s) => (
                <div key={s.id} className="card">
                  <div className="tx-meta">
                    <div>{s.direction === 'inbound' ? '↓' : '↑'} {s.sim_type}</div>
                    <div style={{ marginTop: '0.25rem', whiteSpace: 'pre-wrap' }}>{s.body}</div>
                    <div>{formatDate(s.timestamp)}</div>
                  </div>
                </div>
              ))
            )}
          </div>
        </>
      )}
    </div>
  );
}
