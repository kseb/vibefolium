import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { BehaviorSubject, of } from 'rxjs';

import { WealthProjectionResult, WealthProjectionSettings } from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';
import { WealthProjectionChartRenderer } from './wealth-projection-chart.renderer';
import { WealthProjectionComponent } from './wealth-projection.component';

describe('WealthProjectionComponent', () => {
  const settings = new Map<string, WealthProjectionSettings>();
  const params = new BehaviorSubject(convertToParamMap({ workspaceId: 'workspace-1' }));
  const api = {
    getWealthProjection: vi.fn((_workspaceId: string, _request: object) => of(projectionFixture())),
    getWealthProjectionSettings: vi.fn((workspaceId: string) => of(settings.get(workspaceId) ?? null)),
    saveWealthProjectionSettings: vi.fn(async (workspaceId: string, value: WealthProjectionSettings) => {
      settings.set(workspaceId, value);
    }),
  };
  const renderer = {
    comparison: vi.fn(() => ({ destroy: vi.fn() })),
    composition: vi.fn(() => ({ destroy: vi.fn() })),
  };

  beforeEach(async () => {
    settings.clear();
    params.next(convertToParamMap({ workspaceId: 'workspace-1' }));
    vi.clearAllMocks();
    await TestBed.configureTestingModule({
      imports: [WealthProjectionComponent],
      providers: [provideRouter([]), { provide: PortfolioApiService, useValue: api },
        { provide: WealthProjectionChartRenderer, useValue: renderer },
        { provide: ActivatedRoute, useValue: { paramMap: params } }],
    }).compileComponents();
  });

  it('renders scenario headlines, decomposition, milestones, history, and the disclaimer', async () => {
    const fixture = TestBed.createComponent(WealthProjectionComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const content = fixture.nativeElement.textContent;
    expect(content).toContain('Wealth Projection');
    expect(content).toContain('Projected wealth in 20 years');
    expect(content).toContain('Future contributions');
    expect(content).toContain('Projected investment growth');
    expect(content).toContain("Value in today's money");
    expect(content).toContain('Historical returns are not a forecast of future returns.');
    expect(content).toContain('Annualized TTWROR');
    expect(content).toContain('Sep 2032');
    expect(renderer.comparison).toHaveBeenCalled();
    expect(renderer.composition).toHaveBeenCalled();
    expect(api.getWealthProjection.mock.calls[0][1]).toMatchObject({ monthlyContribution: 2000, horizonYears: 20,
      annualInflation: 0.02, primaryScenario: 'BASE' });
    expect(api.saveWealthProjectionSettings).not.toHaveBeenCalled();
  });

  it('requests and restores a target date and can switch back to years', async () => {
    const fixture = TestBed.createComponent(WealthProjectionComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    const horizon = fixture.nativeElement.querySelector('.controls select') as HTMLSelectElement;
    horizon.value = 'date';
    horizon.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    const date = fixture.nativeElement.querySelector('input[type=date]') as HTMLInputElement;
    const projected = projectionFixture();
    for (const scenario of projected.scenarios) {
      const end = scenario.points.at(-1);
      if (end) end.year = null;
    }
    api.getWealthProjection.mockReturnValueOnce(of(projected));
    date.value = '2046-08-31';
    date.dispatchEvent(new Event('input'));
    date.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(api.getWealthProjection).toHaveBeenLastCalledWith('workspace-1', expect.objectContaining({ targetDate: date.value }));
    expect(fixture.nativeElement.textContent).toContain('Projected wealth on');
    expect(fixture.componentInstance.tablePoints().at(-1)?.date).toBe(date.value);
    fixture.componentInstance.loadSettings();
    expect(fixture.componentInstance.targetDate).toBe('2046-08-31');
    fixture.componentInstance.selectHorizon('10');
    expect(settings.get('workspace-1')).toMatchObject({ horizonYears: 10, targetDate: null });
  });

  it('saves the controls and restores them when switching portfolios or reopening the page', async () => {
    const fixture = TestBed.createComponent(WealthProjectionComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    const component = fixture.componentInstance;
    const monthly = fixture.nativeElement.querySelector('.controls input[type=number]') as HTMLInputElement;
    monthly.value = '3000';
    monthly.dispatchEvent(new Event('input'));
    monthly.dispatchEvent(new Event('change'));
    const horizon = fixture.nativeElement.querySelector('.controls select') as HTMLSelectElement;
    horizon.value = '30';
    horizon.dispatchEvent(new Event('change'));
    component.inflationEnabled = false;
    component.annualInflationPercent = 3.5;
    component.scenarioControls.find(s => s.id === 'CUSTOM')!.annualReturnPercent = 9;
    component.scenarioControls.find(s => s.id === 'HIGH')!.selected = false;
    component.selectPrimary('CONSERVATIVE');
    component.selectChartMode(true);

    expect(api.getWealthProjection).toHaveBeenLastCalledWith('workspace-1', expect.objectContaining({
      monthlyContribution: 3000, horizonYears: 30, annualInflation: null, primaryScenario: 'CONSERVATIVE',
    }));
    expect(settings.get('workspace-1')).toMatchObject({
      monthlyContribution: 3000, horizonYears: 30, inflationEnabled: false, annualInflationPercent: 3.5,
      primaryScenario: 'CONSERVATIVE', realChart: true,
      scenarios: { CUSTOM: { selected: false, annualReturnPercent: 9 }, HIGH: { selected: false } },
    });

    params.next(convertToParamMap({ workspaceId: 'workspace-2' }));
    expect(api.getWealthProjection).toHaveBeenLastCalledWith('workspace-2', expect.objectContaining({
      monthlyContribution: 2000, horizonYears: 20, annualInflation: 0.02, primaryScenario: 'BASE',
    }));
    expect(component.realChart).toBe(false);
    expect(settings.has('workspace-2')).toBe(false);
    fixture.destroy();

    params.next(convertToParamMap({ workspaceId: 'workspace-1' }));
    const reopened = TestBed.createComponent(WealthProjectionComponent).componentInstance;
    expect(api.getWealthProjection).toHaveBeenLastCalledWith('workspace-1', expect.objectContaining({
      monthlyContribution: 3000, horizonYears: 30, annualInflation: null, primaryScenario: 'CONSERVATIVE',
      scenarios: expect.not.arrayContaining([expect.objectContaining({ id: 'HIGH' })]),
    }));
    expect(reopened.realChart).toBe(true);
    expect(reopened.annualInflationPercent).toBe(3.5);
    expect(reopened.scenarioControls.find(s => s.id === 'CUSTOM')?.annualReturnPercent).toBe(9);
  });
});

function projectionFixture(): WealthProjectionResult {
  const money = (amount: number) => ({ amount, currency: 'EUR' });
  const points = [
    { date: '2026-08-10', year: 0, nominalPortfolioValue: money(200000), inflationAdjustedPortfolioValue: money(200000), currentPortfolioBase: money(200000), futureContributions: money(0), investmentGrowth: money(0) },
    { date: '2046-08-31', year: 20, nominalPortfolioValue: money(1420000), inflationAdjustedPortfolioValue: money(956000), currentPortfolioBase: money(200000), futureContributions: money(480000), investmentGrowth: money(740000) },
  ];
  return {
    valuationDate: '2026-08-10', currentPortfolioValue: money(200000), workspaceCurrency: 'EUR',
    historicalPerformance: { cumulativeTtwror: 0.45, annualizedTtwror: 0.128, annualizedIrr: 0.14,
      historyStartDate: '2020-01-01', annualizationAvailable: true },
    monthlyContribution: money(2000), annualInflation: 0.02, horizonYears: 20, primaryScenario: 'BASE', warnings: [],
    scenarios: [{ id: 'BASE', returnMode: 'MANUAL', annualReturn: 0.07, available: true, unavailableReason: null,
      points, milestones: [{ amount: money(250000), alreadyReached: false, crossingDate: '2027-03-31' },
        { amount: money(500000), alreadyReached: false, crossingDate: '2032-09-30' }] }],
  };
}
