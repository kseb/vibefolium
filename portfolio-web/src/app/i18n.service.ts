import { DOCUMENT } from '@angular/common';
import { DestroyRef, Injectable, computed, effect, inject, signal } from '@angular/core';
import { TranslocoService } from '@jsverse/transloco';
import { PrimeNG } from 'primeng/config';
import { catalogs, messageKeys } from './i18n/catalogs';

export type LanguagePreference = 'auto' | 'de' | 'en';
export function browserLanguage(languages: readonly string[]): 'de' | 'en' {
  for (const language of languages) {
    const base = language.toLowerCase().split('-')[0];
    if (base === 'de' || base === 'en') return base;
  }
  return 'en';
}
export const appName = 'vibefolium';
const storageKey = 'portfolio.language';

@Injectable({ providedIn: 'root' })
export class I18nService {
  private readonly document = inject(DOCUMENT);
  private readonly engine = inject(TranslocoService);
  private readonly prime = inject(PrimeNG, { optional: true });
  private readonly primeDefaults = { ...this.prime?.translation, aria: { ...this.prime?.translation.aria } };
  private readonly browserLanguages = signal<readonly string[]>(globalThis.navigator?.languages ?? [globalThis.navigator?.language ?? 'en']);
  readonly pageTitle = signal(appName);
  readonly preference = signal<LanguagePreference>(this.readPreference());
  readonly language = computed(() => this.preference() === 'auto' ? browserLanguage(this.browserLanguages()) : this.preference() as 'de' | 'en');
  readonly locale = computed(() => {
    const language = this.language();
    return this.preference() === 'auto'
      ? this.browserLanguages().find(value => value.toLowerCase().split('-')[0] === language) ?? (language === 'de' ? 'de-DE' : 'en-US')
      : language === 'de' ? 'de-DE' : 'en-US';
  });
  constructor() {
    this.engine.setTranslation(catalogs.en, 'en');
    this.engine.setTranslation(catalogs.de, 'de');
    effect(() => {
      const language = this.language();
      this.engine.setActiveLang(language);
      this.document.documentElement.lang = language;
      this.document.title = this.pageTitle() === appName
        ? appName : this.text(this.pageTitle()) + ' · ' + appName;
      this.prime?.setTranslation(language === 'de' ? {
        ...this.primeDefaults,
        accept: 'Bestätigen', reject: 'Abbrechen', emptyMessage: 'Keine Ergebnisse',
        emptyFilterMessage: 'Keine Ergebnisse', startsWith: 'Beginnt mit', contains: 'Enthält',
        notContains: 'Enthält nicht', endsWith: 'Endet mit', equals: 'Gleich', notEquals: 'Ungleich',
        noFilter: 'Kein Filter', clear: 'Zurücksetzen', apply: 'Anwenden', matchAll: 'Alle Bedingungen',
        matchAny: 'Eine Bedingung', addRule: 'Bedingung hinzufügen', removeRule: 'Bedingung entfernen',
        aria: { ...this.primeDefaults.aria, close: 'Schließen', navigation: 'Navigation', nextPageLabel: 'Nächste Seite', previousPageLabel: 'Vorherige Seite', firstPageLabel: 'Erste Seite', lastPageLabel: 'Letzte Seite', selectRow: 'Zeile auswählen', unselectRow: 'Zeile abwählen' },
      } : { ...this.primeDefaults, accept: 'Accept', reject: 'Cancel', emptyMessage: 'No results', emptyFilterMessage: 'No results', startsWith: 'Starts with', contains: 'Contains', notContains: 'Does not contain', endsWith: 'Ends with', equals: 'Equals', notEquals: 'Not equals', noFilter: 'No filter', clear: 'Clear', apply: 'Apply', matchAll: 'Match all', matchAny: 'Match any', addRule: 'Add rule', removeRule: 'Remove rule', aria: { ...this.primeDefaults.aria, close: 'Close', navigation: 'Navigation', nextPageLabel: 'Next page', previousPageLabel: 'Previous page', firstPageLabel: 'First page', lastPageLabel: 'Last page', selectRow: 'Select row', unselectRow: 'Unselect row' } });
    });
    const update = () => this.browserLanguages.set(globalThis.navigator?.languages ?? ['en']);
    globalThis.addEventListener?.('languagechange', update);
    inject(DestroyRef).onDestroy(() => globalThis.removeEventListener?.('languagechange', update));
  }
  setPreference(value: LanguagePreference): void {
    if (!['auto', 'de', 'en'].includes(value)) return;
    this.preference.set(value);
    try { globalThis.localStorage?.setItem(storageKey, value); } catch { /* Private browsing may disable storage. */ }
  }
  text(source: string | null | undefined, params: Record<string, string | number> = {}): string {
    if (!source) return source ?? '';
    const language = this.language();
    const key = messageKeys[source.replace(/\s+/g, ' ')];
    if (!key) return source; // Names and original backend diagnostics are never rewritten.
    return this.engine.translate(key, params, language);
  }
  private readPreference(): LanguagePreference {
    try {
      const value = globalThis.localStorage?.getItem(storageKey);
      return value === 'de' || value === 'en' ? value : 'auto';
    } catch { return 'auto'; }
  }
}
