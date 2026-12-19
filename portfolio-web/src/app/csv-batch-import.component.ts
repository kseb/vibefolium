import { FileDropzoneComponent } from './file-dropzone.component';
import { Subscription, concatMap, from, of, tap } from 'rxjs';
import { PreviewPageComponent } from './preview-page.component';
import { UiCodePipe } from './ui-code.pipe';
import { UiMoneyPipe } from './ui-money.pipe';
import { UiErrorComponent } from './ui-error.component';
import { UiDatePipe } from './ui-date.pipe';
import { UI_PRIMITIVES } from './ui-primitives';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, OnDestroy, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';

import { PortfolioApiService } from './portfolio-api.service';
import {
  CsvAmountSemantics,
  CsvBatchFile,
  CsvBatchPreview,
  CsvBatchResult,
  CsvImportPreview,
  CsvImportProfile,
  CsvMappingRequest,
  CsvNormalizedItem,
  CsvSecurityIdentifierFinding,
  CsvSecurityCorrelation,
  CsvSourceColumn,
  CsvTransferCandidate,
  CsvTransferDecision,
} from './portfolio-api.types';

type BatchState = 'starting' | 'editing' | 'working' | 'confirming' | 'result' | 'error';

@Component({
  selector: 'app-csv-batch-import',
  imports: [FileDropzoneComponent, PreviewPageComponent, UiCodePipe, UiMoneyPipe, UiErrorComponent, UiDatePipe, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, FormsModule, RouterLink],
  templateUrl: './csv-batch-import.component.html',
  styleUrl: './csv-batch-import.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CsvBatchImportComponent implements OnDestroy {
  private readonly api = inject(PortfolioApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  readonly documentId = this.route.snapshot.paramMap.get('documentId') ?? '';
  readonly state = signal<BatchState>('starting');
  readonly batch = signal<CsvBatchPreview | null>(null);
  readonly result = signal<CsvBatchResult | null>(null);
  readonly selectedFiles = signal<File[]>([]);
  readonly error = signal<string | null>(null);
  readonly profiles = signal<CsvImportProfile[]>([]);
  readonly selectedProfileId = signal('');
  readonly fileProfiles = signal<Record<string, string>>({});
  readonly newAccountName = signal('');
  readonly newAccountCurrency = signal('EUR');
  readonly openingBalance = signal<number | null>(null);
  readonly openingBalanceDate = signal('');
  readonly newPortfolioName = signal('');
  readonly newPortfolioAccountId = signal('');

  readonly mappingPending = signal(false);
  private readonly mappingDrafts = new Map<string, CsvImportPreview>();
  private readonly mappingQueue = new Set<string>();
  private readonly mappingFailures = new Map<string, string>();
  private readonly mappingSubscriptions = new Subscription();
  private mappingInFlight = false;
  private mappingStopped = false;

  constructor() {
    this.reloadProfiles();
    this.api.createCsvBatch(this.documentId).subscribe({
      next: (batch) => this.accept(batch),
      error: (error) => this.fail(error, 'The CSV batch could not be started.'),
    });
  }

  chooseAddProfile(profileId: string): void {
    this.selectedProfileId.set(profileId);
  }

  selectedAddProfile(): CsvImportProfile | undefined {
    return this.profiles().find((profile) => profile.id === this.selectedProfileId());
  }

  profileName(profileId: string | null): string {
    return this.profiles().find((profile) => profile.id === profileId)?.name ?? 'Profile';
  }

  addFile(): void {
    if (this.mappingPending()) return;
    if (this.state() === 'working') return;
    const batch = this.batch();
    const files = [...this.selectedFiles()];
    if (!batch || !files.length) {
      this.error.set('Choose a CSV file.');
      return;
    }
    const profileId = this.selectedProfileId();
    this.error.set(null);
    this.state.set('working');
    from(files).pipe(
      concatMap(file => this.api.addCsvBatchFile(this.documentId, batch.batchId, file, '', null).pipe(
        tap(updated => {
          this.batch.set(updated);
          this.selectedFiles.update(pending => pending.filter(candidate => candidate !== file));
        }),
        concatMap(updated => {
          const added = updated.files.at(-1);
          if (profileId && added) {
            return this.api.applyCsvBatchProfile(this.documentId, updated.batchId, added.importSessionId, profileId).pipe(
              tap(() => this.fileProfiles.update(values => ({ ...values, [added.importSessionId]: profileId }))),
            );
          }
          const detected = added?.preview.profileDetection?.selectedProfileId;
          if (detected && added)
            this.fileProfiles.update(values => ({ ...values, [added.importSessionId]: detected }));
          return of(updated);
        }),
        tap(updated => this.batch.set(updated)),
      )),
    ).subscribe({
      complete: () => { this.resetAddForm(); this.state.set('editing'); },
      error: error => this.failEditing(error, 'The CSV file could not be analyzed.'),
    });
  }

  createAccount(): void {
    if (this.mappingPending()) return;
    const batch = this.batch();
    if (!batch || !this.newAccountName().trim() || !/^[A-Z]{3}$/.test(this.newAccountCurrency())) {
      this.error.set('Enter an account name and a three-letter currency.'); return;
    }
    if (this.openingBalance() && !this.openingBalanceDate()) {
      this.error.set('Choose “Opening balance as of” for a non-zero opening balance.'); return;
    }
    this.state.set('working');
    this.api.createCsvBatchAccount(this.documentId, batch.batchId, {
      name: this.newAccountName().trim(), currency: this.newAccountCurrency(),
      openingBalance: this.openingBalance(), openingBalanceDate: this.openingBalanceDate() || null,
    }).subscribe({ next: updated => { this.accept(updated); },
      error: error => this.failEditing(error, 'The account could not be created for this batch.') });
  }

  createPortfolio(): void {
    if (this.mappingPending()) return;
    const batch = this.batch();
    if (!batch || !this.newPortfolioName().trim() || !this.newPortfolioAccountId()) {
      this.error.set('Enter a portfolio name and select its reference account.'); return;
    }
    this.state.set('working');
    this.api.createCsvBatchPortfolio(this.documentId, batch.batchId, {
      name: this.newPortfolioName().trim(), referenceAccountId: this.newPortfolioAccountId(),
    }).subscribe({ next: updated => { this.accept(updated); },
      error: error => this.failEditing(error, 'The portfolio could not be created for this batch.') });
  }

  applyFileProfile(file: CsvBatchFile, profileId: string): void {
    if (this.mappingPending()) return;
    const batch = this.batch();
    if (!batch || !profileId) {
      this.fileProfiles.update((values) => ({ ...values, [file.importSessionId]: '' }));
      return;
    }
    this.state.set('working');
    this.api.applyCsvBatchProfile(this.documentId, batch.batchId, file.importSessionId, profileId).subscribe({
      next: (updated) => {
        this.fileProfiles.update((values) => ({ ...values, [file.importSessionId]: profileId }));
        this.accept(updated);
      },
      error: (error) => this.failEditing(error, 'The profile is incompatible with this CSV file.'),
    });
  }

  applyDetectedCandidate(file: CsvBatchFile, profileId: string): void {
    this.applyFileProfile(file, profileId);
  }

  saveFileProfile(file: CsvBatchFile): void {
    if (this.mappingPending()) return;
    const name = window.prompt('Profile name')?.trim();
    if (!name) return;
    this.api.createCsvProfile(this.documentId, name, file.importSessionId).subscribe({
      next: (profile) => {
        this.fileProfiles.update((values) => ({ ...values, [file.importSessionId]: profile.id }));
        this.reloadProfiles();
      },
      error: (error) => this.failEditing(error, 'The profile could not be saved.'),
    });
  }

  updateFileProfile(file: CsvBatchFile): void {
    if (this.mappingPending()) return;
    const profileId = this.fileProfiles()[file.importSessionId];
    if (!profileId) return;
    this.api.updateCsvProfileFromSession(this.documentId, profileId, file.importSessionId).subscribe({
      next: () => this.reloadProfiles(),
      error: (error) => this.failEditing(error, 'The profile could not be updated.'),
    });
  }

  updateFileSelection(file: CsvBatchFile, field: 'importType' | 'delimiter' | 'accountId' | 'portfolioId',
    selected: string): void {
    const value = selected || null;
    this.updatePreview(file.importSessionId, { ...this.currentPreview(file), [field]: value });
  }

  fixedMapping(preview: CsvImportPreview): boolean {
    return preview.modes.some(mode => mode.code === preview.importType && mode.fixedMapping);
  }

  updateFileSemantics(file: CsvBatchFile, value: CsvAmountSemantics): void {
    this.updatePreview(file.importSessionId, { ...this.currentPreview(file), amountSemantics: value,
      amountDetection: { status: 'UNVERIFIED', detectedSemantics: null,
        ...this.currentPreview(file).amountDetection, explicitSelection: true, evidence: this.currentPreview(file).amountDetection?.evidence ?? [] } });
  }

  updateSkipRows(file: CsvBatchFile, event: Event): void {
    const skipRows = (event.target as HTMLInputElement).valueAsNumber;
    if (!Number.isInteger(skipRows) || skipRows < 0) {
      this.error.set('Ignore rows at beginning must be a whole number of zero or greater.');
      return;
    }
    this.updatePreview(file.importSessionId, { ...this.currentPreview(file), skipRows });
  }

  updateSkipTrailingRows(file: CsvBatchFile, event: Event): void {
    const skipTrailingRows = (event.target as HTMLInputElement).valueAsNumber;
    if (!Number.isInteger(skipTrailingRows) || skipTrailingRows < 0) {
      this.error.set('Ignore rows at end must be a whole number of zero or greater.');
      return;
    }
    this.updatePreview(file.importSessionId, { ...this.currentPreview(file), skipTrailingRows });
  }

  updateColumn(file: CsvBatchFile, columnIndex: number, selected: string): void {
    const targetField = selected || null;
    const preview = this.currentPreview(file);
    this.updatePreview(file.importSessionId, {
      ...preview,
      sourceColumns: preview.sourceColumns.map((column) => column.columnIndex === columnIndex
        ? this.configureColumn(preview, column, targetField) : column),
    });
  }

  updateDecimal(file: CsvBatchFile, columnIndex: number, decimalSeparator: ',' | '.'): void {
    this.updateColumnValue(file.importSessionId, columnIndex, (column) => ({ ...column, decimalSeparator }));
  }

  updateType(file: CsvBatchFile, columnIndex: number, targetType: string, event: Event): void {
    const csvValue = (event.target as HTMLInputElement).value;
    this.updateColumnValue(file.importSessionId, columnIndex, (column) => ({
      ...column,
      typeMappings: column.typeMappings.map((mapping) => mapping.targetType === targetType
        ? { ...mapping, csvValue } : mapping),
    }));
  }

  updateExactType(file: CsvBatchFile, columnIndex: number, sourceValue: string, targetType: string): void {
    this.updateColumnValue(file.importSessionId, columnIndex, (column) => ({
      ...column,
      exactTypeMappings: [...(column.exactTypeMappings ?? []).filter(mapping => mapping.sourceValue !== sourceValue),
        ...(targetType ? [{ sourceValue, targetType }] : [])],
    }));
  }

  resolvedTypeEntries(counts: Record<string, number>): [string, number][] {
    return Object.entries(counts);
  }

  typeOption(column: CsvSourceColumn, code: string) {
    return column.typeMappings.find(option => option.targetType === code);
  }

  private sendNextMapping(): void {
    if (this.mappingInFlight || this.mappingStopped) return;
    const sessionId = this.mappingQueue.values().next().value;
    const batch = this.batch();
    if (!sessionId || !batch) return;
    const preview = this.mappingDrafts.get(sessionId);
    this.mappingQueue.delete(sessionId);
    if (!preview) return;
    this.mappingInFlight = true;
    this.state.set('working');
    this.mappingSubscriptions.add(this.api.updateCsvBatchFile(this.documentId, batch.batchId, sessionId, this.mapping(preview)).subscribe({
      next: updated => {
        if (this.mappingDrafts.get(sessionId) === preview) this.mappingDrafts.delete(sessionId);
        this.mappingFailures.delete(sessionId);
        this.batch.set({ ...updated, analyzed: this.mappingDrafts.size ? false : updated.analyzed,
          files: updated.files.map(file => ({ ...file, preview: this.mappingDrafts.get(file.importSessionId) ?? file.preview })) });
        this.error.set(this.mappingFailures.values().next().value ?? null);
        this.finishMapping();
      },
      error: error => {
        this.mappingFailures.set(sessionId, this.message(error, 'The CSV mapping could not be validated.'));
        this.error.set(this.mappingFailures.values().next().value ?? null);
        this.finishMapping();
      },
    }));
  }

  private finishMapping(): void {
    this.mappingInFlight = false;
    this.mappingPending.set(this.mappingDrafts.size > 0);
    this.state.set('editing');
    this.sendNextMapping();
  }

  private currentPreview(file: CsvBatchFile): CsvImportPreview {
    return this.batch()?.files.find(candidate => candidate.importSessionId === file.importSessionId)?.preview ?? file.preview;
  }

  removeFile(sessionId: string): void {
    if (this.mappingPending()) return;
    const batch = this.batch();
    if (!batch) return;
    this.state.set('working');
    this.api.removeCsvBatchFile(this.documentId, batch.batchId, sessionId).subscribe({
      next: (updated) => this.accept(updated),
      error: (error) => this.failEditing(error, 'The CSV file could not be removed.'),
    });
  }

  updateTolerance(event: Event): void {
    const days = (event.target as HTMLInputElement).valueAsNumber;
    if (!Number.isInteger(days) || days < 0 || days > 31) {
      this.error.set('Date tolerance must be a whole number from 0 to 31.');
      return;
    }
    this.batch.update((batch) => batch ? { ...batch, dateToleranceDays: days, analyzed: false } : batch);
  }

  analyze(): void {
    if (this.mappingPending() || this.state() !== 'editing') return;
    const batch = this.batch();
    if (!batch || batch.files.length < 2) {
      this.error.set('Add CSV files for at least two accounts before matching transfers.');
      return;
    }
    this.state.set('working');
    this.api.analyzeCsvBatch(this.documentId, batch.batchId, batch.dateToleranceDays).subscribe({
      next: (updated) => this.accept(updated),
      error: (error) => this.failEditing(error, 'The batch could not be analyzed.'),
    });
  }

  decide(candidateId: string, decision: CsvTransferDecision): void {
    if (this.mappingPending()) return;
    const batch = this.batch();
    if (!batch) return;
    this.state.set('working');
    this.api.decideCsvBatchTransfer(this.documentId, batch.batchId, candidateId, decision).subscribe({
      next: (updated) => this.accept(updated),
      error: (error) => this.failEditing(error, 'The transfer decision could not be applied.'),
    });
  }

  confirm(): void {
    const batch = this.batch();
    if (this.mappingPending() || this.state() !== 'editing' || !batch?.files.length || batch.errors.length
      || (batch.files.length > 1 && !batch.analyzed)) return;
    this.state.set('confirming');
    this.api.confirmCsvBatch(this.documentId, batch.batchId).subscribe({
      next: (result) => {
        this.result.set(result);
        this.state.set('result');
      },
      error: (error) => this.failEditing(error, 'The CSV batch could not be imported.'),
    });
  }

  cancel(): void {
    this.mappingStopped = true;
    this.mappingSubscriptions.unsubscribe();
    const batch = this.batch();
    if (!batch) {
      void this.router.navigate(['/workspaces', this.documentId, 'import']);
      return;
    }
    this.api.cancelCsvBatch(this.documentId, batch.batchId).subscribe({
      next: () => void this.router.navigate(['/workspaces', this.documentId, 'import']),
      error: (error) => this.fail(error, 'The CSV batch could not be cancelled.'),
    });
  }

  ngOnDestroy(): void {
    this.mappingStopped = true;
    this.mappingSubscriptions.unsubscribe();
    const batch = this.batch();
    if (batch && this.state() !== 'result' && this.state() !== 'confirming')
      this.api.cancelCsvBatch(this.documentId, batch.batchId).subscribe({ error: () => undefined });
  }

  fieldKind(preview: CsvImportPreview, column: CsvSourceColumn): string | null {
    return preview.targetFields.find((field) => field.code === column.targetField)?.kind ?? null;
  }

  typeCountEntries(preview: CsvImportPreview): [string, number][] {
    const counts = preview.typeCounts ?? {};
    return Object.entries(counts).sort((left, right) => right[1] - left[1]);
  }

  private readonly lookupCache = new WeakMap<CsvBatchPreview, {
    identifiers: Map<string, Map<number, CsvSecurityIdentifierFinding>>;
    correlations: Map<string, Map<number, CsvSecurityCorrelation>>;
  }>();

  private lookups(data: CsvBatchPreview) {
    let index = this.lookupCache.get(data);
    if (!index) {
      index = { identifiers: new Map(), correlations: new Map() };
      for (const file of data.files)
        index.identifiers.set(file.importSessionId, new Map(file.preview.identifierFindings.map(f => [f.sourceRow, f])));
      for (const correlation of data.securityCorrelations ?? []) {
        let rows = index.correlations.get(correlation.cashSessionId);
        if (!rows) { rows = new Map(); index.correlations.set(correlation.cashSessionId, rows); }
        if (!rows.has(correlation.cashRow)) rows.set(correlation.cashRow, correlation);
      }
      this.lookupCache.set(data, index);
    }
    return index;
  }

  identifierFinding(preview: CsvImportPreview, sourceRow: number): CsvSecurityIdentifierFinding | null {
    return preview.identifierFindings.find((finding) => finding.sourceRow === sourceRow) ?? null;
  }

  batchIdentifierFinding(data: CsvBatchPreview, item: CsvNormalizedItem): CsvSecurityIdentifierFinding | null {
    return this.lookups(data).identifiers.get(item.importSessionId)?.get(item.sourceRow) ?? null;
  }

  securityCorrelation(data: CsvBatchPreview, file: CsvBatchFile,
    sourceRow: number): CsvSecurityCorrelation | null {
    return this.lookups(data).correlations.get(file.importSessionId)?.get(sourceRow) ?? null;
  }

  normalizedShares(data: CsvBatchPreview, item: CsvNormalizedItem): number | null {
    if (item.shares !== null) return item.shares;
    return this.lookups(data).correlations.get(item.importSessionId)?.get(item.sourceRow)?.shares ?? null;
  }

  selectIdentifier(file: CsvBatchFile, sourceRow: number, candidateId: string): void {
    if (!candidateId) return;
    this.updatePreview(file.importSessionId, {
      ...this.currentPreview(file),
      identifierFindings: this.currentPreview(file).identifierFindings.map((finding) => finding.sourceRow === sourceRow
        ? { ...finding, status: 'SELECTED' as const, selectedCandidateId: candidateId }
        : finding),
    });
  }

  private mapping(preview: CsvImportPreview): CsvMappingRequest {
    return {
      importType: preview.importType,
      delimiter: preview.delimiter,
      skipRows: preview.skipRows,
      skipTrailingRows: preview.skipTrailingRows,
      accountId: preview.accountId,
      portfolioId: preview.portfolioId,
      columns: preview.sourceColumns.map(({ columnIndex, targetField, decimalSeparator, typeMappings, exactTypeMappings }) =>
        ({ columnIndex, targetField, decimalSeparator, typeMappings, exactTypeMappings: exactTypeMappings ?? [] })),
      identifierSelections: preview.identifierFindings
        .filter((finding) => finding.status === 'SELECTED' && finding.selectedCandidateId)
        .map((finding) => ({ sourceRow: finding.sourceRow, candidateId: finding.selectedCandidateId! })),
      amountSemantics: preview.amountDetection?.explicitSelection ? preview.amountSemantics : undefined,
    };
  }

  private configureColumn(preview: CsvImportPreview, column: CsvSourceColumn,
    targetField: string | null): CsvSourceColumn {
    const field = preview.targetFields.find((candidate) => candidate.code === targetField);
    return {
      ...column,
      targetField,
      decimalSeparator: field?.kind === 'AMOUNT' ? column.decimalSeparator : null,
      typeMappings: field?.kind === 'ENUM' ? field.defaultTypeMappings.map((mapping) => ({ ...mapping })) : [],
      exactTypeMappings: [], typeValues: [],
    };
  }

  private updateColumnValue(sessionId: string, columnIndex: number,
    update: (column: CsvSourceColumn) => CsvSourceColumn): void {
    const file = this.batch()?.files.find((candidate) => candidate.importSessionId === sessionId);
    if (!file) return;
    this.updatePreview(sessionId, {
      ...file.preview,
      sourceColumns: file.preview.sourceColumns.map((column) => column.columnIndex === columnIndex
        ? update(column) : column),
    });
  }

  private updatePreview(sessionId: string, preview: CsvImportPreview): void {
    this.batch.update((batch) => batch ? {
      ...batch,
      analyzed: false,
      files: batch.files.map((file) => file.importSessionId === sessionId ? { ...file, preview } : file),
    } : batch);
    this.mappingDrafts.set(sessionId, preview);
    this.mappingQueue.add(sessionId);
    this.mappingPending.set(true);
    this.sendNextMapping();
  }

  private accept(batch: CsvBatchPreview): void {
    this.batch.set(batch);
    this.error.set(null);
    this.state.set('editing');
  }

  private failEditing(error: unknown, fallback: string): void {
    this.error.set(this.message(error, fallback));
    this.state.set('editing');
  }

  private fail(error: unknown, fallback: string): void {
    this.error.set(this.message(error, fallback));
    this.state.set('error');
  }

  private message(error: unknown, fallback: string): string {
    return error instanceof HttpErrorResponse && error.error?.message ? error.error.message : fallback;
  }

  private reloadProfiles(): void {
    this.api.getCsvProfiles(this.documentId).subscribe({
      next: (profiles) => this.profiles.set(profiles),
      error: (error) => this.error.set(this.message(error, 'CSV profiles could not be loaded.')),
    });
  }

  private resetAddForm(): void {
    this.selectedProfileId.set('');
  }
}
