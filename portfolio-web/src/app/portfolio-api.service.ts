import { PortfolioPerformanceHistory } from './portfolio-api.types';
import { HttpClient, HttpParams } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { catchError, firstValueFrom, from, Observable, of, switchMap } from 'rxjs';

import { QualityReport } from './workspace-features.types';

import {
  ApiStatus,
  BenchmarkBasis,
  ExternalBenchmarkListing,
  PortfolioDocument,
  PortfolioOverview,
  PortfolioPerformance,
  SecurityDetail,
  MergeSecurityOption,
  SecurityMergePreview,
  SecurityMergeRequest,
  SecurityMergeResult,
  SecurityMetadata,
  SecurityTablePage,
  SecurityTableQuery,
  SecurityTableRow,
  QuoteRefreshSettings,
  SecurityMetadataResult,
  SecurityPeriod,
  SecurityTransaction,
  ClassificationDetail,
  ClassificationCoverage,
  ClassificationResearchDisclosure,
  ClassificationResearchPreview,
  TaxonomyDetail,
  TaxonomyTargetsRequest,
  RebalancePreview,
  RebalancePreviewRequest,
  TaxonomyInfo,
  SecurityClassifications,
  SecurityTaxonomyClassification,
  ManualClassificationRequest,
  AccountInfo,
  PortfolioInfo,
  SecurityInfo,
  TransactionFilters,
  TransactionPage,
  TransactionDeletionResult,
  TransactionSharesCorrectionRequest,
  TransactionSharesCorrectionResult,
  TransactionSharesPreview,
  DocumentSaveResult,
  DocumentUploadResult,
  CsvImportPreview,
  CsvImportResult,
  CsvMappingRequest,
  CsvBatchPreview,
  CsvBatchResult,
  CsvTransferDecision,
  CsvImportProfile,
  CsvProfileUpdateRequest,
  AuthenticatedUser,
  InstanceStatus,
  WorkspaceInfo,
  DatabaseImportResult,
  ClientInfo,
  WealthProjectionRequest,
  WealthProjectionResult,
  WealthProjectionSettings,
} from './portfolio-api.types';

@Injectable({ providedIn: 'root' })
export class PortfolioApiService {
  private readonly http = inject(HttpClient);
  private readonly pendingProjectionSettings = new Map<string, Promise<void>>();

  getStatus(): Observable<ApiStatus> {
    return this.http.get<ApiStatus>('/api/status');
  }

  getCurrentUser(): Observable<AuthenticatedUser> {
    return this.http.get<AuthenticatedUser>('/api/auth/me');
  }

  getInstanceStatus(): Observable<InstanceStatus> {
    return this.http.get<InstanceStatus>('/api/admin/status');
  }

  logout(): Observable<void> {
    return this.http.post<void>('/api/auth/logout', null);
  }

  getWorkspaces(): Observable<WorkspaceInfo[]> {
    return this.http.get<WorkspaceInfo[]>('/api/workspaces');
  }

  getSecurityMergeOptions(workspaceId: string, securityId: string): Observable<MergeSecurityOption[]> {
    return this.http.get<MergeSecurityOption[]>(`${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(securityId)}/merge`);
  }

  previewSecurityMerge(workspaceId: string, securityId: string, request: SecurityMergeRequest): Observable<SecurityMergePreview> {
    return this.http.post<SecurityMergePreview>(`${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(securityId)}/merge/preview`, request);
  }

  mergeSecurities(workspaceId: string, securityId: string, expectedDataVersion: number, request: SecurityMergeRequest): Observable<SecurityMergeResult> {
    return this.http.post<SecurityMergeResult>(`${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(securityId)}/merge`, request,
      { params: { expectedDataVersion } });
  }

  getSecurityMetadata(workspaceId: string, securityId: string): Observable<SecurityMetadataResult> {
    return this.http.get<SecurityMetadataResult>(
      `${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(securityId)}/metadata`);
  }

