import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { WorkspaceFeatureApi } from './workspace-feature-api.service';
import { TransactionDraft, PdfPreview } from './workspace-features.types';
describe('WorkspaceFeatureApi', () => {
  let api: WorkspaceFeatureApi; let http: HttpTestingController;
  beforeEach(() => { TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] }); api = TestBed.inject(WorkspaceFeatureApi); http = TestBed.inject(HttpTestingController); });
  afterEach(() => http.verify());
  it('requests server income values with filters and gross mode', () => {
    api.income('workspace', { from: '2024-01-01', gross: true, accountId: 'account', securityId: '' }).subscribe();
    const request = http.expectOne(r => r.url === '/api/workspaces/workspace/income');
    expect(request.request.params.get('gross')).toBe('true'); expect(request.request.params.get('accountId')).toBe('account'); expect(request.request.params.has('securityId')).toBe(false); request.flush({});
  });
  it('binds edits to the server preview revision and preserves decimal strings', () => {
    const draft = { amount: '12.34', shares: '0.00000001' } as TransactionDraft;
    api.save('workspace', draft, 'event', 9).subscribe();
    const request = http.expectOne(r => r.url === '/api/workspaces/workspace/transactions/event');
    expect(request.request.method).toBe('PUT'); expect(request.request.params.get('expectedDataVersion')).toBe('9'); expect(request.request.body).toEqual(draft); request.flush({ dataVersion: 10 });
  });
  it('sends PDF selections from every page, including entries outside the visible slice', () => {
    const items = Array.from({ length: 2000 }, (_, index) => ({ id: `item-${index}`, selected: [0, 50, 1999].includes(index) }));
    api.updatePdf('workspace', { id: 'session', accountId: 'cash', portfolioId: 'broker', files: [], items } as unknown as PdfPreview).subscribe();
    const update = http.expectOne('/api/workspaces/workspace/imports/pdf/session');
    expect(update.request.body.selectedIds).toEqual(['item-0', 'item-50', 'item-1999']); update.flush({});
  });

  it('uploads multiple PDFs and sends explicit item and file selections', () => {
    api.uploadPdf('workspace', [new File(['a'], 'a.pdf'), new File(['b'], 'b.pdf')]).subscribe();
    const upload = http.expectOne('/api/workspaces/workspace/imports/pdf');
    expect((upload.request.body as FormData).getAll('files')).toHaveLength(2); upload.flush({});
    api.updatePdf('workspace', { id: 'session', accountId: 'cash', portfolioId: 'broker', files: [{ id: 'bad', excluded: true }], items: [{ id: 'chosen', selected: true }, { id: 'skip', selected: false }] } as PdfPreview).subscribe();
    const update = http.expectOne('/api/workspaces/workspace/imports/pdf/session');
    expect(update.request.body.selectedIds).toEqual(['chosen']); expect(update.request.body.excludedFiles).toEqual(['bad']); update.flush({});
  });
});
