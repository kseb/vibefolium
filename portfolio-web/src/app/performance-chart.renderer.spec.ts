import { Chart } from 'chart.js';
import { createChartHandle, formatDateAxisLabel, maximumTickCount } from './performance-chart.renderer';

describe('performance chart axis layout', () => {
  it('replaces plotted server data and synchronizes against the updated X keys', () => {
    const chart = {
      data: { datasets: [] }, options: {}, setActiveElements: vi.fn(), update: vi.fn(), destroy: vi.fn(),
      tooltip: { setActiveElements: vi.fn() }, getDatasetMeta: () => ({ data: [{}] }),
      scales: { x: { getPixelForValue: vi.fn(() => 10) } }, chartArea: { top: 0, height: 100 },
    };
    const handle = createChartHandle(chart as unknown as Chart<'line', number[], string>, ['old']);
    const data = { labels: ['new'], datasets: [{ data: [12] }] };
    handle.update({ type: 'line', data, options: { animation: false } }, ['new']);
    expect(chart.data).toBe(data); expect(chart.update).toHaveBeenLastCalledWith('none');
    handle.activateX('new'); expect(chart.setActiveElements).toHaveBeenLastCalledWith([{ datasetIndex: 0, index: 0 }]);
    handle.activateX('old'); expect(chart.setActiveElements).toHaveBeenLastCalledWith([]);
    handle.destroy(); expect(chart.destroy).toHaveBeenCalledOnce();
  });

  it('adapts the number of ticks to the available width', () => {
    expect(maximumTickCount(320)).toBe(3);
    expect(maximumTickCount(620)).toBe(6);
    expect(maximumTickCount(1280)).toBe(10);
  });

  it('uses compact localized labels appropriate for the time span', () => {
    const short = formatDateAxisLabel('2026-09-11', 90, 'en');
    const medium = formatDateAxisLabel('2026-09-11', 365, 'en');
    const long = formatDateAxisLabel('2026-09-11', 1_000, 'en');

    expect(short).toContain('Sep');
    expect(short).toContain('11');
    expect(medium).toContain('Sep');
    expect(medium).toContain('26');
    expect(long).toBe('2026');
  });

  it('keeps invalid backend labels visible instead of throwing', () => {
    expect(formatDateAxisLabel('unknown', 365, 'de')).toBe('unknown');
  });
});
