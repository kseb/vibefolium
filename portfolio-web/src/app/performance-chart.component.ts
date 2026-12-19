import { UiTextPipe } from './ui-text.pipe';
import {
  AfterViewInit,
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  EventEmitter,
  inject,
  Input,
  OnChanges,
  OnDestroy,
  Output,
  ViewChild,
} from '@angular/core';

import { PerformancePoint, SecurityPricePoint } from './portfolio-api.types';
import {
  PerformanceChartHandle,
  PerformanceChartMode,
  PerformanceChartRenderer,
} from './performance-chart.renderer';
import { ChartSyncService } from './chart-sync.service';

@Component({
  imports: [UiTextPipe],
  selector: 'app-performance-chart',
  template: `<canvas #canvas role="img" [attr.aria-label]="label | uiText" [class.range-selectable]="rangeSelectable"
    (mouseleave)="clearHover()" (pointerdown)="startRange($event)" (pointermove)="previewRange($event)"
    (pointerup)="finishRange($event)" (pointercancel)="cancelRange($event)"
    (lostpointercapture)="cancelRange($event)"></canvas>`,
  styles: `
    :host {
      display: block;
      height: 280px;
    }

    canvas {
      width: 100%;
      height: 100%;
    }

    .range-selectable {
      cursor: crosshair;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PerformanceChartComponent implements AfterViewInit, OnChanges, OnDestroy {
  private readonly renderer = inject(PerformanceChartRenderer);
  private readonly sync = inject(ChartSyncService);
  private chart: PerformanceChartHandle | undefined;
  private unregisterSync: (() => void) | undefined;
  private viewReady = false;
  private registeredGroup = '';
  private rangeStart?: { pointerId: number; x: number; date: string };
  private renderPending = false;

  @Input({ required: true }) points: (PerformancePoint | SecurityPricePoint)[] = [];
  @Input({ required: true }) mode: PerformanceChartMode = 'value';
  @Input({ required: true }) currency = '';
  @Input({ required: true }) locale = 'en';
  @Input({ required: true }) label = '';
  @Input() syncGroup = '';
  @Input() rangeSelectable = false;
  @Output() rangeSelected = new EventEmitter<{ from: string; to: string }>();

  @ViewChild('canvas', { static: true }) private canvas!: ElementRef<HTMLCanvasElement>;

  ngAfterViewInit(): void {
    this.viewReady = true;
    this.render();
  }

  ngOnChanges(): void {
    if (!this.viewReady) return;
    if (this.rangeStart) {
      // Keep the same date scale from pointerdown through pointerup, even if prices refresh.
      this.renderPending = true;
      if (!this.rangeSelectable) this.cancelRange();
    } else {
      this.render();
    }
  }

  ngOnDestroy(): void {
    this.renderPending = false;
    this.cancelRange();
    this.unregisterSync?.();
    this.chart?.destroy();
  }

  clearHover(): void {
    if (!this.chart) return;
    this.chart.clearActive();
    if (this.syncGroup) this.sync.clear(this.syncGroup, this.chart);
  }

  startRange(event: PointerEvent): void {
    if (!this.rangeSelectable || this.rangeStart || event.pointerType !== 'mouse' || event.button !== 0) return;
    const start = this.chart?.rangePosition(event, false);
    if (!start) return;
    event.preventDefault();
    this.rangeStart = { ...start, pointerId: event.pointerId };
    this.canvas.nativeElement.setPointerCapture(event.pointerId);
  }

  previewRange(event: PointerEvent): void {
    const start = this.rangeStart;
    if (!start || start.pointerId !== event.pointerId) return;
    const end = this.chart?.rangePosition(event, true);
    if (end && Math.abs(end.x - start.x) >= 5) {
      this.chart?.showRange(start.x, end.x);
    } else {
      this.chart?.showRange(null);
    }
  }

  finishRange(event: PointerEvent): void {
    const start = this.rangeStart;
    if (!start || start.pointerId !== event.pointerId) return;
    const end = this.chart?.rangePosition(event, true);
    this.cancelRange();
    if (!end || Math.abs(end.x - start.x) < 5 || start.date === end.date) return;
    const [from, to] = [start.date, end.date].sort();
    this.rangeSelected.emit({ from, to });
  }

  cancelRange(event?: PointerEvent): void {
    const start = this.rangeStart;
    if (!start || (event && start.pointerId !== event.pointerId)) return;
    this.rangeStart = undefined;
    this.chart?.showRange(null);
    const canvas = this.canvas.nativeElement;
    if (canvas.hasPointerCapture(start.pointerId)) canvas.releasePointerCapture(start.pointerId);
    if (this.renderPending) {
      this.renderPending = false;
      this.render();
    }
  }

  private render(): void {
    if (this.chart) {
      this.chart.update(this.points, this.mode, this.currency, this.locale);
      if (this.registeredGroup !== this.syncGroup) this.registerSync();
      return;
    }
    let chart: PerformanceChartHandle;
    chart = this.renderer.create(
      this.canvas.nativeElement,
      this.points,
      this.mode,
      this.currency,
      this.locale,
      {
        hover: (xKey) => {
          if (this.syncGroup) this.sync.activate(this.syncGroup, xKey, chart);
        },
        leave: () => {
          if (this.syncGroup) this.sync.clear(this.syncGroup, chart);
        },
      },
    );
    this.chart = chart;
    this.registerSync();
  }

  private registerSync(): void {
    this.unregisterSync?.();
    this.registeredGroup = this.syncGroup;
    this.unregisterSync = this.syncGroup && this.chart ? this.sync.register(this.syncGroup, this.chart) : undefined;
  }
}
