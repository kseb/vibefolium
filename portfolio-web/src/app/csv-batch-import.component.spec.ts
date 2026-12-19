import { I18nService } from './i18n.service';
import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { of, Subject, throwError } from 'rxjs';

import { CsvBatchImportComponent } from './csv-batch-import.component';
import { PortfolioApiService } from './portfolio-api.service';
import { CsvBatchPreview, CsvImportPreview, CsvImportProfile, CsvMappingRequest } from './portfolio-api.types';

describe('CsvBatchImportComponent', () => {
  it('uploads a selection sequentially with the same explicit destination and profile', async () => {
    const first = batchFixture({ files: [batchFile('one.csv', 'session-1', 'Cash A')] });
    const second = batchFixture({ files: [...first.files, batchFile('two.csv', 'session-2', 'Cash A')] });
    const api = apiFixture(batchFixture(), first, second);
    const response = new Subject<CsvBatchPreview>();
    api.addCsvBatchFile.mockReturnValueOnce(response).mockReturnValueOnce(of(second));
    api.applyCsvBatchProfile.mockReturnValueOnce(of(first)).mockReturnValueOnce(of(second));
    const fixture = await create(api);
    const component = fixture.componentInstance;
    const files = [new File(['x'], 'one.csv'), new File(['y'], 'two.csv')];
    component.selectedFiles.set(files);
    component.selectedProfileId.set('profile-1');
    component.addFile();
    component.addFile();
    expect(api.addCsvBatchFile).toHaveBeenCalledTimes(1);
    expect(component.state()).toBe('working');
    response.next(first);
    response.complete();
    expect(api.addCsvBatchFile).toHaveBeenNthCalledWith(2, 'document-1', 'batch-1', files[1], '', null);
    expect(api.applyCsvBatchProfile).toHaveBeenNthCalledWith(2, 'document-1', 'batch-1', 'session-2', 'profile-1');
    expect(component.selectedFiles()).toEqual([]);
    expect(component.batch()).toEqual(second);
    expect(component.state()).toBe('editing');
  });

  it('keeps failed and remaining files selected without uploading successful files twice', async () => {
    const first = batchFixture({ files: [batchFile('one.csv', 'session-1', 'Cash A')] });
    const api = apiFixture(batchFixture(), first, first);
    api.addCsvBatchFile.mockReturnValueOnce(of(first)).mockReturnValueOnce(throwError(() => new Error('failed')));
    const fixture = await create(api);
    const component = fixture.componentInstance;
    const files = ['one.csv', 'two.csv', 'three.csv'].map(name => new File(['x'], name));
    component.selectedFiles.set(files);
    component.addFile();
    expect(api.addCsvBatchFile).toHaveBeenCalledTimes(2);
    expect(component.selectedFiles()).toEqual(files.slice(1));
    expect(component.batch()).toEqual(first);
    expect(component.state()).toBe('editing');
    expect(component.error()).toBeTruthy();
  });

  it('adds files, analyzes candidates, and shows PP transfer evidence', async () => {
    const empty = batchFixture();
    const withFiles = batchFixture({ files: [batchFile('source.csv', 'session-1', 'Cash A'),
      batchFile('target.csv', 'session-2', 'Cash B')] });
    const analyzed = batchFixture({ ...withFiles, analyzed: true, transferCandidates: [candidateFixture()] });
    const api = apiFixture(empty, withFiles, analyzed);
    const fixture = await create(api);

    fixture.componentInstance.selectedFiles.set([new File(['Date;Type'], 'source.csv')]);
    fixture.componentInstance.addFile();
    fixture.detectChanges();
    expect(api.addCsvBatchFile).toHaveBeenCalled();

    fixture.componentInstance.analyze();
    fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(api.analyzeCsvBatch).toHaveBeenCalledWith('document-1', 'batch-1', 3);
    expect(text).toContain('High');
    expect(text).toContain('source.csv · row 2');
    expect(text).toContain('Create transfer');
  });

  it('localizes CSV validation status, date and money without changing transport values', async () => {
    const file = batchFile('cash.csv', 'session-1', 'Cash A');
    file.preview.items = [{ sourceRow: 2, status: 'VALID', transactionType: 'DEPOSIT', dateTime: '2026-08-10T00:00:00',
      securityName: null, securityId: null, securityAction: 'NONE', shares: null, amount: { amount: 12.34, currency: 'EUR' },
      fees: null, taxes: null, accountId: 'account-1', accountName: 'Cash A', portfolioId: null, portfolioName: null, messages: [] }];
    const data = batchFixture({ files: [file] });
    const fixture = await create(apiFixture(data, data, data));
    const i18n = TestBed.inject(I18nService); i18n.setPreference('de'); fixture.detectChanges();
    const table = fixture.nativeElement.querySelector('.preview-table');
    expect(table.textContent).toContain('Bereit'); expect(table.textContent).toContain('Einzahlung');
    expect(table.textContent).toContain(new Intl.NumberFormat('de-DE', { style: 'currency', currency: 'EUR' }).format(12.34));
    expect(table.textContent).not.toContain('2026-08-10T00:00:00');
    expect(file.preview.items[0].status).toBe('VALID');
    i18n.setPreference('en'); localStorage.removeItem('portfolio.language'); fixture.destroy();
  });

  it('keeps ambiguous matches unselected and applies an explicit review decision', async () => {
    const candidate = { ...candidateFixture(), confidenceLevel: 'AMBIGUOUS' as const,
      decision: 'SEPARATE' as const, reasons: ['multiple possible counterparts'] };
    const analyzed = batchFixture({ analyzed: true,
      files: [batchFile('one.csv', 'session-1', 'Cash A'), batchFile('two.csv', 'session-2', 'Cash B')],
      transferCandidates: [candidate] });
    const api = apiFixture(analyzed, analyzed, analyzed);
    const fixture = await create(api);
    const select = [...fixture.nativeElement.querySelectorAll('select')]
      .find((element: HTMLSelectElement) => element.value === 'SEPARATE') as HTMLSelectElement;
    select.value = 'TRANSFER';
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(api.decideCsvBatchTransfer).toHaveBeenCalledWith(
      'document-1', 'batch-1', 'candidate-1', 'TRANSFER');
  });

  it('passes skip rows, dynamic types, and decimal separator through each file mapping', async () => {
    const file = batchFile('cash.csv', 'session-1', 'Cash A');
    const data = batchFixture({ files: [file] });
    const api = apiFixture(data, data, data);
    api.updateCsvBatchFile.mockImplementation((_document: string, _batch: string, _session: string, mapping: CsvMappingRequest) => of(batchFixture({
      files: [{ ...file, preview: { ...file.preview, skipRows: mapping.skipRows,
        sourceColumns: file.preview.sourceColumns.map(column => ({ ...column,
          ...mapping.columns.find((candidate: { columnIndex: number }) => candidate.columnIndex === column.columnIndex) })) } }],
    })));
    const fixture = await create(api);

    fixture.componentInstance.updateSkipRows(file,
      { target: { valueAsNumber: 2 } } as unknown as Event);
    fixture.componentInstance.updateDecimal(file, 2, ',');
    fixture.componentInstance.updateType(file, 1, 'DEPOSIT',
      { target: { value: 'Credit|Deposit' } } as unknown as Event);

    expect(api.updateCsvBatchFile).toHaveBeenLastCalledWith('document-1', 'batch-1', 'session-1',
      expect.objectContaining({ skipRows: 2, columns: expect.arrayContaining([
        expect.objectContaining({ columnIndex: 1,
          typeMappings: [expect.objectContaining({ csvValue: 'Credit|Deposit' })] }),
        expect.objectContaining({ columnIndex: 2, decimalSeparator: ',' }),
      ]) }));
  });

  it('passes a row-level security identifier selection through the batch mapping', async () => {
    const candidate = { candidateId: 'candidate-b', isin: 'LU0490618542', wkn: 'DBX0F2', columnIndex: 2,
      sourceHeader: 'Buchungstext', excerpt: 'WKN: DBX0F2 ISIN: LU0490618542' };
    const base = batchFile('cash.csv', 'session-1', 'Cash A');
    const file = { ...base, preview: { ...base.preview, errorCount: 1, identifierFindings: [
      { sourceRow: 2, status: 'AMBIGUOUS' as const, selectedCandidateId: null, candidates: [candidate],
        executionCorrelationRequired: false },
    ] } };
    const data = batchFixture({ files: [file] });
    const api = apiFixture(data, data, data);
    const fixture = await create(api);

    fixture.componentInstance.selectIdentifier(file, 2, 'candidate-b');

    expect(api.updateCsvBatchFile).toHaveBeenCalledWith('document-1', 'batch-1', 'session-1',
      expect.objectContaining({ identifierSelections: [{ sourceRow: 2, candidateId: 'candidate-b' }] }));
  });

  it('shows shares derived from the matching execution row and their source column', async () => {
    const identifier = { candidateId: 'candidate-a', isin: 'IE0003XJA0J9', wkn: 'ETF151', columnIndex: 2,
      sourceHeader: 'Buchungstext', excerpt: 'WPKNR: ETF151 ISIN: IE0003XJA0J9' };
    const execution = batchFile('comdirect-depot.csv', 'execution-session', 'Comdirect');
    const cashBase = batchFile('comdirect-giro.csv', 'cash-session', 'Comdirect');
    const cash = { ...cashBase, correlationResolvedRows: [2], effectiveErrors: [],
      preview: { ...cashBase.preview,
      errors: ['Zeile 1: Pflichtfeld fehlt: Stück', '1 CSV data row(s) are unresolved'], identifierFindings: [
      { sourceRow: 2, status: 'AUTO_SELECTED' as const, selectedCandidateId: 'candidate-a',
        candidates: [identifier], executionCorrelationRequired: true },
    ] } };
    const analyzed = batchFixture({ analyzed: true, files: [execution, cash], normalizedItems: [
      { id: 'cash-item', importSessionId: 'cash-session', fileName: 'comdirect-giro.csv', sourceRow: 2,
        accountId: 'account-1', accountName: 'Comdirect', dateTime: '2026-08-01T00:00:00',
        transactionType: 'REMOVAL', shares: null, amount: { amount: 100, currency: 'EUR' },
        securityId: null, securityName: null, note: null, fees: null, taxes: null,
        transferEligible: false, status: 'ERROR' },
    ], securityCorrelations: [
      { eventId: 'event-1', executionSessionId: 'execution-session', executionFileName: 'comdirect-depot.csv',
        executionRow: 2, cashSessionId: 'cash-session', cashFileName: 'comdirect-giro.csv', cashRow: 2,
        securityIdentifier: 'IE0003XJA0J9', shares: 1.5, sharesSourceHeader: 'Stück / Nom.', confidence: 1,
        reasons: ['same security identifier'] },
    ] });
    const api = apiFixture(analyzed, analyzed, analyzed);
    const fixture = await create(api);

    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('Shares 1.5');
    expect(text).toContain('comdirect-depot.csv, row 2');
    expect(text).toContain('Stück / Nom.');
    expect(text).toContain('WKN ETF151');
    expect(text).not.toContain('Pflichtfeld fehlt');
  });

  it('keeps unmatched share errors visible and disables batch confirmation', async () => {
    const file = { ...batchFile('comdirect-giro.csv', 'cash-session', 'Comdirect'),
      effectiveErrors: ['1 CSV data row(s) are unresolved and cannot be silently discarded'] };
    const analyzed = batchFixture({ analyzed: true, files: [file, batchFile('other.csv', 'other', 'Other')],
      errors: ['comdirect-giro.csv: 1 CSV data row(s) are unresolved and cannot be silently discarded'] });
    const api = apiFixture(analyzed, analyzed, analyzed);
    const fixture = await create(api);

    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    const confirm = [...fixture.nativeElement.querySelectorAll('button')]
      .find((button: HTMLButtonElement) => button.textContent?.includes('Confirm import')) as HTMLButtonElement;
    expect(text).toContain('1 CSV data row(s) are unresolved');
    expect(confirm.disabled).toBe(true);
  });

  it('reports API failures without changing the document', async () => {
    const api = apiFixture(batchFixture(), batchFixture(), batchFixture());
    api.createCsvBatch.mockReturnValue(throwError(() => new HttpErrorResponse({ status: 422,
      error: { message: 'Batch configuration invalid' } })));
    const fixture = await create(api);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Batch configuration invalid');
    expect(api.confirmCsvBatch).not.toHaveBeenCalled();
  });

  it('confirms the analyzed batch and reports the result', async () => {
    const analyzed = batchFixture({ analyzed: true,
      files: [batchFile('one.csv', 'session-1', 'Cash A'), batchFile('two.csv', 'session-2', 'Cash B')],
      transferCandidates: [candidateFixture()] });
    const api = apiFixture(analyzed, analyzed, analyzed);
    const fixture = await create(api);

    fixture.componentInstance.confirm();
    fixture.detectChanges();

    expect(api.confirmCsvBatch).toHaveBeenCalledWith('document-1', 'batch-1');
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('CSV import complete');
    expect((fixture.nativeElement as HTMLElement).textContent).not.toContain('PostgreSQL');
  });

  it('asks for a fresh preview after a mapping update invalidates an analyzed batch', async () => {
    const a = batchFile('one.csv', 'session-1', 'Cash A');
    const b = batchFile('two.csv', 'session-2', 'Cash B');
    const analyzed = batchFixture({ analyzed: true, files: [a, b], transferCandidates: [candidateFixture()] });
    const updated = batchFixture({ analyzed: false, files: [a, b] });
    const api = apiFixture(analyzed, updated, analyzed);
    const fixture = await create(api);
    const root: HTMLElement = fixture.nativeElement;
    const action = (label: string) => [...root.querySelectorAll('button')].find(button => button.textContent?.trim() === label);
    fixture.componentInstance.updateDecimal(a, 2, ',');
    fixture.detectChanges();

    expect(action('Confirm import')).toBeUndefined();
    fixture.componentInstance.confirm();
    expect(api.confirmCsvBatch).not.toHaveBeenCalled();

    action('Create preview')!.click();
    fixture.detectChanges();
    expect(api.analyzeCsvBatch).toHaveBeenCalledExactlyOnceWith('document-1', 'batch-1', 3);
    expect(api.confirmCsvBatch).not.toHaveBeenCalled();
    expect(root.textContent).toContain('Source');
    expect(root.textContent).toContain('Normalized transactions');

    action('Confirm import')!.click();
    expect(api.confirmCsvBatch).toHaveBeenCalledExactlyOnceWith('document-1', 'batch-1');
    expect(fixture.componentInstance.state()).toBe('result');
  });

  it('only confirms an analyzed batch once while the request is pending', async () => {
    const batch = batchFixture({ analyzed: true, files: [batchFile('one.csv', 'session-1', 'Cash A'),
      batchFile('two.csv', 'session-2', 'Cash B')] });
    const api = apiFixture(batch, batch, batch);
    const response = new Subject<never>();
    api.confirmCsvBatch.mockReturnValue(response);
    const fixture = await create(api);
    fixture.componentInstance.confirm();
    fixture.componentInstance.confirm();
    expect(api.confirmCsvBatch).toHaveBeenCalledTimes(1);
    expect(fixture.componentInstance.state()).toBe('confirming');
    response.complete();
    fixture.destroy();
  });

  it('keeps an unsuccessful preview editable and requires confirmation after a retry', async () => {
    const batch = batchFixture({ files: [batchFile('one.csv', 'session-1', 'Cash A'), batchFile('two.csv', 'session-2', 'Cash B')],
      dateToleranceDays: 7 });
    const api = apiFixture(batch, batch, { ...batch, analyzed: true });
    api.analyzeCsvBatch.mockReturnValueOnce(throwError(() => new HttpErrorResponse({ status: 409,
      error: { message: 'Resolve the missing account' } })));
    const fixture = await create(api);
    fixture.componentInstance.analyze();
    expect(api.analyzeCsvBatch).toHaveBeenCalledWith('document-1', 'batch-1', 7);
    expect(api.confirmCsvBatch).not.toHaveBeenCalled();
    expect(fixture.componentInstance.error()).toBe('Resolve the missing account');
    expect(fixture.componentInstance.state()).toBe('editing');

    fixture.componentInstance.analyze();
    expect(api.confirmCsvBatch).not.toHaveBeenCalled();
    fixture.componentInstance.confirm();
    expect(api.confirmCsvBatch).toHaveBeenCalledOnce();
    expect(fixture.componentInstance.state()).toBe('result');
  });

  it('confirms a single-file import without requiring an explicit analyze step', async () => {
    const single = batchFixture({ files: [batchFile('one.csv', 'session-1', 'Cash A')] });
    const api = apiFixture(single, single, single);
    const fixture = await create(api);

    fixture.componentInstance.confirm();
    fixture.detectChanges();

    expect(api.confirmCsvBatch).toHaveBeenCalledWith('document-1', 'batch-1');
  });

  it('passes the amount semantics through the file mapping', async () => {
    const file = batchFile('cash.csv', 'session-1', 'Cash A');
    const data = batchFixture({ files: [file] });
    const api = apiFixture(data, data, data);
    const fixture = await create(api);

    fixture.componentInstance.updateFileSemantics(file, 'AMOUNT_EXCLUDES_CHARGES');

    expect(api.updateCsvBatchFile).toHaveBeenCalledWith('document-1', 'batch-1', 'session-1',
      expect.objectContaining({ amountSemantics: 'AMOUNT_EXCLUDES_CHARGES' }));
  });

  it('selects a backend-provided format and hides column and amount mapping for fixed formats', async () => {
    const file = batchFile('statement.csv', 'session-1', 'Cash A');
    file.preview.modes.push({ code: 'original-format', label: 'Original format', fixedMapping: true });
    const data = batchFixture({ files: [file] });
    const applied = { ...file, preview: { ...file.preview, importType: 'original-format', sourceColumns: [], targetFields: [] } };
    const api = apiFixture(data, data, data);
    api.updateCsvBatchFile.mockReturnValue(of(batchFixture({ files: [applied] })));
    const fixture = await create(api);
    fixture.detectChanges();

    const labels = [...(fixture.nativeElement as HTMLElement).querySelectorAll('label')];
    const format = labels.find(label => label.textContent?.includes('CSV format'))?.querySelector('select');
    expect(format).toBeTruthy();
    format!.value = 'original-format';
    format!.dispatchEvent(new Event('change'));
    fixture.detectChanges();

    expect(api.updateCsvBatchFile).toHaveBeenCalledWith('document-1', 'batch-1', 'session-1',
      expect.objectContaining({ importType: 'original-format' }));
    expect(fixture.nativeElement.querySelector('.amount-semantics')).toBeNull();
  });

  it('renders server amount evidence and target reasons in German', async () => {
    const file = batchFile('income.csv', 'session-1', 'Cash A');
    file.preview.amountDetection = { status: 'DETECTED', detectedSemantics: 'AMOUNT_IS_FINAL', explicitSelection: false,
      evidence: [{ sourceRow: 6, semantics: 'AMOUNT_IS_FINAL', cashDebit: false,
        csvAmount: { amount: 4.11, currency: 'EUR' }, grossAmount: { amount: 5.57, currency: 'EUR' },
        fees: { amount: 0, currency: 'EUR' }, taxes: { amount: 1.46, currency: 'EUR' } }] };
    file.preview.targetDetection = { accountReason: 'Account name matches the filename or statement heading', portfolioReason: null };
    const data = batchFixture({ files: [file] });
    const fixture = await create(apiFixture(data, data, data));
    const i18n = TestBed.inject(I18nService);
    i18n.setPreference('de'); fixture.detectChanges();
    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('Betragsbedeutung anhand von Zahlenbelegen erkannt');
    expect(text).toContain('Kontoname passt zum Dateinamen oder Dateikopf');
    expect(text).toContain('Tatsächlich gebuchter Betrag');
    expect(text).toContain('Zeile 6');
    for (const amount of [4.11, 5.57, 1.46])
      expect(text).toContain(new Intl.NumberFormat('de-DE', { style: 'currency', currency: 'EUR' }).format(amount));
    i18n.setPreference('en'); localStorage.removeItem('portfolio.language'); fixture.destroy();
  });

  it('does not mark an inferred amount meaning as manual when a destination changes', async () => {
    const file = batchFile('income.csv', 'session-1', 'Cash A');
    file.preview.amountSemantics = 'AMOUNT_IS_FINAL';
    file.preview.amountDetection = { status: 'DETECTED', detectedSemantics: 'AMOUNT_IS_FINAL', explicitSelection: false, evidence: [] };
    const data = batchFixture({ files: [file] });
    const api = apiFixture(data, data, data);
    const fixture = await create(api);
    fixture.componentInstance.updateFileSelection(file, 'accountId', 'account-2');
    expect(api.updateCsvBatchFile).toHaveBeenCalledWith('document-1', 'batch-1', 'session-1',
      expect.objectContaining({ accountId: 'account-2', amountSemantics: undefined }));
  });

  it('sends exact source-value selections and removes them when automatic recognition is chosen', async () => {
    const file = batchFile('cash.csv', 'session-1', 'Cash A');
    const data = batchFixture({ files: [file] });
    const api = apiFixture(data, data, data);
    const fixture = await create(api);
    fixture.componentInstance.updateExactType(file, 1, 'Eingang', 'REMOVAL');
    expect(api.updateCsvBatchFile).toHaveBeenLastCalledWith('document-1', 'batch-1', 'session-1',
      expect.objectContaining({ columns: expect.arrayContaining([expect.objectContaining({ columnIndex: 1,
        exactTypeMappings: [{ sourceValue: 'Eingang', targetType: 'REMOVAL' }] })]) }));
    fixture.componentInstance.updateExactType(file, 1, 'Eingang', '');
    expect(api.updateCsvBatchFile).toHaveBeenLastCalledWith('document-1', 'batch-1', 'session-1',
      expect.objectContaining({ columns: expect.arrayContaining([expect.objectContaining({ columnIndex: 1, exactTypeMappings: [] })]) }));
  });

  it('shows destination selectors only on individual files', async () => {
    const data = batchFixture({ files: [batchFile('cash.csv', 'session-1', 'Cash A')] });
    const fixture = await create(apiFixture(data, data, data));
    const root: HTMLElement = fixture.nativeElement;
    expect(root.querySelector('.card:not(.file-card) .config-grid')).toBeNull();
    expect(root.querySelector('.file-card .config-grid')?.textContent).toContain('Account');
    expect(root.querySelector('.file-card .config-grid')?.textContent).toContain('Portfolio');
    expect(root.querySelector<HTMLDetailsElement>('.file-card .import-settings')?.open).toBe(false);
  });

  it('leaves decimal inference to the backend when mapping an amount column', async () => {
    const file = batchFile('statement.csv', 'session-1', 'Cash A');
    file.preview.sourceColumns[2] = { ...file.preview.sourceColumns[2], targetField: null,
      decimalSeparator: null, samples: ['450', '8,33'] };
    const data = batchFixture({ files: [file] });
    const api = apiFixture(data, data, data);
    const fixture = await create(api);
    fixture.componentInstance.updateColumn(file, 2, 'value');
    expect(api.updateCsvBatchFile).toHaveBeenLastCalledWith('document-1', 'batch-1', 'session-1',
      expect.objectContaining({ columns: expect.arrayContaining([expect.objectContaining({ columnIndex: 2,
        targetField: 'value', decimalSeparator: null })]) }));
  });

  it('serializes rapid edits and preserves drafts for every file until the server validates them', async () => {
    const a = batchFile('one.csv', 'session-1', 'Cash A');
    const b = batchFile('two.csv', 'session-2', 'Cash B');
    const data = batchFixture({ files: [a, b] });
    const api = apiFixture(data, data, data);
    const first = new Subject<CsvBatchPreview>();
    const second = new Subject<CsvBatchPreview>();
    const third = new Subject<CsvBatchPreview>();
    api.updateCsvBatchFile.mockReturnValueOnce(first).mockReturnValueOnce(second).mockReturnValueOnce(third);
    const fixture = await create(api);
    const component = fixture.componentInstance;
    component.updateFileSelection(a, 'accountId', 'account-2');
    component.updateDecimal(a, 2, ',');
    component.updateFileSelection(b, 'portfolioId', 'portfolio-2');
    expect(api.updateCsvBatchFile).toHaveBeenCalledTimes(1);
    expect(component.mappingPending()).toBe(true);
    component.confirm();
    expect(api.confirmCsvBatch).not.toHaveBeenCalled();
    first.next(data); first.complete();
    expect(api.updateCsvBatchFile).toHaveBeenNthCalledWith(2, 'document-1', 'batch-1', 'session-1',
      expect.objectContaining({ accountId: 'account-2', columns: expect.arrayContaining([
        expect.objectContaining({ columnIndex: 2, decimalSeparator: ',' })]) }));
    expect(component.batch()!.files[1].preview.portfolioId).toBe('portfolio-2');
    const latest = component.batch()!;
    second.next(latest); second.complete();
    expect(api.updateCsvBatchFile).toHaveBeenNthCalledWith(3, 'document-1', 'batch-1', 'session-2',
      expect.objectContaining({ portfolioId: 'portfolio-2' }));
    third.next(latest); third.complete();
    expect(component.mappingPending()).toBe(false);
    expect(component.batch()!.files[0].preview.accountId).toBe('account-2');
    expect(component.state()).toBe('editing');
    expect(fixture.nativeElement.textContent).not.toContain('Apply mapping');
  });

  it('keeps a failed change visible and blocks import until a subsequent edit succeeds', async () => {
    const file = batchFile('one.csv', 'session-1', 'Cash A');
    const data = batchFixture({ files: [file] });
    const api = apiFixture(data, data, data);
    api.updateCsvBatchFile.mockReturnValueOnce(throwError(() => new Error('offline')));
    const fixture = await create(api);
    const component = fixture.componentInstance;
    component.updateFileSelection(file, 'accountId', 'account-2');
    expect(component.batch()!.files[0].preview.accountId).toBe('account-2');
    expect(component.mappingPending()).toBe(true);
    component.confirm();
    expect(api.confirmCsvBatch).not.toHaveBeenCalled();
    expect(component.error()).toBeTruthy();
    api.updateCsvBatchFile.mockReturnValueOnce(of(component.batch()!));
    component.updateFileSelection(file, 'portfolioId', 'portfolio-2');
    expect(component.mappingPending()).toBe(false);
    expect(component.error()).toBeNull();
  });

  it('cancels queued mapping work when the component is destroyed', async () => {
    const file = batchFile('one.csv', 'session-1', 'Cash A');
    const data = batchFixture({ files: [file] });
    const api = apiFixture(data, data, data);
    const response = new Subject<CsvBatchPreview>();
    api.updateCsvBatchFile.mockReturnValue(response);
    const fixture = await create(api);
    fixture.componentInstance.updateFileSelection(file, 'accountId', 'account-2');
    fixture.componentInstance.updateDecimal(file, 2, ',');
    fixture.destroy();
    response.next(data); response.complete();
    expect(api.updateCsvBatchFile).toHaveBeenCalledTimes(1);
  });

  it('uses different saved profiles for files in one batch', async () => {
    const empty = batchFixture();
    const first = batchFixture({ files: [batchFile('dkb.csv', 'session-1', 'Cash A')] });
    const second = batchFixture({ files: [batchFile('dkb.csv', 'session-1', 'Cash A'),
      batchFile('sparda.csv', 'session-2', 'Cash B')] });
    const api = apiFixture(empty, first, second);
    api.addCsvBatchFile.mockReturnValueOnce(of(first)).mockReturnValueOnce(of(second));
    api.getCsvProfiles.mockReturnValue(of([
      profileFixture('dkb', 'DKB', 'account-1'), profileFixture('sparda', 'Sparda', 'account-2'),
    ]));
    api.applyCsvBatchProfile.mockReturnValueOnce(of(first)).mockReturnValueOnce(of(second));
    const fixture = await create(api);
    fixture.componentInstance.selectedFiles.set([new File(['x'], 'dkb.csv')]);
    fixture.componentInstance.chooseAddProfile('dkb');
    fixture.componentInstance.addFile();
    fixture.componentInstance.selectedFiles.set([new File(['x'], 'sparda.csv')]);
    fixture.componentInstance.chooseAddProfile('sparda');
    fixture.componentInstance.addFile();
    expect(api.applyCsvBatchProfile).toHaveBeenNthCalledWith(1,
      'document-1', 'batch-1', 'session-1', 'dkb');
    expect(api.applyCsvBatchProfile).toHaveBeenNthCalledWith(2,
      'document-1', 'batch-1', 'session-2', 'sparda');
  });

  it('clears profile-derived destinations before adding the next file', async () => {
    const empty = batchFixture();
    const first = batchFixture({ files: [batchFile('dkb.csv', 'session-1', 'Cash A')] });
    const secondFile = { ...batchFile('sparda.csv', 'session-2', 'Cash B'), preview: {
      ...previewFixture('session-2', 'sparda.csv'), accountId: 'account-2', profileDetection: {
        status: 'AUTO_SELECTED' as const, selectedProfileId: 'sparda', confidence: .95, candidates: [],
      },
    } };
    const second = batchFixture({ files: [first.files[0], secondFile] });
    const api = apiFixture(empty, first, second);
    api.addCsvBatchFile.mockReturnValueOnce(of(first)).mockReturnValueOnce(of(second));
    api.applyCsvBatchProfile.mockReturnValue(of(first));
    api.getCsvProfiles.mockReturnValue(of([profileFixture('dkb', 'DKB', 'account-1')]));
    const fixture = await create(api);

    fixture.componentInstance.selectedFiles.set([new File(['x'], 'dkb.csv')]);
    fixture.componentInstance.chooseAddProfile('dkb');
    expect(fixture.componentInstance.selectedProfileId()).toBe('dkb');
    fixture.componentInstance.addFile();
    expect(fixture.componentInstance.selectedProfileId()).toBe('');

    fixture.componentInstance.selectedFiles.set([new File(['x'], 'sparda.csv')]);
    fixture.componentInstance.addFile();
    expect(api.addCsvBatchFile).toHaveBeenNthCalledWith(2,
      'document-1', 'batch-1', expect.any(File), '', null);
  });

  it('clears a profile target when switching back to manual configuration', async () => {
    const api = apiFixture(batchFixture(), batchFixture(), batchFixture());
    api.getCsvProfiles.mockReturnValue(of([profileFixture('dkb', 'DKB', 'account-1')]));
    const fixture = await create(api);

    fixture.componentInstance.chooseAddProfile('dkb');
    fixture.componentInstance.chooseAddProfile('');
    expect(fixture.componentInstance.selectedProfileId()).toBe('');
  });

  it('keeps independently auto-detected profiles for each uploaded batch file', async () => {
    const empty = batchFixture();
    const dkbPreview = { ...previewFixture('session-1', 'renamed-one.csv'), profileDetection: {
      status: 'AUTO_SELECTED' as const, selectedProfileId: 'dkb', confidence: .95,
      candidates: [{ profileId: 'dkb', profileName: 'DKB', confidence: .95,
        compatibility: 'STRONG_MATCH' as const, matched: ['Date'], missing: [], fileNameMatched: false }],
    } };
    const spardaBase = previewFixture('session-2', 'renamed-two.csv');
    const spardaPreview = { ...spardaBase, accountId: 'account-2',
      sourceColumns: [spardaBase.sourceColumns[2], spardaBase.sourceColumns[0], spardaBase.sourceColumns[1]],
      profileDetection: {
      status: 'AUTO_SELECTED' as const, selectedProfileId: 'sparda', confidence: .95,
      candidates: [{ profileId: 'sparda', profileName: 'Sparda', confidence: .95,
        compatibility: 'STRONG_MATCH' as const, matched: ['Booking date'], missing: [], fileNameMatched: false }],
    } };
    const firstFile = { ...batchFile('renamed-one.csv', 'session-1', 'Cash A'), preview: dkbPreview };
    const secondFile = { ...batchFile('renamed-two.csv', 'session-2', 'Cash B'), preview: spardaPreview };
    const first = batchFixture({ files: [firstFile] });
    const second = batchFixture({ files: [firstFile, secondFile] });
    const api = apiFixture(empty, first, second);
    api.addCsvBatchFile.mockReturnValueOnce(of(first)).mockReturnValueOnce(of(second));
    api.getCsvProfiles.mockReturnValue(of([
      profileFixture('dkb', 'DKB', 'account-1'), profileFixture('sparda', 'Sparda', 'account-2'),
    ]));
    const fixture = await create(api);
    fixture.componentInstance.selectedFiles.set([new File(['x'], 'renamed-one.csv')]);
    fixture.componentInstance.addFile();
    fixture.componentInstance.selectedFiles.set([new File(['x'], 'renamed-two.csv')]);
    fixture.componentInstance.addFile();
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(fixture.componentInstance.fileProfiles()).toEqual({ 'session-1': 'dkb', 'session-2': 'sparda' });
    expect(api.applyCsvBatchProfile).not.toHaveBeenCalled();
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Sparda detected');

    const secondCard = fixture.nativeElement.querySelectorAll('.file-card')[1] as HTMLElement;
    const account = [...secondCard.querySelectorAll('label')]
      .find((label) => label.textContent?.trim().startsWith('Account'))?.querySelector('select');
    expect(account?.value).toBe('account-2');
    const mappingValues = [...secondCard.querySelectorAll('tbody td:nth-child(3) select')]
      .map((select) => (select as HTMLSelectElement).value);
    expect(mappingValues).toEqual(['value', 'date', 'type']);
  });
});

