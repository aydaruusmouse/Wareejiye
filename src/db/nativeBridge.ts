export interface HageAndroidBridge {
  isNative(): string;
  getTransactions(): string;
  getTransactionById(id: string): string;
  getCustomers(): string;
  getSimRoutes(): string;
  getPriceTable(): string;
  getDevices(): string;
  simulatePayment(smsBody: string): string;
  resendTransaction(id: string): string;
  cancelTransaction(id: string): string;
  scheduleTransaction(id: string, scheduledAt: string): string;
  resolveInvalidTransaction(id: string, recharge: string, service: string, addToDirectory: boolean): string;
}

declare global {
  interface Window {
    HageAndroid?: HageAndroidBridge;
  }
}

export function isAndroidApp(): boolean {
  return typeof window.HageAndroid?.isNative === 'function';
}

function parseJson<T>(raw: string | undefined, fallback: T): T {
  if (!raw) return fallback;
  try { return JSON.parse(raw) as T; } catch { return fallback; }
}

export async function nativeGetTransactions() {
  return parseJson<Record<string, unknown>[]>(window.HageAndroid?.getTransactions(), []);
}

export async function nativeGetTransactionById(id: string) {
  const raw = window.HageAndroid?.getTransactionById(id);
  if (!raw || raw === 'null') return undefined;
  return parseJson<Record<string, unknown>>(raw, undefined);
}

export async function nativeGetCustomers() {
  return parseJson<Record<string, unknown>[]>(window.HageAndroid?.getCustomers(), []);
}

export async function nativeGetSimRoutes() {
  return parseJson<Record<string, unknown>[]>(window.HageAndroid?.getSimRoutes(), []);
}

export async function nativeGetPriceTable() {
  return parseJson<Record<string, unknown>[]>(window.HageAndroid?.getPriceTable(), []);
}

export async function nativeGetDevices() {
  return parseJson<Record<string, unknown>[]>(window.HageAndroid?.getDevices(), []);
}

export async function nativeSimulatePayment(smsBody: string): Promise<string | null> {
  const id = window.HageAndroid?.simulatePayment(smsBody);
  return id && id.length > 0 ? id : null;
}

export async function nativeResendTransaction(id: string) {
  return window.HageAndroid?.resendTransaction(id) === 'true';
}

export async function nativeCancelTransaction(id: string) {
  return window.HageAndroid?.cancelTransaction(id) === 'true';
}

export async function nativeScheduleTransaction(id: string, scheduledAt: string) {
  return window.HageAndroid?.scheduleTransaction(id, scheduledAt) === 'true';
}

export async function nativeResolveInvalidTransaction(
  id: string, recharge: string, service: string, addToDirectory: boolean
) {
  return window.HageAndroid?.resolveInvalidTransaction(id, recharge, service, addToDirectory) === 'true';
}
