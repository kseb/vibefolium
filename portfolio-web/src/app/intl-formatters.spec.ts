import { collator, dateFormatter, numberFormatter } from './intl-formatters';

describe('shared Intl formatters', () => {
  it('reuses equivalent options and keeps locale, currency and precision separate', () => {
    const euro = numberFormatter('de-DE', { style: 'currency', currency: 'EUR' });
    expect(numberFormatter('de-DE', { currency: 'EUR', style: 'currency' })).toBe(euro);
    expect(euro.format(1234.56)).toBe(new Intl.NumberFormat('de-DE', { style: 'currency', currency: 'EUR' }).format(1234.56));
    expect(numberFormatter('en-US', { style: 'currency', currency: 'EUR' })).not.toBe(euro);
    expect(numberFormatter('de-DE', { style: 'currency', currency: 'USD' })).not.toBe(euro);
    expect(numberFormatter('de-DE', { maximumFractionDigits: 8 }).format(.00000001)).toBe('0,00000001');
    expect(dateFormatter('de-DE', { dateStyle: 'medium', timeZone: 'UTC' })).toBe(dateFormatter('de-DE', { timeZone: 'UTC', dateStyle: 'medium' }));
    expect(collator('de', { sensitivity: 'base' })).toBe(collator('de', { sensitivity: 'base' }));
  });

  it('evicts old configurations instead of retaining unbounded formatter instances', () => {
    const first = numberFormatter('en-US', { style: 'currency', currency: 'EUR' });
    for (let i = 0; i < 160; i++) {
      const code = 'X' + String.fromCharCode(65 + Math.floor(i / 26)) + String.fromCharCode(65 + i % 26);
      numberFormatter('en-US', { style: 'currency', currency: code });
    }
    expect(numberFormatter('en-US', { style: 'currency', currency: 'EUR' })).not.toBe(first);
  });
});