function apiFixture(initial: CsvBatchPreview, withFiles: CsvBatchPreview, analyzed: CsvBatchPreview) {
  return {
    getCsvProfiles: vi.fn(() => of([] as CsvImportProfile[])), applyCsvBatchProfile: vi.fn(() => of(withFiles)),
    createCsvProfile: vi.fn(), updateCsvProfileFromSession: vi.fn(),
    createCsvBatch: vi.fn(() => of(initial)), addCsvBatchFile: vi.fn(() => of(withFiles)),
    createCsvBatchAccount: vi.fn(() => of(withFiles)), createCsvBatchPortfolio: vi.fn(() => of(withFiles)),
    updateCsvBatchFile: vi.fn<PortfolioApiService['updateCsvBatchFile']>(() => of(withFiles)), removeCsvBatchFile: vi.fn(() => of(initial)),
    analyzeCsvBatch: vi.fn(() => of(analyzed)), decideCsvBatchTransfer: vi.fn(() => of(analyzed)),
    confirmCsvBatch: vi.fn(() => of({ batchId: 'batch-1', transfersImported: 1, transactionsImported: 0,
      skipped: 0, duplicates: 0, warnings: 0, failed: 0, createdSecurities: 0, document: {} })),
    cancelCsvBatch: vi.fn(() => of(undefined)),
  };
}

