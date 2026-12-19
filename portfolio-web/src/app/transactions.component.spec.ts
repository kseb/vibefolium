import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { BehaviorSubject, of, Subject, throwError } from 'rxjs';

import { PortfolioApiService } from './portfolio-api.service';
import { TransactionEvent, TransactionPage } from './portfolio-api.types';
import { TransactionsComponent } from './transactions.component';

describe('TransactionsComponent', () => {
  async function configure(options: { page?: TransactionPage; error?: HttpErrorResponse; databaseMode?: boolean; query?: Record<string, string> } = {}) {
    const page = options.page ?? pageFixture();
    const api = {
      getAccounts: vi.fn(() => of([{ id: 'account-1', name: 'Cash', currency: 'EUR', currentBalance: 10 }])),
      getPortfolios: vi.fn(() => of([{ id: 'portfolio-1', name: 'Brokerage' }])),
      getSecurities: vi.fn(() => of([{ id: 'security-1', name: 'Example ETF' }])),
      getTransactions: vi.fn((_documentId: string, filters: { page?: number }) =>
        options.error ? throwError(() => options.error) : of(filters.page === 1 ? secondPageFixture() : page)),
      getAnalysisOptions: vi.fn(() => of({ accounts: [{ id: 'pp-account', name: 'Income cash', currency: 'EUR', currentBalance: 10 }], portfolios: [], securities: [] })),
      getDatabaseAccounts: vi.fn(() => of([{ id: 'account-1', name: 'Cash', currency: 'EUR', currentBalance: 10 }])),
      getDatabasePortfolios: vi.fn(() => of([{ id: 'portfolio-1', name: 'Brokerage' }])),
      getDatabaseSecurities: vi.fn(() => of([{ id: 'security-1', name: 'Example ETF' }])),
      getDatabaseTransactions: vi.fn((_workspaceId: string, filters: { page?: number }) =>
        options.error ? throwError(() => options.error) : of(filters.page === 1 ? secondPageFixture() : page)),
      deleteDatabaseTransactions: vi.fn((_workspaceId: string, ids: string[]) =>
        of({ deleted: ids.length, dataVersion: 8 })),
    };
    const paramMap = options.databaseMode ? convertToParamMap({ workspaceId: 'workspace-1' })
      : convertToParamMap({ documentId: 'document-1' });
    const queryParamMap = new BehaviorSubject(convertToParamMap(options.query ?? {}));
    await TestBed.configureTestingModule({
      imports: [TransactionsComponent],
      providers: [
        provideRouter([]),
        { provide: PortfolioApiService, useValue: api },
        { provide: ActivatedRoute, useValue: { queryParamMap, snapshot: { paramMap, queryParamMap: queryParamMap.value } } },
      ],
    }).compileComponents();
    return { fixture: TestBed.createComponent(TransactionsComponent), api, queryParamMap };
  }

  it('cancels superseded filters and ignores late responses after a newer result or destruction', async () => {
    const { fixture, api } = await configure();
    const first = new Subject<TransactionPage>();
    const second = new Subject<TransactionPage>();
    api.getTransactions.mockReturnValueOnce(first.asObservable()).mockReturnValueOnce(second.asObservable());
    fixture.componentInstance.filters.type = 'BUY'; fixture.componentInstance.applyFilters();
    fixture.componentInstance.filters.type = 'SELL'; fixture.componentInstance.applyFilters();
    expect(first.observed).toBe(false);
    second.next(secondPageFixture());
    first.next(pageFixture());
    expect(fixture.componentInstance.result()).toEqual(secondPageFixture());
    fixture.destroy();
    expect(second.observed).toBe(false);
  });

  it('keeps the table usable when filter options fail and can retry those options', async () => {
    const { fixture, api } = await configure();
    api.getAccounts.mockReturnValueOnce(throwError(() => new Error('Options unavailable')));
    fixture.componentInstance.loadOptions(true);
    fixture.detectChanges();
    expect(fixture.componentInstance.state()).toBe('loaded');
    expect(fixture.componentInstance.result()).toEqual(pageFixture());
    expect(fixture.componentInstance.optionsError()).toBe('Filter options could not be loaded.');
    fixture.componentInstance.loadOptions(true);
    expect(fixture.componentInstance.optionsError()).toBe('');
  });

  it('handles query-only navigation including page and income scope', async () => {
    const { fixture, api, queryParamMap } = await configure({ databaseMode: true });
    queryParamMap.next(convertToParamMap({ type: 'DIVIDEND', page: '1', size: '25', incomeOnly: 'true' }));
    expect(api.getDatabaseTransactions).toHaveBeenLastCalledWith('workspace-1', { type: 'DIVIDEND', page: 1, size: 25, incomeOnly: true });
    expect(api.getAnalysisOptions).toHaveBeenCalledOnce();
    expect(fixture.componentInstance.returnUrl).toContain('page=1');
    expect(fixture.componentInstance.returnUrl).toContain('type=DIVIDEND');
    queryParamMap.next(convertToParamMap({ page: '-1', size: 'invalid' }));
    expect(api.getDatabaseTransactions).toHaveBeenLastCalledWith('workspace-1', { page: 0, size: 50 });
  });

  it('offers editing in the booking actions column and preserves the current filters', async () => {
    const { fixture } = await configure({ databaseMode: true, query: { type: 'BUY', page: '1' } });
    fixture.detectChanges();

    const table = (fixture.nativeElement as HTMLElement).querySelector('table')!;
    const edit = table.querySelector<HTMLAnchorElement>('tbody td:last-child a')!;
    expect(table.querySelector('thead th:last-child')?.textContent?.trim()).toBe('Actions');
    expect(table.querySelector('.type-chip')?.parentElement?.querySelector('a')).toBeNull();
    expect(edit.getAttribute('aria-label')).toBe('Edit booking');
    const target = new URL(edit.href);
    expect(target.pathname).toBe('/workspaces/workspace-1/transactions/transaction-1/edit');
    const returnUrl = new URL(target.searchParams.get('returnTo')!, target);
    expect(returnUrl.pathname).toBe('/workspaces/workspace-1/transactions');
    expect(returnUrl.searchParams.get('type')).toBe('BUY');
    expect(returnUrl.searchParams.get('page')).toBe('1');
  });

  it('sorts on the server from the first page and retains the sort when paging or editing', async () => {
    const page = { ...pageFixture(), totalElements: 51, totalPages: 2 };
    const { api, fixture } = await configure({ databaseMode: true, page, query: {
      type: 'BUY', page: '1', sort: 'IMPORTED', direction: 'DESC',
    } });
    fixture.detectChanges();

    const table = (fixture.nativeElement as HTMLElement).querySelector('table')!;
    expect(table.querySelector('[aria-sort="descending"]')?.textContent).toContain('Imported');
    const sort = table.querySelector<HTMLButtonElement>('th[aria-sort] button')!;
    sort.click();
    fixture.detectChanges();

    const sorted = { size: 50, type: 'BUY', sort: 'IMPORTED', direction: 'ASC' };
    expect(api.getDatabaseTransactions).toHaveBeenLastCalledWith('workspace-1', { ...sorted, page: 0 });
    expect(sort.closest('th')?.getAttribute('aria-sort')).toBe('ascending');
    fixture.componentInstance.nextPage();
    fixture.detectChanges();

    expect(api.getDatabaseTransactions).toHaveBeenLastCalledWith('workspace-1', { ...sorted, page: 1 });
    const edit = fixture.nativeElement.querySelector('.edit-booking') as HTMLAnchorElement;
    const returnUrl = new URL(new URL(edit.href).searchParams.get('returnTo')!, edit.href);
    expect(returnUrl.searchParams.get('sort')).toBe('IMPORTED');
    expect(returnUrl.searchParams.get('direction')).toBe('ASC');
  });

  it('renders global transactions once without obsolete security links', async () => {
    const { fixture } = await configure();
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';
    const link = fixture.nativeElement.querySelector('.description-cell a');

    expect(content).toContain('Buy');
    expect(content).toContain('Example ETF');
    expect(content).toContain('Brokerage · Cash');
    expect(content).toContain('Imported');
    expect((fixture.nativeElement as HTMLElement).querySelector('.imported-at')?.textContent).toContain('2026');
    expect(link).toBeNull();
    expect(fixture.nativeElement.querySelectorAll('tbody tr')).toHaveLength(1);
  });

  it('sends date, type, security, account and portfolio filters', async () => {
    const { fixture, api } = await configure();
    fixture.detectChanges();
    const component = fixture.componentInstance;
    component.filters = {
      from: '2024-01-01', to: '2024-12-31', type: 'DIVIDEND', securityId: 'security-1',
      accountId: 'account-1', portfolioId: 'portfolio-1', size: 50,
    };
    component.applyFilters();

    expect(api.getTransactions).toHaveBeenLastCalledWith('document-1', {
      ...component.filters, page: 0,
    });
  });

  it('applies income drilldown filters on the first request and keeps PP filter identities visible', async () => {
    const { fixture, api } = await configure({ databaseMode: true, query: { incomeOnly: 'true', from: '2024-01-12', to: '2024-01-31', accountId: 'pp-account' } });
    fixture.detectChanges();
    await fixture.whenStable(); fixture.detectChanges();
    expect(api.getDatabaseTransactions).toHaveBeenCalledWith('workspace-1', { size: 50, page: 0, incomeOnly: true, from: '2024-01-12', to: '2024-01-31', accountId: 'pp-account' });
    expect(api.getAnalysisOptions).toHaveBeenCalledOnce();
    const selects = fixture.nativeElement.querySelectorAll('.filter-panel select');
    expect(selects[2].value).toBe('pp-account');
    expect(fixture.nativeElement.textContent).toContain('Income payments only');
  });

  it('rejects a reversed date range before making another request', async () => {
    const { fixture, api } = await configure();
    fixture.detectChanges();
    fixture.componentInstance.filters = { from: '2024-02-01', to: '2024-01-01' };
    fixture.componentInstance.applyFilters();
    fixture.detectChanges();

    expect(api.getTransactions).toHaveBeenCalledTimes(1);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('start date must not be after');
  });

  it('renders an empty filter result and a backend error clearly', async () => {
    const empty = await configure({ page: { transactions: [], page: 0, size: 50, totalElements: 0, totalPages: 0,
      totals: { shares: null, amounts: [], fees: [], taxes: [] } } });
    empty.fixture.detectChanges();
    expect((empty.fixture.nativeElement as HTMLElement).textContent).toContain('No transactions found');

    TestBed.resetTestingModule();
    const failed = await configure({ error: new HttpErrorResponse({ status: 0 }) });
    failed.fixture.detectChanges();
    expect((failed.fixture.nativeElement as HTMLElement).textContent).toContain('Backend unavailable');
  });

  it('loads the next backend page and reports the current range', async () => {
    const first = pageFixture();
    first.totalElements = 51;
    first.totalPages = 2;
    const { fixture, api } = await configure({ page: first });
    fixture.detectChanges();
    fixture.componentInstance.nextPage();
    fixture.detectChanges();

    expect(api.getTransactions).toHaveBeenLastCalledWith('document-1', { size: 50, page: 1 });
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('51–51 of 51');
  });

  it('renders totals for all filtered matches rather than only the visible page', async () => {
    const first = pageFixture();
    first.totalElements = 51;
    first.totalPages = 2;
    first.totals = { shares: 7, amounts: [{ amount: 1234, currency: 'EUR' },
      { amount: 50, currency: 'USD' }], fees: [{ amount: 4, currency: 'EUR' }], taxes: [] };
    const { fixture } = await configure({ page: first });
    fixture.detectChanges();

    const footer = (fixture.nativeElement as HTMLElement).querySelector('tfoot')?.textContent ?? '';
    expect(footer).toContain('all 51 matches');
    expect(footer).toContain('1,234');
    expect(footer).toContain('50');
    expect(footer).toContain('7');
  });

  it('selects visible database transactions and deletes them as one confirmed batch', async () => {
    const page = pageFixture();
    page.transactions.push({ ...transactionFixture(), id: 'transaction-2', note: 'Second' });
    page.totalElements = 2;
    const { fixture, api } = await configure({ page, databaseMode: true });
    vi.spyOn(globalThis, 'confirm').mockReturnValue(true);
    fixture.detectChanges();

    const selectAll = fixture.nativeElement.querySelector('thead input') as HTMLInputElement;
    selectAll.click();
    fixture.detectChanges();
    expect(fixture.componentInstance.selectedIds().size).toBe(2);

    (fixture.nativeElement.querySelector('button.danger') as HTMLButtonElement).click();
    fixture.detectChanges();

    expect(api.deleteDatabaseTransactions).toHaveBeenCalledWith('workspace-1', ['transaction-1', 'transaction-2']);
    expect(api.getDatabaseTransactions).toHaveBeenCalledTimes(2);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('2 transactions deleted');
    expect(fixture.componentInstance.selectedIds().size).toBe(0);
  });

  it('does not offer editing or deletion for legacy document routes', async () => {
    const { fixture } = await configure();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('button.danger')).toBeNull();
    expect(fixture.nativeElement.querySelector('tbody input[type="checkbox"]')).toBeNull();
    expect(fixture.nativeElement.querySelector('.row-actions')).toBeNull();
  });
});

