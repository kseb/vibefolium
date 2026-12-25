import { dateFormatter, numberFormatter } from './intl-formatters';
import { I18nService } from './i18n.service';
import './chart-theme';
import { Injectable, inject } from '@angular/core';
import {
  BarController,
  BarElement,
  CategoryScale,
  Chart,
  ChartConfiguration,
  ChartOptions,
  Filler,
  Legend,
  LinearScale,
  LineController,
  LineElement,
  PointElement,
  Tooltip,
} from 'chart.js';

import { WealthProjectionPoint, WealthProjectionScenario } from './portfolio-api.types';
import {
  ChartHandle,
  ChartInteractionCallbacks,
  createChartHandle,
  RESPONSIVE_CHART_PLUGIN,
} from './performance-chart.renderer';

Chart.register(CategoryScale, LinearScale, LineController, LineElement, PointElement, BarController, BarElement,
  Tooltip, Legend, Filler);

const COLORS = ['#277254', '#a97035', '#546fb0', '#8b5b93', '#b34b55'];

export interface ComparisonChartHandle extends ChartHandle {
  updateComparison(scenarios: WealthProjectionScenario[], real: boolean, currency: string, locale: string): void;
}
export interface CompositionChartHandle extends ChartHandle {
  updateComposition(points: WealthProjectionPoint[], currency: string, locale: string): void;
}
export type ProjectionChartHandle = ComparisonChartHandle | CompositionChartHandle;

@Injectable({ providedIn: 'root' })
export class WealthProjectionChartRenderer {
  private readonly i18n = inject(I18nService);
  comparison(canvas: HTMLCanvasElement, scenarios: WealthProjectionScenario[], real: boolean,
    currency: string, locale: string, interaction?: ChartInteractionCallbacks): ComparisonChartHandle {
    const configure = (next: WealthProjectionScenario[], nextReal: boolean, nextCurrency: string, nextLocale: string) => {
      const available = next.filter(scenario => scenario.available);
      const xKeys = available[0]?.points.map(point => point.date) ?? [];
      const labels = available[0]?.points.map(point => this.pointLabel(point, nextLocale)) ?? [];
      return { configuration: this.lineConfiguration(labels, xKeys, available, nextReal, nextCurrency, nextLocale, interaction), xKeys };
    };
    const initial = configure(scenarios, real, currency, locale);
    const handle = createChartHandle(new Chart(canvas, initial.configuration), initial.xKeys);
    return { ...handle, updateComparison: (next, nextReal, nextCurrency, nextLocale) => {
      const updated = configure(next, nextReal, nextCurrency, nextLocale);
      handle.update(updated.configuration, updated.xKeys);
    } };
  }

  composition(canvas: HTMLCanvasElement, points: WealthProjectionPoint[], currency: string,
    locale: string, interaction?: ChartInteractionCallbacks): CompositionChartHandle {
    const initial = this.compositionConfiguration(points, currency, locale, interaction);
    const handle = createChartHandle(new Chart(canvas, initial.configuration), initial.xKeys);
    return { ...handle, updateComposition: (next, nextCurrency, nextLocale) => {
      const updated = this.compositionConfiguration(next, nextCurrency, nextLocale, interaction);
      handle.update(updated.configuration, updated.xKeys);
    } };
  }

  private compositionConfiguration(points: WealthProjectionPoint[], currency: string,
    locale: string, interaction?: ChartInteractionCallbacks) {
    const money = this.moneyFormatter(currency, locale);
    const xKeys = points.map(point => point.date);
    const configuration: ChartConfiguration<'bar', number[], string> = {
      type: 'bar',
      data: {
        labels: points.map(point => this.pointLabel(point, locale)),
        datasets: [
          { label: this.i18n.text('Current portfolio base'), data: points.map(p => p.currentPortfolioBase.amount), backgroundColor: '#93aa9b' },
          { label: this.i18n.text('Future contributions'), data: points.map(p => p.futureContributions.amount), backgroundColor: '#4f8468' },
          { label: this.i18n.text('Investment growth'), data: points.map(p => p.investmentGrowth.amount), backgroundColor: '#d4a357' },
        ],
      },
      options: this.barOptions(money, xKeys, interaction),
      plugins: [RESPONSIVE_CHART_PLUGIN],
    };
    return { configuration, xKeys };
  }

