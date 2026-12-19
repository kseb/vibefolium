import { ChangeDetectionStrategy, Component, input, output, signal } from '@angular/core';
import { UiTextPipe } from './ui-text.pipe';

@Component({
  selector: 'app-file-dropzone',
  imports: [UiTextPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  styles: [`
    :host { display: block; min-width: 0; }
    .dropzone { width: 100%; min-width: 0; display: grid; grid-template-columns: minmax(0, 1fr); gap: 12px; padding: clamp(12px, 3vw, 20px); border: 1px dashed #a9bbb0; border-radius: 10px; background: var(--canvas); }
    .active, .dropzone:focus-within { border-color: var(--accent); background: var(--accent-soft); }
    label { min-width: 0; overflow-wrap: anywhere; display: grid; gap: 8px; cursor: pointer; }
    strong { color: var(--text); }
    input { box-sizing: border-box; width: 100%; min-width: 0; max-width: 100%; font-size: 0; }
    input::file-selector-button {
      margin-inline-end: 8px; padding: 9px 12px; min-height: 42px;
      border: 1px solid var(--border); border-radius: 7px;
      background: var(--surface); color: var(--accent); font-size: .85rem; font-weight: 650; cursor: pointer;
    }
    ul { min-width: 0; margin: 0; padding: 0; list-style: none; }
    li { min-width: 0; flex-wrap: wrap; display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 6px 0; }
    strong, span { overflow-wrap: anywhere; min-width: 0; }
    button { flex-shrink: 0; }
  `],
  template: `
    <div class="dropzone" [class.active]="dragging()" [attr.aria-disabled]="disabled()"
      (dragover)="dragOver($event)" (dragleave)="dragLeave($event)" (drop)="drop($event)">
      <label><strong>{{ label() | uiText }}</strong><span>{{ 'Drag files here or choose them below.' | uiText }}</span>
        <input type="file" [attr.aria-label]="label() | uiText" [accept]="accept()" multiple [disabled]="disabled()" (change)="choose($event)">
      </label>
      @if (files().length) {
        <ul [attr.aria-label]="'Selected files' | uiText">
          @for (file of files(); track $index) {
            <li><span>{{ file.name }}</span><button type="button" [disabled]="disabled()"
              [attr.aria-label]="('Remove' | uiText) + ' ' + file.name" (click)="remove($index)">{{ 'Remove' | uiText }}</button></li>
          }
        </ul>
      }
    </div>
  `,
})
export class FileDropzoneComponent {
  readonly label = input.required<string>();
  readonly accept = input('');
  readonly files = input<File[]>([]);
  readonly disabled = input(false);
  readonly filesChange = output<File[]>();
  readonly dragging = signal(false);

  choose(event: Event): void {
    const input = event.target as HTMLInputElement;
    this.add(Array.from(input.files ?? []));
    input.value = '';
  }

  dragOver(event: DragEvent): void {
    event.preventDefault();
    if (!this.disabled()) this.dragging.set(true);
  }

  dragLeave(event: DragEvent): void {
    if (!(event.relatedTarget instanceof Node) || !(event.currentTarget as Node).contains(event.relatedTarget))
      this.dragging.set(false);
  }

  drop(event: DragEvent): void {
    event.preventDefault();
    this.dragging.set(false);
    this.add(Array.from(event.dataTransfer?.files ?? []));
  }

  remove(index: number): void {
    if (!this.disabled()) this.filesChange.emit(this.files().filter((_, i) => i !== index));
  }

  private add(files: File[]): void {
    if (!this.disabled() && files.length) this.filesChange.emit([...this.files(), ...files]);
  }
}
