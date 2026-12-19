import { FileDropzoneComponent } from './file-dropzone.component';
import { PreviewPageComponent } from './preview-page.component';
import { UiDatePipe } from './ui-date.pipe';
import { UiMoneyPipe } from './ui-money.pipe';
import { UiErrorComponent } from './ui-error.component';
import { UiCodePipe } from './ui-code.pipe';
import { UI_PRIMITIVES } from './ui-primitives';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, inject, OnDestroy, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { Subscription } from 'rxjs';
import { AccountInfo, PortfolioInfo } from './portfolio-api.types';
import { WorkspaceFeatureApi } from './workspace-feature-api.service';
import { PdfPreview } from './workspace-features.types';
@Component({
  selector: 'app-pdf-import', imports: [FileDropzoneComponent, PreviewPageComponent, UiDatePipe, UiMoneyPipe, UiErrorComponent, UiCodePipe, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, FormsModule], styleUrl: './workspace-feature.css', changeDetection: ChangeDetectionStrategy.OnPush,
  styles: [`
    fieldset { min-inline-size: 0; }
    .table-frame { min-width: 0; max-width: 100%; overflow-x: auto; }
    .pdf-actions { margin-top: 16px; justify-content: flex-end; }
    app-file-dropzone + small { display: block; margin-top: 8px; }
    p.ui-state:not(.state-panel) { padding: 8px 0; }
    label, select { max-width: 100%; }
    fieldset > p, fieldset > div > label > span { overflow-wrap: anywhere; }
  `],
  template: `<main>
    <header appPageHeader><div><h1>{{ ('Import PDF statements' | uiText) }}</h1></div></header>
    @if (error()) { <div role="alert" class="error"><app-ui-error [message]="error()" /></div> } @if (message()) { <p appState role="status" class="state-panel">{{ message() | uiText:messageParams() }}</p> }
    @if (!preview()) {
      <section class="card">
        <app-file-dropzone label="PDF files" accept="application/pdf,.pdf" [files]="files" (filesChange)="files = $event" [disabled]="busy()" />
        <small>{{ 'PDFs need a readable text layer.' | uiText }}</small>
        <div appActions class="pdf-actions">
          <button pButton type="button" class="primary" [disabled]="!files.length || busy()" (click)="upload()">
            {{ (busy() ? 'Preparing…' : 'Create preview') | uiText }}
          </button>
        </div>
      </section>
    }
    @if (preview(); as p) { <section class="card"><fieldset [disabled]="busy()">
      <details><summary>{{ 'Import details' | uiText }}</summary><p>{{ 'Preview expires' | uiText }} {{ p.expiresAt | uiDate }} {{ '· revision' | uiText }} {{ p.dataVersion }}</p></details>
      <label>{{ ('Account' | uiText) }}<select [(ngModel)]="p.accountId" (ngModelChange)="changed.set(true)"><option value="">{{ ('Choose' | uiText) }}</option>@for (a of p.accounts ?? accounts(); track a.id) { <option [value]="a.id">{{ a.name }} · {{ a.currency }}</option> }</select></label>
      <label>{{ ('Portfolio' | uiText) }}<select [(ngModel)]="p.portfolioId" (ngModelChange)="changed.set(true)"><option value="">{{ ('Choose' | uiText) }}</option>@for (portfolio of p.portfolios ?? portfolios(); track portfolio.id) { <option [value]="portfolio.id">{{ portfolio.name }}</option> }</select></label>
      <details><summary>{{ ('Secondary owners for extracted transfers' | uiText) }}</summary><label>{{ ('Target account' | uiText) }}<select [(ngModel)]="p.targetAccountId" (ngModelChange)="changed.set(true)"><option value="">{{ ('Choose' | uiText) }}</option>@for (a of p.accounts ?? accounts(); track a.id) { <option [value]="a.id">{{ a.name }}</option> }</select></label><label>{{ ('Target portfolio' | uiText) }}<select [(ngModel)]="p.targetPortfolioId" (ngModelChange)="changed.set(true)"><option value="">{{ ('Choose' | uiText) }}</option>@for (portfolio of p.portfolios ?? portfolios(); track portfolio.id) { <option [value]="portfolio.id">{{ portfolio.name }}</option> }</select></label></details>
      <details><summary>{{ ('Create account or portfolio in this preview' | uiText) }}</summary><label>{{ ('Kind' | uiText) }}<select [(ngModel)]="entity.kind"><option value="ACCOUNT">{{ 'ACCOUNT' | uiCode }}</option><option value="PORTFOLIO">{{ 'PORTFOLIO' | uiCode }}</option></select></label><label>{{ ('Name' | uiText) }}<input [(ngModel)]="entity.name" maxlength="500"></label><label>{{ ('Currency' | uiText) }}<input [(ngModel)]="entity.currency" maxlength="3"></label><button pButton (click)="createEntity()" [disabled]="changed() || !entity.name.trim()">{{ ('Create in preview' | uiText) }}</button><p>{{ ('For portfolios, the selected account becomes the reference account. New records are stored only on confirmation.' | uiText) }}</p></details>
      <h2>{{ ('Files' | uiText) }}</h2>@for (file of p.files; track file.id) { <div><label><span>{{ file.name }}</span><span><input type="checkbox" [(ngModel)]="file.excluded" (ngModelChange)="changed.set(true)">  {{ ('Explicitly exclude this file' | uiText) }}</span></label>@for (e of file.errors; track $index) { <p class="warning">{{ e }}</p> }</div> }
      <h2>{{ ('Extracted items' | uiText) }}</h2><app-preview-page [items]="p.items" [label]="'Extracted items' | uiText" #itemsPage><div class="table-frame" tabindex="0" role="region" [attr.aria-label]="'Extracted items' | uiText"><table><thead><tr><th>{{ ('Import' | uiText) }}</th><th>{{ ('File / bank' | uiText) }}</th><th>{{ ('Date' | uiText) }}</th><th>{{ ('Item' | uiText) }}</th><th>{{ ('Security' | uiText) }}</th><th class="numeric">{{ ('Amount' | uiText) }}</th><th>{{ ('Validation' | uiText) }}</th></tr></thead><tbody>
        @for (item of itemsPage.visible(); track item.id) { <tr><td><input type="checkbox" [attr.aria-label]="('Import ' | uiText)+item.description" [(ngModel)]="item.selected" (ngModelChange)="changed.set(true)"></td><td>{{ item.fileName }}<br>{{ item.bank }}</td><td>{{ item.date | uiDate }}</td><td>{{ item.description }}</td><td>{{ item.securityName }}</td><td>{{ item.amount | uiMoney }}</td><td>{{ item.blocking ? ('Blocked' | uiText) : item.duplicate ? ('Duplicate' | uiText) : ('Ready' | uiText) }}@for (m of item.messages; track $index) { <p>{{ m }}</p> }</td></tr> }
      </tbody></table></div></app-preview-page>
      @if (changed()) { <p appState>{{ 'Update the preview before confirming your changed selection.' | uiText }}</p> }
      <div appActions class="pdf-actions">
        <button pButton severity="secondary" type="button" (click)="cancel()">{{ 'Cancel import' | uiText }}</button>
        @if (changed()) {
          <button pButton type="button" (click)="review()">{{ 'Update preview' | uiText }}</button>
        } @else {
          <button pButton type="button" [disabled]="!p.canConfirm" (click)="confirm()">{{ 'Confirm import' | uiText }}</button>
        }
      </div>
    </fieldset></section> }
  </main>`,
})
export class PdfImportComponent implements OnDestroy {
  private readonly api = inject(WorkspaceFeatureApi); readonly id = inject(ActivatedRoute).snapshot.paramMap.get('workspaceId') ?? '';
  readonly preview = signal<PdfPreview | null>(null); readonly accounts = signal<AccountInfo[]>([]); readonly portfolios = signal<PortfolioInfo[]>([]);
  readonly busy = signal(false); readonly error = signal(''); readonly message = signal(''); readonly messageParams = signal<Record<string, string | number>>({}); readonly changed = signal(false);
  entity = { kind: 'ACCOUNT', name: '', currency: 'EUR' };
  files: File[] = []; private requests = new Subscription();
  constructor() { this.requests.add(this.api.options(this.id).subscribe({ next: r => { this.accounts.set(r.accounts); this.portfolios.set(r.portfolios); }, error: e => this.fail(e) })); }
  upload(): void { if (this.busy()) return; this.busy.set(true); this.error.set(''); this.message.set(''); this.requests.add(this.api.uploadPdf(this.id, this.files).subscribe({ next: p => { this.preview.set(p); this.changed.set(false); this.busy.set(false); }, error: e => this.fail(e) })); }
  review(): void { const p = this.preview(); if (!p || this.busy()) return; this.busy.set(true); this.error.set(''); this.requests.add(this.api.updatePdf(this.id, p).subscribe({ next: next => { this.preview.set(next); this.changed.set(false); this.busy.set(false); }, error: e => this.fail(e) })); }
  createEntity(): void { const p = this.preview(); if (!p || this.busy() || this.changed()) return; this.busy.set(true);
    this.requests.add(this.api.createPdfEntity(this.id, p.id, { ...this.entity, referenceAccountId: p.accountId }).subscribe({ next: next => { this.preview.set(next); this.entity.name = ''; this.busy.set(false); }, error: e => this.fail(e) }));
  }
  confirm(): void { const p = this.preview(); if (!p || this.busy() || this.changed() || !p.canConfirm) return; this.busy.set(true); this.error.set(''); this.requests.add(this.api.confirmPdf(this.id, p.id).subscribe({ next: r => { this.preview.set(null); this.files = []; this.messageParams.set({ count: r.imported }); this.message.set('{{count}} items imported.'); this.busy.set(false); }, error: e => this.fail(e) })); }
  cancel(): void { const p = this.preview(); if (!p || this.busy()) return; this.busy.set(true); this.requests.add(this.api.cancelPdf(this.id, p.id).subscribe({ next: () => { this.preview.set(null); this.busy.set(false); }, error: e => this.fail(e) })); }
  private fail(e: unknown): void { this.error.set(e instanceof HttpErrorResponse ? e.error?.message ?? 'Unable to process PDF import.' : 'Unable to process PDF import.'); this.busy.set(false); }
  ngOnDestroy(): void { this.requests.unsubscribe(); }
}
