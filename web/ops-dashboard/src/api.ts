import { auth } from './auth';
import type { components, paths } from './generated/api';

export type Schema = components['schemas'];
type Method = 'get' | 'post' | 'put';
type Route<M extends Method> = {
  [P in keyof paths]: NonNullable<paths[P][M]> extends never ? never : P;
}[keyof paths];
type Operation<M extends Method, P extends Route<M>> = NonNullable<paths[P][M]>;
type Params<T, K extends string> = T extends { parameters: infer A }
  ? K extends keyof A
    ? NonNullable<A[K]>
    : never
  : never;
type Body<T> = T extends {
  requestBody: { content: { 'application/json': infer V } };
}
  ? { body: V }
  : { body?: never };
type Json<R> = R extends { content: { 'application/json': infer V } }
  ? V
  : never;
type Result<T> = T extends { responses: infer R } ? Json<R[keyof R]> : never;
type Args<T> = Body<T> & {
  query?: Params<T, 'query'>;
  signal?: AbortSignal;
  key?: string;
} & ([Params<T, 'path'>] extends [never]
    ? { path?: never }
    : { path: Params<T, 'path'> });

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

async function headers(tenant: string): Promise<Headers> {
  const user = await auth.getUser();
  if (!user || user.expired)
    throw new ApiError(401, 'Your session expired. Sign in again.');
  return new Headers({
    Authorization: 'Bearer ' + user.access_token,
    'X-Tenant-Id': tenant,
  });
}

async function check(response: Response) {
  if (response.ok) return;
  const problem: unknown = await response.json().catch(() => null);
  const detail =
    problem &&
    typeof problem === 'object' &&
    'detail' in problem &&
    typeof problem.detail === 'string'
      ? problem.detail
      : response.statusText;
  throw new ApiError(response.status, detail || 'Service request failed.');
}

export async function request<M extends Method, P extends Route<M>>(
  tenant: string,
  method: M,
  route: P,
  options: Args<Operation<M, P>>,
): Promise<{
  data: Result<Operation<M, P>>;
  headers: Headers;
  status: number;
}> {
  const authHeaders = await headers(tenant);
  authHeaders.set('Accept', 'application/json');
  if (options.key) authHeaders.set('Idempotency-Key', options.key);
  if (options.body !== undefined)
    authHeaders.set('Content-Type', 'application/json');
  const path = route.replace(/\{(\w+)\}/g, (_, key: string) => {
    const values = options.path as Record<string, string> | undefined;
    if (!values?.[key]) throw new Error('Missing path value: ' + key);
    return encodeURIComponent(values[key]);
  });
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(options.query ?? {})) {
    if (value !== undefined && value !== null && value !== '')
      query.set(key, String(value));
  }
  const response = await fetch(
    path + (query.size ? '?' + query.toString() : ''),
    {
      method: method.toUpperCase(),
      headers: authHeaders,
      body:
        options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: options.signal,
      cache: 'no-store',
    },
  );
  await check(response);
  const data = (await response.json()) as Result<Operation<M, P>>;
  return { data, headers: response.headers, status: response.status };
}

export async function streamPayments(
  tenant: string,
  signal: AbortSignal,
  onSnapshot: (page: Schema['RecentPayments']) => void,
) {
  const authHeaders = await headers(tenant);
  authHeaders.set('Accept', 'text/event-stream');
  const response = await fetch(
    '/api/payment/v1/payments/feed' satisfies Route<'get'>,
    {
      headers: authHeaders,
      signal,
      cache: 'no-store',
    },
  );
  await check(response);
  if (
    !response.body ||
    !response.headers.get('Content-Type')?.startsWith('text/event-stream')
  ) {
    throw new Error('Expected a payment stream.');
  }
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = '';
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) return;
      buffer += value;
      // The dashboard endpoint emits LF-delimited frames, with one JSON data line per snapshot.
      let boundary = buffer.indexOf('\n\n');
      while (boundary !== -1) {
        const frame = buffer.slice(0, boundary);
        buffer = buffer.slice(boundary + 2);
        if (frame.startsWith('event: snapshot\ndata: ')) {
          onSnapshot(
            JSON.parse(
              frame.slice('event: snapshot\ndata: '.length),
            ) as Schema['RecentPayments'],
          );
        }
        boundary = buffer.indexOf('\n\n');
      }
      if (buffer.length > 512_000)
        throw new Error('Payment stream frame is too large.');
    }
  } finally {
    await reader.cancel().catch(() => undefined);
    reader.releaseLock();
  }
}
