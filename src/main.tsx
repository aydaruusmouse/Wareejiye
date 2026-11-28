import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from '@/App';
import { isAndroidApp } from '@/db/nativeBridge';
import { seedDatabase } from '@/db/seed';
import { startBackgroundServices } from '@/services/backgroundServices';
import '@/styles/global.css';

async function bootstrap() {
  if (!isAndroidApp()) {
    await seedDatabase();
    await startBackgroundServices();
  }
  createRoot(document.getElementById('root')!).render(
    <StrictMode>
      <App />
    </StrictMode>
  );
}

bootstrap().catch(console.error);
