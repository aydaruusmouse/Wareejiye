import { NavLink, Outlet, useLocation } from 'react-router-dom';
import './Layout.css';

const NAV_ITEMS = [
  { path: '/', label: 'Dashboard', icon: '📊' },
  { path: '/transactions', label: 'Transactions', icon: '💳' },
  { path: '/customers', label: 'Customers', icon: '👥' },
  { path: '/devices', label: 'Devices', icon: '📱' },
  { path: '/more', label: 'More', icon: '☰' },
];

export function Layout() {
  const location = useLocation();
  const isDetail = location.pathname.includes('/transaction/');

  return (
    <div className="app-layout">
      <header className="app-header">
        <div className="header-brand">
          <span className="header-logo">H</span>
          <div>
            <h1 className="header-title">Hage System</h1>
            <span className="header-subtitle">smartlink · Operator Console</span>
          </div>
        </div>
      </header>

      <main className={`app-main ${isDetail ? 'app-main--detail' : ''}`}>
        <Outlet />
      </main>

      {!isDetail && (
        <nav className="bottom-nav">
          {NAV_ITEMS.map((item) => (
            <NavLink
              key={item.path}
              to={item.path}
              end={item.path === '/'}
              className={({ isActive }) => `nav-item ${isActive ? 'nav-item--active' : ''}`}
            >
              <span className="nav-icon">{item.icon}</span>
              <span className="nav-label">{item.label}</span>
            </NavLink>
          ))}
        </nav>
      )}
    </div>
  );
}
