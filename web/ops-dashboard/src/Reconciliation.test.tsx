import { fireEvent, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { Access } from './access';
import type { Schema } from './api';
import { BreakDetails, Breaks } from './Reconciliation';
import {
  type Call,
  fakeApi,
  id,
  PAYEE,
  PAYER,
  problem,
  settlementBreak,
  show,
  TENANT,
} from './testing';

vi.mock('./auth', () => ({ auth: { getUser: vi.fn() } }));
beforeEach(async () => {
  const { auth } = await import('./auth');
  vi.mocked(auth.getUser).mockResolvedValue({ access_token: 'token' } as never);
});

const BREAKS = 'GET /api/reconciliation/v1/breaks';
const ONE = '/api/reconciliation/v1/breaks/' + id(7);

describe('break list', () => {
  it('starts with open breaks and shows what is parked', async () => {
    const calls = fakeApi({
      [BREAKS]: {
        items: [
          settlementBreak({
            parked: [
              { amount: 250, currency: 'INR' },
              { amount: -99, currency: 'USD' },
            ],
          }),
          settlementBreak({ id: id(8), reason: 'TIMING_DIFF', parked: [] }),
        ],
        nextCursor: null,
      },
    });
    show(<Breaks tenant={TENANT} />);
    expect(await screen.findByText('₹2.50 · -$0.99')).toBeInTheDocument();
    expect(screen.getByText('—')).toBeInTheDocument();
    expect(calls[0].query).toEqual({ status: 'OPEN' });
  });

  it('combines the filters and starts again at the first page', async () => {
    const calls = fakeApi({
      [BREAKS]: ({ query }: Call) =>
        query.reason
          ? { items: [], nextCursor: null }
          : { items: [settlementBreak()], nextCursor: id(7) },
    });
    show(<Breaks tenant={TENANT} />);
    fireEvent.click(await screen.findByRole('button', { name: 'Next breaks' }));
    await waitFor(() =>
      expect(calls.at(-1)?.query).toEqual({ status: 'OPEN', after: id(7) }),
    );
    fireEvent.change(screen.getByLabelText('Status'), {
      target: { value: '' },
    });
    fireEvent.change(screen.getByLabelText('Settlement date'), {
      target: { value: '2026-12-30' },
    });
    fireEvent.change(screen.getByLabelText('Reason'), {
      target: { value: 'TIMING_DIFF' },
    });
    expect(
      await screen.findByText('No breaks match these filters.'),
    ).toBeInTheDocument();
    expect(calls.at(-1)?.query).toEqual({
      reason: 'TIMING_DIFF',
      date: '2026-12-30',
    });
  });
});

describe('break detail', () => {
  const open = (access: Access = 'operator') =>
    show(<BreakDetails tenant={TENANT} />, {
      access,
      route: '/reconciliation/:id',
      at: '/reconciliation/' + id(7),
    });
  const enter = (label: string, value: string) =>
    fireEvent.change(screen.getByLabelText(label), { target: { value } });
  const submit = () =>
    fireEvent.click(screen.getByRole('button', { name: 'Submit resolution' }));
  /** Serves the break and accepts its resolution. */
  function serve(item: Schema['Break']) {
    const calls = fakeApi({
      ['GET ' + ONE]: item,
      ['PUT ' + ONE + '/resolution']: {
        ...item,
        status: 'RESOLVED',
        history: [
          {
            at: '2026-12-31T10:00:00Z',
            actor: 'operator',
            kind: 'RESOLVED',
            note: 'Checked',
          },
        ],
      },
    });
    return () => calls.filter(({ method }) => method === 'PUT');
  }

  it('moves parked funds to an account and shows the audit trail', async () => {
    const sent = serve(settlementBreak());
    open();
    expect(await screen.findByText('Parked ₹2.50')).toBeInTheDocument();
    enter('INR destination', PAYER);
    enter('Resolution note', 'Checked');
    submit();
    expect(
      await screen.findByText('RESOLVED', { selector: 'strong' }),
    ).toBeInTheDocument();
    expect(sent().map(({ body }) => body)).toEqual([
      {
        action: 'MOVE',
        note: 'Checked',
        destinations: [{ currency: 'INR', accountId: PAYER }],
      },
    ]);
    expect(
      screen.queryByRole('button', { name: 'Submit resolution' }),
    ).not.toBeInTheDocument();
  });

  it('writes off only when that is spelled out', async () => {
    const sent = serve(settlementBreak());
    open();
    await screen.findByText('Parked ₹2.50');
    enter('Resolution note', 'Checked');
    enter('INR destination', 'write it off');
    submit();
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Enter an account UUID or WRITE_OFF for INR.',
    );
    expect(sent()).toHaveLength(0);
    enter('INR destination', 'WRITE_OFF');
    submit();
    await waitFor(() => expect(sent()).toHaveLength(1));
    expect(sent()[0].body).toMatchObject({
      destinations: [{ currency: 'INR', writeOff: true }],
    });
  });

  it('sends a correction in exact minor units', async () => {
    const sent = serve(settlementBreak({ parked: [] }));
    open();
    fireEvent.change(await screen.findByLabelText('Action'), {
      target: { value: 'CORRECT' },
    });
    enter('Debit account ID', PAYER);
    enter('Credit account ID', PAYEE);
    enter('Currency', 'INR');
    enter('Resolution note', 'Checked');
    enter('Amount', '1.005');
    submit();
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'at most 2 decimals',
    );
    expect(sent()).toHaveLength(0);
    enter('Amount', '1.15');
    submit();
    await waitFor(() => expect(sent()).toHaveLength(1));
    expect(sent()[0].body).toEqual({
      action: 'CORRECT',
      note: 'Checked',
      amount: 115,
      currency: 'INR',
      debitAccountId: PAYER,
      creditAccountId: PAYEE,
    });
  });

  it('offsets a break with another one', async () => {
    const sent = serve(settlementBreak());
    open();
    fireEvent.change(await screen.findByLabelText('Action'), {
      target: { value: 'OFFSET' },
    });
    enter('Other break ID', id(8));
    enter('Resolution note', 'Same difference');
    submit();
    await waitFor(() => expect(sent()).toHaveLength(1));
    expect(sent()[0].body).toEqual({
      action: 'OFFSET',
      note: 'Same difference',
      otherBreakId: id(8),
    });
  });

  it('keeps the form when the service refuses', async () => {
    fakeApi({
      ['GET ' + ONE]: settlementBreak({ parked: [] }),
      ['PUT ' + ONE + '/resolution']: problem(409, 'Already being resolved.'),
    });
    open();
    await screen.findByLabelText('Action');
    enter('Resolution note', 'Checked');
    submit();
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Already being resolved.',
    );
    expect(screen.getByLabelText('Resolution note')).toHaveValue('Checked');
  });

  it('lets a viewer read a break but not resolve it', async () => {
    serve(settlementBreak());
    open('viewer');
    expect(await screen.findByText('Parked ₹2.50')).toBeInTheDocument();
    expect(
      screen.getByText(/Resolving a break needs an operator/),
    ).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: 'Submit resolution' }),
    ).not.toBeInTheDocument();
  });
});
