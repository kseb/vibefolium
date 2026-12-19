import { Pipe, PipeTransform, inject } from '@angular/core';
import { I18nService } from './i18n.service';

// English source messages resolve through a checked catalog, never through DOM rewriting.
@Pipe({ name: 'uiText', pure: false })
export class UiTextPipe implements PipeTransform {
  private readonly i18n = inject(I18nService);
  transform(source: string | null | undefined, params: Record<string, string | number> = {}): string { return this.i18n.text(source, params); }
}
