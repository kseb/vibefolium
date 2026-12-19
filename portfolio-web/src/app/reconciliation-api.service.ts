import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { AccountInfo, PortfolioInfo, SecurityInfo, CsvColumnMapping, CsvSourceColumn } from './portfolio-api.types';
import { TransactionDraft } from './workspace-features.types';

export interface Source { fileId: string; line: number }
export interface StatementControl { ownerId: string; securityId: string; date: string; expected: string; source: Source }
export interface CorporateAction {
  portfolioId: string; securityId: string; targetSecurityId: string; targetIsin: string; targetName: string;
  date: string; numerator: string; denominator: string; cost: string; quotesAlreadyAdjusted: boolean;
}
export interface ReconciliationAction {
  type: string; source: Source; transactionId?: string; counterpartId?: string; draft?: TransactionDraft;
  control?: StatementControl; corporate?: CorporateAction;
}
export interface FileDecision {
  fileId: string; exclude: boolean; accountId?: string; portfolioId?: string;
  columns?: CsvColumnMapping[]; amountSemantics?: string;
}
export interface SpinOffApproval { source: Source; portfolioId: string }
export interface SpinOff extends SpinOffApproval {
  lines: number[]; portfolioName: string; isin: string; securityName: string; date: string; shares: number;
}
export interface RunDecisions {
  files: FileDecision[]; controls: StatementControl[]; actions: ReconciliationAction[]; approvedSpinOffs?: SpinOffApproval[];
}
export interface ReconciliationFile {
  id: string; name: string; pdf: boolean; hasReadableText: boolean;
  lines: { number: number; text: string; cells?: string[] | null }[];
  csvHeaderLine?: number; lineCount?: number;
}
export interface FileStatus {
  fileId: string; accountId?: string; portfolioId?: string; ai: boolean; aiReviewed?: boolean; issues: string[];
  columns: CsvSourceColumn[];
  holdings?: boolean;
}
export interface BookingMoney { amount: string; currency: string }
export interface BookingAmounts {
  booked: BookingMoney; gross: BookingMoney | null; taxes: BookingMoney; fees: BookingMoney;
}
export interface AmountEditRequest {
  token: string; key: string; booked?: string; taxes?: string; fees?: string; reset: boolean;
}
export interface ReconciliationRow {
  transactionId: string; owner: string; before: TransactionDraft | null; after: TransactionDraft | null;
  source: Source | null; fileName: string | null; ai: boolean;
  beforeAmounts?: BookingAmounts | null; afterAmounts?: BookingAmounts | null; amountEditKey?: string | null;
}
export interface Comparison {
  owner: string; security: string | null; unit: string; date: string; before: number; after: number;
  expected: number | null; remaining: number | null; source: Source | null;
}
export interface BookingReviewRow {
  source: Source; columns: string[]; cells: string[]; bookings: string[];
}
export interface BookingReviewDisclosure {
  token: string; recipient: string; model: string; strongerModel: string | null;
  groups: { id: string; rows: BookingReviewRow[]; conflicting: boolean }[];
  balances: { source: Source; date: string; currency: string; projected: number; expected: number }[];
}
export interface BookingReviewAlternative {
  id: string; omitted: Source; existing: boolean; selected: boolean; comparisons: Comparison[];
}
export interface EvidenceBooking {
  source: Source | null; sourceText: string | null; owner: string | null; booking: TransactionDraft | null;
  amount: BookingMoney | null; existing: boolean;
}
export interface TransferCandidate {
  id: string; withdrawal: EvidenceBooking; deposit: EvidenceBooking; reasons: string[];
  selected: boolean; automatic: boolean; available: boolean;
}
export interface BookingReview {
  findings: { sources: Source[]; interpretation: string; alternatives: BookingReviewAlternative[];
    appliedAutomatically: boolean; bookings: EvidenceBooking[] }[];
  reviewedGroups: number; escalatedGroups: number; failedGroups: number;
  inputTokens: number; outputTokens: number; elapsedMillis: number;
}
export interface Proposal {
  token: string; dataVersion: number; canConfirm: boolean; changes: ReconciliationRow[]; comparisons: Comparison[];
  issues: string[]; suggestedControls: StatementControl[]; suggestedActions: ReconciliationAction[]; spinOffs?: SpinOff[];
  rowResolutions?: { sources: Source[]; reason: string }[];
  reviewAvailable?: boolean;
  review?: BookingReview | null;
  transfers?: TransferCandidate[];
}
export interface RunResult { runId: string; dataVersion: number; changes: number }
export interface ReconciliationRun {
  id: string; expiresAt: string; options: { accounts: AccountInfo[]; portfolios: PortfolioInfo[]; securities: SecurityInfo[] };
  files: ReconciliationFile[]; status: FileStatus[]; decisions: RunDecisions;
  proposal: Proposal | null; result: RunResult | null; amountEdits?: { key: string; source: Source | null }[];
}
export interface AiProvider { enabled: boolean; recipient: string | null }
export interface Disclosure {
  token: string; recipient: string; excerpts: ({ text: string; issue?: string | null } & Source)[];
  owners: { id: string; kind: string; label: string; currency?: string }[];
}
export interface BookingChoice { id: string; draft: TransactionDraft }

