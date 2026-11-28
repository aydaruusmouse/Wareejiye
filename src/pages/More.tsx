import { Link, Routes, Route } from 'react-router-dom';
import { PreOrders } from '@/pages/PreOrders';
import { Invoices } from '@/pages/Invoices';
import { Messaging } from '@/pages/Messaging';
import { Reports } from '@/pages/Reports';
import { Support } from '@/pages/Support';
import { Profile } from '@/pages/Profile';
import { CustomerLookup } from '@/pages/CustomerLookup';
import { SimulatePayment } from '@/pages/SimulatePayment';

const MENU_ITEMS = [
  { path: '/more/lookup', label: 'Customer Lookup', icon: '🔍', desc: 'Search transactions & SMS' },
  { path: '/more/pre-orders', label: 'Pre-Orders', icon: '📋', desc: 'Unpaid order queue' },
  { path: '/more/invoices', label: 'Invoices & Billing', icon: '🧾', desc: 'Data stock invoices' },
  { path: '/more/messaging', label: 'Messaging', icon: '💬', desc: 'SMS & alerts' },
  { path: '/more/reports', label: 'Reports', icon: '📈', desc: 'Sales analytics' },
  { path: '/more/support', label: 'Support', icon: '🆘', desc: 'Help centre' },
  { path: '/more/profile', label: 'Profile & Settings', icon: '⚙️', desc: 'Account settings' },
  { path: '/more/simulate', label: 'Simulate Payment', icon: '🧪', desc: 'Test Module A SMS reader' },
];

function MoreMenu() {
  return (
    <div>
      <h2 className="page-title">More</h2>
      {MENU_ITEMS.map((item) => (
        <Link key={item.path} to={item.path} className="tx-card" style={{ display: 'block', textDecoration: 'none', color: 'inherit' }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: '0.75rem' }}>
            <span style={{ fontSize: '1.5rem' }}>{item.icon}</span>
            <div>
              <div style={{ fontWeight: 600, fontSize: '0.9rem' }}>{item.label}</div>
              <div className="tx-meta">{item.desc}</div>
            </div>
          </div>
        </Link>
      ))}
    </div>
  );
}

export function More() {
  return (
    <Routes>
      <Route index element={<MoreMenu />} />
      <Route path="lookup" element={<CustomerLookup />} />
      <Route path="pre-orders" element={<PreOrders />} />
      <Route path="invoices" element={<Invoices />} />
      <Route path="messaging" element={<Messaging />} />
      <Route path="reports" element={<Reports />} />
      <Route path="support" element={<Support />} />
      <Route path="profile" element={<Profile />} />
      <Route path="simulate" element={<SimulatePayment />} />
    </Routes>
  );
}
