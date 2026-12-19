import { numberFormatter } from './intl-formatters';
import { SecurityTableComponent } from './security-table.component';
import { EntityCreationFormComponent } from './entity-creation-form.component';
import { WorkspaceFeatureApi } from './workspace-feature-api.service';
import { UiErrorComponent } from './ui-error.component';
import { I18nService } from './i18n.service';
import { UI_PRIMITIVES } from './ui-primitives';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, inject, signal } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { forkJoin, Subscription } from 'rxjs';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

import { PortfolioApiService } from './portfolio-api.service';
import { AccountInfo, ClientInfo, PortfolioInfo } from './portfolio-api.types';

@Component({
  selector: 'app-database-workspace',
  imports: [EntityCreationFormComponent, UiErrorComponent, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, SecurityTableComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <main>
      <header appPageHeader><h1>{{ 'Master data' | uiText }}</h1><div appActions><a class="primary-action" [href]="exportUrl">{{ ('Export Portfolio Performance file →' | uiText) }}</a></div></header>
      @if (loading()) { <p appState class="state-panel">{{ 'Loading…' | uiText }}</p> }
      @if (error()) { <div class="error" role="alert"><app-ui-error [message]="error()" /></div> }
      @if (client(); as client) {
        <section class="summary">
          <div><span>{{ ('Base currency' | uiText) }}</span><strong>{{ client.baseCurrency }}</strong></div>
          <div><span>{{ ('Accounts' | uiText) }}</span><strong>{{ client.accountCount }}</strong></div>
          <div><span>{{ ('Portfolios' | uiText) }}</span><strong>{{ client.portfolioCount }}</strong></div>
          <div><span>{{ ('Securities' | uiText) }}</span><strong>{{ client.securityCount }}</strong></div>
        </section>
        <section class="content-section"><details [open]="accounts().length === 0"><summary>{{ 'Create missing account, portfolio or security' | uiText }}</summary>
          <app-entity-creation-form [entity]="entity" [accounts]="referenceAccounts()" [disabled]="creating()" (create)="createEntity()" />
          @if (creationError()) { <div role="alert"><app-ui-error [message]="creationError()" /></div> }
          @if (creationMessage()) { <p appState role="status" class="inline-status">{{ creationMessage() | uiText }}</p> }
        </details></section>
        <section><h2>{{ ('Accounts' | uiText) }}</h2>@if (accounts().length === 0) { <p>{{ ('No accounts yet.' | uiText) }}</p> } @else { <div class="table-frame"><table><thead><tr><th>{{ ('Name' | uiText) }}</th><th>{{ ('Currency' | uiText) }}</th><th class="numeric">{{ ('Balance' | uiText) }}</th></tr></thead><tbody>
          @for (account of accounts(); track account.id) { <tr><td>{{ account.name }}</td><td>{{ account.currency }}</td><td>{{ account.currentBalance === null ? ('Unavailable' | uiText) : money(account.currentBalance, account.currency) }}</td></tr> }
        </tbody></table></div> }</section>
        <section><h2>{{ ('Investment portfolios' | uiText) }}</h2>@if (portfolios().length === 0) { <p>{{ ('No investment portfolios yet.' | uiText) }}</p> } @else { <div class="table-frame"><table><thead><tr><th>{{ ('Name' | uiText) }}</th><th>{{ ('Reference account' | uiText) }}</th></tr></thead><tbody>
          @for (portfolio of portfolios(); track portfolio.id) { <tr><td>{{ portfolio.name }}</td><td>{{ portfolio.referenceAccountName ?? '—' }}</td></tr> }
        </tbody></table></div> }</section>
        <section><h2>{{ 'Securities' | uiText }}</h2>
          <app-security-table mode="securities" [workspaceId]="id" [returnUrl]="'/workspaces/' + id"
            [revision]="securitiesRevision()" />
        </section>

      }
    </main>`,
  styleUrl: './workspace-feature.css',
  styles: [`
    .inline-status { padding: 8px 0; }
    .summary { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 16px; }
    .summary div { padding: 20px; border: 1px solid var(--border); border-radius: 12px; background: var(--surface); }
    .summary span { display: block; color: var(--muted); font-size: .8rem; }
    .summary strong { font-size: 1.4rem; }
    @media (max-width: 700px) { .summary { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
  `],
})
export class DatabaseWorkspaceComponent {
  readonly i18n = inject(I18nService);
  money(value: number, currency: string): string { return numberFormatter(this.i18n.locale(), { style: 'currency', currency }).format(value); }
  private readonly api = inject(PortfolioApiService);
  private readonly features = inject(WorkspaceFeatureApi);
  private readonly destroyRef = inject(DestroyRef);
  private request?: Subscription;
  readonly creating = signal(false);
  readonly creationError = signal('');
  readonly creationMessage = signal('');
  entity = { kind: 'ACCOUNT', name: '', currency: 'EUR', referenceAccountId: '' };
  readonly id = inject(ActivatedRoute).snapshot.paramMap.get('workspaceId') ?? '';
  readonly loading = signal(true);
  readonly error = signal('');
  readonly client = signal<ClientInfo | null>(null);
  readonly accounts = signal<AccountInfo[]>([]);
  readonly portfolios = signal<PortfolioInfo[]>([]);
  readonly referenceAccounts = signal<AccountInfo[]>([]);
  readonly securitiesRevision = signal(0);
  readonly exportUrl = this.api.exportWorkspaceUrl(this.id);

  constructor() { this.load(); this.destroyRef.onDestroy(() => { this.request?.unsubscribe(); }); }

  createEntity(): void {
    if (this.creating()) return;
    this.creating.set(true); this.creationError.set(''); this.creationMessage.set('');
    this.features.createEntity(this.id, this.entity.kind, this.entity.name, this.entity.currency, this.entity.referenceAccountId)
      .pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: () => { this.creating.set(false); this.entity.name = ''; this.creationMessage.set('Record created.'); this.load(); },
        error: error => { this.creating.set(false); this.creationError.set(error instanceof HttpErrorResponse ? error.error?.message ?? 'Unable to create record.' : 'Unable to create record.'); },
      });
  }

  load(): void {
    this.request?.unsubscribe(); this.loading.set(true); this.error.set('');
    this.request = forkJoin({
      client: this.api.getDatabaseClient(this.id),
      accounts: this.api.getDatabaseAccounts(this.id),
      portfolios: this.api.getDatabasePortfolios(this.id),
      bookingOptions: this.features.options(this.id),
    }).subscribe({
      next: result => {
        this.client.set(result.client);
        this.accounts.set(result.accounts);
        this.portfolios.set(result.portfolios);
        this.referenceAccounts.set(result.bookingOptions.accounts);
        this.securitiesRevision.update(revision => revision + 1);
        this.loading.set(false);
      },
      error: (error: unknown) => { this.error.set(error instanceof HttpErrorResponse && error.status === 0 ? 'The backend could not be reached.' : 'This database workspace could not be loaded.'); this.loading.set(false); },
    });
  }
}
