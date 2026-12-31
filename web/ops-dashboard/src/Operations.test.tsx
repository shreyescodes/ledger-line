import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { Schema } from './api';
import { Chaos, Idempotency, Invariants, Resilience } from './Operations';
import {
  details,
  fakeApi,
  id,
  json,
  payment,
  PAYEE,
  PAYER,
  problem,
  show,
  TENANT,
  transaction,
} from './testing';

vi.mock('./auth', () => ({ auth: { getUser: vi.fn() } }));
beforeEach(async () => {
  const { auth } = await import('./auth');
  vi.mocked(auth.getUser).mockResolvedValue({ access_token: 'token' } as never);
});

const FEATURES = 'GET /api/payment/v1/ops/features';
const METRICS = 'GET /api/payment/v1/ops/metrics';
const enter = (label: string, value: string) =>
  fireEvent.change(screen.getByLabelText(label), { target: { value } });
const press = (name: string) =>
  fireEvent.click(screen.getByRole('button', { name }));
const sample = (
  metric: string,
  name: string,
  value: number,
  state = '',
  instance = 'payment-service:8082',
): Schema['Sample'] => ({
  metric,
  name,
  state,
  instance,
  value,
  at: '2026-12-31T10:00:00Z',
});

describe('idempotency tester', () => {
  const POST = 'POST /api/payment/v1/payments';
  const PAYMENT = 'GET /api/payment/v1/payments/' + id(1);
  const LEDGER = 'GET /api/ledger/v1/transactions';
  /** The first request is the original, the others get its stored answer. */
  function oncePerKey() {
    let first = true;
    return () => {
      const replayed = !first;
      first = false;
      return json(payment(), 201, { 'Idempotency-Replayed': String(replayed) });
    };
  }
  function run(amount?: string) {
    enter('Payer account ID', PAYER);
    enter('Payee account ID', PAYEE);
    if (amount !== undefined) enter('Amount', amount);
    press('Run duplicate requests');
  }

  it('proves one ledger effect for five requests with the same key', async () => {
    const calls = fakeApi({
      [POST]: oncePerKey(),
      [PAYMENT]: details(),
      [LEDGER]: { items: [transaction()] },
    });
    show(<Idempotency tenant={TENANT} />);
    run('392.00');
    expect(
      await screen.findByText('Verified one ledger effect'),
    ).toBeInTheDocument();
    expect(
      screen.getByText('1 original responses · 4 replayed · 0 other results'),
    ).toBeInTheDocument();
    const posts = calls.filter(({ method }) => method === 'POST');
    expect(posts).toHaveLength(5);
    expect(
      new Set(posts.map(({ headers }) => headers.get('Idempotency-Key'))).size,
    ).toBe(1);
    expect(posts[0].body).toEqual({
      type: 'P2P',
      payerAccountId: PAYER,
      payeeAccountId: PAYEE,
      amount: 39200,
      currency: 'INR',
    });
  });

  it('does not claim success when the ledger has two transactions', async () => {
    fakeApi({
      [POST]: oncePerKey(),
      [PAYMENT]: details(),
      [LEDGER]: { items: [transaction(), transaction({ id: id(101) })] },
    });
    show(<Idempotency tenant={TENANT} />);
    run();
    expect(
      await screen.findByText('Matching ledger transactions 2'),
    ).toBeInTheDocument();
    expect(
      screen.getByText('One ledger effect has not been verified for this run.'),
    ).toBeInTheDocument();
  });

  it('does not claim success when two requests count as the original', async () => {
    fakeApi({
      [POST]: () => json(payment(), 201),
      [PAYMENT]: details(),
      [LEDGER]: { items: [transaction()] },
    });
    show(<Idempotency tenant={TENANT} />);
    run();
    expect(
      await screen.findByText('Matching ledger transactions 1'),
    ).toBeInTheDocument();
    expect(
      screen.getByText('5 original responses · 0 replayed · 0 other results'),
    ).toBeInTheDocument();
    expect(
      screen.getByText('One ledger effect has not been verified for this run.'),
    ).toBeInTheDocument();
  });

  it('shows why requests were refused', async () => {
    fakeApi({ [POST]: problem(422, 'Not enough funds.') });
    show(<Idempotency tenant={TENANT} />);
    run();
    expect(await screen.findAllByText('Not enough funds.')).toHaveLength(5);
    expect(
      screen.getByText('0 original responses · 0 replayed · 5 other results'),
    ).toBeInTheDocument();
  });

  it.each([
    ['1,50', 'no separators'],
    ['10000000000.01', 'The largest payment is ₹10,00,00,00,000.00.'],
  ])('sends nothing for the amount %s', async (amount, message) => {
    const calls = fakeApi({});
    show(<Idempotency tenant={TENANT} />);
    run(amount);
    expect(await screen.findByRole('alert')).toHaveTextContent(message);
    expect(calls).toHaveLength(0);
  });
});