  private lineConfiguration(labels: string[], xKeys: string[], scenarios: WealthProjectionScenario[], real: boolean,
    currency: string, locale: string, interaction?: ChartInteractionCallbacks): ChartConfiguration<'line', number[], string> {
    const money = this.moneyFormatter(currency, locale);
    return {
      type: 'line',
      data: {
        labels,
        datasets: scenarios.map((scenario, index) => ({
          label: `${this.i18n.text(({ CONSERVATIVE: 'Conservative', BASE: 'Base', HIGH: 'High', HISTORICAL: 'Historical', CUSTOM: 'Custom' } as Record<string, string>)[scenario.id] ?? scenario.id)} · ${this.percent(scenario.annualReturn, locale)}`,
          data: scenario.points.map(point => (real ? point.inflationAdjustedPortfolioValue : point.nominalPortfolioValue).amount),
          borderColor: COLORS[index % COLORS.length],
          backgroundColor: 'transparent',
          borderWidth: 2,
          pointRadius: 0,
          pointHitRadius: 8,
          tension: 0.12,
        })),
      },
      options: this.lineOptions(money, xKeys, interaction),
      plugins: [RESPONSIVE_CHART_PLUGIN],
    };
  }

  private lineOptions(format: (value: number) => string, xKeys: string[],
    interaction?: ChartInteractionCallbacks): ChartOptions<'line'> {
    return {
      animation: false,
      responsive: true,
      maintainAspectRatio: false,
      normalized: true,
      interaction: { intersect: false, mode: 'index' },
      onHover: (_event, elements) => this.publishHover(elements[0]?.index, xKeys, interaction),
      plugins: {
        legend: { position: 'bottom', labels: { usePointStyle: true, boxWidth: 8 } },
        tooltip: { callbacks: { label: context => `${context.dataset.label}: ${format(context.parsed.y ?? 0)}` } },
      },
      scales: {
        x: { grid: { display: false }, ticks: { autoSkip: true, autoSkipPadding: 12, maxTicksLimit: 10, maxRotation: 0 } },
        y: { ticks: { callback: value => format(Number(value)) }, grid: { color: 'rgb(37 58 45 / 8%)' } },
      },
    };
  }

  private barOptions(format: (value: number) => string, xKeys: string[],
    interaction?: ChartInteractionCallbacks): ChartOptions<'bar'> {
    return {
      animation: false, responsive: true, maintainAspectRatio: false, normalized: true,
      interaction: { intersect: false, mode: 'index' },
      onHover: (_event, elements) => this.publishHover(elements[0]?.index, xKeys, interaction),
      plugins: {
        legend: { position: 'bottom', labels: { usePointStyle: true, boxWidth: 8 } },
        tooltip: { callbacks: { label: context => `${context.dataset.label}: ${format(context.parsed.y ?? 0)}` } },
      },
      scales: {
        x: { stacked: true, grid: { display: false }, ticks: { autoSkip: true, autoSkipPadding: 12, maxTicksLimit: 10, maxRotation: 0 } },
        y: { stacked: true, ticks: { callback: value => format(Number(value)) }, grid: { color: 'rgb(37 58 45 / 8%)' } },
      },
    };
  }

  private publishHover(index: number | undefined, xKeys: string[], interaction?: ChartInteractionCallbacks): void {
    if (index === undefined) interaction?.leave();
    else interaction?.hover(xKeys[index]);
  }

  private pointLabel(point: WealthProjectionPoint, locale: string): string {
    if (point.year == null) return dateFormatter(locale, { dateStyle: 'medium', timeZone: 'UTC' }).format(new Date(point.date));
    return point.year === 0 ? this.i18n.text('Today') : `${point.year} ${this.i18n.text('y')}`;
  }

  private moneyFormatter(currency: string, locale: string): (value: number) => string {
    const formatter = numberFormatter(locale, { style: 'currency', currency, maximumFractionDigits: 0 });
    return value => formatter.format(value);
  }

  private percent(value: number | null, locale: string): string {
    return value === null ? this.i18n.text('Unavailable') : numberFormatter(locale, { style: 'percent', maximumFractionDigits: 1 }).format(value);
  }
}
