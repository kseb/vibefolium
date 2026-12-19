import { numberFormatter } from './intl-formatters';
import { Pipe, PipeTransform, inject } from '@angular/core';
import { I18nService } from './i18n.service';
import { MoneyValue } from './portfolio-api.types';

@Pipe({ name: 'uiMoney', pure: false })
export class UiMoneyPipe implements PipeTransform {
  private readonly i18n = inject(I18nService);
  transform(value: MoneyValue | null | undefined): string {
    return value ? numberFormatter(this.i18n.locale(), { style: 'currency', currency: value.currency }).format(value.amount) : '—';
  }
}
