import {
  ArrowDownLeft,
  ArrowLeft,
  ArrowLeftRight,
  ArrowRight,
  ArrowUpRight,
  ChevronRight,
  CreditCard,
  FlaskConical,
  ListFilter,
  ReceiptText,
  RotateCcw,
  Search,
} from 'lucide-react';
import { PaymentOverview } from './PaymentOverview';
import { useEffect, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, request, streamPayments, type Schema } from './api';
import { PaymentTimeline } from './PaymentTimeline';
import { useMayChange } from './access';
import { money } from './money';
import {
  field,
  formData,
  PageTitle,
  Problem,
  Status,
  Time,
  UUID_PATTERN,
} from './ui';

export const paymentKey = (tenant: string, id: string) => [
  tenant,
  'payment',
  id,
];
type PaymentState = Schema['PaymentState'];
const recentKey = (
  tenant: string,
  status: PaymentState | '',
  before: string | undefined,
) => [tenant, 'recent', status, before];

// A record, so the compiler complains when the API gets a state that is missing here.
const states = Object.keys({
  INITIATED: true,
  FUNDS_HELD: true,
  PENDING_PSP: true,
  PSP_SUBMITTED: true,
  PSP_UNKNOWN: true,
  PSP_CONFIRMED: true,
  POSTED: true,
  COMPLETED: true,
  COMPENSATING: true,
  COMPENSATED: true,
  FAILED: true,
} satisfies Record<PaymentState, true>) as PaymentState[];

function useLivePayments(tenant: string, enabled: boolean) {
  const client = useQueryClient();
  const [connection, setConnection] = useState('Connecting');
  useEffect(() => {
    if (!enabled) return;
    const abort = new AbortController();
    let retry: ReturnType<typeof setTimeout>;
    const connect = async () => {
      let delay = 5_000;
      try {
        await streamPayments(tenant, abort.signal, (page) => {
          client.setQueryData(recentKey(tenant, '', undefined), page);
          delay = 1_500;
          setConnection('Live');
        });
      } catch (error) {
        if (abort.signal.aborted) return;
        if (error instanceof ApiError && [401, 403].includes(error.status)) {
          setConnection(
            error.status === 401 ? 'Session expired' : 'Feed access denied',
          );
          return;
        }
        delay = 5_000;
      }
      if (!abort.signal.aborted) {
        setConnection('Reconnecting');
        retry = setTimeout(() => void connect(), delay);
      }
    };
    void connect();
    return () => {
      abort.abort();
      clearTimeout(retry);
    };
  }, [client, enabled, tenant]);
  return connection;
}

const types = {
  TOP_UP: { icon: ArrowDownLeft, label: 'Top up' },
  P2P: { icon: ArrowLeftRight, label: 'P2P' },
  PAYOUT: { icon: ArrowUpRight, label: 'Payout' },
  REFUND: { icon: RotateCcw, label: 'Refund' },
  PAYMENT: { icon: CreditCard, label: 'Payment' },
};

function PaymentRow({ payment }: { payment: Schema['Payment'] }) {
  const { icon: Icon, label } = types[payment.type];
  return (
    <tr>
      <td className="payment-id">
        <div className="payment-type">
          <span className="type-icon">
            <Icon />
          </span>
          <div>
            <strong>{label}</strong>
            <Link
              className="mono"
              to={'/payments/' + payment.id}
              title={payment.id}
            >
              {payment.id}
            </Link>
          </div>
        </div>
      </td>
      <td className="updated">
        <Time at={payment.updatedAt} />
      </td>
      <td className="payment-status">
        <Status value={payment.status} />
      </td>
      <td className="amount">
        {money(payment.amount, payment.currency)} <ChevronRight />
      </td>
    </tr>
  );
}

export function Payments({ tenant }: { tenant: string }) {
  const navigate = useNavigate();
  const mayChange = useMayChange();
  const [status, setStatus] = useState<PaymentState | ''>('');
  const [before, setBefore] = useState<string>();
  const payments = useQuery({
    queryKey: recentKey(tenant, status, before),
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/payment/v1/payments/recent', {
        query: { status: status || undefined, before },
        signal,
      }).then(({ data }) => data),
    staleTime: 5_000,
    // The feed carries the unfiltered list only, so a filtered one asks again.
    refetchInterval: status && !before ? 5_000 : false,
  });
  const live = useLivePayments(tenant, !status && !before);
  const connection = before
    ? 'Viewing older payments'
    : status
      ? 'Refreshes every 5 seconds'
      : live;
  return (
    <>
      <PageTitle title="Payments">
        <p className="connection" role="status">
          <span className={connection === 'Live' ? 'dot live' : 'dot'} />
          {connection}
        </p>
      </PageTitle>
      <div className="payments-layout">
        <PaymentOverview items={payments.data?.items}>
          {mayChange && (
            <Link
              className="button primary test-link"
              to="/tools/idempotency"
              title="Test idempotency"
              aria-label="Test idempotency"
            >
              <FlaskConical /> <span>Test idempotency</span>
            </Link>
          )}
        </PaymentOverview>
        <section className="data-panel glass" aria-label="Payment activity">
          <div className="toolbar">
            <h2>Activity</h2>
            <div className="status-filter">
              <ListFilter />
              <select
                aria-label="Status"
                value={status}
                onChange={(event) => {
                  setStatus(event.target.value as typeof status);
                  setBefore(undefined);
                }}
              >
                <option value="">All statuses</option>
                {states.map((state) => (
                  <option key={state} value={state}>
                    {state.replaceAll('_', ' ')}
                  </option>
                ))}
              </select>
            </div>
            <form
              className="lookup"
              onSubmit={(event) =>
                navigate('/payments/' + field(formData(event), 'payment'))
              }
            >
              <Search />
              <input
                aria-label="Payment ID"
                name="payment"
                placeholder="Look up payment ID"
                pattern={UUID_PATTERN}
                required
              />
              <button type="submit" aria-label="Look up" title="Look up">
                <ArrowRight />
              </button>
            </form>
          </div>
          <Problem error={payments.error} />
          {payments.isPending && <p className="empty">Loading payments…</p>}
          {payments.data &&
            (payments.data.items.length ? (
              <div className="table-wrap">
                <table className="payment-table">
                  <thead>
                    <tr>
                      <th>Payment</th>
                      <th>Updated</th>
                      <th>Status</th>
                      <th className="amount">Amount</th>
                    </tr>
                  </thead>
                  <tbody>
                    {payments.data.items.map((payment) => (
                      <PaymentRow key={payment.id} payment={payment} />
                    ))}
                  </tbody>
                </table>
              </div>
            ) : (
              <div className="empty">
                <ReceiptText />
                <p>
                  {status
                    ? 'No payments with this status.'
                    : 'No payments in this view.'}
                </p>
                {status && (
                  <button
                    onClick={() => {
                      setStatus('');
                      setBefore(undefined);
                    }}
                  >
                    Clear filter
                  </button>
                )}
              </div>
            ))}
          <div className="actions">
            {before && (
              <button onClick={() => setBefore(undefined)}>
                <ArrowLeft /> {status ? 'Newest payments' : 'Back to live'}
              </button>
            )}
            {payments.data?.nextCursor && (
              <button
                onClick={() =>
                  setBefore(payments.data?.nextCursor ?? undefined)
                }
              >
                Older payments <ArrowRight />
              </button>
            )}
          </div>
        </section>
      </div>
    </>
  );
}

