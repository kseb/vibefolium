import { Component, inject } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, ActivatedRouteSnapshot, provideRouter, RouteReuseStrategy, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { of } from 'rxjs';
import { WorkspaceShellComponent } from './workspace-shell.component';
import { workspaceNavigation, workspaceReturnUrl, workspaceSection, WorkspaceRouteReuseStrategy } from './workspace-navigation';
import { routes } from './app.routes';
import { AuthService } from './auth.service';
import { PortfolioApiService } from './portfolio-api.service';

@Component({ template: '<h1>{{ id }} {{ query }}</h1>' })
class RouteFixture {
  private readonly route = inject(ActivatedRoute);
  readonly id = this.route.snapshot.paramMap.get('workspaceId') ?? this.route.snapshot.paramMap.get('documentId');
  readonly query = this.route.snapshot.queryParamMap.get('type') ?? this.route.snapshot.queryParamMap.get('mode');
}

describe('Workspace navigation', () => {
  beforeEach(() => localStorage.setItem('portfolio.language', 'en'));
  afterEach(() => localStorage.removeItem('portfolio.language'));
  it('accepts local portfolio return contexts and rejects external or unrelated destinations', () => {
    const fallback = '/workspaces/a/transactions';
    expect(workspaceReturnUrl('a', '/workspaces/a/transactions?type=BUY&page=2', fallback)).toBe('/workspaces/a/transactions?type=BUY&page=2');
    expect(workspaceReturnUrl('a', '/workspaces/a', fallback)).toBe('/workspaces/a');
    for (const url of ['https://example.test', '//example.test', '/workspaces/b/transactions', '/workspaces/a/transactions/x/edit', '/workspaces/a/overview/extra'])
      expect(workspaceReturnUrl('a', url, fallback)).toBe(fallback);
  });

  it('maps direct links and details to their navigation item', () => {
    expect(workspaceSection('/workspaces/a/securities/s?period=1Y')).toBe('overview');
    expect(workspaceSection('/workspaces/a/transactions/t/edit')).toBe('transactions');
    expect(workspaceSection('/workspaces/a/taxonomies/t')).toBe('taxonomies');
    for (const route of ['import', 'import-csv', 'import-csv-batch', 'import-pdf'])
      expect(workspaceSection('/workspaces/a/' + route)).toBe('import');
    expect(workspaceSection('/workspaces/a/reconcile/ai')).toBe('import');
    expect(workspaceSection('/workspaces/a/ai-assistant')).toBe('import');
    expect(workspaceSection('/workspaces/a')).toBe('');
    expect(workspaceNavigation.find(group => group.label === 'Data')?.items.map(item => item.path))
      .toEqual(['import', 'data-quality']);
  });

  it('opens direct links within one shell and recreates snapshot-based pages on portfolio switch', async () => {
    const markWorkspaceOpened = vi.fn((id: string) => of({ id, name: id === 'a' ? 'My portfolios' : 'Long portfolio name' }));
    TestBed.configureTestingModule({ providers: [
      provideRouter([{ path: 'workspaces', component: WorkspaceShellComponent, children: [
        { path: ':workspaceId/transactions', component: RouteFixture },
        { path: ':workspaceId/transactions/:transactionId/edit', component: RouteFixture },
        { path: ':workspaceId/taxonomies/:taxonomyId', component: RouteFixture },
        { path: ':documentId/import-csv-batch', redirectTo: ':documentId/import-csv', pathMatch: 'full' },
        { path: ':documentId/import-csv', component: RouteFixture },
      ] }]),
      { provide: RouteReuseStrategy, useClass: WorkspaceRouteReuseStrategy },
      { provide: PortfolioApiService, useValue: { markWorkspaceOpened } },
      { provide: AuthService, useValue: { user: () => ({ displayName: 'Test' }), logout: vi.fn() } },
    ] });
    const harness = await RouterTestingHarness.create('/workspaces/a/transactions?type=BUY');
    harness.detectChanges();
    expect(harness.routeNativeElement!.querySelector('h1')!.textContent).toBe('a BUY');
    expect(markWorkspaceOpened.mock.calls).toEqual([['a']]);
    expect(harness.routeNativeElement!.querySelector('[aria-current="page"]')!.textContent).toContain('Transactions');
    expect(harness.routeNativeElement!.querySelector('#workspace-picker')).toBeNull();
    await harness.navigateByUrl('/workspaces/b/transactions');
    harness.detectChanges();
    expect(TestBed.inject(Router).url).toBe('/workspaces/b/transactions');
    expect(harness.routeNativeElement!.querySelector('h1')!.textContent?.trim()).toBe('b');
    await harness.navigateByUrl('/workspaces/a/transactions/booking/edit');
    expect(harness.routeNativeElement!.querySelector('[aria-current="page"]')!.textContent).toContain('Transactions');
    await harness.navigateByUrl('/workspaces/a/taxonomies/tree');
    expect(harness.routeNativeElement!.querySelector('[aria-current="page"]')!.textContent).toContain('Taxonomies');
    await harness.navigateByUrl('/workspaces/a/import-csv-batch');
    expect(TestBed.inject(Router).url).toBe('/workspaces/a/import-csv');
    expect(harness.routeNativeElement!.querySelector('h1')!.textContent?.trim()).toBe('a');
    expect(markWorkspaceOpened.mock.calls).toEqual([['a'], ['b'], ['a']]);
  });

  it('redirects old import links and recreates the page when the entry preset changes', async () => {
    const workspaceRoutes = routes.find(route => route.path === 'workspaces')!.children!;
    const importRoute = workspaceRoutes.find(route => route.path === ':workspaceId/import')!;
    const aliases = workspaceRoutes.filter(route => route.redirectTo?.toString().includes('/import?mode=reconcile'));
    TestBed.configureTestingModule({ providers: [
      provideRouter([{ path: 'workspaces', children: [
        { path: importRoute.path, data: importRoute.data, component: RouteFixture }, ...aliases,
      ] }]),
      { provide: RouteReuseStrategy, useClass: WorkspaceRouteReuseStrategy },
    ] });
    const harness = await RouterTestingHarness.create();
    const base = '/workspaces/a';
    for (const [alias, query] of [
      ['reconcile', 'mode=reconcile'], ['reconcile/ai', 'mode=reconcile'], ['ai-assistant', 'mode=reconcile'],
      ['reconcile/local', 'mode=reconcile&method=local'],
    ]) {
      const component = await harness.navigateByUrl(base + '/' + alias, RouteFixture);
      expect(TestBed.inject(Router).url).toBe(base + '/import?' + query);
      expect(component.query).toBe('reconcile');
    }
    const component = await harness.navigateByUrl(base + '/import', RouteFixture);
    expect(component.query).toBeNull();
  });

  it('recreates an editor for another booking but reuses the same booking', () => {
    const strategy = new WorkspaceRouteReuseStrategy();
    const routeConfig = { path: ':workspaceId/transactions/:transactionId/edit' };
    const snapshot = (transactionId: string) => ({ routeConfig, params: { workspaceId: 'a', transactionId }, data: {} }) as unknown as ActivatedRouteSnapshot;
    expect(strategy.shouldReuseRoute(snapshot('first'), snapshot('first'))).toBe(true);
    expect(strategy.shouldReuseRoute(snapshot('second'), snapshot('first'))).toBe(false);
  });

  it('reuses a page for filter changes but never for a different portfolio', () => {
    const strategy = new WorkspaceRouteReuseStrategy();
    const routeConfig = { path: ':workspaceId/overview' };
    const snapshot = (id: string) => ({ routeConfig, params: { workspaceId: id }, data: {} }) as unknown as ActivatedRouteSnapshot;
    expect(strategy.shouldReuseRoute(snapshot('a'), snapshot('a'))).toBe(true);
    expect(strategy.shouldReuseRoute(snapshot('b'), snapshot('a'))).toBe(false);
  });
});
