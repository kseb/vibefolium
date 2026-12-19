import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { I18nService, LanguagePreference } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
@Component({
  selector: 'app-language-control',
  imports: [UiTextPipe],
  template: `<label class="language-control"><span>{{ 'Language' | uiText }}</span><select [value]="i18n.preference()" (change)="setLanguage($event)"><option value="auto">{{ 'Automatic' | uiText }}</option><option value="de">Deutsch</option><option value="en">English</option></select></label>`,
  styles: `.language-control{display:grid;gap:7px;font-size:.8rem;color:var(--muted)}select{font:inherit;color:var(--text);background:var(--surface);border:1px solid var(--border);border-radius:7px;padding:9px 12px;width:100%}`,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LanguageControlComponent {
  readonly i18n = inject(I18nService);
  setLanguage(event: Event): void { this.i18n.setPreference((event.target as HTMLSelectElement).value as LanguagePreference); }
}
