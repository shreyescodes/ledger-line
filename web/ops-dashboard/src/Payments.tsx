import { useEffect, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError, request, streamPayments, type Schema } from './api';
import { PaymentTimeline } from './PaymentTimeline';
import {
  field,
  formData,
  minorUnits,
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
const recentKey = (tenant: string, before: string | undefined) => [
  tenant,
  'recent',
  before,
];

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
          client.setQueryData(recentKey(tenant, undefined), page);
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
  return enabled ? connection : 'Viewing older payments';
}

export function Payments({ tenant }: { tenant: string }) {
  const navigate = useNavigate();
  const [before, setBefore] = useState<string>();
  const payments = useQuery({
    queryKey: recentKey(tenant, before),
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/payment/v1/payments/recent', {
        query: { before },
        signal,
      }).then(({ data }) => data),
    staleTime: 5_000,
  });
  const connection = useLivePayments(tenant, !before);
  return (
    <>
      <PageTitle title="Payments">
        <Link className="button" to="/tools/idempotency">
          Test idempotency
        </Link>
      </PageTitle>
      <div className="split toolbar">
        <p className="connection" role="status">
          <span className={connection === 'Live' ? 'dot live' : 'dot'} />
          {connection}
        </p>
        <form
          className="inline-form"
          onSubmit={(event) =>
            navigate('/payments/' + field(formData(event), 'payment'))
          }
        >
          <label className="sr-only" htmlFor="payment-search">
            Payment ID
          </label>
          <input
            id="payment-search"
            name="payment"
            placeholder="Payment ID"
            pattern={UUID_PATTERN}
            required
          />
          <button type="submit">Look up</button>
        </form>
      </div>
      <Problem error={payments.error} />
      {payments.isPending && <p>Loading payments…</p>}
      {payments.data &&
        (payments.data.items.length ? (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Payment</th>
                  <th>Type</th>
                  <th>Status</th>
                  <th>Amount</th>
                  <th>Updated</th>
                </tr>
              </thead>
              <tbody>
                {payments.data.items.map((payment) => (
                  <tr key={payment.id}>
                    <td>
                      <Link className="mono" to={'/payments/' + payment.id}>
                        {payment.id}
                      </Link>
                    </td>
                    <td>{payment.type.replaceAll('_', ' ')}</td>
                    <td>
                      <Status value={payment.status} />
                    </td>
                    <td>{minorUnits(payment.amount, payment.currency)}</td>
                    <td>
                      <Time at={payment.updatedAt} />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <p className="empty">No payments in this view.</p>
        ))}
      <div className="actions">
        {before && (
          <button onClick={() => setBefore(undefined)}>Back to live</button>
        )}
        {payments.data?.nextCursor && (
          <button
            onClick={() => setBefore(payments.data?.nextCursor ?? undefined)}
          >
            Older payments
          </button>
        )}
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
        ‹ Payments
      </Link>
      <PageTitle title="Payment detail">
        {state && <Status value={state.status} />}
      </PageTitle>
      <p className="mono muted">{id}</p>
      <Problem error={payment.error} />
      {payment.isPending && <p>Loading payment…</p>}
      {state && (
        <>
          <div className="panel payment-summary">
            <dl>
              <dt>Type</dt>
              <dd>{state.type}</dd>
              <dt>Amount</dt>
              <dd>{minorUnits(state.amount, state.currency)}</dd>
              <dt>Fee</dt>
              <dd>{minorUnits(state.fee, state.currency)}</dd>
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
                          <td>{minorUnits(entry.amount, entry.currency)}</td>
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
