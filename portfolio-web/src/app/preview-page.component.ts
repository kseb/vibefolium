import { ChangeDetectionStrategy, Component, computed, effect, input, signal, untracked } from '@angular/core';
import { UiTextPipe } from './ui-text.pipe';

@Component({
  selector: 'app-preview-page',
  imports: [UiTextPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  styles: `:host{display:block;min-width:0}.preview-pagination{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;margin:16px 0;font-size:.8rem}button{font:inherit;padding:8px 12px;border:1px solid var(--border);border-radius:7px;background:var(--surface);color:var(--accent);cursor:pointer}button:disabled{opacity:.55;cursor:not-allowed}
    @media(max-width:560px){
      .preview-pagination{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
      .preview-pagination span{grid-row:1;grid-column:1/-1;text-align:center}
      .preview-pagination button{min-height:44px}
    }`,
  template: `<ng-content />
    @if (items().length > size) {
      <nav class="preview-pagination" [attr.aria-label]="label()">
        <button type="button" [disabled]="current() === 0" (click)="page.set(current() - 1)">{{ '← Previous' | uiText }}</button>
        <span role="status">{{ 'Page' | uiText }} {{ current() + 1 }} {{ 'of' | uiText }} {{ totalPages() }} · {{ start() + 1 }}–{{ end() }} / {{ items().length }}</span>
        <button type="button" [disabled]="current() + 1 >= totalPages()" (click)="page.set(current() + 1)">{{ 'Next →' | uiText }}</button>
      </nav>
    }
  `,
})
export class PreviewPageComponent<T> {
  readonly items = input.required<readonly T[]>();
  readonly label = input.required<string>();
  readonly size = 50;
  readonly page = signal(0);
  readonly totalPages = computed(() => Math.ceil(this.items().length / this.size));
  readonly current = computed(() => Math.min(this.page(), Math.max(0, this.totalPages() - 1)));
  readonly start = computed(() => this.current() * this.size);
  readonly end = computed(() => Math.min(this.start() + this.size, this.items().length));
  readonly visible = computed(() => this.items().slice(this.start(), this.end()));
  constructor() {
    effect(() => {
      const last = Math.max(0, this.totalPages() - 1);
      if (untracked(this.page) > last) this.page.set(last);
    });
  }
}
