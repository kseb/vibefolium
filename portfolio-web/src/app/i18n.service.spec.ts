import { Component, inject } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { browserLanguage, I18nService } from './i18n.service';
import { UiTextPipe } from './ui-text.pipe';
import { UiCodePipe, codeLabels } from './ui-code.pipe';
import { UiDatePipe } from './ui-date.pipe';
import { catalogs, messageKeys } from './i18n/catalogs';
import { LanguageControlComponent } from './language-control.component';

@Component({
  imports: [UiTextPipe, UiCodePipe, UiDatePipe, LanguageControlComponent],
  template: `<app-language-control /><h1>{{ 'My portfolios' | uiText }}</h1><p>{{ 'BUY' | uiCode }}</p><time>{{ '2026-10-16' | uiDate }}</time><output>{{ amount() }}</output><span>{{ name }}</span>`,
})
class LanguageFixture {
  readonly i18n = inject(I18nService);
  readonly name = 'My portfolios'; // An entity name matching a message must remain untouched.
  amount(): string { return new Intl.NumberFormat(this.i18n.locale(), { style: 'currency', currency: 'EUR' }).format(1234.56); }
}

describe('Portfolio internationalization', () => {
  beforeEach(() => localStorage.removeItem('portfolio.language'));
  afterEach(() => localStorage.removeItem('portfolio.language'));

  it('uses browser preferences in order, including regional variants and the English fallback', () => {
    expect(browserLanguage(['fr-FR', 'de-AT', 'en-US'])).toBe('de');
    expect(browserLanguage(['en-GB', 'de-DE'])).toBe('en');
    expect(browserLanguage(['DE-ch'])).toBe('de');
    expect(browserLanguage(['fr-FR', 'es'])).toBe('en');
    expect(browserLanguage([])).toBe('en');
  });

  it('keeps both catalogs complete, including all enum labels and placeholders', () => {
    expect(Object.keys(catalogs.de).sort()).toEqual(Object.keys(catalogs.en).sort());
    for (const [source, key] of Object.entries(messageKeys)) {
      expect(catalogs.en[key]).toBe(source);
      expect(catalogs.de[key]?.trim().length, source).toBeGreaterThan(0);
      expect(catalogs.de[key].match(/{{\w+}}/g) ?? [], source).toEqual(source.match(/{{\w+}}/g) ?? []);
    }
    for (const label of Object.values(codeLabels)) expect(messageKeys[label], label).toBeDefined();
  });

  it('changes visible labels, dates, amounts and the document language without reloading', async () => {
    const fixture = TestBed.createComponent(LanguageFixture);
    const i18n = TestBed.inject(I18nService);
    i18n.pageTitle.set('Portfolio overview');
    i18n.setPreference('en');
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('h1').textContent).toBe('My portfolios');
    const englishAmount = fixture.nativeElement.querySelector('output').textContent;
    const selector = fixture.nativeElement.querySelector('select') as HTMLSelectElement;
    selector.value = 'de'; selector.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('h1').textContent).toBe('Meine Portfolios');
    expect(fixture.nativeElement.querySelector('p').textContent).toBe('Kauf');
    expect(fixture.nativeElement.querySelector('time').textContent).toContain('16.10.2026');
    expect(fixture.nativeElement.querySelector('output').textContent).not.toBe(englishAmount);
    expect(fixture.nativeElement.querySelector('span:last-child').textContent).toBe('My portfolios');
    expect(document.documentElement.lang).toBe('de');
    expect(document.title).toBe('Portfolioübersicht · vibefolium');
    expect(localStorage.getItem('portfolio.language')).toBe('de');
    selector.value = 'auto'; selector.dispatchEvent(new Event('change')); fixture.detectChanges();
    expect(i18n.preference()).toBe('auto');
  });

  it('restores a saved choice and leaves original diagnostics and names unchanged', () => {
    localStorage.setItem('portfolio.language', 'de');
    const i18n = TestBed.inject(I18nService);
    expect(i18n.language()).toBe('de');
    expect(i18n.text('Unbekannter Anbieterfehler 123')).toBe('Unbekannter Anbieterfehler 123');
    expect(i18n.text('Profile “{{name}}” saved.', { name: 'My portfolios' })).toBe('Profil „My portfolios“ gespeichert.');
  });

  it('updates automatic detection when the browser changes its language', () => {
    const original = navigator.languages;
    const i18n = TestBed.inject(I18nService);
    Object.defineProperty(navigator, 'languages', { configurable: true, value: ['de-DE'] });
    window.dispatchEvent(new Event('languagechange'));
    expect(i18n.language()).toBe('de');
    i18n.setPreference('en');
    window.dispatchEvent(new Event('languagechange'));
    expect(i18n.language()).toBe('en');
    Object.defineProperty(navigator, 'languages', { configurable: true, value: original });
  });
});
