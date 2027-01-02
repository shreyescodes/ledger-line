import type { Schema } from './api';
import { money } from './money';

type AccountBalance = Pick<
  Schema['Account'],
  'currency' | 'ledgerBalance' | 'heldBalance' | 'availableBalance'
>;

export function AccountBalances({ account }: { account: AccountBalance }) {
  return (
    <section aria-labelledby="balances-title">
      <h2 id="balances-title">Account balances</h2>
      <dl className="balance-list">
        <div>
          <dt>Ledger balance</dt>
          <dd>{money(account.ledgerBalance, account.currency)}</dd>
        </div>
        <div>
          <dt>Held balance</dt>
          <dd>{money(account.heldBalance, account.currency)}</dd>
        </div>
        <div>
          <dt>Available balance</dt>
          <dd>{money(account.availableBalance, account.currency)}</dd>
        </div>
      </dl>
    </section>
  );
}