function pageFixture(): TransactionPage {
  return { transactions: [transactionFixture()], page: 0, size: 50, totalElements: 1, totalPages: 1,
    totals: { shares: null, amounts: [{ amount: 21, currency: 'EUR' }],
      fees: [{ amount: 1, currency: 'EUR' }], taxes: [] } };
}

function secondPageFixture(): TransactionPage {
  return { transactions: [transactionFixture()], page: 1, size: 50, totalElements: 51, totalPages: 2,
    totals: { shares: null, amounts: [{ amount: 1071, currency: 'EUR' }],
      fees: [{ amount: 51, currency: 'EUR' }], taxes: [] } };
}

function transactionFixture(): TransactionEvent {
  return {
    id: 'transaction-1', dateTime: '2024-01-10T12:00:00', type: 'BUY', securityId: 'security-1',
    securityName: 'Example ETF', accountId: 'account-1', accountName: 'Cash', portfolioId: 'portfolio-1',
    portfolioName: 'Brokerage', sourceAccount: null, destinationAccount: null, sourcePortfolio: null,
    destinationPortfolio: null, shares: 2, price: { amount: 10, currency: 'EUR' },
    amount: { amount: 21, currency: 'EUR' }, grossAmount: { amount: 20, currency: 'EUR' },
    fees: { amount: 1, currency: 'EUR' }, taxes: null, sourceAmount: null, destinationAmount: null,
    currency: 'EUR', note: null, importedAt: '2026-09-08T20:41:00Z',
  };
}
