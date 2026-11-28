import { HashRouter, BrowserRouter, Routes, Route } from 'react-router-dom';
import { isAndroidApp } from '@/db/nativeBridge';
import { Layout } from '@/components/Layout';
import { Dashboard } from '@/pages/Dashboard';
import { Transactions } from '@/pages/Transactions';
import { TransactionDetail } from '@/pages/TransactionDetail';
import { Customers } from '@/pages/Customers';
import { Devices } from '@/pages/Devices';
import { More } from '@/pages/More';

const Router = isAndroidApp() ? HashRouter : BrowserRouter;

export function App() {
  return (
    <Router>
      <Routes>
        <Route element={<Layout />}>
          <Route index element={<Dashboard />} />
          <Route path="transactions" element={<Transactions />} />
          <Route path="transaction/:id" element={<TransactionDetail />} />
          <Route path="customers" element={<Customers />} />
          <Route path="devices" element={<Devices />} />
          <Route path="more/*" element={<More />} />
        </Route>
      </Routes>
    </Router>
  );
}
