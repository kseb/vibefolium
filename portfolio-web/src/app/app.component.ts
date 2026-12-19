import { numberFormatter, dateFormatter, collator } from './intl-formatters';
import { workspaceReturnUrl } from './workspace-navigation';
import { UiErrorComponent } from './ui-error.component';
import { UI_PRIMITIVES } from './ui-primitives';
import { I18nService } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, inject, OnDestroy, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, ParamMap, Router, RouterLink } from '@angular/router';
import { catchError, EMPTY, forkJoin, map, Observable, of, Subject, Subscription, switchMap } from 'rxjs';

import {
  AnnualReturn,
  BenchmarkBasis,
  BenchmarkSelection,
  MoneyValue,
  PortfolioDocument,
  PortfolioOverview,
  PortfolioPerformance,
  PortfolioPerformanceHistory,
  PriceValue,
  SecurityMarketDataStatus,
  SinceInceptionPerformance,
  VirtualBenchmarkStatus,
} from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';
import { AnalysisChartComponent } from './analysis-chart.component';
import { BenchmarkPickerComponent } from './benchmark-picker.component';
import { SecurityTableComponent } from './security-table.component';
import { PerformanceChartComponent } from './performance-chart.component';

type ViewState = 'loading' | 'loaded' | 'error';
type PerformanceState = 'loading' | 'loaded' | 'empty' | 'error';
type PersistenceState = 'idle' | 'saving' | 'reloading';
type PeriodKey = '1M' | '3M' | '6M' | 'YTD' | '1Y' | '3Y' | 'MAX';
type PerformanceSelection =
  | { kind: 'period'; period: PeriodKey }
  | { kind: 'range'; from: string; to: string };

interface PerformanceRequest {
  selection: PerformanceSelection;
  portfolioId: string | null;
}

interface PerformanceLoadResult extends PerformanceRequest {
  performance: PortfolioPerformance;
  history: PortfolioPerformance;
}