  updateSecurityMetadata(workspaceId: string, securityId: string, expectedDataVersion: number,
    metadata: SecurityMetadata & QuoteRefreshSettings): Observable<SecurityMetadataResult> {
    return this.http.patch<SecurityMetadataResult>(
      `${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(securityId)}`,
      metadata, { params: { expectedDataVersion } });
  }

  getWorkspace(workspaceId: string): Observable<WorkspaceInfo> {
    return this.http.get<WorkspaceInfo>(`/api/workspaces/${encodeURIComponent(workspaceId)}`);
  }

  markWorkspaceOpened(workspaceId: string): Observable<WorkspaceInfo> {
    return this.http.post<WorkspaceInfo>(`${this.workspaceUrl(workspaceId)}/open`, null);
  }

  deleteWorkspace(workspaceId: string): Observable<void> {
    return this.http.delete<void>(this.workspaceUrl(workspaceId));
  }

  createWorkspace(name: string, baseCurrency: string): Observable<WorkspaceInfo> {
    return this.http.post<WorkspaceInfo>('/api/workspaces', { name, baseCurrency });
  }

  importPortfolio(file: File, name: string, password: string): Observable<DatabaseImportResult> {
    const body = new FormData();
    body.append('file', file, file.name);
    if (name.trim()) body.append('name', name.trim());
    if (password) body.append('password', password);
    return this.http.post<DatabaseImportResult>('/api/workspaces/imports', body);
  }

  exportWorkspaceUrl(workspaceId: string): string {
    return `${this.workspaceUrl(workspaceId)}/export`;
  }

  importDatabaseWorkspace(sourceDocumentId: string, name: string): Observable<DatabaseImportResult> {
    return this.http.post<DatabaseImportResult>('/api/workspaces/database-imports', { sourceDocumentId, name });
  }

  getDatabaseClient(workspaceId: string): Observable<ClientInfo> {
    return this.http.get<ClientInfo>(`${this.workspaceUrl(workspaceId)}/client`);
  }

  getDatabaseAccounts(workspaceId: string): Observable<AccountInfo[]> {
    return this.http.get<AccountInfo[]>(`${this.workspaceUrl(workspaceId)}/accounts`);
  }

  getDatabasePortfolios(workspaceId: string): Observable<PortfolioInfo[]> {
    return this.http.get<PortfolioInfo[]>(`${this.workspaceUrl(workspaceId)}/portfolios`);
  }

  getDatabaseSecurities(workspaceId: string): Observable<SecurityInfo[]> {
    return this.http.get<SecurityInfo[]>(`${this.workspaceUrl(workspaceId)}/securities`);
  }

  getDatabaseSecurityTable(workspaceId: string, mode: 'holdings' | 'securities',
    query: SecurityTableQuery): Observable<SecurityTablePage<SecurityTableRow>> {
    const path = mode === 'holdings' ? 'holdings' : 'security-list';
    return this.http.get<SecurityTablePage<SecurityTableRow>>(`${this.workspaceUrl(workspaceId)}/${path}`,
      { params: { ...query } });
  }

  getDatabaseTransactions(workspaceId: string, filters: TransactionFilters = {}): Observable<TransactionPage> {
    let params = new HttpParams();
    Object.entries(filters).forEach(([name, value]) => {
      if (value !== undefined && value !== '') params = params.set(name, String(value));
    });
    return this.http.get<TransactionPage>(`${this.workspaceUrl(workspaceId)}/transactions`, { params });
  }

  deleteDatabaseTransactions(workspaceId: string, transactionIds: string[]): Observable<TransactionDeletionResult> {
    return this.http.delete<TransactionDeletionResult>(`${this.workspaceUrl(workspaceId)}/transactions`, {
      body: { transactionIds },
    });
  }

  previewTransactionShares(workspaceId: string, transactionId: string, shares: number): Observable<TransactionSharesPreview> {
    return this.http.post<TransactionSharesPreview>(
      `${this.workspaceUrl(workspaceId)}/transactions/${encodeURIComponent(transactionId)}/shares-preview`,
      { shares },
    );
  }

