import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter, Router } from '@angular/router';
import { Observable, of, Subject, throwError } from 'rxjs';

import { RouterTestingHarness } from '@angular/router/testing';
import { routes } from './app.routes';
import { AuthService } from './auth.service';
import { SecurityDetail, SecurityTransaction } from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';
import { PerformanceChartRenderer } from './performance-chart.renderer';
import { SecurityDetailComponent } from './security-detail.component';

describe('SecurityDetailComponent', () => {
  async function configure(error?: HttpErrorResponse, response?: Observable<SecurityDetail>, editMode = false) {
    const api = {
      getSecurity: vi.fn(() => (error ? throwError(() => error) : (response ?? of(detailFixture())))),
      getSecurityTransactions: vi.fn(() => of(transactionFixture())),
      getSecurityMetadata: vi.fn(() => of({ ...detailFixture(), dataVersion: 7 })),
      updateSecurityMetadata: vi.fn((_workspace: string, _security: string, _version: number, metadata: unknown) =>
        of({ ...(metadata as object), dataVersion: 8 })),
      previewTransactionShares: vi.fn(() => of({
        dataVersion: 7, transactionId: 'buy-1', securityName: 'Example ETF',
        transactionDate: '2026-01-10T12:00:00', transactionType: 'BUY', currentShares: 1, proposedShares: 2,
        portfolio: 'Main portfolio', account: 'Cash', note: null, source: null,
        holdingBefore: 1, holdingAfter: 2, holdingBecomesZero: false,
      })),
      correctTransactionShares: vi.fn(() => of({ dataVersion: 8, transactionId: 'buy-1', auditId: 'audit-1' })),
    };

    const paramMap = new Subject<ReturnType<typeof convertToParamMap>>();
    const chartRenderer = { create: vi.fn(() => ({ destroy: vi.fn(), update: vi.fn() })) };
    await TestBed.configureTestingModule({
      imports: [SecurityDetailComponent],
      providers: [
        provideRouter([]),
        { provide: PortfolioApiService, useValue: api },
        { provide: PerformanceChartRenderer, useValue: chartRenderer },
        {
          provide: ActivatedRoute,
          useValue: {
            paramMap,
            snapshot: { queryParamMap: convertToParamMap(editMode ? { edit: 'true' } : {}) },
          },
        },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(SecurityDetailComponent);
    paramMap.next(convertToParamMap({ workspaceId: 'workspace-1', securityId: 'security-1' }));
    return { fixture, api, chartRenderer, paramMap };
  }

  it('opens the metadata editor when arriving from a quote status link', async () => {
    const { fixture, api } = await configure(undefined, undefined, true);
    fixture.detectChanges();
    expect(api.getSecurityMetadata).toHaveBeenCalledWith('workspace-1', 'security-1');
    expect(fixture.nativeElement.querySelector('.metadata-editor')).not.toBeNull();
    expect(api.getSecurity).not.toHaveBeenCalled();

    fixture.componentInstance.cancelEdit();
    expect(api.getSecurity).toHaveBeenCalledWith('workspace-1', 'security-1', '1Y');
  });

  it('opens the DATABASE metadata editor with current values and cancels without saving', async () => {
    const { fixture, api } = await configure();
    fixture.detectChanges();
    const button = fixture.nativeElement.querySelector('.edit-security') as HTMLButtonElement;
    expect(button.textContent).toContain('Edit security');
    button.click();
    fixture.detectChanges();
    await fixture.whenStable();
    const input = fixture.nativeElement.querySelector('input[name="name"]') as HTMLInputElement;
    expect(input.value).toBe('Example ETF');
    expect((fixture.nativeElement.querySelector('input[name="isin"]') as HTMLInputElement).value).toBe(detailFixture().isin);
    expect((fixture.nativeElement.querySelector('input[name="tickerSymbol"]') as HTMLInputElement).value).toBe(detailFixture().tickerSymbol);
    input.value = 'Unsaved';
    input.dispatchEvent(new Event('input'));
    (fixture.nativeElement.querySelector('.editor-actions button[type="button"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.metadata-editor')).toBeNull();
    expect(fixture.nativeElement.querySelector('h1').textContent).toBe('Example ETF');
    expect(api.updateSecurityMetadata).not.toHaveBeenCalled();
  });

  it('saves corrected metadata in place and explains identifier changes', async () => {
    const { fixture, api } = await configure();
    fixture.componentInstance.editSecurity();
    fixture.detectChanges();
    await fixture.whenStable();
    for (const [name, value] of [['name', 'Corrected ETF'], ['isin', 'US0378331005'], ['tickerSymbol', 'NEW']]) {
      const input = fixture.nativeElement.querySelector(`input[name="${name}"]`) as HTMLInputElement;
      input.value = value;
      input.dispatchEvent(new Event('input'));
    }
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Historical transactions and prices remain attached');
    (fixture.nativeElement.querySelector('button[type="submit"]') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(api.updateSecurityMetadata).toHaveBeenCalledWith('workspace-1', 'security-1', 7,
      expect.objectContaining({ name: 'Corrected ETF', isin: 'US0378331005', tickerSymbol: 'NEW' }));
    expect(fixture.nativeElement.querySelector('h1').textContent).toBe('Corrected ETF');
    expect(fixture.nativeElement.querySelector('.identifiers').textContent).toContain('US0378331005');
    expect(fixture.nativeElement.querySelector('.metadata-editor')).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('Historical transactions and prices remain attached');
    expect(api.getSecurity).toHaveBeenCalledTimes(1);
  });

  it('saves a pause and review date with the original ticker', async () => {
    const { fixture, api } = await configure();
    fixture.componentInstance.editSecurity();
    fixture.detectChanges();
    await fixture.whenStable();

    const pause = fixture.nativeElement.querySelector('input[name="quoteRefreshPaused"]') as HTMLInputElement;
    pause.click();
    fixture.detectChanges();
    await fixture.whenStable();
    const review = fixture.nativeElement.querySelector('input[name="quotePauseReviewOn"]') as HTMLInputElement;
    review.value = '2026-12-01';
    review.dispatchEvent(new Event('input'));
    (fixture.nativeElement.querySelector('button[type="submit"]') as HTMLButtonElement).click();

    expect(api.updateSecurityMetadata).toHaveBeenCalledWith('workspace-1', 'security-1', 7,
      expect.objectContaining({
        quoteRefreshPaused: true,
        quotePauseReviewOn: '2026-12-01',
        tickerSymbol: detailFixture().tickerSymbol,
      }));
  });

  it.each([
    [400, 'INVALID_REQUEST', 'ISIN must have a valid check digit'],
    [400, 'INVALID_REQUEST', 'Another security already uses this ISIN. Merging existing securities is a separate operation.'],
    [409, 'WORKSPACE_REVISION_CONFLICT', 'Cancel and reopen Edit security'],
  ])('shows metadata validation/conflict errors (%s, %s)', async (status, code, message) => {
    const { fixture, api } = await configure();
    api.updateSecurityMetadata.mockReturnValue(throwError(() => new HttpErrorResponse({ status, error: { code, message } })));
    fixture.componentInstance.editSecurity();
    fixture.componentInstance.saveSecurity();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent).toContain(message);
    expect(fixture.nativeElement.querySelector('.metadata-editor')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('h1').textContent).toBe('Example ETF');
  });

  it('does not allow saving when current metadata could not be loaded', async () => {
    const { fixture, api } = await configure();
    api.getSecurityMetadata.mockReturnValue(throwError(() => new HttpErrorResponse({ status: 500 })));
    fixture.componentInstance.editSecurity();
    fixture.componentInstance.saveSecurity();
    fixture.detectChanges();
    expect(api.updateSecurityMetadata).not.toHaveBeenCalled();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent).toContain('Could not edit security');
  });

  it('offers the conflicting security directly for a reviewed merge', async () => {
    const { fixture, api } = await configure();
    api.updateSecurityMetadata.mockReturnValue(throwError(() => new HttpErrorResponse({ status: 409, error: {
      code: 'DUPLICATE_SECURITY_ISIN', message: 'Already used by New name', details: { securityId: 'new-security' },
    } })));
    fixture.componentInstance.editSecurity();
    fixture.componentInstance.saveSecurity();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Review merge with existing security');
    expect(fixture.componentInstance.duplicateSecurityId()).toBe('new-security');
    fixture.componentInstance.startMerge(fixture.componentInstance.duplicateSecurityId());
    expect(fixture.componentInstance.merging()).toBe(true);
    expect(fixture.componentInstance.editing()).toBe(false);
    expect(fixture.componentInstance.mergeOtherId).toBe('new-security');
  });

  it('navigates a holding click through the active guarded route to security detail', async () => {
    const security = detailFixture();
    const money = { amount: 50, currency: 'EUR' };
    const api = {
      getWorkspaces: vi.fn(() => of([{ id: 'workspace-1', name: 'Database portfolio' }])),
      getWorkspace: vi.fn(() => of({ name: 'Database portfolio' })),
      markWorkspaceOpened: vi.fn(() => of({ name: 'Database portfolio' })),
      getDataQuality: vi.fn(() => of({ issueCount: 0 })),
      getAnalysisOptions: vi.fn(() => of({ securities: [] })),
      getDatabaseOverview: vi.fn(() => of({ valuationDate: '2026-08-10', baseCurrency: 'EUR',
        totalCurrentValue: money, totalCashValue: money, totalSecuritiesValue: money, accounts: [], portfolios: [],
        holdings: [] })),
      getDatabaseSecurityTable: vi.fn(() => of({ rows: [{ securityId: security.id, name: security.name,
        isin: security.isin, tickerSymbol: security.tickerSymbol, currency: security.currency, totalShares: 5,
        latestPrice: security.latestPrice, priceDate: security.latestPriceDate,
        currentMarketValue: money, valueInBaseCurrency: money }], page: 0, size: 25, totalElements: 1, totalPages: 1 })),
      getDatabasePerformance: vi.fn(() => of({ hasData: false, availableFrom: null })),
      getDatabasePerformanceHistory: vi.fn(() => of({ annualReturns: [], sinceInception: null, dataVersion: 1 })),
      getSecurity: vi.fn(() => of(security)),
      getSecurityTransactions: vi.fn(() => of(transactionFixture())),
    };
    await TestBed.configureTestingModule({
      providers: [provideRouter(routes), { provide: PortfolioApiService, useValue: api },
        { provide: AuthService, useValue: { refresh: () => of({ accessGranted: true }), user: () => ({ displayName: 'Test User' }), logout: vi.fn() } },
        { provide: PerformanceChartRenderer, useValue: { create: () => ({ destroy: () => {}, update: () => {} }) } }],
    }).compileComponents();
    const harness = await RouterTestingHarness.create('/workspaces/workspace-1/overview');
    harness.detectChanges();
    const link = harness.routeNativeElement!.querySelector('.holdings-table a') as HTMLAnchorElement;
    expect(link.textContent).toContain('Example ETF');
    link.click();
    await harness.fixture.whenStable();
    harness.detectChanges();
    expect(TestBed.inject(Router).url).toBe('/workspaces/workspace-1/securities/security-1?returnTo=%2Fworkspaces%2Fworkspace-1%2Foverview');
    expect(harness.routeNativeElement!.querySelector('app-security-detail')).not.toBeNull();
    expect(api.getSecurity).toHaveBeenCalledWith('workspace-1', 'security-1', '1Y');
    expect(api.getSecurityTransactions).toHaveBeenCalledWith('workspace-1', 'security-1');
    expect(harness.routeNativeElement!.textContent).toContain('5 shares');
    expect(harness.routeNativeElement!.textContent).toContain('Dividend');
  });

  it('renders security details, holdings, performance, and transactions', async () => {
    const { fixture, api } = await configure();
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(api.getSecurity).toHaveBeenCalledWith('workspace-1', 'security-1', '1Y');
    expect(api.getSecurityTransactions).toHaveBeenCalledWith('workspace-1', 'security-1');
    expect(content).toContain('Example ETF');
    expect(content).toContain('Main portfolio');
    expect(content).toContain('12.34%');
    expect(content).toContain('Buy');
    expect(content).toContain('Dividend');
  });

  it('shows loading until the requests complete', async () => {
    const pending = new Subject<SecurityDetail>();
    const { fixture } = await configure(undefined, pending);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Loading security');
    pending.next(detailFixture());
    pending.complete();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Example ETF');
    expect(fixture.nativeElement.textContent).not.toContain('Loading security');
  });

  it('shows shares, current value, IRR, chart data and accessible chart labels', async () => {
    const { fixture, chartRenderer } = await configure();
    fixture.detectChanges();
    const component = fixture.componentInstance;
    expect(fixture.nativeElement.textContent).toContain('5 shares');
    expect(fixture.nativeElement.textContent).toContain(component.formatMoney(detailFixture().valueInBaseCurrency));
    expect(fixture.nativeElement.textContent).toContain(component.formatPercent(0.11));
    expect(fixture.nativeElement.querySelector('canvas').getAttribute('aria-label')).toBe('Security price history');
    expect(chartRenderer.create).toHaveBeenCalledWith(expect.anything(), detailFixture().priceHistory,
      'value', 'EUR', component.locale, expect.anything());
  });

  it('requests MAX and keeps all historical transactions', async () => {
    const { fixture, api } = await configure();
    fixture.detectChanges();
    const buttons = Array.from(fixture.nativeElement.querySelectorAll('.period-controls button')) as HTMLButtonElement[];
    buttons.find(button => button.textContent?.trim() === 'MAX')!.click();
    fixture.detectChanges();
    expect(api.getSecurity).toHaveBeenLastCalledWith('workspace-1', 'security-1', 'MAX');
    expect(api.getSecurityTransactions).toHaveBeenLastCalledWith('workspace-1', 'security-1');
    expect(fixture.nativeElement.textContent).toContain('Dividend');
  });

  it('retains sold securities and explicitly shows unavailable performance and prices', async () => {
    const sold = { ...detailFixture(), totalShares: 0, currentMarketValue: { amount: 0, currency: 'EUR' },
      valueInBaseCurrency: { amount: 0, currency: 'EUR' }, holdings: [], performance: null, priceHistory: [] };
    const { fixture } = await configure(undefined, of(sold));
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('not currently held');
    expect(fixture.nativeElement.textContent).toContain('0 shares');
    expect(fixture.nativeElement.textContent).toContain('No security-level performance record');
    expect(fixture.nativeElement.textContent).toContain('No prices are available');
    expect(fixture.nativeElement.textContent).toContain('Buy');
  });

  it('reloads route parameters and cancels outdated requests', async () => {
    const pending = new Subject<SecurityDetail>();
    const { fixture, api, paramMap } = await configure(undefined, pending);
    api.getSecurity.mockReturnValue(of({ ...detailFixture(), name: 'Second security' }));
    paramMap.next(convertToParamMap({ workspaceId: 'workspace-2', securityId: 'security-2' }));
    pending.next(detailFixture());
    pending.complete();
    fixture.detectChanges();
    expect(api.getSecurity).toHaveBeenLastCalledWith('workspace-2', 'security-2', '1Y');
    expect(fixture.nativeElement.textContent).toContain('Second security');
    expect(fixture.nativeElement.textContent).not.toContain('Example ETF');
  });

  it('shows a backend error and retries the workspace request', async () => {
    const { fixture, api } = await configure(new HttpErrorResponse({ status: 0 }));
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Backend unavailable');
    api.getSecurity.mockReturnValue(of(detailFixture()));
    (fixture.nativeElement.querySelector('.error-actions button') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Example ETF');
  });

  it('filters transactions between trades and dividends', async () => {
    const { fixture } = await configure();
    fixture.detectChanges();
    const buttons = fixture.nativeElement.querySelectorAll('.transaction-heading .filter-controls button') as NodeListOf<HTMLButtonElement>;

    buttons[1].click();
    fixture.detectChanges();
    let content = (fixture.nativeElement.querySelector('.transactions-section tbody') as HTMLElement).textContent ?? '';
    expect(content).toContain('Buy');
    expect(content).not.toContain('Dividend');

    buttons[2].click();
    fixture.detectChanges();
    content = (fixture.nativeElement.querySelector('.transactions-section tbody') as HTMLElement).textContent ?? '';
    expect(content).not.toContain('Buy');
    expect(content).toContain('Dividend');
  });

  it('offers Correct quantity only for supported transaction types', async () => {
    const { fixture } = await configure();
    fixture.detectChanges();
    const rows = Array.from(fixture.nativeElement.querySelectorAll('tbody tr')) as HTMLTableRowElement[];
    const buyRow = rows.find((row) => (row.textContent ?? '').includes('Buy'))!;
    const dividendRow = rows.find((row) => (row.textContent ?? '').includes('Dividend'))!;
    expect(buyRow.querySelector('.correct-quantity')).not.toBeNull();
    expect(dividendRow.querySelector('.correct-quantity')).toBeNull();
    expect(fixture.componentInstance.canCorrect({ ...transactionFixture()[1], type: 'DELIVERY_INBOUND' } as never)).toBe(true);
  });

  it('opens the correction form and reloads after confirmation', async () => {
    const { fixture, api } = await configure();
    fixture.detectChanges();
    (fixture.nativeElement.querySelector('.correct-quantity') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('app-transaction-shares-correct')).not.toBeNull();
    expect(fixture.nativeElement.textContent).toContain('Current quantity: 1');
    fixture.componentInstance.correctionCompleted();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(api.getSecurity).toHaveBeenCalledTimes(2);
    expect(fixture.nativeElement.textContent).toContain('Quantity corrected');
  });

  it('shows a dedicated not-found state', async () => {
    const { fixture } = await configure(
      new HttpErrorResponse({ status: 404, error: { message: 'Security not found: missing' } }),
    );
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(content).toContain('Security not found');
    expect(content).toContain('does not exist');
  });
});

function detailFixture(): SecurityDetail {
  return {
    id: 'security-1',
    name: 'Example ETF',
    isin: 'DE0000000001',
    wkn: 'ABC123',
    tickerSymbol: 'EXM.DE',
    currency: 'EUR',
    note: 'Long-term holding',
    historicalFeed: 'YAHOO',
    latestFeed: 'YAHOO',
    calendar: null,
    retired: false,
    baseCurrency: 'EUR',
    latestPrice: { amount: 10, currency: 'EUR' },
    latestPriceDate: '2026-08-07',
    totalShares: 5,
    currentMarketValue: { amount: 50, currency: 'EUR' },
    valueInBaseCurrency: { amount: 50, currency: 'EUR' },
    holdings: [
      {
        portfolioId: 'portfolio-1',
        portfolioName: 'Main portfolio',
        shares: 5,
        currentValue: { amount: 50, currency: 'EUR' },
        valueInBaseCurrency: { amount: 50, currency: 'EUR' },
      },
    ],
    priceHistory: [{ date: '2026-08-07', value: { amount: 10, currency: 'EUR' } }],
    performance: {
      from: '2025-08-10',
      to: '2026-08-10',
      costMethod: 'FIFO',
      currentValue: { amount: 50, currency: 'EUR' },
      costBasis: { amount: 40, currency: 'EUR' },
      realizedGains: { amount: 0, currency: 'EUR' },
      unrealizedGains: { amount: 10, currency: 'EUR' },
      dividends: { amount: 2, currency: 'EUR' },
      fees: { amount: 1, currency: 'EUR' },
      taxes: { amount: 0.5, currency: 'EUR' },
      irr: 0.11,
      ttwror: 0.1234,
    },
  };
}

function transactionFixture(): SecurityTransaction[] {
  const base = {
    securityId: 'security-1',
    securityName: 'Example ETF',
    relatedPortfolioId: null,
    relatedPortfolioName: null,
    price: null,
    grossAmount: { amount: 10, currency: 'EUR' },
    fees: null,
    taxes: null,
    note: null,
  };
  return [
    {
      ...base,
      id: 'buy-1',
      dateTime: '2026-01-10T12:00:00',
      type: 'BUY',
      portfolioId: 'portfolio-1',
      portfolioName: 'Main portfolio',
      accountId: 'account-1',
      accountName: 'Cash',
      shares: 1,
      amount: { amount: 10, currency: 'EUR' },
    },
    {
      ...base,
      id: 'dividend-1',
      dateTime: '2026-02-10T12:00:00',
      type: 'DIVIDEND',
      portfolioId: null,
      portfolioName: null,
      accountId: 'account-1',
      accountName: 'Cash',
      shares: null,
      amount: { amount: 2, currency: 'EUR' },
    },
  ];
}
