import { Injectable } from '@angular/core';

import { ChartHandle } from './performance-chart.renderer';

@Injectable({ providedIn: 'root' })
export class ChartSyncService {
  private readonly groups = new Map<string, Set<ChartHandle>>();

  register(group: string, chart: ChartHandle): () => void {
    const charts = this.groups.get(group) ?? new Set<ChartHandle>();
    charts.add(chart);
    this.groups.set(group, charts);

    return () => {
      charts.delete(chart);
      if (charts.size === 0) this.groups.delete(group);
    };
  }

  activate(group: string, xKey: string, source: ChartHandle): void {
    for (const chart of this.groups.get(group) ?? []) {
      if (chart !== source) chart.activateX(xKey);
    }
  }

  clear(group: string, source: ChartHandle): void {
    for (const chart of this.groups.get(group) ?? []) {
      if (chart !== source) chart.clearActive();
    }
  }
}