const settled: Schema['PaymentState'][] = [
  'COMPLETED',
  'FAILED',
  'COMPENSATED',
];

export function PaymentDetails({ tenant }: { tenant: string }) {
  const { id = '' } = useParams();
  const payment = useQuery({
    queryKey: paymentKey(tenant, id),
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/payment/v1/payments/{paymentId}', {
        path: { paymentId: id },
        signal,
      }).then(({ data }) => data),
    refetchInterval: (query) =>
      query.state.data && !settled.includes(query.state.data.status)
        ? 2_000
        : false,
  });
  const ledger = useQuery({
    queryKey: [tenant, 'ledger-by-reference', id],
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/ledger/v1/transactions', {
        query: { reference: id },
        signal,
      }).then(({ data }) => data.items),
    enabled: !!payment.data?.ledgerTransactionId,
  });
  const state = payment.data;
  const posting = ledger.data?.find(
    ({ id }) => id === state?.ledgerTransactionId,
  );
  return (
    <>
      <Link className="back" to="/">
        <ArrowLeft /> Payments
      </Link>
      <PageTitle title="Payment detail">
        {state && <Status value={state.status} />}
      </PageTitle>
      <p className="mono muted">{id}</p>
      <Problem error={payment.error} />
      {payment.isPending && <p>Loading payment…</p>}
      {state && (
        <>
          <div className="detail-grid">
            <div className="panel payment-summary">
              <h2>Payment summary</h2>
              <dl>
                <dt>Type</dt>
                <dd>{state.type}</dd>
                <dt>Amount</dt>
                <dd>{money(state.amount, state.currency)}</dd>
                <dt>Fee</dt>
                <dd>{money(state.fee, state.currency)}</dd>
                <dt>Created</dt>
                <dd>
                  <Time at={state.createdAt} />
                </dd>
                <dt>Payer</dt>
                <dd>
                  {state.payerAccountId ? (
                    <Link to={'/ledger/' + state.payerAccountId}>
                      {state.payerAccountId}
                    </Link>
                  ) : (
                    'External'
                  )}
                </dd>
                <dt>Payee</dt>
                <dd>
                  {state.payeeAccountId ? (
                    <Link to={'/ledger/' + state.payeeAccountId}>
                      {state.payeeAccountId}
                    </Link>
                  ) : (
                    'External'
                  )}
                </dd>
              </dl>
              {state.failureCode && (
                <p role="status">Failure code {state.failureCode}</p>
              )}
              {state.escalated && (
                <p className="notice">
                  Waiting for reconciliation to establish the PSP outcome.
                </p>
              )}
            </div>
            <PaymentTimeline history={state.history} />
          </div>
          <section className="panel">
            <h2>Ledger entries</h2>
            <Problem error={ledger.error} />
            {!state.ledgerTransactionId && <p>No posted transaction yet.</p>}
            {state.ledgerTransactionId && ledger.isPending && (
              <p>Loading entries…</p>
            )}
            {ledger.isSuccess && !posting && (
              <p>The linked transaction was not returned by the ledger.</p>
            )}
            {posting && (
              <>
                <p className="mono muted">{posting.id}</p>
                <div className="table-wrap">
                  <table>
                    <thead>
                      <tr>
                        <th>Account</th>
                        <th>Side</th>
                        <th>Amount</th>
                      </tr>
                    </thead>
                    <tbody>
                      {posting.entries.map((entry, index) => (
                        <tr key={entry.accountId + '-' + index}>
                          <td>
                            <Link to={'/ledger/' + entry.accountId}>
                              {entry.accountType}
                            </Link>
                          </td>
                          <td>{entry.side}</td>
                          <td>{money(entry.amount, entry.currency)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </>
            )}
          </section>
        </>
      )}
    </>
  );
}
