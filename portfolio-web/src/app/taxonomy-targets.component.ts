import { numberFormatter } from './intl-formatters';
import { I18nService } from './i18n.service';
import { UiErrorComponent } from './ui-error.component';
import { UI_PRIMITIVES } from './ui-primitives';
import { UiTextPipe } from './ui-text.pipe';
import { ClassificationLabelPipe } from './classification-label.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { ChangeDetectionStrategy, Component, computed, DestroyRef, effect, inject, input, output, signal } from '@angular/core';
import { Subscription } from 'rxjs';

import { PortfolioApiService } from './portfolio-api.service';
import { TaxonomyDetail, TaxonomyNode } from './portfolio-api.types';

interface TargetRow { node: TaxonomyNode; depth: number; parentName: string; }

@Component({
  imports: [UiErrorComponent, ...UI_PRIMITIVES, UiTextPipe, ClassificationLabelPipe, ButtonModule, InputTextModule],
  selector: 'app-taxonomy-targets',
  templateUrl: './taxonomy-targets.component.html',
  styleUrl: './taxonomy-targets.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TaxonomyTargetsComponent {
  readonly i18n = inject(I18nService);
  readonly workspaceId = input.required<string>();
  readonly detail = input.required<TaxonomyDetail>();
  readonly managedTaxonomy = computed(() => {
    const taxonomy = this.detail().taxonomy;
    return taxonomy.managed ? taxonomy.id : null;
  });
  readonly locale = input.required<string>();
  readonly saved = output<void>();
  readonly reload = output<void>();
  readonly editing = signal(false);
  readonly saving = signal(false);
  readonly error = signal('');
  readonly conflict = signal(false);
  readonly drafts = signal<Record<string, string>>({});
  readonly rows = signal<TargetRow[]>([]);
  private readonly api = inject(PortfolioApiService);
  private request?: Subscription;

  constructor() {
    effect(() => {
      this.workspaceId();
      const detail = this.detail();
      this.request?.unsubscribe();
      this.saving.set(false); this.editing.set(false); this.error.set(''); this.conflict.set(false);
      const rows: TargetRow[] = [];
      const visit = (node: TaxonomyNode, depth: number, parentName: string) => {
        rows.push({ node, depth, parentName });
        node.children.forEach(child => visit(child, depth + 1, node.name));
      };
      visit(detail.root, 0, '');
      this.rows.set(rows);
      this.resetDrafts();
    });
    inject(DestroyRef).onDestroy(() => this.request?.unsubscribe());
  }

  private resetDrafts(): void {
    this.drafts.set(Object.fromEntries(this.rows().map(row => [row.node.id,
      (Math.round((row.node.configuredWeight ?? 0) * 10000) / 100).toFixed(2)])));
  }

  begin(): void { this.resetDrafts(); this.error.set(''); this.conflict.set(false); this.editing.set(true); }
  cancel(): void { this.resetDrafts(); this.error.set(''); this.conflict.set(false); this.editing.set(false); }
  change(id: string, event: Event): void {
    this.drafts.update(drafts => ({ ...drafts, [id]: (event.target as HTMLInputElement).value }));
    this.error.set('');
  }

  // Parse decimal percent text to PP's scaled integer without persisting floats.
  scaled(value: string): number | null {
    if (!/^\d+(?:[.,]\d{1,2})?$/.test(value.trim())) return null;
    const [whole, fraction = ''] = value.trim().replace(',', '.').split('.');
    const scaled = Number(whole) * 100 + Number(fraction.padEnd(2, '0'));
    return Number.isSafeInteger(scaled) && scaled <= 10000 ? scaled : null;
  }

  validation(): string {
    for (const row of this.rows().filter(row => row.depth > 0)) {
      if (this.scaled(this.drafts()[row.node.id] ?? '') === null)
        return this.i18n.text('{{name}}: enter a target from 0 to 100% with at most two decimal places.', { name: row.node.name });
    }
    for (const row of this.rows()) {
      if (row.node.children.length && this.siblingSum(row.node) > 10000)
        return this.i18n.text('Targets under {{name}} exceed 100%.', { name: row.node.name });
    }
    return '';
  }

  siblingSum(node: TaxonomyNode): number {
    return node.children.reduce((sum, child) => sum + (this.scaled(this.drafts()[child.id] ?? '') ?? 0), 0);
  }

  incompleteGroups(): string[] {
    return this.rows().filter(row => row.node.children.length && this.siblingSum(row.node) < 10000)
      .map(row => this.i18n.text('{{name}}: child targets total {{total}}%. PP expects 100%; this incomplete state can be saved without normalization.', { name: row.node.name, total: numberFormatter(this.locale()).format(this.siblingSum(row.node) / 100) }));
  }

  percent(value: number | null): string {
    return value === null ? 'Unavailable' : numberFormatter(this.locale(), { style: 'percent', maximumFractionDigits: 2 }).format(value);
  }

  save(): void {
    const validation = this.validation();
    if (validation) { this.error.set(validation); return; }
    const version = this.detail().dataVersion;
    if (version == null) { this.error.set('Reload the taxonomy to obtain its current revision.'); return; }
    if (this.saving() || this.conflict()) return;
    this.saving.set(true); this.error.set('');
    this.request = this.api.updateTaxonomyTargets(this.workspaceId(), this.detail().taxonomy.id, version, {
      targets: this.rows().filter(row => row.depth > 0).map(row => ({
        classificationId: row.node.id, weight: this.scaled(this.drafts()[row.node.id])!,
      })),
    }).subscribe({
      next: () => { this.saving.set(false); this.editing.set(false); this.saved.emit(); },
      error: error => {
        this.saving.set(false);
        this.conflict.set(error?.status === 409);
        this.error.set(error?.status === 409
          ? 'The workspace changed. Your targets were not saved. Reload targets and review your changes before saving again.'
          : error?.error?.message ?? 'Targets could not be saved.');
      },
    });
  }
}
