export function Support() {
  return (
    <div>
      <h2 className="page-title">Support</h2>

      <div className="card">
        <h3 style={{ fontSize: '1rem', marginBottom: '0.75rem' }}>Help Centre</h3>
        <p style={{ fontSize: '0.85rem', color: 'var(--text-secondary)', marginBottom: '1rem' }}>
          Contact Adwaar Technologies support for billing disputes, technical issues, or account help.
        </p>

        <div style={{ display: 'flex', flexDirection: 'column', gap: '0.75rem' }}>
          <a href="https://wa.me/252610770101" target="_blank" rel="noopener noreferrer" className="btn btn-primary">
            WhatsApp +252 61 0770101
          </a>
          <a href="tel:+252610770101" className="btn btn-secondary">
            Phone Call
          </a>
          <a href="mailto:support@adwaar.com" className="btn btn-secondary">
            Email support@adwaar.com
          </a>
        </div>

        <div style={{ marginTop: '1rem', display: 'flex', alignItems: 'center', gap: '0.5rem', fontSize: '0.8rem' }}>
          <span className="device-status-dot device-status-dot--online" />
          <span style={{ color: 'var(--success)' }}>Support team online</span>
        </div>
      </div>
    </div>
  );
}
