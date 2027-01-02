import http from 'k6/http';
import { Counter, Rate, Trend } from 'k6/metrics';
import exec from 'k6/execution';
import { SharedArray } from 'k6/data';

// run.py sets these and prepares the tenant, see README.md for what each profile is about.
const profile = __ENV.LEDGERLINE_PROFILE;
const seconds = Number(__ENV.LEDGERLINE_SECONDS);
const rate = Number(__ENV.LEDGERLINE_RATE || 0);
const clients = Number(__ENV.LEDGERLINE_CLIENTS || 0);
const bystanders = Number(__ENV.LEDGERLINE_BYSTANDERS || 0);
const fixture = new SharedArray('fixture', () => [JSON.parse(open(__ENV.LEDGERLINE_FIXTURE))]);

const writeLatency = new Trend('write_latency', true);
const bystanderLatency = new Trend('bystander_latency', true);
const writeErrors = new Rate('write_errors');
const pending = new Counter('writes_pending');
const originals = new Counter('originals_accepted');
const bystandersAccepted = new Counter('bystanders_accepted');
const duplicates = new Counter('duplicate_requests');
const mismatches = new Counter('duplicate_mismatches');

const scenarios = {
  // A fixed rate shows how long a request takes. A fixed number of clients, each sending its next
  // request when the last one is answered, shows how much gets through.
  writes: rate
    ? {
        executor: 'constant-arrival-rate',
        rate,
        timeUnit: '1s',
        duration: seconds + 's',
        preAllocatedVUs: Math.max(40, Math.min(2 * rate, 400)),
        gracefulStop: '15s',
      }
    : { executor: 'constant-vus', vus: clients, duration: seconds + 's', gracefulStop: '15s' },
};
if (bystanders) {
  scenarios.bystanders = {
    executor: 'constant-arrival-rate',
    exec: 'bystander',
    rate: bystanders,
    timeUnit: '1s',
    duration: seconds + 's',
    preAllocatedVUs: 4 * bystanders,
    gracefulStop: '15s',
  };
}

export const options = {
  scenarios,
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(50)', 'p(95)', 'p(99)'],
  thresholds: { duplicate_mismatches: ['count==0'] },
};

const at = (list, index) => list[index % list.length];

function payment(data, index) {
  const payee = profile === 'hot-account' ? data.merchants[0] : at(data.merchants, index);
  return {
    type: 'PAYMENT',
    payerAccountId: at(data.wallets, index),
    payeeAccountId: payee,
    amount: data.amount,
    currency: 'INR',
    reference: 'perf-' + index,
  };
}

// Always one debit and two credits, so that the profiles differ only in who shares an account.
function posting(data, index, from, to, other) {
  const entry = (accountId, side, amount) => ({ accountId, side, amount, currency: 'INR' });
  return {
    type: 'PAYMENT',
    reference: 'perf-' + index,
    entries: [
      entry(from, 'DEBIT', data.amount),
      entry(to, 'CREDIT', data.amount - data.fee),
      entry(other, 'CREDIT', data.fee),
    ],
  };
}

function request(data, body) {
  const direct = 'entries' in body;
  const url = direct ? 'http://127.0.0.1:18081/v1/transactions' : 'http://127.0.0.1:18082/v1/payments';
  const headers = {
    Authorization: 'Bearer ' + data.token,
    'Content-Type': 'application/json',
    // The two scenarios count their iterations separately.
    'Idempotency-Key': [data.tenant, exec.scenario.name, exec.scenario.iterationInTest].join('-'),
  };
  if (direct) headers['X-Tenant-Id'] = data.tenant;
  return ['POST', url, JSON.stringify(body), { headers, timeout: '12s' }];
}

function accepted(response, latency) {
  const ok = response.status === 201 || response.status === 202;
  latency.add(response.timings.duration);
  writeErrors.add(!ok);
  if (response.status === 202) pending.add(1);
  return ok;
}

export default function () {
  const [data] = fixture;
  const index = exec.scenario.iterationInTest;
  const body = profile.startsWith('ledger-')
    ? posting(
        data,
        index,
        at(data.wallets, index),
        profile === 'ledger-hot' ? data.merchants[0] : at(data.merchants, index),
        profile === 'ledger-fees' ? data.fees : at(data.others, index),
      )
    : payment(data, index);
  // Every ninth payment is sent twice at once, which makes 10% of the requests duplicates.
  const copies = profile === 'duplicates' && index % 9 === 0 ? 2 : 1;
  const responses = http.batch(Array(copies).fill(request(data, body)));
  const ok = responses.map((response) => accepted(response, writeLatency));
  if (ok.includes(true)) originals.add(1);
  if (copies === 2) {
    duplicates.add(1);
    const replays = responses.filter((response) => response.headers['Idempotency-Replayed'] === 'true');
    const same = responses[0].body === responses[1].body && replays.length === 1;
    mismatches.add(Number(!ok.includes(false) && !same));
  }
}

/** Pays between accounts that nobody else uses, to see whether they suffer from the busy one. */
export function bystander() {
  const [data] = fixture;
  const index = exec.scenario.iterationInTest;
  const { wallets, merchants, others } = data.bystanders;
  const body = posting(data, index, at(wallets, index), at(merchants, index), at(others, index));
  const [response] = http.batch([request(data, body)]);
  if (accepted(response, bystanderLatency)) bystandersAccepted.add(1);
}

export function handleSummary(data) {
  // The summary has no request bodies, keys or tokens.
  return { [__ENV.LEDGERLINE_SUMMARY]: JSON.stringify(data, null, 2) + '\n' };
}
