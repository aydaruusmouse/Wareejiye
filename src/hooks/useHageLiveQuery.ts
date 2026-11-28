import { useEffect, useState } from 'react';
import { useLiveQuery } from 'dexie-react-hooks';
import { isAndroidApp } from '@/db/nativeBridge';

const ANDROID_POLL_MS = 2500;

export function useHageLiveQuery<T>(
  fetcher: () => Promise<T>,
  deps: unknown[] = []
): T | undefined {
  const [androidData, setAndroidData] = useState<T | undefined>();

  useEffect(() => {
    if (!isAndroidApp()) return;
    let cancelled = false;
    const load = async () => {
      try {
        const result = await fetcher();
        if (!cancelled) setAndroidData(result);
      } catch (e) {
        console.error('Hage live query failed', e);
      }
    };
    load();
    const timer = setInterval(load, ANDROID_POLL_MS);
    return () => { cancelled = true; clearInterval(timer); };
  }, deps);

  const webData = useLiveQuery(
    isAndroidApp() ? async () => undefined as unknown as T : fetcher,
    deps
  );

  return isAndroidApp() ? androidData : webData;
}
