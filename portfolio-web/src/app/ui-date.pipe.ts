import { dateFormatter } from './intl-formatters';
import { Pipe, PipeTransform, inject } from '@angular/core';
import { I18nService } from './i18n.service';

@Pipe({ name: 'uiDate', pure: false })
export class UiDatePipe implements PipeTransform {
  private readonly i18n = inject(I18nService);
  transform(value: string | null | undefined, precision: 'date' | 'month' = 'date'): string {
    if (!value) return '—';
    const date = new Date(value);
    if (!Number.isFinite(date.getTime())) return value;
    if (precision === 'month') return dateFormatter(this.i18n.locale(), { year: 'numeric', month: 'long', timeZone: 'UTC' }).format(date);
    const dateOnly = /^\d{4}-\d{2}-\d{2}$/.test(value);
    return dateFormatter(this.i18n.locale(), dateOnly
      ? { dateStyle: 'medium', timeZone: 'UTC' }
      : { dateStyle: 'medium', timeStyle: 'short' }).format(date);
  }
}
