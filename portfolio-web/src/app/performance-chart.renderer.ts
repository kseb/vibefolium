import { numberFormatter, dateFormatter } from './intl-formatters';
import { I18nService } from './i18n.service';
import './chart-theme';
import { Injectable, inject } from '@angular/core';
import {
  CategoryScale,
  Chart,
  ChartConfiguration,
  ChartType,
  DefaultDataPoint,
  Filler,
  LinearScale,
  LineController,
  LineElement,
  PointElement,
  Plugin,
  Tooltip,
} from 'chart.js';
import { getRelativePosition } from 'chart.js/helpers';

import { PerformancePoint, SecurityPricePoint } from './portfolio-api.types';

Chart.register(CategoryScale, LinearScale, LineController, LineElement, PointElement, Tooltip, Filler);

export const RESPONSIVE_CHART_PLUGIN: Plugin = {
  id: 'responsiveTimeAxisAndActiveLine',
  beforeBuildTicks(chart, { scale }) {
    if (scale.axis === 'x') {
      const options = scale.options as typeof scale.options & { ticks: { maxTicksLimit?: number } };
      options.ticks.maxTicksLimit = maximumTickCount(chart.width);
    }
  },
  afterDatasetsDraw(chart) {
    const active = chart.getActiveElements()[0];
    if (!active) return;

    const { ctx, chartArea } = chart;
    const x = active.element.x;
    ctx.save();
    ctx.beginPath();
    ctx.moveTo(x, chartArea.top);
    ctx.lineTo(x, chartArea.bottom);
    ctx.lineWidth = 1;
    ctx.strokeStyle = 'rgb(37 58 45 / 32%)';
    ctx.stroke();
    ctx.restore();
  },
};

export interface ChartInteractionCallbacks {
  hover(xKey: string): void;
  leave(): void;
}

export type PerformanceChartMode = 'value' | 'performance';

export interface ChartHandle {
  destroy(): void;
  activateX(xKey: string): void;
  clearActive(): void;
}

export interface PerformanceChartHandle extends ChartHandle {
  update(points: (PerformancePoint | SecurityPricePoint)[], mode: PerformanceChartMode, currency: string, locale: string): void;
  rangePosition(event: PointerEvent, clampToPlot: boolean): { x: number; date: string } | null;
  showRange(from: number | null, to?: number): void;
}

export interface ConfigurableChartHandle<TType extends ChartType, TData, TLabel> extends ChartHandle {
  update(configuration: ChartConfiguration<TType, TData, TLabel>, xKeys: string[]): void;
}

export function maximumTickCount(width: number): number {
  return Math.max(2, Math.min(10, Math.floor(width / 90)));
}

export function formatDateAxisLabel(date: string, spanInDays: number, locale: string): string {
  const parsed = parseIsoDate(date);
  if (!parsed) return date;
  const options: Intl.DateTimeFormatOptions = spanInDays <= 120
    ? { day: '2-digit', month: 'short', timeZone: 'UTC' }
    : spanInDays <= 730
      ? { month: 'short', year: '2-digit', timeZone: 'UTC' }
      : { year: 'numeric', timeZone: 'UTC' };
  return dateFormatter(locale, options).format(parsed);
}

@Injectable({ providedIn: 'root' })
export class PerformanceChartRenderer {
  private readonly i18n = inject(I18nService);
  create(
    canvas: HTMLCanvasElement,
    points: (PerformancePoint | SecurityPricePoint)[],
    mode: PerformanceChartMode,
    currency: string,
    locale: string,
    interaction?: ChartInteractionCallbacks,
  ): PerformanceChartHandle {
    const initial = this.configuration(points, mode, currency, locale, interaction);
    let keys = initial.xKeys;
    let preview: { from: number; to: number } | null = null;
    const rangePlugin: Plugin<'line'> = {
      id: 'reportingRangePreview',
      beforeEvent: () => preview ? false : undefined,
      afterDraw({ ctx, chartArea }) {
        if (!preview) return;
        const left = Math.max(chartArea.left, Math.min(preview.from, preview.to));
        const right = Math.min(chartArea.right, Math.max(preview.from, preview.to));
        if (right <= left) return;
        ctx.save();
        ctx.fillStyle = 'rgb(43 118 80 / 19%)';
        ctx.fillRect(left, chartArea.top, right - left, chartArea.height);
        ctx.restore();
      },
    };
    initial.configuration.plugins?.push(rangePlugin);
    const chart = new Chart(canvas, initial.configuration);
    const handle = createChartHandle(chart, keys);
    return {
      ...handle,
      update: (nextPoints, nextMode, nextCurrency, nextLocale) => {
        const next = this.configuration(nextPoints, nextMode, nextCurrency, nextLocale, interaction);
        keys = next.xKeys;
        handle.update(next.configuration, keys);
      },
      rangePosition: (event, clampToPlot) => {
        const area = chart.chartArea;
        const scale = chart.scales['x'];
        if (keys.length < 2 || !area || !scale) return null;
        const position = getRelativePosition(event, chart);
        if (!clampToPlot && (position.x < area.left || position.x > area.right
            || position.y < area.top || position.y > area.bottom)) return null;
        const x = Math.max(area.left, Math.min(area.right, position.x));
        const value = scale.getValueForPixel(x);
        if (value === undefined) return null;
        const index = Math.max(0, Math.min(keys.length - 1, Math.round(value)));
        const date = keys[index];
        return date ? { x, date } : null;
      },
      showRange: (from, to) => {
        if (from === null && !preview) return;
        if (!preview && from !== null) {
          chart.setActiveElements([]);
          chart.tooltip?.setActiveElements([], { x: 0, y: 0 });
          interaction?.leave();
        }
        preview = from !== null && to !== undefined ? { from, to } : null;
        chart.draw();
      },
    };
  }

