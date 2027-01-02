import { describe, expect, it } from 'vitest';
import { money, parseAmount } from './money';

describe('money', () => {
  it.each([
    [39200, 'INR', '₹392.00'],
    [5, 'INR', '₹0.05'],
    [0, 'INR', '₹0.00'],
    [-5, 'INR', '-₹0.05'],
    [123456750, 'INR', '₹12,34,567.50'],
    [500, 'JPY', 'JP¥500'],
  ])('shows %i %s as %s', (amount, currency, shown) => {
    expect(money(amount, currency)).toBe(shown);
  });

  it('uses the digits of the services where the browser has others', () => {
    // Intl alone shows neither the paisa of PKR nor the third digit of IQD.
    expect(money(150, 'PKR')).toContain('1.50');
    expect(money(1500, 'IQD')).toContain('1.500');
    expect(money(1234, 'KWD')).toContain('1.234');
  });

  it('keeps every digit of the largest exact amount', () => {
    // As a number this would come out as …409.90.
    expect(money(Number.MAX_SAFE_INTEGER, 'INR')).toBe(
      '₹9,00,71,99,25,47,409.91',
    );
  });

  it('refuses to show an amount that JSON already rounded', () => {
    expect(money(Number.MAX_SAFE_INTEGER + 1, 'INR')).toBe(
      'Amount exceeds the browser’s safe integer range',
    );
  });
});

describe('parseAmount', () => {
  it.each([
    ['392', 'INR', 39200],
    ['392.5', 'INR', 39250],
    ['392.05', 'INR', 39205],
    ['0.29', 'INR', 29],
    ['1.15', 'INR', 115],
    ['500', 'JPY', 500],
    ['1.234', 'KWD', 1234],
    ['90071992547409.91', 'INR', Number.MAX_SAFE_INTEGER],
  ])('reads %s %s as %i minor units', (text, currency, amount) => {
    expect(parseAmount(text, currency)).toBe(amount);
  });

  it.each([
    ['1,50', 'INR'],
    ['1,250.00', 'INR'],
    ['1.005', 'INR'],
    ['1.5', 'JPY'],
    ['1e3', 'INR'],
    ['-1', 'INR'],
    ['.5', 'INR'],
    ['1.', 'INR'],
    ['', 'INR'],
  ])('does not guess what "%s" %s means', (text, currency) => {
    expect(() => parseAmount(text, currency)).toThrow('Enter the amount in');
  });

  it('needs an amount above zero, within the exact range, in a currency', () => {
    expect(() => parseAmount('0.00', 'INR')).toThrow('above zero');
    expect(() => parseAmount('90071992547409.92', 'INR')).toThrow('too large');
    expect(() => parseAmount('1', 'inr')).toThrow('currency code');
  });
});
