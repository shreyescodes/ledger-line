import type { Schema } from './api';

type PaymentTransition = Schema['PaymentDetails']['history'][number];

/** Shows the persisted saga history in the order returned by payment-service. */
export function PaymentTimeline({
  history,
}: {
  history: readonly PaymentTransition[];
}) {
  return (
    <section className="panel" aria-labelledby="payment-timeline-title">
      <h2 id="payment-timeline-title">Saga timeline</h2>
      {history.length === 0 ? (
        <p>No transitions recorded.</p>
      ) : (
        <ol className="timeline">
          {history.map((transition, index) => (
            <li key={`${index}-${transition.at}`}>
              <strong>{transition.to}</strong>
              {transition.from && <span> from {transition.from}</span>}
              <span> — {transition.cause} </span>
              <time dateTime={transition.at}>{transition.at}</time>
            </li>
          ))}
        </ol>
      )}
    </section>
  );
}
