export type AccountBalance = {
  currency: string;
  ledgerBalance: number;
  heldBalance: number;
  availableBalance: number;
};

// The API uses integer minor units. Do not display a rounded JavaScript number as money.
function minorUnits(amount: number, currency: string): string {
  if (!Number.isSafeInteger(amount)) return 'Amount exceeds the browser’s safe integer range';
  return `${amount.toLocaleString('en-US')} ${currency} minor units`;
}

export function AccountBalances({ account }: { account: AccountBalance }) {
  return (
    <section aria-labelledby="balances-title">
      <h2 id="balances-title">Account balances</h2>
      <dl>
        <dt>Ledger balance</dt><dd>{minorUnits(account.ledgerBalance, account.currency)}</dd>
        <dt>Held balance</dt><dd>{minorUnits(account.heldBalance, account.currency)}</dd>
        <dt>Available balance</dt><dd>{minorUnits(account.availableBalance, account.currency)}</dd>
      </dl>
    </section>
  );
}
