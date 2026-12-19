import { Routes } from '@angular/router';

import { pendingChangesGuard } from './pending-changes.guard';
import { authGuard, statusAdminGuard } from './auth.guard';

export const routes: Routes = [
  { path: 'login', loadComponent: () => import('./login.component').then(m => m.LoginComponent), title: 'Sign in' },
  { path: 'admin/status', loadComponent: () => import('./instance-status.component').then(m => m.InstanceStatusComponent), title: 'System status', canActivate: [statusAdminGuard] },
  { path: '', loadComponent: () => import('./document-selection.component').then(m => m.DocumentSelectionComponent), title: 'Portfolio workspaces', canActivate: [authGuard] },
  { path: 'workspaces', loadComponent: () => import('./workspace-shell.component').then(m => m.WorkspaceShellComponent), canActivate: [authGuard], children: [
    { path: ':workspaceId', loadComponent: () => import('./database-workspace.component').then(m => m.DatabaseWorkspaceComponent), title: 'Master data', canActivate: [authGuard] },
    { path: ':workspaceId/overview', loadComponent: () => import('./app.component').then(m => m.OverviewComponent), title: 'Database portfolio overview', canActivate: [authGuard] },
    { path: ':workspaceId/wealth-projection', loadComponent: () => import('./wealth-projection.component').then(m => m.WealthProjectionComponent), title: 'Wealth Projection', canActivate: [authGuard] },
    { path: ':workspaceId/securities/:securityId', loadComponent: () => import('./security-detail.component').then(m => m.SecurityDetailComponent), title: 'Security details', canActivate: [authGuard] },
    { path: ':workspaceId/transactions', loadComponent: () => import('./transactions.component').then(m => m.TransactionsComponent), title: 'Database transactions', canActivate: [authGuard] },
    { path: ':workspaceId/taxonomies', loadComponent: () => import('./taxonomy.component').then(m => m.TaxonomyComponent), title: 'Database taxonomies', canActivate: [authGuard] },
    { path: ':workspaceId/taxonomies/:taxonomyId', loadComponent: () => import('./taxonomy.component').then(m => m.TaxonomyComponent), title: 'Database taxonomy allocation', canActivate: [authGuard] },
    { path: ':workspaceId/import', loadComponent: () => import('./reconciliation.component').then(m => m.ReconciliationComponent), title: 'Import', data: { importWorkflow: true }, canActivate: [authGuard] },
    { path: ':documentId/import-csv', loadComponent: () => import('./csv-batch-import.component').then(m => m.CsvBatchImportComponent), title: 'Import CSV', canActivate: [authGuard] },
    { path: ':documentId/import-csv-batch', redirectTo: ':documentId/import-csv', pathMatch: 'full' },
    { path: ':workspaceId/data-quality', loadComponent: () => import('./data-quality.component').then(m => m.DataQualityComponent), title: 'Data quality', canActivate: [authGuard] },
    { path: ':workspaceId/reconcile', redirectTo: '/workspaces/:workspaceId/import?mode=reconcile', pathMatch: 'full' },
    { path: ':workspaceId/reconcile/ai', redirectTo: '/workspaces/:workspaceId/import?mode=reconcile', pathMatch: 'full' },
    { path: ':workspaceId/reconcile/local', redirectTo: '/workspaces/:workspaceId/import?mode=reconcile&method=local', pathMatch: 'full' },
    { path: ':workspaceId/ai-assistant', redirectTo: '/workspaces/:workspaceId/import?mode=reconcile', pathMatch: 'full' },
    { path: ':workspaceId/income', loadComponent: () => import('./income.component').then(m => m.IncomeComponent), title: 'Dividends & interest', canActivate: [authGuard] },
    { path: ':workspaceId/transactions/new', canDeactivate: [pendingChangesGuard], loadComponent: () => import('./booking-editor.component').then(m => m.BookingEditorComponent), title: 'New booking', canActivate: [authGuard] },
    { path: ':workspaceId/transactions/:transactionId/edit', canDeactivate: [pendingChangesGuard], loadComponent: () => import('./booking-editor.component').then(m => m.BookingEditorComponent), title: 'Edit booking', canActivate: [authGuard] },
    { path: ':workspaceId/import-pdf', loadComponent: () => import('./pdf-import.component').then(m => m.PdfImportComponent), title: 'Import PDF statements', canActivate: [authGuard] },
  ] },
  { path: '**', redirectTo: '' },
];
