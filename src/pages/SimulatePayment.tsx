import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { simulatePaymentSms } from '@/db/platform';
import { SAMPLE_SMS, SAMPLE_SMS_NEW_CUSTOMER } from '@/utils/helpers';

export function SimulatePayment() {
  const [smsBody, setSmsBody] = useState(SAMPLE_SMS);
  const [result, setResult] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const navigate = useNavigate();

  const handleSimulate = async () => {
    setLoading(true);
    setResult(null);
    try {
      const txId = await simulatePaymentSms(smsBody);
      if (txId) {
        setResult(`Transaction created: ${txId}`);
        setTimeout(() => navigate(`/transaction/${txId}`), 1500);
      } else {
        setResult('SMS processed but no transaction created (duplicate or invalid).');
      }
    } catch (e) {
      setResult(`Error: ${e instanceof Error ? e.message : 'Unknown error'}`);
    }
    setLoading(false);
  };

  return (
    <div>
      <h2 className="page-title">Simulate Payment (Module A)</h2>

      <p style={{ fontSize: '0.85rem', color: 'var(--text-secondary)', marginBottom: '1rem' }}>
        Simulate an incoming mobile-money SMS on the Provider A SIM. Module A will parse it and create a transaction record.
      </p>

      <div className="btn-group" style={{ marginBottom: '1rem' }}>
        <button className="btn btn-secondary btn-sm" onClick={() => setSmsBody(SAMPLE_SMS)}>
          Existing Customer
        </button>
        <button className="btn btn-secondary btn-sm" onClick={() => setSmsBody(SAMPLE_SMS_NEW_CUSTOMER)}>
          New Customer
        </button>
      </div>

      <div className="form-group">
        <label className="form-label">SMS Body</label>
        <textarea
          className="form-input"
          rows={8}
          value={smsBody}
          onChange={(e) => setSmsBody(e.target.value)}
          style={{ resize: 'vertical', fontFamily: 'monospace', fontSize: '0.8rem' }}
        />
      </div>

      <button className="btn btn-primary" onClick={handleSimulate} disabled={loading} style={{ width: '100%' }}>
        {loading ? 'Processing...' : 'Simulate Incoming SMS'}
      </button>

      {result && (
        <div className="card" style={{ marginTop: '1rem', borderColor: 'var(--accent)' }}>
          {result}
        </div>
      )}
    </div>
  );
}
