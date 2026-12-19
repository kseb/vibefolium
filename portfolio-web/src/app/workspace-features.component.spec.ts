import { Component } from '@angular/core';
import { I18nService } from './i18n.service';
import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter, RouteReuseStrategy, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { WorkspaceRouteReuseStrategy } from './workspace-navigation';
import { of, Subject, throwError } from 'rxjs';
import { DataQualityComponent } from './data-quality.component';
import { IncomeComponent } from './income.component';
import { BookingEditorComponent } from './booking-editor.component';
import { PdfImportComponent } from './pdf-import.component';
import { WorkspaceFeatureApi } from './workspace-feature-api.service';
import { PortfolioApiService } from './portfolio-api.service';
import { IncomeReport, BookingPreview, PdfPreview, QualityReport } from './workspace-features.types';

const money = (amount: number) => ({ amount, currency: 'EUR' });
const totals = { dividends: money(8), interest: money(2), interestCharges: money(-1), total: money(9), taxes: money(1), fees: money(0), complete: true, count: 3 };
const report = (): IncomeReport => ({ dataVersion: 3, from: '2024-01-01', to: '2024-12-31', baseCurrency: 'EUR', gross: false, totals, months: [{ key: '2024-01', label: '2024-01', totals }], years: [{ key: '2024', label: '2024', totals }], vehicles: [], payments: [], warnings: [] });
const overview = { valuationDate: '2024-01-01', baseCurrency: 'EUR', totalCurrentValue: money(0), totalCashValue: money(0), totalSecuritiesValue: money(0), accounts: [], portfolios: [], holdings: [] };
const booking = (): BookingPreview => ({ dataVersion: 5, transactionId: null, draft: {} as BookingPreview['draft'], before: overview, after: overview, legs: [{ type: 'BUY', owner: 'Broker', currency: 'EUR', amount: money(20), shares: 2 }], warnings: [] });
const pdf = (): PdfPreview => ({ id: 'session', dataVersion: 5, expiresAt: '2026-10-06T12:00:00Z', accountId: 'cash', portfolioId: 'broker', files: [], items: [{ id: 'one', fileId: 'file', fileName: 'buy.pdf', bank: 'Bank', description: 'Purchase', type: 'BuySellEntryItem', date: '2024-01-01', amount: money(20), securityName: 'Fund', selected: true, blocking: false, duplicate: false, messages: [] }], canConfirm: true });
const options = () => of({ accounts: [], portfolios: [], securities: [] });
const route = { snapshot: { paramMap: convertToParamMap({ workspaceId: 'workspace' }), queryParamMap: convertToParamMap({}) } };

@Component({ template: '<h1>Transactions</h1>' })
class TransactionsDestination {}

