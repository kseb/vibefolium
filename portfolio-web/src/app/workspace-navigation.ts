import { ActivatedRouteSnapshot, BaseRouteReuseStrategy } from '@angular/router';

export const workspaceNavigation = [
  { label: 'Analysis', items: [
    { path: 'overview', label: 'Overview', icon: 'pi-chart-line' },
    { path: 'income', label: 'Dividends & interest', icon: 'pi-wallet' },
    { path: 'wealth-projection', label: 'Wealth Projection', icon: 'pi-sparkles' },
  ] },
  { label: 'Management', items: [
    { path: 'transactions', label: 'Transactions', icon: 'pi-list' },
    { path: 'taxonomies', label: 'Taxonomies', icon: 'pi-sitemap' },
    { path: '', label: 'Master data', icon: 'pi-database' },
  ] },
  { label: 'Data', items: [
    { path: 'import', label: 'Import', icon: 'pi-upload' },
    { path: 'data-quality', label: 'Data quality', icon: 'pi-verified' },
  ] },
] as const;

export function workspaceSection(url: string): string {
  const section = url.split(/[?#]/)[0].split('/')[3] ?? '';
  if (section === 'securities') return 'overview';
  if (['import-csv', 'import-csv-batch', 'import-pdf', 'reconcile', 'ai-assistant'].includes(section)) return 'import';
  return section;
}

// Snapshot-based feature components must be recreated when their record identity changes.
export class WorkspaceRouteReuseStrategy extends BaseRouteReuseStrategy {
  override shouldReuseRoute(future: ActivatedRouteSnapshot, current: ActivatedRouteSnapshot): boolean {
    return super.shouldReuseRoute(future, current)
      && future.params['workspaceId'] === current.params['workspaceId']
      && future.params['documentId'] === current.params['documentId']
      && future.params['transactionId'] === current.params['transactionId']
      && (!future.data['importWorkflow'] || (
        future.queryParams['mode'] === current.queryParams['mode']
        && future.queryParams['method'] === current.queryParams['method']
      ));
  }
}

// Return paths are restricted to screens in the same portfolio, including their filter query.
export function workspaceReturnUrl(workspaceId: string, candidate: string | null | undefined, fallback: string): string {
  if (!candidate?.startsWith('/') || candidate.startsWith('//') || candidate.includes('\\')) return fallback;
  const path = candidate.split(/[?#]/)[0];
  const segments = path.split('/');
  if (segments[1] !== 'workspaces' || segments[2] !== workspaceId) return fallback;
  const section = segments[3] ?? '';
  if (!['', 'overview', 'transactions', 'data-quality', 'income', 'taxonomies'].includes(section)) return fallback;
  if (segments.length > 4 && !(section === 'taxonomies' && segments.length === 5)) return fallback;
  return candidate;
}
