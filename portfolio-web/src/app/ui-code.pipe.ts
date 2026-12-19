import { Pipe, PipeTransform, inject } from '@angular/core';
import { I18nService } from './i18n.service';

export const codeLabels: Record<string, string> = {
  BUY: 'Buy', SELL: 'Sell', DIVIDEND: 'Dividend', DIVIDENDS: 'Dividend', DEPOSIT: 'Deposit', WITHDRAWAL: 'Withdrawal',
  INTEREST: 'Interest', INTEREST_CHARGE: 'Interest charge', FEES: 'Fees', FEES_REFUND: 'Fee refund',
  TAXES: 'Taxes', TAX_REFUND: 'Tax refund', DELIVERY_INBOUND: 'Inbound delivery', DELIVERY_OUTBOUND: 'Outbound delivery',
  TRANSFER_IN: 'Cash transfer (inbound)', TRANSFER_OUT: 'Cash transfer (outbound)',
  PORTFOLIO_TRANSFER_IN: 'Portfolio transfer (inbound)', PORTFOLIO_TRANSFER_OUT: 'Portfolio transfer (outbound)', UNRESOLVED: 'Unresolved', ACCOUNT_TRANSFER: 'Account transfer', PORTFOLIO_TRANSFER: 'Portfolio transfer',
  ACCOUNT: 'Account', PORTFOLIO: 'Investment portfolio', SECURITY: 'Security', FEE: 'Fee', TAX: 'Tax', GROSS_VALUE: 'Gross value',
  AUTO: 'Automatic', MANUAL: 'Manual', ACTIVE: 'Active', AVAILABLE: 'Available', HIGH: 'High', MEDIUM: 'Medium', LOW: 'Low',
  ELIGIBLE: 'Pending classification', CURRENT: 'Current', SELECTED: 'Selected', AMBIGUOUS: 'Ambiguous', INCOMPATIBLE: 'Incompatible',
  EXCLUDED: 'Excluded', SUGGESTED: 'Suggested', AUTO_SELECTED: 'Selected automatically',
  FRESH: 'Prices current', STALE_REFRESHING: 'Prices updating', STALE_PROVIDER_UNAVAILABLE: 'Last known prices', MISSING: 'Some prices missing',
  OPTIMIZED: 'Optimized', IMPROVED: 'Improved', UNCHANGED: 'Unchanged', WORSENED: 'Worsened',
  CONSERVATIVE: 'Conservative', BASE: 'Base', HISTORICAL: 'Historical', CUSTOM: 'Custom',
  ASSET_CLASS: 'Asset Class', COUNTRY: 'Country', REGION: 'Region', SECTOR: 'Sector',
  VALID: 'Ready', OK: 'Ready', READY: 'Ready', DUPLICATE: 'Duplicate', SKIPPED: 'Skipped', REMOVAL: 'Withdrawal',
  ERROR: 'Error', WARNING: 'Warning', INFO: 'Information',
  MISSING_FX: 'Missing exchange rate', MISSING_PRICE: 'Missing price', NEGATIVE_HOLDING: 'Negative holding',
  PRICE_REFRESHING: 'Prices updating', PROVIDER_UNAVAILABLE: 'Provider unavailable', STALE_PRICE: 'Outdated price',
  TAXONOMY_WEIGHT: 'Invalid classification weight', UNCLASSIFIED: 'Without classification', ZERO_SHARES: 'Zero quantity',
};

@Pipe({ name: 'uiCode', pure: false })
export class UiCodePipe implements PipeTransform {
  private readonly i18n = inject(I18nService);
  transform(code: string | null | undefined): string { return code ? this.i18n.text(codeLabels[code] ?? code) : '—'; }
}
