import { numberFormatter } from './intl-formatters';
import { UiCodePipe } from './ui-code.pipe';
import { UI_PRIMITIVES } from './ui-primitives';
import { I18nService } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
import { ClassificationLabelPipe } from './classification-label.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { KeyValuePipe } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { afterNextRender, ChangeDetectionStrategy, Component, computed, DestroyRef, ElementRef, inject, Injector, signal, viewChild } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

import {
  ClassificationDetail,
  ClassificationResearchPreview,
  MoneyValue,
  TaxonomyDetail,
  TaxonomyInfo,
  TaxonomyNode,
  SecurityClassifications,
  SecurityTaxonomyClassification,
} from './portfolio-api.types';
import { PortfolioApiService } from './portfolio-api.service';
import { TaxonomyTargetsComponent } from './taxonomy-targets.component';
import { RebalancePreviewComponent } from './rebalance-preview.component';
import { TaxonomyTreeNodeComponent } from './taxonomy-tree-node.component';

type PageState = 'loading' | 'loaded' | 'empty' | 'error';
type DrilldownState = 'idle' | 'loading' | 'loaded' | 'error';
type ResearchState = 'idle' | 'disclosure' | 'searching' | 'preview' | 'applying' | 'no-results' | 'applied';

@Component({
  selector: 'app-taxonomy',
  imports: [UiCodePipe, ...UI_PRIMITIVES, UiTextPipe, ClassificationLabelPipe, ButtonModule, InputTextModule, TaxonomyTreeNodeComponent, KeyValuePipe, RebalancePreviewComponent, TaxonomyTargetsComponent],
  templateUrl: './taxonomy.component.html',
  styleUrl: './taxonomy.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TaxonomyComponent {
  readonly i18n = inject(I18nService);
  private readonly api = inject(PortfolioApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  private readonly injector = inject(Injector);
  private readonly researchPanel = viewChild<ElementRef<HTMLElement>>('researchPanel');
  private listRequest?: Subscription;
  private detailRequest?: Subscription;
  private classificationRequest?: Subscription;
  private managerRequest?: Subscription;
  private researchRequest?: Subscription;

  readonly documentId = this.route.snapshot.paramMap.get('documentId') ?? '';
  readonly workspaceId = this.route.snapshot.paramMap.get('workspaceId') ?? '';
  readonly isDatabase = this.workspaceId !== '';
  readonly taxonomyId = signal<string | null>(this.route.snapshot.paramMap.get('taxonomyId'));
  get locale(): string { return this.i18n.locale(); }
  readonly state = signal<PageState>('loading');
  readonly taxonomies = signal<TaxonomyInfo[]>([]);
  readonly managedTaxonomies = computed(() => this.taxonomies().filter(taxonomy => taxonomy.managed));
  readonly ownTaxonomies = computed(() => this.taxonomies().filter(taxonomy => !taxonomy.managed));
  readonly deletingTaxonomy = signal(false);
  readonly deleteTaxonomyError = signal('');
  readonly detail = signal<TaxonomyDetail | null>(null);
  readonly errorTitle = signal('');
  readonly errorMessage = signal('');
  readonly drilldownState = signal<DrilldownState>('idle');
  readonly classification = signal<ClassificationDetail | null>(null);
  readonly drilldownError = signal('');
  readonly fallbackColors = ['#386d50', '#5f876e', '#87a28e', '#adbea9', '#d1ddcf', '#72899b'];
  readonly managedSecurity = signal<SecurityClassifications | null>(null);
  readonly managerLoading = signal(false);
  readonly managerError = signal('');
  readonly researchState = signal<ResearchState>('idle');
  readonly researchTarget = signal<SecurityTaxonomyClassification | null>(null);
  readonly researchPreview = signal<ClassificationResearchPreview | null>(null);
  readonly manualDrafts = signal<Record<string, { name: string; weight: number }>>({});

  constructor() {
    this.route.paramMap.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((params) => {
      this.taxonomyId.set(params.get('taxonomyId'));
      this.load();
    });
  }

  load(): void {
    this.listRequest?.unsubscribe();
    this.detailRequest?.unsubscribe();
    this.classificationRequest?.unsubscribe();
    this.managerRequest?.unsubscribe();
    this.resetResearch();
    this.detail.set(null);
    this.deleteTaxonomyError.set('');
    this.classification.set(null);
    this.drilldownState.set('idle');
    this.managedSecurity.set(null);
    this.managerLoading.set(false);
    this.managerError.set('');
    this.state.set('loading');
    const request = this.isDatabase ? this.api.getDatabaseTaxonomies(this.workspaceId)
      : this.api.getTaxonomies(this.documentId);
    this.listRequest = request.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (taxonomies) => {
        this.taxonomies.set(taxonomies);
        if (taxonomies.length === 0) {
          this.state.set('empty');
          return;
        }
        if (this.taxonomyId() === null) {
          void this.router.navigate(
            this.routeFor(taxonomies[0].id),
            { replaceUrl: true },
          );
          return;
        }
        this.loadTaxonomy(this.taxonomyId()!);
      },
      error: (error: unknown) => this.handleError(error),
    });
  }

  managedTaxonomyLabel(name: string): string {
    return this.i18n.text(name.replace(/^Automatic /, ''));
  }

  switchTaxonomy(event: Event): void {
    const id = (event.target as HTMLSelectElement).value;
    if (id && id !== this.taxonomyId()) {
      void this.router.navigate(this.routeFor(id));
    }
  }

  deleteTaxonomy(detail: TaxonomyDetail): void {
    const { taxonomy, dataVersion } = detail;
    if (!this.isDatabase || taxonomy.managed !== false || dataVersion == null || this.deletingTaxonomy()) return;
    const prompt = this.i18n.text('Delete “{{name}}” and its categories, assignments and targets?', { name: taxonomy.name });
    if (!globalThis.confirm(prompt)) return;

    this.deleteTaxonomyError.set('');
    this.deletingTaxonomy.set(true);
    this.api.deleteDatabaseTaxonomy(this.workspaceId, taxonomy.id, dataVersion)
      .pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: () => {
          this.deletingTaxonomy.set(false);
          void this.router.navigate(['/workspaces', this.workspaceId, 'taxonomies'], { replaceUrl: true });
        },
        error: (error: unknown) => {
          this.deletingTaxonomy.set(false);
          if (error instanceof HttpErrorResponse && error.status === 409) {
            this.reloadCurrentTaxonomy();
            this.deleteTaxonomyError.set('The portfolio changed. Review the classification and confirm deletion again.');
          } else {
            this.deleteTaxonomyError.set(this.apiMessage(error, 'The classification could not be deleted.'));
          }
        },
      });
  }

  selectNode(node: TaxonomyNode): void {
    this.loadClassification(node.id);
  }

  selectUnassigned(): void {
    this.loadClassification('$unassigned$');
  }

  manageSecurity(securityId: string): void {
    if (!this.isDatabase) return;
    this.managerRequest?.unsubscribe();
    this.resetResearch();
    this.managerError.set('');
    this.managerLoading.set(true);
    this.managedSecurity.set(null);
    this.managerRequest = this.api.getSecurityClassifications(this.workspaceId, securityId).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (details) => {
        this.managedSecurity.set(details);
        const drafts: Record<string, { name: string; weight: number }> = {};
        details.taxonomies.forEach((taxonomy) => {
          drafts[taxonomy.taxonomyKey] = { name: taxonomy.assignments[0]?.name ?? '', weight: taxonomy.assignments[0]?.weight ?? 100 };
        });
        this.manualDrafts.set(drafts);
        this.managerLoading.set(false);
      },
      error: (error: unknown) => {
        this.managerError.set(this.apiMessage(error, 'Security classifications could not be loaded.'));
        this.managerLoading.set(false);
      },
    });
  }

  showResearchDisclosure(taxonomy: SecurityTaxonomyClassification | null = null): void {
    this.managerError.set('');
    this.researchTarget.set(taxonomy);
    this.researchState.set('disclosure');
    this.focusResearchPanel();
  }

  searchClassifications(): void {
    const security = this.managedSecurity();
    if (!security?.aiResearch || this.researchState() !== 'disclosure') return;
    this.managerError.set('');
    this.researchState.set('searching');
    const target = this.researchTarget();
    const request = target ? { ...security.aiResearch, taxonomyKey: target.taxonomyKey } : security.aiResearch;
    this.researchRequest = this.api.researchSecurityClassifications(this.workspaceId, security.securityId, request)
      .pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: (preview) => {
          this.researchPreview.set(preview.token ? preview : null);
          this.researchState.set(preview.token ? 'preview' : 'no-results');
          if (preview.token) this.focusResearchPanel();
        },
        error: (error: unknown) => {
          this.researchState.set('idle');
          this.managerError.set(this.apiMessage(error, 'The AI search provider could not complete the search.'));
        },
      });
  }

  applyResearch(): void {
    const security = this.managedSecurity();
    const token = this.researchPreview()?.token;
    if (!security || !token || this.researchState() !== 'preview') return;
    this.managerError.set('');
    this.researchState.set('applying');
    this.researchRequest = this.api.applyClassificationResearch(this.workspaceId, security.securityId, token)
      .pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: (details) => {
          this.managedSecurity.set(details);
          this.researchPreview.set(null);
          this.researchState.set('applied');
          this.reloadCurrentTaxonomy();
        },
        error: (error: unknown) => {
          this.researchPreview.set(null);
          this.researchState.set('idle');
          this.managerError.set(this.apiMessage(error, 'AI classifications could not be applied.'));
        },
      });
  }

  resetResearch(): void {
    this.researchRequest?.unsubscribe();
    this.researchTarget.set(null);
    this.researchPreview.set(null);
    this.researchState.set('idle');
  }

  hasMissingClassifications(security: SecurityClassifications): boolean {
    return security.taxonomies.some(taxonomy => taxonomy.taxonomyKey !== 'AUTO_REGION' && taxonomy.mode === 'AUTO'
      && taxonomy.assignments.length === 0 && taxonomy.proposal.length === 0);
  }

  canStartResearch(): boolean {
    const state = this.researchState();
    return state === 'idle' || state === 'applied' || state === 'no-results';
  }

  private focusResearchPanel(): void {
    afterNextRender(() => this.researchPanel()?.nativeElement.focus(), { injector: this.injector });
  }

  researchIdentifierLabel(identifier: string): string {
    return identifier === 'name' ? 'Name' : identifier === 'ticker' ? 'Ticker' : identifier.toUpperCase();
  }

  researchWeight(weight: number): string {
    return this.formatPercent(weight / 100);
  }

  applyProposals(): void {
    const security = this.managedSecurity();
    if (security === null) return;
    this.api.applySecurityClassificationProposals(this.workspaceId, security.securityId).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (details) => { if (this.managedSecurity()?.securityId === security.securityId) { this.managedSecurity.set(details); this.reloadCurrentTaxonomy(); } },
      error: (error: unknown) => this.managedSecurity()?.securityId === security.securityId && this.managerError.set(this.apiMessage(error, 'Proposals could not be applied.')),
    });
  }

  setManual(taxonomy: SecurityTaxonomyClassification): void {
    const security = this.managedSecurity();
    const draft = this.manualDrafts()[taxonomy.taxonomyKey];
    if (security === null || !draft?.name.trim() || draft.weight <= 0 || draft.weight > 100) {
      this.managerError.set('Enter a classification and a weight between 0 and 100.');
      return;
    }
    this.api.updateSecurityClassification(this.workspaceId, security.securityId, taxonomy.taxonomyKey, {
      mode: 'MANUAL', assignments: [{ classificationName: draft.name.trim(), weight: draft.weight }],
    }).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (details) => { if (this.managedSecurity()?.securityId === security.securityId) { this.managedSecurity.set(details); this.reloadCurrentTaxonomy(); } },
      error: (error: unknown) => this.managedSecurity()?.securityId === security.securityId && this.managerError.set(this.apiMessage(error, 'Manual override could not be saved.')),
    });
  }

  useAutomatic(taxonomy: SecurityTaxonomyClassification): void {
    const security = this.managedSecurity();
    if (security === null) return;
    this.api.updateSecurityClassification(this.workspaceId, security.securityId, taxonomy.taxonomyKey, {
      mode: 'AUTO', assignments: [],
    }).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (details) => { if (this.managedSecurity()?.securityId === security.securityId) { this.managedSecurity.set(details); this.reloadCurrentTaxonomy(); } },
      error: (error: unknown) => this.managedSecurity()?.securityId === security.securityId && this.managerError.set(this.apiMessage(error, 'Automatic management could not be restored.')),
    });
  }

  hasProposals(security: SecurityClassifications): boolean {
    return security.taxonomies.some((taxonomy) => taxonomy.status === 'PROPOSED');
  }

  updateManualName(taxonomyKey: string, event: Event): void {
    const current = this.manualDrafts()[taxonomyKey] ?? { name: '', weight: 100 };
    this.manualDrafts.update((drafts) => ({ ...drafts, [taxonomyKey]: { ...current, name: (event.target as HTMLInputElement).value } }));
  }

  updateManualWeight(taxonomyKey: string, event: Event): void {
    const current = this.manualDrafts()[taxonomyKey] ?? { name: '', weight: 100 };
    this.manualDrafts.update((drafts) => ({ ...drafts, [taxonomyKey]: { ...current, weight: Number((event.target as HTMLInputElement).value) } }));
  }

  allocationWidth(value: number | null): string {
    return `${Math.max(0, Math.min(100, (value ?? 0) * 100))}%`;
  }

  unassignedPercentage(detail: TaxonomyDetail): number | null {
    return detail.totalValue.amount === 0 ? null : detail.unassignedValue.amount / detail.totalValue.amount;
  }

  color(node: TaxonomyNode, index: number): string {
    return node.color ?? this.fallbackColors[index % this.fallbackColors.length];
  }

  formatMoney(value: MoneyValue): string {
    return numberFormatter(this.locale, {
      style: 'currency',
      currency: value.currency,
    }).format(value.amount);
  }

  formatPercent(value: number | null): string {
    return value === null
      ? 'Unavailable'
      : numberFormatter(this.locale, {
          style: 'percent',
          maximumFractionDigits: 2,
        }).format(value);
  }

  formatProvenance(value: string | null | undefined): string {
    return value ? value.toLowerCase().replaceAll('_', ' ').replace(/\b\w/g, (letter) => letter.toUpperCase()) : '';
  }

  private loadTaxonomy(taxonomyId: string): void {
    this.detailRequest?.unsubscribe();
    this.classificationRequest?.unsubscribe();
    this.classification.set(null);
    this.drilldownState.set('idle');
    const request = this.isDatabase ? this.api.getDatabaseTaxonomy(this.workspaceId, taxonomyId)
      : this.api.getTaxonomy(this.documentId, taxonomyId);
    this.detailRequest = request.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (detail) => {
        this.detail.set(detail);
        this.state.set('loaded');
      },
      error: (error: unknown) => this.handleError(error),
    });
  }

  private loadClassification(classificationId: string): void {
    if (this.taxonomyId() === null) return;
    this.classificationRequest?.unsubscribe();
    this.drilldownError.set('');
    this.drilldownState.set('loading');
    this.classification.set(null);
    const request = this.isDatabase
      ? this.api.getDatabaseClassification(this.workspaceId, this.taxonomyId()!, classificationId)
      : this.api.getClassification(this.documentId, this.taxonomyId()!, classificationId);
    this.classificationRequest = request.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (classification) => {
        this.classification.set(classification);
        this.drilldownState.set('loaded');
      },
      error: (error: unknown) => {
        const message =
          error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
            ? error.error.message
            : 'The classification details could not be loaded.';
        this.drilldownError.set(message);
        this.drilldownState.set('error');
      },
    });
  }

  reloadCurrentTaxonomy(): void {
    const taxonomyId = this.taxonomyId();
    if (taxonomyId !== null) this.loadTaxonomy(taxonomyId);
  }

  private apiMessage(error: unknown, fallback: string): string {
    return error instanceof HttpErrorResponse && typeof error.error?.message === 'string' ? error.error.message : fallback;
  }

  private handleError(error: unknown): void {
    if (error instanceof HttpErrorResponse && error.status === 0) {
      this.errorTitle.set('Backend unavailable');
      this.errorMessage.set('The vibefolium backend could not be reached.');
    } else if (error instanceof HttpErrorResponse && error.status === 404) {
      this.errorTitle.set('Taxonomy not found');
      this.errorMessage.set('The requested document or taxonomy is not available.');
    } else if (error instanceof HttpErrorResponse && error.status === 423) {
      this.errorTitle.set('Password required');
      this.errorMessage.set('This Portfolio Performance document is encrypted.');
    } else if (error instanceof HttpErrorResponse && error.status === 422) {
      this.errorTitle.set('Document load error');
      this.errorMessage.set('The selected Portfolio Performance document could not be loaded.');
    } else {
      this.errorTitle.set('Could not load taxonomies');
      this.errorMessage.set(
        error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
          ? error.error.message
          : 'The taxonomy API request failed.',
      );
    }
    this.state.set('error');
  }

  private routeFor(taxonomyId: string): string[] {
    return this.isDatabase
      ? ['/workspaces', this.workspaceId, 'taxonomies', taxonomyId]
      : ['/documents', this.documentId, 'taxonomies', taxonomyId];
  }
}
