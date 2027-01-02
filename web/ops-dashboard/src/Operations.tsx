import { Play, ShieldCheck } from 'lucide-react';
import { lazy, Suspense, useState, type FormEvent } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'react-router';

import { request, type Schema } from './api';
import { InvariantReport } from './InvariantReport';
import { money, parseAmount } from './money';
import {
  field,
  formData,
  PageTitle,
  Problem,
  Status,
  UUID_PATTERN,
} from './ui';

/** What payment-service accepts, in minor units. */
const MAX_PAYMENT = 1_000_000_000_000;
const ConsumerChart = lazy(() => import('./ConsumerChart'));

export function useFeatures(tenant: string) {
  return useQuery({
    queryKey: [tenant, 'features'],
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/payment/v1/ops/features', { signal }).then(
        ({ data }) => data,
      ),
    staleTime: 30_000,
    enabled: !!tenant,
  });
}

function useMetrics(tenant: string, enabled: boolean) {
  return useQuery({
    queryKey: [tenant, 'metrics'],
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/payment/v1/ops/metrics', { signal }).then(
        ({ data }) => data,
      ),
    enabled,
    refetchInterval: 15_000,
  });
}

export function Resilience({ tenant }: { tenant: string }) {
  const features = useFeatures(tenant);
  const metrics = useMetrics(tenant, features.data?.metricsEnabled === true);
  const data = metrics.data ?? [];
  const breakers = data.filter(
    (one) =>
      one.metric === 'resilience4j_circuitbreaker_state' && one.value === 1,
  );
  const depth = data.filter(
    (one) => one.metric === 'payments_open' && one.state === 'PENDING_PSP',
  );
  const retry = depth.length
    ? Math.max(...depth.map((one) => one.value))
    : null;
  const consumers = data.filter((one) => one.metric === 'events_lag');
  const chart = Array.from(new Set(consumers.map(({ name }) => name))).map(
    (name) => ({
      name,
      lag: Math.max(
        ...consumers
          .filter((sample) => sample.name === name)
          .map((sample) => sample.value),
      ),
    }),
  );
  return (
    <>
      <PageTitle title="Resilience" />
      <p className="muted">Deployment-wide telemetry from Prometheus.</p>
      <Problem error={features.error ?? metrics.error} />
      {features.data && !features.data.metricsEnabled && (
        <p className="notice">Metrics are disabled on this deployment.</p>
      )}
      {metrics.isFetching && !metrics.data && <p>Loading metrics…</p>}
      <div className="panel-grid">
        <section className="panel">
          <h2>Mock PSP circuit breakers</h2>
          {breakers.length ? (
            <ul className="metric-list">
              {breakers.map((one) => (
                <li key={one.name + one.instance}>
                  <span>
                    {one.name}
                    <small>{one.instance}</small>
                  </span>
                  <Status value={one.state} />
                </li>
              ))}
            </ul>
          ) : (
            <p className="muted">No breaker samples.</p>
          )}
        </section>
        <section className="panel">
          <h2>PSP retry queue</h2>
          <p className="big-number">{retry ?? '—'}</p>
          <p className="muted">Payments queued for the PSP.</p>
        </section>
      </div>
      <section className="panel">
        <h2>Consumer lag</h2>
        {chart.length ? (
          <>
            {chart.some(({ lag }) => lag > 0) && (
              <Suspense fallback={<p className="muted">Loading chart…</p>}>
                <ConsumerChart data={chart} />
              </Suspense>
            )}
            <ul className="metric-list">
              {chart.map(({ name, lag }) => (
                <li key={name}>
                  {name}
                  <strong>{lag} events</strong>
                </li>
              ))}
            </ul>
          </>
        ) : (
          <p className="muted">No consumer lag samples.</p>
        )}
      </section>
    </>
  );
}

