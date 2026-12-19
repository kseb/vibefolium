import { TestBed } from '@angular/core/testing';
import { Subject, of, throwError } from 'rxjs';

import { PortfolioApiService } from './portfolio-api.service';
import { RebalancePreview } from './portfolio-api.types';
import { RebalancePreviewComponent } from './rebalance-preview.component';

function preview(): RebalancePreview {
  const money = (amount: number) => ({ amount, currency: 'EUR' });
  return {
    mode: 'FULL_REBALANCE', optimization: null,
    taxonomyId: 'taxonomy-1', taxonomyName: 'Allocation', valuationDate: '2026-09-06',
    requestedAmount: money(40), currentTotalValue: money(100), classifiedValue: money(100), unassignedValue: money(0),
    solverStatus: 'EXACT', adjustments: [
      { investmentVehicleId: 'a', type: 'SECURITY', name: 'ETF', adjustment: money(-30), exact: true, ambiguous: false },
      { investmentVehicleId: 'b', type: 'ACCOUNT', name: 'Cash', adjustment: money(70), exact: true, ambiguous: false },
    ], totalPositiveAdjustments: money(70), totalNegativeAdjustments: money(-30), netAdjustment: money(40),
    residual: money(0), containsNegativeAdjustments: true, anyAmbiguous: false, anyInexact: false,
    compatibility: 'REQUIRES_REDUCTIONS', warnings: [],
  };
}