@Injectable({ providedIn: 'root' })
export class ReconciliationApi {
  private readonly http = inject(HttpClient);

  private url(workspace: string, run = ''): string {
    const base = `/api/workspaces/${encodeURIComponent(workspace)}/reconciliations`;
    return run ? `${base}/${encodeURIComponent(run)}` : base;
  }

  provider(workspace: string) {
    return this.http.get<AiProvider>(`${this.url(workspace)}/provider`);
  }

  upload(workspace: string, files: File[], mode: 'import' | 'reconcile') {
    const body = new FormData();
    files.forEach(file => body.append('files', file, file.name));
    body.append('mode', mode);
    return this.http.post<ReconciliationRun>(this.url(workspace), body);
  }

  update(workspace: string, id: string, decisions: RunDecisions) {
    return this.http.put<ReconciliationRun>(this.url(workspace, id), decisions);
  }

  editAmounts(workspace: string, id: string, request: AmountEditRequest) {
    return this.http.put<ReconciliationRun>(`${this.url(workspace, id)}/booking-amounts`, request);
  }

  disclosure(workspace: string, id: string) {
    return this.http.post<Disclosure>(`${this.url(workspace, id)}/disclosure`, null);
  }

  analyze(workspace: string, id: string, token: string) {
    return this.http.post<ReconciliationRun>(`${this.url(workspace, id)}/analyze`, { token });
  }

  reviewDisclosure(workspace: string, id: string) {
    return this.http.post<BookingReviewDisclosure>(`${this.url(workspace, id)}/review/disclosure`, null);
  }

  review(workspace: string, id: string, token: string) {
    return this.http.post<ReconciliationRun>(`${this.url(workspace, id)}/review`, { token });
  }

  reviewSelection(workspace: string, id: string, token: string, alternativeId: string, selected: boolean) {
    return this.http.post<ReconciliationRun>(`${this.url(workspace, id)}/review/selection`, { token, alternativeId, selected });
  }

  transferSelection(workspace: string, id: string, token: string, candidateId: string, selected: boolean) {
    return this.http.post<ReconciliationRun>(`${this.url(workspace, id)}/transfer-selection`, { token, candidateId, selected });
  }

  bookings(workspace: string, id: string, ownerId: string, date: string) {
    const params: Record<string, string> = date ? { ownerId, date } : { ownerId };
    return this.http.get<BookingChoice[]>(`${this.url(workspace, id)}/bookings`, { params });
  }

  confirm(workspace: string, id: string, token: string) {
    return this.http.post<RunResult>(`${this.url(workspace, id)}/confirm`, { token });
  }

  cancel(workspace: string, id: string) {
    return this.http.delete<void>(this.url(workspace, id));
  }
}