  private configuration(points: (PerformancePoint | SecurityPricePoint)[], mode: PerformanceChartMode,
    currency: string, locale: string, interaction?: ChartInteractionCallbacks) {
    const isValue = mode === 'value';
    const formatValue = isValue
      ? (value: number) => numberFormatter(locale, { style: 'currency', currency }).format(value)
      : (value: number) =>
          numberFormatter(locale, { style: 'percent', maximumFractionDigits: 2 }).format(value);

    const xKeys = points.map((point) => point.date);
    const spanInDays = dateSpanInDays(xKeys);
    const configuration: ChartConfiguration<'line', (number | null)[], string> = {
      type: 'line',
      data: {
        labels: xKeys.map((date) => formatDateAxisLabel(date, spanInDays, locale)),
        datasets: [
          {
            data: points.map((point) => (isValue ? point.value.amount : ('performance' in point ? point.performance : null))),
            borderColor: isValue ? '#2b7650' : '#87612d',
            backgroundColor: isValue ? 'rgb(43 118 80 / 12%)' : 'rgb(135 97 45 / 11%)',
            borderWidth: 2,
            fill: true,
            pointRadius: 0,
            pointHitRadius: 8,
            tension: 0.12,
          },
        ],
      },
      options: {
        animation: false,
        responsive: true,
        maintainAspectRatio: false,
        normalized: true,
        interaction: { intersect: false, mode: 'index' },
        onHover: (_event, elements) => {
          const index = elements[0]?.index;
          if (index === undefined) interaction?.leave();
          else interaction?.hover(xKeys[index]);
        },
        plugins: {
          legend: { display: false },
          tooltip: {
            callbacks: {
              label: (context) =>
                context.parsed.y === null ? this.i18n.text('Unavailable') : formatValue(context.parsed.y),
              title: (items) => {
                const date = xKeys[items[0]?.dataIndex ?? -1];
                const parsed = date ? parseIsoDate(date) : undefined;
                return parsed
                  ? dateFormatter(locale, { dateStyle: 'medium', timeZone: 'UTC' }).format(parsed)
                  : date ?? '';
              },
            },
          },
        },
        scales: {
          x: {
            grid: { display: false },
            ticks: { autoSkip: true, autoSkipPadding: 12, maxTicksLimit: 8, maxRotation: 0 },
          },
          y: {
            ticks: { callback: (value) => formatValue(Number(value)) },
            grid: { color: 'rgb(37 58 45 / 8%)' },
          },
        },
      },
      plugins: [RESPONSIVE_CHART_PLUGIN],
    };

    return { configuration, xKeys };
  }
}

export function createChartHandle<TType extends ChartType, TData = DefaultDataPoint<TType>, TLabel = unknown>(
  chart: Chart<TType, TData, TLabel>, xKeys: string[],
): ConfigurableChartHandle<TType, TData, TLabel> {
  const clearActive = (): void => {
    chart.setActiveElements([]);
    chart.tooltip?.setActiveElements([], { x: 0, y: 0 });
    chart.update('none');
  };
  return {
    destroy: () => chart.destroy(),
    update: (configuration, nextKeys) => {
      xKeys = nextKeys;
      chart.setActiveElements([]);
      chart.tooltip?.setActiveElements([], { x: 0, y: 0 });
      chart.data = configuration.data;
      chart.options = configuration.options ?? ({} as typeof chart.options);
      chart.update('none');
    },
    activateX: (xKey) => {
      const index = xKeys.indexOf(xKey);
      if (index < 0) {
        clearActive();
        return;
      }
      const elements = chart.data.datasets
        .map((_dataset, datasetIndex) => ({ datasetIndex, index }))
        .filter(({ datasetIndex }) => chart.getDatasetMeta(datasetIndex).data[index] !== undefined);
      chart.setActiveElements(elements);
      const x = chart.scales['x']?.getPixelForValue(index) ?? 0;
      const y = chart.chartArea.top + chart.chartArea.height / 2;
      chart.tooltip?.setActiveElements(elements, { x, y });
      chart.update('none');
    },
    clearActive,
  };
}

function dateSpanInDays(dates: string[]): number {
  const first = parseIsoDate(dates[0]);
  const last = parseIsoDate(dates[dates.length - 1]);
  return first && last ? Math.abs(last.getTime() - first.getTime()) / 86_400_000 : 0;
}

function parseIsoDate(value: string | undefined): Date | undefined {
  if (!value) return undefined;
  const parsed = new Date(`${value}T00:00:00Z`);
  return Number.isNaN(parsed.getTime()) ? undefined : parsed;
}
