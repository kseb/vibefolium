import { numberFormatter } from './intl-formatters';
import './chart-theme';
import { effect, inject } from '@angular/core';
import { I18nService } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
import { AfterViewInit, Component, ElementRef, Input, OnChanges, OnDestroy, ViewChild } from '@angular/core';
import { CategoryScale, Chart, ChartConfiguration, Legend, LinearScale, LineController, LineElement, PointElement, Tooltip } from 'chart.js';
import { BenchmarkAnalysis, RiskAnalysis, VirtualBenchmarkPortfolio } from './portfolio-api.types';
Chart.register(CategoryScale, Legend, LinearScale, LineController, LineElement, PointElement, Tooltip);
@Component({
  imports: [UiTextPipe], selector: 'app-analysis-chart',
  template: `<canvas #canvas role="img" [attr.aria-label]="chartLabel | uiText"></canvas>`,
  styles: ':host{display:block;height:280px}canvas{width:100%;height:100%}' })
export class AnalysisChartComponent implements AfterViewInit, OnChanges, OnDestroy {
  readonly i18n = inject(I18nService);
  @Input() benchmark: BenchmarkAnalysis | null = null; @Input() risk: RiskAnalysis | null = null;
  @Input() virtualPortfolio: VirtualBenchmarkPortfolio | null = null;
  @Input() benchmarkName = '';
  @ViewChild('canvas') private canvas!: ElementRef<HTMLCanvasElement>;
  private chart?: Chart<'line'>; private ready = false;
  constructor() { effect(() => { this.i18n.locale(); if (this.ready) this.render(); }); }
  ngAfterViewInit(): void { this.ready = true; this.render(); }
  ngOnChanges(): void { if (this.ready) this.render(); }
  get chartLabel(): string {
    if (this.virtualPortfolio) return 'Actual and virtual portfolio value over time';
    return this.risk ? 'Portfolio drawdown' : 'Portfolio and benchmark returns';
  }
  private render(): void {
    const labels = (this.virtualPortfolio ?? this.risk ?? this.benchmark)?.series.map(p => p.date) ?? [];
    const datasets = this.datasets();
    const currency = this.virtualPortfolio?.virtualEndValue?.currency;
    const locale = this.i18n.locale();
    const formatValue = currency
      ? numberFormatter(locale, { style: 'currency', currency }).format
      : numberFormatter(locale, { style: 'percent', maximumFractionDigits: 2 }).format;
    const formatAxis = currency ? formatValue
      : numberFormatter(locale, { style: 'percent', maximumFractionDigits: 1 }).format;
    const configuration: ChartConfiguration<'line'> = { type: 'line', data: { labels, datasets }, options: {
      responsive: true, maintainAspectRatio: false, animation: false, elements: { point: { radius: 0 } },
      interaction: { intersect: false, mode: 'index' },
      scales: { x: { ticks: { maxTicksLimit: 6 } }, y: { ticks: { callback: value => formatAxis(Number(value)) } } },
      plugins: { tooltip: { callbacks: { label: context => `${context.dataset.label}: ${formatValue(context.parsed.y ?? 0)}` } } },
    } };
    if (this.chart) { this.chart.data = configuration.data; this.chart.options = configuration.options ?? {}; this.chart.update('none'); }
    else this.chart = new Chart(this.canvas.nativeElement, configuration);
  }

  private datasets(): ChartConfiguration<'line'>['data']['datasets'] {
    if (this.virtualPortfolio) {
      return [
        { label: this.i18n.text('Actual portfolio value'),
          data: this.virtualPortfolio.series.map(point => point.actualValue.amount), borderColor: '#285e40' },
        { label: this.benchmarkName,
          data: this.virtualPortfolio.series.map(point => point.virtualValue.amount), borderColor: '#497fb6' },
      ];
    }
    if (this.risk) {
      return [{ label: this.i18n.text('Drawdown'), data: this.risk.series.map(p => p.drawdown), borderColor: '#b14e3b' }];
    }
    return [
      { label: this.i18n.text('Portfolio'), data: this.benchmark?.series.map(p => p.portfolio) ?? [], borderColor: '#285e40' },
      { label: this.benchmark?.name ?? this.i18n.text('Benchmark'),
        data: this.benchmark?.series.map(p => p.benchmark) ?? [], borderColor: '#497fb6' },
    ];
  }
  ngOnDestroy(): void { this.chart?.destroy(); }
}
