import { Injectable, inject } from '@angular/core';
import { RouterStateSnapshot, TitleStrategy } from '@angular/router';
import { I18nService, appName } from './i18n.service';
@Injectable()
export class LocalizedTitleStrategy extends TitleStrategy {
  private readonly i18n = inject(I18nService);
  override updateTitle(snapshot: RouterStateSnapshot): void {
    this.i18n.pageTitle.set(this.buildTitle(snapshot) ?? appName);
  }
}
