import { Check, Clock3, Layers3, X } from 'lucide-react';
import type { Schema } from './api';

// A feed snapshot, a filtered result and a cursor page are all partial views.
export function PaymentOverview({ items }: { items?: Schema['Payment'][] }) {
  const total = items?.length ?? 0;
  const complete =
    items?.filter((item) => item.status === 'COMPLETED').length ?? 0;
  const unsuccessful =
    items?.filter(
      (item) => item.status === 'FAILED' || item.status === 'COMPENSATED',
    ).length ?? 0;
  const groups = [
    { name: 'In view', count: total, icon: Layers3, tone: 'total' },
    { name: 'Completed', count: complete, icon: Check, tone: 'good' },
    {
      name: 'In progress',
      count: total - complete - unsuccessful,
      icon: Clock3,
      tone: 'waiting',
    },
    {
      name: 'Unsuccessful',
      count: unsuccessful,
      icon: X,
      tone: 'bad',
      hint: 'Failed or compensated payments',
    },
  ];
  return (
    <dl className="overview" aria-label="Payments on this page">
      {groups.map(({ name, count, icon: Icon, tone, hint }) => (
        <div key={tone} className={'glass stat ' + tone} title={hint}>
          <dt>{name}</dt>
          <dd>
            {items ? count : '—'}
            <span className="stat-icon" aria-hidden="true">
              {tone !== 'total' && (
                <svg className="progress" viewBox="0 0 48 48">
                  <circle cx="24" cy="24" r="21" />
                  <circle
                    cx="24"
                    cy="24"
                    r="21"
                    pathLength="100"
                    strokeDasharray={
                      (total ? (100 * count) / total : 0) + ' 100'
                    }
                  />
                </svg>
              )}
              <Icon />
            </span>
          </dd>
        </div>
      ))}
    </dl>
  );
}