export function Invariants({ tenant }: { tenant: string }) {
  const features = useFeatures(tenant);
  const metrics = useMetrics(tenant, features.data?.metricsEnabled === true);
  const check = useMutation({
    mutationFn: () =>
      request(tenant, 'get', '/api/ledger/v1/invariants', {}).then(
        ({ data }) => data,
      ),
  });
  const all = metrics.data ?? [];
  const times = all.filter(
    (one) =>
      one.metric === 'ledger_invariant_last_verified_seconds' && one.value > 0,
  );
  const last = times.length
    ? new Date(Math.max(...times.map((one) => one.value)) * 1_000).toISOString()
    : null;
  const samples = all.filter(
    (one) => one.metric === 'ledger_invariant_violations',
  );
  const checks = Object.fromEntries(
    Array.from(new Set(samples.map(({ name }) => name))).map((name) => [
      name,
      Math.max(
        ...samples.filter((one) => one.name === name).map((one) => one.value),
      ),
    ]),
  );
  return (
    <>
      <PageTitle title="Invariant monitor" />
      <Problem error={features.error ?? metrics.error} />
      {last && Object.keys(checks).length ? (
        <InvariantReport
          report={{
            checkedAt: last,
            ok: Object.values(checks).every((count) => count === 0),
            violations: checks,
          }}
          title="Last scheduled verification · all tenants"
        />
      ) : (
        <p className="notice">No scheduled verification data available.</p>
      )}
      <section className="panel">
        <h2>Verify selected tenant</h2>
        <button
          className="primary"
          disabled={check.isPending}
          onClick={() => check.mutate()}
        >
          <ShieldCheck /> {check.isPending ? 'Verifying…' : 'Verify now'}
        </button>
        <Problem error={check.error} />
        {check.data && (
          <InvariantReport
            report={check.data}
            title="Selected tenant results"
          />
        )}
      </section>
    </>
  );
}

type Attempt = {
  code: number;
  replayed: boolean;
  payment: Schema['Payment'] | null;
  detail?: string;
};

