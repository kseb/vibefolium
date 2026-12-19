import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter, Router } from '@angular/router';
import { BehaviorSubject, of, Subject, throwError } from 'rxjs';

import {
  ClassificationDetail,
  ClassificationResearchPreview,
  TaxonomyDetail,
  TaxonomyInfo,
  TaxonomyNode,
  SecurityClassifications,
} from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';
import { I18nService } from './i18n.service';
import { TaxonomyComponent } from './taxonomy.component';

describe('TaxonomyComponent', () => {
  async function configure(options: { taxonomyId?: string | null; error?: HttpErrorResponse; database?: boolean } = {}) {
    const taxonomies = [info('asset', 'Asset classes'), info('regions', 'Regions')];
    const api = {
      getTaxonomies: vi.fn(() =>
        options.error ? throwError(() => options.error) : of(taxonomies),
      ),
      getTaxonomy: vi.fn(() => of(detailFixture())),
      getClassification: vi.fn((_documentId: string, _taxonomyId: string, classificationId: string) =>
        of(classificationId === '$unassigned$' ? unassignedClassificationFixture() : classificationFixture())),
      getDatabaseTaxonomies: vi.fn(() => of<TaxonomyInfo[]>(taxonomies.map(taxonomy => ({ ...taxonomy, managed: taxonomy.id === 'asset' })))),
      getDatabaseTaxonomy: vi.fn(() => {
        const detail = detailFixture();
        return of<TaxonomyDetail>({ ...detail, taxonomy: { ...detail.taxonomy, managed: true } });
      }),
      deleteDatabaseTaxonomy: vi.fn(() => of(undefined)),
      updateTaxonomyTargets: vi.fn(() => of({ dataVersion: 8 })),
      getDatabaseClassification: vi.fn((_workspaceId: string, _taxonomyId: string, classificationId: string) =>
        of(classificationId === '$unassigned$' ? unassignedClassificationFixture() : classificationFixture())),
      getClassificationCoverage: vi.fn(),
      getSecurityClassifications: vi.fn(() => of(securityClassificationsFixture())),
      researchSecurityClassifications: vi.fn(() => of<ClassificationResearchPreview>({ token: null, dimensions: [] })),
      applyClassificationResearch: vi.fn(() => of(securityClassificationsFixture('AUTO', 'CURRENT'))),
      applySecurityClassificationProposals: vi.fn(() => of(securityClassificationsFixture('AUTO', 'CURRENT'))),
      updateSecurityClassification: vi.fn(() => of(securityClassificationsFixture('MANUAL', 'CURRENT'))),
    };

    const paramMap = convertToParamMap({
      ...(options.database ? { workspaceId: 'workspace-1' } : { documentId: 'document-1' }),
      ...(options.taxonomyId === undefined
        ? { taxonomyId: 'asset' }
        : options.taxonomyId === null
          ? {}
          : { taxonomyId: options.taxonomyId }),
    });

    const routeParams = new BehaviorSubject(paramMap);
    await TestBed.configureTestingModule({
      imports: [TaxonomyComponent],
      providers: [
        provideRouter([]),
        { provide: PortfolioApiService, useValue: api },
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: { paramMap },
            paramMap: routeParams,
          },
        },
      ],
    }).compileComponents();

    const router = TestBed.inject(Router);
    vi.spyOn(router, 'navigate').mockResolvedValue(true);
    return { fixture: TestBed.createComponent(TaxonomyComponent), api, router, routeParams };
  }

  it('discards taxonomy and classification responses from previous selections', async () => {
    const { fixture, api, routeParams } = await configure();
    const oldDetail = new Subject<TaxonomyDetail>();
    const newDetail = new Subject<TaxonomyDetail>();
    api.getTaxonomy.mockReturnValueOnce(oldDetail).mockReturnValueOnce(newDetail);
    fixture.componentInstance.load();
    routeParams.next(convertToParamMap({ documentId: 'document-1', taxonomyId: 'regions' }));
    expect(oldDetail.observed).toBe(false);
    const current = { ...detailFixture(), name: 'New regions' };
    newDetail.next(current); oldDetail.next(detailFixture());
    expect(fixture.componentInstance.detail()).toEqual(current);
    const oldClass = new Subject<ClassificationDetail>();
    const newClass = new Subject<ClassificationDetail>();
    api.getClassification.mockReturnValueOnce(oldClass).mockReturnValueOnce(newClass);
    fixture.componentInstance.selectUnassigned();
    fixture.componentInstance.selectNode({ id: 'technology' } as TaxonomyNode);
    expect(oldClass.observed).toBe(false);
    newClass.next(classificationFixture()); oldClass.next(unassignedClassificationFixture());
    expect(fixture.componentInstance.classification()).toEqual(classificationFixture());
    fixture.destroy();
    expect(newDetail.observed).toBe(false); expect(newClass.observed).toBe(false);
  });

  it('renders multiple taxonomies, allocation bars, and the nested tree', async () => {
    const { fixture, api } = await configure();
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(fixture.nativeElement.querySelector('app-rebalance-preview')).toBeNull();
    expect(api.getTaxonomies).toHaveBeenCalledWith('document-1');
    expect(api.getTaxonomy).toHaveBeenCalledWith('document-1', 'asset');
    expect(content).toContain('Asset classes');
    expect(content).toContain('Regions');
    expect(content).toContain('Stocks');
    expect(content).toContain('Technology');
    expect(content).toContain('Without classification');
    expect(fixture.nativeElement.querySelectorAll('.allocation-row')).toHaveLength(3);
  });

  it('shows actual and target money with consistent signed deviation and denominator guidance', async () => {
    const { fixture } = await configure({ database: true });
    fixture.detectChanges();
    const rows = Array.from(fixture.nativeElement.querySelectorAll('summary') as NodeListOf<HTMLElement>);
    const stocks = rows.find(row => row.textContent?.includes('Stocks'))!;
    const cells = stocks.querySelectorAll('.allocation-value');
    expect(cells[0].textContent).toContain(fixture.componentInstance.formatMoney({ amount: 50, currency: 'EUR' }));
    expect(cells[1].textContent).toContain(fixture.componentInstance.formatMoney({ amount: 100, currency: 'EUR' }));
    expect(cells[2].textContent).toContain('Underweight');
    expect(cells[2].textContent).toContain('-25 pp');
    expect(cells[2].getAttribute('title')).toContain('Actual minus target');
    expect(rows.find(row => row.textContent?.includes('Cash'))?.textContent).toContain('On target');
    expect(rows[0].textContent).toContain('Overweight');
    expect(fixture.nativeElement.querySelector('.allocation-help').textContent).toContain('total portfolio value');
    expect(fixture.nativeElement.querySelector('.unassigned-row').textContent).toContain('No target');
  });

  it('renders allocation warnings and retains repeated rounded contribution rows', async () => {
    const { fixture } = await configure({ database: true });
    fixture.componentInstance.detail.update(detail => ({
      ...detail!, warnings: ['Assignment weights exceed 100% for Example ETF'],
    }));
    const classification = classificationFixture();
    fixture.componentInstance.classification.set({
      ...classification, contributions: [classification.contributions[0], classification.contributions[0]],
    });
    fixture.componentInstance.drilldownState.set('loaded');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.warning').textContent).toContain('Assignment weights exceed 100%');
    expect(fixture.nativeElement.querySelectorAll('.drilldown-panel tbody tr')).toHaveLength(2);
  });

  it('navigates with both document and taxonomy IDs when switching taxonomy', async () => {
    const { fixture, router } = await configure();
    fixture.detectChanges();
    const selector = fixture.nativeElement.querySelector('select') as HTMLSelectElement;

    selector.value = 'regions';
    selector.dispatchEvent(new Event('change'));

    expect(router.navigate).toHaveBeenCalledWith(['/documents', 'document-1', 'taxonomies', 'regions']);
  });

  it('automatically routes to the first taxonomy when none is selected', async () => {
    const { fixture, router } = await configure({ taxonomyId: null });
    fixture.detectChanges();

    expect(router.navigate).toHaveBeenCalledWith(
      ['/documents', 'document-1', 'taxonomies', 'asset'],
      { replaceUrl: true },
    );
  });

  it('loads and renders weighted classification contributions', async () => {
    const { fixture, api } = await configure();
    fixture.detectChanges();
    (fixture.nativeElement.querySelector('.allocation-row') as HTMLButtonElement).click();
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(api.getClassification).toHaveBeenCalledWith('document-1', 'asset', 'stocks');
    expect(content).toContain('Example ETF');
    expect(content).toContain('50%');
    expect(content).toContain('Technology');
  });

  it('shows the unclassified share directly beside partially classified investments', async () => {
    const { fixture, api } = await configure();
    fixture.detectChanges();
    const unassigned = Array.from(
      fixture.nativeElement.querySelectorAll('.allocation-row') as NodeListOf<HTMLButtonElement>,
    ).find((candidate) => candidate.textContent?.includes('Without classification'))!;

    unassigned.click();
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(api.getClassification).toHaveBeenCalledWith('document-1', 'asset', '$unassigned$');
    expect(content).toContain('Unclassified investments');
    expect(content).toContain('Example World ETF');
    expect(content).toContain('20% without classification');
    expect(content).toContain('Unclassified share');
  });

  it('shows a clear backend failure state', async () => {
    const { fixture } = await configure({ error: new HttpErrorResponse({ status: 0 }) });
    fixture.detectChanges();

    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Backend unavailable');
  });

  it('reuses the complete taxonomy view for a database workspace without quote writes', async () => {
    const { fixture, api } = await configure({ database: true });
    fixture.detectChanges();
    expect(api.getDatabaseTaxonomies).toHaveBeenCalledWith('workspace-1');
    expect(api.getDatabaseTaxonomy).toHaveBeenCalledWith('workspace-1', 'asset');
    expect(api.getClassificationCoverage).not.toHaveBeenCalled();
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Without classification');
    expect(fixture.nativeElement.querySelector('app-quote-update')).toBeNull();
    expect(fixture.nativeElement.querySelector('app-rebalance-preview')).not.toBeNull();
  });

  it('shows derived allocation and drill-down without target controls', async () => {
    const { fixture, api } = await configure({ database: true, taxonomyId: 'auto-currency' });
    const derived = { ...info('auto-currency', 'Currency'), managed: true, derived: true };
    const instrumentType = { ...derived, id: 'auto-instrument-type', name: 'Instrument type' };
    const detail = detailFixture();
    api.getDatabaseTaxonomies.mockReturnValueOnce(of([derived, instrumentType]));
    api.getDatabaseTaxonomy.mockReturnValueOnce(of({ ...detail, taxonomy: derived }));
    fixture.componentInstance.load();
    fixture.detectChanges();

    const page: HTMLElement = fixture.nativeElement;
    expect(page.querySelector('optgroup')?.textContent).toContain('Currency');
    expect(page.querySelector('optgroup')?.textContent).toContain('Instrument type');
    expect(page.textContent).toContain('Based on account and security quote currencies.');
    expect(page.querySelector('app-taxonomy-targets')).toBeNull();
    expect(page.querySelector('app-rebalance-preview')).toBeNull();

    page.querySelector<HTMLButtonElement>('.allocation-row')?.click();
    fixture.detectChanges();
    expect(api.getDatabaseClassification).toHaveBeenCalledWith(
      'workspace-1', 'auto-currency', detail.root.children[0].id);
  });

  it('localizes managed categories in the chart, hierarchy and drill-down when the language changes', async () => {
    const id = 'portfolio-web:auto-country';
    const { fixture, api } = await configure({ database: true, taxonomyId: id });
    const detail = detailFixture();
    detail.taxonomy = { ...info(id, 'Country'), managed: true };
    detail.root.name = 'Country';
    detail.root.children = [node('usa', 'United States', 100, 0.5)];
    api.getDatabaseTaxonomies.mockReturnValueOnce(of([detail.taxonomy]));
    api.getDatabaseTaxonomy.mockReturnValueOnce(of(detail));
    const selected = classificationFixture();
    api.getDatabaseClassification.mockReturnValueOnce(of({
      ...selected, name: 'United States',
      contributions: selected.contributions.map(row => ({ ...row, assignedClassificationName: 'United States' })),
    }));

    const i18n = TestBed.inject(I18nService);
    i18n.preference.set('en');
    fixture.componentInstance.load();
    fixture.detectChanges();
    const page: HTMLElement = fixture.nativeElement;
    page.querySelector<HTMLButtonElement>('.allocation-row')!.click();
    fixture.detectChanges();
    expect(page.querySelector('.allocation-label')?.textContent).toContain('United States');

    i18n.preference.set('de');
    fixture.detectChanges();
    expect(page.querySelector('option')?.textContent).toContain('Land');
    expect(page.querySelector('.allocation-label')?.textContent).toContain('Vereinigte Staaten');
    expect(page.querySelector('.tree-panel')?.textContent).toContain('Vereinigte Staaten');
    expect(page.querySelector('.drilldown-panel tbody')?.textContent).toContain('Vereinigte Staaten');
  });

  it('uses the language for derived categories and preserves identically named own categories', async () => {
    const id = 'portfolio-web:auto-instrument-type';
    const { fixture, api } = await configure({ database: true, taxonomyId: id });
    const detail = detailFixture();
    detail.taxonomy = { ...info(id, 'Instrument type'), managed: true, derived: true };
    detail.root.children = [node('bonds', 'Bonds', 100, 0.5)];
    const ownDetail = { ...detail, taxonomy: { ...info('own', 'Instrument type'), managed: false } };
    api.getDatabaseTaxonomies.mockReturnValue(of([detail.taxonomy, ownDetail.taxonomy]));
    api.getDatabaseTaxonomy.mockReturnValueOnce(of(detail)).mockReturnValueOnce(of(ownDetail));

    const i18n = TestBed.inject(I18nService);
    i18n.preference.set('de');
    fixture.componentInstance.load();
    fixture.detectChanges();
    const page: HTMLElement = fixture.nativeElement;
    expect(page.querySelector('option')?.textContent).toContain('Wertpapierart');
    expect(page.querySelector('.allocation-label')?.textContent).toContain('Anleihen');

    fixture.componentInstance.load();
    fixture.detectChanges();
    expect(page.querySelector('.allocation-label')?.textContent).toContain('Bonds');
  });

  it('reloads allocation and displays new target and deviation amounts after saving targets', async () => {
    const { fixture, api } = await configure({ database: true });
    fixture.detectChanges();
    const editor = fixture.nativeElement.querySelector('app-taxonomy-targets');
    editor.querySelector('button').click(); fixture.detectChanges();
    const updated = detailFixture(); updated.dataVersion = 8;
    updated.root.children[0].targetValue = { currency: 'EUR', amount: 140 };
    updated.root.children[0].deviationValue = { currency: 'EUR', amount: -90 };
    api.getDatabaseTaxonomy.mockReturnValue(of(updated));
    const save = Array.from(editor.querySelectorAll('button') as NodeListOf<HTMLButtonElement>)
      .find(button => button.textContent?.trim() === 'Save')!;
    save.click(); fixture.detectChanges();
    expect(api.updateTaxonomyTargets).toHaveBeenCalled();
    expect(api.getDatabaseTaxonomy).toHaveBeenCalledTimes(2);
    expect(fixture.componentInstance.detail()?.dataVersion).toBe(8);
    expect(fixture.nativeElement.querySelector('.tree-panel').textContent).toContain(fixture.componentInstance.formatMoney({ currency: 'EUR', amount: 140 }));
    expect(fixture.nativeElement.querySelector('.tree-panel').textContent).toContain(fixture.componentInstance.formatMoney({ currency: 'EUR', amount: -90 }));
  });

  it('explains automatic mode without displaying a provider or status breakdown', async () => {
    const { fixture } = await configure({ database: true });
    fixture.detectChanges();
    const content = (fixture.nativeElement as HTMLElement).textContent ?? '';

    expect(content).toContain('vibefolium updates assignments for securities with automatic mode enabled.');
    expect(content).not.toContain('Provider coverage:');
    expect(content).not.toContain('Classification status:');
    expect(content).toContain('Unassigned value');
    const buttons = Array.from(fixture.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>);
    expect(buttons.every((candidate) => !candidate.textContent?.includes('Update classifications'))).toBe(true);
  });

  it('shortens managed labels in their own group and keeps the original name of custom classifications', async () => {
    const { fixture, api } = await configure({ database: true });
    const automatic = { ...info('asset', 'Automatic Asset Class'), managed: true };
    const custom = { ...info('regions', 'Automatic Regions'), managed: false };
    const detail = detailFixture();
    api.getDatabaseTaxonomies.mockReturnValue(of([automatic, custom]));
    api.getDatabaseTaxonomy.mockReturnValue(of({
      ...detail, taxonomy: automatic, root: { ...detail.root, name: automatic.name },
    }));
    fixture.componentInstance.load();
    fixture.detectChanges();
    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('optgroup[label="Managed by vibefolium"] option')?.textContent).toBe('Asset Class');
    expect(page.querySelector('optgroup[label="Own classifications"] option')?.textContent).toBe('Automatic Regions');
    expect(page.querySelector('.summary-grid article strong')?.textContent?.trim()).toBe('Asset Class');
    expect(page.querySelector('.tree-panel .node-name')?.textContent?.trim()).toBe('Asset Class');
    expect(fixture.componentInstance.detail()?.taxonomy.name).toBe('Automatic Asset Class');
    expect(page.querySelector('.taxonomy-name [role="img"][aria-label="Managed by vibefolium"]')).not.toBeNull();
    expect(page.querySelector('.taxonomy-name')?.textContent).not.toContain('Protected');
    expect(page.querySelector('.taxonomy-management button')).toBeNull();
    fixture.componentInstance.deleteTaxonomy(fixture.componentInstance.detail()!);
    expect(api.deleteDatabaseTaxonomy).not.toHaveBeenCalled();
  });

  it('deletes only an explicitly confirmed own classification and returns to the list', async () => {
    const { fixture, api, router } = await configure({ database: true, taxonomyId: 'regions' });
    api.getDatabaseTaxonomy.mockReturnValue(of({
      ...detailFixture(), taxonomy: { ...info('regions', 'Regions'), managed: false },
    }));
    fixture.componentInstance.load();
    const confirm = vi.spyOn(globalThis, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true);
    try {
      fixture.detectChanges();
      const page = fixture.nativeElement as HTMLElement;
      expect(page.querySelector('.taxonomy-name .pi-lock')).toBeNull();
      const button = page.querySelector<HTMLButtonElement>('.taxonomy-management button')!;
      expect(button.textContent).toContain('Delete classification');
      button.click();
      expect(api.deleteDatabaseTaxonomy).not.toHaveBeenCalled();
      button.click();
      expect(confirm).toHaveBeenCalledWith('Delete “Regions” and its categories, assignments and targets?');
      expect(api.deleteDatabaseTaxonomy).toHaveBeenCalledWith('workspace-1', 'regions', 7);
      expect(router.navigate).toHaveBeenCalledWith(['/workspaces', 'workspace-1', 'taxonomies'], { replaceUrl: true });
    } finally {
      confirm.mockRestore();
    }
  });

  it('shows proposals and sends a per-taxonomy manual override', async () => {
    const { fixture, api } = await configure({ database: true });
    fixture.detectChanges();
    fixture.componentInstance.manageSecurity('security-1');
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Information Technology 100%');

    const options = fixture.nativeElement.querySelector('.classification-options') as HTMLDetailsElement;
    expect(options.open).toBe(false);
    options.open = true;
    fixture.detectChanges();

    const manualName = fixture.nativeElement.querySelector('input[aria-label="Manual classification"]') as HTMLInputElement;
    manualName.value = 'Industrials';
    manualName.dispatchEvent(new Event('input'));
    const manualButton = Array.from(fixture.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>)
      .find(candidate => candidate.textContent?.trim() === 'Set manual')!;
    manualButton.click();

    expect(api.updateSecurityClassification).toHaveBeenCalledWith('workspace-1', 'security-1', 'AUTO_SECTOR', {
      mode: 'MANUAL', assignments: [{ classificationName: 'Industrials', weight: 100 }],
    });
  });

  it.each(['https://api.openai.com/v1/responses', 'https://api.mistral.ai/v1/conversations'])(
    'discloses identifiers for %s before searching, shows linked evidence and waits for confirmation', async (recipient) => {
      const { fixture, api } = await configure({ database: true });
      const disclosure = { recipient, identifiers: { isin: 'US67066G1040' } };
      api.getSecurityClassifications.mockReturnValue(of({
        ...securityClassificationsFixture('AUTO', 'CURRENT'), aiResearch: disclosure,
      }));
      const response = new Subject<ClassificationResearchPreview>();
      api.researchSecurityClassifications.mockReturnValueOnce(response);
      fixture.detectChanges();
      fixture.componentInstance.manageSecurity('security-1');
      fixture.detectChanges();
      const page = fixture.nativeElement as HTMLElement;
      const button = (label: string) => Array.from(page.querySelectorAll('button'))
        .find(candidate => candidate.textContent?.trim() === label)!;

      button('Research with AI').click();
      fixture.detectChanges();
      expect(page.textContent).toContain(disclosure.recipient);
      expect(page.textContent).toContain('US67066G1040');
      expect(api.researchSecurityClassifications).not.toHaveBeenCalled();

      button('Search the web').click();
      fixture.detectChanges();
      expect(api.researchSecurityClassifications).toHaveBeenCalledWith('workspace-1', 'security-1', disclosure);
      expect(page.textContent).toContain('Searching the web for classifications');
      response.next({
        token: 'preview-1',
        dimensions: [{
          taxonomyKey: 'AUTO_SECTOR', taxonomyName: 'Sector',
          assignments: [{ classificationId: null, name: 'Information Technology', weight: 62.5 }],
          unclassifiedWeight: 37.5, asOfDate: '2026-07-31',
          sources: [{ url: 'https://issuer.example/factsheet', title: 'Issuer factsheet' }],
        }],
      });
      response.complete();
      fixture.detectChanges();
      const evidence = page.querySelector<HTMLAnchorElement>('.research-sources a');
      expect(evidence?.href).toBe('https://issuer.example/factsheet');
      expect(evidence?.textContent).toBe('Issuer factsheet');
      expect(page.textContent).toContain('62.5%');
      expect(page.textContent).toContain('37.5% without classification');
      expect(page.textContent).toContain('2026-07-31');
      expect(api.applyClassificationResearch).not.toHaveBeenCalled();

      button('Apply suggestions').click();
      fixture.detectChanges();
      expect(api.applyClassificationResearch).toHaveBeenCalledWith('workspace-1', 'security-1', 'preview-1');
      expect(page.textContent).toContain('AI suggestions applied.');
    });

  it('compares a researched replacement and sends only the selected taxonomy', async () => {
    const { fixture, api } = await configure({ database: true });
    const details = securityClassificationsFixture('MANUAL', 'CURRENT');
    const disclosure = { recipient: 'https://api.mistral.ai/v1/conversations', identifiers: { isin: 'US67066G1040' } };
    api.getSecurityClassifications.mockReturnValue(of({ ...details, aiResearch: disclosure }));
    api.researchSecurityClassifications.mockReturnValueOnce(of({
      token: 'replacement-1',
      dimensions: [{
        taxonomyKey: 'AUTO_SECTOR', taxonomyName: 'Sector',
        previousAssignments: details.taxonomies[0].assignments,
        assignments: [{ classificationId: null, name: 'Information Technology', weight: 100 }],
        unclassifiedWeight: 0, asOfDate: null,
        sources: [{ url: 'https://issuer.example/factsheet', title: 'Issuer factsheet' }],
      }],
    }));
    fixture.detectChanges();
    fixture.componentInstance.manageSecurity('security-1');
    fixture.detectChanges();
    const page = fixture.nativeElement as HTMLElement;
    const button = (label: string) => Array.from(page.querySelectorAll('button'))
      .find(candidate => candidate.textContent?.trim() === label)!;
    expect(button('Research with AI')).toBeUndefined();
    button('Research again with AI').click();
    fixture.detectChanges();
    button('Search the web').click();
    fixture.detectChanges();

    expect(api.researchSecurityClassifications).toHaveBeenCalledWith(
      'workspace-1', 'security-1', { ...disclosure, taxonomyKey: 'AUTO_SECTOR' });
    const comparison = page.querySelector('.research-comparison');
    expect(comparison?.textContent).toContain('Industrials 100%');
    expect(comparison?.textContent).toContain('Information Technology 100%');
    expect(api.applyClassificationResearch).not.toHaveBeenCalled();
    button('Replace assignment').click();
    expect(api.applyClassificationResearch).toHaveBeenCalledWith('workspace-1', 'security-1', 'replacement-1');
  });

  it('reports a research provider error and lets the user restart the search', async () => {
    const { fixture, api } = await configure({ database: true });
    api.getSecurityClassifications.mockReturnValue(of({
      ...securityClassificationsFixture('AUTO', 'CURRENT'),
      aiResearch: { recipient: 'https://api.openai.com/v1/responses', identifiers: { isin: 'US67066G1040' } },
    }));
    api.researchSecurityClassifications.mockReturnValueOnce(throwError(() => new HttpErrorResponse({
      status: 504, error: { message: 'The AI search timed out. Try again.' },
    })));
    fixture.detectChanges();
    fixture.componentInstance.manageSecurity('security-1');
    fixture.componentInstance.showResearchDisclosure();
    fixture.componentInstance.searchClassifications();
    fixture.detectChanges();
    const page = fixture.nativeElement as HTMLElement;
    expect(page.querySelector('.classification-manager [role="alert"]')?.textContent).toContain('The AI search timed out.');
    expect(page.textContent).toContain('Research with AI');
    expect(api.applyClassificationResearch).not.toHaveBeenCalled();
  });

  it('opens classification management from a contribution', async () => {
    const { fixture, api } = await configure({ database: true });
    fixture.detectChanges();
    (fixture.nativeElement.querySelector('.allocation-row') as HTMLButtonElement).click();
    fixture.detectChanges();

    const manage = Array.from(fixture.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>)
      .find(candidate => candidate.textContent?.trim() === 'Manage')!;
    manage.click();
    fixture.detectChanges();

    expect(api.getSecurityClassifications).toHaveBeenCalledWith('workspace-1', 'security-1');
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Automatic classification');
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('NVIDIA');
  });
});

