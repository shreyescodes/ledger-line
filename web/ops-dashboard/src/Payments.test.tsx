import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { PaymentDetails, Payments } from './Payments';
import {
  details,
  fakeApi,
  id,
  payment,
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

const RECENT = 'GET /api/payment/v1/payments/recent';
const FEED = 'GET /api/payment/v1/payments/feed';
const recent = (calls: { path: string; query: object }[]) =>
  calls.filter(({ path }) => path.endsWith('/recent')).map((one) => one.query);
const status = () => screen.getByRole('combobox', { name: 'Status' });

describe('payment list', () => {
  it('counts only the displayed payments and updates the summary when filters change', async () => {
    const items = [
      payment(),
      payment({ id: id(2), status: 'COMPENSATING' }),
      payment({ id: id(3), status: 'COMPENSATED' }),
      payment({ id: id(4), status: 'FAILED' }),
    ];
    fakeApi({
      [RECENT]: ({ query }: { query: Record<string, string> }) => ({
        items: query.status
          ? items.filter((item) => item.status === query.status)
          : items,
        nextCursor: id(5),
      }),
    });
    show(<Payments tenant={TENANT} />);
    await screen.findByRole('link', { name: id(4) });
    const counts = () =>
      within(screen.getByLabelText('Payments on this page'))
        .getAllByRole('definition')
        .map((node) => node.textContent);
    expect(counts()).toEqual(['4', '1', '1', '2']);
    fireEvent.change(status(), { target: { value: 'FAILED' } });
    await waitFor(() => expect(counts()).toEqual(['1', '0', '0', '1']));
  });

  it('sums completed volume per currency for the current view only', async () => {
    const items = [
      payment(),
      payment({ id: id(2), amount: 101 }),
      payment({ id: id(3), amount: 2500, currency: 'USD' }),
      payment({ id: id(4), status: 'FAILED' }),
      payment({ id: id(5), status: 'PENDING_PSP' }),
    ];
    fakeApi({
      [RECENT]: ({ query }: { query: Record<string, string> }) => ({
        items: query.status ? [items[3]] : items,
        nextCursor: null,
      }),
    });
    show(<Payments tenant={TENANT} />);
    await screen.findByRole('link', { name: id(5) });
    const volume = screen.getByRole('region', {
      name: 'Completed volume on this page',
    });
    expect(volume).toHaveTextContent('₹393.01 INR');
    expect(volume).toHaveTextContent('$25.00 USD');
    fireEvent.change(status(), { target: { value: 'FAILED' } });
    await waitFor(() => expect(volume).toHaveTextContent('—'));
    expect(volume).not.toHaveTextContent('₹393.01');
  });

  it('withholds unsafe volume totals', async () => {
    fakeApi({
      [RECENT]: {
        items: [
          payment(),
          payment({ id: id(2), amount: Number.MAX_SAFE_INTEGER }),
        ],
        nextCursor: null,
      },
    });
    show(<Payments tenant={TENANT} />);
    await screen.findByRole('link', { name: id(2) });
    expect(
      screen.getByRole('region', { name: 'Completed volume on this page' }),
    ).toHaveTextContent('Unavailable INR');
  });

  it('shows amounts as money and links to the payment', async () => {
    fakeApi({ [RECENT]: { items: [payment()], nextCursor: null } });
    show(<Payments tenant={TENANT} />);
    const row = (await screen.findByRole('link', { name: id(1) })).closest(
      'tr',
    )!;
    expect(within(row).getByText('₹392.00')).toBeInTheDocument();
    expect(
      within(row).getByText('2026-12-31 10:00:01 UTC'),
    ).toBeInTheDocument();
    expect(within(row).getByRole('link')).toHaveAttribute(
      'href',
      '/payments/' + id(1),
    );
  });

  it('takes new payments from the live feed', async () => {
    const page = { items: [payment({ id: id(2) })], nextCursor: null };
    fakeApi({
      [RECENT]: { items: [], nextCursor: null },
      [FEED]: () =>
        new Response(
          new ReadableStream({
            start: (stream) =>
              stream.enqueue(
                new TextEncoder().encode(
                  'event: snapshot\ndata: ' + JSON.stringify(page) + '\n\n',
                ),
              ),
          }),
          { headers: { 'Content-Type': 'text/event-stream' } },
        ),
    });
    show(<Payments tenant={TENANT} />);
    expect(
      await screen.findByRole('link', { name: id(2) }),
    ).toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent('Live');
  });

  it('stops asking for the feed when access is denied', async () => {
    fakeApi({
      [RECENT]: { items: [], nextCursor: null },
      [FEED]: problem(403, 'No.'),
    });
    show(<Payments tenant={TENANT} />);
    expect(await screen.findByText('Feed access denied')).toBeInTheDocument();
    expect(screen.getByText('No payments in this view.')).toBeInTheDocument();
  });

  it('filters by status, starting again at the first page', async () => {
    const calls = fakeApi({
      [RECENT]: ({ query }: { query: Record<string, string> }) =>
        query.status === 'FAILED'
          ? { items: [], nextCursor: null }
          : { items: [payment()], nextCursor: id(1) },
    });
    show(<Payments tenant={TENANT} />);
    fireEvent.click(
      await screen.findByRole('button', { name: 'Older payments' }),
    );
    expect(
      await screen.findByText('Viewing older payments'),
    ).toBeInTheDocument();
    fireEvent.change(status(), { target: { value: 'FAILED' } });
    expect(
      await screen.findByText('No payments with this status.'),
    ).toBeInTheDocument();
    expect(screen.getByText('Refreshes every 5 seconds')).toBeInTheDocument();
    expect(recent(calls)).toEqual([
      {},
      { before: id(1) },
      { status: 'FAILED' },
    ]);
  });

  it('closes the live feed, which has no filter, while one is set', async () => {
    const calls = fakeApi({
      [RECENT]: { items: [], nextCursor: null },
      [FEED]: () => new Promise(() => {}),
    });
    const feeds = () => calls.filter(({ path }) => path.endsWith('/feed'));
    show(<Payments tenant={TENANT} />);
    await waitFor(() => expect(feeds()).toHaveLength(1));
    fireEvent.change(status(), { target: { value: 'FAILED' } });
    await screen.findByText('No payments with this status.');
    expect(feeds()).toHaveLength(1);
    expect(feeds()[0].signal?.aborted).toBe(true);
    fireEvent.change(status(), { target: { value: '' } });
    await waitFor(() => expect(feeds()).toHaveLength(2));
  });

  it('pages through a filtered list and back', async () => {
    const calls = fakeApi({
      [RECENT]: ({ query }: { query: Record<string, string> }) => ({
        items: [payment({ id: query.before ? id(3) : id(4) })],
        nextCursor: query.before ? null : id(4),
      }),
    });
    show(<Payments tenant={TENANT} />);
    fireEvent.change(status(), { target: { value: 'COMPLETED' } });
    fireEvent.click(
      await screen.findByRole('button', { name: 'Older payments' }),
    );
    expect(
      await screen.findByRole('link', { name: id(3) }),
    ).toBeInTheDocument();
    expect(recent(calls)).toContainEqual({
      status: 'COMPLETED',
      before: id(4),
    });
    fireEvent.click(screen.getByRole('button', { name: 'Newest payments' }));
    expect(
      await screen.findByRole('link', { name: id(4) }),
    ).toBeInTheDocument();
  });

  it('reports a list that could not be loaded', async () => {
    fakeApi({ [RECENT]: problem(503, 'Try again later.') });
    show(<Payments tenant={TENANT} />);
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Try again later.',
    );
  });

  it('offers the test payments to operators only', async () => {
    fakeApi({ [RECENT]: { items: [], nextCursor: null } });
    const link = () => screen.queryByRole('link', { name: 'Test idempotency' });
    const { unmount } = show(<Payments tenant={TENANT} />);
    expect(link()).toBeInTheDocument();
    unmount();
    show(<Payments tenant={TENANT} />, { access: 'viewer' });
    expect(link()).not.toBeInTheDocument();
  });
});

