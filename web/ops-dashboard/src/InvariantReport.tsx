export type InvariantReportData = {
  checkedAt: string;
  ok: boolean;
  violations: Readonly<Record<string, number>>;
};

/** Reports only the checks the service actually returned, together with their check time. */
export function InvariantReport({ report }: { report: InvariantReportData }) {
  const checks = Object.entries(report.violations);
  return (
    <section aria-labelledby="invariants-title">
      <h2 id="invariants-title">Ledger invariants</h2>
      <p>Checked at <time dateTime={report.checkedAt}>{report.checkedAt}</time></p>
      {checks.length === 0 ? (
        <p>No invariant results returned.</p>
      ) : (
        <>
          <p>{report.ok && checks.every(([, count]) => count === 0) ? 'No violations reported' : 'Violations reported'}</p>
          <ul>
            {checks.map(([name, count]) => <li key={name}>{name}: {count}</li>)}
          </ul>
        </>
      )}
    </section>
  );
}
