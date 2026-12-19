import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { Observable, Subject, of, throwError } from 'rxjs';
import { AiProvider, ReconciliationApi, ReconciliationRun, TransferCandidate } from './reconciliation-api.service';
import { ReconciliationComponent } from './reconciliation.component';
import { TransactionDraft } from './workspace-features.types';

const money = (amount: string) => ({ amount, currency: 'EUR' });
const recipient = 'https://gateway.example/v1/chat/completions';
const preview: ReconciliationRun = {
  id: 'run', expiresAt: '2026-11-15T14:00:00Z', result: null,
  options: { accounts: [], portfolios: [], securities: [] },
  files: [{ id: 'pdf', name: 'statement.pdf', pdf: true, hasReadableText: true, lines: [{ number: 1, text: 'Closing balance 75.35 EUR' }] }],
  decisions: { files: [], controls: [], actions: [] }, status: [],
  proposal: { token: 'preview', dataVersion: 2, changes: [], comparisons: [], issues: [], canConfirm: true,
    suggestedControls: [], suggestedActions: [] },
};

async function setup(ai: boolean, start = true, importEntry = false,
    providerStatus: Observable<AiProvider> = of({ enabled: true, recipient })) {
  const api = {
    provider: vi.fn(() => providerStatus),
    upload: vi.fn(() => of(preview)),
    disclosure: vi.fn(() => of({ token: 'consent', recipient,
      excerpts: [{ fileId: 'pdf', line: 1, text: 'Closing balance 75.35 EUR' }], owners: [] })),
    analyze: vi.fn(() => of(preview)),
    update: vi.fn(() => of(preview)),
    editAmounts: vi.fn(() => of(preview)),
    reviewDisclosure: vi.fn(() => of({ token: 'review-consent', recipient, model: 'standard', strongerModel: 'larger',
      groups: [{ id: 'group', conflicting: true, rows: [{ source: { fileId: 'pdf', line: 1 },
        columns: ['amount', 'tax', 'description'], cells: ['0.00', '-0.03', 'Tax component'], bookings: [] }] }],
      balances: [] })),
    review: vi.fn(() => of(preview)),
    reviewSelection: vi.fn(() => of(preview)),
    transferSelection: vi.fn(() => of(preview)),
    cancel: vi.fn(() => of(undefined)),
    confirm: vi.fn(() => of({ runId: 'run', dataVersion: 3, changes: 1 })),
  };
  await TestBed.configureTestingModule({ imports: [ReconciliationComponent], providers: [
    provideRouter([]),
    { provide: ActivatedRoute, useValue: { snapshot: { children: [], url: [],
      paramMap: convertToParamMap({ workspaceId: 'workspace' }),
      queryParamMap: convertToParamMap(importEntry ? {} : { mode: 'reconcile', ...(!ai ? { method: 'local' } : {}) }),
    } } },
    { provide: ReconciliationApi, useValue: api },
  ] }).compileComponents();
  const fixture = TestBed.createComponent(ReconciliationComponent);
  fixture.componentInstance.files.set([new File(['test'], 'statement.pdf')]);
  if (start) fixture.componentInstance.upload();
  fixture.detectChanges();
  return { api, fixture };
}

