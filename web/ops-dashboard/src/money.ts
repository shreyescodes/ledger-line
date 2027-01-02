/**
 * Amounts travel as whole minor units (39200 for ₹392.00). Here they become text and back without
 * floating-point arithmetic, so a cent can't get lost.
 *
 * The digits are those of ISO 4217 as the services know them (java.util.Currency). The browser's
 * own defaults differ: it would show PKR 1.50 as PKR 2.
 */
const DIGITS: Record<number, string> = {
  0:
    'ADP BEF BIF BYB BYR CLP DJF ESP GNF GRD ISK ITL JPY KMF KRW LUF MGF PTE ' +
    'PYG ROL RWF TPE TRL UGX UYI VND VUV XAF XOF XPF',
  3: 'BHD IQD JOD KWD LYD OMR TND',
  4: 'CLF',
};
const digitsOf = new Map(
  Object.entries(DIGITS).flatMap(([digits, codes]) =>
    codes.split(' ').map((code) => [code, Number(digits)] as const),
  ),
);

export function fractionDigits(currency: string): number {
  return digitsOf.get(currency) ?? 2;
}

export function money(amount: number, currency: string): string {
  if (!Number.isSafeInteger(amount))
    return 'Amount exceeds the browser’s safe integer range';
  const digits = fractionDigits(currency);
  const units = String(Math.abs(amount)).padStart(digits + 1, '0');
  const split = units.length - digits;
  const decimal =
    (amount < 0 ? '-' : '') +
    units.slice(0, split) +
    (digits ? '.' + units.slice(split) : '');
  // A string is formatted digit by digit. A number would be rounded to a double first.
  return new Intl.NumberFormat('en-IN', {
    style: 'currency',
    currency,
    minimumFractionDigits: digits,
    maximumFractionDigits: digits,
  }).format(decimal as Intl.StringNumericLiteral);
}

/** Reads "392", "392.5" or "392.00" as minor units. Anything unclear is an error, never a guess. */
export function parseAmount(text: string, currency: string): number {
  if (!/^[A-Z]{3}$/.test(currency))
    throw new Error('Enter a currency code such as INR.');
  const digits = fractionDigits(currency);
  const match = /^(\d+)(?:\.(\d+))?$/.exec(text);
  const fraction = match?.[2] ?? '';
  if (!match || fraction.length > digits)
    throw new Error(
      digits
        ? `Enter the amount in ${currency} with at most ${digits} decimals and no separators, such as ${'1250.' + '0'.repeat(digits)}.`
        : `Enter the amount in ${currency} as a whole number without separators, such as 1250.`,
    );
  const amount = Number(match[1] + fraction.padEnd(digits, '0'));
  if (amount === 0) throw new Error('Enter an amount above zero.');
  if (!Number.isSafeInteger(amount))
    throw new Error('The amount is too large.');
  return amount;
}
