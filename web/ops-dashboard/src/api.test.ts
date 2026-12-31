import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError, request, streamPayments, type Schema } from './api';
import { auth } from './auth';
import { fakeApi, id, payment, problem, TENANT } from './testing';

vi.mock('./auth', () => ({ auth: { getUser: vi.fn() } }));
const signedIn = (expired = false) =>
  vi
    .mocked(auth.getUser)
    .mockResolvedValue({ access_token: 'token', expired } as never);
afterEach(() => vi.mocked(auth.getUser).mockReset());

const FEED = 'GET /api/payment/v1/payments/feed';
function feed(...chunks: string[]) {
  const bytes = new TextEncoder();
  return new Response(
    new ReadableStream({
      start(controller) {
        for (const chunk of chunks) controller.enqueue(bytes.encode(chunk));
        controller.close();
      },
    }),
    { headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' } },
  );
}
async function snapshots(response: Response) {
  signedIn();
  fakeApi({ [FEED]: response });
  const pages: Schema['RecentPayments'][] = [];
  await streamPayments(TENANT, new AbortController().signal, (page) =>
    pages.push(page),
  );
  return pages;
}
const page = (n: number) => ({
  items: [payment({ id: id(n) })],
  nextCursor: null,
});
const frame = (n: number) =>
  'event: snapshot\ndata: ' + JSON.stringify(page(n)) + '\n\n';

describe('request', () => {
  it('sends the token, the tenant and only the query values that are set', async () => {
    signedIn();
    const calls = fakeApi({
      'GET /api/payment/v1/payments/recent': { items: [], nextCursor: null },
    });
    await request(TENANT, 'get', '/api/payment/v1/payments/recent', {
      query: { status: 'FAILED', before: undefined },
    });
    expect(calls[0].query).toEqual({ status: 'FAILED' });
    expect(calls[0].headers.get('Authorization')).toBe('Bearer token');
    expect(calls[0].headers.get('X-Tenant-Id')).toBe(TENANT);
  });

  it('reports the detail of a problem with its status', async () => {
    signedIn();
    fakeApi({
      'GET /api/payment/v1/ops/features': problem(403, 'Only an operator may.'),
    });
    const failed = request(TENANT, 'get', '/api/payment/v1/ops/features', {});
    await expect(failed).rejects.toThrow('Only an operator may.');
    await expect(failed).rejects.toMatchObject({ status: 403 });
  });

  it('asks nothing with an expired session', async () => {
    signedIn(true);
    const calls = fakeApi({});
    await expect(
      request(TENANT, 'get', '/api/payment/v1/ops/features', {}),
    ).rejects.toBeInstanceOf(ApiError);
    expect(calls).toHaveLength(0);
  });
});

describe('payment feed', () => {
  it('reads every snapshot, however the network cuts the stream', async () => {
    const text = ': keep-alive\n\n' + frame(1) + frame(2);
    const cuts = text.match(/[^]{1,7}/g) ?? [];
    expect(cuts.length).toBeGreaterThan(50);
    expect(await snapshots(feed(...cuts))).toEqual([page(1), page(2)]);
  });

  it('ignores a snapshot that was cut off', async () => {
    expect(await snapshots(feed(frame(1), frame(2).slice(0, -10)))).toEqual([
      page(1),
    ]);
  });

  it('gives up on a frame that never ends', async () => {
    await expect(snapshots(feed('x'.repeat(512_001)))).rejects.toThrow(
      'too large',
    );
  });

  it('refuses an answer that is not a stream', async () => {
    await expect(snapshots(Response.json({}))).rejects.toThrow(
      'Expected a payment stream.',
    );
  });
});