describe('Reconciliation', () => {
  it('stages the detected spin-off without re-entering any booking data', async () => {
    const { api, fixture } = await setup(false);
    const source = { fileId: 'pdf', line: 13 };
    const proposal = { ...preview.proposal!, canConfirm: false, spinOffs: [{
      source, lines: [11, 12, 13], portfolioId: 'depot', portfolioName: 'Broker Depot', isin: 'US69932A1135',
      securityName: 'Example Warrant', date: '2026-10-14', shares: 6.1332,
    }] };
    fixture.componentInstance.run.set({ ...preview, proposal });
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Acquisition cost unknown');
    expect(fixture.nativeElement.textContent).toContain('11, 12, 13');
    const button = Array.from(fixture.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>)
      .find(element => element.textContent?.trim() === 'Add position adjustment');
    button?.click();
    expect(api.update).toHaveBeenCalledExactlyOnceWith('workspace', 'run', {
      ...preview.decisions, approvedSpinOffs: [{ source, portfolioId: 'depot' }],
    });
    expect(api.confirm).not.toHaveBeenCalled();
  });

  it('shows matched rows alongside blocking issues in the proposal', async () => {
    const { fixture } = await setup(false);
    const proposal = { ...preview.proposal!, canConfirm: false, issues: ['Row 8 needs review.'],
      rowResolutions: [{ reason: 'Carried acquisition cost and unchanged holding',
        sources: [{ fileId: 'pdf', line: 4 }, { fileId: 'pdf', line: 5 }] }] };
    fixture.componentInstance.run.set({ ...preview, proposal });
    fixture.detectChanges();

    const content = fixture.nativeElement.textContent;
    expect(content).toContain('Carried acquisition cost and unchanged holding');
    expect(content).toContain('statement.pdf · 4');
    expect(content).toContain('statement.pdf · 5');
    expect(content).toContain('Row 8 needs review.');
    const apply = Array.from(fixture.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>)
      .find(button => button.textContent?.trim() === 'Apply changes');
    expect(apply?.disabled).toBe(true);
  });

  it('requires separate consent for full booking rows and sends the selected correction with a preview token', async () => {
    const { api, fixture } = await setup(true, false);
    const component = fixture.componentInstance;
    const source = { fileId: 'pdf', line: 1 };
    const alternative = { id: 'omit-first', omitted: source, existing: false, selected: false, comparisons: [] };
    const reviewed = { ...preview, status: [{ fileId: 'pdf', ai: true, aiReviewed: true, issues: [], columns: [] }],
      proposal: { ...preview.proposal!, reviewAvailable: true, review: { findings: [{ sources: [source], interpretation: 'COMPONENT',
        alternatives: [alternative], appliedAutomatically: false, bookings: [{
          source, sourceText: 'Closing balance 75.35 EUR', owner: null, booking: null, amount: null, existing: false,
        }] }], reviewedGroups: 1, escalatedGroups: 1,
      failedGroups: 0, inputTokens: 200, outputTokens: 45, elapsedMillis: 100 } } };
    component.run.set(reviewed);
    api.review.mockReturnValue(of(reviewed));

    component.showReviewDisclosure();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('standard');
    expect(fixture.nativeElement.textContent).toContain('larger');
    expect(fixture.nativeElement.textContent).toContain('Review all proposed bookings with AI');
    expect(fixture.nativeElement.textContent).toContain('0.00 | -0.03 | Tax component');
    expect(api.review).not.toHaveBeenCalled();

    component.sendReview();
    expect(api.review).toHaveBeenCalledExactlyOnceWith('workspace', 'run', 'review-consent');
    component.selectReview(alternative);
    expect(api.reviewSelection).toHaveBeenCalledExactlyOnceWith('workspace', 'run', 'preview', 'omit-first', true);
    expect(api.confirm).not.toHaveBeenCalled();
  });

  it('shows both transfer bookings and their exact source rows and can link and undo locally', async () => {
    const { api, fixture } = await setup(false);
    const candidate: TransferCandidate = {
      id: 'pair', selected: false, automatic: false, available: true, reasons: ['Matching transfer purpose'],
      withdrawal: {
        source: { fileId: 'pdf', line: 6 }, sourceText: '01.12.2026;Transfer to checking;-1500.00',
        owner: 'Savings', booking: { dateTime: '2026-12-01T10:00', type: 'WITHDRAWAL', note: 'Transfer to checking' } as TransactionDraft,
        amount: money('-1500.00'), existing: false,
      },
      deposit: {
        source: { fileId: 'pdf', line: 7 }, sourceText: '01.12.2026;Transfer to checking;1500.00',
        owner: 'Checking', booking: { dateTime: '2026-12-01T12:00', type: 'DEPOSIT', note: 'Transfer to checking' } as TransactionDraft,
        amount: money('1500.00'), existing: false,
      },
    };
    fixture.componentInstance.run.set({ ...preview, proposal: { ...preview.proposal!, transfers: [candidate] } });
    fixture.detectChanges();

    const card = fixture.nativeElement.querySelector('.transfer-review') as HTMLElement;
    expect(card.textContent).toContain('Savings → Checking');
    expect(card.textContent).toContain('Matching transfer purpose');
    const exactRow = card.querySelector('details')!;
    expect(exactRow.querySelector('summary')?.textContent?.trim()).toBe('statement.pdf · 6');
    exactRow.querySelector('summary')!.click();
    expect(exactRow.open).toBe(true);
    expect(exactRow.textContent).toContain(candidate.withdrawal.sourceText);
    api.transferSelection.mockReturnValue(of({ ...preview, proposal: {
      ...preview.proposal!, token: 'linked', transfers: [{ ...candidate, selected: true }],
    } }));
    const apply = card.querySelector('button')!;
    expect(apply.textContent?.trim()).toBe('Link as account transfer');
    apply.click();
    expect(api.transferSelection).toHaveBeenNthCalledWith(1, 'workspace', 'run', 'preview', 'pair', true);

    fixture.detectChanges();
    const undo = fixture.nativeElement.querySelector('.transfer-review button') as HTMLButtonElement;
    expect(undo.textContent?.trim()).toBe('Undo transfer link');
    undo.click();
    expect(api.transferSelection).toHaveBeenNthCalledWith(2, 'workspace', 'run', 'linked', 'pair', false);
    expect(api.confirm).not.toHaveBeenCalled();
    expect(api.review).not.toHaveBeenCalled();
  });

  it('uses the locally reviewed preview token without requesting AI analysis', async () => {
    const { api, fixture } = await setup(false);
    expect(api.disclosure).not.toHaveBeenCalled();
    expect(fixture.nativeElement.textContent).not.toContain(recipient);
    expect(api.analyze).not.toHaveBeenCalled();
    fixture.componentInstance.save();
    expect(api.confirm).toHaveBeenCalledExactlyOnceWith('workspace', 'run', 'preview');
  });

  it('displays the configured recipient and text excerpt before a manual retry', async () => {
    const { api, fixture } = await setup(true, false);
    fixture.componentInstance.run.set(preview);
    fixture.componentInstance.showDisclosure();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.disclosure code').textContent).toBe(recipient);
    expect(fixture.nativeElement.querySelector('.disclosure').textContent).toContain('Closing balance 75.35 EUR');
    expect(api.analyze).not.toHaveBeenCalled();
    fixture.componentInstance.send();
    expect(api.analyze).toHaveBeenCalledExactlyOnceWith('workspace', 'run', 'consent');
  });

  it('runs both AI passes automatically after a consented reconciliation upload', async () => {
    const { api, fixture } = await setup(true, false);
    const csv = { ...preview, files: [{ ...preview.files[0], name: 'checking.csv', pdf: false }] };
    api.upload.mockReturnValue(of(csv));
    const mapped = { ...csv, proposal: { ...preview.proposal!, reviewAvailable: true },
      status: [{ fileId: 'pdf', ai: true, aiReviewed: true, issues: [], columns: [] }] };
    api.analyze.mockReturnValue(of(mapped));
    api.review.mockReturnValue(of(mapped));
    expect(fixture.nativeElement.textContent).toContain('Upload and analyze with AI');
    expect(fixture.nativeElement.querySelector('code').textContent).toBe(recipient);
    expect(api.analyze).not.toHaveBeenCalled();
    expect(api.review).not.toHaveBeenCalled();
    expect(fixture.nativeElement.textContent).toContain('Uploading also authorizes the automatic booking review.');
    expect(fixture.nativeElement.textContent).not.toContain('Prepare local preview');
    fixture.componentInstance.files.set([new File(['test'], 'checking.csv')]);
    fixture.componentInstance.upload();
    expect(api.disclosure).toHaveBeenCalledExactlyOnceWith('workspace', 'run');
    expect(api.analyze).toHaveBeenCalledExactlyOnceWith('workspace', 'run', 'consent');
    expect(api.reviewDisclosure).toHaveBeenCalledExactlyOnceWith('workspace', 'run');
    expect(api.review).toHaveBeenCalledExactlyOnceWith('workspace', 'run', 'review-consent');
    expect(api.analyze.mock.invocationCallOrder[0]).toBeLessThan(api.reviewDisclosure.mock.invocationCallOrder[0]);
    expect(api.confirm).not.toHaveBeenCalled();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('AI analysis complete');
    expect(fixture.nativeElement.textContent).not.toContain('Retry AI analysis');
    fixture.componentInstance.showSentExcerpts();
    fixture.componentInstance.send();
    expect(api.analyze).toHaveBeenCalledTimes(1);
    expect(api.review).toHaveBeenCalledTimes(1);
    expect(fixture.nativeElement.textContent).toContain('View data sent for booking review');
  });


  it('keeps the first proposal when the automatic booking review fails', async () => {
    const { api, fixture } = await setup(true, false);
    const mapped = { ...preview, proposal: { ...preview.proposal!, reviewAvailable: true },
      status: [{ fileId: 'pdf', ai: true, aiReviewed: true, issues: [], columns: [] }] };
    api.analyze.mockReturnValue(of(mapped));
    api.review.mockReturnValue(throwError(() => new Error('Review unavailable')));
    fixture.componentInstance.upload();
    expect(fixture.componentInstance.run()).toEqual(mapped);
    expect(fixture.componentInstance.error()).toContain('automatic booking review failed');
    expect(api.cancel).not.toHaveBeenCalled();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Review all proposed bookings with AI');
  });

  it('refuses automatic booking review through a different recipient', async () => {
    const { api, fixture } = await setup(true, false);
    const mapped = { ...preview, proposal: { ...preview.proposal!, reviewAvailable: true },
      status: [{ fileId: 'pdf', ai: true, aiReviewed: true, issues: [], columns: [] }] };
    api.analyze.mockReturnValue(of(mapped));
    api.reviewDisclosure.mockReturnValue(of({ token: 'review-consent', recipient: 'https://other.example',
      model: 'standard', strongerModel: 'larger', groups: [], balances: [] }));
    fixture.componentInstance.upload();
    expect(api.reviewDisclosure).toHaveBeenCalledOnce();
    expect(api.review).not.toHaveBeenCalled();
    expect(fixture.componentInstance.run()).toEqual(mapped);
  });

  it('does not expose a local proposal when the AI provider fails', async () => {
    const { api, fixture } = await setup(true, false);
    api.analyze.mockReturnValue(throwError(() => ({ error: { message: 'AI provider failed' } })));
    fixture.componentInstance.upload();
    expect(api.cancel).toHaveBeenCalledExactlyOnceWith('workspace', 'run');
    expect(fixture.componentInstance.run()).toBeNull();
    expect(fixture.componentInstance.files()).toHaveLength(1);
    expect(fixture.componentInstance.error()).toBe('AI provider failed');
  });

  it('shows an issue for a scan and skips AI analysis when no file has readable text', async () => {
    const { api, fixture } = await setup(true, false);
    const issue = 'This PDF has no readable text. Use a text-based PDF or mark it as reference only.';
    api.upload.mockReturnValue(of({
      ...preview,
      files: [{ ...preview.files[0], hasReadableText: false, lines: [] }],
      proposal: { ...preview.proposal!, canConfirm: false },
      status: [{ fileId: 'pdf', ai: false, issues: [issue], columns: [] }],
    }));
    fixture.componentInstance.upload();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain(issue);
    expect(fixture.nativeElement.textContent).toContain('Use only as evidence');
    expect(fixture.nativeElement.textContent).not.toContain('AI analysis complete');
    expect(api.disclosure).not.toHaveBeenCalled();
    expect(api.analyze).not.toHaveBeenCalled();
    fixture.componentInstance.save();
    expect(api.confirm).not.toHaveBeenCalled();
  });

  it('offers the local reconciliation preview when AI is unconfigured', async () => {
    const { api, fixture } = await setup(true, false, false, of({ enabled: false, recipient: null }));
    const root: HTMLElement = fixture.nativeElement;
    expect(root.querySelector('header a')).toBeNull();
    expect(root.textContent).not.toContain('AI');
    const prepare = [...root.querySelectorAll('button')].find(button => button.textContent?.trim() === 'Prepare local preview');

    prepare?.click();

    expect(api.upload).toHaveBeenCalledOnce();
    expect(api.disclosure).not.toHaveBeenCalled();
    expect(api.analyze).not.toHaveBeenCalled();
  });

  it('defaults to adding new bookings and keeps selected files when switching to local reconciliation', async () => {
    const { api, fixture } = await setup(true, false, true);
    const component = fixture.componentInstance;
    const root: HTMLElement = fixture.nativeElement;
    const button = (label: string) => [...root.querySelectorAll('button')]
      .find(element => element.textContent?.trim() === label)!;
    const [importOnly, reconcile] = root.querySelectorAll<HTMLInputElement>('input[name="import-mode"]');
    const files = component.files();
    expect(importOnly.checked).toBe(true);
    expect(reconcile.checked).toBe(false);

    reconcile.click();
    fixture.detectChanges();
    expect(reconcile.checked).toBe(true);
    expect(root.textContent).toContain('may propose changes to existing bookings');
    expect(button('Upload and analyze with AI')).toBeDefined();
    button('Reconcile without AI').click();
    fixture.detectChanges();
    expect(component.files()).toBe(files);
    expect(api.upload).not.toHaveBeenCalled();

    button('Prepare local preview').click();
    fixture.detectChanges();
    expect(api.upload).toHaveBeenCalledExactlyOnceWith('workspace', files, 'reconcile');
    expect(api.analyze).not.toHaveBeenCalled();
    expect(api.confirm).not.toHaveBeenCalled();
    expect(root.querySelector('input[name="import-mode"]')).toBeNull();

    component.chooseMode('import');
    expect(component.mode()).toBe('reconcile');
    button('Cancel reconciliation').click();
    fixture.detectChanges();
    expect(api.cancel).toHaveBeenCalledExactlyOnceWith('workspace', 'run');
    expect(root.querySelector<HTMLInputElement>('input[name="import-mode"]:checked')?.parentElement?.textContent)
      .toContain('Reconcile with existing data');
  });

  it('prepares CSV and PDF bookings using import mode and persists only a confirmed proposal', async () => {
    const { api, fixture } = await setup(true, false, true);
    const component = fixture.componentInstance;
    const csv = new File(['Date;Type;Value\n2026-11-15;DEPOSIT;75.35'], 'entries.csv', { type: 'text/csv' });
    const pdf = new File(['%PDF-1.7'], 'statement.pdf', { type: 'application/pdf' });
    const source = { fileId: 'csv', line: 2 };
    const booking = { type: 'DEPOSIT', dateTime: '2026-11-15T00:00:00', currency: 'EUR', amount: '75.35' } as TransactionDraft;
    const files = [...preview.files, { ...preview.files[0], id: 'csv', name: csv.name, pdf: false }];
    const status = files.map(file => ({ fileId: file.id, ai: true, aiReviewed: true, issues: [], columns: [] }));
    api.upload.mockReturnValue(of({ ...preview, files }));
    api.analyze.mockReturnValue(of({ ...preview, files, status,
      proposal: { ...preview.proposal!, changes: [{ transactionId: 'new', owner: 'Cash A',
        before: null, after: booking, source, fileName: csv.name, ai: true,
        afterAmounts: { booked: money('75.35'), gross: null, taxes: money('0.00'), fees: money('0.00') } }] } }));
    const root: HTMLElement = fixture.nativeElement;
    const button = (label: string) => [...root.querySelectorAll('button')].find(item => item.textContent?.trim() === label);
    component.files.set([csv, pdf]);
    fixture.detectChanges();
    expect(root.textContent).toContain(recipient);
    expect(api.upload).not.toHaveBeenCalled();
    expect(api.analyze).not.toHaveBeenCalled();

    button('Analyze with AI')!.click();
    fixture.detectChanges();
    expect(api.upload).toHaveBeenCalledExactlyOnceWith('workspace', [csv, pdf], 'import');
    expect(api.analyze).toHaveBeenCalledExactlyOnceWith('workspace', 'run', 'consent');
    expect(api.review).not.toHaveBeenCalled();
    expect(api.confirm).not.toHaveBeenCalled();
    expect(root.querySelector('table')?.textContent).toContain('€75.35');
    expect(root.querySelector('table')?.textContent).toContain('Cash A');

    button('Confirm import')!.click();
    expect(api.confirm).toHaveBeenCalledExactlyOnceWith('workspace', 'run', 'preview');
  });

  it('shows gross, net and charges in columns and stages, resets and cancels amount edits', async () => {
    const { api, fixture } = await setup(false);
    const booking = {
      type: 'INTEREST', dateTime: '2026-12-01T00:00:00', currency: 'EUR', amount: '0.64',
      shares: '0.00000000', note: 'Interest reference',
    } as TransactionDraft;
    const source = { fileId: 'pdf', line: 5 };
    const amounts = {
      booked: money('0.64'), gross: money('0.87'), taxes: money('0.23'), fees: money('0.00'),
    };
    const previous = { ...amounts, booked: money('0.70'), taxes: money('0.12'), fees: money('0.05') };
    const row = { owner: 'Cash A', source, fileName: 'statement.pdf', ai: false };
    const changes = [
      { ...row, transactionId: 'new', before: null, after: booking, afterAmounts: amounts, amountEditKey: 'row-key' },
      { ...row, transactionId: 'edit', before: booking, after: { ...booking }, beforeAmounts: previous, afterAmounts: amounts },
      { ...row, transactionId: 'remove', before: booking, after: null, beforeAmounts: previous },
    ];
    const run = { ...preview, proposal: { ...preview.proposal!, changes } };
    fixture.componentInstance.run.set(run);
    fixture.detectChanges();

    const root: HTMLElement = fixture.nativeElement;
    const button = (label: string) => [...root.querySelectorAll('button')].find(item => item.textContent?.trim() === label)!;
    const [added, before, after, removed] = root.querySelectorAll<HTMLTableRowElement>('.proposed-bookings tbody tr');
    expect(added.cells[2].textContent).toBe('Cash A');
    expect(added.cells[3].textContent).toBe('New booking');
    expect(added.cells[4].textContent).toBe('€0.87');
    expect(added.cells[5].textContent).toBe('€0.23');
    expect(added.cells[6].textContent).toBe('—');
    expect(added.cells[7].textContent?.trim()).toBe('€0.64');
    expect(added.cells[1].textContent).not.toContain('Shares');
    expect(added.cells[8].textContent).toContain('statement.pdf · 5');
    expect(added.cells[8].querySelector('details:not([open]) p')?.textContent).toBe('Interest reference');
    expect(before.cells[3].textContent).toBe('Before');
    expect(before.cells[6].textContent).toBe('€0.05');
    expect(after.cells[3].textContent).toBe('After');
    expect(after.cells[5].textContent).toBe('€0.23');
    expect(removed.cells[3].textContent).toBe('Remove existing booking');
    expect(removed.querySelector('button')).toBeNull();

    button('Edit amounts').click();
    fixture.detectChanges();
    await fixture.whenStable();
    const input = (name: string) => root.querySelector<HTMLInputElement>(`.amount-editor input[name="${name}"]`)!;
    expect(input('booked').value).toBe('0.64');
    expect(input('taxes').value).toBe('0.23');
    expect(button('Apply changes').disabled).toBe(true);
    root.querySelector<HTMLButtonElement>('.amount-editor button[type="button"]')!.click();
    fixture.detectChanges();
    expect(api.editAmounts).not.toHaveBeenCalled();

    button('Edit amounts').click();
    fixture.detectChanges();
    await fixture.whenStable();
    input('taxes').value = '0,00';
    input('taxes').dispatchEvent(new Event('input'));
    api.editAmounts.mockReturnValueOnce(of({ ...run, amountEdits: [{ key: 'row-key', source }],
      proposal: { ...run.proposal, token: 'updated' } }));
    root.querySelector('.amount-editor form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    fixture.detectChanges();
    expect(api.editAmounts).toHaveBeenLastCalledWith('workspace', 'run', {
      token: 'preview', key: 'row-key', booked: '0.64', taxes: '0.00', fees: '0.00', reset: false,
    });
    expect(api.confirm).not.toHaveBeenCalled();

    api.editAmounts.mockReturnValueOnce(of(run));
    button('Reset amount correction').click();
    expect(api.editAmounts).toHaveBeenLastCalledWith('workspace', 'run', { token: 'updated', key: 'row-key', reset: true });
  });

  it('asks for consent again when the AI recipient changes during upload', async () => {
    const { api, fixture } = await setup(true, false, true);
    const component = fixture.componentInstance;
    const other = 'https://new-recipient.example/v1/chat/completions';
    api.disclosure.mockReturnValue(of({ token: 'new-consent', recipient: other, excerpts: [], owners: [] }));

    component.upload();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.disclosure code').textContent).toBe(other);
    expect(api.analyze).not.toHaveBeenCalled();
    component.save();
    expect(api.confirm).not.toHaveBeenCalled();

    component.send();
    expect(api.analyze).toHaveBeenCalledExactlyOnceWith('workspace', 'run', 'new-consent');
  });

  it.each([
    { enabled: false, recipient: null },
    { enabled: true, recipient: null },
  ])('shows only the direct import links if the provider is unavailable (%j)', async status => {
    const providerStatus = new Subject<AiProvider>();
    const { api, fixture } = await setup(true, false, true, providerStatus);
    const root: HTMLElement = fixture.nativeElement;
    expect(root.querySelector('.local-import')).toBeNull();
    expect(root.querySelector('app-file-dropzone')).toBeNull();

    providerStatus.next(status);
    providerStatus.complete();
    fixture.detectChanges();

    expect(root.textContent).not.toContain('AI');
    expect(root.querySelector('app-file-dropzone')).toBeNull();
    expect(root.querySelector('details.local-import')).toBeNull();
    expect([...root.querySelectorAll('.local-import a')].map(anchor => anchor.getAttribute('href')))
      .toEqual(['/workspaces/workspace/import-csv', '/workspaces/workspace/import-pdf']);
    fixture.componentInstance.upload();
    expect(api.upload).not.toHaveBeenCalled();
  });

  it('keeps local import secondary until AI analysis fails', async () => {
    const { api, fixture } = await setup(true, false, true);
    const root: HTMLElement = fixture.nativeElement;
    expect(root.textContent).toContain('Analyze with AI');
    expect(root.querySelector<HTMLDetailsElement>('details.local-import')?.open).toBe(false);

    api.analyze.mockReturnValue(throwError(() => ({ error: { message: 'AI provider failed' } })));
    fixture.componentInstance.upload();
    fixture.detectChanges();

    expect(root.querySelector('[role=alert]')?.textContent).toContain('AI provider failed');
    expect(root.querySelector<HTMLDetailsElement>('details.local-import')?.open).toBe(true);
    expect(api.confirm).not.toHaveBeenCalled();
  });

  it('shows an open assignment and prevents saving until the backend clears it', async () => {
    const { api, fixture } = await setup(true, false, true);
    const component = fixture.componentInstance;
    component.run.set({ ...preview,
      status: [{ fileId: 'pdf', ai: true, aiReviewed: true, issues: ['Choose an account.'], columns: [] }],
      proposal: { ...preview.proposal!, canConfirm: false } });
    fixture.detectChanges();

    const root: HTMLElement = fixture.nativeElement;
    expect(root.querySelector<HTMLDetailsElement>('details.card')?.open).toBe(true);
    expect(root.textContent).toContain('Choose an account.');
    expect([...root.querySelectorAll('button')].find(button => button.textContent?.trim() === 'Confirm import')?.disabled).toBe(true);
    component.save();
    expect(api.confirm).not.toHaveBeenCalled();

    api.update.mockReturnValue(of({ ...preview,
      status: [{ fileId: 'pdf', ai: true, aiReviewed: true, issues: [], columns: [], accountId: 'cash' }] }));
    component.editFile('pdf', { accountId: 'cash' });
    component.updateFiles();
    expect(api.update).toHaveBeenCalledExactlyOnceWith('workspace', 'run', {
      ...preview.decisions, files: [{ fileId: 'pdf', exclude: false, accountId: 'cash', portfolioId: undefined }],
    });

    component.save();
    expect(api.confirm).toHaveBeenCalledExactlyOnceWith('workspace', 'run', 'preview');
  });

});
