import { numberFormatter, dateFormatter } from './intl-formatters';
import { EntityCreationFormComponent } from './entity-creation-form.component';
import { workspaceReturnUrl } from './workspace-navigation';
import { UiErrorComponent } from './ui-error.component';
import { UiCodePipe } from './ui-code.pipe';
import { UI_PRIMITIVES } from './ui-primitives';
import { I18nService } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
import { ButtonModule } from 'primeng/button';
import { InputTextModule } from 'primeng/inputtext';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, computed, HostListener, inject, OnDestroy, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { AccountInfo, PortfolioInfo, SecurityInfo, MoneyValue } from './portfolio-api.types';
import { WorkspaceFeatureApi } from './workspace-feature-api.service';
import { BookingPreview, TransactionDraft, UnitDraft } from './workspace-features.types';
@Component({
  selector: 'app-booking-editor', imports: [EntityCreationFormComponent, UiErrorComponent, UiCodePipe, ...UI_PRIMITIVES, UiTextPipe, ButtonModule, InputTextModule, FormsModule], styleUrl: './workspace-feature.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<main>
    <header appPageHeader><div><h1>{{ transactionId ? ('Edit booking' | uiText) : ('New booking' | uiText) }}</h1></div><div class="actions"><button pButton severity="secondary" type="button" (click)="cancel()">{{ 'Cancel' | uiText }}</button></div></header>
    @if (error()) { <div class="error" role="alert"><app-ui-error [message]="error()" /></div> }
    @if (ready()) {
    <section><form (ngSubmit)="review()" (input)="invalidate()" (change)="invalidate()"><fieldset [disabled]="busy()">
      <label>{{ ('Type' | uiText) }}<select name="type" [(ngModel)]="draft.type" [disabled]="!!transactionId" (ngModelChange)="changeType()">
        @for (type of types; track type) { <option [value]="type">{{ type | uiCode }}</option> }
      </select></label>
      <label>{{ ('Date & time' | uiText) }}<input required type="datetime-local" step="1" name="date" [(ngModel)]="draft.dateTime"></label>
      @if (needsAccount()) { <label>{{ draft.type === 'ACCOUNT_TRANSFER' ? ('Source account' | uiText) : ('Account' | uiText) }}<select required name="account" [(ngModel)]="draft.accountId"><option value="">{{ ('Choose' | uiText) }}</option>@for (a of accounts(); track a.id) { <option [value]="a.id">{{ a.name }} · {{ a.currency }}</option> }</select></label> }
      @if (needsPortfolio()) { <label>{{ draft.type === 'PORTFOLIO_TRANSFER' ? ('Source portfolio' | uiText) : ('Portfolio' | uiText) }}<select required name="portfolio" [(ngModel)]="draft.portfolioId"><option value="">{{ ('Choose' | uiText) }}</option>@for (p of portfolios(); track p.id) { <option [value]="p.id">{{ p.name }}</option> }</select></label> }
      @if (draft.type === 'ACCOUNT_TRANSFER') { <label>{{ ('Target account' | uiText) }}<select required name="targetAccount" [(ngModel)]="draft.targetAccountId"><option value="">{{ ('Choose' | uiText) }}</option>@for (a of accounts(); track a.id) { <option [value]="a.id">{{ a.name }} · {{ a.currency }}</option> }</select></label><label>{{ ('Target amount' | uiText) }}<input name="targetAmount" inputmode="decimal" [(ngModel)]="draft.targetAmount"></label> }
      @if (draft.type === 'PORTFOLIO_TRANSFER') { <label>{{ ('Target portfolio' | uiText) }}<select required name="targetPortfolio" [(ngModel)]="draft.targetPortfolioId"><option value="">{{ ('Choose' | uiText) }}</option>@for (p of portfolios(); track p.id) { <option [value]="p.id">{{ p.name }}</option> }</select></label> }
      <label>{{ ('Security' | uiText) }}<select name="security" [(ngModel)]="draft.securityId"><option value="">{{ ('None' | uiText) }}</option>@for (s of securities(); track s.id) { <option [value]="s.id">{{ s.name }} · {{ s.currency }}</option> }</select></label>
      <label>{{ ('Transaction currency' | uiText) }}<input required name="currency" maxlength="3" [(ngModel)]="draft.currency"></label>
      <label>{{ ('Booked amount' | uiText) }}<input required name="amount" inputmode="decimal" [(ngModel)]="draft.amount"></label>
      @if (needsShares() || draft.type === 'DIVIDEND') { <label>{{ ('Shares' | uiText) }}<input name="shares" inputmode="decimal" [(ngModel)]="draft.shares"></label> }
      @if (draft.type === 'DIVIDEND') { <label>{{ ('Ex-date' | uiText) }}<input type="datetime-local" name="exDate" [(ngModel)]="draft.exDate"></label> }
      <details class="additional-fields" [open]="additionalOpen()" (toggle)="toggleAdditional($event)"><summary>{{ 'Taxes, fees & foreign amounts' | uiText }}</summary>
      @if (!draft.units) {
        <label>{{ ('Fees' | uiText) }}<input name="fees" inputmode="decimal" [(ngModel)]="draft.fees"></label><label>{{ ('Taxes' | uiText) }}<input name="taxes" inputmode="decimal" [(ngModel)]="draft.taxes"></label>
        @if (draft.type !== 'ACCOUNT_TRANSFER') { <label>{{ ('Foreign gross currency' | uiText) }}<input name="forexCurrency" maxlength="3" [(ngModel)]="draft.forexCurrency"></label><label>{{ ('Foreign gross amount' | uiText) }}<input name="forexGross" inputmode="decimal" [(ngModel)]="draft.forexGross"></label> }
        <label>{{ ('Exchange rate (transaction currency per foreign unit)' | uiText) }}<input name="rate" inputmode="decimal" [(ngModel)]="draft.exchangeRate"></label>
      }
      @if (draft.units; as units) {
        <p>{{ ('Amounts use the currency of the booking. Foreign values and exchange rates are optional except for gross value units.' | uiText) }}</p>
        @for (u of units; track $index; let i = $index) { <div class="grid">
          <label>{{ ('Unit' | uiText) }}<select [name]="'unitType'+i" [(ngModel)]="u.type"><option value="FEE">{{ 'FEE' | uiCode }}</option><option value="TAX">{{ 'TAX' | uiCode }}</option><option value="GROSS_VALUE">{{ 'GROSS_VALUE' | uiCode }}</option></select></label>
          <label>{{ ('Amount' | uiText) }}<input [name]="'unitAmount'+i" [(ngModel)]="u.amount" inputmode="decimal"></label><label>{{ ('Currency' | uiText) }}<input [name]="'unitCurrency'+i" [(ngModel)]="u.currency" maxlength="3"></label>
          <label>{{ ('Foreign amount' | uiText) }}<input [name]="'unitForex'+i" [(ngModel)]="u.forexAmount" inputmode="decimal"></label><label>{{ ('Foreign currency' | uiText) }}<input [name]="'unitFxCurrency'+i" [(ngModel)]="u.forexCurrency" maxlength="3"></label><label>{{ ('Rate' | uiText) }}<input [name]="'unitRate'+i" [(ngModel)]="u.exchangeRate" inputmode="decimal"></label>
          <button pButton type="button" (click)="removeUnit(i)">{{ ('Remove unit' | uiText) }}</button></div> }
        <button pButton type="button" (click)="addUnit()">{{ ('Add tax / fee / foreign unit' | uiText) }}</button>
      }
      @if (draft.targetUnits; as units) {
        <h2>{{ ('Target booking units' | uiText) }}</h2>
        @for (u of units; track $index; let i = $index) { <div class="grid"><label>{{ ('Unit' | uiText) }}<select [name]="'targetType'+i" [(ngModel)]="u.type"><option value="FEE">{{ 'FEE' | uiCode }}</option><option value="TAX">{{ 'TAX' | uiCode }}</option><option value="GROSS_VALUE">{{ 'GROSS_VALUE' | uiCode }}</option></select></label><label>{{ ('Amount' | uiText) }}<input [name]="'targetAmount'+i" [(ngModel)]="u.amount"></label><label>{{ ('Currency' | uiText) }}<input [name]="'targetCurrency'+i" [(ngModel)]="u.currency"></label><label>{{ ('Foreign amount' | uiText) }}<input [name]="'targetFx'+i" [(ngModel)]="u.forexAmount"></label><label>{{ ('Foreign currency' | uiText) }}<input [name]="'targetFxCurrency'+i" [(ngModel)]="u.forexCurrency"></label><label>{{ ('Rate' | uiText) }}<input [name]="'targetRate'+i" [(ngModel)]="u.exchangeRate"></label><button pButton type="button" (click)="removeTargetUnit(i)">{{ ('Remove unit' | uiText) }}</button></div> }
        <button pButton type="button" (click)="addTargetUnit()">{{ ('Add target unit' | uiText) }}</button>
      }
      </details>
      <label>{{ ('Note' | uiText) }}<textarea name="note" [(ngModel)]="draft.note"></textarea></label>
      <p>{{ ('Amounts and quantities are entered as positive numbers; Portfolio Performance determines their financial effect.' | uiText) }}</p>
      <button pButton class="primary" type="submit">{{ busy() ? ('Working…' | uiText) : ('Preview booking' | uiText) }}</button>
    </fieldset></form></section>
    <section><details [open]="accounts().length === 0"><summary>{{ 'Create missing account, portfolio or security' | uiText }}</summary>
      <app-entity-creation-form [entity]="entity" [accounts]="accounts()" [disabled]="busy()" (create)="createEntity()" />
    </details></section>
    }
    @if (preview(); as p) {
      <section><h2>{{ ('Booking preview' | uiText) }}</h2>@for (warning of p.warnings; track $index) { <p class="warning">{{ warning }}</p> }
        <div class="table-frame"><table><thead><tr><th>{{ ('Owner' | uiText) }}</th><th>{{ ('Type' | uiText) }}</th><th class="numeric">{{ ('Amount' | uiText) }}</th><th class="numeric">{{ ('Shares' | uiText) }}</th></tr></thead><tbody>@for (leg of p.legs; track $index) { <tr><td>{{ leg.owner }}</td><td>{{ leg.type | uiCode }}</td><td class="numeric">{{ money(leg.amount) | uiText }}</td><td>{{ leg.shares }}</td></tr> }</tbody></table></div>
        <h3>{{ ('Account balances' | uiText) }}</h3><div class="table-frame"><table><thead><tr><th>{{ ('Account' | uiText) }}</th><th class="numeric">{{ ('Before' | uiText) }}</th><th class="numeric">{{ ('After' | uiText) }}</th></tr></thead><tbody>@for (a of p.after.accounts; track a.id) { <tr><td>{{ a.name }}</td><td class="numeric">{{ money(accountBefore(a.id, p)) | uiText }}</td><td class="numeric">{{ money(a.currentBalance) | uiText }}</td></tr> }</tbody></table></div>
        <h3>{{ ('Holdings' | uiText) }}</h3><div class="table-frame"><table><thead><tr><th>{{ ('Security' | uiText) }}</th><th class="numeric">{{ ('Before' | uiText) }}</th><th class="numeric">{{ ('After' | uiText) }}</th></tr></thead><tbody>@for (s of holdingRows(p); track s.securityId) { <tr><td>{{ s.name }}</td><td class="numeric">{{ sharesBefore(s.securityId, p) }}</td><td class="numeric">{{ sharesAfter(s.securityId, p) }}</td></tr> }</tbody></table></div>
        <button pButton class="primary" (click)="save()" [disabled]="busy()">{{ ('Save booking' | uiText) }}</button><p>{{ ('Revision' | uiText) }} {{ p.dataVersion }}{{ ('. Saving updates all linked bookings together.' | uiText) }}</p>
      </section>
    }
  </main>`,
})
export class BookingEditorComponent implements OnDestroy {
  readonly i18n = inject(I18nService);
  private readonly api = inject(WorkspaceFeatureApi); private readonly route = inject(ActivatedRoute); private readonly router = inject(Router);
  readonly id = this.route.snapshot.paramMap.get('workspaceId') ?? '';
  readonly transactionId = this.route.snapshot.paramMap.get('transactionId');
  readonly accounts = signal<AccountInfo[]>([]); readonly portfolios = signal<PortfolioInfo[]>([]); readonly securities = signal<SecurityInfo[]>([]);
  readonly preview = signal<BookingPreview | null>(null); readonly error = signal(''); readonly busy = signal(false); readonly ready = signal(!this.transactionId);
  readonly types = ['BUY', 'SELL', 'DIVIDEND', 'DEPOSIT', 'WITHDRAWAL', 'INTEREST', 'INTEREST_CHARGE', 'FEES', 'FEES_REFUND', 'TAXES', 'TAX_REFUND', 'DELIVERY_INBOUND', 'DELIVERY_OUTBOUND', 'ACCOUNT_TRANSFER', 'PORTFOLIO_TRANSFER'];
  draft: TransactionDraft = { type: 'BUY', dateTime: new Date().toLocaleDateString('sv-SE') + 'T12:00', accountId: '', portfolioId: '', securityId: '', targetAccountId: '', targetPortfolioId: '', currency: 'EUR', amount: '', targetAmount: '', shares: '', fees: '0', taxes: '0', forexCurrency: '', forexGross: '', exchangeRate: '', note: '', exDate: null };
  entity = { kind: 'ACCOUNT', name: '', currency: 'EUR', referenceAccountId: '' };
  private requests = new Subscription();
  private baseline = JSON.stringify(this.draft);
  readonly additionalOpen = signal(false);
  toggleAdditional(event: Event): void { this.additionalOpen.set((event.target as HTMLDetailsElement).open); }
  private readonly bookingName = signal('');
  readonly breadcrumbLabel = computed(() => this.bookingName() || this.i18n.text(this.transactionId ? 'Edit booking' : 'New booking'));
  get returnUrl(): string {
    return workspaceReturnUrl(this.id, this.route.snapshot.queryParamMap?.get('returnTo'), `/workspaces/${this.id}/transactions`);
  }
  hasAdditionalValues(): boolean {
    return !!(this.draft.units?.length || this.draft.targetUnits?.length || this.draft.forexCurrency || this.draft.forexGross
      || this.draft.exchangeRate || Number(this.draft.fees) || Number(this.draft.taxes));
  }
  hasUnsavedChanges(): boolean { return this.ready() && JSON.stringify(this.draft) !== this.baseline; }
  canLeave(): boolean { return !this.hasUnsavedChanges() || globalThis.confirm(this.i18n.text('Discard unsaved changes?')); }
  cancel(): void { void this.router.navigateByUrl(this.returnUrl); }
  @HostListener('window:beforeunload', ['$event'])
  beforeUnload(event: BeforeUnloadEvent): void { if (this.hasUnsavedChanges()) { event.preventDefault(); event.returnValue = ''; } }
  constructor() {
    this.reloadOptions();
    if (this.transactionId) this.requests.add(this.api.booking(this.id, this.transactionId).subscribe({ next: p => { this.draft = { ...p.draft, exDate: p.draft.exDate ?? null }; this.baseline = JSON.stringify(this.draft); this.additionalOpen.set(this.hasAdditionalValues()); this.bookingName.set(p.draft.note?.trim() || (p.draft.dateTime ? dateFormatter(this.i18n.locale(), { dateStyle: 'medium' }).format(new Date(p.draft.dateTime)) : '')); this.ready.set(true); }, error: e => this.fail(e) }));
  }
  reloadOptions(): void { this.requests.add(this.api.options(this.id).subscribe({ next: r => { this.accounts.set(r.accounts); this.portfolios.set(r.portfolios); this.securities.set(r.securities); }, error: e => this.fail(e) })); }
  needsAccount(): boolean { return !this.draft.type.startsWith('DELIVERY') && this.draft.type !== 'PORTFOLIO_TRANSFER'; }
  needsPortfolio(): boolean { return ['BUY', 'SELL', 'DELIVERY_INBOUND', 'DELIVERY_OUTBOUND', 'PORTFOLIO_TRANSFER'].includes(this.draft.type); }
  needsShares(): boolean { return this.needsPortfolio(); }
  invalidate(): void { this.preview.set(null); }
  changeType(): void { this.invalidate(); this.draft.units = null; this.draft.targetUnits = null; if (!this.needsShares() && this.draft.type !== 'DIVIDEND') this.draft.shares = ''; }
  addUnit(): void { this.draft.units?.push(this.unit()); this.invalidate(); }
  removeUnit(index: number): void { this.draft.units?.splice(index, 1); this.invalidate(); }
  addTargetUnit(): void { this.draft.targetUnits?.push(this.unit()); this.invalidate(); }
  removeTargetUnit(index: number): void { this.draft.targetUnits?.splice(index, 1); this.invalidate(); }
  private unit(): UnitDraft { return { type: 'FEE', amount: '0', currency: this.draft.currency, forexAmount: '', forexCurrency: '', exchangeRate: '' }; }
  review(): void { if (this.busy()) return; this.preview.set(null); this.error.set(''); this.busy.set(true); this.draft.exDate ||= null;
    this.requests.add(this.api.preview(this.id, this.draft, this.transactionId).subscribe({ next: p => { this.preview.set(p); this.busy.set(false); }, error: e => this.fail(e) })); }
  save(): void { const preview = this.preview(); if (!preview || this.busy()) return; this.busy.set(true);
    this.requests.add(this.api.save(this.id, this.draft, this.transactionId, preview.dataVersion).subscribe({ next: () => { this.busy.set(false); this.baseline = JSON.stringify(this.draft); void this.router.navigateByUrl(this.returnUrl); }, error: e => { this.preview.set(null); this.fail(e); } })); }
  createEntity(): void { if (this.busy()) return; this.busy.set(true); this.invalidate();
    this.requests.add(this.api.createEntity(this.id, this.entity.kind, this.entity.name, this.entity.currency, this.entity.referenceAccountId).subscribe({ next: r => { if (this.entity.kind === 'ACCOUNT') this.draft.accountId = r.id; if (this.entity.kind === 'PORTFOLIO') this.draft.portfolioId = r.id; if (this.entity.kind === 'SECURITY') this.draft.securityId = r.id; this.entity.name = ''; this.busy.set(false); this.reloadOptions(); }, error: e => this.fail(e) })); }
  money(value: MoneyValue | null): string { return value ? numberFormatter(this.i18n.locale(), { style: 'currency', currency: value.currency }).format(value.amount) : 'Unavailable'; }
  accountBefore(id: string, p: BookingPreview): MoneyValue | null { return p.before.accounts.find(a => a.id === id)?.currentBalance ?? null; }
  holdingRows(p: BookingPreview) { return [...new Map([...p.before.holdings, ...p.after.holdings].map(s => [s.securityId, s])).values()]; }
  sharesAfter(id: string, p: BookingPreview): number | string { return p.after.holdings.find(s => s.securityId === id)?.totalShares ?? 'Not held'; }
  sharesBefore(id: string, p: BookingPreview): number | null { return p.before.holdings.find(s => s.securityId === id)?.totalShares ?? null; }
  private fail(e: unknown): void { this.error.set(e instanceof HttpErrorResponse ? e.error?.message ?? 'Unable to complete booking.' : 'Unable to complete booking.'); this.busy.set(false); }
  ngOnDestroy(): void { this.requests.unsubscribe(); }
}
