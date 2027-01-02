import { CircleCheck, CircleX, Clock3 } from 'lucide-react';
import type { ReactNode } from 'react';
import type { Schema } from './api';
import { money } from './money';
import mark from './assets/mark.svg';

// A feed snapshot, a filtered result and a cursor page are all partial views.
export function PaymentOverview({
  items,
  children,
}: {
  items?: Schema['Payment'][];
  children?: ReactNode;
}) {
  const total = items?.length ?? 0;
  const amounts = new Map<string, number>();
  let complete = 0;
  let unsuccessful = 0;
  for (const { status, amount, currency } of items ?? []) {
    if (status === 'COMPLETED') {
      complete++;
      // Sum minor units within the same currency. Never display a rounded total.
      const sum = (amounts.get(currency) ?? 0) + amount;
      amounts.set(
        currency,
        Number.isSafeInteger(amount) && Number.isSafeInteger(sum) ? sum : NaN,
      );
    } else if (status === 'FAILED' || status === 'COMPENSATED') {
      unsuccessful++;
    }
  }
  const groups = [
    { name: 'Completed', count: complete, icon: CircleCheck, tone: 'good' },
    {
      name: 'In progress',
      count: total - complete - unsuccessful,
      icon: Clock3,
      tone: 'waiting',
    },
    {
      name: 'Unsuccessful',
      count: unsuccessful,
      icon: CircleX,
      tone: 'bad',
      hint: 'Failed or compensated payments',
    },
  ];
  return (
    <div className="payment-overview">
      <section className="volume" aria-label="Completed volume on this page">
        <h2>
          Completed volume <img src={mark} alt="" />
        </h2>
        {amounts.size ? (
          Array.from(amounts, ([currency, amount]) => (
            <p key={currency} className="volume-amount">
              {Number.isSafeInteger(amount)
                ? money(amount, currency)
                : 'Unavailable'}{' '}
              <span>{currency}</span>
            </p>
          ))
        ) : (
          <p className="volume-amount">—</p>
        )}
        <p className="volume-scope">Completed payments on this page</p>
      </section>
      <div className="summary glass">
        <dl className="overview" aria-label="Payments on this page">
          <div className="total">
            <dt>Payments in view</dt>
            <dd>{items ? total : '—'}</dd>
          </div>
          {groups.map(({ name, count, icon: Icon, tone, hint }) => (
            <div key={tone} className={tone} title={hint}>
              <dt>
                <Icon /> {name}
              </dt>
              <dd>{items ? count : '—'}</dd>
            </div>
          ))}
        </dl>
        {children}
      </div>
    </div>
  );
}
