import { I18nService } from './i18n.service';
import { NgTemplateOutlet } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, ElementRef, ViewChild, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterOutlet } from '@angular/router';
import { ButtonModule } from 'primeng/button';
import { DrawerModule } from 'primeng/drawer';
import { AuthService } from './auth.service';
import { PortfolioApiService } from './portfolio-api.service';
import { LanguageControlComponent } from './language-control.component';
import { UiTextPipe } from './ui-text.pipe';
import { workspaceNavigation, workspaceReturnUrl, workspaceSection } from './workspace-navigation';

@Component({
  selector: 'app-workspace-shell',
  imports: [NgTemplateOutlet, RouterLink, RouterOutlet, ButtonModule, DrawerModule, LanguageControlComponent, UiTextPipe],
  template: `
    <a class="skip-link" [href]="contentUrl()" (click)="skipToContent($event)">{{ 'Skip to content' | uiText }}</a>
    <header class="app-topbar">
      <button #menuButton pButton type="button" class="mobile-menu" severity="secondary"
        [attr.aria-expanded]="menuOpen()" (click)="menuOpen.set(true)">
        <i class="pi pi-bars" aria-hidden="true"></i>{{ 'Menu' | uiText }}
      </button>
      <a routerLink="/" class="brand"><span class="brand-mark" aria-hidden="true">V</span><span>vibefolium</span></a>
      <details class="user-menu"><summary [attr.aria-label]="'Account menu' | uiText"><i class="pi pi-user" aria-hidden="true"></i><span>{{ auth.user()?.displayName || ('Account' | uiText) }}</span><i class="pi pi-angle-down" aria-hidden="true"></i></summary>
        <div class="user-menu-panel">
          <app-language-control />
          <button pButton severity="secondary" type="button" (click)="auth.logout()">{{ 'Sign out' | uiText }}</button>
        </div>
      </details>
    </header>
    <aside class="desktop-sidebar"> <ng-container [ngTemplateOutlet]="navigation" /></aside>
    <p-drawer [visible]="menuOpen()" (visibleChange)="menuOpen.set($event)" (onHide)="restoreMenuFocus()" [header]="'Navigation' | uiText">
      <ng-container [ngTemplateOutlet]="navigation" />
    </p-drawer>
    <ng-template #navigation>
      <nav class="workspace-navigation" [attr.aria-label]="'Navigation' | uiText">
        <a routerLink="/" class="all-portfolios" (click)="closeForNavigation()"><i class="pi pi-th-large" aria-hidden="true"></i>{{ 'My portfolios' | uiText }}</a>
        @for (group of groups; track group.label) {
          <div class="nav-group"><p>{{ group.label | uiText }}</p>
            @for (item of group.items; track item.path) {
              <a [routerLink]="item.path ? ['/workspaces', workspaceId(), item.path] : ['/workspaces', workspaceId()]" [class.active]="section() === item.path" [attr.aria-current]="section() === item.path ? 'page' : null" (click)="closeForNavigation()"><i [class]="'pi ' + item.icon" aria-hidden="true"></i>{{ item.label | uiText }}</a>
            }
          </div>
        }
        @if (auth.user()?.canViewStatus) {
          <a routerLink="/admin/status" class="system-status-link" (click)="closeForNavigation()">
            <i class="pi pi-server" aria-hidden="true"></i>{{ 'System status' | uiText }}
          </a>
        }
      </nav>
    </ng-template>
    <div class="workspace-body">
      <nav class="breadcrumbs" [attr.aria-label]="'Breadcrumbs' | uiText">
        <a routerLink="/">{{ 'My portfolios' | uiText }}</a><i class="pi pi-angle-right" aria-hidden="true"></i>
        <a [routerLink]="['/workspaces', workspaceId(), 'overview']">{{ workspaceName() }}</a><i class="pi pi-angle-right" aria-hidden="true"></i>
        @if (isDetail()) {
          <a [routerLink]="returnUrlTree()">{{ sectionLabel() | uiText }}</a><i class="pi pi-angle-right" aria-hidden="true"></i>
          <span aria-current="page" [title]="detailLabel()">{{ detailLabel() }}</span>
        } @else { <span aria-current="page">{{ sectionLabel() | uiText }}</span> }
      </nav>
      <div #workspaceContent id="workspace-content" tabindex="-1"><router-outlet (activate)="activatePage($event)" (deactivate)="activePage.set(null)" /></div>
    </div>
  `,
  styleUrl: './workspace-shell.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class WorkspaceShellComponent {
  private readonly i18n = inject(I18nService);
  readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly api = inject(PortfolioApiService);
  private readonly destroyRef = inject(DestroyRef);
  readonly groups = workspaceNavigation;
  readonly url = signal(this.router.url);

  readonly workspaceId = computed(() => decodeURIComponent(this.url().split(/[?#]/)[0].split('/')[2] ?? ''));
  readonly workspaceName = signal('…');
  readonly isDetail = computed(() => /\/securities\/|\/transactions\/(?:new|[^/]+\/edit)(?:[?#]|$)/.test(this.url()));
  readonly returnUrl = computed(() => workspaceReturnUrl(this.workspaceId(), this.router.parseUrl(this.url()).queryParams['returnTo'],
    `/workspaces/${this.workspaceId()}/${this.url().includes('/securities/') ? 'overview' : 'transactions'}`));
  readonly returnUrlTree = computed(() => this.router.parseUrl(this.returnUrl()));
  readonly section = computed(() => workspaceSection(this.isDetail() ? this.returnUrl() : this.url()));
  readonly contentUrl = computed(() => this.url().split('#')[0] + '#workspace-content');
  readonly activePage = signal<{ breadcrumbLabel?: () => string } | null>(null);
  readonly detailLabel = computed(() => this.activePage()?.breadcrumbLabel?.()
    ?? this.i18n.text(this.url().includes('/securities/') ? 'Security details' : this.url().includes('/new') ? 'New booking' : 'Edit booking'));
  readonly sectionLabel = computed(() => this.groups.flatMap(g => [...g.items]).find(i => i.path === this.section())?.label ?? 'Portfolio');
  readonly menuOpen = signal(false);
  private menuNavigated = false;
  @ViewChild('workspaceContent') private workspaceContent?: ElementRef<HTMLElement>;
  @ViewChild('menuButton') private menuButton?: ElementRef<HTMLButtonElement>;
  constructor() {
    this.router.events.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(event => {
      if (event instanceof NavigationEnd) { this.url.set(event.urlAfterRedirects); this.menuOpen.set(false); this.recordWorkspaceOpen(); }
    });
  }
  private nameGeneration = 0;
  private nameWorkspaceId: string | null = null;
  private recordWorkspaceOpen(): void {
    const id = this.workspaceId();
    if (!id || id === this.nameWorkspaceId) return;
    this.nameWorkspaceId = id;
    const generation = ++this.nameGeneration;
    this.workspaceName.set('…');
    this.api.markWorkspaceOpened(id).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: workspace => { if (generation === this.nameGeneration) this.workspaceName.set(workspace.name); },
      error: () => { if (generation === this.nameGeneration) this.nameWorkspaceId = null; },
    });
  }
  activatePage(page: unknown): void { this.activePage.set(page as { breadcrumbLabel?: () => string }); }
  skipToContent(event: Event): void { event.preventDefault(); this.workspaceContent?.nativeElement.focus(); }
  closeForNavigation(): void { this.menuNavigated = this.menuOpen(); this.menuOpen.set(false); }
  restoreMenuFocus(): void {
    if (this.menuNavigated) { this.workspaceContent?.nativeElement.focus(); this.menuNavigated = false; }
    else this.menuButton?.nativeElement.focus();
  }
}