export function Idempotency({ tenant }: { tenant: string }) {
  const [inputError, setInputError] = useState<unknown>();
  const tester = useMutation({
    mutationFn: async ({
      body,
      count,
      key,
    }: {
      body: Schema['CreatePayment'];
      count: number;
      key: string;
    }) => {
      const attempts = await Promise.all(
        Array.from({ length: count }, async (): Promise<Attempt> => {
          try {
            const response = await request(
              tenant,
              'post',
              '/api/payment/v1/payments',
              { key, body },
            );
            return {
              code: response.status,
              replayed: response.headers.get('Idempotency-Replayed') === 'true',
              payment: response.data,
            };
          } catch (error) {
            const code =
              error &&
              typeof error === 'object' &&
              'status' in error &&
              typeof error.status === 'number'
                ? error.status
                : 0;
            return {
              code,
              replayed: false,
              payment: null,
              detail: error instanceof Error ? error.message : String(error),
            };
          }
        }),
      );
      return { key, attempts };
    },
  });
  const attempts = tester.data?.attempts ?? [];
  const successes = attempts.filter((response) => response.payment !== null);
  const paymentIds = Array.from(
    new Set(
      successes
        .map(({ payment }) => payment?.id)
        .filter((id): id is string => !!id),
    ),
  );
  const id = paymentIds.length === 1 ? paymentIds[0] : undefined;
  const originals = successes.filter((one) => !one.replayed).length;
  const payment = useQuery({
    queryKey: [tenant, 'duplicate-test', tester.data?.key, id],
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/payment/v1/payments/{paymentId}', {
        path: { paymentId: id ?? '' },
        signal,
      }).then(({ data }) => data),
    enabled: !!id,
    refetchInterval: ({ state }) =>
      state.data &&
      ['COMPLETED', 'FAILED', 'COMPENSATED'].includes(state.data.status)
        ? false
        : 2_000,
  });
  const ledger = useQuery({
    queryKey: [tenant, 'duplicate-ledger', tester.data?.key, id],
    enabled: !!payment.data?.ledgerTransactionId,
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/ledger/v1/transactions', {
        query: { reference: id ?? '' },
        signal,
      }).then(({ data }) => data.items),
  });
  const expectedTransaction = payment.data?.ledgerTransactionId;
  const verified =
    attempts.length > 1 &&
    successes.length === attempts.length &&
    originals === 1 &&
    payment.data?.status === 'COMPLETED' &&
    !!expectedTransaction &&
    ledger.data?.length === 1 &&
    ledger.data[0].id === expectedTransaction;

  function submit(event: FormEvent<HTMLFormElement>) {
    const data = formData(event);
    const count = Number(field(data, 'count'));
    const currency = field(data, 'currency');
    let amount: number;
    try {
      amount = parseAmount(field(data, 'amount'), currency);
      if (amount > MAX_PAYMENT)
        throw new Error(
          'The largest payment is ' + money(MAX_PAYMENT, currency) + '.',
        );
      if (!Number.isInteger(count) || count < 2 || count > 50)
        throw new Error('Send between 2 and 50 requests.');
    } catch (error) {
      setInputError(error);
      return;
    }
    setInputError(undefined);
    tester.mutate({
      count,
      key: field(data, 'key') || crypto.randomUUID(),
      body: {
        type: 'P2P',
        payerAccountId: field(data, 'payer'),
        payeeAccountId: field(data, 'payee'),
        amount,
        currency,
      },
    });
  }

  return (
    <>
      <PageTitle title="Idempotency tester" />
      <section className="panel">
        <p>
          Send parallel copies of one P2P transfer. A successful test moves
          simulated funds once. Use funded test accounts.
        </p>
        <form className="form-grid" onSubmit={submit}>
          <label>
            Payer account ID
            <input
              placeholder="Account UUID"
              name="payer"
              pattern={UUID_PATTERN}
              required
            />
          </label>
          <label>
            Payee account ID
            <input
              placeholder="Account UUID"
              name="payee"
              pattern={UUID_PATTERN}
              required
            />
          </label>
          <label>
            Amount
            <input
              name="amount"
              inputMode="decimal"
              defaultValue="1.00"
              required
            />
          </label>
          <label>
            Currency
            <input
              name="currency"
              pattern="[A-Z]{3}"
              defaultValue="INR"
              required
            />
          </label>
          <label>
            Concurrent requests
            <input
              type="number"
              name="count"
              min="2"
              max="50"
              step="1"
              defaultValue="5"
              required
            />
          </label>
          <label>
            Idempotency key
            <input name="key" placeholder="Generated when left blank" />
          </label>
          <div>
            <button className="primary" disabled={tester.isPending}>
              <Play /> Run duplicate requests
            </button>
          </div>
        </form>
        {tester.isPending && <p role="status">Sending duplicate requests…</p>}
        <Problem
          error={inputError ?? tester.error ?? payment.error ?? ledger.error}
        />
      </section>
      {tester.data && (
        <section className="panel">
          <h2>Run results</h2>
          <p className="mono muted">{tester.data.key}</p>
          <p role="status">
            {verified
              ? 'Verified one ledger effect'
              : 'One ledger effect has not been verified for this run.'}
          </p>
          <p>
            {originals} original responses · {successes.length - originals}{' '}
            replayed · {attempts.length - successes.length} other results
          </p>
          {id && (
            <p>
              <Link to={'/payments/' + id}>{id}</Link>{' '}
              {payment.data && <Status value={payment.data.status} />}
            </p>
          )}
          {ledger.data && (
            <p>Matching ledger transactions {ledger.data.length}</p>
          )}
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Request</th>
                  <th>HTTP</th>
                  <th>Result</th>
                </tr>
              </thead>
              <tbody>
                {attempts.map((attempt, index) => (
                  <tr key={index}>
                    <td>{index + 1}</td>
                    <td>{attempt.code || '—'}</td>
                    <td>
                      {attempt.payment
                        ? `${attempt.replayed ? 'Replayed' : 'Original'} · ${attempt.payment.id}`
                        : attempt.detail}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}
    </>
  );
}

const faults: NonNullable<Schema['Behaviour']['fault']>[] = [
  'NONE',
  'TIMEOUT_BEFORE',
  'TIMEOUT_AFTER',
  'ERROR_BEFORE',
  'ERROR_AFTER',
  'DROP_AFTER',
];
const webhooks: NonNullable<Schema['Behaviour']['webhooks']>[] = [
  'DELIVERED',
  'LOST',
  'DUPLICATED',
  'OUT_OF_ORDER',
  'CONTRADICTORY',
];

function ChaosForm({
  tenant,
  behaviour,
}: {
  tenant: string;
  behaviour: Schema['Behaviour'];
}) {
  const client = useQueryClient();
  const [revision, setRevision] = useState(0);
  const update = useMutation({
    mutationFn: (body: Schema['Behaviour']) =>
      request(tenant, 'put', '/api/payment/v1/ops/chaos', { body }),
    onSuccess: ({ data }) => {
      client.setQueryData([tenant, 'chaos'], data);
      setRevision((previous) => previous + 1);
    },
  });
  return (
    <>
      <p className="notice">
        Demo only. Changes affect every tenant on this simulator.
      </p>
      <form
        key={revision}
        className="panel form-grid"
        onSubmit={(event) => {
          const data = formData(event);
          update.mutate({
            fault: field(data, 'fault') as Schema['Behaviour']['fault'],
            statusFault: field(
              data,
              'statusFault',
            ) as Schema['Behaviour']['statusFault'],
            webhooks: field(
              data,
              'webhooks',
            ) as Schema['Behaviour']['webhooks'],
            latencyMillis: Number(field(data, 'latencyMillis')),
            faultPercent: Number(field(data, 'faultPercent')),
            faultTimes: field(data, 'faultTimes')
              ? Number(field(data, 'faultTimes'))
              : null,
          });
        }}
      >
        <label>
          Payment fault
          <select name="fault" defaultValue={behaviour.fault}>
            {faults.map((fault) => (
              <option key={fault}>{fault}</option>
            ))}
          </select>
        </label>
        <label>
          Status check fault
          <select name="statusFault" defaultValue={behaviour.statusFault}>
            {faults.map((fault) => (
              <option key={fault}>{fault}</option>
            ))}
          </select>
        </label>
        <label>
          Webhook delivery
          <select name="webhooks" defaultValue={behaviour.webhooks}>
            {webhooks.map((item) => (
              <option key={item}>{item}</option>
            ))}
          </select>
        </label>
        <label>
          Latency in ms
          <input
            name="latencyMillis"
            type="number"
            min="0"
            max="30000"
            defaultValue={behaviour.latencyMillis ?? 0}
            required
          />
        </label>
        <label>
          Fault percentage
          <input
            name="faultPercent"
            type="number"
            min="1"
            max="100"
            defaultValue={behaviour.faultPercent ?? 100}
            required
          />
        </label>
        <label>
          Maximum faults
          <input
            name="faultTimes"
            type="number"
            min="1"
            defaultValue={behaviour.faultTimes ?? ''}
            placeholder="Unlimited"
          />
        </label>
        <div className="actions">
          <button className="primary" disabled={update.isPending}>
            Apply simulator settings
          </button>
          <button
            type="button"
            disabled={update.isPending}
            onClick={() => update.mutate({})}
          >
            Reset simulator
          </button>
        </div>
        <div role="status">
          Current payment fault {behaviour.fault ?? 'NONE'}
        </div>
        <Problem error={update.error} />
      </form>
    </>
  );
}

export function Chaos({ tenant }: { tenant: string }) {
  const features = useFeatures(tenant);
  const behaviour = useQuery({
    queryKey: [tenant, 'chaos'],
    enabled: features.data?.chaosEnabled === true,
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/payment/v1/ops/chaos', { signal }).then(
        ({ data }) => data,
      ),
    staleTime: 5_000,
  });
  return (
    <>
      <PageTitle title="PSP chaos controls" />
      <Problem error={features.error ?? behaviour.error} />
      {features.data && !features.data.chaosEnabled && (
        <p className="notice">
          Chaos controls are disabled on this deployment.
        </p>
      )}
      {behaviour.data && (
        <ChaosForm tenant={tenant} behaviour={behaviour.data} />
      )}
    </>
  );
}
