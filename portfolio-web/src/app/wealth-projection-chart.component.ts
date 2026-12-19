import { UiTextPipe } from './ui-text.pipe';
import { AfterViewInit, ChangeDetectionStrategy, Component, ElementRef, inject, Input, OnChanges, OnDestroy, ViewChild } from '@angular/core';

import { WealthProjectionPoint, WealthProjectionScenario } from './portfolio-api.types';
import { ChartSyncService } from './chart-sync.service';
import { ProjectionChartHandle, WealthProjectionChartRenderer } from './wealth-projection-chart.renderer';

@Component({
  imports: [UiTextPipe],
  selector: 'app-wealth-projection-chart',
  template: `<canvas #canvas role="img" [attr.aria-label]="label | uiText" (mouseleave)="clearHover()"></canvas>`,
  styles: ':host{display:block;height:360px}canvas{width:100%;height:100%}',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class WealthProjectionChartComponent implements AfterViewInit, OnChanges, OnDestroy {
  private readonly renderer = inject(WealthProjectionChartRenderer);
  private readonly sync = inject(ChartSyncService);
  private chart?: ProjectionChartHandle;
  private registeredGroup = '';
  private unregisterSync?: () => void;
  private ready = false;

  @Input() kind: 'comparison' | 'composition' = 'comparison';
  @Input() scenarios: WealthProjectionScenario[] = [];
  @Input() points: WealthProjectionPoint[] = [];
  @Input() real = false;
  @Input({ required: true }) currency = '';
  @Input({ required: true }) locale = 'en';
  @Input({ required: true }) label = '';
  @Input() syncGroup = '';
  @ViewChild('canvas', { static: true }) private canvas!: ElementRef<HTMLCanvasElement>;

  ngAfterViewInit(): void { this.ready = true; this.render(); }
  ngOnChanges(): void { if (this.ready) this.render(); }
  ngOnDestroy(): void { this.unregisterSync?.(); this.chart?.destroy(); }

  clearHover(): void {
    if (!this.chart) return;
    this.chart.clearActive();
    if (this.syncGroup) this.sync.clear(this.syncGroup, this.chart);
  }

  private render(): void {
    if (this.chart && this.kind === 'comparison' && 'updateComparison' in this.chart) {
      this.chart.updateComparison(this.scenarios, this.real, this.currency, this.locale);
      if (this.registeredGroup !== this.syncGroup) this.registerSync();
      return;
    }
    if (this.chart && this.kind === 'composition' && 'updateComposition' in this.chart) {
      this.chart.updateComposition(this.points, this.currency, this.locale);
      if (this.registeredGroup !== this.syncGroup) this.registerSync();
      return;
    }
    this.unregisterSync?.();
    this.chart?.destroy();
    let chart: ProjectionChartHandle;
    const interaction = {
      hover: (xKey: string) => {
        if (this.syncGroup) this.sync.activate(this.syncGroup, xKey, chart);
      },
      leave: () => {
        if (this.syncGroup) this.sync.clear(this.syncGroup, chart);
      },
    };
    chart = this.kind === 'comparison'
      ? this.renderer.comparison(this.canvas.nativeElement, this.scenarios, this.real, this.currency, this.locale,
          interaction)
      : this.renderer.composition(this.canvas.nativeElement, this.points, this.currency, this.locale, interaction);
    this.chart = chart;
    this.registerSync();
  }

  private registerSync(): void {
    this.unregisterSync?.();
    this.registeredGroup = this.syncGroup;
    this.unregisterSync = this.syncGroup && this.chart ? this.sync.register(this.syncGroup, this.chart) : undefined;
  }
}
