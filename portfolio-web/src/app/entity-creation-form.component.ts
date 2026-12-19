import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ButtonModule } from 'primeng/button';
import { AccountInfo } from './portfolio-api.types';
import { UiCodePipe } from './ui-code.pipe';
import { UiTextPipe } from './ui-text.pipe';

export interface EntityDraft { kind: string; name: string; currency: string; referenceAccountId: string; }

@Component({
  selector: 'app-entity-creation-form',
  imports: [FormsModule, ButtonModule, UiCodePipe, UiTextPipe],
  styleUrl: './workspace-feature.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<form (ngSubmit)="create.emit()"><fieldset [disabled]="disabled()">
    <label>{{ 'Kind' | uiText }}<select name="kind" [(ngModel)]="entity().kind"><option value="ACCOUNT">{{ 'ACCOUNT' | uiCode }}</option><option value="PORTFOLIO">{{ 'PORTFOLIO' | uiCode }}</option><option value="SECURITY">{{ 'SECURITY' | uiCode }}</option></select></label>
    <label>{{ 'Name' | uiText }}<input required name="entityName" maxlength="500" [(ngModel)]="entity().name"></label>
    <label>{{ 'Currency' | uiText }}<input required name="entityCurrency" maxlength="3" [(ngModel)]="entity().currency"></label>
    @if (entity().kind === 'PORTFOLIO') { <label>{{ 'Reference account' | uiText }}<select required name="reference" [(ngModel)]="entity().referenceAccountId"><option value="">{{ 'Choose' | uiText }}</option>@for (account of accounts(); track account.id) { <option [value]="account.id">{{ account.name }}</option> }</select></label> }
    <div class="actions"><button pButton type="submit">{{ 'Create' | uiText }}</button><small>{{ 'Creates the named record immediately. Add security identifiers through its existing details editor.' | uiText }}</small></div>
  </fieldset></form>`,
})
export class EntityCreationFormComponent {
  readonly entity = input.required<EntityDraft>();
  readonly accounts = input<AccountInfo[]>([]);
  readonly disabled = input(false);
  readonly create = output<void>();
}