describe('RebalancePreviewComponent', () => {
  async function setup(full = true) {
    const api = { previewDatabaseRebalance: vi.fn(() => of(preview())) };
    await TestBed.configureTestingModule({
      imports: [RebalancePreviewComponent], providers: [{ provide: PortfolioApiService, useValue: api }],
    }).compileComponents();
    const fixture = TestBed.createComponent(RebalancePreviewComponent);
    fixture.componentRef.setInput('workspaceId', 'workspace-1');
    fixture.componentRef.setInput('taxonomyId', 'taxonomy-1');
    fixture.componentRef.setInput('currency', 'EUR');
    fixture.componentRef.setInput('locale', 'en-US');
    if (full) fixture.componentInstance.mode = 'FULL_REBALANCE';
    fixture.detectChanges();
    (fixture.nativeElement.querySelector('button') as HTMLButtonElement).click();
    fixture.detectChanges();
    await fixture.whenStable();
    return { fixture, api };
  }

  function newMoney(): RebalancePreview {
    const result = preview();
    const money = (amount: number) => ({ amount, currency: 'EUR' });
    result.mode = 'INVEST_NEW_MONEY'; result.solverStatus = 'OPTIMIZED';
    result.adjustments = [{ investmentVehicleId: 'b', type: 'SECURITY', name: 'Europe ETF', adjustment: money(40), exact: null, ambiguous: null }];
    result.totalPositiveAdjustments = money(40); result.totalNegativeAdjustments = money(0);
    result.containsNegativeAdjustments = false; result.compatibility = 'BUY_ONLY_COMPATIBLE';
    result.optimization = {
      status: 'OPTIMIZED', objective: 'RMS_CLASSIFICATION_DEVIATION_TOTAL_RELATIVE',
      totalAllocated: money(40), projectedPortfolioValue: money(140), projectedUnassignedValue: money(0),
      errorBefore: .4, errorAfter: .2, improvement: .2, exactTargetReachable: false,
      purchaseCount: 1, continuousOptimalityGap: 0,
      classifications: [{ id: 'europe', name: 'Europe', parentId: 'root', actualBefore: money(0), targetBefore: money(50),
        actualAfter: money(40), targetAfter: money(70), percentageBefore: 0, targetPercentageBefore: .5,
        percentageAfter: 40 / 140, targetPercentageAfter: .5, deviationBefore: -.5, deviationAfter: -30 / 140 }],
    };
    return result;
  }

  it('defaults to new money and displays exact spend, purchases and before/after targets', async () => {
    const { fixture, api } = await setup(false);
    expect(fixture.componentInstance.mode).toBe('INVEST_NEW_MONEY');
    api.previewDatabaseRebalance.mockReturnValue(of(newMoney()));
    fixture.componentInstance.amount = 40;
    fixture.nativeElement.querySelector('form').dispatchEvent(new Event('submit'));
    fixture.detectChanges();
    expect(api.previewDatabaseRebalance).toHaveBeenCalledWith('workspace-1', 'taxonomy-1', {
      mode: 'INVEST_NEW_MONEY', amount: { amount: 40, currency: 'EUR' }, candidatePolicy: 'BROAD_ETFS',
      taxonomies: [
        { taxonomy: 'REGION', enabled: true, priority: 'HIGH' },
        { taxonomy: 'SECTOR', enabled: false, priority: 'MEDIUM' },
        { taxonomy: 'ASSET_CLASS', enabled: false, priority: 'MEDIUM' },
        { taxonomy: 'COUNTRY', enabled: false, priority: 'LOW' },
      ],
    });
    const text = fixture.nativeElement.textContent;
    expect(text).toContain('Recommended purchases'); expect(text).toContain('Europe ETF');
    expect(text).toContain('+€40.00'); expect(text).toContain('Total allocated');
    expect(text).toContain('€140.00'); expect(text).toContain('Allocation effect');
    expect(text).toContain('28.57%'); expect(text).toContain('Target before'); expect(text).toContain('Target after');
    expect(text).toContain('improves the allocation'); expect(text).toContain('webapp optimization');
    expect(text).not.toContain('Ambiguous'); expect(text).not.toContain('BUY_ONLY_COMPATIBLE');
    expect(text).not.toContain('Use zero'); expect(text).not.toContain('Negative adjustments');
  });

  it('defaults to broad ETFs, sends policy changes and cancels stale requests', async () => {
    const { fixture, api } = await setup(false);
    expect(fixture.componentInstance.candidatePolicy).toBe('BROAD_ETFS');
    expect(fixture.nativeElement.querySelector('input[aria-label="Broad ETFs only"]').checked).toBe(true);
    const pending = new Subject<RebalancePreview>();
    api.previewDatabaseRebalance.mockReturnValue(pending);
    fixture.componentInstance.calculate();
    fixture.nativeElement.querySelector('input[aria-label="All ETFs"]').click();
    await fixture.whenStable();
    pending.next(newMoney()); fixture.detectChanges();
    expect(fixture.componentInstance.result()).toBeNull();
    fixture.componentInstance.calculate();
    expect(api.previewDatabaseRebalance).toHaveBeenLastCalledWith('workspace-1', 'taxonomy-1',
      expect.objectContaining({ candidatePolicy: 'ETFS' }));
  });

  it('shows compact policy counts and missing exposures without exclusion details', async () => {
    const { fixture, api } = await setup(false);
    const result = newMoney();
    result.optimization!.candidateUniverse = { policy: 'BROAD_ETFS', evaluatedCount: 42, eligibleCount: 5,
      exclusionCounts: { INDIVIDUAL_EQUITY: 37 },
      exclusions: [{ investmentVehicleId: 'stock', name: 'Example Retail', instrumentType: 'INDIVIDUAL_EQUITY', reason: 'INDIVIDUAL_EQUITY' }] };
    result.optimization!.missingEligibleInstruments = [{ taxonomy: 'REGION', taxonomyId: 'region', classificationId: 'asia',
      classification: 'Asia Pacific', targetWeight: .2, currentWeight: .05, reason: 'No eligible broad ETF provides sufficient exposure' }];
    api.previewDatabaseRebalance.mockReturnValue(of(result));
    fixture.componentInstance.calculate(); fixture.detectChanges();
    const text = fixture.nativeElement.textContent;
    expect(text).toContain('5 of 42'); expect(text).toContain('Investment universe');
    expect(text).toContain('Asia Pacific'); expect(text).toContain('currently available broad ETFs');
    expect(text).not.toContain('Example Retail'); expect(text).not.toContain('INDIVIDUAL_EQUITY');
    expect(text.indexOf('Missing investment exposures')).toBeGreaterThan(text.indexOf('Recommended purchases'));
    result.optimization!.status = 'NO_ELIGIBLE_VEHICLES';
    result.adjustments = [];
    fixture.componentInstance.calculate(); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Asia Pacific');
  });

  it('supports independent priorities, cancels stale previews and explains geographic overlap', async () => {
    const { fixture, api } = await setup(false);
    expect(fixture.nativeElement.textContent).toContain('Consider these targets');
    expect(fixture.nativeElement.textContent).not.toContain('geography more influence');
    const pending = new Subject<RebalancePreview>();
    api.previewDatabaseRebalance.mockReturnValue(pending);
    fixture.componentInstance.calculate();
    const country = fixture.nativeElement.querySelector('input[aria-label="Country targets"]') as HTMLInputElement;
    country.click(); await fixture.whenStable();
    pending.next(newMoney()); fixture.detectChanges();
    expect(fixture.componentInstance.result()).toBeNull();
    expect(fixture.nativeElement.textContent).toContain('geography more influence');
    const sectorEnabled = fixture.nativeElement.querySelector('input[aria-label="Sector targets"]') as HTMLInputElement;
    sectorEnabled.click(); await fixture.whenStable();
    const sector = fixture.nativeElement.querySelector('select[aria-label="Sector priority"]') as HTMLSelectElement;
    sector.value = 'HIGH'; sector.dispatchEvent(new Event('change')); await fixture.whenStable();
    fixture.componentInstance.calculate();
    expect(api.previewDatabaseRebalance).toHaveBeenLastCalledWith('workspace-1', 'taxonomy-1', expect.objectContaining({
      taxonomies: expect.arrayContaining([
        { taxonomy: 'SECTOR', enabled: true, priority: 'HIGH' },
        { taxonomy: 'COUNTRY', enabled: true, priority: 'LOW' },
      ]),
    }));
  });

  it('initially selects the displayed managed taxonomy only', async () => {
    const { fixture } = await setup(false);
    fixture.componentRef.setInput('taxonomyId', 'portfolio-web:auto-sector');
    fixture.detectChanges(); await fixture.whenStable();
    expect(fixture.componentInstance.taxonomies.filter(target => target.enabled).map(target => target.taxonomy))
      .toEqual(['SECTOR']);
    (fixture.nativeElement.querySelector('button') as HTMLButtonElement).click();
    fixture.detectChanges(); await fixture.whenStable(); fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('input[aria-label="Sector targets"]').checked).toBe(true);
    expect(fixture.nativeElement.querySelector('input[aria-label="Region targets"]').checked).toBe(false);
  });

  it('rejects an empty target selection', async () => {
    const { fixture, api } = await setup(false);
    fixture.componentInstance.taxonomies.forEach(t => t.enabled = false);
    fixture.componentInstance.calculate();
    expect(fixture.componentInstance.error()).toContain('Select at least one taxonomy');
    expect(api.previewDatabaseRebalance).not.toHaveBeenCalled();
  });

  it('shows the combined compromise, worsening, category changes and excluded targets', async () => {
    const { fixture, api } = await setup(false);
    const result = newMoney();
    result.optimization!.combined = { objectiveBefore: .1875, objectiveAfter: .01171875, improvement: .17578125, relativeImprovement: .9375 };
    result.optimization!.taxonomies = [
      { taxonomy: 'REGION', taxonomyId: 'r', name: 'Region', priority: 'HIGH', normalizedWeight: .75,
        relevantClassificationCount: 2, errorBefore: .5, errorAfter: .0625, improvement: .4375, relativeImprovement: .875,
        impact: 'IMPROVED', exclusionReason: null, classifications: result.optimization!.classifications },
      { taxonomy: 'SECTOR', taxonomyId: 's', name: 'Sector', priority: 'LOW', normalizedWeight: .25,
        relevantClassificationCount: 2, errorBefore: 0, errorAfter: .1875, improvement: -.1875, relativeImprovement: null,
        impact: 'WORSENED', exclusionReason: null, classifications: [] },
      { taxonomy: 'COUNTRY', taxonomyId: 'c', name: 'Country', priority: 'LOW', normalizedWeight: 0,
        relevantClassificationCount: 0, errorBefore: null, errorAfter: null, improvement: null, relativeImprovement: null,
        impact: 'EXCLUDED', exclusionReason: 'Missing targets', classifications: [] },
    ];
    api.previewDatabaseRebalance.mockReturnValue(of(result));
    fixture.componentInstance.calculate(); fixture.detectChanges();
    const text = fixture.nativeElement.textContent;
    expect(text).toContain('Target impact'); expect(text).toContain('weighted compromise');
    expect(text).toContain('Combined objective'); expect(text).toContain('93.75%');
    expect(text).toContain('Improved'); expect(text).toContain('Worsened');
    expect(text).toContain('Category changes'); expect(text).toContain('Europe');
    expect(text).toContain('Excluded: Missing targets');
    expect(text).not.toContain('perfectly balanced');
  });

  it('switching modes cancels a pending preview and uses the full solver on retry', async () => {
    const { fixture, api } = await setup(false);
    const response = new Subject<RebalancePreview>();
    api.previewDatabaseRebalance.mockReturnValue(response);
    fixture.componentInstance.calculate();
    const select = fixture.nativeElement.querySelector('select') as HTMLSelectElement;
    select.value = 'FULL_REBALANCE'; select.dispatchEvent(new Event('change'));
    await fixture.whenStable();
    response.next(newMoney()); fixture.detectChanges();
    expect(fixture.componentInstance.result()).toBeNull(); expect(fixture.componentInstance.pending()).toBe(false);
    expect(fixture.componentInstance.mode).toBe('FULL_REBALANCE');
    api.previewDatabaseRebalance.mockReturnValue(of(preview()));
    fixture.componentInstance.calculate(); fixture.detectChanges();
    expect(api.previewDatabaseRebalance).toHaveBeenLastCalledWith('workspace-1', 'taxonomy-1', { mode: 'FULL_REBALANCE', amount: { amount: 2000, currency: 'EUR' } });
    expect(fixture.nativeElement.textContent).toContain('also require reductions');
  });

  it('rejects nonpositive amounts for new money', async () => {
    const { fixture, api } = await setup(false);
    for (const amount of [0, -1]) {
      fixture.componentInstance.amount = amount; fixture.componentInstance.calculate();
      expect(fixture.componentInstance.error()).toContain('positive investment amount');
    }
    expect(api.previewDatabaseRebalance).not.toHaveBeenCalled();
  });

  it('uses target-fit diagnostics rather than exact spending to claim targets reached', async () => {
    const { fixture, api } = await setup(false);
    const result = newMoney(); result.optimization!.exactTargetReachable = true;
    api.previewDatabaseRebalance.mockReturnValue(of(result));
    fixture.componentInstance.calculate(); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('within one cent per classification');
    result.optimization!.exactTargetReachable = false; result.optimization!.improvement = -.01;
    fixture.componentInstance.calculate(); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('improves the allocation');
    expect(fixture.nativeElement.textContent).toContain('targets are not fully reached');
  });

  it('shows unsupported new-money results without a successful purchase claim', async () => {
    const { fixture, api } = await setup(false);
    const result = newMoney(); result.optimization!.status = 'NO_ELIGIBLE_VEHICLES';
    result.warnings = ['No eligible assigned investment vehicles are available']; result.adjustments = [];
    api.previewDatabaseRebalance.mockReturnValue(of(result));
    fixture.componentInstance.calculate(); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('No eligible assigned investment vehicles');
    expect(fixture.nativeElement.textContent).toContain('No purchase proposal');
    expect(fixture.nativeElement.textContent).not.toContain('Recommended purchases');
    expect(fixture.nativeElement.textContent).not.toContain('improves the allocation');
  });

  it('keeps one-cent purchases visible and invalidates results after targets change', async () => {
    const { fixture, api } = await setup(false);
    const result = newMoney(); result.adjustments[0].adjustment.amount = .01;
    result.optimization!.totalAllocated.amount = .01;
    api.previewDatabaseRebalance.mockReturnValue(of(result));
    fixture.componentInstance.calculate(); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('+€0.01');
    fixture.componentRef.setInput('dataVersion', 2); fixture.detectChanges();
    expect(fixture.componentInstance.result()).toBeNull();
  });

  it('submits new cashflow and displays signed reductions without execution actions', async () => {
    const { fixture, api } = await setup();
    expect(api.previewDatabaseRebalance).not.toHaveBeenCalled();
    const input = fixture.nativeElement.querySelector('input') as HTMLInputElement;
    input.value = '40';
    input.dispatchEvent(new Event('input'));
    await fixture.whenStable();
    fixture.nativeElement.querySelector('form').dispatchEvent(new Event('submit'));
    fixture.detectChanges();
    expect(api.previewDatabaseRebalance).toHaveBeenCalledWith('workspace-1', 'taxonomy-1', {
      mode: 'FULL_REBALANCE', amount: { amount: 40, currency: 'EUR' },
    });
    const text = fixture.nativeElement.textContent;
    expect(text).toContain('Portfolio Performance-style');
    expect(text).toContain('also require reductions');
    expect(text).toContain('-€30.00');
    expect(text).toContain('+€70.00');
    expect(text).toContain('Account');
    expect(text).toContain('Requested investment');
    expect(text).toContain('Existing account cash');
    expect(fixture.nativeElement.querySelectorAll('tbody tr')).toHaveLength(2);
    expect(fixture.nativeElement.querySelectorAll('button')).toHaveLength(2);
  });

  it('renders ambiguity, inexactness, warnings and unmodified residual separately', async () => {
    const { fixture, api } = await setup();
    const result = preview();
    result.anyInexact = true; result.anyAmbiguous = true; result.solverStatus = 'INEXACT_AMBIGUOUS';
    result.adjustments[0].exact = false; result.adjustments[0].ambiguous = true;
    result.residual.amount = -0.01;
    result.warnings = ['Child target weights must total 100%'];
    api.previewDatabaseRebalance.mockReturnValue(of(result));
    fixture.componentInstance.calculate(); fixture.detectChanges();
    const text = fixture.nativeElement.textContent;
    expect(text).toContain('Inexact · Ambiguous');
    expect(text).toContain('Child target weights must total 100%');
    expect(text).toContain('-€0.01');
    expect(text).toContain('has not been redistributed');
  });

  it('describes an empty nonnegative result without claiming full allocation', async () => {
    const { fixture, api } = await setup();
    const result = preview();
    result.adjustments = []; result.containsNegativeAdjustments = false;
    result.compatibility = 'BUY_ONLY_COMPATIBLE'; result.solverStatus = 'NO_ADJUSTMENTS';
    result.netAdjustment.amount = 0; result.residual.amount = 40;
    api.previewDatabaseRebalance.mockReturnValue(of(result));
    fixture.componentInstance.calculate(); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('BUY_ONLY_COMPATIBLE');
    expect(fixture.nativeElement.textContent).toContain('not a no-selling optimization');
    expect(fixture.nativeElement.textContent).toContain('No adjustments were returned');
  });

  it('cancels stale results when amount changes', async () => {
    const { fixture, api } = await setup();
    const response = new Subject<RebalancePreview>();
    api.previewDatabaseRebalance.mockReturnValue(response);
    fixture.componentInstance.calculate(); fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Calculating…');
    const input = fixture.nativeElement.querySelector('input') as HTMLInputElement;
    input.value = '60'; input.dispatchEvent(new Event('input'));
    await fixture.whenStable();
    response.next(preview()); fixture.detectChanges();
    expect(fixture.componentInstance.result()).toBeNull();
    expect(fixture.componentInstance.pending()).toBe(false);
  });

  it('cancels a pending response when taxonomy changes', async () => {
    const { fixture, api } = await setup();
    const response = new Subject<RebalancePreview>();
    api.previewDatabaseRebalance.mockReturnValue(response);
    fixture.componentInstance.calculate();
    fixture.componentRef.setInput('taxonomyId', 'another'); fixture.detectChanges();
    response.next(preview()); fixture.detectChanges();
    expect(fixture.componentInstance.result()).toBeNull();
    expect(fixture.componentInstance.open()).toBe(false);
  });

  it('displays backend validation failures and permits retry', async () => {
    const { fixture, api } = await setup();
    api.previewDatabaseRebalance.mockReturnValue(throwError(() => ({ error: { message: 'Investment currency must equal workspace currency EUR' } })));
    fixture.componentInstance.calculate(); fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[role=alert]').textContent).toContain('workspace currency EUR');
    expect(fixture.componentInstance.pending()).toBe(false);
    api.previewDatabaseRebalance.mockReturnValue(of(preview()));
    fixture.componentInstance.calculate(); fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('[role=alert]')).toBeNull();
  });

  it('passes zero and signed withdrawals and rejects an empty amount', async () => {
    const { fixture, api } = await setup();
    for (const amount of [0, -20]) {
      fixture.componentInstance.amount = amount; fixture.componentInstance.calculate();
      expect(api.previewDatabaseRebalance).toHaveBeenLastCalledWith('workspace-1', 'taxonomy-1', { mode: 'FULL_REBALANCE', amount: { currency: 'EUR', amount } });
    }
    fixture.componentInstance.amount = null; fixture.componentInstance.calculate();
    expect(api.previewDatabaseRebalance).toHaveBeenCalledTimes(2);
    expect(fixture.componentInstance.error()).toContain('Enter an investment amount');
  });
});