function info(id: string, name: string): TaxonomyInfo {
  return {
    id,
    name,
    rootClassificationId: `${id}-root`,
    rootClassificationName: name,
    classificationCount: 3,
    hasAssignments: true,
  };
}

function node(id: string, name: string, amount: number, percentage: number, children: TaxonomyNode[] = []): TaxonomyNode {
  return {
    id,
    name,
    parentId: id === 'root' ? null : 'root',
    configuredWeight: 0.5,
    currentValue: { amount, currency: 'EUR' },
    targetValue: { amount: 100, currency: 'EUR' },
    percentage,
    targetPercentage: 0.5,
    deviationPercentage: percentage - 0.5,
    deviationValue: { amount: amount - 100, currency: 'EUR' },
    color: '#386d50',
    hasAssignments: false,
    children,
  };
}

function detailFixture(): TaxonomyDetail {
  const technology = node('technology', 'Technology', 50, 0.25);
  const stocks = node('stocks', 'Stocks', 50, 0.25, [technology]);
  const cash = node('cash', 'Cash', 100, 0.5);
  return {
    dataVersion: 7,
    taxonomy: info('asset', 'Asset classes'),
    valuationDate: '2026-08-10',
    totalValue: { amount: 200, currency: 'EUR' },
    classifiedValue: { amount: 150, currency: 'EUR' },
    unassignedValue: { amount: 50, currency: 'EUR' },
    root: node('root', 'Asset classes', 150, 0.75, [stocks, cash]),
    warnings: [],
  };
}

