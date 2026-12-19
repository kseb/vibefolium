import { numberFormatter, dateFormatter } from './intl-formatters';
import { UiErrorComponent } from './ui-error.component';
import { UiCodePipe } from './ui-code.pipe';
import { DialogModule } from 'primeng/dialog';
import { UI_PRIMITIVES } from './ui-primitives';
import { I18nService } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { ActivatedRoute, Router, RouterLink, UrlTree } from '@angular/router';
import { forkJoin, Subscription } from 'rxjs';
import { workspaceReturnUrl } from './workspace-navigation';
import { SecurityMergeComponent } from './security-merge.component';
import { TransactionSharesCorrectComponent } from './transaction-shares-correct.component';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { PerformanceChartComponent } from './performance-chart.component';

import {
  MoneyValue,
  PriceValue,
  SecurityDetail,
  SecurityMetadata,
  QuoteRefreshSettings,
  SecurityPeriod,
  SecurityTransaction,
} from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';

type DetailState = 'loading' | 'loaded' | 'error';
type TransactionFilter = 'all' | 'trades' | 'dividends';

@Component({
  selector: 'app-security-detail',
  imports: [UiErrorComponent, UiCodePipe, DialogModule, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, RouterLink, PerformanceChartComponent, FormsModule, SecurityMergeComponent, TransactionSharesCorrectComponent],
  templateUrl: './security-detail.component.html',
  styleUrl: './security-detail.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SecurityDetailComponent {
  readonly i18n = inject(I18nService);
  private readonly api = inject(PortfolioApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  private request?: Subscription;
  private deferDetailLoad = false;
  workspaceId = '';
  securityId = '';
  get overviewLink(): UrlTree {
    return this.router.parseUrl(workspaceReturnUrl(this.workspaceId, this.route.snapshot?.queryParamMap?.get('returnTo'), `/workspaces/${this.workspaceId}/overview`));
  }
  readonly breadcrumbLabel = computed(() => this.detail()?.name ?? this.i18n.text('Security details'));
  readonly periodOptions: SecurityPeriod[] = ['1M', '3M', '6M', 'YTD', '1Y', '3Y', 'MAX'];
  readonly selectedPeriod = signal<SecurityPeriod>('1Y');

  readonly merging = signal(false);
  readonly duplicateSecurityId = signal('');
  mergeOtherId = '';

  startMerge(otherId = ''): void {
    this.cancelEdit();
    this.mergeOtherId = otherId;
    this.merging.set(true);
  }

  mergeCompleted(): void {
    this.merging.set(false);
    this.savedMessage.set('Securities merged. The combined history is now attached to this security.');
    this.load();
  }

  readonly correcting = signal<SecurityTransaction | null>(null);

  canCorrect(transaction: SecurityTransaction): boolean {
    return transaction.type === 'BUY' || transaction.type === 'SELL'
      || transaction.type === 'DELIVERY_INBOUND' || transaction.type === 'DELIVERY_OUTBOUND';
  }

  startCorrection(transaction: SecurityTransaction): void {
    this.cancelEdit();
    this.correcting.set(transaction);
  }

  cancelCorrection(): void {
    this.correcting.set(null);
  }

  correctionCompleted(): void {
    this.correcting.set(null);
    this.savedMessage.set('Quantity corrected. The transaction identity, date, amount and source remain unchanged.');
    this.load();
  }

  readonly editing = signal(false);
  readonly saving = signal(false);
  readonly editorLoading = signal(false);
  readonly editorReady = signal(false);
  readonly editError = signal('');
  readonly savedMessage = signal('');
  draft: SecurityMetadata & QuoteRefreshSettings = { name: '', isin: '', tickerSymbol: '', wkn: '' };
  private editVersion = 0;
  private editRequest?: Subscription;
  private originalMetadata?: SecurityMetadata;

  identifiersChanged(): boolean {
    const detail = this.originalMetadata;
    return !!detail && ((this.draft.isin ?? '').replace(/\s+/g, '').toUpperCase() !== (detail.isin ?? '')
      || (this.draft.tickerSymbol ?? '').trim() !== (detail.tickerSymbol ?? ''));
  }

  editSecurity(): void {
    this.editing.set(true);
    this.editorLoading.set(true);
    this.editError.set('');
    this.savedMessage.set('');
    this.editorReady.set(false);
    this.originalMetadata = undefined;
    this.duplicateSecurityId.set('');
    this.editRequest = this.api.getSecurityMetadata(this.workspaceId, this.securityId)
      .pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: detail => {
        this.editVersion = detail.dataVersion;
        this.originalMetadata = detail;
        this.editorReady.set(true);
        this.detail.update(current => current ? { ...current, ...detail } : current);
        this.draft = { name: detail.name, isin: detail.isin ?? '',
          tickerSymbol: detail.tickerSymbol ?? '', wkn: detail.wkn ?? '',
          quoteRefreshPaused: detail.quoteRefreshPaused,
          quotePauseReason: detail.quotePauseReason,
          quotePauseReviewOn: detail.quotePauseReviewOn };
        this.editorLoading.set(false);
      },
      error: error => { this.editorLoading.set(false); this.editError.set(this.metadataError(error)); },
    });
  }

  cancelEdit(): void {
    if (this.saving() || !this.editing()) return;
    this.editRequest?.unsubscribe();
    this.editing.set(false);
    this.editError.set('');
    if (this.deferDetailLoad) this.load();
  }

  saveSecurity(): void {
    if (this.saving() || !this.editorReady()) return;
    if (!this.draft.name.trim()) {
      this.editError.set('Name must not be empty');
      return;
    }
    const changedIdentifiers = this.identifiersChanged();
    this.saving.set(true);
    this.duplicateSecurityId.set('');
    this.editError.set('');
    this.editRequest = this.api.updateSecurityMetadata(this.workspaceId, this.securityId, this.editVersion,
      this.draft).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: metadata => {
        this.detail.update(detail => detail ? { ...detail, ...metadata } : detail);
        this.saving.set(false);
        this.editing.set(false);
        this.savedMessage.set(changedIdentifiers
          ? 'Security saved. Historical transactions and prices remain attached. Automatic classification and market-data resolution may refresh using the new identifiers.'
          : 'Security saved.');
        if (this.deferDetailLoad) this.load();
      },
      error: error => {
        this.saving.set(false);
        this.editError.set(this.metadataError(error));
        if (error instanceof HttpErrorResponse && error.error?.code === 'DUPLICATE_SECURITY_ISIN'
          && typeof error.error?.details?.securityId === 'string') this.duplicateSecurityId.set(error.error.details.securityId);
      },
    });
  }

  private metadataError(error: unknown): string {
    if (error instanceof HttpErrorResponse && error.error?.code === 'WORKSPACE_REVISION_CONFLICT')
      return 'The workspace changed. Cancel and reopen Edit security to load current values, then try again.';
    return error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
      ? error.error.message : 'Could not edit security. Please try again.';
  }

  get locale(): string { return this.i18n.locale(); }
  readonly state = signal<DetailState>('loading');
  readonly detail = signal<SecurityDetail | null>(null);
  readonly transactions = signal<SecurityTransaction[]>([]);
  readonly selectedFilter = signal<TransactionFilter>('all');
  readonly errorTitle = signal('');
  readonly errorMessage = signal('');
  readonly filteredTransactions = computed(() => {
    const filter = this.selectedFilter();
    return this.transactions().filter((transaction) => {
      if (filter === 'trades') return transaction.type === 'BUY' || transaction.type === 'SELL';
      if (filter === 'dividends') return transaction.type === 'DIVIDEND';
      return true;
    });
  });

  constructor() {
    this.route.paramMap.pipe(takeUntilDestroyed()).subscribe(params => {
      this.editRequest?.unsubscribe();
      this.editing.set(false);
      this.merging.set(false);
      this.saving.set(false);
      this.savedMessage.set('');
      this.workspaceId = params.get('workspaceId') ?? '';
      this.securityId = params.get('securityId') ?? '';
      this.selectedPeriod.set('1Y');
      if (this.route.snapshot.queryParamMap?.get('edit') === 'true') {
        this.request?.unsubscribe();
        this.detail.set(null);
        this.state.set('loading');
        this.deferDetailLoad = true;
        this.editSecurity();
      } else {
        this.load();
      }
    });
    this.destroyRef.onDestroy(() => this.request?.unsubscribe());
  }

  selectPeriod(period: SecurityPeriod): void {
    this.selectedPeriod.set(period);
    this.load();
  }

  load(): void {
    this.deferDetailLoad = false;
    this.request?.unsubscribe();
    this.detail.set(null);
    this.transactions.set([]);
    this.state.set('loading');
    this.errorTitle.set('');
    this.errorMessage.set('');

    this.request = forkJoin({
      detail: this.api.getSecurity(this.workspaceId, this.securityId, this.selectedPeriod()),
      transactions: this.api.getSecurityTransactions(this.workspaceId, this.securityId),
    }).subscribe({
      next: ({ detail, transactions }) => {
        this.detail.set(detail);
        this.transactions.set(transactions);
        this.state.set('loaded');
      },
      error: (error: unknown) => this.handleError(error),
    });
  }

  selectFilter(filter: TransactionFilter): void {
    this.selectedFilter.set(filter);
  }

  formatMoney(value: MoneyValue | null): string {
    if (value === null) return 'Unavailable';
    return numberFormatter(this.locale, {
      style: 'currency',
      currency: value.currency,
    }).format(value.amount);
  }

  formatPrice(value: PriceValue | null): string {
    if (value === null) return 'Unavailable';
    return numberFormatter(this.locale, {
      style: 'currency',
      currency: value.currency,
      maximumFractionDigits: 8,
    }).format(value.amount);
  }

  formatShares(value: number | null): string {
    if (value === null) return '—';
    return numberFormatter(this.locale, { maximumFractionDigits: 8 }).format(value);
  }

  formatPercent(value: number | null): string {
    if (value === null) return 'Unavailable';
    return numberFormatter(this.locale, {
      style: 'percent',
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    }).format(value);
  }

  formatDate(value: string | null): string {
    if (value === null) return 'Unavailable';
    const date = value.length === 10 ? `${value}T00:00:00` : value;
    return dateFormatter(this.locale, {
      dateStyle: 'medium',
      ...(value.length > 10 ? { timeStyle: 'short' as const } : {}),
    }).format(new Date(date));
  }

  owner(transaction: SecurityTransaction): string {
    const owners = [transaction.portfolioName, transaction.accountName].filter(Boolean);
    if (transaction.relatedPortfolioName !== null) {
      owners[0] = `${transaction.portfolioName ?? 'Portfolio'} → ${transaction.relatedPortfolioName}`;
    }
    return owners.join(' · ') || '—';
  }

  private handleError(error: unknown): void {
    if (error instanceof HttpErrorResponse && error.status === 404) {
      this.errorTitle.set('Security not found');
      this.errorMessage.set('This security does not exist in an accessible workspace.');
    } else if (error instanceof HttpErrorResponse && error.status === 0) {
      this.errorTitle.set('Backend unavailable');
      this.errorMessage.set('The vibefolium backend could not be reached.');
    } else {
      const status = error instanceof HttpErrorResponse ? `HTTP ${error.status}` : 'API error';
      const message =
        error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
          ? `: ${error.error.message}`
          : '';
      this.errorTitle.set('Could not load security');
      this.errorMessage.set(`${status}${message}`);
    }
    this.state.set('error');
  }
}
