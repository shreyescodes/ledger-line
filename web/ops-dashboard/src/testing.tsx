import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { vi } from 'vitest';
import { type Access, AccessContext } from './access';
import type { Schema } from './api';

export const TENANT = '0199aaaa-0000-7000-8000-000000000001';
export const PAYER = '0199aaaa-0000-7000-8000-00000000000a';
export const PAYEE = '0199aaaa-0000-7000-8000-00000000000b';
export const id = (n: number) =>
  '0199aaaa-0000-7000-8000-' + String(n).padStart(12, '0');

export type Call = {
  method: string;
  path: string;
  query: Record<string, string>;
  headers: Headers;
  body: unknown;
  signal?: AbortSignal | null;
};
type Answer = unknown | ((call: Call) => unknown);

export const json = (body: unknown, status = 200, headers = {}) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  });
export const problem = (status: number, detail: string) =>
  json({ status, detail }, status);

/**
 * Stands in for the services: answers by "METHOD /path" and records every call. A call without an
 * answer fails like an unknown route would, so a view can't quietly ask for something else.
 */
export function fakeApi(answers: Record<string, Answer>): Call[] {
  const calls: Call[] = [];
  vi.stubGlobal('fetch', async (target: string, init: RequestInit = {}) => {
    const url = new URL(target, 'http://localhost');
    const call: Call = {
      method: init.method ?? 'GET',
      path: url.pathname,
      query: Object.fromEntries(url.searchParams),
      headers: new Headers(init.headers),
      body: typeof init.body === 'string' ? JSON.parse(init.body) : undefined,
      signal: init.signal,
    };
    calls.push(call);
    const answer = answers[call.method + ' ' + call.path];
    if (answer === undefined)
      return problem(404, `No answer for ${call.method} ${call.path}`);
    const result: unknown =
      typeof answer === 'function' ? await answer(call) : answer;
    return result instanceof Response ? result.clone() : json(result);
  });
  return calls;
}

export function show(
  view: ReactNode,
  {
    access = 'operator',
    route = '/',
    at = route,
  }: { access?: Access; route?: string; at?: string } = {},
) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={client}>
      <AccessContext value={access}>
        <MemoryRouter initialEntries={[at]}>
          <Routes>
            <Route path={route} element={view} />
            <Route path="*" element={<p>Another page</p>} />
          </Routes>
        </MemoryRouter>
      </AccessContext>
    </QueryClientProvider>,
  );
}

export function payment(
  changes: Partial<Schema['Payment']> = {},
): Schema['Payment'] {
  return {
    id: id(1),
    type: 'P2P',
    status: 'COMPLETED',
    amount: 39200,
    currency: 'INR',
    fee: 0,
    payerAccountId: PAYER,
    payeeAccountId: PAYEE,
    refundOf: null,
    reference: null,
    failureCode: null,
    ledgerTransactionId: id(100),
    createdAt: '2026-12-31T10:00:00Z',
    updatedAt: '2026-12-31T10:00:01.5Z',
    ...changes,
  };
}

export function details(
  changes: Partial<Schema['PaymentDetails']> = {},
): Schema['PaymentDetails'] {
  return {
    ...payment(),
    escalated: false,
    refundedAmount: 0,
    chargedBackAmount: 0,
    history: [
      {
        from: null,
        to: 'INITIATED',
        cause: 'created',
        at: '2026-12-31T10:00:00Z',
      },
    ],
    ...changes,
  };
}

export function transaction(
  changes: Partial<Schema['Transaction']> = {},
): Schema['Transaction'] {
  const entry = {
    amount: 39200,
    currency: 'INR',
    accountType: 'CUSTOMER_WALLET',
  };
  return {
    id: id(100),
    type: 'P2P',
    recordedAt: '2026-12-31T10:00:01Z',
    entries: [
      { ...entry, side: 'DEBIT', accountId: PAYER },
      { ...entry, side: 'CREDIT', accountId: PAYEE },
    ],
    ...changes,
  };
}

export function settlementBreak(
  changes: Partial<Schema['Break']> = {},
): Schema['Break'] {
  return {
    id: id(7),
    date: '2026-12-30',
    reason: 'AMOUNT_MISMATCH',
    status: 'OPEN',
    explanation: 'The PSP settled less than the ledger recorded.',
    parked: [{ amount: 250, currency: 'INR' }],
    history: [],
    ...changes,
  };
}
