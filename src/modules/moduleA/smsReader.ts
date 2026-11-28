import { v4 as uuid } from 'uuid';
import { db } from '@/db/database';
import {
  createTransaction,
  getCustomerByPhone,
  getPriceForAmount,
  isBlocked,
  isDuplicateFingerprint,
  saveFingerprint,
} from '@/db/repositories';
import type { SmsMessage } from '@/types';

export interface ParsedPayment {
  sender_number: string;
  amount: number;
  recharge_number: string | null;
  service_bundle: string | null;
  channel: string;
  transaction_id: string | null;
}

const EMONEY_PATTERN = {
  sender: /Adeegsadaha:\s*(\d+)/i,
  amount: /Lacagta:\s*\$?([\d,]+\.?\d*)/i,
  recharge: /Lambarka helaya:\s*(\d+)/i,
  service: /Adeegga:\s*(.+)/i,
  txnId: /Transaction:\s*(\S+)/i,
};

export function parsePaymentSms(body: string, senderShortCode = 'eMoney'): ParsedPayment {
  const senderMatch = body.match(EMONEY_PATTERN.sender);
  const amountMatch = body.match(EMONEY_PATTERN.amount);
  const rechargeMatch = body.match(EMONEY_PATTERN.recharge);
  const serviceMatch = body.match(EMONEY_PATTERN.service);
  const txnMatch = body.match(EMONEY_PATTERN.txnId);

  const amount = amountMatch
    ? parseFloat(amountMatch[1].replace(/,/g, ''))
    : 0;

  return {
    sender_number: senderMatch?.[1] ?? '',
    amount,
    recharge_number: rechargeMatch?.[1] ?? null,
    service_bundle: serviceMatch?.[1]?.trim() ?? null,
    channel: senderShortCode,
    transaction_id: txnMatch?.[1] ?? null,
  };
}

export function createFingerprint(
  sender: string,
  amount: number,
  txnId: string | null,
  timestamp: string
): string {
  if (txnId) return `txn:${txnId}`;
  return `sha:${sender}:${amount}:${timestamp.slice(0, 16)}`;
}

export async function processIncomingSms(sms: SmsMessage): Promise<string | null> {
  if (sms.processed || sms.sim_type !== 'provider_a') return null;

  const parsed = parsePaymentSms(sms.body);
  if (!parsed.sender_number || !parsed.amount) {
    await db.smsMessages.update(sms.id, { processed: true });
    return null;
  }

  const fingerprint = createFingerprint(
    parsed.sender_number,
    parsed.amount,
    parsed.transaction_id,
    sms.timestamp
  );

  if (await isDuplicateFingerprint(fingerprint)) {
    await db.smsMessages.update(sms.id, { processed: true });
    return null;
  }

  await saveFingerprint(fingerprint);

  if (await isBlocked(parsed.sender_number)) {
    const tx = await createTransaction({
      business: 'smartlink',
      provider: '',
      service: parsed.service_bundle ?? '',
      sender: parsed.sender_number,
      recharge: parsed.recharge_number ?? '',
      price: parsed.amount,
      data: 0,
      profit: 0,
      channel: parsed.channel,
      account_no: '',
      sim_no: '',
      seller: 'System',
      status: 'Blocked',
      sms_fingerprint: fingerprint,
    });
    await db.smsMessages.update(sms.id, { processed: true });
    return tx.id;
  }

  const customer = await getCustomerByPhone(parsed.sender_number);
  const priceEntry = await getPriceForAmount(parsed.amount);

  let recharge = parsed.recharge_number ?? '';
  let service = parsed.service_bundle ?? '';
  let provider = priceEntry?.provider ?? 'SOMTEL_SL';
  let dataCost = priceEntry?.data_cost ?? 0;
  let status: 'Pending' | 'Invalid' = 'Pending';

  if (customer) {
    recharge = recharge || customer.recharge_number;
    service = service || customer.preferred_service;
    provider = customer.preferred_provider;
    const pe = await db.priceTable.filter((p) => p.service === service).first();
    if (pe) dataCost = pe.data_cost;
  } else if (!recharge || !service) {
    status = 'Invalid';
    if (priceEntry && !service) {
      service = priceEntry.service;
      dataCost = priceEntry.data_cost;
    }
  } else if (!priceEntry) {
    status = 'Invalid';
  }

  if (!recharge && status === 'Pending') {
    status = 'Pending';
  }

  const tx = await createTransaction({
    business: 'smartlink',
    provider,
    service: service || 'Unknown',
    sender: parsed.sender_number,
    recharge,
    price: parsed.amount,
    data: dataCost,
    profit: parsed.amount - dataCost,
    channel: parsed.channel,
    account_no: 'SIM_638860066',
    sim_no: '',
    seller: 'System',
    status,
    sms_fingerprint: fingerprint,
  });

  await db.smsMessages.update(sms.id, { processed: true });

  if (customer) {
    await db.customers.update(customer.id, {
      transaction_count: customer.transaction_count + 1,
    });
  }

  return tx.id;
}

export async function pollUnprocessedSms(): Promise<void> {
  const unprocessed = await db.smsMessages
    .filter((s) => !s.processed && s.sim_type === 'provider_a')
    .toArray();

  for (const sms of unprocessed) {
    await processIncomingSms(sms);
  }
}

export async function simulateIncomingPayment(smsBody: string): Promise<string | null> {
  const sms: SmsMessage = {
    id: uuid(),
    phone: 'eMoney',
    body: smsBody,
    direction: 'inbound',
    sim_type: 'provider_a',
    timestamp: new Date().toISOString(),
    processed: false,
  };
  await db.smsMessages.add(sms);
  return processIncomingSms(sms);
}
