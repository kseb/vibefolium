import { ChangeDetectionStrategy, Component, Directive } from '@angular/core';

@Component({
  selector: 'header[appPageHeader]',
  template: '<ng-content />',
  styles: ':host{display:flex;align-items:flex-start;justify-content:space-between;gap:24px;margin-bottom:28px}:host h1{margin-top:0}@media(max-width:767px){:host{flex-direction:column;align-items:stretch;gap:16px}}',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PageHeaderComponent {}

@Directive({ selector: '[appActions]', host: { class: 'ui-actions' } })
export class ActionsDirective {}

@Directive({ selector: '[appMetric]', host: { class: 'ui-metric' } })
export class MetricDirective {}

@Directive({ selector: '[appState]', host: { class: 'ui-state', 'aria-live': 'polite' } })
export class StateDirective {}

export const UI_PRIMITIVES = [PageHeaderComponent, ActionsDirective, MetricDirective, StateDirective] as const;