  correctTransactionShares(workspaceId: string, transactionId: string, expectedDataVersion: number,
    request: TransactionSharesCorrectionRequest): Observable<TransactionSharesCorrectionResult> {
    return this.http.patch<TransactionSharesCorrectionResult>(
      `${this.workspaceUrl(workspaceId)}/transactions/${encodeURIComponent(transactionId)}/shares`,
      request, { params: { expectedDataVersion } });
  }

  getDatabaseOverview(workspaceId: string, includeHoldings = true): Observable<PortfolioOverview> {
    return this.http.get<PortfolioOverview>(`${this.workspaceUrl(workspaceId)}/overview`,
      includeHoldings ? {} : { params: { includeHoldings: false } });
  }

  getDataQuality(workspaceId: string): Observable<QualityReport> {
    return this.http.get<QualityReport>(`${this.workspaceUrl(workspaceId)}/data-quality`);
  }
  getAnalysisOptions(workspaceId: string): Observable<{ accounts: AccountInfo[]; portfolios: PortfolioInfo[]; securities: SecurityInfo[] }> {
    return this.http.get<{ accounts: AccountInfo[]; portfolios: PortfolioInfo[]; securities: SecurityInfo[] }>(`${this.workspaceUrl(workspaceId)}/booking-options`);
  }
  searchBenchmarks(workspaceId: string, query: string): Observable<{
    listings: ExternalBenchmarkListing[]; unavailable: boolean;
  }> {
    return this.http.get<{ listings: ExternalBenchmarkListing[]; unavailable: boolean }>(
      `${this.workspaceUrl(workspaceId)}/benchmarks/search`, { params: { q: query } },
    );
  }
  getDatabasePerformance(
    workspaceId: string,
    from: string,
    to: string,
    portfolioId?: string,
    benchmarkSecurityId?: string,
    includeHistory = true,
    benchmarkSymbol?: string,
    benchmarkBasis?: BenchmarkBasis,
  ): Observable<PortfolioPerformance> {
    let params = new HttpParams().set('from', from).set('to', to);
    if (portfolioId !== undefined && portfolioId !== '') {
      params = params.set('portfolioId', portfolioId);
    }
    if (benchmarkSecurityId) params = params.set('benchmarkSecurityId', benchmarkSecurityId);
    if (benchmarkSymbol) params = params.set('benchmarkSymbol', benchmarkSymbol);
    if (benchmarkBasis) params = params.set('benchmarkBasis', benchmarkBasis);
    if (!includeHistory) params = params.set('includeHistory', false);
    return this.http.get<PortfolioPerformance>(`${this.workspaceUrl(workspaceId)}/performance`, { params });
  }

  getDatabasePerformanceHistory(workspaceId: string, to: string, portfolioId?: string): Observable<PortfolioPerformanceHistory> {
    let params = new HttpParams().set('to', to);
    if (portfolioId) params = params.set('portfolioId', portfolioId);
    return this.http.get<PortfolioPerformanceHistory>(`${this.workspaceUrl(workspaceId)}/performance-history`, { params });
  }

  getWealthProjection(workspaceId: string, request: WealthProjectionRequest): Observable<WealthProjectionResult> {
    return this.http.post<WealthProjectionResult>(`${this.workspaceUrl(workspaceId)}/wealth-projection`, request);
  }

  getWealthProjectionSettings(workspaceId: string): Observable<WealthProjectionSettings | null> {
    const settings = this.http.get<WealthProjectionSettings | null>(`${this.workspaceUrl(workspaceId)}/wealth-projection/settings`);
    const pending = this.pendingProjectionSettings.get(workspaceId);
    return pending ? from(pending).pipe(catchError(() => of(undefined)), switchMap(() => settings)) : settings;
  }

