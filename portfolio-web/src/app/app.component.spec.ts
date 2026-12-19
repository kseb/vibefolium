import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter, Router } from '@angular/router';
import { BehaviorSubject, Observable, of, Subject, throwError } from 'rxjs';

import { OverviewComponent } from './app.component';
import { PortfolioDocument, PortfolioOverview, PortfolioPerformance, PortfolioPerformanceHistory } from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';
import { PerformanceChartRenderer } from './performance-chart.renderer';

describe('OverviewComponent', () => {
  async function configure(
    overview: Observable<PortfolioOverview>,
    performance: Observable<PortfolioPerformance> = of(performanceFixture()),
  ) {
    const otherDocument = { ...documentFixture(), id: 'document-2', name: 'Savings' };
    const api = {
      getDocuments: vi.fn(() => of([documentFixture(), otherDocument])),
      getDocument: vi.fn(() => of(documentFixture())),
      getOverview: vi.fn(() => overview),
      getPerformance: vi.fn(() => performance),
      saveDocument: vi.fn(() => of({
        documentId: 'document-1', fileName: 'retirement.xml', saved: true, backupCreated: true,
        backupFileName: 'retirement.xml.bak', savedAt: '2026-08-10T10:05:00Z', dirtyAfterSave: false, error: null,
      })),
      reloadDocument: vi.fn(() => of(documentFixture())),
    };
    const chartRenderer = { create: vi.fn(() => ({ destroy: vi.fn(), update: vi.fn() })) };

    await TestBed.configureTestingModule({
      imports: [OverviewComponent],
      providers: [
        provideRouter([]),
        { provide: PortfolioApiService, useValue: api },
        { provide: PerformanceChartRenderer, useValue: chartRenderer },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: {
              paramMap: convertToParamMap({ documentId: 'document-1' }),
              queryParamMap: convertToParamMap({}),
            },
            queryParamMap: of(convertToParamMap({})),
          },
        },
      ],
    }).compileComponents();

    return {
      fixture: TestBed.createComponent(OverviewComponent),
      api,
      chartRenderer,
      router: TestBed.inject(Router),
    };
  }

  async function configureDatabase(
    overview: PortfolioOverview = overviewFixture(),
    initialQueryParams: Record<string, string> = {},
    history: Observable<PortfolioPerformanceHistory> = of(historyFixture()),
    performance: Observable<PortfolioPerformance> = of(performanceFixture()),
  ) {
    const queryParamMap = new BehaviorSubject(convertToParamMap(initialQueryParams));
    const api = {
      getDataQuality: vi.fn(() => of({ issueCount: 0 })),
      getAnalysisOptions: vi.fn(() => of({ securities: [] })),
      getDatabaseOverview: vi.fn(() => of(overview)),
      getDatabaseSecurityTable: vi.fn(() => of({ rows: overview.holdings, page: 0, size: 25,
        totalElements: overview.holdings.length, totalPages: overview.holdings.length ? 1 : 0 })),
      getDatabasePerformance: vi.fn(() => performance),
      getDatabasePerformanceHistory: vi.fn(() => history),
    };
    const chartRenderer = { create: vi.fn(() => ({ destroy: vi.fn(), update: vi.fn() })) };
    await TestBed.configureTestingModule({
      imports: [OverviewComponent],
      providers: [provideRouter([]), { provide: PortfolioApiService, useValue: api },
        { provide: PerformanceChartRenderer, useValue: chartRenderer },
        { provide: ActivatedRoute, useValue: {
          snapshot: {
            paramMap: convertToParamMap({ workspaceId: 'workspace-1' }),
            queryParamMap: convertToParamMap(initialQueryParams),
          },
          queryParamMap,
        } }],
    }).compileComponents();
    return { fixture: TestBed.createComponent(OverviewComponent), api,
      queryParamMap, router: TestBed.inject(Router) };
  }

  it('starts annual history while the period response is still pending', async () => {
    const period = new Subject<PortfolioPerformance>();
    const { fixture, api } = await configureDatabase(undefined, {}, of(historyFixture()), period);
    fixture.detectChanges();
    expect(api.getDatabasePerformanceHistory).toHaveBeenCalledTimes(1);
    expect(api.getDatabasePerformance).toHaveBeenCalledTimes(1);
    expect(fixture.componentInstance.historyState()).toBe('loaded');
    expect(fixture.componentInstance.performanceState()).toBe('loading');
    period.next(performanceFixture()); period.complete();
    fixture.detectChanges();
    expect(fixture.componentInstance.performanceState()).toBe('loaded');
    fixture.destroy();
  });

  it('shows period results before delayed history and retains history across period and benchmark changes', async () => {
    const history = new Subject<PortfolioPerformanceHistory>();
    const { fixture, api, router } = await configureDatabase(undefined, {}, history);
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    fixture.detectChanges();
    expect(fixture.componentInstance.performanceState()).toBe('loaded');
    expect(fixture.componentInstance.historyState()).toBe('loading');
    expect(fixture.nativeElement.querySelector('canvas')).not.toBeNull();
    expect(fixture.nativeElement.querySelectorAll('.annual-return-row')).toHaveLength(0);
    history.next(historyFixture()); history.complete(); fixture.detectChanges();
    expect(fixture.componentInstance.historyState()).toBe('loaded');
    fixture.componentInstance.selectPeriod('3M'); fixture.detectChanges();
    fixture.componentInstance.selectBenchmark({ source: 'workspace', id: 'benchmark' });
    fixture.detectChanges();
    expect(api.getDatabasePerformanceHistory).toHaveBeenCalledTimes(1);
    expect(fixture.nativeElement.querySelectorAll('.annual-return-row')).toHaveLength(2);
    expect(api.getDatabasePerformance).toHaveBeenLastCalledWith(
      'workspace-1', '2026-05-10', '2026-08-10', undefined, 'benchmark', false, undefined, 'PERIOD_START',
    );
    const radios = fixture.nativeElement.querySelectorAll('.benchmark-basis input') as NodeListOf<HTMLInputElement>;
    expect(radios[0].checked).toBe(true);
    radios[1].click();
    fixture.detectChanges();
    expect(api.getDatabasePerformance).toHaveBeenLastCalledWith(
      'workspace-1', '2026-05-10', '2026-08-10', undefined, 'benchmark', false, undefined, 'SINCE_INCEPTION',
    );
    expect(navigate).toHaveBeenLastCalledWith([], expect.objectContaining({
      queryParams: { period: '3M', benchmarkSecurityId: 'benchmark', benchmarkBasis: 'SINCE_INCEPTION' },
    }));
    expect(api.getDatabasePerformanceHistory).toHaveBeenCalledTimes(1);
    fixture.destroy();
  });

  it('keeps period results usable when history fails and retries history independently', async () => {
    const { fixture, api } = await configureDatabase(undefined, {}, throwError(() => new Error('history failed')));
    fixture.detectChanges();
    expect(fixture.componentInstance.performanceState()).toBe('loaded');
    expect(fixture.componentInstance.historyState()).toBe('error');
    expect(fixture.nativeElement.querySelector('canvas')).not.toBeNull();
    api.getDatabasePerformanceHistory.mockReturnValue(of(historyFixture()));
    fixture.componentInstance.retryHistory(); fixture.detectChanges();
    expect(fixture.componentInstance.historyState()).toBe('loaded');
    expect(api.getDatabasePerformance).toHaveBeenCalledTimes(1);
    fixture.destroy();
  });

  it('discards a cancelled history response when the selected portfolio changes', async () => {
    const previous = new Subject<PortfolioPerformanceHistory>();
    const next = new Subject<PortfolioPerformanceHistory>();
    const { fixture, api } = await configureDatabase(undefined, {}, previous);
    api.getDatabasePerformanceHistory.mockReturnValue(next);
    fixture.componentInstance.selectPortfolio('portfolio-1');
    previous.next(historyFixture()); fixture.detectChanges();
    expect(fixture.componentInstance.annualReturns()).toEqual([]);
    next.next({ ...historyFixture(), annualReturns: [historyFixture().annualReturns[0]] }); fixture.detectChanges();
    expect(fixture.componentInstance.annualReturns()).toHaveLength(1);
    fixture.destroy();
  });

  it('refreshes the older part when period and history have different data revisions', async () => {
    const history = new Subject<PortfolioPerformanceHistory>();
    const { fixture, api } = await configureDatabase(undefined, {}, history);
    api.getDatabasePerformance.mockReturnValue(of({ ...performanceFixture(), dataVersion: 2 }));
    history.next({ ...historyFixture(), dataVersion: 2 }); fixture.detectChanges();
    expect(api.getDatabasePerformance).toHaveBeenCalledTimes(2);
    expect(fixture.componentInstance.performance()?.dataVersion).toBe(2);
    expect(fixture.componentInstance.historyState()).toBe('loaded');
    expect(fixture.componentInstance.annualReturns()).toHaveLength(2);
    fixture.destroy();
  });

  it('refreshes older history when a period response advances to a new revision', async () => {
    const { fixture, api } = await configureDatabase();
    const updatedHistory = new Subject<PortfolioPerformanceHistory>();
    api.getDatabasePerformance.mockReturnValue(of({ ...performanceFixture(), dataVersion: 2 }));
    api.getDatabasePerformanceHistory.mockReturnValue(updatedHistory);
    fixture.componentInstance.selectPeriod('3M'); fixture.detectChanges();
    expect(fixture.componentInstance.historyState()).toBe('loading');
    expect(fixture.componentInstance.annualReturns()).toEqual([]);
    updatedHistory.next({ ...historyFixture(), dataVersion: 2 }); fixture.detectChanges();
    expect(fixture.componentInstance.historyState()).toBe('loaded');
    expect(api.getDatabasePerformanceHistory).toHaveBeenCalledTimes(2);
    expect(api.getDatabasePerformance).toHaveBeenCalledTimes(2);
    fixture.destroy();
  });

  it('stops retrying if revisions cannot be reconciled and preserves the period result', async () => {
    const { fixture, api } = await configureDatabase(undefined, {}, of(historyFixture()), of({ ...performanceFixture(), dataVersion: 2 }));
    fixture.detectChanges();
    expect(fixture.componentInstance.historyState()).toBe('error');
    expect(fixture.componentInstance.performanceState()).toBe('loaded');
    expect(fixture.componentInstance.annualReturns()).toEqual([]);
    expect(api.getDatabasePerformanceHistory.mock.calls.length).toBeLessThanOrEqual(4);
    fixture.destroy();
  });

  it('shows annual history even if the selected period fails and retries only that period', async () => {
    const { fixture, api } = await configureDatabase(undefined, {}, of(historyFixture()), throwError(() => new Error('period failed')));
    fixture.detectChanges();
    expect(fixture.componentInstance.performanceState()).toBe('error');
    expect(fixture.componentInstance.historyState()).toBe('loaded');
    expect(fixture.nativeElement.querySelectorAll('.annual-return-row')).toHaveLength(2);
    api.getDatabasePerformance.mockReturnValue(of(performanceFixture()));
    fixture.componentInstance.retryPerformance(); fixture.detectChanges();
    expect(fixture.componentInstance.performanceState()).toBe('loaded');
    expect(api.getDatabasePerformanceHistory).toHaveBeenCalledTimes(1);
    fixture.destroy();
  });

  it('renders stored charts immediately and refreshes background history without hiding them', async () => {
    vi.useFakeTimers();
    const { fixture, api } = await configureDatabase(undefined, {},
      of({ ...historyFixture(), marketDataRefreshing: true }),
      of({ ...performanceFixture(), marketDataRefreshing: true }));
    fixture.detectChanges();
    expect(fixture.componentInstance.performanceState()).toBe('loaded');
    expect(fixture.componentInstance.historyState()).toBe('loaded');
    expect(fixture.componentInstance.historicalPricesRefreshing()).toBe(true);
    const updatedHistory = new Subject<PortfolioPerformanceHistory>();
    const updatedPeriod = new Subject<PortfolioPerformance>();
    api.getDatabasePerformanceHistory.mockReturnValue(updatedHistory);
    api.getDatabasePerformance.mockReturnValue(updatedPeriod);
    await vi.advanceTimersByTimeAsync(1000);
    fixture.detectChanges();
    expect(api.getDatabasePerformanceHistory).toHaveBeenCalledTimes(2);
    expect(api.getDatabasePerformance).toHaveBeenCalledTimes(2);
    expect(fixture.componentInstance.performanceState()).toBe('loaded');
    expect(fixture.componentInstance.historyState()).toBe('loaded');
    expect(fixture.nativeElement.querySelectorAll('.annual-return-row')).toHaveLength(2);
    updatedPeriod.next(performanceFixture()); updatedPeriod.complete();
    updatedHistory.next(historyFixture()); updatedHistory.complete();
    fixture.detectChanges();
    expect(fixture.componentInstance.historicalPricesRefreshing()).toBe(false);
    await vi.advanceTimersByTimeAsync(3000);
    expect(api.getDatabasePerformance).toHaveBeenCalledTimes(2);
    fixture.destroy();
    vi.useRealTimers();
  });

  it('cancels background chart polling when destroyed', async () => {
    vi.useFakeTimers();
    const { fixture, api } = await configureDatabase(undefined, {},
      of({ ...historyFixture(), marketDataRefreshing: true }));
    fixture.detectChanges();
    fixture.destroy();
    await vi.advanceTimersByTimeAsync(3000);
    expect(api.getDatabasePerformance).toHaveBeenCalledTimes(1);
    expect(api.getDatabasePerformanceHistory).toHaveBeenCalledTimes(1);
    vi.useRealTimers();
  });

  it('renders DATABASE overview and performance without XML write controls', async () => {
    const { fixture, api } = await configureDatabase();
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(content).toContain('Portfolio overview');
    expect(fixture.nativeElement.querySelector('.overview-actions')).toBeNull();
    expect(content).toContain('Total portfolio value');
    expect(content).toContain('TTWROR');
    expect(content).toContain('Annual returns');
    expect(content).toContain('2026 YTD');
    expect(content).toContain('Cash-flow detail');
    expect(content).toContain('Annualized TTWROR');
    expect(fixture.nativeElement.querySelector('app-quote-update')).toBeNull();
    expect(fixture.nativeElement.querySelector('.save-button')).toBeNull();
    expect(fixture.nativeElement.querySelector('.holdings-table a')?.getAttribute('href')).toBe(
      '/workspaces/workspace-1/securities/security-1?returnTo=%2Fworkspaces%2Fworkspace-1%2Foverview',
    );
    expect(api.getDatabaseOverview).toHaveBeenCalledWith('workspace-1', false);
    expect(api.getDatabasePerformance).toHaveBeenCalled();
  });

  it('aborts an active overview poll on destruction and never schedules another one', async () => {
    vi.useFakeTimers();
    try {
      const refreshing = { ...overviewFixture(), marketData: { status: 'STALE_REFRESHING', relevantSecurities: 1, freshSecurities: 0, refreshingSecurities: 1, missingSecurities: 0, securities: [] } } as PortfolioOverview;
      const { fixture, api } = await configureDatabase(refreshing);
      const pending = new Subject<PortfolioOverview>();
      api.getDatabaseOverview.mockReturnValue(pending);
      await vi.advanceTimersByTimeAsync(2000);
      expect(pending.observed).toBe(true);
      fixture.destroy();
      expect(pending.observed).toBe(false);
      pending.next(refreshing);
      await vi.advanceTimersByTimeAsync(10000);
      expect(api.getDatabaseOverview).toHaveBeenCalledTimes(2);
    } finally { vi.useRealTimers(); }
  });

  it('polls until a background price refresh is visible', async () => {
    vi.useFakeTimers();
    const refreshing: PortfolioOverview = {
      ...overviewFixture(),
      marketData: {
        status: 'STALE_REFRESHING', relevantSecurities: 1, freshSecurities: 0,
        refreshingSecurities: 1, missingSecurities: 0,
        securities: [{ securityId: 'security-1', status: 'STALE_REFRESHING', priceDate: '2026-08-08',
          observedAt: null, provider: 'YAHOO', message: null }],
      },
    };
    const current: PortfolioOverview = {
      ...overviewFixture(),
      marketData: {
        status: 'FRESH', relevantSecurities: 1, freshSecurities: 1,
        refreshingSecurities: 0, missingSecurities: 0,
        securities: [{ securityId: 'security-1', status: 'FRESH', priceDate: '2026-08-10',
          observedAt: '2026-08-10T12:00:00Z', provider: 'YAHOO', message: null }],
      },
    };
    const { fixture, api } = await configureDatabase(refreshing);
    api.getDatabaseOverview.mockReturnValue(of(current));
    fixture.detectChanges();

    await vi.advanceTimersByTimeAsync(2000);
    fixture.detectChanges();

    expect(api.getDatabaseOverview).toHaveBeenCalledTimes(2);
    expect(fixture.componentInstance.overview()?.marketData?.status).toBe('FRESH');
    expect(api.getDatabasePerformance).toHaveBeenCalledTimes(2);
    fixture.destroy();
    vi.useRealTimers();
  });

  it('sorts updating price statuses alphabetically by security name', async () => {
    const overview: PortfolioOverview = {
      ...overviewFixture(),
      holdings: [],
      marketData: {
        status: 'STALE_REFRESHING', relevantSecurities: 2, freshSecurities: 0,
        refreshingSecurities: 2, missingSecurities: 0,
        securities: [
          { securityId: 'security-z', securityName: 'Zurich Fund', status: 'STALE_REFRESHING', priceDate: null,
            observedAt: null, provider: null, message: null },
          { securityId: 'security-a', securityName: 'Alpha Fund', status: 'STALE_REFRESHING', priceDate: null,
            observedAt: null, provider: null, message: null },
        ],
      },
    };
    const { fixture } = await configureDatabase(overview);
    fixture.detectChanges();

    const names = Array.from(fixture.nativeElement.querySelectorAll('.market-data-details li strong'))
      .map((element) => (element as HTMLElement).textContent?.trim());
    expect(names).toEqual(['Alpha Fund', 'Zurich Fund']);
    expect(fixture.nativeElement.querySelector('.market-data-details a').getAttribute('href')).toBe(
      '/workspaces/workspace-1/securities/security-a?edit=true&returnTo=%2Fworkspaces%2Fworkspace-1%2Foverview',
    );
    fixture.destroy();
  });

  it('shows a loading state while the overview request is pending', async () => {
    const { fixture } = await configure(new Subject<PortfolioOverview>());
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('.state-panel h2')?.textContent).toContain(
      'Loading portfolio',
    );
  });

  it('renders the summary, account, portfolio, and holding returned by the API', async () => {
    const { fixture } = await configure(of(overviewFixture()));
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(content).toContain('Total portfolio value');
    expect(content).toContain('Brokerage cash');
    expect(content).toContain('Main portfolio');
    expect(content).toContain('Example Security');
    expect(content).toContain('EXM');
    expect(content).toContain('TTWROR');
    expect(content).toContain('12.34%');
    expect(fixture.nativeElement.querySelector('.holdings-table a')).toBeNull();
  });

  it('requests explicit dates when switching the reporting period', async () => {
    const { fixture, api } = await configure(of(overviewFixture()));
    fixture.detectChanges();

    const threeMonths = fixture.nativeElement.querySelectorAll('.period-controls button')[1] as HTMLButtonElement;
    threeMonths.click();
    fixture.detectChanges();

    expect(api.getPerformance).toHaveBeenLastCalledWith(
      'document-1',
      '2026-05-10',
      '2026-08-10',
    );
  });

  it('applies manually entered dates, keeps scope in the URL and restores a navigated date range', async () => {
    const { fixture, api, router, queryParamMap } = await configureDatabase(undefined, { portfolioId: 'portfolio-1' });
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    fixture.detectChanges();
    const form: HTMLFormElement = fixture.nativeElement.querySelector('.custom-period');
    const scope: HTMLSelectElement = fixture.nativeElement.querySelector('.performance-scope select');
    const [from, to] = Array.from(form.querySelectorAll<HTMLInputElement>('input'));
    const change = (input: HTMLInputElement, value: string) => {
      input.value = value;
      input.dispatchEvent(new Event('input', { bubbles: true }));
    };
    const submit = () => {
      form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
      fixture.detectChanges();
    };

    expect(scope.value).toBe('portfolio-1');
    expect(from.value).toBe('2025-08-10');
    expect(to.value).toBe('2026-08-10');
    const initialCalls = api.getDatabasePerformance.mock.calls.length;
    change(from, '2026-08-10');
    submit();
    expect(form.querySelector('[role=alert]')).not.toBeNull();
    change(from, '2020-06-01');
    change(to, '2026-08-11');
    submit();
    expect(api.getDatabasePerformance).toHaveBeenCalledTimes(initialCalls);

    change(to, '2024-06-30');
    submit();
    expect(form.querySelector('[role=alert]')).toBeNull();
    expect(api.getDatabasePerformance).toHaveBeenLastCalledWith(
      'workspace-1', '2020-06-01', '2024-06-30', 'portfolio-1', undefined, false,
    );
    expect(navigate).toHaveBeenLastCalledWith([], expect.objectContaining({
      queryParams: { portfolioId: 'portfolio-1', from: '2020-06-01', to: '2024-06-30' },
    }));

    queryParamMap.next(convertToParamMap({ from: '2021-02-01', to: '2023-10-30' }));
    fixture.detectChanges();
    expect(scope.value).toBe('');
    expect(from.value).toBe('2021-02-01');
    expect(to.value).toBe('2023-10-30');
  });

  it('shows the value of the selected virtual benchmark even when the actual portfolio is empty', async () => {
    const initial = performanceFixture();
    const money = (amount: number) => ({ amount, currency: 'EUR' });
    const { fixture } = await configureDatabase(undefined, {}, undefined, of({
      ...initial, hasData: false, timeSeries: [], benchmark: {
        securityId: 'world', name: 'World ETF', from: null, to: null, message: '', status: 'UNAVAILABLE',
        shortened: false, series: [], virtualPortfolio: {
          status: 'AVAILABLE', issueDate: null, lastQuoteDate: '2026-08-07',
          actualEndValue: money(0), virtualEndValue: money(225), difference: money(225),
          series: [{ date: initial.to, actualValue: money(0), virtualValue: money(225) }],
        },
      },
    }));
    fixture.detectChanges();
    const panel: HTMLElement = fixture.nativeElement.querySelector('.virtual-benchmark');
    expect(panel.textContent).toContain('Virtual benchmark portfolio · World ETF');
    expect(panel.textContent).toContain('Benchmark price date');
    expect(panel.textContent).toContain('€225.00');
    expect(panel.querySelector('[aria-label="Actual and virtual portfolio value over time"]')).not.toBeNull();
  });

  it('selects an annual row without losing the complete annual history', async () => {
    const { fixture, api, router } = await configureDatabase();
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    fixture.detectChanges();

    const row = fixture.nativeElement.querySelector('.annual-return-row') as HTMLTableRowElement;
    row.click();
    fixture.detectChanges();

    expect(api.getDatabasePerformance).toHaveBeenCalledWith(
      'workspace-1', '2024-12-31', '2025-12-31', undefined, undefined, false,
    );
    expect(fixture.componentInstance.selectedPeriod()).toBeNull();
    expect(row.classList.contains('active')).toBe(true);
    expect(fixture.nativeElement.querySelectorAll('.annual-return-row')).toHaveLength(2);
    expect(navigate).toHaveBeenLastCalledWith([], expect.objectContaining({
      queryParams: { from: '2024-12-31', to: '2025-12-31' },
    }));

    const secondRow = fixture.nativeElement.querySelectorAll('.annual-return-row')[1] as HTMLTableRowElement;
    secondRow.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    fixture.detectChanges();
    expect(fixture.componentInstance.selectedRange()).toEqual({ from: '2025-12-31', to: '2026-08-10' });

    const calls = api.getDatabasePerformance.mock.calls.length;
    (row.querySelector('details') as HTMLDetailsElement).click();
    expect(api.getDatabasePerformance).toHaveBeenCalledTimes(calls);
  });

  it('filters performance by portfolio while retaining the selected period', async () => {
    const { fixture, api } = await configureDatabase();
    fixture.detectChanges();
    fixture.componentInstance.selectPeriod('3M');
    fixture.detectChanges();

    const scope = fixture.nativeElement.querySelector('.performance-scope select') as HTMLSelectElement;
    scope.value = 'portfolio-1';
    scope.dispatchEvent(new Event('change'));
    fixture.detectChanges();

    expect(api.getDatabasePerformance).toHaveBeenLastCalledWith(
      'workspace-1', '2026-05-10', '2026-08-10', 'portfolio-1', undefined, false,
    );
    expect(fixture.componentInstance.selectedPeriod()).toBe('3M');
    expect(fixture.componentInstance.selectedPortfolioId()).toBe('portfolio-1');
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Main portfolio · 3M');

    scope.value = '';
    scope.dispatchEvent(new Event('change'));
    expect(fixture.componentInstance.selectedPortfolioId()).toBeNull();
  });

  it('restores portfolio and period selections from query parameters and browser navigation', async () => {
    const { fixture, api, queryParamMap } = await configureDatabase(overviewFixture(), {
      period: '3M', portfolioId: 'portfolio-1',
    });
    fixture.detectChanges();

    expect(api.getDatabasePerformance).toHaveBeenLastCalledWith(
      'workspace-1', '2026-05-10', '2026-08-10', 'portfolio-1', undefined, false,
    );
    queryParamMap.next(convertToParamMap({ from: '2025-12-31', to: '2026-08-10' }));
    fixture.detectChanges();

    expect(fixture.componentInstance.selectedPortfolioId()).toBeNull();
    expect(fixture.componentInstance.selectedRange()).toEqual({ from: '2025-12-31', to: '2026-08-10' });
    expect(api.getDatabasePerformance).toHaveBeenLastCalledWith(
      'workspace-1', '2025-12-31', '2026-08-10', undefined, undefined, false,
    );
  });

  it('ignores a superseded performance response after a faster selection wins', async () => {
    const { fixture, api } = await configureDatabase();
    fixture.detectChanges();
    const slow = new Subject<PortfolioPerformance>();
    const fast = new Subject<PortfolioPerformance>();
    api.getDatabasePerformance.mockReturnValueOnce(slow).mockReturnValueOnce(fast);

    fixture.componentInstance.selectPeriod('3M');
    fixture.componentInstance.selectPeriod('6M');
    fast.next({ ...performanceFixture(), ttwror: 0.2 });
    fast.complete();
    slow.next({ ...performanceFixture(), ttwror: 0.1 });
    slow.complete();

    expect(fixture.componentInstance.performance()?.ttwror).toBe(0.2);
  });

  it('shows dirty state and saves only through the explicit action', async () => {
    const { fixture, api } = await configure(of(overviewFixture()));
    fixture.componentInstance.currentDocument.set({ ...documentFixture(), dirty: true, dirtyReason: 'MARKET_QUOTES' });
    fixture.detectChanges();

    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Unsaved changes');
    const save = fixture.nativeElement.querySelector('.save-button') as HTMLButtonElement;
    save.click();
    fixture.detectChanges();

    expect(api.saveDocument).toHaveBeenCalledWith('document-1');
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Backup created as retirement.xml.bak');
  });

  it('requires confirmation before discarding dirty changes on reload', async () => {
    const { fixture, api } = await configure(of(overviewFixture()));
    fixture.componentInstance.currentDocument.set({ ...documentFixture(), dirty: true });
    const confirm = vi.spyOn(globalThis, 'confirm').mockReturnValue(false);
    fixture.detectChanges();

    (fixture.nativeElement.querySelector('.reload-button') as HTMLButtonElement).click();

    expect(confirm).toHaveBeenCalledOnce();
    expect(api.reloadDocument).not.toHaveBeenCalled();
    confirm.mockRestore();
  });

  it('reloads and discards dirty changes after explicit confirmation', async () => {
    const { fixture, api } = await configure(of(overviewFixture()));
    fixture.componentInstance.currentDocument.set({ ...documentFixture(), dirty: true });
    const confirm = vi.spyOn(globalThis, 'confirm').mockReturnValue(true);
    fixture.detectChanges();

    (fixture.nativeElement.querySelector('.reload-button') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(api.reloadDocument).toHaveBeenCalledWith('document-1', true);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('document reloaded');
    confirm.mockRestore();
  });

  it('shows a clear external file save conflict', async () => {
    const { fixture, api } = await configure(of(overviewFixture()));
    fixture.componentInstance.currentDocument.set({ ...documentFixture(), dirty: true });
    api.saveDocument.mockReturnValue(throwError(() => new HttpErrorResponse({ status: 409 })));
    fixture.detectChanges();

    (fixture.nativeElement.querySelector('.save-button') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect((fixture.nativeElement as HTMLElement).textContent).toContain('file changed on disk');
  });

  it('keeps a safe save failure visible', async () => {
    const { fixture, api } = await configure(of(overviewFixture()));
    fixture.componentInstance.currentDocument.set({ ...documentFixture(), dirty: true });
    api.saveDocument.mockReturnValue(throwError(() => new HttpErrorResponse({
      status: 422,
      error: {
        code: 'DOCUMENT_OPERATION_FAILED',
        message: 'Unable to save Portfolio Performance document safely',
        details: { dirtyAfterSave: true },
        fieldErrors: {},
      },
    })));
    fixture.detectChanges();

    (fixture.nativeElement.querySelector('.save-button') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'Unable to save Portfolio Performance document safely',
    );
  });

  it('switches documents through a document-scoped route', async () => {
    const { fixture, router } = await configure(of(overviewFixture()));
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    fixture.detectChanges();
    const selector = fixture.nativeElement.querySelector('.document-context select') as HTMLSelectElement;

    selector.value = 'document-2';
    selector.dispatchEvent(new Event('change'));

    expect(navigate).toHaveBeenCalledWith(['/documents', 'document-2', 'overview']);
  });

  it('shows a performance API failure without hiding the current overview', async () => {
    const { fixture } = await configure(
      of(overviewFixture()),
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message: "Query parameter 'from' must be before 'to'" },
          }),
      ),
    );
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(content).toContain('Could not load performance');
    expect(content).toContain("Query parameter 'from' must be before 'to'");
    expect(content).toContain('Total portfolio value');
  });

  it('shows a clear backend unavailable state when the API cannot be reached', async () => {
    const { fixture } = await configure(
      throwError(() => new HttpErrorResponse({ status: 0, statusText: 'Unknown Error' })),
    );
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(content).toContain('Backend unavailable');
    expect(content).toContain('port 8080');
    expect(fixture.nativeElement.querySelector('button')?.textContent).toContain('Try again');
  });

  it('shows the API status and message when the backend rejects the request', async () => {
    const { fixture } = await configure(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 500,
            error: { message: 'Snapshot could not be created' },
          }),
      ),
    );
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(content).toContain('Could not load the portfolio');
    expect(content).toContain('HTTP 500');
    expect(content).toContain('Snapshot could not be created');
  });
});

