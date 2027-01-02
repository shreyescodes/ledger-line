import { CircleCheck, CircleAlert } from 'lucide-react';
import { useId } from 'react';

import type { Schema } from './api';

/** Reports only the checks the service actually returned, together with their check time. */
export function InvariantReport({
  report,
  title = 'Ledger invariants',
}: {
  report: Schema['InvariantReport'];
  title?: string;
}) {
  const id = useId();
  const checks = Object.entries(report.violations);
  return (
    <section className="panel" aria-labelledby={id}>
      <h2 id={id}>{title}</h2>
      <p>
        Checked at <time dateTime={report.checkedAt}>{report.checkedAt}</time>
      </p>
      {checks.length === 0 ? (
        <p>No invariant results returned.</p>
      ) : (
        <>
          <p>
            {report.ok && checks.every(([, count]) => count === 0)
              ? 'No violations reported'
              : 'Violations reported'}
          </p>
          <ul className="check-list">
            {checks.map(([name, count]) => (
              <li key={name} className={count ? 'bad' : 'good'}>
                {count ? <CircleAlert /> : <CircleCheck />}
                {name}: {count}
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}
