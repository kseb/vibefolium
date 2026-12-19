import { HttpClient, HttpParams } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { Observable } from 'rxjs';
import { AccountInfo, PortfolioInfo, SecurityInfo } from './portfolio-api.types';
import { BookingPreview, IncomeReport, PdfPreview, PdfResult, QualityReport, TransactionDraft } from './workspace-features.types';
@Injectable({ providedIn: 'root' })
export class WorkspaceFeatureApi {
  private readonly http = inject(HttpClient);
  private url(id: string): string { return `/api/workspaces/${encodeURIComponent(id)}`; }
  quality(id: string): Observable<QualityReport> { return this.http.get<QualityReport>(`${this.url(id)}/data-quality`); }
  income(id: string, filters: Record<string, string | boolean>): Observable<IncomeReport> {
    let params = new HttpParams();
    for (const [key, value] of Object.entries(filters)) if (value !== '') params = params.set(key, value);
    return this.http.get<IncomeReport>(`${this.url(id)}/income`, { params });
  }
  options(id: string): Observable<{ accounts: AccountInfo[]; portfolios: PortfolioInfo[]; securities: SecurityInfo[] }> {
    return this.http.get<{ accounts: AccountInfo[]; portfolios: PortfolioInfo[]; securities: SecurityInfo[] }>(`${this.url(id)}/booking-options`);
  }
  booking(id: string, transactionId: string): Observable<BookingPreview> {
    return this.http.get<BookingPreview>(`${this.url(id)}/transactions/${encodeURIComponent(transactionId)}/details`);
  }
  preview(id: string, draft: TransactionDraft, transactionId: string | null): Observable<BookingPreview> {
    return this.http.post<BookingPreview>(`${this.url(id)}/transactions/preview`, { transactionId, draft });
  }
  save(id: string, draft: TransactionDraft, transactionId: string | null, expectedDataVersion: number): Observable<{ dataVersion: number }> {
    const options = { params: { expectedDataVersion } };
    return transactionId
      ? this.http.put<{ dataVersion: number }>(`${this.url(id)}/transactions/${encodeURIComponent(transactionId)}`, draft, options)
      : this.http.post<{ dataVersion: number }>(`${this.url(id)}/transactions`, draft, options);
  }
  createEntity(id: string, kind: string, name: string, currency: string, referenceAccountId: string): Observable<{ id: string }> {
    return this.http.post<{ id: string }>(`${this.url(id)}/booking-entities`, { kind, name, currency, referenceAccountId });
  }
  uploadPdf(id: string, files: File[]): Observable<PdfPreview> {
    const body = new FormData(); files.forEach(file => body.append('files', file, file.name));
    return this.http.post<PdfPreview>(`${this.url(id)}/imports/pdf`, body);
  }
  updatePdf(id: string, preview: PdfPreview): Observable<PdfPreview> {
    return this.http.put<PdfPreview>(`${this.url(id)}/imports/pdf/${preview.id}`, {
      accountId: preview.accountId, portfolioId: preview.portfolioId,
      targetAccountId: preview.targetAccountId ?? '', targetPortfolioId: preview.targetPortfolioId ?? '',
      selectedIds: preview.items.filter(item => item.selected).map(item => item.id),
      excludedFiles: preview.files.filter(file => file.excluded).map(file => file.id),
    });
  }
  createPdfEntity(id: string, sessionId: string, request: { kind: string; name: string; currency: string; referenceAccountId: string }): Observable<PdfPreview> {
    return this.http.post<PdfPreview>(`${this.url(id)}/imports/pdf/${sessionId}/entities`, request);
  }
  confirmPdf(id: string, sessionId: string): Observable<PdfResult> {
    return this.http.post<PdfResult>(`${this.url(id)}/imports/pdf/${sessionId}/confirm`, null);
  }
  cancelPdf(id: string, sessionId: string): Observable<void> {
    return this.http.delete<void>(`${this.url(id)}/imports/pdf/${sessionId}`);
  }
}