describe('resilience', () => {
  it('shows the active breaker state, the queue and the worst lag', async () => {
    fakeApi({
      [FEATURES]: { metricsEnabled: true, chaosEnabled: false },
      [METRICS]: [
        sample('resilience4j_circuitbreaker_state', 'psp-submit', 1, 'open'),
        sample('resilience4j_circuitbreaker_state', 'psp-submit', 0, 'closed'),
        sample('payments_open', '', 3, 'PENDING_PSP'),
        sample('payments_open', '', 9, 'PSP_UNKNOWN'),
        sample('events_lag', 'read-model', 2, '', 'a'),
        sample('events_lag', 'read-model', 12, '', 'b'),
      ],
    });
    show(<Resilience tenant={TENANT} />);
    expect(await screen.findByText('open')).toHaveClass('bad');
    expect(screen.queryByText('closed')).not.toBeInTheDocument();
    expect(screen.getByText('3')).toHaveClass('big-number');
    expect(screen.getByText('12 events')).toBeInTheDocument();
  });

  it('does not ask for metrics that are switched off', async () => {
    const calls = fakeApi({
      [FEATURES]: { metricsEnabled: false, chaosEnabled: false },
    });
    show(<Resilience tenant={TENANT} />);
    expect(
      await screen.findByText('Metrics are disabled on this deployment.'),
    ).toBeInTheDocument();
    expect(screen.getByText('—')).toBeInTheDocument();
    expect(calls).toHaveLength(1);
  });
});

describe('invariant monitor', () => {
  it('reports a violation that any instance saw', async () => {
    fakeApi({
      [FEATURES]: { metricsEnabled: true, chaosEnabled: false },
      [METRICS]: [
        sample('ledger_invariant_last_verified_seconds', '', 1798711200),
        sample('ledger_invariant_violations', 'books_sum_to_zero', 0, '', 'a'),
        sample('ledger_invariant_violations', 'books_sum_to_zero', 2, '', 'b'),
      ],
    });
    show(<Invariants tenant={TENANT} />);
    expect(await screen.findByText('Violations reported')).toBeInTheDocument();
    expect(screen.getByText('books_sum_to_zero: 2')).toBeInTheDocument();
  });

  it('checks the selected tenant on demand, for viewers too', async () => {
    fakeApi({
      [FEATURES]: { metricsEnabled: false, chaosEnabled: false },
      'GET /api/ledger/v1/invariants': {
        checkedAt: '2026-12-31T10:00:00Z',
        ok: true,
        violations: { books_sum_to_zero: 0 },
      },
    });
    show(<Invariants tenant={TENANT} />, { access: 'viewer' });
    press('Verify now');
    const results = await screen.findByRole('region', {
      name: 'Selected tenant results',
    });
    expect(
      within(results).getByText('No violations reported'),
    ).toBeInTheDocument();
  });
});

describe('chaos controls', () => {
  const CHAOS = '/api/payment/v1/ops/chaos';

  it('applies a fault and resets it', async () => {
    const calls = fakeApi({
      [FEATURES]: { metricsEnabled: false, chaosEnabled: true },
      ['GET ' + CHAOS]: { fault: 'NONE', webhooks: 'DELIVERED' },
      ['PUT ' + CHAOS]: ({ body }: { body: unknown }) => body,
    });
    const sent = () => calls.filter(({ method }) => method === 'PUT');
    show(<Chaos tenant={TENANT} />);
    await screen.findByText('Current payment fault NONE');
    enter('Payment fault', 'ERROR_AFTER');
    enter('Maximum faults', '1');
    press('Apply simulator settings');
    expect(
      await screen.findByText('Current payment fault ERROR_AFTER'),
    ).toBeInTheDocument();
    expect(sent()[0].body).toEqual({
      fault: 'ERROR_AFTER',
      statusFault: 'NONE',
      webhooks: 'DELIVERED',
      latencyMillis: 0,
      faultPercent: 100,
      faultTimes: 1,
    });
    press('Reset simulator');
    await waitFor(() => expect(sent()).toHaveLength(2));
    expect(sent()[1].body).toEqual({});
  });

  it('stays closed where the simulator is not exposed', async () => {
    const calls = fakeApi({
      [FEATURES]: { metricsEnabled: false, chaosEnabled: false },
    });
    show(<Chaos tenant={TENANT} />);
    expect(
      await screen.findByText(
        'Chaos controls are disabled on this deployment.',
      ),
    ).toBeInTheDocument();
    expect(calls).toHaveLength(1);
  });
});
