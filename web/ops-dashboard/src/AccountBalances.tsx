import type { Schema } from './api';
import { minorUnits } from './ui';

type AccountBalance = Pick<
  Schema['Account'],
  'currency' | 'ledgerBalance' | 'heldBalance' | 'availableBalance'
>;

export function AccountBalances({ account }: { account: AccountBalance }) {
  return (
    <section aria-labelledby="balances-title">
      <h2 id="balances-title">Account balances</h2>
      <dl>
        <dt>Ledger balance</dt>
        <dd>{minorUnits(account.ledgerBalance, account.currency)}</dd>
        <dt>Held balance</dt>
        <dd>{minorUnits(account.heldBalance, account.currency)}</dd>
        <dt>Available balance</dt>
        <dd>{minorUnits(account.availableBalance, account.currency)}</dd>
      </dl>
    </section>
  );
}
