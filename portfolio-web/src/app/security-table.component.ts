import { ChangeDetectionStrategy, Component, effect, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { I18nService } from './i18n.service';
import { numberFormatter } from './intl-formatters';
import { MoneyValue, SecurityTablePage, SecurityTableQuery, SecurityTableRow, SecurityTableSort } from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';
import { UiDatePipe } from './ui-date.pipe';
import { UiTextPipe } from './ui-text.pipe';

@Component({
  selector: 'app-security-table',
  imports: [FormsModule, RouterLink, ButtonModule, InputTextModule, UiDatePipe, UiTextPipe],
  templateUrl: './security-table.component.html',
  styleUrl: './security-table.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SecurityTableComponent {
  private readonly api = inject(PortfolioApiService);
  private readonly i18n = inject(I18nService);
  readonly workspaceId = input.required<string>();
  readonly returnUrl = input.required<string>();
  readonly mode = input.required<'holdings' | 'securities'>();
  readonly revision = input<number | null | undefined>();
  readonly columns: { sort: SecurityTableSort; label: string }[] = [
    { sort: 'NAME', label: 'Security' }, { sort: 'TICKER', label: 'Ticker' },
    { sort: 'ISIN', label: 'ISIN' }, { sort: 'CURRENCY', label: 'Currency' },
  ];
  readonly page = signal<SecurityTablePage<SecurityTableRow> | null>(null);
  readonly loading = signal(true);
  readonly failed = signal(false);
  readonly query = signal<SecurityTableQuery>({ q: '', page: 0, size: 25, sort: 'NAME', direction: 'ASC' });
  search = '';

  constructor() {
    effect(onCleanup => {
      this.revision();
      const query = this.query();
      this.loading.set(true);
      this.failed.set(false);
      const request = this.api.getDatabaseSecurityTable(this.workspaceId(), this.mode(), query).subscribe({
        next: result => {
          const lastPage = Math.max(0, result.totalPages - 1);
          if (result.page > lastPage) {
            this.goTo(lastPage);
            return;
          }
          this.page.set(result);
          this.loading.set(false);
        },
        error: () => {
          this.failed.set(true);
          this.loading.set(false);
        },
      });
      onCleanup(() => request.unsubscribe());
    });
  }

  applySearch(): void {
    this.query.update(query => ({ ...query, q: this.search.trim(), page: 0 }));
  }

  resetSearch(): void {
    this.search = '';
    this.applySearch();
  }

  sortBy(sort: SecurityTableSort): void {
    this.query.update(query => ({ ...query, sort, page: 0,
      direction: query.sort === sort && query.direction === 'ASC' ? 'DESC' : 'ASC' }));
  }

  sortDirection(sort: SecurityTableSort): 'ascending' | 'descending' | null {
    const query = this.query();
    return query.sort === sort ? (query.direction === 'ASC' ? 'ascending' : 'descending') : null;
  }

  goTo(page: number): void {
    this.query.update(query => ({ ...query, page }));
  }

  rowId(row: SecurityTableRow): string {
    return 'securityId' in row ? row.securityId : row.id;
  }

  formatMoney(value: MoneyValue, maximumFractionDigits?: number): string {
    return numberFormatter(this.i18n.locale(), {
      style: 'currency', currency: value.currency, maximumFractionDigits,
    }).format(value.amount);
  }

  formatShares(value: number): string {
    return numberFormatter(this.i18n.locale(), { maximumFractionDigits: 8 }).format(value);
  }
}
