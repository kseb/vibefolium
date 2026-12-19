import { TestBed } from '@angular/core/testing';

import { PerformanceChartComponent } from './performance-chart.component';
import { PerformanceChartRenderer } from './performance-chart.renderer';
import { PerformancePoint } from './portfolio-api.types';
import { ChartSyncService } from './chart-sync.service';

type CreateCall = Parameters<PerformanceChartRenderer['create']>;

describe('PerformanceChartComponent', () => {
  it('passes the backend time series to the isolated chart renderer', async () => {
    const destroy = vi.fn();
    const renderer = { create: vi.fn(() => ({ destroy, update: vi.fn() })) };
    await TestBed.configureTestingModule({
      imports: [PerformanceChartComponent],
      providers: [{ provide: PerformanceChartRenderer, useValue: renderer }],
    }).compileComponents();

    const points: PerformancePoint[] = [
      { date: '2026-01-01', value: { amount: 100, currency: 'EUR' }, performance: 0 },
      { date: '2026-01-02', value: { amount: 105, currency: 'EUR' }, performance: 0.05 },
    ];
    const fixture = TestBed.createComponent(PerformanceChartComponent);
    fixture.componentRef.setInput('points', points);
    fixture.componentRef.setInput('mode', 'performance');
    fixture.componentRef.setInput('currency', 'EUR');
    fixture.componentRef.setInput('locale', 'en');
    fixture.componentRef.setInput('label', 'Accumulated performance');
    fixture.detectChanges();

    expect(renderer.create).toHaveBeenCalledOnce();
    const call = renderer.create.mock.calls[0] as unknown as CreateCall;
    expect(call[1]).toBe(points);
    expect(call[2]).toBe('performance');
  });

  it('updates data and locale in the existing chart and only changes sync registration when needed', () => {
    const handle = { update: vi.fn(), destroy: vi.fn(), activateX: vi.fn(), clearActive: vi.fn() };
    const renderer = { create: vi.fn(() => handle) };
    const unregister = vi.fn();
    const sync = { register: vi.fn(() => unregister), activate: vi.fn(), clear: vi.fn() };
    TestBed.configureTestingModule({ imports: [PerformanceChartComponent], providers: [
      { provide: PerformanceChartRenderer, useValue: renderer }, { provide: ChartSyncService, useValue: sync },
    ] });
    const f = TestBed.createComponent(PerformanceChartComponent);
    f.componentRef.setInput('currency', 'EUR'); f.componentRef.setInput('label', 'Value'); f.componentRef.setInput('syncGroup', 'first'); f.detectChanges();
    const points: PerformancePoint[] = [{ date: '2026-01-01', value: { amount: 100, currency: 'EUR' }, performance: .1 }];
    f.componentRef.setInput('points', points); f.componentRef.setInput('mode', 'performance'); f.componentRef.setInput('locale', 'de'); f.detectChanges();
    expect(renderer.create).toHaveBeenCalledOnce(); expect(handle.destroy).not.toHaveBeenCalled();
    expect(handle.update).toHaveBeenLastCalledWith(points, 'performance', 'EUR', 'de');
    expect(sync.register).toHaveBeenCalledOnce();
    f.componentRef.setInput('syncGroup', 'second'); f.detectChanges();
    expect(unregister).toHaveBeenCalledOnce(); expect(sync.register).toHaveBeenLastCalledWith('second', handle);
    f.destroy(); expect(handle.destroy).toHaveBeenCalledOnce(); expect(unregister).toHaveBeenCalledTimes(2);
  });

  it('registers a sync group and forwards semantic hover values', async () => {
    const handle = { destroy: vi.fn(), update: vi.fn(), activateX: vi.fn(), clearActive: vi.fn() };
    const renderer = { create: vi.fn(() => handle) };
    const unregister = vi.fn();
    const sync = { register: vi.fn(() => unregister), activate: vi.fn(), clear: vi.fn() };
    await TestBed.configureTestingModule({
      imports: [PerformanceChartComponent],
      providers: [
        { provide: PerformanceChartRenderer, useValue: renderer },
        { provide: ChartSyncService, useValue: sync },
      ],
    }).compileComponents();

    const fixture = TestBed.createComponent(PerformanceChartComponent);
    fixture.componentRef.setInput('currency', 'EUR');
    fixture.componentRef.setInput('label', 'Value');
    fixture.componentRef.setInput('syncGroup', 'performance');
    fixture.detectChanges();

    expect(sync.register).toHaveBeenCalledWith('performance', handle);
    const interaction = (renderer.create.mock.calls[0] as unknown as CreateCall)[5]!;
    interaction.hover('2026-09-11');
    expect(sync.activate).toHaveBeenCalledWith('performance', '2026-09-11', handle);

    fixture.componentInstance.clearHover();
    expect(handle.clearActive).toHaveBeenCalledOnce();
    expect(sync.clear).toHaveBeenCalledWith('performance', handle);
    fixture.destroy();
    expect(unregister).toHaveBeenCalledOnce();
  });

  it('previews and emits sorted dates for drags in both directions and ignores clicks and cancellation', () => {
    const from = { x: 30, date: '2024-02-03' };
    const to = { x: 120, date: '2024-06-10' };
    const chart = { update: vi.fn(), destroy: vi.fn(), showRange: vi.fn(),
      rangePosition: vi.fn((event: PointerEvent) => event.clientX < to.x ? from : to) };
    TestBed.configureTestingModule({ imports: [PerformanceChartComponent], providers: [
      { provide: PerformanceChartRenderer, useValue: { create: vi.fn(() => chart) } },
    ] });
    const fixture = TestBed.createComponent(PerformanceChartComponent);
    fixture.componentRef.setInput('rangeSelectable', true);
    fixture.detectChanges();
    const selected = vi.fn();
    fixture.componentInstance.rangeSelected.subscribe(selected);
    const canvas: HTMLCanvasElement = fixture.nativeElement.querySelector('canvas');
    canvas.setPointerCapture = vi.fn();
    canvas.hasPointerCapture = vi.fn(() => true);
    canvas.releasePointerCapture = vi.fn();
    const pointer = (name: string, x: number, pointerType = 'mouse') =>
      canvas.dispatchEvent(new PointerEvent(name, { clientX: x, pointerId: 1, button: 0, pointerType }));

    pointer('pointerdown', from.x);
    pointer('pointermove', to.x);
    expect(chart.showRange).toHaveBeenLastCalledWith(from.x, to.x);
    expect(selected).not.toHaveBeenCalled();
    const refreshedPoints: PerformancePoint[] = [
      { date: from.date, value: { amount: 100, currency: 'EUR' }, performance: 0 },
      { date: to.date, value: { amount: 105, currency: 'EUR' }, performance: 0.05 },
    ];
    fixture.componentRef.setInput('points', refreshedPoints);
    fixture.detectChanges();
    expect(chart.update).not.toHaveBeenCalled();
    expect(chart.showRange).toHaveBeenLastCalledWith(from.x, to.x);
    pointer('pointerup', to.x);
    expect(chart.update).toHaveBeenCalledExactlyOnceWith(refreshedPoints, 'value', '', 'en');
    pointer('pointerdown', to.x);
    pointer('pointermove', from.x);
    expect(chart.showRange).toHaveBeenLastCalledWith(to.x, from.x);
    pointer('pointerup', from.x);
    expect(selected.mock.calls).toEqual([
      [{ from: from.date, to: to.date }], [{ from: from.date, to: to.date }],
    ]);

    pointer('pointerdown', from.x);
    pointer('pointerup', from.x);
    pointer('pointerdown', from.x);
    pointer('pointermove', to.x);
    pointer('pointercancel', to.x);
    pointer('pointerup', to.x);
    pointer('pointerdown', from.x, 'touch');
    pointer('pointerup', to.x, 'touch');
    expect(chart.showRange).toHaveBeenLastCalledWith(null);
    expect(selected).toHaveBeenCalledTimes(2);
  });
});