  async saveWealthProjectionSettings(workspaceId: string, settings: WealthProjectionSettings): Promise<void> {
    // Keep writes ordered across navigation, even if the component that submitted them is destroyed.
    const previous = this.pendingProjectionSettings.get(workspaceId);
    const request = this.http.put<void>(`${this.workspaceUrl(workspaceId)}/wealth-projection/settings`, settings);
    const send = () => firstValueFrom(request);
    const write = previous ? previous.then(send, send) : send();
    this.pendingProjectionSettings.set(workspaceId, write);
    try {
      await write;
    } finally {
      if (this.pendingProjectionSettings.get(workspaceId) === write) this.pendingProjectionSettings.delete(workspaceId);
    }
  }

  getDatabaseTaxonomies(workspaceId: string): Observable<TaxonomyInfo[]> {
    return this.http.get<TaxonomyInfo[]>(`${this.workspaceUrl(workspaceId)}/taxonomies`);
  }

  deleteDatabaseTaxonomy(workspaceId: string, taxonomyId: string, expectedDataVersion: number): Observable<void> {
    return this.http.delete<void>(`${this.workspaceUrl(workspaceId)}/taxonomies/${encodeURIComponent(taxonomyId)}`,
      { params: { expectedDataVersion } });
  }

  updateTaxonomyTargets(workspaceId: string, taxonomyId: string, expectedDataVersion: number, request: TaxonomyTargetsRequest): Observable<{ dataVersion: number }> {
    return this.http.patch<{ dataVersion: number }>(`${this.workspaceUrl(workspaceId)}/taxonomies/${encodeURIComponent(taxonomyId)}/targets`, request,
      { params: { expectedDataVersion } });
  }

  previewDatabaseRebalance(workspaceId: string, taxonomyId: string, request: RebalancePreviewRequest): Observable<RebalancePreview> {
    return this.http.post<RebalancePreview>(`${this.workspaceUrl(workspaceId)}/taxonomies/${encodeURIComponent(taxonomyId)}/rebalance-preview`, request);
  }

  getDatabaseTaxonomy(workspaceId: string, taxonomyId: string): Observable<TaxonomyDetail> {
    return this.http.get<TaxonomyDetail>(
      `${this.workspaceUrl(workspaceId)}/taxonomies/${encodeURIComponent(taxonomyId)}`,
    );
  }

  getDatabaseClassification(
    workspaceId: string,
    taxonomyId: string,
    classificationId: string,
  ): Observable<ClassificationDetail> {
    return this.http.get<ClassificationDetail>(
      `${this.workspaceUrl(workspaceId)}/taxonomies/${encodeURIComponent(taxonomyId)}/classifications/${encodeURIComponent(classificationId)}`,
    );
  }

  getClassificationCoverage(workspaceId: string): Observable<ClassificationCoverage> {
    return this.http.get<ClassificationCoverage>(`${this.workspaceUrl(workspaceId)}/classifications/coverage`);
  }

  getSecurityClassifications(workspaceId: string, securityId: string): Observable<SecurityClassifications> {
    return this.http.get<SecurityClassifications>(`${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(securityId)}/classifications`);
  }

  researchSecurityClassifications(workspaceId: string, securityId: string,
    disclosure: ClassificationResearchDisclosure & { taxonomyKey?: SecurityTaxonomyClassification['taxonomyKey'] }): Observable<ClassificationResearchPreview> {
    return this.http.post<ClassificationResearchPreview>(
      `${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(securityId)}/classifications/ai-research`, disclosure);
  }

  applyClassificationResearch(workspaceId: string, securityId: string, token: string): Observable<SecurityClassifications> {
    return this.http.post<SecurityClassifications>(
      `${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(securityId)}/classifications/ai-research/apply`, { token });
  }

  applySecurityClassificationProposals(workspaceId: string, securityId: string): Observable<SecurityClassifications> {
    return this.http.post<SecurityClassifications>(`${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(securityId)}/classifications/apply`, null);
  }

  updateSecurityClassification(workspaceId: string, securityId: string, taxonomyKey: string,
    request: ManualClassificationRequest): Observable<SecurityClassifications> {
    return this.http.put<SecurityClassifications>(
      `${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(securityId)}/classifications/${encodeURIComponent(taxonomyKey)}`,
      request,
    );
  }

