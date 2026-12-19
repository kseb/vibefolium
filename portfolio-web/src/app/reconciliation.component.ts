import { DecimalPipe, NgTemplateOutlet } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ButtonModule } from 'primeng/button';
import { Observable, catchError, concatMap, finalize, of, tap, throwError } from 'rxjs';
import { FileDropzoneComponent } from './file-dropzone.component';
import { MoneyValue } from './portfolio-api.types';
import {
  AiProvider, AmountEditRequest, BookingChoice, BookingMoney, BookingReviewAlternative, BookingReviewDisclosure, Comparison, CorporateAction, Disclosure, FileDecision, FileStatus, ReconciliationAction,
  ReconciliationApi, ReconciliationRow, ReconciliationRun, RunDecisions, RunResult, Source, SpinOff, SpinOffApproval, StatementControl, TransferCandidate,
} from './reconciliation-api.service';
import { ReconciliationSourceLinesComponent } from './reconciliation-source-lines.component';
import { PreviewPageComponent } from './preview-page.component';
import { UiCodePipe } from './ui-code.pipe';
import { UiDatePipe } from './ui-date.pipe';
import { UiMoneyPipe } from './ui-money.pipe';
import { UI_PRIMITIVES } from './ui-primitives';
import { UiTextPipe } from './ui-text.pipe';
import { TransactionDraft } from './workspace-features.types';

