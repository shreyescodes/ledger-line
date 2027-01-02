import { useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import { useQuery } from '@tanstack/react-query';
import { request } from './api';
import { AccountBalances } from './AccountBalances';
import { money } from './money';
import { field, formData, PageTitle, Problem, Time, UUID_PATTERN } from './ui';

function Entries({ tenant, id }: { tenant: string; id: string }) {
  const [after, setAfter] = useState<number>();
  const entries = useQuery({
    queryKey: [tenant, 'entries', id, after],
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/ledger/v1/accounts/{accountId}/entries', {
        path: { accountId: id },
        query: { after },
        signal,
      }).then(({ data }) => data),
  });
  const next = entries.data?.nextCursor;
  return (
    <section className="panel">
      <h2>Statement</h2>
      <Problem error={entries.error} />
      {entries.isPending && <p>Loading statement…</p>}
      {entries.data &&
        (entries.data.items.length ? (
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Transaction</th>
                  <th>Side</th>
                  <th>Amount</th>
                  <th>Recorded</th>
                </tr>
              </thead>
              <tbody>
                {entries.data.items.map((entry) => (
                  <tr key={entry.entryId}>
                    <td>
                      <div>{entry.transactionType}</div>
                      <small className="mono muted">
                        {entry.transactionId}
                      </small>
                    </td>
                    <td>{entry.side}</td>
                    <td>{money(entry.amount, entry.currency)}</td>
                    <td>
                      <Time at={entry.recordedAt} />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <p>No entries on this page.</p>
        ))}
      <div className="actions">
        {after !== undefined && (
          <button onClick={() => setAfter(undefined)}>First page</button>
        )}
        {typeof next === 'number' && Number.isSafeInteger(next) && (
          <button onClick={() => setAfter(next)}>Next entries</button>
        )}
        {typeof next === 'number' && !Number.isSafeInteger(next) && (
          <p>Statement cursor is outside the browser’s safe integer range.</p>
        )}
      </div>
    </section>
  );
}

export function Ledger({ tenant }: { tenant: string }) {
  const { id = '' } = useParams();
  const navigate = useNavigate();
  const account = useQuery({
    queryKey: [tenant, 'account', id],
    queryFn: ({ signal }) =>
      request(tenant, 'get', '/api/ledger/v1/accounts/{accountId}', {
        path: { accountId: id },
        signal,
      }).then(({ data }) => data),
    enabled: !!id,
  });
  return (
    <>
      <PageTitle title="Ledger explorer" />
      <form
        className="inline-form toolbar"
        onSubmit={(event) =>
          navigate('/ledger/' + field(formData(event), 'account'))
        }
      >
        <label htmlFor="account-id">Account ID</label>
        <input
          id="account-id"
          key={id}
          name="account"
          defaultValue={id}
          placeholder="Account UUID"
          pattern={UUID_PATTERN}
          required
        />
        <button type="submit">Open account</button>
      </form>
      <Problem error={account.error} />
      {id && account.isPending && <p>Loading account…</p>}
      {!id && (
        <p className="empty">
          Enter an account ID or open an account from a payment.
        </p>
      )}
      {account.data && (
        <>
          <p className="muted">
            {account.data.type} · {account.data.currency}
          </p>
          <AccountBalances account={account.data} />
          <Entries key={id} tenant={tenant} id={id} />
        </>
      )}
    </>
  );
}
