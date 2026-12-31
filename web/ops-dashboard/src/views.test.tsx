import { render, screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { AccountBalances } from './AccountBalances';
import { PaymentTimeline } from './PaymentTimeline';
import { InvariantReport } from './InvariantReport';

describe('payment timeline', () => {
  it('shows the saved transitions in order, with their causes and times', () => {
    render(
      <PaymentTimeline
        history={[
          {
            from: null,
            to: 'INITIATED',
            cause: 'created',
            at: '2026-12-31T00:00:00Z',
          },
          {
            from: 'INITIATED',
            to: 'PSP_UNKNOWN',
            cause: 'timeout',
            at: '2026-12-31T00:00:01Z',
          },
        ]}
      />,
    );
    const steps = within(screen.getByRole('list')).getAllByRole('listitem');
    expect(steps[0]).toHaveTextContent('INITIATED');
    expect(steps[1]).toHaveTextContent('PSP_UNKNOWN from INITIATED — timeout');
    expect(within(steps[1]).getByText('2026-12-31T00:00:01Z')).toHaveAttribute(
      'datetime',
      '2026-12-31T00:00:01Z',
    );
  });

  it('explains an empty history', () => {
    render(<PaymentTimeline history={[]} />);
    expect(screen.getByText('No transitions recorded.')).toBeInTheDocument();
  });
});

describe('account balances', () => {
  it('distinguishes ledger, held and available amounts in minor units', () => {
    render(
      <AccountBalances
        account={{
          currency: 'INR',
          ledgerBalance: 10000,
          heldBalance: 2500,
          availableBalance: 7500,
        }}
      />,
    );
    expect(screen.getByText('10,000 INR minor units')).toBeInTheDocument();
    expect(screen.getByText('2,500 INR minor units')).toBeInTheDocument();
    expect(screen.getByText('7,500 INR minor units')).toBeInTheDocument();
  });

  it('does not present an unsafe integer as an exact amount', () => {
    render(
      <AccountBalances
        account={{
          currency: 'INR',
          ledgerBalance: Number.MAX_SAFE_INTEGER + 1,
          heldBalance: 0,
          availableBalance: 0,
        }}
      />,
    );
    expect(
      screen.getByText('Amount exceeds the browser’s safe integer range'),
    ).toBeInTheDocument();
  });
});

describe('invariant report', () => {
  it('shows the check time and violations', () => {
    render(
      <InvariantReport
        report={{
          checkedAt: '2026-12-31T00:00:00Z',
          ok: false,
          violations: { books_sum_to_zero: 1 },
        }}
      />,
    );
    expect(screen.getByText('Violations reported')).toBeInTheDocument();
    expect(screen.getByText('books_sum_to_zero: 1')).toBeInTheDocument();
    expect(screen.getByText('2026-12-31T00:00:00Z')).toHaveAttribute(
      'datetime',
      '2026-12-31T00:00:00Z',
    );
  });

  it('does not claim success when no checks were returned', () => {
    render(
      <InvariantReport
        report={{ checkedAt: '2026-12-31T00:00:00Z', ok: true, violations: {} }}
      />,
    );
    expect(
      screen.getByText('No invariant results returned.'),
    ).toBeInTheDocument();
    expect(
      screen.queryByText('No violations reported'),
    ).not.toBeInTheDocument();
  });
});