function classificationFixture(): ClassificationDetail {
  return {
    id: 'stocks',
    name: 'Stocks',
    parentId: 'root',
    unassigned: false,
    currentValue: { amount: 50, currency: 'EUR' },
    percentage: 0.25,
    targetPercentage: 0.5,
    contributions: [
      {
        investmentVehicleId: 'security-1',
        type: 'SECURITY',
        name: 'Example ETF',
        assignedClassificationId: 'technology',
        assignedClassificationName: 'Technology',
        nested: true,
        assignmentWeight: 0.5,
        contributionValue: { amount: 50, currency: 'EUR' },
      },
    ],
  };
}

function unassignedClassificationFixture(): ClassificationDetail {
  return {
    id: '$unassigned$',
    name: 'Without classification',
    parentId: null,
    unassigned: true,
    currentValue: { amount: 20, currency: 'EUR' },
    percentage: 0.1,
    targetPercentage: 0,
    contributions: [
      {
        investmentVehicleId: 'security-2',
        type: 'SECURITY',
        name: 'Example World ETF',
        assignedClassificationId: '$unassigned$',
        assignedClassificationName: 'Without classification',
        nested: false,
        assignmentWeight: 0.2,
        contributionValue: { amount: 20, currency: 'EUR' },
      },
    ],
  };
}

function securityClassificationsFixture(mode: 'AUTO' | 'MANUAL' = 'AUTO', status = 'PROPOSED'): SecurityClassifications {
  return {
    securityId: 'security-1', securityName: 'NVIDIA', taxonomies: [{
      taxonomyId: 'auto-sector', taxonomyKey: 'AUTO_SECTOR', taxonomyName: 'Sector', mode,
      status: status as 'PROPOSED' | 'CURRENT', assignments: mode === 'MANUAL'
        ? [{ classificationId: 'industrials', name: 'Industrials', weight: 100 }] : [],
      proposal: status === 'PROPOSED'
        ? [{ classificationId: null, name: 'Information Technology', weight: 100 }] : [],
      provider: 'YAHOO', providerVersion: 'quote-summary-v1', asOfDate: '2026-08-14',
      lastRefreshedAt: '2026-08-14T08:00:00Z', message: null,
    }],
  };
}
