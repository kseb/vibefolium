import { numberFormatter } from './intl-formatters';
import { UI_PRIMITIVES } from './ui-primitives';
import { UiTextPipe } from './ui-text.pipe';
import { ClassificationLabelPipe } from './classification-label.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';

import { MoneyValue, TaxonomyNode } from './portfolio-api.types';

@Component({
  selector: 'app-taxonomy-tree-node',
  imports: [...UI_PRIMITIVES, UiTextPipe, ClassificationLabelPipe, ButtonModule, InputTextModule, ],
  templateUrl: './taxonomy-tree-node.component.html',
  styleUrl: './taxonomy-tree-node.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TaxonomyTreeNodeComponent {
  readonly node = input.required<TaxonomyNode>();
  readonly locale = input.required<string>();
  readonly label = input<string | null>(null);
  readonly managedTaxonomy = input<string | null>(null);
  readonly selected = output<TaxonomyNode>();

  formatMoney(value: MoneyValue): string {
    return numberFormatter(this.locale(), {
      style: 'currency',
      currency: value.currency,
    }).format(value.amount);
  }

  deviationLabel(): string {
    const amount = this.node().deviationValue?.amount ?? 0;
    return amount > 0 ? 'Overweight' : amount < 0 ? 'Underweight' : 'On target';
  }

  formatPercentagePoints(value: number | null): string {
    return value === null ? 'Unavailable' : `${numberFormatter(this.locale(), {
      maximumFractionDigits: 2, signDisplay: 'exceptZero',
    }).format(value * 100)} pp`;
  }

  formatPercent(value: number | null): string {
    return value === null
      ? 'Unavailable'
      : numberFormatter(this.locale(), { style: 'percent', maximumFractionDigits: 2 }).format(value);
  }
}