  getDocuments(): Observable<PortfolioDocument[]> {
    return this.http.get<PortfolioDocument[]>('/api/documents');
  }

  getDocument(documentId: string): Observable<PortfolioDocument> {
    return this.http.get<PortfolioDocument>(`${this.documentUrl(documentId)}`);
  }

  uploadDocument(file: File): Observable<DocumentUploadResult> {
    const body = new FormData();
    body.append('file', file, file.name);
    return this.http.post<DocumentUploadResult>('/api/documents', body);
  }

  saveDocument(documentId: string): Observable<DocumentSaveResult> {
    return this.http.post<DocumentSaveResult>(`${this.documentUrl(documentId)}/save`, null);
  }

  uploadCsv(documentId: string, file: File): Observable<CsvImportPreview> {
    const body = new FormData();
    body.append('file', file, file.name);
    return this.http.post<CsvImportPreview>(`${this.workspaceUrl(documentId)}/imports/csv`, body);
  }

  updateCsvMapping(
    documentId: string,
    sessionId: string,
    mapping: CsvMappingRequest,
  ): Observable<CsvImportPreview> {
    return this.http.put<CsvImportPreview>(
      `${this.workspaceUrl(documentId)}/imports/csv/${encodeURIComponent(sessionId)}/mapping`,
      mapping,
    );
  }

  createCsvAccount(workspaceId: string, sessionId: string, request: {
    name: string; currency: string; openingBalance: number | null; openingBalanceDate: string | null;
  }): Observable<CsvImportPreview> {
    return this.http.post<CsvImportPreview>(
      `${this.workspaceUrl(workspaceId)}/imports/csv/${encodeURIComponent(sessionId)}/accounts`, request);
  }

  createCsvPortfolio(workspaceId: string, sessionId: string, request: {
    name: string; referenceAccountId: string;
  }): Observable<CsvImportPreview> {
    return this.http.post<CsvImportPreview>(
      `${this.workspaceUrl(workspaceId)}/imports/csv/${encodeURIComponent(sessionId)}/portfolios`, request);
  }

  confirmCsvImport(documentId: string, sessionId: string): Observable<CsvImportResult> {
    return this.http.post<CsvImportResult>(
      `${this.workspaceUrl(documentId)}/imports/csv/${encodeURIComponent(sessionId)}/confirm`,
      null,
    );
  }

  cancelCsvImport(documentId: string, sessionId: string): Observable<void> {
    return this.http.delete<void>(
      `${this.workspaceUrl(documentId)}/imports/csv/${encodeURIComponent(sessionId)}`,
    );
  }

  getCsvProfiles(documentId: string): Observable<CsvImportProfile[]> {
    return this.http.get<CsvImportProfile[]>(`${this.workspaceUrl(documentId)}/import-profiles/csv`);
  }

  createCsvProfile(documentId: string, name: string, sessionId: string): Observable<CsvImportProfile> {
    return this.http.post<CsvImportProfile>(`${this.workspaceUrl(documentId)}/import-profiles/csv`,
      { name, importSessionId: sessionId });
  }

  updateCsvProfile(documentId: string, profileId: string,
    profile: CsvProfileUpdateRequest): Observable<CsvImportProfile> {
    return this.http.put<CsvImportProfile>(
      `${this.workspaceUrl(documentId)}/import-profiles/csv/${encodeURIComponent(profileId)}`, profile);
  }

  updateCsvProfileFromSession(documentId: string, profileId: string, sessionId: string,
    name?: string): Observable<CsvImportProfile> {
    let params = new HttpParams();
    if (name) params = params.set('name', name);
    return this.http.put<CsvImportProfile>(
      `${this.workspaceUrl(documentId)}/import-profiles/csv/${encodeURIComponent(profileId)}` +
      `/from-session/${encodeURIComponent(sessionId)}`, null, { params });
  }

  deleteCsvProfile(documentId: string, profileId: string): Observable<void> {
    return this.http.delete<void>(
      `${this.workspaceUrl(documentId)}/import-profiles/csv/${encodeURIComponent(profileId)}`);
  }