async function create(api: ReturnType<typeof apiFixture>) {
  await TestBed.configureTestingModule({
    imports: [CsvBatchImportComponent], providers: [provideRouter([]),
      { provide: PortfolioApiService, useValue: api },
      { provide: ActivatedRoute, useValue: { snapshot: { paramMap: { get: () => 'document-1' } } } }],
  }).compileComponents();
  const fixture = TestBed.createComponent(CsvBatchImportComponent);
  fixture.detectChanges();
  return fixture;
}

function batchFixture(overrides: Partial<CsvBatchPreview> = {}): CsvBatchPreview {
  return { batchId: 'batch-1', documentId: 'document-1', createdAt: '2026-08-11T10:00:00Z',
    expiresAt: '2026-08-11T10:45:00Z', dateToleranceDays: 3, analyzed: false, files: [], normalizedItems: [],
    transferCandidates: [], accounts: [{ id: 'account-1', name: 'Cash A', currency: 'EUR' },
      { id: 'account-2', name: 'Cash B', currency: 'EUR' }], portfolios: [], errors: [], ...overrides };
}

function batchFile(fileName: string, session: string, accountName: string) {
  return { importSessionId: session, fileName, accountId: `account-${session}`, accountName,
    accountCurrency: 'EUR', portfolioId: null, portfolioName: null, preview: previewFixture(session, fileName),
    effectiveErrors: [], correlationResolvedRows: [] };
}

