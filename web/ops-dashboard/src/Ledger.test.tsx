import { fireEvent, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { Schema } from './api';
import { Ledger } from './Ledger';
import { fakeApi, id, PAYER, problem, show, TENANT } from './testing';

vi.mock('./auth', () => ({ auth: { getUser: vi.fn() } }));
beforeEach(async () => {
  const { auth } = await import('./auth');
  vi.mocked(auth.getUser).mockResolvedValue({ access_token: 'token' } as never);
});

const ACCOUNT = 'GET /api/ledger/v1/accounts/' + PAYER;
const account: Schema['Account'] = {
  id: PAYER,
  type: 'CUSTOMER_WALLET',
  currency: 'INR',
  ledgerBalance: 50000,
  heldBalance: 10000,
  availableBalance: 40000,
  parts: [],
};
const line = (seq: number): Schema['StatementLine'] => ({
  entryId: id(seq),
  transactionId: id(100 + seq),
  transactionType: 'TOP_UP',
  accountSeq: seq,
  recordedAt: '2026-12-31T10:00:00Z',
  side: 'CREDIT',
  amount: 50000 + seq,
  currency: 'INR',
});
const open = (at: string) =>
  show(<Ledger tenant={TENANT} />, { route: '/ledger/:id?', at });

describe('ledger explorer', () => {
  it('shows balances and pages through the statement', async () => {
    const calls = fakeApi({
      [ACCOUNT]: account,
      [ACCOUNT + '/entries']: ({ query }: { query: { after?: string } }) =>
        query.after
          ? { items: [line(2)], nextCursor: null }
          : { items: [line(1)], nextCursor: 1 },
    });
    open('/ledger/' + PAYER);
    expect(await screen.findByText('₹400.00')).toBeInTheDocument();
    expect(await screen.findByText('₹500.01')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Next entries' }));
    expect(await screen.findByText('₹500.02')).toBeInTheDocument();
    expect(calls.at(-1)?.query).toEqual({ after: '1' });
    expect(
      screen.queryByRole('button', { name: 'Next entries' }),
    ).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'First page' }));
    expect(await screen.findByText('₹500.01')).toBeInTheDocument();
  });

  it('says that the statement of a split account covers one part', async () => {
    fakeApi({
      [ACCOUNT]: { ...account, parts: [PAYER, id(7), id(8)] },
      [ACCOUNT + '/entries']: { items: [line(1)], nextCursor: null },
    });
    open('/ledger/' + PAYER);
    expect(
      await screen.findByRole('heading', { name: /split into 3 parts/ }),
    ).toBeInTheDocument();
    expect(
      screen.getAllByRole('link').map((link) => link.getAttribute('href')),
    ).toEqual(['/ledger/' + id(7), '/ledger/' + id(8)]);
  });

  it('does not follow a cursor it cannot represent exactly', async () => {
    fakeApi({
      [ACCOUNT]: account,
      [ACCOUNT + '/entries']: {
        items: [line(1)],
        nextCursor: Number.MAX_SAFE_INTEGER + 1,
      },
    });
    open('/ledger/' + PAYER);
    expect(
      await screen.findByText(/cursor is outside the browser/),
    ).toBeInTheDocument();
  });

  it('asks for an account first, then opens the one entered', async () => {
    const calls = fakeApi({ [ACCOUNT]: problem(404, 'No such account.') });
    open('/ledger');
    expect(screen.getByText(/Enter an account ID/)).toBeInTheDocument();
    expect(calls).toHaveLength(0);
    fireEvent.change(screen.getByLabelText('Account ID'), {
      target: { value: PAYER },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Open account' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'No such account.',
    );
  });
});
