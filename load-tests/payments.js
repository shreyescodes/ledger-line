import http from 'k6/http';
import { Counter, Rate, Trend } from 'k6/metrics';
import exec from 'k6/execution';
import { SharedArray } from 'k6/data';

const target = __ENV.LEDGERLINE_PROFILE;
const rate = Number(__ENV.LEDGERLINE_RATE);
const seconds = Number(__ENV.LEDGERLINE_SECONDS);
const fixture = new SharedArray('fixture', () => [JSON.parse(open(__ENV.LEDGERLINE_FIXTURE))]);
const postLatency = new Trend('write_latency', true);
const postErrors = new Rate('write_errors');
const accepted = new Counter('writes_accepted');
const pending = new Counter('writes_pending');
const originals = new Counter('originals_accepted');
const duplicates = new Counter('duplicate_requests');
const unexpectedReplay = new Counter('duplicate_mismatches');
const statusCodes = new Counter('write_responses');
const durations = ['avg', 'min', 'med', 'max', 'p(50)', 'p(95)', 'p(99)'];

export const options = {
  scenarios: {
    writes: {
      executor: 'constant-arrival-rate',
      rate,
      timeUnit: '1s',
      duration: seconds + 's',
      preAllocatedVUs: Math.max(40, Math.min(2 * rate, 400)),
      gracefulStop: '15s',
    },
  },
  summaryTrendStats: durations,
  thresholds: { duplicate_mismatches: ['count==0'] },
};

function result(response) {
  const ok = response.status === 201 || response.status === 202;
  postLatency.add(response.timings.duration);
  postErrors.add(!ok);
  statusCodes.add(1, { code: String(response.status) });
  if (ok) accepted.add(1);
  if (response.status === 202) pending.add(1);
  return ok;
}

export default function () {
  const [data] = fixture;
  const index = exec.scenario.iterationInTest;
  const from = data.wallets[index % data.wallets.length];
  const to = target.endsWith('-hot') || target === 'hot-account'
    ? data.merchants[0]
    : data.merchants[(31 * index + Math.floor(index / data.wallets.length)) % data.merchants.length];
  const reference = 'perf-' + index;
  const ledger = target.startsWith('ledger-');
  const endpoint = ledger ? 'http://127.0.0.1:18081/v1/transfers' : 'http://127.0.0.1:18082/v1/payments';
  const body = JSON.stringify(ledger
    ? { fromAccountId: from, toAccountId: to, amount: 23, currency: 'INR', reference }
    : { type: 'PAYMENT', payerAccountId: from, payeeAccountId: to, amount: 23, currency: 'INR', reference });
  const params = {
    headers: {
      Authorization: 'Bearer ' + data.token,
      'Content-Type': 'application/json',
      'Idempotency-Key': data.tenant + '-' + index,
      ...(ledger ? { 'X-Tenant-Id': data.tenant } : {}),
    },
    timeout: '12s',
  };
  // Nine originals and one replay yield 10% duplicates among HTTP writes.
  if (target === 'duplicates' && index % 9 === 0) {
    duplicates.add(1);
    const [first, second] = http.batch([['POST', endpoint, body, params], ['POST', endpoint, body, params]]);
    const ok1 = result(first);
    const ok2 = result(second);
    const replays = [first, second].filter((response) => response.headers['Idempotency-Replayed'] === 'true');
    if (ok1 || ok2) originals.add(1);
    unexpectedReplay.add(Number(ok1 && ok2 && (first.body !== second.body || replays.length !== 1)));
  } else {
    if (result(http.post(endpoint, body, params))) originals.add(1);
    unexpectedReplay.add(0);
  }
}

export function handleSummary(data) {
  // Preserve the actual summary without request bodies, keys or authorization headers.
  return { [__ENV.LEDGERLINE_SUMMARY]: JSON.stringify(data, null, 2) + '\n' };
}