describe('Workspace feature pages', () => {
  it('filters quality issues and links concrete bookings to the editor', async () => {
    const quality: QualityReport = { dataVersion: 3, observedAt: '2026-10-06T10:00:00Z', issueCount: 2, marketData: { status: 'MISSING', securities: [] }, warnings: [], issues: [
      { code: 'ZERO_SHARES', severity: 'ERROR', message: 'Zero shares', entityName: 'Fund', securityId: 'fund', taxonomyId: null, transactionId: 'pp-booking', observedAt: '2026-10-06T10:00:00Z' },
      { code: 'MISSING', severity: 'ERROR', message: 'Missing price', entityName: 'Other fund', securityId: 'other', taxonomyId: null, transactionId: null, observedAt: '2026-10-06T10:00:00Z' },
    ] };
    quality.pausedQuoteRefreshes = [
      { securityId: 'paused', name: 'Paused fund', reason: 'Trading suspended', reviewOn: '2000-01-01' },
    ];
    const api = { quality: vi.fn(() => of(quality)) };
    await TestBed.configureTestingModule({ imports: [DataQualityComponent], providers: [provideRouter([]), { provide: ActivatedRoute, useValue: route }, { provide: WorkspaceFeatureApi, useValue: api }] }).compileComponents();
    const f = TestBed.createComponent(DataQualityComponent); f.detectChanges();
    f.componentInstance.filter.set('ZERO_SHARES'); f.detectChanges();
    expect(f.nativeElement.textContent).toContain('Zero shares'); expect(f.nativeElement.textContent).not.toContain('Missing price');
    expect(f.nativeElement.querySelector('tbody a').getAttribute('href')).toBe('/workspaces/workspace/transactions/pp-booking/edit?returnTo=%2Fworkspaces%2Fworkspace%2Fdata-quality');
    const paused = f.nativeElement.querySelector('section[aria-labelledby="paused-quotes-heading"]');
    expect(paused.textContent).toContain('Paused fund');
    expect(paused.textContent).toContain('Trading suspended');
    expect(paused.textContent).toContain('Review due');
    expect(api.quality).toHaveBeenCalledOnce();
  });
  it('renders incomplete income without filling missing totals and discards stale results', async () => {
    const pending = new Subject<IncomeReport>(); const incomplete = report(); incomplete.totals = { ...totals, complete: false, total: null };
    const api = { options, income: vi.fn(() => of(incomplete)) };
    await TestBed.configureTestingModule({ imports: [IncomeComponent], providers: [provideRouter([]), { provide: ActivatedRoute, useValue: route }, { provide: WorkspaceFeatureApi, useValue: api }, { provide: PortfolioApiService, useValue: {} }] }).compileComponents();
    const f = TestBed.createComponent(IncomeComponent); f.detectChanges();
    expect(f.nativeElement.textContent).toContain('Incomplete currency conversion'); expect(f.nativeElement.textContent).toContain('Unavailable');
    api.income.mockReturnValue(pending); f.componentInstance.load(); f.detectChanges();
    expect(f.componentInstance.report()).toBeNull(); pending.next(report()); expect(f.componentInstance.report()?.totals.total?.amount).toBe(9);
    const query = f.componentInstance.bucketQuery(report().months[0], 'month'); expect(query['incomeOnly']).toBe('true'); expect(query['to']).toBe('2024-01-31');
    f.destroy();
  });
  it('requires a booking preview, invalidates it after changes and clears it after conflicts', async () => {
    const api = { options, preview: vi.fn(() => of(booking())), save: vi.fn(() => throwError(() => new HttpErrorResponse({ status: 409, error: { message: 'Workspace changed' } }))) };
    await TestBed.configureTestingModule({ imports: [BookingEditorComponent], providers: [provideRouter([]), { provide: ActivatedRoute, useValue: route }, { provide: WorkspaceFeatureApi, useValue: api }] }).compileComponents();
    const f = TestBed.createComponent(BookingEditorComponent); f.detectChanges();
    f.componentInstance.save(); expect(api.save).not.toHaveBeenCalled();
    f.componentInstance.review(); f.detectChanges(); expect(f.nativeElement.textContent).toContain('Booking preview');
    f.componentInstance.invalidate(); expect(f.componentInstance.preview()).toBeNull();
    f.componentInstance.review(); f.componentInstance.save();
    expect(api.save).toHaveBeenCalledWith('workspace', f.componentInstance.draft, null, 5); expect(f.componentInstance.preview()).toBeNull(); expect(f.componentInstance.error()).toBe('Workspace changed');
    f.destroy();
  });
  it.each(['load', 'preview'])('recreates the editor on booking switch and cancels the previous %s', async phase => {
    const pending = new Subject<BookingPreview>();
    const response = (id: string): BookingPreview => ({ ...booking(), transactionId: id, draft: {
      type: 'DEPOSIT', dateTime: '2024-01-01T12:00', accountId: 'cash', currency: 'EUR',
      amount: id === 'a' ? '10' : '20', note: id, fees: '0', taxes: '0',
    } as BookingPreview['draft'] });
    const api = {
      options,
      booking: vi.fn((_workspace: string, id: string) => id === 'a' && phase === 'load' ? pending : of(response(id))),
      preview: vi.fn(() => pending.asObservable()),
      save: vi.fn(() => of({})),
    };
    TestBed.configureTestingModule({ providers: [
      provideRouter([
        { path: 'workspaces/:workspaceId/transactions/:transactionId/edit', component: BookingEditorComponent },
        { path: 'workspaces/:workspaceId/transactions', component: TransactionsDestination },
      ]),
      { provide: RouteReuseStrategy, useClass: WorkspaceRouteReuseStrategy },
      { provide: WorkspaceFeatureApi, useValue: api },
    ] });
    const harness = await RouterTestingHarness.create();
    const first = await harness.navigateByUrl('/workspaces/workspace/transactions/a/edit', BookingEditorComponent);
    if (phase === 'preview') first.review();
    expect(pending.observed).toBe(true);
    first.error.set('Old error');
    first.preview.set(booking());
    const second = await harness.navigateByUrl('/workspaces/workspace/transactions/b/edit', BookingEditorComponent);
    expect(second).not.toBe(first);
    expect(pending.observed).toBe(false);
    pending.next(response('a'));
    expect(second.transactionId).toBe('b');
    expect(second.draft.note).toBe('b');
    expect(second.draft.amount).toBe('20');
    expect(second.preview()).toBeNull();
    expect(second.error()).toBe('');
    expect(second.busy()).toBe(false);
    expect(second.ready()).toBe(true);
    expect(api.booking.mock.calls).toEqual([['workspace', 'a'], ['workspace', 'b']]);
    second.draft.amount = '25';
    api.preview.mockReturnValue(of(response('b')));
    second.review();
    second.save();
    expect(api.save).toHaveBeenCalledExactlyOnceWith('workspace', expect.objectContaining({ amount: '25', note: 'b' }), 'b', 5);
    expect(api.preview).toHaveBeenLastCalledWith('workspace', second.draft, 'b');
    await harness.fixture.whenStable();
    harness.detectChanges();
    expect(harness.routeNativeElement?.textContent).toContain('Transactions');
  });
  it('protects unsaved booking changes and clears the protection only after a successful save', async () => {
    const api = { options, preview: vi.fn(() => of(booking())), save: vi.fn(() => of({ dataVersion: 6 })) };
    TestBed.configureTestingModule({ imports: [BookingEditorComponent], providers: [provideRouter([]), { provide: ActivatedRoute, useValue: route }, { provide: WorkspaceFeatureApi, useValue: api }] });
    const f = TestBed.createComponent(BookingEditorComponent);
    const component = f.componentInstance;
    const confirm = vi.spyOn(globalThis, 'confirm').mockReturnValue(false);
    expect(component.canLeave()).toBe(true); expect(confirm).not.toHaveBeenCalled();
    component.draft.note = 'Changed';
    expect(component.canLeave()).toBe(false);
    confirm.mockReturnValue(true); expect(component.canLeave()).toBe(true);
    const event = new Event('beforeunload', { cancelable: true }) as BeforeUnloadEvent;
    component.beforeUnload(event); expect(event.defaultPrevented).toBe(true);
    component.review(); expect(component.hasUnsavedChanges()).toBe(true);
    // Avoid navigation to an intentionally absent destination in this isolated component test.
    vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    component.save(); expect(component.hasUnsavedChanges()).toBe(false);
    f.destroy(); confirm.mockRestore();
  });

  it('keeps additional fields open while entered fees change and lets users collapse them', () => {
    TestBed.configureTestingModule({ imports: [BookingEditorComponent], providers: [provideRouter([]), { provide: ActivatedRoute, useValue: route }, { provide: WorkspaceFeatureApi, useValue: { options } }] });
    const f = TestBed.createComponent(BookingEditorComponent);
    const component = f.componentInstance;
    component.additionalOpen.set(true); f.detectChanges();
    const details = f.nativeElement.querySelector('.additional-fields') as HTMLDetailsElement;
    component.draft.fees = '1'; f.detectChanges();
    component.draft.fees = '0'; f.detectChanges();
    expect(details.open).toBe(true);
    details.open = false; component.toggleAdditional({ target: details } as unknown as Event);
    expect(component.additionalOpen()).toBe(false);
    f.destroy();
  });

  it('translates booking labels without changing transport enums, names or entered amounts', async () => {
    const api = { options, preview: vi.fn(() => of(booking())) };
    await TestBed.configureTestingModule({ imports: [BookingEditorComponent], providers: [
      provideRouter([]), { provide: ActivatedRoute, useValue: route }, { provide: WorkspaceFeatureApi, useValue: api },
    ] }).compileComponents();
    const f = TestBed.createComponent(BookingEditorComponent);
    const i18n = TestBed.inject(I18nService);
    f.componentInstance.draft.type = 'DEPOSIT';
    f.componentInstance.draft.amount = '1234.56';
    f.componentInstance.entity.kind = 'SECURITY';
    f.componentInstance.entity.name = 'My portfolios';
    i18n.setPreference('de'); f.detectChanges(); await f.whenStable(); f.detectChanges();
    const type = f.nativeElement.querySelector('select[name="type"]') as HTMLSelectElement;
    const kind = f.nativeElement.querySelector('select[name="kind"]') as HTMLSelectElement;
    expect(type.value).toBe('DEPOSIT');
    expect(type.selectedOptions[0].textContent).toBe('Einzahlung');
    expect(kind.value).toBe('SECURITY');
    expect(kind.selectedOptions[0].textContent).toBe('Wertpapier');
    expect(f.componentInstance.entity.name).toBe('My portfolios');
    f.componentInstance.review();
    expect(api.preview).toHaveBeenCalledWith('workspace', expect.objectContaining({ type: 'DEPOSIT', amount: '1234.56' }), null);
    i18n.setPreference('en'); localStorage.removeItem('portfolio.language'); f.destroy();
  });
  it('formats PDF amounts, dates and actions in the selected language', () => {
    const api = { options };
    TestBed.configureTestingModule({ imports: [PdfImportComponent], providers: [provideRouter([]), { provide: ActivatedRoute, useValue: route }, { provide: WorkspaceFeatureApi, useValue: api }] });
    const f = TestBed.createComponent(PdfImportComponent);
    const i18n = TestBed.inject(I18nService); i18n.setPreference('de');
    f.componentInstance.preview.set(pdf()); f.detectChanges();
    const table = f.nativeElement.querySelector('table');
    expect(table.textContent).toContain(new Intl.NumberFormat('de-DE', { style: 'currency', currency: 'EUR' }).format(20));
    expect(table.textContent).toContain(new Intl.DateTimeFormat('de-DE', { dateStyle: 'medium', timeZone: 'UTC' }).format(new Date('2024-01-01')));
    expect(table.textContent).not.toContain('2024-01-01');
    expect(f.nativeElement.querySelector('.pdf-actions').textContent).toContain('Import bestätigen');
    i18n.setPreference('en'); localStorage.removeItem('portfolio.language'); f.destroy();
  });

  it('requires PDF selection changes to be revalidated before confirmation', async () => {
    const api = { options, uploadPdf: vi.fn(() => of(pdf())), updatePdf: vi.fn(() => of(pdf())), confirmPdf: vi.fn(() => of({ imported: 1, dataVersion: 6 })) };
    await TestBed.configureTestingModule({ imports: [PdfImportComponent], providers: [provideRouter([]), { provide: ActivatedRoute, useValue: route }, { provide: WorkspaceFeatureApi, useValue: api }] }).compileComponents();
    const f = TestBed.createComponent(PdfImportComponent); f.componentInstance.files = [new File(['PDF'], 'buy.pdf')]; f.componentInstance.upload(); f.detectChanges();
    f.componentInstance.changed.set(true); f.componentInstance.confirm(); expect(api.confirmPdf).not.toHaveBeenCalled();
    f.componentInstance.review(); f.componentInstance.confirm(); expect(api.confirmPdf).toHaveBeenCalledWith('workspace', 'session'); f.detectChanges(); expect(f.nativeElement.textContent).toContain('1 items imported');
    f.destroy();
  });
});