function previewFixture(session: string, fileName: string): CsvImportPreview {
  return { importSessionId: session, documentId: 'document-1', fileName,
    createdAt: '2026-08-11T10:00:00Z', expiresAt: '2026-08-11T10:45:00Z', delimiter: ';', skipRows: 0,
    skipTrailingRows: 0, sourceEncoding: 'UTF-8',
    importType: 'account-transaction', mappingRequired: false, rowCount: 1, validItemCount: 1,
    warningCount: 0, errorCount: 0, duplicateCount: 0,
    modes: [{ code: 'account-transaction', label: 'Account transactions', fixedMapping: false }], targetFields: [
      { code: 'date', name: 'Date', required: true, kind: 'DATE', formats: [], defaultTypeMappings: [] },
      { code: 'type', name: 'Type', required: true, kind: 'ENUM', formats: [], defaultTypeMappings:
        [{ targetType: 'DEPOSIT', label: 'Deposit', csvValue: 'Deposit', group: 'Cash' }] },
      { code: 'value', name: 'Value', required: true, kind: 'AMOUNT', formats: [], defaultTypeMappings: [] }],
    sourceColumns: [
      { columnIndex: 0, header: 'Date', samples: ['2026-08-10'], targetField: 'date', decimalSeparator: null,
        typeMappings: [] },
      { columnIndex: 1, header: 'Type', samples: ['Deposit'], targetField: 'type', decimalSeparator: null,
        typeMappings: [{ targetType: 'DEPOSIT', label: 'Deposit', csvValue: 'Deposit', group: 'Cash' }] },
      { columnIndex: 2, header: 'Value', samples: ['12.34'], targetField: 'value', decimalSeparator: '.',
        typeMappings: [] }], accounts: [], portfolios: [], accountId: 'account-1', portfolioId: null,
    items: [], errors: [], identifierFindings: [], transferCandidates: [] };
}

