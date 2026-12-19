import { workspaceReturnUrl } from './workspace-navigation';
import { UiErrorComponent } from './ui-error.component';
import { UiCodePipe } from './ui-code.pipe';
import { UiDatePipe } from './ui-date.pipe';
import { UI_PRIMITIVES } from './ui-primitives';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, computed, inject, OnDestroy, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { WorkspaceFeatureApi } from './workspace-feature-api.service';
import { QualityIssue, QualityReport } from './workspace-features.types';
@Component({
  selector: 'app-data-quality', imports: [UiErrorComponent, UiCodePipe, UiDatePipe, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, RouterLink, FormsModule],
  changeDetection: ChangeDetectionStrategy.OnPush, styleUrl: './workspace-feature.css',
  template: `<main>
    
    <header appPageHeader>
      <h1>{{ 'Data quality' | uiText }}</h1>
      <div appActions>
        <button pButton severity="secondary" type="button" (click)="load()" [disabled]="loading()">
          {{ (loading() ? 'Loading…' : 'Reload report') | uiText }}
        </button>
      </div>
    </header>
    @if (error()) { <div role="alert" class="error"><app-ui-error [message]="error()" /></div> }
    @if (report(); as report) {
      <p role="status">{{ report.issueCount }} {{ ('issues · observed' | uiText) }} {{ report.observedAt | uiDate }}</p>
      @if (refreshing()) { <p role="status">{{ ('Background quotes are updating. This report reloads when the update finishes.' | uiText) }}</p> }
      @if (report.pausedQuoteRefreshes?.length) {
        <section aria-labelledby="paused-quotes-heading">
          <h2 id="paused-quotes-heading">{{ 'Paused quote updates' | uiText }}</h2>
          <ul>
            @for (pause of report.pausedQuoteRefreshes; track pause.securityId) {
              <li>
                <a [routerLink]="['/workspaces', id, 'securities', pause.securityId]"
                  [queryParams]="{returnTo: returnUrl}">{{ pause.name }}</a>
                @if (pause.reason) { · {{ pause.reason }} }
                @if (pause.reviewOn) {
                  · {{ (reviewDue(pause.reviewOn) ? 'Review due' : 'Review on') | uiText }}
                  {{ pause.reviewOn | uiDate }}
                }
              </li>
            }
          </ul>
        </section>
      }
      <label>{{ ('Issue type' | uiText) }}<select [ngModel]="filter()" (ngModelChange)="filter.set($event)"><option value="">{{ ('All issues' | uiText) }}</option>
        @for (code of codes(); track code) { <option [value]="code">{{ code | uiCode }}</option> }
      </select></label>
      @for (warning of report.warnings; track $index) { <p class="warning" role="status">{{ warning }}</p> }
      <section><div class="table-frame"><table><thead><tr><th>{{ ('Issue' | uiText) }}</th><th>{{ ('Record' | uiText) }}</th><th>{{ ('Meaning' | uiText) }}</th><th>{{ ('Observed' | uiText) }}</th><th>{{ ('Correction' | uiText) }}</th></tr></thead><tbody>
        @for (issue of visible(); track $index) { <tr><td>{{ issue.severity | uiCode }} · {{ issue.code | uiCode }}</td><td>{{ issue.entityName }}</td>
          <td>{{ issue.message }}</td><td>{{ issue.observedAt | uiDate }}</td><td><a [routerLink]="link(issue)" [queryParams]="{returnTo: returnUrl}">{{ ('Review →' | uiText) }}</a></td></tr> }
      </tbody></table></div>
      @if (!visible().length) { <p>{{ ('No issues in this selection.' | uiText) }}</p> }</section>
      <p>{{ ('Quote refreshes run through the existing overview and background service. Reload this report to see completed updates.' | uiText) }}</p>
    }
  </main>`,
})
export class DataQualityComponent implements OnDestroy {
  private readonly router = inject(Router);
  get returnUrl(): string { return workspaceReturnUrl(this.id, this.router.url, `/workspaces/${this.id}/data-quality`); }
  private readonly api = inject(WorkspaceFeatureApi);
  readonly id = inject(ActivatedRoute).snapshot.paramMap.get('workspaceId') ?? '';
  readonly report = signal<QualityReport | null>(null);
  readonly loading = signal(false); readonly error = signal(''); readonly filter = signal('');
  readonly codes = computed(() => [...new Set(this.report()?.issues.map(i => i.code) ?? [])].sort());
  readonly visible = computed(() => this.report()?.issues.filter(i => !this.filter() || i.code === this.filter()) ?? []);
  readonly refreshing = computed(() => this.report()?.marketData.securities.some(s => s.status === 'STALE_REFRESHING') ?? false);
  private poll?: ReturnType<typeof setTimeout>;
  private request?: Subscription;
  constructor() { this.load(); }
  load(): void {
    clearTimeout(this.poll); this.request?.unsubscribe(); this.loading.set(true); this.error.set('');
    this.request = this.api.quality(this.id).subscribe({
      next: report => {
        this.report.set(report); this.loading.set(false);
        if (this.refreshing()) this.poll = setTimeout(() => this.load(), 3000);
      },
      error: (e: unknown) => { this.error.set(e instanceof HttpErrorResponse ? e.error?.message ?? 'Unable to load report.' : 'Unable to load report.'); this.loading.set(false); },
    });
  }
  reviewDue(date: string): boolean {
    const today = new Date();
    const [year, month, day] = date.split('-').map(Number);
    return new Date(year, month - 1, day) <= today;
  }

  link(issue: QualityIssue): string[] {
    if (issue.transactionId) return ['/workspaces', this.id, 'transactions', issue.transactionId, 'edit'];
    if (issue.code === 'UNCLASSIFIED' && issue.taxonomyId) return ['/workspaces', this.id, 'taxonomies', issue.taxonomyId];
    if (issue.securityId) return ['/workspaces', this.id, 'securities', issue.securityId];
    if (issue.taxonomyId) return ['/workspaces', this.id, 'taxonomies', issue.taxonomyId];
    return ['/workspaces', this.id, 'transactions'];
  }
  ngOnDestroy(): void { clearTimeout(this.poll); this.request?.unsubscribe(); }
}
