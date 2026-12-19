import { inject, Pipe, PipeTransform } from '@angular/core';
import { I18nService } from './i18n.service';
import { messageKeys } from './i18n/catalogs';

const englishRegions = new Intl.DisplayNames('en', { type: 'region', fallback: 'none' });
const germanRegions = new Intl.DisplayNames('de', { type: 'region', fallback: 'none' });
const regionCodes = new Map<string, string>([
  ['Czech Republic', 'CZ'], ['Hong Kong', 'HK'], ['Macau', 'MO'], ['Turkey', 'TR'],
  ['Ivory Coast', 'CI'], ['Congo', 'CG'], ['Congo Kinshasa', 'CD'], ['Congo Brazzaville', 'CG'],
].map(([name, code]) => [normalizeRegion(name), code]));
const letters = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ';

function normalizeRegion(name: string): string {
  return name.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase().replace(/[^a-z]+/g, ' ').trim();
}

for (const first of letters) {
  for (const second of letters) {
    const code = first + second;
    const name = englishRegions.of(code);
    if (name) regionCodes.set(normalizeRegion(name), code);
  }
}

@Pipe({ name: 'classificationLabel', pure: false })
export class ClassificationLabelPipe implements PipeTransform {
  private readonly i18n = inject(I18nService);

  transform(name: string, taxonomy: string | null | undefined): string {
    if (!taxonomy || this.i18n.language() === 'en') return name;
    if (messageKeys[name]?.startsWith('taxonomy_category_')) return this.i18n.text(name);
    if (taxonomy === 'portfolio-web:auto-country' || taxonomy === 'AUTO_COUNTRY' || taxonomy === 'COUNTRY') {
      const code = regionCodes.get(normalizeRegion(name));
      return code ? germanRegions.of(code) ?? name : name;
    }
    return name;
  }
}
