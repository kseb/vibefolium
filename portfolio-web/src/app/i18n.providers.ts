import { provideTransloco } from '@jsverse/transloco';

export function providePortfolioI18n() {
  return provideTransloco({ config: {
    availableLangs: ['de', 'en'], defaultLang: 'en', fallbackLang: 'en',
    reRenderOnLangChange: true, prodMode: true,
  } });
}