function candidateFixture() {
  return { id: 'candidate-1', withdrawalItemId: 'withdrawal-1', depositItemId: 'deposit-1',
    sourceAccountId: 'account-1', sourceAccountName: 'Cash A', destinationAccountId: 'account-2',
    destinationAccountName: 'Cash B', sourceDateTime: '2026-08-10T00:00:00',
    destinationDateTime: '2026-08-11T00:00:00', amount: { amount: 12.34, currency: 'EUR' }, confidence: .91,
    confidenceLevel: 'HIGH' as const, reasons: ['exact amount', 'same currency'], sourceFileName: 'source.csv',
    sourceRow: 2, destinationFileName: 'target.csv', destinationRow: 2, decision: 'TRANSFER' as const,
    existingDuplicate: false };
}

function profileFixture(id: string, name: string, accountId: string): CsvImportProfile {
  return { id, documentId: 'document-1', name, importType: 'account-transaction', skipRows: 0,
    skipTrailingRows: 0,
    delimiter: ';', targetAccountId: accountId, targetAccountName: name, targetAccountCurrency: 'EUR',
    targetPortfolioId: null, targetPortfolioName: null, columns: [], status: 'ACTIVE',
    createdAt: '2026-08-12T10:00:00Z', updatedAt: '2026-08-12T10:00:00Z' };
}