  applyCsvProfile(documentId: string, sessionId: string, profileId: string): Observable<CsvImportPreview> {
    return this.http.post<CsvImportPreview>(
      `${this.workspaceUrl(documentId)}/imports/csv/${encodeURIComponent(sessionId)}` +
      `/profile/${encodeURIComponent(profileId)}`, null);
  }

  createCsvBatch(documentId: string): Observable<CsvBatchPreview> {
    return this.http.post<CsvBatchPreview>(`${this.workspaceUrl(documentId)}/imports/csv/batches`, null);
  }

  createCsvBatchAccount(workspaceId: string, batchId: string, request: {
    name: string; currency: string; openingBalance: number | null; openingBalanceDate: string | null;
  }): Observable<CsvBatchPreview> {
    return this.http.post<CsvBatchPreview>(
      `${this.workspaceUrl(workspaceId)}/imports/csv/batches/${encodeURIComponent(batchId)}/accounts`, request);
  }

  createCsvBatchPortfolio(workspaceId: string, batchId: string, request: {
    name: string; referenceAccountId: string;
  }): Observable<CsvBatchPreview> {
    return this.http.post<CsvBatchPreview>(
      `${this.workspaceUrl(workspaceId)}/imports/csv/batches/${encodeURIComponent(batchId)}/portfolios`, request);
  }

  addCsvBatchFile(
    documentId: string,
    batchId: string,
    file: File,
    accountId: string,
    portfolioId?: string | null,
  ): Observable<CsvBatchPreview> {
    const body = new FormData();
    body.append('file', file, file.name);
    let params = new HttpParams();
    if (accountId) params = params.set('accountId', accountId);
    if (portfolioId) params = params.set('portfolioId', portfolioId);
    return this.http.post<CsvBatchPreview>(
      `${this.workspaceUrl(documentId)}/imports/csv/batches/${encodeURIComponent(batchId)}/files`,
      body,
      { params },
    );
  }

  updateCsvBatchFile(
    documentId: string,
    batchId: string,
    sessionId: string,
    mapping: CsvMappingRequest,
  ): Observable<CsvBatchPreview> {
    return this.http.put<CsvBatchPreview>(
      `${this.workspaceUrl(documentId)}/imports/csv/batches/${encodeURIComponent(batchId)}/files/${encodeURIComponent(sessionId)}/mapping`,
      mapping,
    );
  }

  removeCsvBatchFile(documentId: string, batchId: string, sessionId: string): Observable<CsvBatchPreview> {
    return this.http.delete<CsvBatchPreview>(
      `${this.workspaceUrl(documentId)}/imports/csv/batches/${encodeURIComponent(batchId)}/files/${encodeURIComponent(sessionId)}`,
    );
  }

  analyzeCsvBatch(documentId: string, batchId: string, dateToleranceDays: number): Observable<CsvBatchPreview> {
    return this.http.post<CsvBatchPreview>(
      `${this.workspaceUrl(documentId)}/imports/csv/batches/${encodeURIComponent(batchId)}/analyze`,
      { dateToleranceDays },
    );
  }

  decideCsvBatchTransfer(
    documentId: string,
    batchId: string,
    candidateId: string,
    decision: CsvTransferDecision,
  ): Observable<CsvBatchPreview> {
    return this.http.put<CsvBatchPreview>(
      `${this.workspaceUrl(documentId)}/imports/csv/batches/${encodeURIComponent(batchId)}/transfers/${encodeURIComponent(candidateId)}`,
      { decision },
    );
  }

  confirmCsvBatch(documentId: string, batchId: string): Observable<CsvBatchResult> {
    return this.http.post<CsvBatchResult>(
      `${this.workspaceUrl(documentId)}/imports/csv/batches/${encodeURIComponent(batchId)}/confirm`, null,
    );
  }

  cancelCsvBatch(documentId: string, batchId: string): Observable<void> {
    return this.http.delete<void>(
      `${this.workspaceUrl(documentId)}/imports/csv/batches/${encodeURIComponent(batchId)}`,
    );
  }

