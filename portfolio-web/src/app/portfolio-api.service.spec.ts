import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import {
  ApiStatus,
  PortfolioDocument,
  PortfolioOverview,
  PortfolioPerformance,
  SecurityDetail,
  SecurityTransaction,
  ClassificationDetail,
  TaxonomyDetail,
  TaxonomyInfo,
  TransactionPage,
  CsvImportPreview,
  CsvBatchPreview,
  CsvImportProfile,
  AuthenticatedUser,
  InstanceStatus,
  WorkspaceInfo,
  SecurityClassifications,
  WealthProjectionRequest,
  WealthProjectionResult,
  WealthProjectionSettings,
} from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';

describe('PortfolioApiService', () => {
  let service: PortfolioApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    service = TestBed.inject(PortfolioApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('loads the typed status DTO from the status endpoint', () => {
    const response: ApiStatus = { running: true };
    let actual: ApiStatus | undefined;

    service.getStatus().subscribe((value) => (actual = value));
    http.expectOne('/api/status').flush(response);

    expect(actual).toEqual(response);
  });

  it('posts a read-only wealth projection request to the database workspace analysis endpoint', () => {
    const request: WealthProjectionRequest = { monthlyContribution: 2000, horizonYears: 20,
      annualInflation: 0.02, primaryScenario: 'BASE',
      scenarios: [{ id: 'BASE', returnMode: 'MANUAL', annualReturn: 0.07 }] };
    let actual: WealthProjectionResult | undefined;
    service.getWealthProjection('workspace/1', request).subscribe(value => actual = value);
    const call = http.expectOne('/api/workspaces/workspace%2F1/wealth-projection');
    expect(call.request.method).toBe('POST');
    expect(call.request.body).toEqual(request);
    const response = { valuationDate: '2026-08-10', currentPortfolioValue: { amount: 200000, currency: 'EUR' },
      workspaceCurrency: 'EUR', historicalPerformance: null, monthlyContribution: { amount: 2000, currency: 'EUR' },
      annualInflation: 0.02, horizonYears: 20, primaryScenario: 'BASE', scenarios: [], warnings: [] };
    call.flush(response);
    expect(actual).toEqual(response);
  });

  it('writes projection settings in order and waits for pending saves when reopening the workspace', async () => {
    const url = '/api/workspaces/workspace%2F1/wealth-projection/settings';
    const settings: WealthProjectionSettings = { monthlyContribution: 2000, horizonYears: 20,
      inflationEnabled: false, annualInflationPercent: 2, primaryScenario: 'BASE', realChart: false, scenarios: {} };
    const updated = { ...settings, monthlyContribution: 3500 };

    const first = service.saveWealthProjectionSettings('workspace/1', settings);
    const second = service.saveWealthProjectionSettings('workspace/1', updated);
    let loaded: WealthProjectionSettings | null = null;
    service.getWealthProjectionSettings('workspace/1').subscribe(value => loaded = value);
    const firstPut = http.expectOne({ method: 'PUT', url });
    expect(firstPut.request.body).toEqual(settings);
    http.expectNone(url);

    firstPut.flush(null, { status: 204, statusText: 'No Content' });
    await first;
    const secondPut = http.expectOne({ method: 'PUT', url });
    expect(secondPut.request.body).toEqual(updated);
    http.expectNone(url);

    secondPut.flush(null, { status: 204, statusText: 'No Content' });
    await second;
    http.expectOne({ method: 'GET', url }).flush(updated);
    expect(loaded).toEqual(updated);
  });

  it('loads document metadata without exposing filesystem paths', () => {
    const response = [documentFixture()];
    let actual: PortfolioDocument[] | undefined;

    service.getDocuments().subscribe((value) => (actual = value));
    http.expectOne('/api/documents').flush(response);

    expect(actual).toEqual(response);
    expect(actual?.[0].fileName).toBe('retirement.xml');
  });

  it('uses the session authentication and workspace endpoints', () => {
    const currentUser: AuthenticatedUser = { id: 'user-1', email: 'user@example.test', displayName: 'User',
      accessGranted: true, canViewStatus: false };
    const workspace: WorkspaceInfo = {
      id: 'workspace-1', name: 'Retirement', baseCurrency: 'EUR', dataVersion: 0, version: 0, lastOpenedAt: null,
    };

    service.getCurrentUser().subscribe((value) => expect(value).toEqual(currentUser));
    http.expectOne('/api/auth/me').flush(currentUser);

    service.getWorkspaces().subscribe((value) => expect(value).toEqual([workspace]));
    http.expectOne('/api/workspaces').flush([workspace]);

    const opened = { ...workspace, lastOpenedAt: '2026-11-13T14:45:00Z' };
    service.markWorkspaceOpened('workspace-1').subscribe(value => expect(value).toEqual(opened));
    http.expectOne({ method: 'POST', url: '/api/workspaces/workspace-1/open' }).flush(opened);

    service.deleteWorkspace('workspace-1').subscribe();
    http.expectOne({ method: 'DELETE', url: '/api/workspaces/workspace-1' }).flush(null, { status: 204, statusText: 'No Content' });

    service.logout().subscribe();
    expect(http.expectOne('/api/auth/logout').request.method).toBe('POST');
  });

  it('fetches the system report from the admin API', () => {
    const report: InstanceStatus = {
      inventory: { state: 'WAITING', snapshotAt: null, totals: null, users: [] },
      jobs: [],
      quotes: { activity: [], lastScheduledRunAt: null, issueCount: 0, affectedSecurities: 0, issues: [] },
    };
    service.getInstanceStatus().subscribe(value => expect(value).toEqual(report));
    http.expectOne({ method: 'GET', url: '/api/admin/status' }).flush(report);
  });

  it('creates/imports and reads the database workspace financial foundation', () => {
    service.createWorkspace('New', 'EUR').subscribe();
    const created = http.expectOne('/api/workspaces');
    expect(created.request.body).toEqual({ name: 'New', baseCurrency: 'EUR' });
    created.flush({});

    service.importPortfolio(new File(['x'], 'source.xml'), 'Database copy', '').subscribe();
    const imported = http.expectOne('/api/workspaces/imports');
    expect(imported.request.method).toBe('POST');
    expect(imported.request.body).toBeInstanceOf(FormData);
    imported.flush({});

    service.getDatabaseClient('workspace/1').subscribe();
    http.expectOne('/api/workspaces/workspace%2F1/client').flush({});
    service.getDatabaseAccounts('workspace/1').subscribe();
    http.expectOne('/api/workspaces/workspace%2F1/accounts').flush([]);
    service.getDatabasePortfolios('workspace/1').subscribe();
    http.expectOne('/api/workspaces/workspace%2F1/portfolios').flush([]);
    service.getDatabaseSecurities('workspace/1').subscribe();
    http.expectOne('/api/workspaces/workspace%2F1/securities').flush([]);
    service.getDatabaseTransactions('workspace/1', { type: 'BUY', page: 0, size: 50 }).subscribe();
    const transactions = http.expectOne(candidate => candidate.url === '/api/workspaces/workspace%2F1/transactions');
    expect(transactions.request.params.get('type')).toBe('BUY');
    transactions.flush({ transactions: [], page: 0, size: 50, totalElements: 0, totalPages: 0 });

    service.deleteDatabaseTransactions('workspace/1', ['event-1', 'event-2']).subscribe();
    const deletion = http.expectOne('/api/workspaces/workspace%2F1/transactions');
    expect(deletion.request.method).toBe('DELETE');
    expect(deletion.request.body).toEqual({ transactionIds: ['event-1', 'event-2'] });
    deletion.flush({ deleted: 2, dataVersion: 8 });
  });

  it('uploads a document as multipart form data', () => {
    const file = new File(['portfolio'], 'new.xml', { type: 'application/xml' });
    const response = {
      document: { ...documentFixture(), id: 'new-id', fileName: 'new.xml' },
      validation: { baseCurrency: 'EUR', accountCount: 2, portfolioCount: 1, securityCount: 3, taxonomyCount: 4 },
    };

    service.uploadDocument(file).subscribe((value) => expect(value).toEqual(response));
    const request = http.expectOne('/api/documents');
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toBeInstanceOf(FormData);
    expect(((request.request.body as FormData).get('file') as File).name).toBe('new.xml');
    request.flush(response);
  });

  it('uses explicit document save and reload operations', () => {
    const saveResult = {
      documentId: 'document-1', fileName: 'retirement.xml', saved: true, backupCreated: true,
      backupFileName: 'retirement.xml.bak', savedAt: '2026-08-10T10:05:00Z', dirtyAfterSave: false, error: null,
    };

    service.saveDocument('document-1').subscribe((value) => expect(value).toEqual(saveResult));
    const save = http.expectOne('/api/documents/document-1/save');
    expect(save.request.method).toBe('POST');
    save.flush(saveResult);

    service.reloadDocument('document-1', true).subscribe((value) => expect(value).toEqual(documentFixture()));
    const reload = http.expectOne(
      (candidate) => candidate.url === '/api/documents/document-1/reload' &&
        candidate.params.get('discardChanges') === 'true',
    );
    expect(reload.request.method).toBe('POST');
    reload.flush(documentFixture());
  });

  it('uses document-scoped CSV preview, mapping, confirmation, and cancellation endpoints', () => {
    const preview = { importSessionId: 'session/1', documentId: 'document/1' } as CsvImportPreview;
    const file = new File(['Date,Type'], 'transactions.csv', { type: 'text/csv' });
    service.uploadCsv('document/1', file).subscribe((value) => expect(value).toEqual(preview));
    const upload = http.expectOne('/api/workspaces/document%2F1/imports/csv');
    expect(upload.request.method).toBe('POST');
    expect(upload.request.body).toBeInstanceOf(FormData);
    upload.flush(preview);

    const mapping = { importType: 'account-transaction', delimiter: ',', skipRows: 0, skipTrailingRows: 0,
      accountId: 'account-1', portfolioId: null, columns: [{ columnIndex: 0, targetField: 'date',
        decimalSeparator: null, typeMappings: [] }], identifierSelections: [] };
    service.updateCsvMapping('document/1', 'session/1', mapping).subscribe();
    const mapped = http.expectOne('/api/workspaces/document%2F1/imports/csv/session%2F1/mapping');
    expect(mapped.request.method).toBe('PUT');
    expect(mapped.request.body).toEqual(mapping);
    mapped.flush(preview);

    service.confirmCsvImport('document/1', 'session/1').subscribe();
    const confirm = http.expectOne('/api/workspaces/document%2F1/imports/csv/session%2F1/confirm');
    expect(confirm.request.method).toBe('POST');
    confirm.flush({ imported: 1 });

    service.cancelCsvImport('document/1', 'session/1').subscribe();
    const cancel = http.expectOne('/api/workspaces/document%2F1/imports/csv/session%2F1');
    expect(cancel.request.method).toBe('DELETE');
    cancel.flush(null);
  });

  it('uses the complete document-scoped CSV batch lifecycle', () => {
    const batch = { batchId: 'batch/1', files: [] } as unknown as CsvBatchPreview;
    const file = new File(['Date,Type'], 'cash.csv', { type: 'text/csv' });

    service.createCsvBatch('document/1').subscribe((value) => expect(value).toEqual(batch));
    const create = http.expectOne('/api/workspaces/document%2F1/imports/csv/batches');
    expect(create.request.method).toBe('POST');
    create.flush(batch);

    service.addCsvBatchFile('document/1', 'batch/1', file, 'account/1', 'portfolio/1').subscribe();
    const upload = http.expectOne((candidate) =>
      candidate.url === '/api/workspaces/document%2F1/imports/csv/batches/batch%2F1/files' &&
      candidate.params.get('accountId') === 'account/1' && candidate.params.get('portfolioId') === 'portfolio/1');
    expect(upload.request.body).toBeInstanceOf(FormData);
    upload.flush(batch);

    service.analyzeCsvBatch('document/1', 'batch/1', 3).subscribe();
    const analyze = http.expectOne('/api/workspaces/document%2F1/imports/csv/batches/batch%2F1/analyze');
    expect(analyze.request.body).toEqual({ dateToleranceDays: 3 });
    analyze.flush(batch);

    service.decideCsvBatchTransfer('document/1', 'batch/1', 'candidate/1', 'TRANSFER').subscribe();
    const decision = http.expectOne(
      '/api/workspaces/document%2F1/imports/csv/batches/batch%2F1/transfers/candidate%2F1');
    expect(decision.request.body).toEqual({ decision: 'TRANSFER' });
    decision.flush(batch);

    service.confirmCsvBatch('document/1', 'batch/1').subscribe();
    const confirm = http.expectOne('/api/workspaces/document%2F1/imports/csv/batches/batch%2F1/confirm');
    expect(confirm.request.method).toBe('POST');
    confirm.flush({ transfersImported: 1 });
  });

  it('uses document-scoped persistent CSV profile endpoints', () => {
    const profile = { id: 'profile/1', documentId: 'document/1', name: 'DKB' } as CsvImportProfile;
    service.getCsvProfiles('document/1').subscribe((value) => expect(value).toEqual([profile]));
    http.expectOne('/api/workspaces/document%2F1/import-profiles/csv').flush([profile]);

    service.createCsvProfile('document/1', 'DKB', 'session/1').subscribe();
    const create = http.expectOne('/api/workspaces/document%2F1/import-profiles/csv');
    expect(create.request.body).toEqual({ name: 'DKB', importSessionId: 'session/1' });
    create.flush(profile);

    service.applyCsvProfile('document/1', 'session/1', 'profile/1').subscribe();
    const apply = http.expectOne(
      '/api/workspaces/document%2F1/imports/csv/session%2F1/profile/profile%2F1');
    expect(apply.request.method).toBe('POST');
    apply.flush({ importSessionId: 'session/1' });

    service.updateCsvProfileFromSession('document/1', 'profile/1', 'session/1').subscribe();
    const update = http.expectOne(
      '/api/workspaces/document%2F1/import-profiles/csv/profile%2F1/from-session/session%2F1');
    expect(update.request.method).toBe('PUT');
    update.flush(profile);

    service.deleteCsvProfile('document/1', 'profile/1').subscribe();
    const remove = http.expectOne('/api/workspaces/document%2F1/import-profiles/csv/profile%2F1');
    expect(remove.request.method).toBe('DELETE');
    remove.flush(null);
  });

  it('loads the overview DTO without reshaping financial values', () => {
    const response = overviewFixture();
    let actual: PortfolioOverview | undefined;

    service.getOverview('document-1').subscribe((value) => (actual = value));
    http.expectOne('/api/documents/document-1/overview').flush(response);

    expect(actual).toEqual(response);
    expect(actual?.totalCurrentValue?.amount).toBe(200427.76);
  });

  it('loads typed performance data with explicit reporting dates', () => {
    const response = performanceFixture();
    let actual: PortfolioPerformance | undefined;

    service.getPerformance('document-1', '2025-08-10', '2026-08-10').subscribe((value) => (actual = value));
    const request = http.expectOne(
      (candidate) =>
        candidate.url === '/api/documents/document-1/performance' &&
        candidate.params.get('from') === '2025-08-10' &&
        candidate.params.get('to') === '2026-08-10',
    );
    request.flush(response);

    expect(actual).toEqual(response);
    expect(actual?.timeSeries[1].performance).toBe(0.1234);
  });

  it('reads and patches security metadata with the existing workspace revision', () => {
    const metadata = { name: 'Corrected', isin: 'US0378331005', tickerSymbol: 'AAPL', wkn: null };
    service.getSecurityMetadata('workspace/1', 'security/id').subscribe(value => expect(value.dataVersion).toBe(7));
    http.expectOne('/api/workspaces/workspace%2F1/securities/security%2Fid/metadata')
      .flush({ ...metadata, dataVersion: 7 });
    service.updateSecurityMetadata('workspace/1', 'security/id', 7, metadata).subscribe();
    const request = http.expectOne('/api/workspaces/workspace%2F1/securities/security%2Fid?expectedDataVersion=7');
    expect(request.request.method).toBe('PATCH');
    expect(request.request.body).toEqual(metadata);
    request.flush({ ...metadata, dataVersion: 8 });
  });

  it('uses authenticated workspace routes and the preview revision for merges', () => {
    const body = { otherSecurityId: 'new', ratio: 1, pricePreference: 'OTHER' as const, classificationPreference: 'CURRENT' as const };
    service.getSecurityMergeOptions('workspace/1', 'old/id').subscribe();
    http.expectOne('/api/workspaces/workspace%2F1/securities/old%2Fid/merge').flush([]);
    service.previewSecurityMerge('workspace/1', 'old/id', body).subscribe();
    const preview = http.expectOne('/api/workspaces/workspace%2F1/securities/old%2Fid/merge/preview');
    expect(preview.request.method).toBe('POST');
    expect(preview.request.body).toEqual(body);
    preview.flush({});
    service.mergeSecurities('workspace/1', 'old/id', 7, body).subscribe();
    const merge = http.expectOne('/api/workspaces/workspace%2F1/securities/old%2Fid/merge?expectedDataVersion=7');
    expect(merge.request.method).toBe('POST');
    expect(merge.request.body).toEqual(body);
    merge.flush({});
  });

  it('loads a security detail DTO using the encoded stable id', () => {
    const response = { id: 'security/id', name: 'Example' } as SecurityDetail;
    let actual: SecurityDetail | undefined;

    service.getSecurity('workspace/1', 'security/id', 'MAX').subscribe((value) => (actual = value));
    http.expectOne('/api/workspaces/workspace%2F1/securities/security%2Fid?period=MAX').flush(response);

    expect(actual).toEqual(response);
  });

  it('loads security transactions with optional date filters', () => {
    const response = [{ id: 'transaction-1', type: 'BUY' }] as SecurityTransaction[];
    let actual: SecurityTransaction[] | undefined;

    service
      .getSecurityTransactions('workspace-1', 'security-1', '2024-01-01', '2024-12-31')
      .subscribe((value) => (actual = value));
    const request = http.expectOne(
      (candidate) =>
        candidate.url === '/api/workspaces/workspace-1/securities/security-1/transactions' &&
        candidate.params.get('from') === '2024-01-01' &&
        candidate.params.get('to') === '2024-12-31',
    );
    request.flush(response);

    expect(actual).toEqual(response);
  });

  it('patches canonical target weights with the displayed revision', () => {
    const body = { targets: [{ classificationId: 'classification', weight: 2500 }] };
    service.updateTaxonomyTargets('workspace', 'taxonomy/id', 7, body).subscribe();
    const request = http.expectOne(r => r.url === '/api/workspaces/workspace/taxonomies/taxonomy%2Fid/targets');
    expect(request.request.method).toBe('PATCH');
    expect(request.request.params.get('expectedDataVersion')).toBe('7');
    expect(request.request.body).toEqual(body);
    request.flush({ dataVersion: 8 });
  });

  it('posts a read-only database rebalancing preview using the encoded taxonomy ID', () => {
    const body = { mode: 'INVEST_NEW_MONEY' as const, amount: { currency: 'EUR', amount: 2000 } };
    service.previewDatabaseRebalance('workspace-1', 'taxonomy/id', body).subscribe();
    const request = http.expectOne('/api/workspaces/workspace-1/taxonomies/taxonomy%2Fid/rebalance-preview');
    expect(request.request.method).toBe('POST');
    expect(request.request.body).toEqual(body);
    request.flush({ adjustments: [] });
  });

  it('loads document-scoped taxonomy DTOs and classification details', () => {
    const taxonomies = [{ id: 'taxonomy/id', name: 'Regions' }] as TaxonomyInfo[];
    const detail = { taxonomy: taxonomies[0], root: { id: 'root/id' } } as TaxonomyDetail;
    const classification: ClassificationDetail = {
      id: 'root/id',
      name: 'Root',
      parentId: null,
      unassigned: false,
      currentValue: { amount: 100, currency: 'EUR' },
      percentage: 1,
      targetPercentage: 1,
      contributions: [],
    };

    service.getTaxonomies('document-1').subscribe((value) => expect(value).toEqual(taxonomies));
    http.expectOne('/api/documents/document-1/taxonomies').flush(taxonomies);

    service.getTaxonomy('document-1', 'taxonomy/id').subscribe((value) => expect(value).toEqual(detail));
    http.expectOne('/api/documents/document-1/taxonomies/taxonomy%2Fid').flush(detail);

    service
      .getClassification('document-1', 'taxonomy/id', 'root/id')
      .subscribe((value) => expect(value).toEqual(classification));
    http
      .expectOne(
        '/api/documents/document-1/taxonomies/taxonomy%2Fid/classifications/root%2Fid',
      )
      .flush(classification);

    service.getDatabaseTaxonomies('workspace-1').subscribe((value) => expect(value).toEqual(taxonomies));
    http.expectOne('/api/workspaces/workspace-1/taxonomies').flush(taxonomies);
    service.getDatabaseTaxonomy('workspace-1', 'taxonomy/id').subscribe((value) => expect(value).toEqual(detail));
    http.expectOne('/api/workspaces/workspace-1/taxonomies/taxonomy%2Fid').flush(detail);
    service.getDatabaseClassification('workspace-1', 'taxonomy/id', 'root/id')
      .subscribe((value) => expect(value).toEqual(classification));
    http.expectOne('/api/workspaces/workspace-1/taxonomies/taxonomy%2Fid/classifications/root%2Fid')
      .flush(classification);
  });

  it('uses the automatic-classification coverage and manual-override endpoints', () => {
    const details = { securityId: 'security/1', securityName: 'NVIDIA', taxonomies: [] } as SecurityClassifications;

    service.getClassificationCoverage('workspace/1').subscribe();
    http.expectOne('/api/workspaces/workspace%2F1/classifications/coverage').flush({
      heldSecurities: 0, dimensions: [], statuses: {}, providers: {},
    });

    service.getSecurityClassifications('workspace/1', 'security/1').subscribe(value => expect(value).toEqual(details));
    http.expectOne('/api/workspaces/workspace%2F1/securities/security%2F1/classifications').flush(details);

    service.applySecurityClassificationProposals('workspace/1', 'security/1').subscribe();
    const apply = http.expectOne('/api/workspaces/workspace%2F1/securities/security%2F1/classifications/apply');
    expect(apply.request.method).toBe('POST');
    apply.flush(details);

    service.updateSecurityClassification('workspace/1', 'security/1', 'AUTO_SECTOR', {
      mode: 'MANUAL', assignments: [{ classificationName: 'Industrials', weight: 100 }],
    }).subscribe();
    const manual = http.expectOne('/api/workspaces/workspace%2F1/securities/security%2F1/classifications/AUTO_SECTOR');
    expect(manual.request.method).toBe('PUT');
    expect(manual.request.body).toEqual({ mode: 'MANUAL', assignments: [{ classificationName: 'Industrials', weight: 100 }] });
    manual.flush(details);
  });

  it('loads a paginated global transaction history with encoded filters', () => {
    const response = { transactions: [], page: 1, size: 25, totalElements: 40, totalPages: 2,
      totals: { shares: null, amounts: [], fees: [], taxes: [] } } as TransactionPage;
    service.getTransactions('document/1', {
      from: '2024-01-01', to: '2024-12-31', type: 'DIVIDEND', securityId: 'security/1', page: 1, size: 25,
    }).subscribe((value) => expect(value).toEqual(response));

    const request = http.expectOne((candidate) =>
      candidate.url === '/api/documents/document%2F1/transactions' &&
      candidate.params.get('from') === '2024-01-01' &&
      candidate.params.get('to') === '2024-12-31' &&
      candidate.params.get('type') === 'DIVIDEND' &&
      candidate.params.get('securityId') === 'security/1' &&
      candidate.params.get('page') === '1' && candidate.params.get('size') === '25');
    request.flush(response);
  });

  it('loads reconstructed database overview and performance DTOs', () => {
    const overview = overviewFixture();
    const performance = performanceFixture();

    service.getDatabaseOverview('workspace/1').subscribe(value => expect(value).toEqual(overview));
    http.expectOne('/api/workspaces/workspace%2F1/overview').flush(overview);

    service.getDatabasePerformance('workspace/1', '2026-01-01', '2026-08-10', 'portfolio/1')
      .subscribe(value => expect(value).toEqual(performance));
    const request = http.expectOne(candidate => candidate.url === '/api/workspaces/workspace%2F1/performance'
      && candidate.params.get('from') === '2026-01-01' && candidate.params.get('to') === '2026-08-10'
      && candidate.params.get('portfolioId') === 'portfolio/1');
    request.flush(performance);
  });

  it('sends an optional workspace benchmark without changing the portfolio scope', () => {
    service.getDatabasePerformance('workspace', '2024-01-01', '2024-12-31', 'broker', 'benchmark').subscribe();
    const request = http.expectOne(candidate => candidate.url === '/api/workspaces/workspace/performance');
    expect(request.request.params.get('benchmarkSecurityId')).toBe('benchmark');
    expect(request.request.params.get('portfolioId')).toBe('broker');
    request.flush({});
  });

  it('searches for listings and sends the chosen external symbol separately from workspace securities', () => {
    service.searchBenchmarks('workspace', 'World Fund').subscribe();
    const search = http.expectOne(candidate => candidate.url === '/api/workspaces/workspace/benchmarks/search');
    expect(search.request.params.get('q')).toBe('World Fund');
    search.flush({ listings: [], unavailable: false });

    service.getDatabasePerformance('workspace', '2024-01-01', '2024-12-31', 'broker', undefined, false, 'EUNL.DE', 'PERIOD_START')
      .subscribe();
    const period = http.expectOne(candidate => candidate.url === '/api/workspaces/workspace/performance');
    expect(period.request.params.get('benchmarkSymbol')).toBe('EUNL.DE');
    expect(period.request.params.get('benchmarkBasis')).toBe('PERIOD_START');
    expect(period.request.params.has('benchmarkSecurityId')).toBe(false);
    expect(period.request.params.get('portfolioId')).toBe('broker');
    period.flush({});
  });
  it('loads period results without history and requests annual history independently', () => {
    service.getDatabasePerformance('workspace', '2024-01-01', '2024-12-31', 'broker', undefined, false).subscribe();
    const period = http.expectOne(candidate => candidate.url === '/api/workspaces/workspace/performance');
    expect(period.request.params.get('includeHistory')).toBe('false');
    period.flush({ dataVersion: 3 });
    service.getDatabasePerformanceHistory('workspace', '2024-12-31', 'broker').subscribe();
    const history = http.expectOne(candidate => candidate.url === '/api/workspaces/workspace/performance-history');
    expect(history.request.params.get('to')).toBe('2024-12-31');
    expect(history.request.params.get('portfolioId')).toBe('broker');
    expect(history.request.params.has('benchmarkSecurityId')).toBe(false);
    history.flush({ dataVersion: 3, annualReturns: [], sinceInception: null });
  });

});

function documentFixture(): PortfolioDocument {
  return {
    id: 'document-1',
    name: 'retirement',
    fileName: 'retirement.xml',
    state: 'AVAILABLE',
    loaded: false,
    passwordRequired: false,
    dirty: false,
    dirtySince: null,
    dirtyReason: null,
    lastLoadedAt: null,
    lastSavedAt: null,
    lastModifiedOnDisk: '2026-08-10T10:00:00Z',
    error: null,
  };
}

function overviewFixture(): PortfolioOverview {
  return {
    valuationDate: '2026-08-10',
    baseCurrency: 'EUR',
    totalCurrentValue: { amount: 200427.76, currency: 'EUR' },
    totalCashValue: { amount: 11805.41, currency: 'EUR' },
    totalSecuritiesValue: { amount: 188622.35, currency: 'EUR' },
    accounts: [],
    portfolios: [],
    holdings: [],
  };
}

function performanceFixture(): PortfolioPerformance {
  return {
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
    annualReturns: [],
    sinceInception: null,
  };
}