function overviewFixture(): PortfolioOverview {
  return {
    valuationDate: '2026-08-10',
    baseCurrency: 'EUR',
    totalCurrentValue: { amount: 1250, currency: 'EUR' },
    totalCashValue: { amount: 250, currency: 'EUR' },
    totalSecuritiesValue: { amount: 1000, currency: 'EUR' },
    accounts: [
      {
        id: 'account-1',
        name: 'Brokerage cash',
        currency: 'EUR',
        currentBalance: { amount: 250, currency: 'EUR' },
        valueInBaseCurrency: { amount: 250, currency: 'EUR' },
      },
    ],
    portfolios: [
      {
        id: 'portfolio-1',
        name: 'Main portfolio',
        currentValue: { amount: 1000, currency: 'EUR' },
        referenceAccountId: 'account-1',
        referenceAccountName: 'Brokerage cash',
      },
    ],
    holdings: [
      {
        securityId: 'security-1',
        name: 'Example Security',
        isin: 'DE0000000001',
        tickerSymbol: 'EXM',
        currency: 'EUR',
        totalShares: 10,
        latestPrice: { amount: 100, currency: 'EUR' },
        priceDate: '2026-08-08',
        currentMarketValue: { amount: 1000, currency: 'EUR' },
        valueInBaseCurrency: { amount: 1000, currency: 'EUR' },
      },
    ],
  };
}