  applyCsvBatchProfile(documentId: string, batchId: string, sessionId: string,
    profileId: string): Observable<CsvBatchPreview> {
    return this.http.post<CsvBatchPreview>(
      `${this.workspaceUrl(documentId)}/imports/csv/batches/${encodeURIComponent(batchId)}` +
      `/files/${encodeURIComponent(sessionId)}/profile/${encodeURIComponent(profileId)}`, null);
  }

  reloadDocument(documentId: string, discardChanges = false): Observable<PortfolioDocument> {
    const params = new HttpParams().set('discardChanges', discardChanges);
    return this.http.post<PortfolioDocument>(`${this.documentUrl(documentId)}/reload`, null, { params });
  }

  getOverview(documentId: string): Observable<PortfolioOverview> {
    return this.http.get<PortfolioOverview>(`${this.documentUrl(documentId)}/overview`);
  }

  getAccounts(documentId: string): Observable<AccountInfo[]> {
    return this.http.get<AccountInfo[]>(`${this.documentUrl(documentId)}/accounts`);
  }

  getPortfolios(documentId: string): Observable<PortfolioInfo[]> {
    return this.http.get<PortfolioInfo[]>(`${this.documentUrl(documentId)}/portfolios`);
  }

  getSecurities(documentId: string): Observable<SecurityInfo[]> {
    return this.http.get<SecurityInfo[]>(`${this.documentUrl(documentId)}/securities`);
  }

  getTransactions(documentId: string, filters: TransactionFilters = {}): Observable<TransactionPage> {
    let params = new HttpParams();
    Object.entries(filters).forEach(([name, value]) => {
      if (value !== undefined && value !== '') params = params.set(name, String(value));
    });
    return this.http.get<TransactionPage>(`${this.documentUrl(documentId)}/transactions`, { params });
  }

  getPerformance(documentId: string, from: string, to: string): Observable<PortfolioPerformance> {
    const params = new HttpParams().set('from', from).set('to', to);
    return this.http.get<PortfolioPerformance>(`${this.documentUrl(documentId)}/performance`, { params });
  }

  getSecurity(workspaceId: string, id: string, period: SecurityPeriod = '1Y'): Observable<SecurityDetail> {
    return this.http.get<SecurityDetail>(
      `${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(id)}`,
      { params: new HttpParams().set('period', period) },
    );
  }

  getSecurityTransactions(
    workspaceId: string,
    id: string,
    from?: string,
    to?: string,
  ): Observable<SecurityTransaction[]> {
    let params = new HttpParams();
    if (from !== undefined) params = params.set('from', from);
    if (to !== undefined) params = params.set('to', to);
    return this.http.get<SecurityTransaction[]>(
      `${this.workspaceUrl(workspaceId)}/securities/${encodeURIComponent(id)}/transactions`,
      { params },
    );
  }

  getTaxonomies(documentId: string): Observable<TaxonomyInfo[]> {
    return this.http.get<TaxonomyInfo[]>(`${this.documentUrl(documentId)}/taxonomies`);
  }

  getTaxonomy(documentId: string, taxonomyId: string): Observable<TaxonomyDetail> {
    return this.http.get<TaxonomyDetail>(
      `${this.documentUrl(documentId)}/taxonomies/${encodeURIComponent(taxonomyId)}`,
    );
  }

  getClassification(
    documentId: string,
    taxonomyId: string,
    classificationId: string,
  ): Observable<ClassificationDetail> {
    return this.http.get<ClassificationDetail>(
      `${this.documentUrl(documentId)}/taxonomies/${encodeURIComponent(taxonomyId)}/classifications/${encodeURIComponent(classificationId)}`,
    );
  }

  private documentUrl(documentId: string): string {
    return `/api/documents/${encodeURIComponent(documentId)}`;
  }

  private workspaceUrl(workspaceId: string): string {
    return `/api/workspaces/${encodeURIComponent(workspaceId)}`;
  }
}
