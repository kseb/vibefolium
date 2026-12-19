import { numberFormatter } from './intl-formatters';
import { UiErrorComponent } from './ui-error.component';
import { UiCodePipe } from './ui-code.pipe';
import { UiDatePipe } from './ui-date.pipe';
import { UI_PRIMITIVES } from './ui-primitives';
import { I18nService } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, inject, OnDestroy, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { AccountInfo, MoneyValue, SecurityInfo } from './portfolio-api.types';
import { WorkspaceFeatureApi } from './workspace-feature-api.service';
import { IncomeReport, IncomeBucket } from './workspace-features.types';
@Component({
  selector: 'app-income', imports: [UiErrorComponent, UiCodePipe, UiDatePipe, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, RouterLink, FormsModule], styleUrl: './workspace-feature.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<main>
    <header appPageHeader><div><h1>{{ ('Dividends & interest' | uiText) }}</h1></div></header>
    <section><form (ngSubmit)="load()">
      <label>{{ ('Year' | uiText) }}<select name="year" [(ngModel)]="year" (ngModelChange)="selectYear()"><option value="">{{ ('Custom range' | uiText) }}</option>
        @for (year of years; track year) { <option [value]="year">{{ year }}</option> }
      </select></label>
      <label>{{ ('From' | uiText) }}<input type="date" name="from" [(ngModel)]="filters.from" (ngModelChange)="year = ''"></label>
      <label>{{ ('To' | uiText) }}<input type="date" name="to" [(ngModel)]="filters.to" (ngModelChange)="year = ''"></label>
      <label>{{ ('Amounts' | uiText) }}<select name="gross" [(ngModel)]="filters.gross"><option [ngValue]="false">{{ ('Net' | uiText) }}</option><option [ngValue]="true">{{ ('Gross' | uiText) }}</option></select></label>
      <label>{{ ('Type' | uiText) }}<select name="type" [(ngModel)]="filters.type"><option value="">{{ ('All income' | uiText) }}</option><option value="DIVIDEND">{{ ('Dividends' | uiText) }}</option><option value="INTEREST">{{ ('Interest' | uiText) }}</option><option value="INTEREST_CHARGE">{{ ('Interest charges' | uiText) }}</option></select></label>
      <label>{{ ('Account' | uiText) }}<select name="account" [(ngModel)]="filters.accountId"><option value="">{{ ('All accounts' | uiText) }}</option>@for (a of accounts(); track a.id) { <option [value]="a.id">{{ a.name }}</option> }</select></label>
      <label>{{ ('Security' | uiText) }}<select name="security" [(ngModel)]="filters.securityId"><option value="">{{ ('All securities' | uiText) }}</option>@for (s of securities(); track s.id) { <option [value]="s.id">{{ s.name }}</option> }</select></label>
      <button pButton type="submit" [disabled]="loading()">{{ loading() ? ('Loading…' | uiText) : ('Apply' | uiText) }}</button></form></section>
    @if (error()) { <div role="alert" class="error"><app-ui-error [message]="error()" /></div> }
    @if (report(); as r) {
      <p>{{ r.from | uiDate }} – {{ r.to | uiDate }} · {{ r.gross ? ('Gross' | uiText) : ('Net' | uiText) }} · {{ r.totals.count }} {{ ('payments' | uiText) }}</p>
      @if (!r.totals.complete) { <p class="warning" role="status">{{ ('Incomplete currency conversion. Totals with missing values are unavailable.' | uiText) }}</p> }
      @for (warning of r.warnings; track $index) { <p class="warning">{{ warning }}</p> }
      <section class="metrics">
        <div><span>{{ ('Dividends' | uiText) }}</span><strong>{{ money(r.totals.dividends) | uiText }}</strong></div>
        <div><span>{{ ('Interest' | uiText) }}</span><strong>{{ money(r.totals.interest) | uiText }}</strong></div>
        <div><span>{{ ('Interest charges' | uiText) }}</span><strong>{{ money(r.totals.interestCharges) | uiText }}</strong></div>
        <div><span>{{ ('Total' | uiText) }}</span><strong>{{ money(r.totals.total) | uiText }}</strong></div>
        <div><span>{{ ('Attached taxes' | uiText) }}</span><strong>{{ money(r.totals.taxes) | uiText }}</strong></div>
        <div><span>{{ ('Attached fees' | uiText) }}</span><strong>{{ money(r.totals.fees) | uiText }}</strong></div>
      </section>
      <section><h2>{{ ('Monthly income' | uiText) }}</h2><div class="table-frame"><table><thead><tr><th>{{ ('Month' | uiText) }}</th><th>{{ ('Income' | uiText) }}</th><th class="numeric">{{ ('Amount' | uiText) }}</th></tr></thead><tbody>
        @for (b of r.months; track b.key) { <tr><td><a [routerLink]="['/workspaces', id, 'transactions']" [queryParams]="bucketQuery(b, 'month')">{{ b.key | uiDate:'month' }}</a></td>
          <td class="bar-cell"><div class="bar" [class.negative]="(b.totals.total?.amount ?? 0) < 0" [style.width.%]="barWidth(b, r)"></div></td><td class="numeric">{{ money(b.totals.total) | uiText }}</td></tr> }
      </tbody></table></div></section>
      <section><h2>{{ ('By year' | uiText) }}</h2><table><thead><tr><th>{{ ('Year' | uiText) }}</th><th class="numeric">{{ ('Dividends' | uiText) }}</th><th class="numeric">{{ ('Interest' | uiText) }}</th><th class="numeric">{{ ('Interest charges' | uiText) }}</th><th class="numeric">{{ ('Total' | uiText) }}</th></tr></thead><tbody>
        @for (b of r.years; track b.key) { <tr><td><a [routerLink]="['/workspaces', id, 'transactions']" [queryParams]="bucketQuery(b, 'year')">{{ b.label }}</a></td><td class="numeric">{{ money(b.totals.dividends) | uiText }}</td><td class="numeric">{{ money(b.totals.interest) | uiText }}</td><td class="numeric">{{ money(b.totals.interestCharges) | uiText }}</td><td class="numeric">{{ money(b.totals.total) | uiText }}</td></tr> }
      </tbody></table></section>
      <section><h2>{{ ('By security / account' | uiText) }}</h2><table><thead><tr><th>{{ ('Name' | uiText) }}</th><th>{{ ('Income' | uiText) }}</th></tr></thead><tbody>
        @for (b of r.vehicles; track b.key) { <tr><td><a [routerLink]="['/workspaces', id, 'transactions']" [queryParams]="bucketQuery(b, 'vehicle')">{{ b.label }}</a></td><td class="numeric">{{ money(b.totals.total) | uiText }}</td></tr> }
      </tbody></table></section>
      <section><h2>{{ ('Payments' | uiText) }}</h2><div class="table-frame"><table><thead><tr><th>{{ ('Date' | uiText) }}</th><th>{{ ('Type' | uiText) }}</th><th>{{ ('Security / account' | uiText) }}</th><th class="numeric">{{ ('Original net' | uiText) }}</th><th class="numeric">{{ ('Net' | uiText) }}</th><th class="numeric">{{ ('Gross' | uiText) }}</th><th class="numeric">{{ ('Taxes' | uiText) }}</th><th class="numeric">{{ ('Fees' | uiText) }}</th><th>{{ ('Details' | uiText) }}</th></tr></thead><tbody>
        @for (p of r.payments; track p.transactionId) { <tr><td>{{ p.date | uiDate }}</td><td>{{ p.type | uiCode }}</td><td>{{ p.securityName ?? p.accountName }}</td><td class="numeric">{{ money(p.originalNet) | uiText }}</td><td class="numeric">{{ money(p.net) | uiText }}</td><td class="numeric">{{ money(p.gross) | uiText }}</td><td class="numeric">{{ money(p.taxes) | uiText }}</td><td class="numeric">{{ money(p.fees) | uiText }}</td><td><a [routerLink]="['/workspaces', id, 'transactions', p.transactionId, 'edit']">{{ ('Review' | uiText) }}</a></td></tr> }
      </tbody></table></div>@if (!r.payments.length) { <p>{{ ('No income in this selection.' | uiText) }}</p> }</section>
    }
  </main>`,
})
export class IncomeComponent implements OnDestroy {
  readonly i18n = inject(I18nService);
  private readonly api = inject(WorkspaceFeatureApi);
  readonly id = inject(ActivatedRoute).snapshot.paramMap.get('workspaceId') ?? '';
  readonly report = signal<IncomeReport | null>(null); readonly loading = signal(false); readonly error = signal('');
  readonly accounts = signal<AccountInfo[]>([]); readonly securities = signal<SecurityInfo[]>([]);
  readonly years = Array.from({ length: 40 }, (_, i) => new Date().getFullYear() - i);
  year = String(new Date().getFullYear());
  filters = { from: `${this.year}-01-01`, to: new Date().toLocaleDateString('sv-SE'), gross: false, type: '', accountId: '', securityId: '' };
  private appliedFilters = { ...this.filters };
  private request?: Subscription; private entities?: Subscription;
  constructor() {
    this.entities = this.api.options(this.id)
      .subscribe({ next: r => { this.accounts.set(r.accounts); this.securities.set(r.securities); }, error: () => this.error.set('Unable to load filters.') });
    this.load();
  }
  selectYear(): void { if (this.year) { this.filters.from = `${this.year}-01-01`; this.filters.to = this.year === String(new Date().getFullYear()) ? new Date().toLocaleDateString('sv-SE') : `${this.year}-12-31`; } }
  load(): void {
    this.request?.unsubscribe(); this.report.set(null); this.loading.set(true); this.error.set('');
    const filters = { ...this.filters };
    this.request = this.api.income(this.id, filters).subscribe({ next: r => { this.appliedFilters = filters; this.report.set(r); this.loading.set(false); },
      error: (e: unknown) => { this.error.set(e instanceof HttpErrorResponse ? e.error?.message ?? 'Unable to load income.' : 'Unable to load income.'); this.loading.set(false); } });
  }
  money(value: MoneyValue | null): string { return value ? numberFormatter(this.i18n.locale(), { style: 'currency', currency: value.currency }).format(value.amount) : 'Unavailable'; }
  barWidth(bucket: IncomeBucket, report: IncomeReport): number {
    const max = Math.max(...report.months.map(b => Math.abs(b.totals.total?.amount ?? 0)), 1);
    return Math.abs(bucket.totals.total?.amount ?? 0) / max * 100;
  }
  bucketQuery(bucket: IncomeBucket, kind: string): Record<string, string> {
    const r = this.report(); const query: Record<string, string> = { from: r?.from ?? '', to: r?.to ?? '', accountId: this.appliedFilters.accountId, securityId: this.appliedFilters.securityId, type: this.appliedFilters.type, incomeOnly: 'true' };
    if (kind === 'vehicle') query[bucket.key.startsWith('account:') ? 'accountId' : 'securityId'] = bucket.key.split(':')[1];
    if (kind === 'year') { query['from'] = `${bucket.key}-01-01`; query['to'] = `${bucket.key}-12-31`; }
    if (kind === 'month') { query['from'] = `${bucket.key}-01`; const [year, month] = bucket.key.split('-').map(Number); query['to'] = `${bucket.key}-${String(new Date(year, month, 0).getDate()).padStart(2, '0')}`; }
    if (r) {
      if (query['from'] < r.from) query['from'] = r.from;
      if (query['to'] > r.to) query['to'] = r.to;
    }
    return query;
  }
  ngOnDestroy(): void { this.request?.unsubscribe(); this.entities?.unsubscribe(); }
}
