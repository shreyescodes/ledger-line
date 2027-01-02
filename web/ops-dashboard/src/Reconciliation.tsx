import { ArrowLeft, ClipboardCheck } from 'lucide-react';
import { useState, type FormEvent } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link, useParams } from 'react-router';
import { request, type Schema } from './api';
import { useMayChange } from './access';
import { money, parseAmount } from './money';
import {
  field,
  formData,
  isUuid,
  PageTitle,
  Problem,
  ReadOnly,
  Status,
  Time,
  UUID_PATTERN,
} from './ui';

const reasons: Schema['Reason'][] = [
  'AMOUNT_MISMATCH',
  'CURRENCY_MISMATCH',
  'MISSING_IN_PSP',
  'MISSING_IN_LEDGER',
  'TIMING_DIFF',
  'DUPLICATE_IN_PSP',
];
const states: Schema['BreakStatus'][] = ['OPEN', 'RESOLVING', 'RESOLVED'];

export function Breaks({ tenant }: { tenant: string }) {
  const [status, setStatus] = useState<Schema['BreakStatus'] | ''>('OPEN');
  const [reason, setReason] = useState<Schema['Reason'] | ''>('');
  const [date, setDate] = useState('');
  const [after, setAfter] = useState<string>();
  const page = useQuery({
    queryKey: [tenant, 'breaks', status, reason, date, after],
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/reconciliation/v1/breaks', {
        query: {
          status: status || undefined,
          reason: reason || undefined,
          date,
          after,
        },
        signal,
      }).then(({ data }) => data),
  });
  return (
    <>
      <PageTitle title="Reconciliation breaks" />
      <div className="toolbar filters">
        <label>
          Status
          <select
            value={status}
            onChange={(e) => {
              setStatus(e.target.value as typeof status);
              setAfter(undefined);
            }}
          >
            <option value="">All</option>
            {states.map((state) => (
              <option key={state}>{state}</option>
            ))}
          </select>
        </label>
        <label>
          Reason
          <select
            value={reason}
            onChange={(e) => {
              setReason(e.target.value as typeof reason);
              setAfter(undefined);
            }}
          >
            <option value="">All</option>
            {reasons.map((item) => (
              <option key={item}>{item}</option>
            ))}
          </select>
        </label>
        <label>
          Settlement date
          <input
            type="date"
            value={date}
            onChange={(e) => {
              setDate(e.target.value);
              setAfter(undefined);
            }}
          />
        </label>
      </div>
      <Problem error={page.error} />
      {page.isPending && <p>Loading breaks…</p>}
      {page.data &&
        (page.data.items.length ? (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Reason</th>
                  <th>Settlement date</th>
                  <th>Status</th>
                  <th>Parked in suspense</th>
                </tr>
              </thead>
              <tbody>
                {page.data.items.map((item) => (
                  <tr key={item.id}>
                    <td>
                      <Link to={'/reconciliation/' + item.id}>
                        {item.reason}
                      </Link>
                    </td>
                    <td>{item.date}</td>
                    <td>
                      <Status value={item.status} />
                    </td>
                    <td>
                      {item.parked
                        .map(({ amount, currency }) => money(amount, currency))
                        .join(' · ') || '—'}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <p className="empty">
            <ClipboardCheck />
            No breaks match these filters.
          </p>
        ))}
      <div className="actions">
        {after && (
          <button onClick={() => setAfter(undefined)}>First page</button>
        )}
        {page.data?.nextCursor && (
          <button onClick={() => setAfter(page.data?.nextCursor ?? undefined)}>
            Next breaks
          </button>
        )}
      </div>
    </>
  );
}

function resolution(
  data: FormData,
  item: Schema['Break'],
  action: Schema['Resolve']['action'],
): Schema['Resolve'] {
  const note = field(data, 'note');
  if (!note) throw new Error('Add a resolution note.');
  switch (action) {
    case 'ACCEPT':
      return { action, note };
    case 'OFFSET':
      return { action, note, otherBreakId: field(data, 'otherBreakId') };
    case 'CORRECT': {
      const currency = field(data, 'currency');
      return {
        action,
        note,
        amount: parseAmount(field(data, 'amount'), currency),
        currency,
        debitAccountId: field(data, 'debitAccountId'),
        creditAccountId: field(data, 'creditAccountId'),
      };
    }
    case 'MOVE':
      return {
        action,
        note,
        destinations: item.parked.map(({ currency }) => {
          const destination = field(data, currency);
          if (destination === 'WRITE_OFF') return { currency, writeOff: true };
          if (!isUuid(destination))
            throw new Error(
              'Enter an account UUID or WRITE_OFF for ' + currency + '.',
            );
          return { currency, accountId: destination };
        }),
      };
  }
}

function ResolveForm({
  tenant,
  item,
}: {
  tenant: string;
  item: Schema['Break'];
}) {
  const [action, setAction] = useState<Schema['Resolve']['action']>(
    item.parked.length ? 'MOVE' : 'ACCEPT',
  );
  const [inputError, setInputError] = useState<unknown>();
  const client = useQueryClient();
  const resolve = useMutation({
    mutationFn: (body: Schema['Resolve']) =>
      request(
        tenant,
        'put',
        '/api/reconciliation/v1/breaks/{breakId}/resolution',
        {
          path: { breakId: item.id },
          body,
        },
      ),
    onSuccess: ({ data }) => {
      client.setQueryData([tenant, 'break', item.id], data);
      void client.invalidateQueries({ queryKey: [tenant, 'breaks'] });
    },
  });
  function submit(event: FormEvent<HTMLFormElement>) {
    const data = formData(event);
    setInputError(undefined);
    try {
      resolve.mutate(resolution(data, item, action));
    } catch (error) {
      setInputError(error);
    }
  }
  return (
    <section className="panel">
      <h2>Resolve break</h2>
      <form className="form-grid" onSubmit={submit}>
        <label>
          Action
          <select
            value={action}
            onChange={(e) => setAction(e.target.value as typeof action)}
          >
            {item.parked.length ? (
              <>
                <option value="MOVE">Move parked funds</option>
                <option value="OFFSET">Offset with another break</option>
              </>
            ) : (
              <>
                <option value="ACCEPT">Accept without adjustment</option>
                <option value="CORRECT">Post a correction</option>
              </>
            )}
          </select>
        </label>
        {action === 'MOVE' &&
          item.parked.map(({ currency }) => (
            <label key={currency}>
              {currency} destination
              <input
                name={currency}
                placeholder="Account UUID or WRITE_OFF"
                required
              />
            </label>
          ))}
        {action === 'OFFSET' && (
          <label>
            Other break ID
            <input name="otherBreakId" pattern={UUID_PATTERN} required />
          </label>
        )}
        {action === 'CORRECT' && (
          <>
            <label>
              Debit account ID
              <input name="debitAccountId" pattern={UUID_PATTERN} required />
            </label>
            <label>
              Credit account ID
              <input name="creditAccountId" pattern={UUID_PATTERN} required />
            </label>
            <label>
              Amount
              <input
                name="amount"
                inputMode="decimal"
                placeholder="1250.00"
                required
              />
            </label>
            <label>
              Currency
              <input name="currency" pattern="[A-Z]{3}" required />
            </label>
          </>
        )}
        <label className="wide">
          Resolution note
          <textarea name="note" maxLength={1000} required />
        </label>
        <div>
          <button
            className="primary"
            type="submit"
            disabled={resolve.isPending}
          >
            Submit resolution
          </button>
        </div>
        <Problem error={inputError ?? resolve.error} />
      </form>
    </section>
  );
}

export function BreakDetails({ tenant }: { tenant: string }) {
  const { id = '' } = useParams();
  const mayChange = useMayChange();
  const query = useQuery({
    queryKey: [tenant, 'break', id],
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/reconciliation/v1/breaks/{breakId}', {
        path: { breakId: id },
        signal,
      }).then(({ data }) => data),
    refetchInterval: ({ state }) =>
      state.data?.status === 'RESOLVING' ? 2_000 : false,
  });
  const item = query.data;
  return (
    <>
      <Link className="back" to="/reconciliation">
        <ArrowLeft /> Reconciliation breaks
      </Link>
      <PageTitle title={item?.reason ?? 'Break detail'}>
        {item && <Status value={item.status} />}
      </PageTitle>
      <Problem error={query.error} />
      {query.isPending && <p>Loading break…</p>}
      {item && (
        <>
          <section className="panel">
            <p className="mono muted">{item.id}</p>
            <p>{item.explanation}</p>
            <p>Settlement date {item.date}</p>
            {item.parked.map(({ amount, currency }) => (
              <p key={currency}>Parked {money(amount, currency)}</p>
            ))}
            {item.status === 'RESOLVING' && (
              <p role="status">The ledger is applying the resolution.</p>
            )}
          </section>
          {item.status === 'OPEN' &&
            (mayChange ? (
              <ResolveForm key={item.id} tenant={tenant} item={item} />
            ) : (
              <ReadOnly what="Resolving a break" />
            ))}
          <section className="panel">
            <h2>Audit history</h2>
            {item.history?.length ? (
              <ol className="audit">
                {item.history.map((event, index) => (
                  <li key={index}>
                    <strong>{event.kind}</strong> · {event.actor} ·{' '}
                    <Time at={event.at} />
                    {event.note && <p>{event.note}</p>}
                  </li>
                ))}
              </ol>
            ) : (
              <p>No audit events returned.</p>
            )}
          </section>
        </>
      )}
    </>
  );
}