describe('payment detail', () => {
  const PAYMENT = 'GET /api/payment/v1/payments/' + id(1);
  const LEDGER = 'GET /api/ledger/v1/transactions';
  const open = () =>
    show(<PaymentDetails tenant={TENANT} />, {
      route: '/payments/:id',
      at: '/payments/' + id(1),
    });

  it('shows the payment with the entries it caused', async () => {
    const calls = fakeApi({
      [PAYMENT]: details({ fee: 784 }),
      // The refund of the same payment has the same reference and must not be shown as its posting.
      [LEDGER]: {
        items: [transaction({ id: id(101), entries: [] }), transaction()],
      },
    });
    open();
    expect(await screen.findByText('₹7.84')).toBeInTheDocument();
    const entries = await screen.findAllByRole('link', {
      name: 'CUSTOMER_WALLET',
    });
    expect(entries).toHaveLength(2);
    expect(screen.getByText(id(100))).toBeInTheDocument();
    expect(calls.at(-1)?.query).toEqual({ reference: id(1) });
  });

  it('explains a payment that failed before anything was posted', async () => {
    const calls = fakeApi({
      [PAYMENT]: details({
        status: 'FAILED',
        failureCode: 'INSUFFICIENT_FUNDS',
        ledgerTransactionId: null,
        payeeAccountId: null,
      }),
    });
    open();
    expect(
      await screen.findByText('Failure code INSUFFICIENT_FUNDS'),
    ).toBeInTheDocument();
    expect(screen.getByText('No posted transaction yet.')).toBeInTheDocument();
    expect(screen.getByText('External')).toBeInTheDocument();
    expect(calls).toHaveLength(1);
  });

  it('says when reconciliation has to settle the outcome', async () => {
    fakeApi({
      [PAYMENT]: details({
        status: 'PSP_UNKNOWN',
        escalated: true,
        ledgerTransactionId: null,
      }),
    });
    open();
    expect(
      await screen.findByText(/Waiting for reconciliation/),
    ).toBeInTheDocument();
  });

  it('does not hide that the ledger misses the linked transaction', async () => {
    fakeApi({ [PAYMENT]: details(), [LEDGER]: { items: [] } });
    open();
    await waitFor(() =>
      expect(
        screen.getByText(
          'The linked transaction was not returned by the ledger.',
        ),
      ).toBeInTheDocument(),
    );
  });
});
