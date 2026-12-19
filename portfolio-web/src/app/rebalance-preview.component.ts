import { numberFormatter } from './intl-formatters';
import { UiErrorComponent } from './ui-error.component';
import { UiDatePipe } from './ui-date.pipe';
import { UI_PRIMITIVES } from './ui-primitives';
import { UiTextPipe } from './ui-text.pipe';
import { ClassificationLabelPipe } from './classification-label.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { ChangeDetectionStrategy, Component, DestroyRef, effect, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Subscription } from 'rxjs';

import { PortfolioApiService } from './portfolio-api.service';
import { CandidatePolicy, MoneyValue, RebalanceMode, RebalancePreview, TaxonomySelection } from './portfolio-api.types';

@Component({
  selector: 'app-rebalance-preview',
  imports: [UiErrorComponent, UiDatePipe, ...UI_PRIMITIVES, UiTextPipe, ClassificationLabelPipe, ButtonModule, InputTextModule, FormsModule],
  templateUrl: './rebalance-preview.component.html',
  styleUrl: './rebalance-preview.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class RebalancePreviewComponent {
  readonly workspaceId = input.required<string>();
  readonly taxonomyId = input.required<string>();
  readonly managed = input(false);
  readonly currency = input.required<string>();
  readonly locale = input.required<string>();
  readonly dataVersion = input<number | null>(null);
  readonly open = signal(false);
  readonly pending = signal(false);
  readonly result = signal<RebalancePreview | null>(null);
  readonly error = signal('');
  amount: number | null = 2000;
  mode: RebalanceMode = 'INVEST_NEW_MONEY';
  candidatePolicy: CandidatePolicy = 'BROAD_ETFS';
  readonly candidatePolicies: { value: CandidatePolicy; label: string }[] = [
    { value: 'BROAD_ETFS', label: 'Broad ETFs only' },
    { value: 'ETFS', label: 'All ETFs' },
    { value: 'ALL_SECURITIES', label: 'All existing securities' },
  ];
  candidatePolicyLabel(policy: CandidatePolicy): string {
    return this.candidatePolicies.find(item => item.value === policy)?.label ?? policy;
  }
  readonly taxonomies: (TaxonomySelection & { name: string })[] = [
    { taxonomy: 'REGION', name: 'Region', enabled: true, priority: 'HIGH' },
    { taxonomy: 'SECTOR', name: 'Sector', enabled: false, priority: 'MEDIUM' },
    { taxonomy: 'ASSET_CLASS', name: 'Asset Class', enabled: false, priority: 'MEDIUM' },
    { taxonomy: 'COUNTRY', name: 'Country', enabled: false, priority: 'LOW' },
  ];

  get geographyOverlap(): boolean {
    return this.taxonomies.some(t => t.taxonomy === 'REGION' && t.enabled)
      && this.taxonomies.some(t => t.taxonomy === 'COUNTRY' && t.enabled);
  }

  score(value: number | null): string {
    return value === null ? '—' : numberFormatter(this.locale(), { maximumSignificantDigits: 5 }).format(value);
  }
  private readonly api = inject(PortfolioApiService);
  private request?: Subscription;
  private selectedForTaxonomyId?: string;

  constructor() {
    effect(() => {
      this.workspaceId();
      const taxonomyId = this.taxonomyId();
      this.currency(); this.dataVersion();
      if (taxonomyId !== this.selectedForTaxonomyId) {
        this.selectDisplayedTaxonomy(taxonomyId);
        this.selectedForTaxonomyId = taxonomyId;
      }
      this.clearResult();
      this.open.set(false);
    });
    inject(DestroyRef).onDestroy(() => this.request?.unsubscribe());
  }

  private selectDisplayedTaxonomy(taxonomyId: string): void {
    const key = taxonomyId.toLowerCase();
    const selected: TaxonomySelection['taxonomy'] = key.endsWith('auto-sector') ? 'SECTOR'
      : key.endsWith('auto-asset-class') ? 'ASSET_CLASS'
        : key.endsWith('auto-country') ? 'COUNTRY' : 'REGION';
    this.taxonomies.forEach(target => target.enabled = target.taxonomy === selected);
  }

  clearResult(): void {
    this.request?.unsubscribe();
    this.pending.set(false);
    this.result.set(null);
    this.error.set('');
  }

  calculate(): void {
    this.clearResult();
    if (this.amount === null || !Number.isFinite(this.amount)) {
      this.error.set('Enter an investment amount.');
      return;
    }
    if (this.mode === 'INVEST_NEW_MONEY' && this.amount <= 0) {
      this.error.set('Enter a positive investment amount.');
      return;
    }
    if (this.mode === 'INVEST_NEW_MONEY' && !this.taxonomies.some(t => t.enabled)) {
      this.error.set('Select at least one taxonomy.');
      return;
    }
    this.pending.set(true);
    this.request = this.api.previewDatabaseRebalance(this.workspaceId(), this.taxonomyId(), {
      mode: this.mode,
      amount: { currency: this.currency(), amount: this.amount },
      ...(this.mode === 'INVEST_NEW_MONEY' ? {
        candidatePolicy: this.candidatePolicy,
        taxonomies: this.taxonomies.map(({ taxonomy, enabled, priority }) => ({ taxonomy, enabled, priority })),
      } : {}),
    }).subscribe({
      next: result => { this.result.set(result); this.pending.set(false); },
      error: error => {
        this.error.set(error?.error?.message ?? 'The rebalancing preview could not be calculated.');
        this.pending.set(false);
      },
    });
  }

  percent(value: number | null, signed = false): string {
    return value === null ? '—' : numberFormatter(this.locale(), {
      style: 'percent', minimumFractionDigits: 1, maximumFractionDigits: 2,
      signDisplay: signed ? 'exceptZero' : 'auto',
    }).format(value);
  }

  money(value: MoneyValue, signed = false): string {
    return numberFormatter(this.locale(), {
      style: 'currency', currency: value.currency, signDisplay: signed ? 'exceptZero' : 'auto',
    }).format(value.amount);
  }
}
