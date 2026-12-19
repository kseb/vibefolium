import { ApplicationConfig, inject, provideAppInitializer, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { provideRouter, RouteReuseStrategy, TitleStrategy } from '@angular/router';
import { PrimeNG, providePrimeNG } from 'primeng/config';

import { routes } from './app.routes';
import { providePortfolioI18n } from './i18n.providers';
import { LocalizedTitleStrategy } from './localized-title.strategy';
import { WorkspaceRouteReuseStrategy } from './workspace-navigation';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideHttpClient(),
    provideRouter(routes),
    providePortfolioI18n(),
    providePrimeNG({}),
    // Await the theme before showing the app, while keeping it out of the initial bundle.
    provideAppInitializer(async () => {
      const prime = inject(PrimeNG);
      const { portfolioTheme } = await import('./ui-theme');
      prime.theme.set({ preset: portfolioTheme, options: {
        darkModeSelector: false,
        cssLayer: { name: 'primeng', order: 'reset, primeng, app' },
      } });
    }),
    { provide: TitleStrategy, useClass: LocalizedTitleStrategy },
    { provide: RouteReuseStrategy, useClass: WorkspaceRouteReuseStrategy },
  ],
};