function documentFixture(): PortfolioDocument {
  return {
    id: 'document-1',
    name: 'Retirement',
    fileName: 'retirement.xml',
    state: 'LOADED',
    loaded: true,
    passwordRequired: false,
    dirty: false,
    dirtySince: null,
    dirtyReason: null,
    lastLoadedAt: '2026-08-10T10:00:00Z',
    lastSavedAt: null,
    lastModifiedOnDisk: '2026-08-10T10:00:00Z',
    error: null,
  };
}

function performanceFixture(): PortfolioPerformance {
  return {
    dataVersion: 1,
    from: '2025-08-10',
    to: '2026-08-10',
    availableFrom: '2020-01-01',
    baseCurrency: 'EUR',
    startValue: { amount: 1000, currency: 'EUR' },
    endValue: { amount: 1123.4, currency: 'EUR' },
    absoluteChange: { amount: 123.4, currency: 'EUR' },
    ttwror: 0.1234,
    irr: 0.118,
    hasData: true,
    timeSeries: [
      { date: '2025-08-10', value: { amount: 1000, currency: 'EUR' }, performance: 0 },
      { date: '2026-08-10', value: { amount: 1123.4, currency: 'EUR' }, performance: 0.1234 },
    ],
    warnings: [],
    annualReturns: [
      {
        year: 2025, referenceDate: '2024-12-31', from: '2025-01-01', to: '2025-12-31', partial: false,
        ytd: false, startValue: { amount: 900, currency: 'EUR' }, endValue: { amount: 1000, currency: 'EUR' },
        deposits: { amount: 50, currency: 'EUR' }, withdrawals: { amount: 0, currency: 'EUR' },
        netCashFlow: { amount: 50, currency: 'EUR' }, absolutePerformance: { amount: 50, currency: 'EUR' },
        ttwror: 0.055, irr: 0.054, warnings: [],
      },
      {
        year: 2026, referenceDate: '2025-12-31', from: '2026-01-01', to: '2026-08-10', partial: true,
        ytd: true, startValue: { amount: 1000, currency: 'EUR' }, endValue: { amount: 1123.4, currency: 'EUR' },
        deposits: { amount: 0, currency: 'EUR' }, withdrawals: { amount: 0, currency: 'EUR' },
        netCashFlow: { amount: 0, currency: 'EUR' }, absolutePerformance: { amount: 123.4, currency: 'EUR' },
        ttwror: 0.1234, irr: 0.118, warnings: [],
      },
    ],
    sinceInception: {
      referenceDate: '2019-12-31', from: '2020-01-01', to: '2026-08-10', cumulativeTtwror: 0.4,
      annualizedTtwror: 0.052, annualizedIrr: 0.049, annualizationAvailable: true,
    },
  };
}

function quoteSummaryFixture() {
  return {
    startedAt: '2026-08-10T10:00:00Z', finishedAt: '2026-08-10T10:00:01Z',
    totalSecurities: 1, attempted: 1, updated: 1, unchanged: 0, skipped: 0, failed: 0,
    fallbackSucceeded: 0, fallbackFailed: 0,
    results: [],
  };
}

function historyFixture(): PortfolioPerformanceHistory {
  const performance = performanceFixture();
  return { to: performance.to, availableFrom: performance.availableFrom, annualReturns: performance.annualReturns,
    sinceInception: performance.sinceInception, dataVersion: 1 };
}