@Component({
  selector: 'app-overview',
  imports: [UiErrorComponent, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, PerformanceChartComponent,
    AnalysisChartComponent, BenchmarkPickerComponent, RouterLink, SecurityTableComponent],
  templateUrl: './app.component.html',
  styleUrl: './app.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class OverviewComponent implements OnDestroy {
  readonly i18n = inject(I18nService);
  private readonly api = inject(PortfolioApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  readonly documentId = this.route.snapshot.paramMap.get('documentId') ?? '';
  readonly workspaceId = this.route.snapshot.paramMap.get('workspaceId') ?? '';
  readonly isDatabase = this.workspaceId !== '';
  get locale(): string { return this.i18n.locale(); }

  readonly state = signal<ViewState>('loading');
  readonly overview = signal<PortfolioOverview | null>(null);
  readonly documents = signal<PortfolioDocument[]>([]);
  readonly currentDocument = signal<PortfolioDocument | null>(null);
  readonly errorTitle = signal('');
  readonly errorMessage = signal('');
  readonly performanceState = signal<PerformanceState>('loading');
  readonly performance = signal<PortfolioPerformance | null>(null);
  readonly performanceError = signal('');
  readonly annualReturns = signal<AnnualReturn[]>([]);
  readonly sinceInception = signal<SinceInceptionPerformance | null>(null);
  readonly selectedPeriod = signal<PeriodKey | null>('1Y');
  readonly selectedRange = signal<{ from: string; to: string } | null>(null);
  readonly rangeFrom = signal('');
  readonly rangeTo = signal('');
  readonly rangeError = signal(false);
  readonly selectedPortfolioId = signal<string | null>(null);
  readonly benchmarkSelection = signal<BenchmarkSelection | null>(null);
  readonly benchmarkBasis = signal<BenchmarkBasis>('PERIOD_START');
  readonly riskExpanded = signal(false);
  readonly qualityCount = signal<number | null>(null);
  readonly periodOptions: PeriodKey[] = ['1M', '3M', '6M', 'YTD', '1Y', '3Y', 'MAX'];
  readonly persistenceState = signal<PersistenceState>('idle');
  readonly persistenceMessage = signal('');
  readonly persistenceError = signal('');
  private get securityNameCollator(): Intl.Collator { return collator(this.locale, { sensitivity: 'base' }); }
  private readonly performanceRequests = new Subject<PerformanceRequest>();
  private readonly performanceRequestSubscription: Subscription;
  private readonly queryParamSubscription: Subscription;
  readonly historyState = signal<PerformanceState>('loading');
  readonly historyError = signal('');
  private annualRequest?: Subscription;
  private annualRequestKey: string | null = null;
  private annualResult: PortfolioPerformanceHistory | null = null;
  private annualGeneration = 0;
  private revisionRetries = 0;
  private performanceScopeKey: string | null = null;
  private activeSelection: PerformanceSelection = { kind: 'period', period: '1Y' };
  private activeSelectionKey = '';
  private rangeEdited = false;
  private historyPerformance: PortfolioPerformance | null = null;
  private historyScopeKey: string | null = null;
  private pendingQueryParams: ParamMap | null = null;
  private readonly destroyRef = inject(DestroyRef);
  private overviewRequest?: Subscription;
  private pollRequest?: Subscription;
  private destroyed = false;
  get returnUrl(): string { return workspaceReturnUrl(this.workspaceId, this.router.url, `/workspaces/${this.workspaceId}/overview`); }
  private chartRefreshPoll: ReturnType<typeof setTimeout> | null = null;
  private marketDataPoll: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    this.performanceRequestSubscription = this.performanceRequests.pipe(
      switchMap((request) => this.loadPerformance(request).pipe(
        catchError((error: unknown) => {
          this.performanceError.set(this.apiErrorMessage(error));
          this.performanceState.set('error');
          if (this.isDatabase) this.ensureHistory();
          return EMPTY;
        }),
      )),
    ).subscribe({
      next: (result) => {
        this.performance.set(result.performance);
        this.performanceScopeKey = result.portfolioId ?? '';
        this.performanceState.set(result.performance.hasData ? 'loaded' : 'empty');
        if (!this.rangeEdited && result.selection.kind === 'period' && result.selection.period === 'MAX') {
          this.rangeFrom.set(result.performance.from);
          this.rangeTo.set(result.performance.to);
        }
        if (this.isDatabase) {
          this.ensureHistory();
          this.reconcileVersions();
          if (this.historicalPricesRefreshing()) this.scheduleChartRefresh();
          else this.cancelChartRefresh();
        } else {
          this.annualReturns.set(result.history.annualReturns);
          this.sinceInception.set(result.history.sinceInception);
          this.historyPerformance = result.history;
          this.historyScopeKey = result.portfolioId ?? '';
        }
      },
    });
    this.queryParamSubscription = this.route.queryParamMap.subscribe((params) => {
      this.pendingQueryParams = params;
      if (this.overview() !== null) {
        this.applyQueryParams(params);
      }
    });
    this.load();
  }

  load(): void {
    this.overviewRequest?.unsubscribe();
    this.cancelMarketDataPoll();
    this.cancelChartRefresh();
    this.state.set('loading');
    this.overview.set(null);
    this.errorTitle.set('');
    this.errorMessage.set('');
    this.performanceState.set('loading');
    this.performance.set(null);
    this.annualReturns.set([]);
    this.sinceInception.set(null);
    this.performanceError.set('');
    this.activeSelectionKey = '';
    this.annualRequest?.unsubscribe();
    this.annualGeneration++;
    this.annualRequestKey = null;
    this.annualResult = null;
    this.historyState.set('loading');
    this.historyError.set('');
    this.performanceScopeKey = null;
    this.historyPerformance = null;
    this.historyScopeKey = null;

    if (this.isDatabase) {
      this.overviewRequest = this.api.getDatabaseOverview(this.workspaceId, false).subscribe({
        next: overview => {
          this.api.getDataQuality(this.workspaceId).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({ next: report => this.qualityCount.set(report.issueCount), error: () => this.qualityCount.set(null) });
          this.overview.set(overview);
          this.state.set('loaded');
          this.applyQueryParams(this.pendingQueryParams ?? this.route.snapshot.queryParamMap);
          this.scheduleMarketDataPoll(overview);
        },
        error: (error: unknown) => this.handleError(error),
      });
    } else {
      this.overviewRequest = forkJoin({
        documents: this.api.getDocuments(),
        document: this.api.getDocument(this.documentId),
        overview: this.api.getOverview(this.documentId),
      }).subscribe({
        next: ({ documents, document, overview }) => {
          this.documents.set(documents);
          this.currentDocument.set(document);
          this.overview.set(overview);
          this.state.set('loaded');
          this.applyQueryParams(this.pendingQueryParams ?? this.route.snapshot.queryParamMap);
        },
        error: (error: unknown) => this.handleError(error),
      });
    }
  }

  ngOnDestroy(): void {
    this.destroyed = true;
    this.overviewRequest?.unsubscribe();
    this.cancelMarketDataPoll();
    this.cancelChartRefresh();
    this.annualRequest?.unsubscribe();
    this.annualGeneration++;
    this.performanceRequestSubscription.unsubscribe();
    this.queryParamSubscription.unsubscribe();
  }

  formatMoney(value: MoneyValue | null): string {
    if (value === null) {
      return 'Unavailable';
    }

    return numberFormatter(this.locale, {
      style: 'currency',
      currency: value.currency,
      currencyDisplay: 'symbol',
    }).format(value.amount);
  }

  formatPrice(value: PriceValue | null): string {
    if (value === null) {
      return 'Unavailable';
    }

    return numberFormatter(this.locale, {
      style: 'currency',
      currency: value.currency,
      maximumFractionDigits: 8,
    }).format(value.amount);
  }

  formatShares(value: number): string {
    return numberFormatter(this.locale, { maximumFractionDigits: 8 }).format(value);
  }

  formatPercent(value: number | null): string {
    if (value === null) {
      return 'Unavailable';
    }

    return numberFormatter(this.locale, {
      style: 'percent',
      maximumFractionDigits: 2,
      minimumFractionDigits: 2,
    }).format(value);
  }

  marketDataLabel(status: NonNullable<PortfolioOverview['marketData']>['status']): string {
    switch (status) {
      case 'FRESH': return 'Prices current';
      case 'STALE_REFRESHING': return 'Prices updating';
      case 'STALE_PROVIDER_UNAVAILABLE': return 'Last known prices';
      case 'MISSING': return 'Some prices missing';
    }
  }

  securityName(security: SecurityMarketDataStatus): string {
    return security.securityName
      ?? this.overview()?.holdings.find(holding => holding.securityId === security.securityId)?.name
      ?? security.securityId;
  }

  sortedPriceStatuses(securities: SecurityMarketDataStatus[]): SecurityMarketDataStatus[] {
    return securities
      .filter((security) => security.status !== 'FRESH')
      .sort((left, right) =>
        this.securityNameCollator.compare(this.securityName(left), this.securityName(right)),
      );
  }

  selectPeriod(period: PeriodKey): void {
    this.updateSelection({ kind: 'period', period }, this.selectedPortfolioId());
  }

  editRange(field: 'from' | 'to', event: Event): void {
    const date = (event.target as HTMLInputElement).value;
    (field === 'from' ? this.rangeFrom : this.rangeTo).set(date);
    this.rangeEdited = true;
    this.rangeError.set(false);
  }

  submitRange(event: Event): void {
    event.preventDefault();
    this.selectRange(this.rangeFrom(), this.rangeTo());
  }

  selectRange(from: string, to: string): void {
    const overview = this.overview();
    if (!overview || !this.isValidRange(from, to, overview.valuationDate)) {
      this.rangeError.set(true);
      return;
    }
    this.setRangeFields(from, to);
    this.updateSelection({ kind: 'range', from, to }, this.selectedPortfolioId());
  }

  selectPortfolio(portfolioId: string | null): void {
    this.updateSelection(this.activeSelection, portfolioId);
  }

  selectAnnualReturn(annual: AnnualReturn): void {
    this.updateSelection({ kind: 'range', from: annual.referenceDate, to: annual.to },
      this.selectedPortfolioId());
  }

  handleAnnualKeydown(event: KeyboardEvent, annual: AnnualReturn): void {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      this.selectAnnualReturn(annual);
    }
  }

  stopSelectionEvent(event: Event): void {
    event.stopPropagation();
  }

  isAnnualSelected(annual: AnnualReturn): boolean {
    const range = this.selectedRange();
    return range?.from === annual.referenceDate && range.to === annual.to;
  }

  performanceContextLabel(): string {
    const overview = this.overview();
    const selectedPortfolio = overview?.portfolios.find((portfolio) => portfolio.id === this.selectedPortfolioId());
    const scope = selectedPortfolio?.name ?? this.i18n.text('Entire portfolio');
    const period = this.selectedPeriod();
    if (period !== null) {
      return `${scope} · ${this.i18n.text(period)}`;
    }

    const annual = this.annualReturns().find((item) => this.isAnnualSelected(item));
    return `${scope} · ${annual ? `${annual.year}${annual.ytd ? this.i18n.text(' YTD') : ''}` : this.i18n.text('Custom range')}`;
  }

  virtualBenchmarkIssue(status: VirtualBenchmarkStatus): string {
    switch (status) {
      case 'NO_CASH_FLOWS': return 'No external cash flows are available by the end of this period.';
      case 'MISSING_QUOTES': return 'No benchmark price is available on or before the required date.';
      case 'MISSING_FX': return 'A required exchange rate is unavailable.';
      case 'INSUFFICIENT_VALUE': return 'A withdrawal exceeds the value of the virtual portfolio.';
      case 'NEGATIVE_START_VALUE': return 'The actual portfolio value is negative at the start of this period.';
      case 'AVAILABLE': return '';
    }
  }

  selectBenchmark(selection: BenchmarkSelection | null): void {
    this.benchmarkSelection.set(selection);
    this.updateSelection(this.activeSelection, this.selectedPortfolioId());
  }

  selectBenchmarkBasis(basis: BenchmarkBasis): void {
    this.benchmarkBasis.set(basis);
    this.updateSelection(this.activeSelection, this.selectedPortfolioId());
  }
  retryPerformance(): void {
    this.applySelection(this.activeSelection, this.selectedPortfolioId(), true);
  }

  switchDocument(event: Event): void {
    const id = (event.target as HTMLSelectElement).value;
    if (id && id !== this.documentId) {
      void this.router.navigate(['/documents', id, 'overview']);
    }
  }

  saveDocument(): void {
    if (this.persistenceState() !== 'idle' || !this.currentDocument()?.dirty) return;

    this.persistenceState.set('saving');
    this.persistenceMessage.set('');
    this.persistenceError.set('');
    this.api.saveDocument(this.documentId).subscribe({
      next: (result) => {
        this.persistenceState.set('idle');
        this.persistenceMessage.set(
          result.saved
            ? `Saved. Backup created as ${result.backupFileName ?? 'a .bak file'}.`
            : 'No unsaved changes were present.',
        );
        this.refreshDocumentMetadata();
      },
      error: (error: unknown) => {
        this.persistenceState.set('idle');
        this.persistenceError.set(this.persistenceErrorMessage(error));
        this.refreshDocumentMetadata();
      },
    });
  }

  reloadDocument(): void {
    const dirty = this.currentDocument()?.dirty === true;
    if (this.persistenceState() !== 'idle') return;
    if (
      dirty &&
      !globalThis.confirm(this.i18n.text('Discard the unsaved quote updates and reload this document from disk?'))
    ) {
      return;
    }

    this.persistenceState.set('reloading');
    this.persistenceMessage.set('');
    this.persistenceError.set('');
    this.api.reloadDocument(this.documentId, dirty).subscribe({
      next: (document) => {
        this.currentDocument.set(document);
        this.persistenceState.set('idle');
        this.persistenceMessage.set(dirty ? 'Unsaved changes discarded and document reloaded.' : 'Document reloaded.');
        this.load();
      },
      error: (error: unknown) => {
        this.persistenceState.set('idle');
        this.persistenceError.set(this.persistenceErrorMessage(error));
      },
    });
  }

  formatDate(value: string | null): string {
    if (value === null) {
      return 'Unavailable';
    }

    const [year, month, day] = value.split('-').map(Number);
    return dateFormatter(this.locale, { dateStyle: 'medium' }).format(
      new Date(year, month - 1, day),
    );
  }

  private handleError(error: unknown): void {
    if (error instanceof HttpErrorResponse && error.status === 0) {
      this.showError(
        'Backend unavailable',
        'The vibefolium backend could not be reached. Make sure it is running on port 8080.',
      );
      return;
    }

    if (error instanceof HttpErrorResponse && error.status === 404) {
      this.showError('Document not found', 'The requested Portfolio Performance document is not available.');
      return;
    }

    if (error instanceof HttpErrorResponse && error.status === 423) {
      this.showError('Password required', 'This Portfolio Performance document is encrypted.');
      return;
    }

    if (error instanceof HttpErrorResponse && error.status === 422) {
      this.showError('Document load error', 'The selected Portfolio Performance document could not be loaded.');
      return;
    }

    const status = error instanceof HttpErrorResponse ? ` (HTTP ${error.status})` : '';
    const apiMessage =
      error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
        ? ` ${error.error.message}`
        : '';
    this.showError('Could not load the portfolio', `The API request failed${status}.${apiMessage}`.trim());
  }

  private scheduleMarketDataPoll(overview: PortfolioOverview): void {
    this.cancelMarketDataPoll();
    if (this.destroyed || !this.isDatabase || overview.marketData?.status !== 'STALE_REFRESHING') return;

    this.marketDataPoll = setTimeout(() => {
      this.pollRequest = this.api.getDatabaseOverview(this.workspaceId, false).subscribe({
        next: (updated) => {
          this.overview.set(updated);
          if (updated.marketData?.status === 'STALE_REFRESHING') {
            this.scheduleMarketDataPoll(updated);
          } else {
            this.applySelection(this.activeSelection, this.selectedPortfolioId(), true);
          }
        },
        error: () => {
          // Keep the last usable overview visible. A normal reload still shows
          // the full backend error state if the backend remains unavailable.
          this.marketDataPoll = null;
        },
      });
    }, 2000);
  }

  private cancelMarketDataPoll(): void {
    this.pollRequest?.unsubscribe();
    if (this.marketDataPoll !== null) {
      clearTimeout(this.marketDataPoll);
      this.marketDataPoll = null;
    }
  }

  historicalPricesRefreshing(): boolean {
    return !!(this.performance()?.marketDataRefreshing || this.annualResult?.marketDataRefreshing);
  }

  private scheduleChartRefresh(): void {
    if (this.destroyed || this.chartRefreshPoll !== null) return;
    this.chartRefreshPoll = setTimeout(() => {
      this.chartRefreshPoll = null;
      if (this.destroyed) return;
      if (this.performance()?.benchmark?.marketData?.status !== 'REFRESHING' || this.annualResult?.marketDataRefreshing)
        this.ensureHistory(true, true);
      this.performanceRequests.next({ selection: this.activeSelection, portfolioId: this.selectedPortfolioId() });
    }, 1000);
  }

  private cancelChartRefresh(): void {
    if (this.chartRefreshPoll !== null) clearTimeout(this.chartRefreshPoll);
    this.chartRefreshPoll = null;
  }

  retryHistory(): void { this.revisionRetries = 0; this.ensureHistory(true); }

  private ensureHistory(force = false, preserveDisplay = false): void {
    const overview = this.overview();
    if (!this.isDatabase || overview === null) return;
    const portfolioId = this.selectedPortfolioId();
    const key = JSON.stringify([portfolioId, overview.valuationDate]);
    if (!force && this.annualRequestKey === key) return;
    this.annualRequest?.unsubscribe();
    const generation = ++this.annualGeneration;
    if (this.annualRequestKey !== key) {
      this.annualResult = null;
      this.annualReturns.set([]);
      this.sinceInception.set(null);
    }
    this.annualRequestKey = key;
    if (!preserveDisplay) this.historyState.set('loading');
    this.historyError.set('');
    this.annualRequest = this.api.getDatabasePerformanceHistory(this.workspaceId, overview.valuationDate,
      portfolioId ?? undefined).subscribe({
      next: result => {
        if (generation !== this.annualGeneration) return;
        this.annualResult = result;
        this.reconcileVersions();
        if (this.historicalPricesRefreshing()) this.scheduleChartRefresh();
        else this.cancelChartRefresh();
      },
      error: (error: unknown) => {
        if (generation !== this.annualGeneration) return;
        this.historyError.set(this.apiErrorMessage(error));
        this.historyState.set('error');
      },
    });
  }

  private reconcileVersions(): void {
    const history = this.annualResult;
    if (history === null) return;
    const performance = this.performanceScopeKey === (this.selectedPortfolioId() ?? '') ? this.performance() : null;
    if (performance?.dataVersion != null && history.dataVersion !== performance.dataVersion) {
      this.annualReturns.set([]);
      this.sinceInception.set(null);
      if (++this.revisionRetries > 3) {
        this.historyError.set('Portfolio data changed during calculation. Please try again.');
        this.historyState.set('error');
        return;
      }
      this.historyState.set('loading');
      if (history.dataVersion > performance.dataVersion) {
        this.performanceState.set('loading');
        this.performanceRequests.next({ selection: this.activeSelection, portfolioId: this.selectedPortfolioId() });
      } else {
        this.ensureHistory(true);
      }
      return;
    }
    this.revisionRetries = 0;
    this.annualReturns.set(history.annualReturns);
    this.sinceInception.set(history.sinceInception);
    this.historyState.set(history.annualReturns.length ? 'loaded' : 'empty');
  }

  private loadDatabasePerformance(request: PerformanceRequest, end: string): Observable<PerformanceLoadResult> {
    const result = (performance: PortfolioPerformance): PerformanceLoadResult => ({ ...request, performance, history: performance });
    if (request.selection.kind === 'range') {
      return this.performanceRequest(request.selection.from, request.selection.to, request.portfolioId).pipe(map(result));
    }
    if (request.selection.period === 'MAX') {
      const known = this.performanceScopeKey === (request.portfolioId ?? '') ? this.performance()?.availableFrom : null;
      if (known && known < end) return this.performanceRequest(known, end, request.portfolioId).pipe(map(result));
      return this.performanceRequest(this.periodStart('1Y', end), end, request.portfolioId).pipe(
        switchMap(context => context.availableFrom && context.availableFrom < end
          ? this.performanceRequest(context.availableFrom, end, request.portfolioId).pipe(map(result)) : of(result(context))),
      );
    }
    return this.performanceRequest(this.periodStart(request.selection.period, end), end, request.portfolioId).pipe(map(result));
  }

  private loadPerformance(request: PerformanceRequest): Observable<PerformanceLoadResult> {
    const overview = this.overview();
    if (overview === null) {
      return of({ ...request, performance: this.emptyPerformance(), history: this.emptyPerformance() });
    }

    const end = overview.valuationDate;
    if (this.isDatabase) return this.loadDatabasePerformance(request, end);
    const contextFrom = this.periodStart('1Y', end);
    const contextRequest = () => this.performanceRequest(contextFrom, end, request.portfolioId);

    if (request.selection.kind === 'range') {
      const selected = this.performanceRequest(request.selection.from, request.selection.to, request.portfolioId);
      if (request.selection.to === end) {
        return selected.pipe(map((performance) => ({ ...request, performance, history: performance })));
      }
      const cachedHistory = this.historyScopeKey === (request.portfolioId ?? '') ? this.historyPerformance : null;
      if (cachedHistory !== null) {
        return selected.pipe(map((performance) => ({ ...request, performance, history: cachedHistory })));
      }
      return forkJoin({ performance: selected, history: contextRequest() }).pipe(
        map(({ performance, history }) => ({ ...request, performance, history })),
      );
    }

    if (request.selection.period === 'MAX') {
      return contextRequest().pipe(
        switchMap((history) => {
          if (history.availableFrom === null || history.availableFrom >= end) {
            return of({ ...request, performance: history, history });
          }
          return this.performanceRequest(history.availableFrom, end, request.portfolioId).pipe(
            map((performance) => ({ ...request, performance, history })),
          );
        }),
      );
    }

    const from = this.periodStart(request.selection.period, end);
    return this.performanceRequest(from, end, request.portfolioId).pipe(
      map((performance) => ({ ...request, performance, history: performance })),
    );
  }

  private performanceRequest(from: string, to: string, portfolioId: string | null): Observable<PortfolioPerformance> {
    if (!this.isDatabase) return this.api.getPerformance(this.documentId, from, to);
    const benchmark = this.benchmarkSelection();
    if (benchmark?.source === 'external') {
      return this.api.getDatabasePerformance(this.workspaceId, from, to, portfolioId ?? undefined, undefined, false,
        benchmark.symbol, this.benchmarkBasis());
    }
    if (benchmark?.source === 'workspace') {
      return this.api.getDatabasePerformance(this.workspaceId, from, to, portfolioId ?? undefined, benchmark.id, false,
        undefined, this.benchmarkBasis());
    }
    return this.api.getDatabasePerformance(this.workspaceId, from, to, portfolioId ?? undefined, undefined, false);
  }

  private applyQueryParams(params: ParamMap): void {
    const overview = this.overview();
    if (overview === null) return;

    const rawPortfolioId = params.get('portfolioId');
    const portfolioId = rawPortfolioId !== null && overview.portfolios.some((item) => item.id === rawPortfolioId)
      ? rawPortfolioId
      : null;
    const from = params.get('from');
    const to = params.get('to');
    const period = params.get('period');
    let selection: PerformanceSelection = { kind: 'period', period: '1Y' };
    let normalized = rawPortfolioId !== null && portfolioId === null;

    if (this.isDatabase) {
      const securityId = params.get('benchmarkSecurityId');
      const rawSymbol = params.get('benchmarkSymbol');
      const symbol = rawSymbol?.trim().toUpperCase();
      if (symbol && /^[A-Z0-9^][A-Z0-9.^=_-]{0,39}$/.test(symbol)) {
        this.benchmarkSelection.set({ source: 'external', symbol });
        normalized ||= rawSymbol !== symbol || securityId !== null;
      } else {
        this.benchmarkSelection.set(securityId ? { source: 'workspace', id: securityId } : null);
        normalized ||= rawSymbol !== null || securityId === '';
      }
      const basis = params.get('benchmarkBasis');
      this.benchmarkBasis.set(basis === 'SINCE_INCEPTION' && this.benchmarkSelection()
        ? 'SINCE_INCEPTION' : 'PERIOD_START');
      normalized ||= basis !== null && this.benchmarkBasis() !== 'SINCE_INCEPTION';
    }

    if (from !== null || to !== null) {
      if (from !== null && to !== null && this.isValidRange(from, to, overview.valuationDate)) {
        selection = { kind: 'range', from, to };
        normalized ||= period !== null;
      } else {
        normalized = true;
      }
    } else if (period !== null) {
      if (this.isPeriodKey(period)) {
        selection = { kind: 'period', period };
        normalized ||= period === '1Y';
      } else {
        normalized = true;
      }
    }

    this.applySelection(selection, portfolioId);
    if (normalized) {
      void this.navigateToSelection(selection, portfolioId, true);
    }
  }

  private updateSelection(selection: PerformanceSelection, portfolioId: string | null): void {
    this.applySelection(selection, portfolioId);
    void this.navigateToSelection(selection, portfolioId, false);
  }

  private applySelection(selection: PerformanceSelection, portfolioId: string | null, force = false): void {
    const periodKey = this.selectionKey(selection, portfolioId);
    const key = JSON.stringify([periodKey, this.benchmarkSelection(), this.benchmarkBasis()]);
    if (!force && key === this.activeSelectionKey) return;

    this.revisionRetries = 0;
    if (this.isDatabase && portfolioId !== this.selectedPortfolioId()) {
      this.annualRequest?.unsubscribe();
      this.annualGeneration++;
      this.annualRequestKey = null;
      this.annualResult = null;
      this.annualReturns.set([]);
      this.sinceInception.set(null);
      this.historyState.set('loading');
    }
    if (force) {
      this.historyPerformance = null;
      this.historyScopeKey = null;
    }

    this.cancelChartRefresh();
    const scopeChanged = portfolioId !== this.selectedPortfolioId();
    const selectionChanged = !this.activeSelectionKey
      || this.selectionKey(this.activeSelection, this.selectedPortfolioId()) !== periodKey;
    this.activeSelection = selection;
    this.activeSelectionKey = key;
    this.selectedPortfolioId.set(portfolioId);
    this.selectedPeriod.set(selection.kind === 'period' ? selection.period : null);
    this.selectedRange.set(selection.kind === 'range' ? { from: selection.from, to: selection.to } : null);
    const valuationDate = this.overview()?.valuationDate;
    if (selectionChanged && valuationDate) {
      if (selection.kind === 'range') {
        this.setRangeFields(selection.from, selection.to);
      } else if (selection.period === 'MAX') {
        this.setRangeFields(scopeChanged ? '' : this.performance()?.availableFrom ?? '', valuationDate);
      } else {
        this.setRangeFields(this.periodStart(selection.period, valuationDate), valuationDate);
      }
    }
    this.performanceState.set('loading');
    this.performanceError.set('');
    // Both chart requests depend only on the overview, not on each other's response.
    if (this.isDatabase) this.ensureHistory();
    this.performanceRequests.next({ selection, portfolioId });
  }

  private navigateToSelection(
    selection: PerformanceSelection,
    portfolioId: string | null,
    replaceUrl: boolean,
  ): Promise<boolean> {
    const queryParams: Record<string, string> = {};
    if (portfolioId !== null) queryParams['portfolioId'] = portfolioId;
    const benchmark = this.benchmarkSelection();
    if (benchmark?.source === 'workspace') queryParams['benchmarkSecurityId'] = benchmark.id;
    if (benchmark?.source === 'external') queryParams['benchmarkSymbol'] = benchmark.symbol;
    if (benchmark && this.benchmarkBasis() === 'SINCE_INCEPTION') queryParams['benchmarkBasis'] = 'SINCE_INCEPTION';
    if (selection.kind === 'range') {
      queryParams['from'] = selection.from;
      queryParams['to'] = selection.to;
    } else if (selection.period !== '1Y') {
      queryParams['period'] = selection.period;
    }
    return this.router.navigate([], { relativeTo: this.route, queryParams, replaceUrl });
  }

  private selectionKey(selection: PerformanceSelection, portfolioId: string | null): string {
    return selection.kind === 'period'
      ? `${portfolioId ?? ''}|period|${selection.period}`
      : `${portfolioId ?? ''}|range|${selection.from}|${selection.to}`;
  }

  private isValidRange(from: string, to: string, valuationDate: string): boolean {
    return this.isIsoDate(from) && this.isIsoDate(to) && from < to && to <= valuationDate;
  }

  private setRangeFields(from: string, to: string): void {
    this.rangeEdited = false;
    this.rangeError.set(false);
    this.rangeFrom.set(from);
    this.rangeTo.set(to);
  }

  private isIsoDate(value: string): boolean {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
    return this.isoDate(this.parseDate(value)) === value;
  }

  private isPeriodKey(value: string): value is PeriodKey {
    return this.periodOptions.includes(value as PeriodKey);
  }

  private periodStart(period: Exclude<PeriodKey, 'MAX'>, endDate: string): string {
    const end = this.parseDate(endDate);
    switch (period) {
      case '1M':
        this.subtractMonths(end, 1);
        break;
      case '3M':
        this.subtractMonths(end, 3);
        break;
      case '6M':
        this.subtractMonths(end, 6);
        break;
      case 'YTD':
        end.setMonth(0, 1);
        end.setDate(end.getDate() - 1);
        break;
      case '1Y':
        this.subtractYears(end, 1);
        break;
      case '3Y':
        this.subtractYears(end, 3);
        break;
    }
    return this.isoDate(end);
  }

  private emptyPerformance(): PortfolioPerformance {
    const currency = this.overview()?.baseCurrency ?? '';
    const date = this.overview()?.valuationDate ?? '';
    return {
      from: date, to: date, availableFrom: null, baseCurrency: currency, startValue: null, endValue: null,
      absoluteChange: null, ttwror: null, irr: null, hasData: false, timeSeries: [], warnings: [],
      annualReturns: [], sinceInception: null,
    };
  }

  private parseDate(value: string): Date {
    const [year, month, day] = value.split('-').map(Number);
    return new Date(year, month - 1, day);
  }

  private subtractMonths(value: Date, months: number): void {
    const day = value.getDate();
    value.setDate(1);
    value.setMonth(value.getMonth() - months);
    value.setDate(Math.min(day, new Date(value.getFullYear(), value.getMonth() + 1, 0).getDate()));
  }

  private subtractYears(value: Date, years: number): void {
    const month = value.getMonth();
    const day = value.getDate();
    value.setDate(1);
    value.setFullYear(value.getFullYear() - years, month);
    value.setDate(Math.min(day, new Date(value.getFullYear(), month + 1, 0).getDate()));
  }

  private isoDate(value: Date): string {
    const year = value.getFullYear();
    const month = String(value.getMonth() + 1).padStart(2, '0');
    const day = String(value.getDate()).padStart(2, '0');
    return `${year}-${month}-${day}`;
  }

  private apiErrorMessage(error: unknown): string {
    if (error instanceof HttpErrorResponse && error.status === 0) {
      return 'The performance API could not be reached.';
    }

    const status = error instanceof HttpErrorResponse ? `HTTP ${error.status}` : 'API error';
    const detail =
      error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
        ? `: ${error.error.message}`
        : '';
    return `${status}${detail}`;
  }

  private refreshDocumentMetadata(): void {
    this.api.getDocument(this.documentId).subscribe({
      next: (document) => this.currentDocument.set(document),
      error: (error: unknown) => this.persistenceError.set(this.persistenceErrorMessage(error)),
    });
  }

  private persistenceErrorMessage(error: unknown): string {
    if (error instanceof HttpErrorResponse && error.status === 409) {
      return 'Save conflict: the file changed on disk. Reload it before trying again.';
    }
    if (error instanceof HttpErrorResponse && error.status === 423) {
      return 'Encrypted documents cannot be saved by this backend.';
    }
    if (error instanceof HttpErrorResponse && typeof error.error?.message === 'string') {
      return error.error.message;
    }
    return this.apiErrorMessage(error);
  }

  private showError(title: string, message: string): void {
    this.errorTitle.set(title);
    this.errorMessage.set(message);
    this.state.set('error');
  }
}
