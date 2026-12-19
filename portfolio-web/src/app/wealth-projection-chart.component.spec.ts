import { TestBed } from '@angular/core/testing';

import { WealthProjectionChartComponent } from './wealth-projection-chart.component';
import { WealthProjectionChartRenderer } from './wealth-projection-chart.renderer';

describe('WealthProjectionChartComponent', () => {
  it('updates an existing chart for new scenario values, inflation mode and locale', () => {
    const comparison = { destroy: vi.fn(), updateComparison: vi.fn(), activateX: vi.fn(), clearActive: vi.fn() };
    const composition = { destroy: vi.fn(), updateComposition: vi.fn(), activateX: vi.fn(), clearActive: vi.fn() };
    const renderer = { comparison: vi.fn(() => comparison), composition: vi.fn(() => composition) };
    TestBed.configureTestingModule({ imports: [WealthProjectionChartComponent], providers: [{ provide: WealthProjectionChartRenderer, useValue: renderer }] });
    const f = TestBed.createComponent(WealthProjectionChartComponent);
    f.componentRef.setInput('currency', 'EUR'); f.componentRef.setInput('locale', 'en'); f.componentRef.setInput('label', 'Projection'); f.detectChanges();
    f.componentRef.setInput('real', true); f.componentRef.setInput('locale', 'de'); f.detectChanges();
    expect(renderer.comparison).toHaveBeenCalledOnce(); expect(comparison.updateComparison).toHaveBeenCalledWith([], true, 'EUR', 'de');
    expect(comparison.destroy).not.toHaveBeenCalled();
    f.componentRef.setInput('kind', 'composition'); f.detectChanges(); expect(comparison.destroy).toHaveBeenCalledOnce();
    f.componentRef.setInput('currency', 'USD'); f.detectChanges();
    expect(renderer.composition).toHaveBeenCalledOnce(); expect(composition.updateComposition).toHaveBeenCalledWith([], 'USD', 'de');
    f.destroy(); expect(composition.destroy).toHaveBeenCalledOnce();
  });

  it('switches between comparison and composition renderers', async () => {
    const renderer = { comparison: vi.fn(() => ({ destroy: vi.fn() })), composition: vi.fn(() => ({ destroy: vi.fn() })) };
    await TestBed.configureTestingModule({ imports: [WealthProjectionChartComponent],
      providers: [{ provide: WealthProjectionChartRenderer, useValue: renderer }] }).compileComponents();
    const fixture = TestBed.createComponent(WealthProjectionChartComponent);
    fixture.componentRef.setInput('currency', 'EUR'); fixture.componentRef.setInput('locale', 'en');
    fixture.componentRef.setInput('label', 'Projection'); fixture.detectChanges();
    expect(renderer.comparison).toHaveBeenCalledOnce();
    fixture.componentRef.setInput('kind', 'composition'); fixture.detectChanges();
    expect(renderer.composition).toHaveBeenCalledOnce();
  });
});
