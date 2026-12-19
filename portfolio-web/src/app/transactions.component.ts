import { numberFormatter, dateFormatter } from './intl-formatters';
import { UiErrorComponent } from './ui-error.component';
import { UiCodePipe } from './ui-code.pipe';
import { UI_PRIMITIVES } from './ui-primitives';
import { I18nService } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, inject, signal } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { forkJoin, of, Subscription } from 'rxjs';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

import { PortfolioApiService } from './portfolio-api.service';
import {
  AccountInfo,
  MoneyValue,
  PortfolioInfo,
  SecurityInfo,
  TransactionEvent,
  TransactionFilters,
  TransactionPage,
  TransactionSort,
  TransactionSortDirection,
  TransactionType,
} from './portfolio-api.types';

type PageState = 'loading' | 'loaded' | 'error';

@Component({
  selector: 'app-transactions',
  imports: [UiErrorComponent, UiCodePipe, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, RouterLink, FormsModule],
  templateUrl: './transactions.component.html',
  styleUrl: './transactions.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TransactionsComponent {
  readonly i18n = inject(I18nService);
  private readonly api = inject(PortfolioApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  private transactionsRequest?: Subscription;
  private optionsRequest?: Subscription;
  private appliedFilters: TransactionFilters = { size: 50 };
  private appliedKey = '';
  private appliedQuery: Record<string, string | number | boolean> = {};
  private optionsScope?: boolean;
  readonly optionsError = signal('');
  get returnUrl(): string {
    const base = this.databaseMode ? ['/workspaces', this.workspaceId, 'transactions'] : ['/documents', this.documentId, 'transactions'];
    return this.router.serializeUrl(this.router.createUrlTree(base, { queryParams: this.appliedQuery }));
  }

  readonly documentId = this.route.snapshot.paramMap.get('documentId') ?? '';
  readonly workspaceId = this.route.snapshot.paramMap.get('workspaceId') ?? '';
  readonly databaseMode = this.workspaceId !== '';
  readonly resourceId = this.databaseMode ? this.workspaceId : this.documentId;
  get locale(): string { return this.i18n.locale(); }
  readonly state = signal<PageState>('loading');
  readonly result = signal<TransactionPage | null>(null);
  readonly accounts = signal<AccountInfo[]>([]);
  readonly portfolios = signal<PortfolioInfo[]>([]);
  readonly securities = signal<SecurityInfo[]>([]);
  readonly errorTitle = signal('');
  readonly errorMessage = signal('');
  readonly validationError = signal('');
  readonly selectedIds = signal<ReadonlySet<string>>(new Set());
  readonly deleting = signal(false);
  readonly deleteError = signal('');
  readonly deleteMessage = signal('');
  readonly deleteMessageParams = signal<Record<string, string | number>>({});

  readonly columns: ReadonlyArray<{ label: string; sort?: TransactionSort; numeric?: boolean }> = [
    { label: 'Transaction date', sort: 'DATE' },
    { label: 'Imported', sort: 'IMPORTED' },
    { label: 'Type', sort: 'TYPE' },
    { label: 'Security / description', sort: 'DESCRIPTION' },
    { label: 'Account / portfolio' },
    { label: 'Shares', sort: 'SHARES', numeric: true },
    { label: 'Amount', sort: 'AMOUNT', numeric: true },
    { label: 'Fees', numeric: true },
    { label: 'Taxes', numeric: true },
  ];
  readonly sorting = signal(false);

  readonly transactionTypes: TransactionType[] = [
    'BUY', 'SELL', 'DIVIDEND', 'DEPOSIT', 'WITHDRAWAL', 'INTEREST', 'INTEREST_CHARGE',
    'FEES', 'FEES_REFUND', 'TAXES', 'TAX_REFUND', 'TRANSFER', 'DELIVERY_INBOUND',
    'DELIVERY_OUTBOUND',
  ];

  filters: TransactionFilters = { size: 50 };

  constructor() {
    this.destroyRef.onDestroy(() => { this.transactionsRequest?.unsubscribe(); this.optionsRequest?.unsubscribe(); });
    (this.route.queryParamMap ?? of(this.route.snapshot.queryParamMap)).pipe(takeUntilDestroyed(this.destroyRef)).subscribe(params => {
      const filters: TransactionFilters = { size: 50 };
      for (const key of ['from', 'to', 'type', 'securityId', 'accountId', 'portfolioId'] as const) {
        const value = params?.get(key); if (value) Object.assign(filters, { [key]: value });
      }
      if (params?.get('incomeOnly') === 'true') filters.incomeOnly = true;
      const sort = this.columns.find(column => column.sort === params?.get('sort'))?.sort;
      if (this.databaseMode && sort) {
        filters.sort = sort;
        filters.direction = params?.get('direction') === 'ASC' ? 'ASC' : 'DESC';
      }
      const size = Number(params?.get('size') ?? 50);
      filters.size = Number.isInteger(size) && size > 0 && size <= 200 ? size : 50;
      const requestedPage = Number(params?.get('page') ?? 0);
      const page = Number.isInteger(requestedPage) && requestedPage >= 0 ? requestedPage : 0;
      if (this.requestKey(filters, page) === this.appliedKey) return;
      this.filters = filters;
      this.validationError.set('');
      this.loadOptions();
      this.loadTransactions(page, true, false);
    });
  }

  applyFilters(): void {
    if (this.deleting()) return;
    if (this.filters.from && this.filters.to && this.filters.from > this.filters.to) {
      this.validationError.set('The start date must not be after the end date.');
      return;
    }
    this.validationError.set('');
    this.loadOptions();
    this.loadTransactions(0);
  }

  setFilter(name: 'from' | 'to' | 'type' | 'securityId' | 'accountId' | 'portfolioId', event: Event): void {
    const value = (event.target as HTMLInputElement | HTMLSelectElement).value;
    this.filters = { ...this.filters, [name]: value || undefined };
  }

  resetFilters(): void {
    if (this.deleting()) return;
    const { sort, direction } = this.appliedFilters;
    this.filters = { size: 50, sort, direction };
    this.validationError.set('');
    this.loadOptions();
    this.loadTransactions(0);
  }

  sortDirection(column?: TransactionSort): 'ascending' | 'descending' | null {
    if (!this.databaseMode || column !== (this.appliedFilters.sort ?? 'DATE')) return null;
    return this.appliedFilters.direction === 'ASC' ? 'ascending' : 'descending';
  }

  sortBy(sort: TransactionSort): void {
    if (this.deleting()) return;
    const active = this.sortDirection(sort);
    const textColumn = sort === 'TYPE' || sort === 'DESCRIPTION';
    const direction: TransactionSortDirection = active === 'descending' || (!active && textColumn) ? 'ASC' : 'DESC';
    const draft = this.filters;
    this.loadTransactions(0, true, true, { ...this.appliedFilters, sort, direction }, true);
    this.filters = { ...draft, sort, direction };
  }

  previousPage(): void {
    const current = this.result();
    if (current && !this.deleting() && current.page > 0) this.loadTransactions(current.page - 1, true, true, this.appliedFilters);
  }

  nextPage(): void {
    const current = this.result();
    if (current && !this.deleting() && current.page + 1 < current.totalPages) this.loadTransactions(current.page + 1, true, true, this.appliedFilters);
  }

  isSelected(id: string): boolean {
    return this.selectedIds().has(id);
  }

  visibleSelectionCount(page: TransactionPage): number {
    return page.transactions.filter(transaction => this.selectedIds().has(transaction.id)).length;
  }

  toggleTransaction(id: string, event: Event): void {
    const selected = (event.target as HTMLInputElement).checked;
    const next = new Set(this.selectedIds());
    if (selected) next.add(id); else next.delete(id);
    this.selectedIds.set(next);
    this.deleteMessage.set('');
  }

  toggleVisible(page: TransactionPage, event: Event): void {
    const selected = (event.target as HTMLInputElement).checked;
    const next = new Set(this.selectedIds());
    page.transactions.forEach(transaction => selected ? next.add(transaction.id) : next.delete(transaction.id));
    this.selectedIds.set(next);
    this.deleteMessage.set('');
  }

  deleteSelected(page: TransactionPage): void {
    const ids = [...this.selectedIds()];
    if (!this.databaseMode || ids.length === 0 || this.deleting()) return;
    const prompt = ids.length === 1
      ? this.i18n.text('Permanently delete this transaction? This cannot be undone.')
      : this.i18n.text('Permanently delete {{count}} transactions? This cannot be undone.', { count: ids.length });
    if (!globalThis.confirm(prompt)) return;

    this.deleting.set(true);
    this.deleteError.set('');
    this.deleteMessage.set('');
    this.api.deleteDatabaseTransactions(this.workspaceId, ids).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: result => {
        this.selectedIds.set(new Set());
        this.deleting.set(false);
        this.deleteMessageParams.set({ count: result.deleted });
        this.deleteMessage.set(result.deleted === 1 ? 'Transaction deleted.' : '{{count}} transactions deleted.');
        const remaining = page.totalElements - result.deleted;
        const targetPage = remaining > 0 && page.page * page.size >= remaining ? Math.max(0, page.page - 1) : page.page;
        this.loadTransactions(targetPage, false, true, this.appliedFilters);
      },
      error: (error: unknown) => {
        this.deleting.set(false);
        this.deleteError.set(error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
          ? error.error.message : 'The selected transactions could not be deleted.');
      },
    });
  }

  formatDate(dateTime: string): string {
    return dateFormatter(this.locale, { dateStyle: 'medium', timeStyle: 'short' })
      .format(new Date(dateTime));
  }

  formatImportedAt(importedAt: string | null): string {
    if (!importedAt) return '—';
    return dateFormatter(this.locale, { dateStyle: 'medium', timeStyle: 'short' })
      .format(new Date(importedAt));
  }

  formatMoney(value: MoneyValue | null): string {
    return value === null ? '—' : numberFormatter(this.locale, {
      style: 'currency', currency: value.currency,
    }).format(value.amount);
  }

  formatShares(value: number | null): string {
    return value === null ? '—' : numberFormatter(this.locale, { maximumFractionDigits: 8 }).format(value);
  }

  typeLabel(type: TransactionType): string {
    return type.toLowerCase().replaceAll('_', ' ').replace(/^./, (letter) => letter.toUpperCase());
  }

  description(transaction: TransactionEvent): string {
    return transaction.securityName ?? transaction.note ?? this.typeLabel(transaction.type);
  }

  ownerDescription(transaction: TransactionEvent): string {
    if (transaction.sourceAccount && transaction.destinationAccount)
      return `${transaction.sourceAccount.name} → ${transaction.destinationAccount.name}`;
    if (transaction.sourcePortfolio && transaction.destinationPortfolio)
      return `${transaction.sourcePortfolio.name} → ${transaction.destinationPortfolio.name}`;
    return [transaction.portfolioName, transaction.accountName].filter(Boolean).join(' · ') || '—';
  }

  rangeStart(result: TransactionPage): number {
    return result.totalElements === 0 ? 0 : result.page * result.size + 1;
  }

  rangeEnd(result: TransactionPage): number {
    return Math.min((result.page + 1) * result.size, result.totalElements);
  }

  loadOptions(force = false): void {
    const income = !!this.filters.incomeOnly;
    if (!force && this.optionsScope === income) return;
    this.optionsScope = income;
    this.optionsRequest?.unsubscribe();
    this.optionsError.set('');
    const request = this.databaseMode && income ? this.api.getAnalysisOptions(this.workspaceId) : forkJoin({
      accounts: this.databaseMode ? this.api.getDatabaseAccounts(this.workspaceId) : this.api.getAccounts(this.documentId),
      portfolios: this.databaseMode ? this.api.getDatabasePortfolios(this.workspaceId) : this.api.getPortfolios(this.documentId),
      securities: this.databaseMode ? this.api.getDatabaseSecurities(this.workspaceId) : this.api.getSecurities(this.documentId),
    });
    this.optionsRequest = request.subscribe({
      next: options => { this.accounts.set(options.accounts); this.portfolios.set(options.portfolios); this.securities.set(options.securities); },
      error: () => { this.optionsScope = undefined; this.optionsError.set('Filter options could not be loaded.'); },
    });
  }

  private requestKey(filters: TransactionFilters, page: number): string {
    return JSON.stringify(['from', 'to', 'type', 'securityId', 'accountId', 'portfolioId', 'incomeOnly', 'size', 'sort', 'direction']
      .map(key => filters[key as keyof TransactionFilters] ?? null).concat(page));
  }

  private loadTransactions(page: number, clearMessages = true, updateUrl = true, filters = this.filters, keepTable = false): void {
    this.filters = { ...filters };
    this.appliedFilters = { ...filters };
    this.transactionsRequest?.unsubscribe();
    this.appliedKey = this.requestKey(this.filters, page);
    this.appliedQuery = Object.fromEntries(Object.entries({ ...this.filters, page })
      .filter(([, value]) => value !== undefined && value !== '' && value !== false));
    if (updateUrl) void this.router.navigate([], { relativeTo: this.route, queryParams: this.appliedQuery });
    this.sorting.set(keepTable);
    if (!keepTable) this.state.set('loading');
    this.selectedIds.set(new Set());
    if (clearMessages) {
      this.deleteError.set('');
      this.deleteMessage.set('');
    }
    const request = this.databaseMode
      ? this.api.getDatabaseTransactions(this.workspaceId, { ...this.filters, page })
      : this.api.getTransactions(this.documentId, { ...this.filters, page });
    this.transactionsRequest = request.subscribe({
      next: (result) => {
        this.result.set(result);
        this.sorting.set(false);
        this.state.set('loaded');
      },
      error: (error: unknown) => this.handleError(error),
    });
  }

  private handleError(error: unknown): void {
    this.sorting.set(false);
    if (error instanceof HttpErrorResponse && error.status === 0) {
      this.errorTitle.set('Backend unavailable');
      this.errorMessage.set('The vibefolium backend could not be reached.');
    } else if (error instanceof HttpErrorResponse && error.status === 404) {
      this.errorTitle.set('Filter or document not found');
      this.errorMessage.set(typeof error.error?.message === 'string' ? error.error.message
        : 'The selected document or filter value is not available.');
    } else {
      this.errorTitle.set('Could not load transactions');
      this.errorMessage.set(error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
        ? error.error.message : 'The transaction API request failed.');
    }
    this.state.set('error');
  }
}