@Component({
  selector: 'app-reconciliation',
  imports: [DecimalPipe, NgTemplateOutlet, FormsModule, FileDropzoneComponent, ReconciliationSourceLinesComponent,
    PreviewPageComponent, UiTextPipe, UiDatePipe, UiCodePipe, UiMoneyPipe, RouterLink, ButtonModule, ...UI_PRIMITIVES],
  templateUrl: './reconciliation.component.html',
  styleUrl: './reconciliation.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ReconciliationComponent {
  private readonly api = inject(ReconciliationApi);
  private readonly route = inject(ActivatedRoute);
  private readonly destruction = inject(DestroyRef);
  readonly workspace = this.route.snapshot.paramMap.get('workspaceId') ?? '';
  private readonly selectedMode = signal<'import' | 'reconcile'>(
    this.route.snapshot.queryParamMap.get('mode') === 'reconcile' ? 'reconcile' : 'import',
  );
  readonly mode = this.selectedMode.asReadonly();
  readonly importOnly = computed(() => this.mode() === 'import');
  private readonly localMode = signal(this.route.snapshot.queryParamMap.get('method') === 'local');
  readonly provider = signal<AiProvider | null | undefined>(undefined);
  readonly aiAvailable = computed(() => {
    const provider = this.provider();
    return !!(provider?.enabled && provider.recipient);
  });
  readonly aiMode = computed(() => this.aiAvailable() && (this.importOnly() || !this.localMode()));
  readonly Number = Number;
  readonly amountEditor = signal<{ key: string; booked: string; taxes: string; fees: string } | null>(null);
  readonly files = signal<File[]>([]);
  readonly hasPdf = computed(() => this.files().some(file => /\.pdf$/i.test(file.name)));
  readonly run = signal<ReconciliationRun | null>(null);
  readonly holdingsMatch = computed(() => {
    const proposal = this.run()?.proposal;
    const positions = proposal?.comparisons.filter(row => row.unit === 'shares' && row.expected !== null) ?? [];
    return !proposal?.issues.length && positions.length > 0 && positions.every(row => row.remaining === 0);
  });
  readonly hasUnreviewedFiles = computed(() => {
    const run = this.run();
    return this.aiMode() && !!run?.files.some(file => file.hasReadableText
      && !run.status.some(status => status.fileId === file.id && status.aiReviewed));
  });
  readonly documentsNeedAttention = computed(() => this.hasUnreviewedFiles()
    || !!this.run()?.status.some(file => file.issues.length));
  readonly result = signal<RunResult | null>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly disclosure = signal<{ data: Disclosure; readOnly?: boolean } | null>(null);
  readonly sentExcerpts = signal<Disclosure | null>(null);
  readonly reviewDisclosure = signal<BookingReviewDisclosure | null>(null);
  readonly sentReview = signal<BookingReviewDisclosure | null>(null);
  readonly reviewingBookings = signal(false);
  readonly actions = ['CREATE', 'EDIT', 'DELETE', 'LINK_TRANSFER', 'CASH_ADJUSTMENT', 'POSITION_ADJUSTMENT', 'SPLIT', 'EXCHANGE'];
  readonly bookingTypes = ['DEPOSIT', 'WITHDRAWAL', 'INTEREST', 'INTEREST_CHARGE', 'TAXES', 'TAX_REFUND',
    'FEES', 'FEES_REFUND', 'DIVIDEND', 'BUY', 'SELL', 'ACCOUNT_TRANSFER', 'PORTFOLIO_TRANSFER', 'DELIVERY_INBOUND', 'DELIVERY_OUTBOUND'];
  readonly fields = ['', 'date', 'value', 'currency', 'type', 'isin', 'wkn', 'tickerSymbol', 'shares', 'fees', 'taxes', 'note'];
  readonly choices = signal<BookingChoice[]>([]);
  readonly counterpartChoices = signal<BookingChoice[]>([]);
  readonly selectedFile = signal('');
  readonly selectedDocument = computed(() => this.run()?.files.find(file => file.id === this.selectedFile()));
  readonly changedFiles = new Map<string, FileDecision>();

  actionKind = 'CREATE';
  sourceLine = 0;
  date = '';
  ownerId = '';
  otherOwnerId = '';
  securityId = '';
  amount = '';
  shares = '';
  currency = 'EUR';
  note = '';
  feeEdit = '';
  taxEdit = '';
  bookingType = 'DEPOSIT';
  transactionId = '';
  counterpartId = '';
  portfolioId = '';
  targetPortfolioId = '';
  targetSecurityId = '';
  targetIsin = '';
  targetName = '';
  numerator = '';
  denominator = '';
  cost = '';
  quotesAlreadyAdjusted = false;
  controlKind = 'balance';
  controlOwner = '';
  controlSecurity = '';
  controlValue = '';
  readonly correctionOpen = signal(false);

  constructor() {
    this.load(this.api.provider(this.workspace).pipe(tap({ error: () => this.provider.set(null) })),
      value => this.provider.set(value));
  }

  chooseMode(mode: 'import' | 'reconcile'): void {
    if (this.busy() || this.run() || this.result() || this.mode() === mode) return;
    this.selectedMode.set(mode);
    this.error.set('');
    this.actionKind = 'CREATE';
    this.correctionOpen.set(false);
  }

  toggleReconciliationAi(): void {
    if (this.busy() || this.run() || this.result() || this.importOnly()) return;
    this.localMode.update(local => !local);
    this.error.set('');
  }

  upload(): void {
    const provider = this.provider();
    if (this.busy() || this.run() || this.result() || !this.files().length || (this.importOnly() && !this.aiMode())) return;
    this.disclosure.set(null);
    this.sentExcerpts.set(null);
    this.reviewDisclosure.set(null);
    this.sentReview.set(null);
    const upload = this.api.upload(this.workspace, this.files(), this.mode());
    const request = this.aiMode() ? upload.pipe(concatMap(run => {
      if (!run.files.some(file => file.hasReadableText)) return of(run);
      return this.api.disclosure(this.workspace, run.id).pipe(
        concatMap(disclosure => {
          if (disclosure.recipient !== provider?.recipient) {
            this.provider.set({ enabled: true, recipient: disclosure.recipient });
            this.disclosure.set({ data: disclosure });
            return of(run);
          }
          return this.analyze(run, disclosure);
        }),
        catchError(error => this.api.cancel(this.workspace, run.id).pipe(
          catchError(() => of(undefined)),
          concatMap(() => throwError(() => error)),
        )),
      );
    })) : upload;
    this.load(request, run => {
      this.files.set([]);
      this.accept(run);
    });
  }

  updateFiles(): void {
    this.update(decisions => {
      const updates = new Map(decisions.files.map(file => [file.fileId, file]));
      this.changedFiles.forEach((value, key) => updates.set(key, value));
      return { ...decisions, files: [...updates.values()] };
    });
  }

  fileDecision(fileId: string): FileDecision {
    const run = this.run();
    const status = run?.status.find(file => file.fileId === fileId);
    return this.changedFiles.get(fileId) ?? run?.decisions.files.find(file => file.fileId === fileId) ?? {
      fileId, exclude: false, accountId: status?.accountId, portfolioId: status?.portfolioId,
    };
  }

  fileStatus(id: string): FileStatus | undefined {
    return this.run()?.status.find(status => status.fileId === id);
  }

  editFile(id: string, changes: Partial<FileDecision>): void {
    this.changedFiles.set(id, { ...this.fileDecision(id), ...changes });
  }

  mapColumn(id: string, index: number, field: string): void {
    const columns = this.fileDecision(id).columns ?? this.fileStatus(id)?.columns ?? [];
    this.editFile(id, { columns: columns.map(column => ({ ...column,
      targetField: column.columnIndex === index ? field : column.targetField })) });
  }

  fieldFor(id: string, index: number): string {
    const columns = this.fileDecision(id).columns ?? this.fileStatus(id)?.columns ?? [];
    return columns.find(column => column.columnIndex === index)?.targetField ?? '';
  }

  mapType(id: string, index: number, sourceValue: string, targetType: string): void {
    const columns = this.fileDecision(id).columns ?? this.fileStatus(id)?.columns ?? [];
    this.editFile(id, { columns: columns.map(column => {
      if (column.columnIndex !== index) return column;
      const remaining = (column.exactTypeMappings ?? []).filter(mapping => mapping.sourceValue !== sourceValue);
      return { ...column, exactTypeMappings: targetType ? [...remaining, { sourceValue, targetType }] : remaining };
    }) });
  }

  typeFor(id: string, index: number, sourceValue: string): string {
    const columns = this.fileDecision(id).columns ?? this.fileStatus(id)?.columns ?? [];
    return columns.find(column => column.columnIndex === index)?.exactTypeMappings
      ?.find(mapping => mapping.sourceValue === sourceValue)?.targetType ?? '';
  }

  showDisclosure(): void {
    const run = this.run();
    if (run) this.load(this.api.disclosure(this.workspace, run.id), data => this.disclosure.set({ data }));
  }

  showSentExcerpts(): void {
    const data = this.sentExcerpts();
    if (data) this.disclosure.set({ data, readOnly: true });
  }

  send(): void {
    const run = this.run();
    const pending = this.disclosure();
    if (!run || !pending || pending.readOnly || this.busy()) return;
    this.disclosure.set(null);
    this.load(this.analyze(run, pending.data), value => this.accept(value));
  }

  private analyze(run: ReconciliationRun, disclosure: Disclosure): Observable<ReconciliationRun> {
    return this.api.analyze(this.workspace, run.id, disclosure.token).pipe(
      tap(() => this.sentExcerpts.set(disclosure)),
      concatMap(value => this.reviewAutomatically(value, disclosure.recipient)),
    );
  }

  private reviewAutomatically(run: ReconciliationRun, approvedRecipient?: string | null): Observable<ReconciliationRun> {
    if (!this.aiMode() || this.importOnly() || !run.proposal?.reviewAvailable || !approvedRecipient
      || run.files.some(file => file.hasReadableText
        && !run.status.some(status => status.fileId === file.id && status.aiReviewed))) return of(run);

    this.reviewingBookings.set(true);
    return this.api.reviewDisclosure(this.workspace, run.id).pipe(
      concatMap(disclosure => {
        if (disclosure.recipient !== approvedRecipient) {
          this.error.set('Review the new recipient before sending the bookings.');
          return of(run);
        }
        this.sentReview.set(disclosure);
        return this.api.review(this.workspace, run.id, disclosure.token);
      }),
      catchError(() => {
        this.error.set('The automatic booking review failed. You can retry it from the preview.');
        return of(run);
      }),
      finalize(() => this.reviewingBookings.set(false)),
    );
  }

  showReviewDisclosure(): void {
    const run = this.run();
    if (run) this.load(this.api.reviewDisclosure(this.workspace, run.id), data => this.reviewDisclosure.set(data));
  }

  sendReview(): void {
    const run = this.run();
    const disclosure = this.reviewDisclosure();
    if (!run || !disclosure || disclosure === this.sentReview()) return;
    this.reviewDisclosure.set(null);
    this.sentReview.set(disclosure);
    this.load(this.api.review(this.workspace, run.id, disclosure.token), value => this.accept(value));
  }

  selectReview(alternative: BookingReviewAlternative): void {
    const run = this.run();
    if (!run?.proposal) return;
    this.reviewDisclosure.set(null);
    this.load(this.api.reviewSelection(this.workspace, run.id, run.proposal.token, alternative.id, !alternative.selected),
      value => this.accept(value));
  }

  selectTransfer(candidate: TransferCandidate): void {
    const run = this.run();
    if (!run?.proposal || !candidate.available || this.busy() || this.changedFiles.size) return;
    this.load(this.api.transferSelection(this.workspace, run.id, run.proposal.token, candidate.id, !candidate.selected),
      value => this.accept(value));
  }

  reviewLabel(meaning: string): string {
    switch (meaning) {
      case 'COMPONENT': return 'Possible charge component';
      case 'REVERSAL': return 'Possible reversal';
      case 'SEPARATE': return 'Possible separate booking';
      default: return 'Unclear booking effect';
    }
  }

  save(): void {
    const run = this.run();
    if (run?.proposal?.canConfirm && !this.busy() && !this.amountEditor() && !this.changedFiles.size
      && !this.hasUnreviewedFiles() && (!this.disclosure() || this.disclosure()?.readOnly)) {
      this.load(this.api.confirm(this.workspace, run.id, run.proposal.token), result => {
        this.result.set(result);
        this.run.set(null);
        this.disclosure.set(null);
        this.sentExcerpts.set(null);
        this.sentReview.set(null);
      });
    }
  }

  cancel(): void {
    const run = this.run();
    if (run && !this.busy()) this.load(this.api.cancel(this.workspace, run.id), () => {
      this.run.set(null);
      this.amountEditor.set(null);
      this.disclosure.set(null);
      this.sentExcerpts.set(null);
      this.reviewDisclosure.set(null);
      this.sentReview.set(null);
      this.changedFiles.clear();
    });
  }

  addControl(): void {
    this.update(decisions => ({ ...decisions, controls: [...decisions.controls, this.control()] }));
  }

  prepareAdjustment(row: Comparison): void {
    if (!row.source || this.importOnly()) return;
    const run = this.run();
    const controls = [...(run?.decisions.controls ?? []), ...(run?.proposal?.suggestedControls ?? [])];
    const control = controls.find(value => value.source.fileId === row.source?.fileId && value.source.line === row.source?.line
      && value.date === row.date
      && Boolean(value.securityId) === Boolean(row.security));
    if (!control) return;
    this.selectedFile.set(control.source.fileId);
    this.sourceLine = control.source.line;
    this.date = control.date;
    this.controlOwner = control.ownerId;
    this.controlValue = control.expected;
    this.controlSecurity = control.securityId ?? '';
    this.actionKind = control.securityId ? 'POSITION_ADJUSTMENT' : 'CASH_ADJUSTMENT';
    this.cost = '';
    this.targetName = '';
    this.correctionOpen.set(true);
  }

  addAction(): void {
    const source = this.source();
    const type = this.actionKind;
    const draft = this.draft();
    let action: ReconciliationAction;
    if (type === 'CASH_ADJUSTMENT' || type === 'POSITION_ADJUSTMENT') {
      const control = this.control(type === 'POSITION_ADJUSTMENT');
      action = { type, source, control, draft: { ...draft, amount: this.decimal(this.cost) },
        corporate: { ...this.corporate(), targetName: this.targetName } };
    } else if (type === 'SPLIT' || type === 'EXCHANGE') {
      action = { type, source, corporate: this.corporate() };
    } else {
      action = { type, source, transactionId: this.transactionId || undefined,
        counterpartId: this.counterpartId || undefined, draft };
    }
    this.stage(action);
  }

  stage(action: ReconciliationAction): void {
    this.update(decisions => ({ ...decisions, actions: [...decisions.actions, action] }));
  }

  spinOffApproved(spinOff: SpinOff): boolean {
    return (this.run()?.decisions.approvedSpinOffs ?? []).some(approval => this.matchesSpinOff(approval, spinOff));
  }

  toggleSpinOff(spinOff: SpinOff): void {
    this.update(decisions => {
      const approvals = decisions.approvedSpinOffs ?? [];
      const { source, portfolioId } = spinOff;
      return { ...decisions, approvedSpinOffs: this.spinOffApproved(spinOff)
        ? approvals.filter(approval => !this.matchesSpinOff(approval, spinOff))
        : [...approvals, { source, portfolioId }] };
    });
  }

  private matchesSpinOff(approval: SpinOffApproval, spinOff: SpinOff): boolean {
    return approval.portfolioId === spinOff.portfolioId && approval.source.fileId === spinOff.source.fileId
      && approval.source.line === spinOff.source.line;
  }

  removeAction(index: number): void {
    this.update(decisions => ({ ...decisions, actions: decisions.actions.filter((_, position) => index !== position) }));
  }

  removeControl(index: number): void {
    this.update(decisions => ({ ...decisions, controls: decisions.controls.filter((_, position) => index !== position) }));
  }

  refresh(): void { this.update(decisions => decisions); }

  findBookings(counterpart = false): void {
    const run = this.run();
    const owner = counterpart ? this.otherOwnerId : this.ownerId || this.portfolioId;
    if (run && owner) this.load(this.api.bookings(this.workspace, run.id, owner, this.date),
      value => (counterpart ? this.counterpartChoices : this.choices).set(value));
  }

  selectBooking(id: string): void {
    this.transactionId = id;
    const booking = this.choices().find(choice => choice.id === id)?.draft;
    if (!booking || this.actionKind !== 'EDIT') return;
    this.bookingType = booking.type;
    this.date = booking.dateTime.substring(0, 10);
    this.ownerId = booking.accountId ?? '';
    this.portfolioId = booking.portfolioId ?? '';
    this.securityId = booking.securityId ?? '';
    this.otherOwnerId = booking.targetAccountId ?? '';
    this.targetPortfolioId = booking.targetPortfolioId ?? '';
    this.currency = booking.currency;
    this.amount = booking.amount;
    this.shares = booking.shares;
    this.note = booking.note;
    this.feeEdit = '';
    this.taxEdit = '';
  }

  securityName(draft: TransactionDraft): string | undefined {
    return this.run()?.options.securities.find(value => value.id === draft.securityId)?.name;
  }

  showBookingAmount(draft: TransactionDraft): boolean {
    return !!draft.amount && !draft.note?.startsWith('Statement position adjustment (acquisition cost unknown)');
  }

  displayedMoney(value: BookingMoney | null | undefined, hideZero = false): MoneyValue | null {
    if (!value || (hideZero && Number(value.amount) === 0)) return null;
    return { amount: Number(value.amount), currency: value.currency };
  }

  openAmountEditor(row: ReconciliationRow): void {
    const amounts = row.afterAmounts;
    if (!row.amountEditKey || !amounts || this.busy() || this.changedFiles.size) return;
    this.amountEditor.set({ key: row.amountEditKey, booked: amounts.booked.amount,
      taxes: amounts.taxes.amount, fees: amounts.fees.amount });
  }

  submitAmounts(resetKey?: string): void {
    const run = this.run();
    const editor = this.amountEditor();
    if (!run?.proposal || this.busy() || this.changedFiles.size) return;
    const token = run.proposal.token;
    const request: AmountEditRequest | null = resetKey ? { token, key: resetKey, reset: true }
      : editor && { token, key: editor.key, reset: false, booked: this.decimal(editor.booked),
        taxes: this.decimal(editor.taxes), fees: this.decimal(editor.fees) };
    if (request) this.load(this.api.editAmounts(this.workspace, run.id, request), response => this.accept(response));
  }

  hasAmountEdit(key: string): boolean {
    return this.run()?.amountEdits?.some(edit => edit.key === key) ?? false;
  }

  hasAmountEditRow(key: string): boolean {
    return this.run()?.proposal?.changes.some(row => row.amountEditKey === key) ?? false;
  }

  describe(draft: TransactionDraft | null): string {
    if (!draft) return '—';
    const amount = this.showBookingAmount(draft) ? `${draft.amount} ${draft.currency}` : '';
    return [draft.dateTime?.substring(0, 10), draft.type, amount,
      Number(draft.shares) ? draft.shares : '', this.securityName(draft), draft.note].filter(Boolean).join(' · ');
  }

  evidence(source: Source | null): string {
    if (!source) return '—';
    const file = this.run()?.files.find(value => value.id === source.fileId);
    return file ? file.name + (source.line ? ` · ${source.line}` : '') : '—';
  }

  rowSource(row: ReconciliationRow): string {
    return row.source ? this.evidence(row.source) : row.fileName || '—';
  }

  private accept(run: ReconciliationRun): void {
    this.amountEditor.set(null);
    this.reviewDisclosure.set(null);
    this.run.set(run);
    this.changedFiles.clear();
    if (!run.files.some(file => file.id === this.selectedFile())) this.selectedFile.set(run.files[0]?.id ?? '');
  }

  private update(change: (decisions: RunDecisions) => RunDecisions): void {
    const run = this.run();
    if (run) {
      this.disclosure.set(null);
      this.load(this.api.update(this.workspace, run.id, change(run.decisions)), value => this.accept(value));
    }
  }

  private source(): Source { return { fileId: this.selectedFile(), line: this.sourceLine }; }

  private control(position = this.controlKind === 'position'): StatementControl {
    return { ownerId: this.controlOwner, securityId: position ? this.controlSecurity : '', date: this.date,
      expected: this.decimal(this.controlValue), source: this.source() };
  }

  private corporate(): CorporateAction {
    return { portfolioId: this.portfolioId, securityId: this.securityId, targetSecurityId: this.targetSecurityId,
      targetIsin: this.targetIsin, targetName: this.targetName, date: this.date, numerator: this.decimal(this.numerator),
      denominator: this.decimal(this.denominator), cost: this.decimal(this.cost), quotesAlreadyAdjusted: this.quotesAlreadyAdjusted };
  }

  private draft(): TransactionDraft {
    const old = this.actionKind === 'EDIT'
      ? this.choices().find(choice => choice.id === this.transactionId)?.draft : undefined;
    let units = old?.units;
    if (units && (this.feeEdit !== '' || this.taxEdit !== '')) {
      units = units.filter(unit => (unit.type !== 'FEE' || this.feeEdit === '')
        && (unit.type !== 'TAX' || this.taxEdit === ''));
      for (const [type, amount] of [['FEE', this.decimal(this.feeEdit)], ['TAX', this.decimal(this.taxEdit)]]) {
        if (amount !== '' && !/^0(?:\.0+)?$/.test(amount)) {
          units.push({ type, amount, currency: this.currency, forexAmount: '', forexCurrency: '', exchangeRate: '' });
        }
      }
    }
    return { type: this.bookingType, dateTime: this.date ? this.date === old?.dateTime.slice(0, 10)
      ? old.dateTime : `${this.date}T00:00:00` : '', accountId: this.ownerId, portfolioId: this.portfolioId,
      securityId: this.securityId, targetAccountId: this.otherOwnerId, targetPortfolioId: this.targetPortfolioId,
      currency: this.currency, amount: this.decimal(this.amount), shares: this.decimal(this.shares), note: this.note, targetAmount: old?.targetAmount ?? '',
      fees: this.decimal(this.feeEdit) || old?.fees || '', taxes: this.decimal(this.taxEdit) || old?.taxes || '',
      forexCurrency: old?.forexCurrency ?? '', forexGross: old?.forexGross ?? '',
      exchangeRate: old?.exchangeRate ?? '', exDate: old?.exDate ?? null, units, targetUnits: old?.targetUnits };
  }

  private decimal(value: string): string { return (value ?? '').trim().replace(/^([+-]?\d+),(\d+)$/, '$1.$2'); }

  private load<T>(request: Observable<T>, success: (value: T) => void): void {
    this.busy.set(true);
    this.error.set('');
    request.pipe(takeUntilDestroyed(this.destruction), finalize(() => this.busy.set(false))).subscribe({
      next: success,
      error: (failure: HttpErrorResponse) => this.error.set(failure.error?.message ?? 'The request could not be completed.'),
    });
  }
}
