import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { UiTextPipe } from './ui-text.pipe';
import { messageKeys } from './i18n/catalogs';

@Component({
  selector: 'app-ui-error',
  imports: [UiTextPipe],
  template: `@if (knownMessage()) { {{ message() | uiText }} } @else {
    <span>{{ 'The request could not be completed.' | uiText }}</span>
    <details><summary>{{ 'Original details' | uiText }}</summary><p>{{ message() }}</p></details>
  }`,
  styles: ':host{display:block}details{margin-top:8px;font-size:.85em}summary{cursor:pointer}p{white-space:pre-wrap;overflow-wrap:anywhere}',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class UiErrorComponent {
  readonly message = input<string | null | undefined>('');
  knownMessage(): boolean { return Boolean(messageKeys[(this.message() ?? '').replace(/\s+/g, ' ')]); }
}
